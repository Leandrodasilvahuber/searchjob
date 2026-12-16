package com.huber.searchjob.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.huber.searchjob.db.CandidaturaRepo;
import com.huber.searchjob.db.Cv;
import com.huber.searchjob.db.CvRepo;
import com.huber.searchjob.db.KvRepo;
import com.huber.searchjob.db.PortalRepo;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.openqa.selenium.WebDriverException;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Executa a sessão de busca/candidatura em uma thread, vaga por vaga. */
@Service
public class Orquestrador {
    private final KvRepo kv;
    private final CandidaturaRepo candidaturas;
    private final CvRepo cvs;
    private final FiltroVaga filtro;
    private final EscolhaCv escolhaCv;
    private final SituacaoService situacoes;
    private final IaClient ia;
    private final CvContexto cvContexto;
    private final Aviso aviso;
    private final FabricaDrivers fabrica;
    private final PortalRepo portais;
    private final Credenciais credenciais;

    /** Pedido de ajuda que pausa a sessão: {@code tipo} é LOGIN (login/CAPTCHA), PENDENCIA (pergunta a responder em Pendências) ou MANUAL (ação na janela do Firefox, ex.: teste do portal). */
    public record Chamado(String tipo, String portal, String vaga, String motivo) {}

    private static final long BIP_A_CADA_MS = 10_000;
    /** Vezes que o CAPTCHA da busca pode voltar seguido (passou na janela comum, o robô cai nele de novo) antes de pular o portal. */
    private static final int MAX_DESAFIOS_SEGUIDOS = 2;
    private volatile Chamado chamado;
    /** Motivo de a sessão ter parado sozinha (o painel mostra num alert); vazio se não houve. */
    private volatile String alerta = "";
    private final LinkedBlockingQueue<String> decisoes = new LinkedBlockingQueue<>();

    private volatile boolean rodando;
    private volatile String mensagem = "parado";
    private final AtomicInteger processadas = new AtomicInteger();
    private final AtomicInteger enviadas = new AtomicInteger();
    private final AtomicInteger puladas = new AtomicInteger();
    private final AtomicInteger erros = new AtomicInteger();
    private final Deque<Evento> log = new ArrayDeque<>();
    private Thread thread;
    private final Set<String> bloqueados = new HashSet<>();
    /** Chrome da sessão em andamento (null parado). */
    private volatile NavegadorFirefox navegador;
    /** Firefox de reserva: portal que travou no Chrome recomeça nele (aberto só quando algum portal precisa). */
    private volatile NavegadorFirefox navegadorFirefox;
    /** Portais que já recomeçaram no Firefox nesta sessão. */
    private final Set<String> noFirefox = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** A sessão em andamento é Full search: o driver de reserva no Firefox é criado igual. */
    private volatile boolean sessaoFull;
    /** Nome do portal (como o driver mostra) → chave na fábrica. */
    private final Map<String, String> chaveDoPortal = new java.util.concurrent.ConcurrentHashMap<>();

    /** Navegador em que o portal roda: o Chrome, ou o Firefox para quem travou no Chrome. */
    private NavegadorFirefox navegadorDe(String portal) {
        NavegadorFirefox f = navegadorFirefox;
        return f != null && portal != null && noFirefox.contains(portal) ? f : navegador;
    }

    /** O portal travou no Chrome (login ou busca): recria o driver dele no Firefox. Vazio se já está no Firefox. */
    private synchronized Optional<PortalDriver> paraFirefox(PortalDriver driver, String porque) {
        if (noFirefox.contains(driver.nome())) return Optional.empty();
        if (navegadorFirefox == null) {
            navegadorFirefox = new NavegadorFirefox();
        }
        String chave = chaveDoPortal.getOrDefault(driver.nome(), driver.nome().toLowerCase(java.util.Locale.ROOT));
        Optional<PortalDriver> novo = sessaoFull ? fabrica.criarFull(chave, navegadorFirefox) : fabrica.criar(chave, navegadorFirefox);
        novo.ifPresent(n -> {
            noFirefox.add(driver.nome());
            n.observar(this::registrar);
            registrar(driver.nome() + ": " + porque + " — recomeçando no Firefox");
        });
        return novo;
    }

    public Orquestrador(KvRepo kv, CandidaturaRepo candidaturas, CvRepo cvs, FiltroVaga filtro, EscolhaCv escolhaCv,
                        SituacaoService situacoes, IaClient ia, CvContexto cvContexto, Aviso aviso,
                        FabricaDrivers fabrica, PortalRepo portais, Credenciais credenciais) {
        this.credenciais = credenciais;
        this.fabrica = fabrica;
        this.portais = portais;
        this.kv = kv;
        this.candidaturas = candidaturas;
        this.cvs = cvs;
        this.filtro = filtro;
        this.escolhaCv = escolhaCv;
        this.situacoes = situacoes;
        this.ia = ia;
        this.cvContexto = cvContexto;
        this.aviso = aviso;
    }

    public record Estado(boolean rodando, String mensagem, int processadas, int enviadas, int puladas, int erros,
                         List<Evento> log, Chamado chamado, String alerta) {}

