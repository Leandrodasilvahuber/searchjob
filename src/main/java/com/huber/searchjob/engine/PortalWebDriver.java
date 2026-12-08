package com.huber.searchjob.engine;

import com.huber.searchjob.db.CadastroRepo;
import com.huber.searchjob.db.Cv;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Keys;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.UnhandledAlertException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.WrapsDriver;

/**
 * Base dos portais que candidatam pelo Firefox seguindo um laço genérico:
 * detecta sucesso/login/CAPTCHA → preenche campos de texto via {@link SituacaoService} → clica no próximo botão.
 * Botões de "envio" encerram o fluxo: em dry-run o laço para antes de clicar neles.
 */
public abstract class PortalWebDriver implements PortalDriver {
    protected final NavegadorFirefox navegador;
    protected final SituacaoService situacoes;
    // HTTP/1.1: no HTTP/2 a conexão que travou (LinkedIn) continua sendo reusada e todas as buscas seguintes dão timeout
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NORMAL).build();

    protected PortalWebDriver(NavegadorFirefox navegador, SituacaoService situacoes) {
        this.navegador = navegador;
        this.situacoes = situacoes;
    }

    /** Botões que apenas avançam o fluxo (Continuar, Próximo...). */
    protected abstract String[] botoesAvanco();

    /** Botões que enviam a candidatura. */
    protected abstract String[] botoesEnvio();

    /** Trechos (sem acento, minúsculos) que confirmam a candidatura. */
    protected abstract String[] textosSucesso();

    /** Trechos que indicam candidatura já feita por esta conta. */
    protected String[] textosJaCandidatou() {
        return new String[] {"voce ja se candidatou", "candidatura ja enviada", "ja se candidatou"};
    }

    /** Trechos (sem acento, minúsculos) com que o portal avisa que esta conta não pode se candidatar à vaga. */
    protected String[] textosBloqueio() {
        return new String[0];
    }

    /** Ponto de extensão para casos próprios do portal (ex.: vaga externa). */
    /** Seletor do bloco com a descrição da vaga: a página inteira mistura o menu do portal em português com o texto da empresa. */
    protected String seletorDescricao() {
        return null;
    }

    /** Descrição da vaga em inglês (bloco próprio quando o portal tem, senão a página toda). */
    private boolean descricaoEmIngles(WebDriver d, String corpo) {
        if (Texto.emIngles(corpo)) return true;
        if (seletorDescricao() == null) return false;
        for (WebElement e : d.findElements(By.cssSelector(seletorDescricao())))
            if (Texto.emIngles(e.getText())) return true;
        return false;
    }

    /**
     * Abre a área logada e confere se o navegador ficou nela (endereço começando por {@code prefixoLogado}). Com o
     * desafio do Cloudflare ("não sou um robô") na frente, não dá para saber: devolve false para o Orquestrador abrir o
     * login e chamar você com o motivo CAPTCHA. A página do desafio mantém a URL e antes contava como "logado".
     */
    protected Boolean logadoPassandoDesafio(String prefixoLogado) {
        try {
            WebDriver d = navegador.driver();
            abrirComPrazo(d, paginaLogada());
            if (!esperarDesafioPassar(d)) return false;
            for (int i = 0; i < 5; i++) {
                pausa(1000);
                if (!String.valueOf(d.getCurrentUrl()).startsWith(prefixoLogado)) return false;
            }
            return !desafio(d);
        } catch (WebDriverException e) {
            return null;
        }
    }

    /** Abre a tela de login com prazo curto de carregamento (a página do desafio pode nunca terminar de carregar). */
    protected boolean abrirLoginPassandoDesafio() {
        if (paginaLogin() == null) return false;
        try {
            abrirComPrazo(navegador.driver(), paginaLogin());
            pausa(3000);
            return true;
        } catch (WebDriverException e) {
            return false;
        }
    }

    /** Página com o desafio do Cloudflare/"não sou um robô" na frente (o checkbox fica num iframe, fora do texto). */
    protected static boolean desafio(WebDriver d) {
        try {
            if (!d.findElements(By.cssSelector("iframe[src*='challenges.cloudflare.com'], .cf-turnstile, #challenge-form, "
                    + "#challenge-running, iframe[src*='recaptcha'], iframe[src*='hcaptcha'], iframe[title*='challenge' i]")).isEmpty())
                return true;
            String titulo = Texto.normalizar(d.getTitle());
            if (titulo.contains("just a moment") || titulo.contains("um momento") || titulo.contains("attention required"))
                return true;
            return textoDeDesafio(Texto.normalizar(d.findElement(By.tagName("body")).getText()));
        } catch (WebDriverException e) {
            return false;
        }
    }

    /**
     * Desafio que pede ação (checkbox do reCAPTCHA v2, hCaptcha, Turnstile) visível na página. O selo do reCAPTCHA
     * invisível (v3, canto da tela) não conta: ele está em quase todo formulário e passa sozinho.
     */
    static boolean captchaVisivel(WebDriver d) {
        try {
            Object r = ((JavascriptExecutor) d).executeScript("""
                    return Array.prototype.some.call(document.querySelectorAll(
                      "iframe[src*='recaptcha'],iframe[src*='hcaptcha'],iframe[src*='challenges.cloudflare.com'],iframe[title*='challenge' i]"),
                      function(f){var s=f.src||'';if(s.indexOf('size=invisible')>=0)return false;
                        var r=f.getBoundingClientRect(),st=getComputedStyle(f);
                        return r.width>30&&r.height>30&&st.visibility!=='hidden'&&st.display!=='none'&&st.opacity!=='0';});""");
            return Boolean.TRUE.equals(r);
        } catch (WebDriverException e) {
            return false;
        }
    }

    /**
     * Impede a janela nativa de escolher arquivo: clicar num botão "Enviar currículo"/"Anexar" que dispara o
     * input file abre o seletor do sistema, que trava o Firefox inteiro até alguém fechar. O anexo do CV é feito
     * com sendKeys direto no input, que não passa por aqui. Vale até a página trocar: chame a cada passo.
     */
    static void bloquearJanelaDeArquivo(WebDriver d) {
        try {
            ((JavascriptExecutor) d).executeScript(BLOQUEAR_ARQUIVO);
        } catch (WebDriverException e) {
            // página trocando: o próximo passo instala de novo
        }
    }

    static final String BLOQUEAR_ARQUIVO = """
            if(!window.__sjArquivo){window.__sjArquivo=1;
              var ehArq=function(e){return e&&e.tagName==='INPUT'&&String(e.type).toLowerCase()==='file';};
              var P=HTMLInputElement.prototype,clk=P.click;
              P.click=function(){if(ehArq(this))return;return clk.apply(this,arguments);};
              if(P.showPicker){var sp=P.showPicker;P.showPicker=function(){if(ehArq(this))return;return sp.apply(this,arguments);};}
              document.addEventListener('click',function(e){var t=e.target;
                var l=t&&t.closest&&t.closest('label');
                if(ehArq(t)||(l&&ehArq(l.control)))e.preventDefault();},true);}""";

    static boolean textoDeDesafio(String corpo) {
        for (String s : new String[] {"captcha", "security check", "just a moment", "verify you are human",
                "nao sou um robo", "confirme que voce e humano", "verifique se voce e humano", "verifique que voce e humano",
                "verificacao de seguranca", "verificando se voce e humano", "additional verification required"})
            if (corpo.contains(s)) return true;
        return false;
    }

    /** O desafio do Cloudflare costuma passar sozinho em alguns segundos: espera até 15 s antes de chamar você. */
    protected static boolean esperarDesafioPassar(WebDriver d) {
        for (int i = 0; i < 15 && desafio(d); i++) pausa(1000);
        return !desafio(d);
    }

    /** Desafio que não passou sozinho no meio da candidatura: para e chama você. */
    protected Optional<Desfecho> desafioNaCandidatura(WebDriver d) {
        if (desafio(d) && !esperarDesafioPassar(d))
            return Optional.of(new Desfecho(Status.PRECISA_USUARIO, "CAPTCHA/verificação em " + nome() + " (\"não sou um robô\")"));
        return Optional.empty();
    }

    /**
     * {@code get} com prazo curto: a página do desafio pode nunca terminar de carregar e o padrão do Selenium (300 s)
     * travava a sessão a cada conferência. Estourado o prazo, segue com o que carregou.
     */
    protected static void abrirComPrazo(WebDriver d, String url) {
        var t = d.manage().timeouts();
        Duration antes = t.getPageLoadTimeout();
        t.pageLoadTimeout(Duration.ofSeconds(25));
        try {
            d.get(url);
        } catch (TimeoutException e) {
            // página ainda carregando (desafio/scripts): o que já está na tela é suficiente para conferir
        } finally {
            t.pageLoadTimeout(antes);
        }
    }

    protected Optional<Desfecho> casoEspecial(WebDriver d, String corpoNormalizado) {
        return Optional.empty();
    }

    /** Limite de requisições (429) e requisição pendurada (timeout) são intermitentes nas buscas públicas: espera e tenta de novo antes de falhar. */
    protected String get(String url) throws Exception {
        for (int tentativa = 1; ; tentativa++) {
            HttpResponse<String> r;
            try {
                r = http.send(HttpRequest.newBuilder(URI.create(url))
                        .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0")
                        .header("Accept-Language", "pt-BR,pt;q=0.9").timeout(Duration.ofSeconds(30)).build(),
                        HttpResponse.BodyHandlers.ofString());
            } catch (HttpTimeoutException e) {
                if (tentativa >= 3) throw e;
                pausa(3000L * tentativa);
                continue;
            }
            if (r.statusCode() == 404) return "";
            if (r.statusCode() == 429 && tentativa < 5) {
                pausa(5000L * tentativa);
                continue;
            }
            if (r.statusCode() / 100 != 2) throw new IllegalStateException(nome() + " busca HTTP " + r.statusCode());
            return r.body();
        }
    }

    /** Página que só abre logado (deslogado, o portal redireciona para fora dela); null se o portal não confere. */
    protected String paginaLogada() {
        return null;
    }

    @Override
    public Boolean logado() {
        return paginaLogada() == null ? null : TelaDeLogin.ficaNaAreaLogada(navegador.driver(), paginaLogada());
    }

    /** Tela de login do portal; null se o portal não tem (a busca e a candidatura não pedem conta). */
    protected String paginaLogin() {
        return null;
    }

    @Override
    public boolean abrirLogin() {
        return paginaLogin() != null && TelaDeLogin.abrirLogin(navegador.driver(), paginaLogin());
    }

    @Override
    public boolean telaDeLoginAberta() {
        return paginaLogin() == null || TelaDeLogin.telaDeLogin(navegador.driver());
    }

    @Override
    public boolean pedeCaptcha() {
        return TelaDeLogin.pedeCaptcha(navegador.driver());
    }

    @Override
    public String diagnostico() {
        return TelaDeLogin.diagnostico(navegador.driver());
    }

    /** Full search: a vaga com candidatura no site da empresa vai para a IA em vez de ser pulada; null = pula. */
    private AgenteExterno externo;
    /** Vaga cujo site da empresa está aberto: depois de um chamado ao usuário a candidatura continua nessa aba. */
    private String vagaNoSite;
    private String abaDoSite;

    /** Liga o Full search neste portal. */
    public void usarAgenteExterno(AgenteExterno agente) {
        this.externo = agente;
    }

    /** Log da sessão (troca de CV); null até o Orquestrador chamar {@link #observar}. */
    private Consumer<String> log;

    @Override
    public void observar(Consumer<String> log) {
        this.log = log;
        if (externo != null) externo.observar(log);
    }

    static final String MOTIVO_EXTERNA = "vaga externa (candidatura fora do portal)";

    @Override
    public Desfecho candidatar(Vaga vaga, Cv cv, boolean dryRun, BooleanSupplier continuar) {
        WebDriver d = navegador.driver();
        if (externo != null && vaga.url().equals(vagaNoSite) && abaDoSite != null && d.getWindowHandles().contains(abaDoSite)) {
            d.switchTo().window(abaDoSite); // retomando depois de um chamado: segue no site da empresa
            return noSiteDaEmpresa(d, vaga, cv, dryRun, continuar, false);
        }
        vagaNoSite = null;
        Desfecho r;
        try {
            r = fluxo(vaga, cv, dryRun, continuar);
        } catch (UnhandledAlertException e) {
            // ex.: "você será redirecionado ao sistema de seleção da empresa": vaga externa, não candidata por aqui
            String aviso = e.getAlertText() == null ? "" : e.getAlertText().strip();
            r = new Desfecho(Status.PULADA, MOTIVO_EXTERNA
                    + (aviso.isEmpty() ? "" : ": " + (aviso.length() > 120 ? aviso.substring(0, 120) : aviso)));
        }
        if (externo == null || r.status() != Status.PULADA || !r.motivo().startsWith("vaga externa")) return r;
        return noSiteDaEmpresa(d, vaga, cv, dryRun, continuar, true);
    }

    /**
     * Candidatura no site da empresa conduzida pela IA, a partir da página aberta (a vaga no portal, com o botão que leva
     * ao site, ou o próprio site). {@code nova}: começa do zero (esquece os passos de outra vaga).
     */
    protected Desfecho noSiteDaEmpresa(WebDriver d, Vaga vaga, Cv cv, boolean dryRun, BooleanSupplier continuar, boolean nova) {
        String site = d.getCurrentUrl();
        if (nova && CadastroRepo.dominio(site).endsWith("gupy.io")) {
            // o site da empresa é uma vaga da Gupy: o driver dela já conhece o formulário (a IA genérica se perde nas máscaras)
            Vaga naGupy = new Vaga(vaga.portal(), vaga.id(), vaga.empresa(), vaga.cargo(), site, vaga.local(),
                    vaga.modalidade(), vaga.publicada(), vaga.descricao());
            GupyDriver gupy = new GupyDriver(navegador, situacoes);
            Desfecho r = gupy.candidatar(naGupy, cv, dryRun, continuar);
            if (r.status() == Status.PRECISA_USUARIO && r.motivo().contains("login")) {
                // a sessão da Gupy caiu: é a conta da Gupy, não a deste portal (o Orquestrador abriria o login do portal errado)
                return new Desfecho(r.status(), AgenteExterno.motivo("a Gupy pediu login (" + r.motivo()
                        + "): entre na Gupy no Firefox e clique em Resolvido"));
            }
            return new Desfecho(r.status(), "Gupy: " + r.motivo());
        }
        if (nova) {
            externo.reiniciar();
            vagaNoSite = vaga.url();
        }
        for (int alerta = 0; ; alerta++) {
            try {
                Desfecho r = externo.candidatar(d, vaga, cv, dryRun, continuar);
                abaDoSite = d.getWindowHandle();
                return r;
            } catch (UnhandledAlertException e) {
                // alert() do site ("deseja sair?", "dados salvos"): aceita e segue de onde parou
                try {
                    d.switchTo().alert().accept();
                } catch (WebDriverException ignorado) {
                    // o alert já foi fechado
                }
                if (alerta >= 3) return new Desfecho(Status.PRECISA_USUARIO, AgenteExterno.motivo(
                        "o site abre avisos seguidos (" + e.getAlertText() + "): resolva no Firefox e clique em Resolvido"));
            }
        }
    }

    /** Deixa só a primeira aba (a do site da vaga anterior fica aberta depois de enviar). */
    protected static void fecharAbasExtras(WebDriver d) {
        List<String> abas = new ArrayList<>(d.getWindowHandles());
        for (int i = 1; i < abas.size(); i++) {
            d.switchTo().window(abas.get(i));
            d.close();
        }
        d.switchTo().window(abas.get(0));
    }

    /** Formulário de candidatura (janela aberta) escrito em inglês: a vaga é de empresa estrangeira, não se candidata. */
    private static boolean formularioEmIngles(WebDriver d) {
        for (WebElement j : d.findElements(By.cssSelector("dialog[open],[role=dialog],[role=alertdialog],.artdeco-modal,form")))
            if (j.isDisplayed() && Texto.emIngles(j.getText(), 5)) return true;
        // a moldura do portal é em português ("Candidate-se", "Voltar"): basta as perguntas da empresa estarem em inglês
        Object perguntas = ((JavascriptExecutor) d).executeScript(
                "var t=[];document.querySelectorAll('dialog[open] label,dialog[open] legend,[role=dialog] label,[role=dialog] legend,.artdeco-modal label,"
                        + ".artdeco-modal legend,form label,form legend').forEach(function(e){"
                        + "if(e.getClientRects().length)t.push(e.innerText);});return t.join(' ');");
        return perguntas != null && Texto.emIngles(perguntas.toString(), 4);
    }

    /** Abre a vaga e confere o domínio: a navegação vinda de outro portal às vezes não completa e deixa a página anterior em branco. */
    private void abrir(WebDriver d, String url) {
        String host = URI.create(url).getHost();
        for (int tentativa = 0; tentativa < 3; tentativa++) {
            d.get(url);
            pausa(2500);
            String atual = String.valueOf(d.getCurrentUrl());
            if (host == null || atual.contains(host.replaceFirst("^www\\.", ""))) return;
        }
    }

    /** Perguntas já respondidas na vaga atual: se o formulário volta ao início e repete uma, a vaga é pulada em vez de entrar em loop. */
    private final Set<String> perguntasDaVaga = new HashSet<>();

    private Desfecho fluxo(Vaga vaga, Cv cv, boolean dryRun, BooleanSupplier continuar) {
        WebDriver d = navegador.driver();
        perguntasDaVaga.clear();
        if (externo != null) fecharAbasExtras(d);
        abrir(d, vaga.url());
        String contexto = vaga.empresa() + " — " + vaga.cargo() + "\n" + vaga.descricao();
        String anterior = null;
        int parados = 0;
        boolean abriu = false;
        boolean clicouEnvio = false;
        for (int passo = 0; passo < 20 && continuar.getAsBoolean(); passo++) {
            String corpo = Texto.normalizar(d.findElement(By.tagName("body")).getText());
            if (passo == 0 && descricaoEmIngles(d, corpo)) return new Desfecho(Status.PULADA, "vaga em inglês");
            if (passo > 0 && formularioEmIngles(d)) return new Desfecho(Status.PULADA, "vaga em inglês");
            if (passo == 0) // ao abrir a vaga, qualquer aviso de candidatura existente é de antes desta execução
                for (String s : textosJaCandidatou())
                    if (corpo.contains(s)) return new Desfecho(Status.PULADA, "já candidatada nesta conta");
            for (String s : textosSucesso())
                if (corpo.contains(s)) return new Desfecho(Status.ENVIADA, s);
            for (String s : textosJaCandidatou())
                if (corpo.contains(s)) // depois do clique em Enviar, "candidatura enviada" é a confirmação deste envio
                    return clicouEnvio ? new Desfecho(Status.ENVIADA, s) : new Desfecho(Status.PULADA, "já candidatada nesta conta");
            for (String s : textosBloqueio()) {
                int i = corpo.indexOf(s);
                if (i >= 0) return new Desfecho(Status.PULADA, "portal não permite a candidatura: "
                        + corpo.substring(i, Math.min(corpo.length(), i + 100)));
            }
            if (corpo.contains("captcha") || corpo.contains("security check") || corpo.contains("just a moment")
                    || corpo.contains("verifique que voce e humano") || corpo.contains("verificacao de seguranca"))
                return new Desfecho(Status.PRECISA_USUARIO, "CAPTCHA/verificação em " + nome());
            // o checkbox "não sou um robô" fica num iframe, fora do texto: sem isto o robô seguia clicando em
            // "Enviar currículo" por baixo do desafio e abria a janela de escolher arquivo
            if (captchaVisivel(d)) {
                for (int i = 0; i < 15 && captchaVisivel(d); i++) pausa(1000);
                if (captchaVisivel(d))
                    return new Desfecho(Status.PRECISA_USUARIO, "CAPTCHA/verificação em " + nome() + " (\"não sou um robô\")");
            }
            bloquearJanelaDeArquivo(d);
            if (d.findElements(By.cssSelector("input[type=password]")).stream().anyMatch(WebElement::isDisplayed))
                return new Desfecho(Status.PRECISA_USUARIO, "login necessário em " + nome());
            Optional<Desfecho> especial = casoEspecial(d, corpo);
            if (especial.isPresent()) return especial.get();
            if (trocaCvNaInscricao()) { // o CV marcado no portal pode ser o do outro sistema: confere e troca
                TrocaCv.Resultado troca = TrocaCv.garantir(d, cv, dryRun);
                if (!troca.ok()) return new Desfecho(Status.PULADA, "CV: " + troca.mensagem());
                if (troca.mensagem() != null && log != null) log.accept(nome() + ": " + troca.mensagem());
            }

            Desfecho r = preencherCampos(d, contexto, cv, continuar);
            if (r != null) return r;

            WebElement envio = achar(d, botoesEnvio());
            // antes de abrir a candidatura, o botão de abertura vem primeiro: a página da vaga tem outros "Avançar" (galeria de fotos)
            WebElement abertura = !abriu && envio == null && !formularioAberto(d) ? achar(d, botoesAbertura()) : null;
            WebElement botao = envio != null ? envio : abertura != null ? abertura : achar(d, botoesAvanco());
            if (botao == null && clicouEnvio) { // a confirmação (toast/selo) pode chegar depois da leitura da página
                Optional<String> ok = confirmacao(d);
                if (ok.isPresent()) return new Desfecho(Status.ENVIADA, ok.get());
            }
            if (botao == null)
                return new Desfecho(Status.ERRO, "nenhum botão de avanço/envio encontrado (passo " + passo + ") · "
                        + TelaDeLogin.diagnostico(d) + " · botões visíveis: " + botoesVisiveis(d)
                        + " · captura=" + GupyDriver.capturar(d));
            if (envio != null && dryRun)
                return new Desfecho(Status.PRONTA_DRY_RUN, "dry-run: formulário pronto, não enviado");
            if (ehAbertura(d, botao)) {
                // o botão que abre o formulário de novo: o modal não tinha botão de avanço conhecido e voltaria ao início
                if (abriu) return new Desfecho(Status.PULADA, "formulário volta ao início (nenhum botão de avanço conhecido) · botões visíveis: "
                        + botoesVisiveis(d));
                abriu = true;
                if (!abrirFormulario(d))
                    return new Desfecho(Status.PULADA, "o botão de candidatura não abriu o formulário · botões visíveis: " + botoesVisiveis(d));
                pausa(1000);
                continue;
            }
            if (envio != null) clicouEnvio = true;
            // botão no rodapé de um modal pode estar fora da área visível: rola até ele antes de clicar
            ((JavascriptExecutor) d).executeScript(
                    "arguments[0].scrollIntoView({block:'center'});arguments[0].click()", botao);
            pausa(2500);
            String assinatura = d.getCurrentUrl() + "|" + d.findElement(By.tagName("body")).getText().hashCode();
            parados = assinatura.equals(anterior) ? parados + 1 : 0;
            anterior = assinatura;
            if (parados >= 3)
                return new Desfecho(Status.ERRO, "sem progresso: o botão não avança (campo obrigatório sem resposta?) · "
                        + TelaDeLogin.diagnostico(d) + " · botões visíveis: " + botoesVisiveis(d) + " · captura="
                        + GupyDriver.capturar(d) + " · texto: " + resumo(d));
        }
        return new Desfecho(Status.ERRO, "fluxo não terminou em 20 passos · botões visíveis: " + botoesVisiveis(d) + " · " + resumo(d));
    }

    /** Espera até ~8 s por um texto de sucesso ou de candidatura feita depois do clique em enviar. */
    private Optional<String> confirmacao(WebDriver d) {
        for (int espera = 0; espera < 4; espera++) {
            pausa(2000);
            String corpo = Texto.normalizar(d.findElement(By.tagName("body")).getText());
            for (String s : textosSucesso()) if (corpo.contains(s)) return Optional.of(s);
            for (String s : textosJaCandidatou()) if (corpo.contains(s)) return Optional.of(s);
        }
        return Optional.empty();
    }

    private Desfecho preencherCampos(WebDriver d, String contexto, Cv cv, BooleanSupplier continuar) {
        for (WebElement el : d.findElements(By.cssSelector("input[type=text],input[type=email],input[type=tel],input[type=url],input[type=number],"
                + "input:not([type]),textarea"))) {
            try {
                if (!el.isDisplayed() || !el.isEnabled()) continue;
                String atual = el.getAttribute("value");
                if (atual != null && !atual.isBlank()) continue;
                String pergunta = rotuloDoCampo(d, el);
                if (pergunta.isBlank() || ehBusca(pergunta)) continue;
                boolean area = "textarea".equalsIgnoreCase(el.getTagName());
                if (Texto.perguntaEmIngles(pergunta)) return new Desfecho(Status.PULADA, "vaga em inglês: " + pergunta);
                if (!perguntasDaVaga.add(pergunta))
                    return new Desfecho(Status.PULADA, "formulário reinicia e repete a pergunta: " + pergunta);
                var res = situacoes.resolver(nome(), pergunta, contexto, cv, area, limiteDoCampo(el, pergunta), continuar);
                switch (res.tipo()) {
                    case SENSIVEL -> {
                        return new Desfecho(Status.PRECISA_USUARIO, "dado sensível: " + pergunta);
                    }
                    case SEM_RESPOSTA -> {
                        return new Desfecho(Status.PRECISA_USUARIO, "sem resposta para: " + pergunta);
                    }
                    default -> {
                        String valor = ajustar(el, pergunta, res.resposta());
                        if (ehLocalidade(pergunta)) escolherLocalidade(d, el, valor);
                        else {
                            el.sendKeys(valor);
                            escolherSugestao(d, el);
                            caberNoContador(el, pergunta, valor);
                        }
                    }
                }
            } catch (StaleElementReferenceException e) {
                return null; // a página mudou; o laço principal reavalia
            }
        }
        return Radios.preencher(d, situacoes, nome(), contexto, cv, continuar, perguntasDaVaga);
    }

    /** Restrição do campo em linguagem para a IA: só número, e/ou máximo de caracteres; null quando não há. */
    static String limiteDoCampo(WebElement el, String pergunta) {
        return limite(campoNumerico(el), pergunta, String.valueOf(maxDoCampo(el)));
    }

    /** Texto do limite de tamanho; {@link SituacaoService#limiteCurto} lê o número de volta por ele. */
    static final String MAXIMO_ANTES = "no máximo ";
    static final String MAXIMO_DEPOIS = " caracteres";

    static String limite(boolean numerico, String pergunta, String maxlength) {
        StringBuilder sb = new StringBuilder();
        if (ehSalario(pergunta))
            sb.append("pretensão salarial: responda APENAS o valor mensal, sem R$, sem letras e sem texto (ex.: 10.000).");
        else if (ehNumerico(numerico, pergunta))
            sb.append("campo numérico: responda APENAS o número (anos: ex.: 5), sem a palavra anos, sem texto, unidade ou pontuação extra.");
        int max = maxlength(maxlength);
        if (max > 0 && sb.length() == 0)
            sb.append(MAXIMO_ANTES).append(max).append(MAXIMO_DEPOIS)
                    .append(" (contando espaços); escreva já neste tamanho, sem cortar frase no meio.");
        return sb.length() == 0 ? null : sb.toString();
    }

    /** type=number, inputmode numérico ou id "...-numeric" (LinkedIn): o campo só aceita algarismos. */
    private static boolean campoNumerico(WebElement el) {
        String tipo = String.valueOf(el.getAttribute("type")).toLowerCase(Locale.ROOT);
        String modo = String.valueOf(el.getAttribute("inputmode")).toLowerCase(Locale.ROOT);
        String id = String.valueOf(el.getAttribute("id")).toLowerCase(Locale.ROOT);
        return tipo.equals("number") || modo.equals("numeric") || modo.equals("decimal") || id.endsWith("-numeric");
    }

    /**
     * Tamanho máximo do campo: o maxlength ou, quando o portal só mostra um contador ("0/20" no LinkedIn), o número
     * depois da barra no texto perto do campo; 0 quando não há.
     */
    static int maxDoCampo(WebElement el) {
        int max = maxlength(el.getAttribute("maxlength"));
        if (max > 0 || !(el instanceof WrapsDriver w)) return max;
        try {
            Object r = ((JavascriptExecutor) w.getWrappedDriver()).executeScript(
                    "var p=arguments[0].parentElement;for(var i=0;i<4&&p;i++,p=p.parentElement){"
                            + "if(p.querySelectorAll('input,textarea,select').length>1)break;"
                            + "var m=(p.innerText||'').match(/(?:^|\\s)\\d+\\s*\\/\\s*(\\d+)(?:\\s|$)/);if(m)return m[1];}return null;", el);
            return r == null ? 0 : maxlength(r.toString());
        } catch (WebDriverException e) {
            return 0;
        }
    }

    static boolean citaOsDoisRegimes(String texto) {
        String n = " " + Texto.normalizar(texto) + " ";
        return n.contains(" clt ") && n.contains(" pj ");
    }

    static boolean ehSalario(String pergunta) {
        String n = Texto.normalizar(pergunta);
        return n.contains("salari") || n.contains("pretensao") || n.contains("remuneracao") || n.contains("salary")
                || n.contains("expectativa de ganho") || n.contains("compensation");
    }

    private static boolean ehNumerico(boolean numerico, String pergunta) {
        String n = Texto.normalizar(pergunta);
        return numerico || n.contains("quantos anos") || n.contains("anos de") || n.contains("anos com") || n.contains("em anos")
                || n.contains("tempo de experiencia") || n.contains("quanto tempo") || n.contains("how many years")
                || n.contains("years of") || n.contains("years with") || n.contains("in years") || n.startsWith("how long");
    }

    private static int maxlength(String maxlength) {
        try {
            return maxlength == null ? 0 : Integer.parseInt(maxlength.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Rede de segurança (a IA já recebe o limite): adapta a resposta ao campo: salário vira só o valor ("10.000", ou
     * "10000" em campo numérico); campo numérico recebe só o primeiro número; texto acima do tamanho máximo do campo é
     * cortado na última frase/palavra que cabe.
     */
    static String ajustar(WebElement el, String pergunta, String resposta) {
        int max = maxDoCampo(el);
        boolean numerico = campoNumerico(el);
        String r = ajustar(numerico, pergunta, resposta, max > 0 ? String.valueOf(max) : null);
        if (numerico) return r;
        // caixa de texto, ou campo com mínimo de caracteres (Catho: minlength=3 recusa "63"): número com unidade,
        // como uma pessoa escreve ("R$ 63 por hora", "10 anos")
        if ("textarea".equalsIgnoreCase(el.getTagName()) || r.length() < minDoCampo(el)) r = SituacaoService.comUnidade(pergunta, r);
        return r;
    }

    private static int minDoCampo(WebElement el) {
        try {
            return Integer.parseInt(String.valueOf(el.getAttribute("minlength")).trim());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    static String ajustar(boolean numerico, String pergunta, String resposta, String maxlength) {
        String r = resposta == null ? "" : resposta.trim();
        Long salario = ehSalario(pergunta) ? valorSalario(pergunta, r) : null;
        // "pretensão CLT ou PJ? (especifique cada um)" num campo de texto: a resposta com os dois valores fica inteira
        if (salario != null && !numerico && citaOsDoisRegimes(pergunta) && citaOsDoisRegimes(r)) salario = null;
        if (salario != null)
            r = numerico ? String.valueOf(salario) : String.format(Locale.forLanguageTag("pt-BR"), "%,d", salario);
        else if (ehNumerico(numerico, pergunta)) {
            var m = Pattern.compile("\\d+(?:[.,]\\d+)?").matcher(r);
            if (m.find()) r = m.group().replace(',', '.');
            else r = "0"; // "não tenho experiência..." num campo que só aceita número
        }
        int max = maxlength(maxlength);
        if (max > 0 && r.length() > max) {
            String corte = r.substring(0, max);
            int fim = Math.max(corte.lastIndexOf(". "), corte.lastIndexOf('.') == max - 1 ? max - 1 : -1);
            if (fim > 0) corte = corte.substring(0, fim + 1);
            else if (corte.lastIndexOf(' ') > 0) corte = corte.substring(0, corte.lastIndexOf(' '));
            r = corte.trim();
        }
        return r;
    }

    private static final Pattern VALOR = Pattern.compile(
            "(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,\\d{1,2})?\\s*(k|mil)?\\b", Pattern.CASE_INSENSITIVE);

    /**
     * Valor mensal da resposta ("R$ 10.000,00/mês no modelo PJ" → 10000; "12k" → 12000). Se a pergunta cita PJ ou CLT
     * e a resposta traz os dois, vale o número que vem depois do regime perguntado. null quando não há valor.
     */
    static Long valorSalario(String pergunta, String resposta) {
        String n = Texto.normalizar(pergunta);
        String r = resposta.toLowerCase(Locale.ROOT);
        int inicio = 0;
        for (String regime : new String[] {"pj", "clt"}) {
            if (!(" " + n + " ").contains(" " + regime + " ")) continue;
            var m = Pattern.compile("\\b" + regime + "\\b").matcher(r);
            if (m.find()) inicio = m.start();
        }
        var m = VALOR.matcher(r);
        if (!m.find(inicio) && !m.find(0)) return null;
        long v = Long.parseLong(m.group(1).replace(".", ""));
        if (m.group(2) != null) v *= 1000;
        return v;
    }

    /** O contador "78/20" só aparece depois de digitar: se o texto passou do limite, apaga e escreve a versão que cabe. */
    private static void caberNoContador(WebElement el, String pergunta, String valor) {
        int max = maxDoCampo(el);
        if (max <= 0 || valor.length() <= max) return;
        el.sendKeys(Keys.chord(Keys.CONTROL, "a"), Keys.DELETE);
        el.sendKeys(ajustar(false, pergunta, valor, String.valueOf(max)));
    }

    static boolean ehLocalidade(String pergunta) {
        String n = Texto.normalizar(pergunta);
        return n.contains("cidade") || n.contains("localidade") || n.contains("location") || n.equals("city")
                || n.contains("(city)");
    }

    /**
     * Cidade com autocompletar: só vale a sugestão escolhida da lista ("Florianópolis, SC" digitado fica inválido).
     * Digita só o nome da cidade, tecla a tecla para disparar a busca, e clica na sugestão que contém a cidade.
     */
    private static void escolherLocalidade(WebDriver d, WebElement el, String valor) {
        String cidade = valor.split("[,\\-/]")[0].trim();
        el.clear();
        for (char c : cidade.toCharArray()) {
            el.sendKeys(String.valueOf(c));
            pausa(60);
        }
        String alvo = Texto.normalizar(cidade);
        for (int espera = 0; espera < 6; espera++) {
            pausa(700);
            for (WebElement o : d.findElements(By.cssSelector(
                    "[role=option],[role=listbox] li,.basic-typeahead__selectable,.search-typeahead-v2__hit"))) {
                try {
                    if (o.isDisplayed() && Texto.normalizar(o.getText()).contains(alvo)) {
                        o.click();
                        pausa(700);
                        return;
                    }
                } catch (WebDriverException e) {
                    // lista recriada enquanto digita: procura de novo
                }
            }
        }
        String auto = el.getAttribute("aria-autocomplete");
        if ("combobox".equals(el.getAttribute("role")) || (auto != null && !auto.isBlank() && !"none".equals(auto))) {
            el.sendKeys(Keys.ARROW_DOWN, Keys.ENTER); // lista sem texto legível: primeira sugestão
            pausa(700);
        } else { // campo de texto comum: Enter poderia enviar o formulário, então só preenche o valor inteiro
            el.clear();
            el.sendKeys(valor);
        }
    }

    /**
     * Campo com autocompletar (cidade/localidade do LinkedIn): o texto digitado só vale depois de escolher uma sugestão.
     * Clica na primeira opção da lista; sem lista visível, tenta seta para baixo + Enter.
     */
    private static void escolherSugestao(WebDriver d, WebElement el) {
        String role = String.valueOf(el.getAttribute("role"));
        String auto = el.getAttribute("aria-autocomplete");
        if (!"combobox".equals(role) && (auto == null || auto.isBlank() || "none".equals(auto))) return;
        pausa(1500);
        for (WebElement o : d.findElements(By.cssSelector("[role=listbox] [role=option],[role=option]"))) {
            try {
                if (o.isDisplayed()) {
                    o.click();
                    pausa(500);
                    return;
                }
            } catch (WebDriverException e) {
                // opção recriada: tenta a próxima
            }
        }
        el.sendKeys(Keys.ARROW_DOWN, Keys.ENTER);
        pausa(500);
    }

    /** Botões que abrem o formulário de candidatura (clicados uma vez por vaga); vazio = o portal não tem. */
    protected String[] botoesAbertura() {
        return new String[0];
    }

    /**
     * Clica no botão que abre a candidatura até o formulário aparecer: a página pode ter mais de um botão com o mesmo
     * texto (cabeçalho fixo e cartão da vaga) e o clique por JavaScript às vezes não abre o modal. Tenta cada um com
     * clique por JavaScript e depois clique real; se abrir em outra aba, passa para ela.
     */
    private boolean abrirFormulario(WebDriver d) {
        Set<String> abas = d.getWindowHandles();
        String url = d.getCurrentUrl();
        int campos = camposVisiveis(d);
        for (boolean real : new boolean[] {false, true}) {
            for (WebElement b : acharTodos(d, botoesAbertura())) {
                bloquearJanelaDeArquivo(d);
                try {
                    ((JavascriptExecutor) d).executeScript("arguments[0].scrollIntoView({block:'center'})", b);
                    if (real) b.click();
                    else ((JavascriptExecutor) d).executeScript("arguments[0].click()", b);
                } catch (WebDriverException e) {
                    continue; // botão coberto ou recriado: tenta o próximo
                }
                for (int espera = 0; espera < 5; espera++) {
                    pausa(1000);
                    for (String aba : d.getWindowHandles())
                        if (!abas.contains(aba)) {
                            d.switchTo().window(aba);
                            return true;
                        }
                    if (!url.equals(d.getCurrentUrl()) || formularioAberto(d) || camposVisiveis(d) > campos) return true;
                }
            }
        }
        return false;
    }

    /** Formulário que abre na própria página (sem modal nem troca de URL): aparecem campos novos. */
    private static int camposVisiveis(WebDriver d) {
        Object n = ((JavascriptExecutor) d).executeScript("return Array.prototype.filter.call("
                + "document.querySelectorAll('input:not([type=hidden]),textarea,select'),function(e){return e.offsetParent!==null;}).length;");
        return n instanceof Number x ? x.intValue() : 0;
    }

    private static boolean formularioAberto(WebDriver d) {
        return d.findElements(By.cssSelector("dialog[open],[role=dialog],.artdeco-modal,.jobs-easy-apply-modal")).stream()
                .anyMatch(PortalWebDriver::visivel);
    }

    private static boolean visivel(WebElement e) {
        try {
            return e.isDisplayed();
        } catch (WebDriverException x) {
            return false;
        }
    }

    private boolean ehAbertura(WebDriver d, WebElement botao) {
        String rot = Texto.normalizar(String.valueOf(((JavascriptExecutor) d).executeScript(
                "return arguments[0].innerText||arguments[0].getAttribute('aria-label')||''", botao)));
        for (String t : botoesAbertura()) if (rot.equals(Texto.normalizar(t))) return true;
        return false;
    }

    private static boolean ehBusca(String rotulo) {
        String n = Texto.normalizar(rotulo);
        return n.equals("buscar") || n.contains("pesquis") || n.contains("search");
    }

    /** Pergunta de um campo de texto; vazio faz o campo ser ignorado. */
    protected String rotuloDoCampo(WebDriver d, WebElement el) {
        return rotulo(d, el);
    }

    private static String rotulo(WebDriver d, WebElement el) {
        Object o = ((JavascriptExecutor) d).executeScript(
                "var e=arguments[0];var l=e.labels&&e.labels[0];if(l)return l.innerText;"
                        + "return e.getAttribute('aria-label')||e.getAttribute('placeholder')||"
                        + "(e.closest('label,div')?e.closest('label,div').innerText:'');", el);
        return o == null ? "" : o.toString().trim();
    }

    /** Fim do texto da página, para diagnosticar onde o fluxo travou. */
    private static String resumo(WebDriver d) {
        String t = d.findElement(By.tagName("body")).getText().replaceAll("\\s+", " ");
        return t.length() > 300 ? t.substring(t.length() - 300) : t;
    }

    /** Textos dos botões/links de ação visíveis, para diagnosticar uma página que o robô não entendeu. */
    static String botoesVisiveis(WebDriver d) {
        List<String> out = new ArrayList<>();
        for (WebElement b : d.findElements(By.cssSelector("button,a.btn,input[type=submit],[role=button]"))) {
            try {
                String t = b.getText().trim();
                if (b.isDisplayed() && !t.isEmpty() && out.size() < 12) out.add(t.length() > 40 ? t.substring(0, 40) : t);
            } catch (WebDriverException ignored) {
                // elemento trocado durante a leitura
            }
        }
        return out.toString();
    }

    /** Todos os botões visíveis com um dos textos, na ordem dos textos. */
    @SuppressWarnings("unchecked")
    private static List<WebElement> acharTodos(WebDriver d, String[] textos) {
        List<WebElement> botoes = d.findElements(By.cssSelector("button,a,input[type=submit],[role=button]"));
        List<Object> rotulos = (List<Object>) ((JavascriptExecutor) d).executeScript(
                "return arguments[0].map(function(e){return e.offsetParent===null||e.disabled?null:"
                        + "(e.innerText||e.getAttribute('aria-label')||e.value||'');});", botoes);
        List<WebElement> out = new ArrayList<>();
        for (String t : textos) {
            String alvo = Texto.normalizar(t);
            for (int i = 0; i < botoes.size() && i < rotulos.size(); i++) {
                Object rot = rotulos.get(i);
                if (rot != null && Texto.normalizar(rot.toString()).equals(alvo) && !out.contains(botoes.get(i))) out.add(botoes.get(i));
            }
        }
        return out;
    }

    /**
     * Primeiro botão visível e habilitado cujo texto bate com um dos alvos (na ordem dada). Lê o texto de todos os
     * botões numa única chamada ao navegador: um getText por elemento fica lento demais em páginas com centenas de botões.
     */
    @SuppressWarnings("unchecked")
    private static WebElement achar(WebDriver d, String[] textos) {
        // com o formulário aberto num modal, só valem os botões dele: a página atrás tem outros "Avançar" (galeria de fotos)
        List<WebElement> modal = d.findElements(By.cssSelector("dialog[open],[role=dialog],.artdeco-modal")).stream()
                .filter(PortalWebDriver::visivel).toList();
        List<WebElement> botoes = new ArrayList<>();
        for (WebElement m : modal) botoes.addAll(m.findElements(By.cssSelector("button,a.btn,input[type=submit],[role=button]")));
        if (botoes.isEmpty()) botoes = d.findElements(By.cssSelector("button,a.btn,input[type=submit],[role=button]"));
        List<Object> rotulos = (List<Object>) ((JavascriptExecutor) d).executeScript(
                "return arguments[0].map(function(e){var r=e.offsetParent===null||e.disabled?null:"
                        + "(e.innerText||e.getAttribute('aria-label')||e.value||'');return r;});", botoes);
        for (String t : textos) {
            String alvo = Texto.normalizar(t);
            for (int i = 0; i < botoes.size() && i < rotulos.size(); i++) {
                Object rot = rotulos.get(i);
                if (rot != null && Texto.normalizar(rot.toString()).equals(alvo)) return botoes.get(i);
            }
        }
        return null;
    }

    protected static void pausa(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SessaoParada();
        }
    }

    @Override
    public void fechar() {
        navegador.fechar();
    }
}