    /** Linha do log: tipo = info|encontrada|aberta|preenchida|enviada|aguardando|pulada|erro. */
    public record Evento(String hora, String tipo, String texto, String detalhe) {}

    public synchronized Estado estado() {
        // depois do Parar a thread ainda fecha o Firefox: segue "rodando" na tela (com o Parar) até terminar de fato
        boolean ativo = rodando || thread != null && thread.isAlive();
        return new Estado(ativo, mensagem, processadas.get(), enviadas.get(), puladas.get(), erros.get(),
                new ArrayList<>(log), chamadoAtual(), alerta);
    }

    /** Chamado do login/CAPTCHA ou, se a vaga está parada numa pergunta sem resposta, a pendência dela. */
    private Chamado chamadoAtual() {
        Chamado c = chamado;
        if (c != null) return c;
        SituacaoService.Espera e = situacoes.esperando();
        return e == null ? null : new Chamado("PENDENCIA", e.portal(), "", e.pergunta().replace(Checkboxes.MARCADOR, "") + " — responda em Pendências");
    }

    /** Decisão do usuário para o chamado aberto: "continuar" (já logou/resolveu) ou "pular". */
    public void decidir(String decisao) {
        if (chamado == null && "pular".equals(decisao)) situacoes.pularEspera();
        if (chamado != null && ("continuar".equals(decisao) || "pular".equals(decisao))) decisoes.offer(decisao);
    }

    /**
     * Pausa a sessão até o usuário decidir, repetindo o bip a cada 10 s. O bip só para quando o usuário clica em Resolvido ou Pular. Devolve "continuar" ou "pular" ("pular" se a sessão for parada).
     */
    private String aguardar(Chamado c) {
        return aguardar(c, () -> { });
    }

    /** Igual a {@link #aguardar(Chamado)}, mas chama {@code aCadaSegundo} enquanto espera (ex.: capturar o login digitado). */
    private String aguardar(Chamado c, Runnable aCadaSegundo) {
        return aguardar(c, aCadaSegundo, () -> false);
    }

    /** Igual a {@link #aguardar(Chamado, Runnable)}, mas segue sozinho ("continuar") assim que {@code resolvido} for true (ex.: pendência respondida). */
    private String aguardar(Chamado c, Runnable aCadaSegundo, BooleanSupplier resolvido) {
        if (!c.tipo().equals("LOGIN") && kv.booleano(KvRepo.CONFIG, "nao_interagir", false)) {
            registrar("não interagir: pulando sem chamar você (" + c.motivo() + ")");
            return "pular";
        }
        decisoes.clear();
        chamado = c;
        // login/CAPTCHA/ação manual se resolvem na janela do navegador: ela vem para a frente
        NavegadorFirefox janela = c.tipo().equals("PENDENCIA") ? null : navegadorDe(c.portal());
        // Indeed: login e CAPTCHA vão num navegador comum, sem automação (o Cloudflare barra o do robô)
        boolean manual = janela != null && c.tipo().equals("LOGIN") && FabricaDrivers.loginForaDoRobo(c.portal());
        if (manual) janela.abrirLoginManual();
        else if (janela != null) janela.mostrar();
        // "não sou um robô" na janela comum: quando ela sai da verificação, segue sozinho
        BooleanSupplier passouDesafio = manual && c.motivo().contains("CAPTCHA") ? janela::desafioManualPassou : () -> false;
        registrar("aguardando", (c.tipo().equals("LOGIN")
                ? "não logado em " + c.portal() + ", aguardando você entrar" : "vaga aguardando intervenção: pendência em " + c.portal())
                + " (" + c.motivo() + ")", c.tipo());
        long ultimoBip = 0;
        try {
            while (rodando) {
                long agora = System.currentTimeMillis();
                if (agora - ultimoBip >= BIP_A_CADA_MS) {
                    ultimoBip = agora;
                    if (c.tipo().equals("LOGIN")) aviso.login();
                    else aviso.chamarUsuario();
                }
                String d = decisoes.poll(1, TimeUnit.SECONDS);
                if (d != null) return d;
                if (resolvido.getAsBoolean()) return "continuar";
                if (passouDesafio.getAsBoolean()) {
                    registrar(c.portal() + ": verificação concluída na janela do " + janela.nome() + " — seguindo");
                    return "continuar";
                }
            }
            return "pular";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "pular";
        } finally {
            chamado = null;
            aviso.silenciar(); // resolveu (você entrou, Resolvido ou Pular): a música para na hora
            if (manual) janela.fecharLoginManual();
        }
    }

    private static boolean pedeLogin(String motivo) {
        return ehLogin(motivo);
    }

    /** Antes de chamar você para entrar: se a aba não está numa tela de login, abre a do portal. */
    private void garantirTelaDeLogin(PortalDriver driver) {
        try {
            if (driver.telaDeLoginAberta()) return;
            driver.abrirLogin();
            if (!driver.telaDeLoginAberta()) registrar(driver.nome() + ": não consegui deixar a tela de login aberta — " + driver.diagnostico());
        } catch (RuntimeException e) {
            registrar(driver.nome() + ": falha ao abrir a tela de login: " + e.getMessage());
        }
    }

    /**
     * Devolve o driver a usar (o do Firefox, se o portal recomeçou nele).
     * Ao trocar de portal, confere a sessão antes de buscar. Deslogado, deixa a tela de login aberta e chama você (bip
     * até Resolvido ou Pular). Pular bloqueia o portal nesta rodada. Na dúvida (a conferência falhou ou, depois
     * do Resolvido, ainda não confirma o login) também chama você: só segue sem confirmar no segundo Resolvido.
     */
    private PortalDriver conferirLogin(PortalDriver driver) {
        registrar("trocando para " + driver.nome() + " — aguarde, conferindo o login");
        Boolean logado = driver.logado();
        if (logado == null) logado = driver.logado(); // falha passageira do navegador: confere de novo antes de chamar você
        if (Boolean.TRUE.equals(logado)) {
            registrar(driver.nome() + ": logado");
            return driver;
        }
        if (logado == null) registrar(driver.nome() + ": não consegui confirmar o login — " + driver.diagnostico());
        driver.abrirLogin(); // a conferência saiu da tela de login: volta para ela
        if (entrarSozinho(driver)) return driver;
        // travou no Chrome: recomeça o portal no Firefox antes de chamar você
        Optional<PortalDriver> ff = paraFirefox(driver, "o login sozinho não passou no Chrome");
        if (ff.isPresent()) return conferirLogin(ff.get());
        garantirTelaDeLogin(driver);
        String motivo = driver.pedeCaptcha()
                ? "o portal exige CAPTCHA: resolva e entre manualmente (marque \"lembrar-me\" para a sessão durar)"
                : "a tela de login está aberta no " + navegadorDe(driver.nome()).nome() + ": entre e clique em Resolvido (o login digitado fica salvo no .env)";
        motivo = (logado == null ? "não consegui confirmar se está logado em " : "não logado em ") + driver.nome() + " — " + motivo;
        Map<String, String[]> digitados = new HashMap<>();
        for (int vez = 1; ; vez++) {
            int[] foraDoLogin = {0, 0}; // {segundos fora da tela de login, já viu a tela de login}
            // entrou (você ou o LinkedIn redirecionou): segue sozinho, sem precisar clicar em Resolvido
            String decisao = aguardar(new Chamado("LOGIN", driver.nome(), "início", motivo), () -> capturarLogin(driver.nome(), digitados),
                    () -> saiuDoLogin(driver.nome(), foraDoLogin));
            if ("pular".equals(decisao)) {
                bloqueados.add(driver.nome());
                registrar(driver.nome() + " pulado nesta rodada");
                return driver;
            }
            if (Boolean.TRUE.equals(driver.logado())) {
                registrar(driver.nome() + ": logado");
                salvarDigitados(digitados);
                return driver;
            }
            // a checagem pode errar: no segundo Resolvido segue de qualquer jeito, só avisa
            if (vez >= 2) {
                registrar(driver.nome() + ": ainda não confirmei o login — seguindo porque você confirmou; se a candidatura pedir login, chamo de novo");
                return driver;
            }
            motivo = "ainda não consegui confirmar o login em " + driver.nome() + " (" + driver.diagnostico()
                    + "). Confira na janela do " + navegadorDe(driver.nome()).nome() + "; se já está logado, clique em Resolvido de novo para seguir";
        }
    }

    /**
     * Tenta entrar sozinho ({@link LoginAutomatico#entrarSozinho}): pelo LinkedIn ou com o login do .env. Para no
     * CAPTCHA, na confirmação pelo celular ou na senha recusada: aí quem entra é você.
     */
    private boolean entrarSozinho(PortalDriver driver) {
        NavegadorFirefox nav = navegadorDe(driver.nome());
        if (nav == null) return false;
        try {
            if (LoginAutomatico.entrarSozinho(driver, nav.driver(), credenciais, (tipo, texto) -> registrar(tipo, texto, null)))
                return true;
        } catch (RuntimeException e) {
            registrar(driver.nome() + ": login automático falhou: " + e.getMessage());
        }
        if (Boolean.TRUE.equals(driver.logado())) return true;
        driver.abrirLogin();
        return false;
    }

    /**
     * A janela do robô saiu da tela de login (e não está no LinkedIn nem em CAPTCHA/confirmação) por 2 segundos
     * seguidos: o login terminou. Não chama {@code driver.logado()} aqui, porque ele navega e atrapalharia quem está
     * digitando; a confirmação vem logo depois, no fluxo normal do Resolvido.
     */
    private boolean saiuDoLogin(String portal, int[] seguidos) {
        NavegadorFirefox nav = navegadorDe(portal);
        if (nav == null || nav.emLoginManual()) return false; // Indeed: login na janela comum, você clica em Resolvido
        try {
            var d = nav.driver();
            String url = String.valueOf(d.getCurrentUrl()).toLowerCase();
            boolean fora = !url.contains("linkedin.com") && !url.contains("accounts.google.com") && !url.contains("/login")
                    && !url.contains("/signin") && !url.contains("sign_in") && !url.contains("/auth/") && !TelaDeLogin.telaDeLogin(d)
                    && !LoginAutomatico.pedeCelular(d) && !TelaDeLogin.pedeCaptcha(d);
            if (!fora) seguidos[1] = 1; // só conta a saída depois de ver a tela de login: senão seguiria sem você entrar
            seguidos[0] = fora && seguidos[1] == 1 ? seguidos[0] + 1 : 0;
            return seguidos[0] >= 2;
        } catch (RuntimeException e) {
            seguidos[0] = 0; // página trocando no meio da leitura
            return false;
        }
    }

    /** Enquanto você entra à mão: guarda o último usuário/senha digitados em cada site (salvos se o login confirmar). */
    private void capturarLogin(String portal, Map<String, String[]> digitados) {
        NavegadorFirefox nav = navegadorDe(portal);
        if (nav == null || nav.emLoginManual()) return; // driver() reabriria o Firefox do robô por cima da janela comum
        try {
            var d = nav.driver();
            String site = Credenciais.chaveDoSite(d.getCurrentUrl());
            String[] lido = LoginAutomatico.ler(d);
            if (site == null || lido[1] == null) return;
            String[] antes = digitados.get(site);
            digitados.put(site, new String[] {lido[0] != null ? lido[0] : antes == null ? null : antes[0], lido[1]});
        } catch (RuntimeException ignorado) {
            // a janela trocou de página no meio da leitura
        }
    }

    private void salvarDigitados(Map<String, String[]> digitados) {
        digitados.forEach((site, l) -> {
            if (l[0] == null || l[1] == null) return;
            Optional<Credenciais.Login> atual = credenciais.de(site);
            if (atual.isPresent() && atual.get().email().equals(l[0]) && atual.get().senha().equals(l[1])) return;
            credenciais.salvar(site, l[0], l[1]);
            registrar("login de " + site + " salvo no .env (" + l[0] + ")");
        });
    }

    /**
     * Prefixo do motivo de pular quando o chamado não tem como virar formulário em Pendências; null se tem (ou se é
     * ação manual no portal, como o teste da Sólides).
     */
    private static String semFormulario(String motivo) {
        if (motivo.startsWith("sem resposta para:")) return "pulada pelo usuário: "; // você pulou ou descartou a pendência enquanto a vaga esperava
        if (motivo.startsWith("dado sensível:")) return "pulada (dado sensível, não é salvo como resposta): ";
        if (motivo.contains("ilegível")) return "pulada (campo sem pergunta legível): ";
        return null;
    }

    private static boolean ehLogin(String motivo) {
        return (motivo.contains("login") || motivo.toLowerCase().contains("captcha")) && !externo(motivo);
    }

    private static boolean ehCaptcha(String motivo) {
        String t = Texto.normalizar(motivo);
        return t.contains("captcha") || t.contains("nao sou um robo") || t.contains("verificacao")
                || t.contains("security check") || t.contains("verify you are human") || t.contains("challenge");
    }

    /** Chamado do site da empresa (Full search): sempre ação manual no Firefox, mesmo falando de login ou CAPTCHA. */
    private static boolean externo(String motivo) {
        return motivo.startsWith("site externo:");
    }

    /** Sessão normal: todos os portais marcados, na ordem de Portais e IA. */
    public synchronized void iniciar() {
        iniciar(false);
    }

    /**
     * {@code full}: Full search — além do fluxo normal, as vagas com candidatura no site da empresa são conduzidas pela IA
     * (criando conta quando o site pede) em vez de puladas; no LinkedIn entram também as vagas sem Candidatura simplificada.
     */
    public synchronized void iniciar(boolean full) {
        if (rodando) return;
        if (thread != null && thread.isAlive()) {
            registrar("a sessão anterior ainda está encerrando — aguarde alguns segundos");
            return;
        }
        rodando = true;
        processadas.set(0);
        enviadas.set(0);
        puladas.set(0);
        erros.set(0);
        alerta = "";
        log.clear();
        thread = new Thread(() -> executar(full), "searchjob-sessao");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void limparLog() {
        log.clear();
    }

    public synchronized void parar() {
        rodando = false;
        mensagem = "parando…";
        if (thread != null) thread.interrupt();
    }

    /** Espera a thread da sessão terminar (e o Firefox fechar), por no máximo {@code ms}. */
    public void aguardarFim(long ms) throws InterruptedException {
        Thread t;
        synchronized (this) {
            t = thread;
        }
        if (t != null && t != Thread.currentThread()) t.join(ms);
    }

    private void registrar(String linha) {
        registrar("info", linha, null);
    }

    private void registrar(String tipo, String linha, String detalhe) {
        synchronized (this) {
            log.addFirst(new Evento(LocalTime.now().withNano(0).toString(), tipo, linha, detalhe));
            while (log.size() > 80) log.removeLast();
            mensagem = linha;
        }
    }

    private void executar(boolean full) {
        // tudo depende da IA: sem resposta dela a busca nem começa
        registrar("conferindo a IA…");
        Optional<String> falha = ia.falhaAoResponder();
        if (falha.isPresent()) {
            alerta = "A IA não respondeu e a busca não foi iniciada. Confira os provedores em Portais e IA. (" + falha.get() + ")";
            registrar("erro", "IA indisponível — busca não iniciada", falha.get());
            aviso.chamarUsuario();
            rodando = false;
            return;
        }
        // Chrome comum controlado só pela porta de depuração: o Cloudflare (Indeed e outros) barra o Firefox do Selenium
        NavegadorFirefox navegador = NavegadorFirefox.chrome();
        this.navegador = navegador;
        noFirefox.clear();
        chaveDoPortal.clear();
        sessaoFull = full;
        List<PortalDriver> drivers = new ArrayList<>();
        try {
            // portais fixos (os de Portais e IA, na ordem de lá); o login é feito por você, portal a portal
            Set<String> fora = portais.foraDaBusca();
            for (PortalRepo.Portal p : portais.todos()) {
                if (fora.contains(p.chave())) {
                    registrar(p.nome() + ": desmarcado no painel — fora da busca");
                    continue;
                }
                Optional<PortalDriver> d = full ? fabrica.criarFull(p.chave(), navegador) : fabrica.criar(p.chave(), navegador);
                if (d.isPresent()) {
                    drivers.add(d.get());
                    chaveDoPortal.put(d.get().nome(), p.chave());
                }
                else registrar("portal \"" + p.nome() + "\" ainda não é suportado — ignorado");
            }
            boolean dryRun = Boolean.parseBoolean(kv.get(KvRepo.CONFIG, "dry_run", "true"));
            int max = kv.inteiro(KvRepo.CONFIG, "max_vagas", 30);
            drivers.forEach(d -> d.observar(this::registrar));
            registrar((full ? "Full search iniciado (vagas externas pela IA)" : "sessão iniciada")
                    + (dryRun ? " · dry-run" : ""));
            Set<String> vistas = new HashSet<>();
            Set<String> feitas = new HashSet<>();
            bloqueados.clear();
            candidaturas.urlsProcessadas(dryRun).forEach(u -> feitas.add(ChaveVaga.de(u)));
            for (int i = 0; i < drivers.size(); i++) {
                if (!rodando) break;
                PortalDriver driver = conferirLogin(drivers.get(i));
                drivers.set(i, driver);
                boolean recomecar = false; // travou no Chrome na busca: o portal recomeça no Firefox
                int novas = 0; // o limite de vagas novas vale por portal, somando todos os termos
                for (String termo : kv.get(KvRepo.PREF, "termos", "").split(",")) {
                    if (recomecar || !rodando || termo.isBlank() || bloqueados.contains(driver.nome()) || novas >= max) continue;
                    registrar(driver.nome() + ": buscando \"" + termo.trim() + "\"");
                    List<Vaga> vagas = null;
                    int desafios = 0; // CAPTCHA que volta logo depois de passar na janela comum
                    while (vagas == null) {
                        try {
                            vagas = driver.buscar(termo.trim(), max + candidaturas.contarProcessadas(driver.nome(), dryRun)); // o limite vale para vagas novas
                        } catch (Exception e) {
                            registrar("erro na busca (" + driver.nome() + "): " + e.getMessage());
                            if (e.getMessage() == null || !(e.getMessage().contains("CAPTCHA") || e.getMessage().contains("LOGIN necessário"))) break;
                            if (e.getMessage().contains("CAPTCHA") && ++desafios > MAX_DESAFIOS_SEGUIDOS) {
                                Optional<PortalDriver> ff = paraFirefox(driver, "a verificação \"não sou um robô\" voltou "
                                        + MAX_DESAFIOS_SEGUIDOS + " vezes seguidas no Chrome");
                                if (ff.isPresent()) {
                                    drivers.set(i, ff.get());
                                    recomecar = true;
                                    break;
                                }
                                registrar(driver.nome() + ": a verificação \"não sou um robô\" voltou " + MAX_DESAFIOS_SEGUIDOS
                                        + " vezes seguidas no navegador do robô — portal fora desta rodada, seguindo para o próximo");
                                bloqueados.add(driver.nome());
                                break;
                            }
                            if (e.getMessage().contains("LOGIN necessário")) garantirTelaDeLogin(driver);
                            if ("pular".equals(aguardar(new Chamado("LOGIN", driver.nome(), "busca", e.getMessage())))) {
                                bloqueados.add(driver.nome());
                                break;
                            }
                        }
                    }
                    if (vagas == null) continue;
                    if (vagas.isEmpty()) registrar(driver.nome() + ": nenhuma vaga para \"" + termo.trim()
                            + "\" (o portal pode não ter essa categoria)");
                    int jaFeitas = 0;
                    for (Vaga v : vagas) {
                        if (!rodando || bloqueados.contains(driver.nome())) break;
                        String chave = ChaveVaga.de(v.url());
                        if (!vistas.add(chave) || feitas.contains(chave)) {
                            jaFeitas++;
                            continue;
                        }
                        if (novas >= max) break;
                        Vaga triada = triar(driver, v);
                        if (triada == null) continue; // descarte por código não gasta o limite: só as que vão para a IA contam
                        novas++;
                        processar(driver, triada);
                        int maxEnvios = kv.inteiro(KvRepo.CONFIG, "max_envios", 0);
                        if (maxEnvios > 0 && enviadas.get() >= maxEnvios) {
                            registrar("limite de " + maxEnvios + " envio(s) atingido — encerrando a sessão");
                            rodando = false;
                        }
                    }
                    if (jaFeitas > 0) registrar(driver.nome() + ": " + jaFeitas + " de " + vagas.size()
                            + " vaga(s) de \"" + termo.trim() + "\" já estavam no histórico e foram ignoradas");
                }
                if (recomecar) i--; // o mesmo portal de novo, agora no Firefox
            }
            registrar("✨ terminei — " + processadas.get() + " processadas · " + enviadas.get() + " enviadas · "
                    + puladas.get() + " puladas · " + erros.get() + " erros");
            if (rodando) aviso.fim(); // não toca se o usuário parou a sessão
        } catch (Exception e) {
            // parar() interrompe a thread: o driver JDBC/Selenium reclama disso, mas não é falha
            if (rodando) LoggerFactory.getLogger(Orquestrador.class).error("sessão interrompida", e);
            registrar(rodando ? "sessão interrompida: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName())
                    : "sessão parada pelo usuário");
        } finally {
            drivers.forEach(PortalDriver::fechar);
            navegador.fechar();
            this.navegador = null;
            if (navegadorFirefox != null) navegadorFirefox.fechar();
            navegadorFirefox = null;
            rodando = false;
        }
    }

    private void pular(Vaga v, String rotulo, String motivo) {
        candidaturas.gravar(v.portal(), v.empresa(), v.cargo(), v.url(), null, "pulada", motivo, v.descricao());
        puladas.incrementAndGet();
        aviso.pulada();
        EventoJson.vaga(v, "pulada", motivo);
        registrar("pulada", "vaga pulada: " + rotulo + " (" + motivo + ")", null);
    }

    /**
     * Detalha a vaga e aplica os descartes por código (título, cargo, idioma, recência, local, salário); devolve null se
     * ela foi pulada. Antes esses descartes gastavam o max_vagas do portal: no LinkedIn, 30 vagas de SAP/estágio/jovem
     * aprendiz esgotavam o limite e os termos seguintes nem eram buscados.
     */
    private Vaga triar(PortalDriver driver, Vaga vaga) {
        processadas.incrementAndGet();
        String rotulo = vaga.empresa() + " — " + vaga.cargo();
        registrar("encontrada", "vaga encontrada: " + rotulo, null);
        // título e cargo só olham o título: decidem antes de ler a descrição (no LinkedIn é uma requisição por vaga)
        Optional<String> peloTitulo = filtro.motivoCargo(vaga)
                .or(() -> filtro.motivoTitulo(vaga).filter(m -> !m.startsWith("júnior")));
        if (peloTitulo.isPresent()) {
            pular(vaga, rotulo, peloTitulo.get());
            return null;
        }
        Vaga v = driver.detalhar(vaga);
        // júnior permitida pela stack olha também a descrição: refaz com a vaga detalhada
        // recência, vaga em inglês e local claro (presencial/híbrido fora do Nordeste e MG) por código; o resto fica com a IA
        Optional<String> descarte = filtro.motivoTitulo(v).or(() -> filtro.motivoIdioma(v))
                .or(() -> filtro.motivoRecencia(v, LocalDate.now()))
                .or(() -> filtro.motivoLocal(v)).or(() -> filtro.motivoSalario(v));
        if (descarte.isPresent()) {
            pular(v, rotulo, descarte.get());
            return null;
        }
        return v;
    }

    private void processar(PortalDriver driver, Vaga v) {
        String rotulo = v.empresa() + " — " + v.cargo();
        Optional<Cv> cv = escolhaCv.escolher(v);
        JsonNode r = avaliar(v, rotulo);
        if (r == null) return; // a vaga não é gravada: entra de novo na próxima sessão
        if (!r.path("candidatar").asBoolean(false)) {
            pular(v, rotulo, "IA: " + r.path("motivo").asText("fora do perfil"));
            return;
        }
        String nomeCv = r.path("cv").asText("");
        if (!nomeCv.isBlank()) {
            Optional<Cv> atual = cv;
            cv = cvs.todos().stream().filter(c -> c.nome().equalsIgnoreCase(nomeCv)).findFirst().or(() -> atual);
        }
        if (cv.isEmpty()) {
            registrar("sem CV cadastrado — pare e importe os CVs");
            rodando = false;
            return;
        }
        long id = candidaturas.gravar(v.portal(), v.empresa(), v.cargo(), v.url(), cv.get().nome(), "pendente", "em andamento", v.descricao());
        registrar("aberta", "vaga aberta: " + rotulo + " · CV " + cv.get().nome(), null);
        // uma tentativa por rodada: repetir depois de um clique em "enviar" poderia candidatar duas vezes
        PortalDriver.Desfecho d;
        boolean pulouChamado = false;
        String ultimoMotivo = null;
        int repetidos = 0;
        String prefixo = null; // motivo de a vaga ser pulada sem a decisão do usuário
        situacoes.iniciarVaga();
        while (true) {
            try {
                d = driver.candidatar(v, cv.get(), kv.booleano(KvRepo.CONFIG, "dry_run", true), () -> rodando); // lê a cada tentativa: o checkbox vale na hora
            } catch (IaClient.IaIndisponivel e) {
                iaFalhou(rotulo, e); // para a sessão: a vaga fica pendente e entra de novo na próxima
                d = new PortalDriver.Desfecho(PortalDriver.Status.ERRO, "IA indisponível");
            } catch (Exception e) {
                d = new PortalDriver.Desfecho(PortalDriver.Status.ERRO, String.valueOf(e.getMessage()));
                // Firefox travado/morto (timeout de comando): fecha para a próxima vaga abrir um navegador novo
                if (e instanceof WebDriverException) driver.fechar();
            }
            if (d.status() != PortalDriver.Status.PRECISA_USUARIO || !rodando) break;
            // a mesma pendência de novo e de novo (resposta que nunca é aceita): pula a vaga em vez de travar a sessão
            repetidos = Objects.equals(d.motivo(), ultimoMotivo) ? repetidos + 1 : 0;
            ultimoMotivo = d.motivo();
            if (repetidos >= 1 && !pedeLogin(d.motivo())) {
                pulouChamado = true;
                prefixo = "pulada (pendência repetida): ";
                break;
            }
            boolean login = pedeLogin(d.motivo());
            // sem formulário possível em Pendências, chamar você não adianta: a vaga recomeçaria do zero e pararia no mesmo campo
            String semFormulario = ehLogin(d.motivo()) ? null : semFormulario(d.motivo());
            if (semFormulario != null) {
                pulouChamado = true;
                prefixo = semFormulario;
                break;
            }
            candidaturas.atualizarStatus(id, "aguardando_usuario", d.motivo());
            long pendencia = ehLogin(d.motivo()) ? 0
                    : situacoes.abrirPendencia(driver.nome(), d.motivo(), rotulo + "\n\n" + (v.descricao() == null ? "" : v.descricao()));
            String tipo = ehLogin(d.motivo()) ? "LOGIN" : pendencia > 0 ? "PENDENCIA" : "MANUAL";
            String motivo = d.motivo();
            if (pendencia > 0) motivo += " — escolha a resposta certa em Pendências; a vaga segue sozinha quando você salvar";
            if (tipo.equals("MANUAL")) motivo += " — resolva na janela do Firefox do robô e depois clique em Resolvido aqui no painel";
            if (login) {
                motivo += driver.pedeCaptcha()
                        ? " — o portal exige CAPTCHA: resolva e entre manualmente (marque \"lembrar-me\" para a sessão durar)"
                        : " — entre manualmente na janela do Firefox e clique em Resolvido";
            }
            if (login) garantirTelaDeLogin(driver);
            String decisao = aguardar(new Chamado(tipo, driver.nome(), rotulo, motivo), () -> { },
                    pendencia > 0 ? () -> situacoes.pendenciaFechada(pendencia)
                            : ehCaptcha(d.motivo()) ? () -> !driver.pedeCaptcha()
                            : () -> false);
            if ("pular".equals(decisao)) {
                pulouChamado = true;
                break;
            }
            registrar("retomando: " + rotulo);
        }
        candidaturas.gravarRespostas(id, situacoes.respondidas()); // o que foi perguntado e respondido fica no Histórico
        if (pulouChamado) {
            if (ehLogin(d.motivo())) {
                bloqueados.add(driver.nome());
                registrar(driver.nome() + " pulado nesta rodada");
                candidaturas.atualizarStatus(id, "aguardando_usuario", d.motivo());
            } else {
                candidaturas.atualizarStatus(id, "pulada",
                        (prefixo != null ? prefixo
                                : kv.booleano(KvRepo.CONFIG, "nao_interagir", false) ? "pulada (não interagir): "
                                : "pulada pelo usuário: ") + d.motivo());
                puladas.incrementAndGet();
                aviso.pulada();
                EventoJson.vaga(v, "pulada", d.motivo());
                registrar("pulada", "vaga pulada: " + rotulo + " (" + d.motivo() + ")", null);
            }
            return;
        }
        if (!rodando && d.status() == PortalDriver.Status.ERRO) {
            candidaturas.atualizarStatus(id, "pendente", "sessão parada");
            return;
        }
        switch (d.status()) {
            case ENVIADA -> {
                candidaturas.atualizarStatus(id, "enviada", d.motivo());
                enviadas.incrementAndGet();
                aviso.enviada();
                EventoJson.vaga(v, "cadastrado", d.motivo());
                registrar("preenchida", "vaga preenchida: " + rotulo, null);
                registrar("enviada", "vaga enviada com sucesso: " + rotulo, null);
            }
            case PRONTA_DRY_RUN -> {
                candidaturas.atualizarStatus(id, "dry_run", d.motivo());
                EventoJson.vaga(v, "cadastrado", "dry-run: " + d.motivo());
                registrar("preenchida", "vaga preenchida (dry-run, não enviada): " + rotulo, null);
            }
            case PRECISA_USUARIO -> {
                candidaturas.atualizarStatus(id, "aguardando_usuario", d.motivo());
                // só chega aqui se a sessão foi parada durante o chamado
                registrar("preciso de você: " + rotulo + " (" + d.motivo() + ")");
            }
            case PULADA -> {
                candidaturas.atualizarStatus(id, "pulada", d.motivo());
                puladas.incrementAndGet();
                aviso.pulada();
                EventoJson.vaga(v, "pulada", d.motivo());
                registrar("pulada", "vaga pulada: " + rotulo + " (" + d.motivo() + ")", null);
            }
            default -> {
                candidaturas.atualizarStatus(id, "erro", d.motivo());
                erros.incrementAndGet();
                EventoJson.vaga(v, "erro", d.motivo());
                registrar("erro", "erro ao enviar: " + rotulo, d.motivo());
            }
        }
    }

    /**
     * Pede à IA a avaliação da vaga (as tentativas e o fallback ficam no IaClient). Devolve null sem gravar a vaga, que
     * entra de novo na próxima sessão: IA fora do ar para a busca; resposta sem JSON válido pula só esta vaga.
     */
    private JsonNode avaliar(Vaga v, String rotulo) {
        try {
            return ia.conversarJson(AVALIA_SYSTEM, avaliaPedido(v));
        } catch (IaClient.IaIndisponivel e) {
            iaFalhou(rotulo, e);
            return null;
        } catch (RuntimeException e) {
            if (!rodando) return null; // parado pelo usuário
            puladas.incrementAndGet();
            registrar("pulada", "vaga pulada: " + rotulo + " (a IA não devolveu uma avaliação válida)", e.getMessage());
            return null;
        }
    }

    /** Todas as IAs falharam: para a busca, abre o alerta no painel e bipa. */
    private void iaFalhou(String rotulo, RuntimeException e) {
        if (!rodando) return; // parado pelo usuário
        rodando = false;
        alerta = "A IA parou de responder na vaga " + rotulo + " e a busca foi parada. Confira os provedores em Portais e IA.";
        registrar("erro", "IA indisponível — busca parada", e.getMessage());
        aviso.chamarUsuario();
    }

    private static void dormir(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final String AVALIA_SYSTEM = """
            Você avalia se uma vaga combina com o candidato, um dev backend/full stack sênior. Responda SOMENTE com JSON:
            {"candidatar": true|false, "cv": "nome exato de um dos CVs ou vazio", "motivo": "curto"}.
            Pule quando:
            - o cargo não é de desenvolvimento de software (professor, instrutor, coordenador/analista de infraestrutura,
              suporte, QA manual, dados/BI puro, vendas, produto). "Programador" de PCP, PCM, CNC, CAM, CLP, escala,
              produção ou manutenção industrial NÃO é desenvolvimento de software;
            - é estágio ou trainee;
            - é júnior e a linguagem principal não é Java, Python ou Go (júnior com Java, Python ou Go: pode, mesmo
              com 0 anos nessas linguagens nos FATOS DO CANDIDATO); pleno e sênior podem;
            - exige inglês falado (reuniões, entrevista, calls em inglês) ou é fora do Brasil; vaga paga em dólar/USD
              ou para empresa estrangeira (Strider, Micro1, Lemon.io, Turing e parecidas) conta como inglês falado;
            - a linguagem do título ou a principal da vaga tem 0 anos nos FATOS DO CANDIDATO (ex.: Rust), salvo a
              exceção do júnior acima e as STACKS ACEITAS do pedido;
            - o salário escrito na vaga é menor que R$ 2.000 por mês;
            - a stack principal está fora do perfil do currículo, salvo as STACKS ACEITAS do pedido;
            - o local não cabe na regra de MODALIDADE abaixo.
            STACKS ACEITAS: vaga cuja linguagem principal é uma delas pode em qualquer nível (júnior, pleno, sênior, tech
            lead), mesmo com poucos ou 0 anos nos FATOS DO CANDIDATO e sem os frameworks dela (Spring, Django, FastAPI...):
            nunca pule por falta de anos ou de experiência profissional nessas linguagens.
            """;

    private String avaliaPedido(Vaga v) {
        String descr = v.descricao() == null ? "" : v.descricao();
        return "VAGA: " + v.empresa() + " — " + v.cargo() + " (" + v.local() + ", " + v.modalidade() + ")\n"
                + (descr.length() > 4000 ? descr.substring(0, 4000) : descr)
                + "\n\nMODALIDADE: " + (filtro.somenteRemoto()
                        ? "somente remoto: pule vaga presencial ou híbrida, em qualquer cidade."
                        : Localidade.de(kv).regraParaPrompt())
                + "\n\nSTACKS ACEITAS: " + kv.get(KvRepo.PREF, "stacks_aceitas", FiltroVaga.STACKS_ACEITAS_PADRAO)
                + "\n\nPREFERÊNCIAS: " + kv.todos(KvRepo.PREF)
                + "\nCVs DISPONÍVEIS: " + Arrays.toString(cvs.todos().stream().map(Cv::nome).toArray())
                // sem os fatos, a IA pulava vaga por "falta Kubernetes" com Kubernetes avançado nos dados do candidato
                + "\n\nFATOS DO CANDIDATO (conhecimentos fora do currículo; valem sobre ele): "
                + cvContexto.dadosParaPrompt() // sem CPF, RG, filiação e nascimento
                + "\n\nCURRÍCULO:\n" + cvContexto.textoCvs();
    }
}
