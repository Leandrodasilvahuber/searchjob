package com.huber.searchjob.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.huber.searchjob.db.Cv;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Keys;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

/**
 * Gupy. Busca pela API pública (sem navegador, sem tokens). A candidatura roda no Firefox
 * seguindo o fluxo da skill: Continuar → Dados adicionais → perguntas → Apresente-se → Finalizar.
 */
public class GupyDriver implements PortalDriver {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String[] BOTOES = {"Finalizar candidatura", "Continuar", "Salvar e continuar", "Responder agora", "Próximo"};

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final NavegadorFirefox navegador;
    private final SituacaoService situacoes;
    private final boolean somenteRemoto;

    public GupyDriver(NavegadorFirefox navegador, SituacaoService situacoes) {
        this(navegador, situacoes, false);
    }

    /**
     * Com {@code somenteRemoto}, a busca pede só vagas remotas à API (workplaceType=remote): "programador" sem o
     * filtro traz ~480 vagas, quase todas presenciais (jovem aprendiz, PCP), e as remotas ficavam de fora do limite.
     */
    public GupyDriver(NavegadorFirefox navegador, SituacaoService situacoes, boolean somenteRemoto) {
        this.navegador = navegador;
        this.situacoes = situacoes;
        this.somenteRemoto = somenteRemoto;
    }

    @Override
    public String nome() {
        return "Gupy";
    }

    /** Deslogado, a área do candidato redireciona para /candidates/signin (a antiga login.gupy.io/candidates/applications agora redireciona para cá). */
    @Override
    public Boolean logado() {
        return TelaDeLogin.ficaNaAreaLogada(navegador.driver(), "https://portal.gupy.io/my/applications");
    }

    @Override
    public boolean abrirLogin() {
        return TelaDeLogin.abrirLogin(navegador.driver(), "https://login.gupy.io/candidates/signin");
    }

    @Override
    public boolean telaDeLoginAberta() {
        return TelaDeLogin.telaDeLogin(navegador.driver());
    }

    @Override
    public boolean pedeCaptcha() {
        return TelaDeLogin.pedeCaptcha(navegador.driver());
    }

    @Override
    public String diagnostico() {
        return TelaDeLogin.diagnostico(navegador.driver());
    }

    @Override
    public List<Vaga> buscar(String termo, int max) throws Exception {
        List<Vaga> out = new ArrayList<>();
        for (int offset = 0; offset < max; offset += 100) {
            String url = "https://portal.gupy.io/api/job-search/jobs?jobName="
                    + URLEncoder.encode(termo, StandardCharsets.UTF_8) + "&limit=100&offset=" + offset
                    + (somenteRemoto ? "&workplaceType=remote" : "");
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0").timeout(Duration.ofSeconds(30)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) throw new IllegalStateException("Gupy busca HTTP " + r.statusCode());
            JsonNode data = JSON.readTree(r.body()).path("data");
            if (!data.isArray() || data.isEmpty()) break;
            for (JsonNode j : data) {
                Vaga v = paraVaga(j);
                if (daGupy(v.url())) out.add(v);
            }
            if (data.size() < 100) break;
        }
        out.sort(Vaga.MAIS_RECENTE);
        return out.size() > max ? out.subList(0, max) : out;
    }

    /**
     * Só vagas em *.gupy.io. A busca também traz vagas do vaga-ja.com ("Vaga Já, da Gupy"): formulário anônimo, fora
     * da conta Gupy, que pode registrar a candidatura já no primeiro "Continuar" (inclusive em dry-run).
     */
    static boolean daGupy(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null && (host.equals("gupy.io") || host.endsWith(".gupy.io"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static Vaga paraVaga(JsonNode j) {
        LocalDate pub = null;
        try {
            pub = OffsetDateTime.parse(j.path("publishedDate").asText()).toLocalDate();
        } catch (Exception ignored) {
            // data ausente ou em outro formato: vaga fica sem data e passa na recência
        }
        String local = (txt(j, "city") + " " + txt(j, "state") + " " + txt(j, "country")).trim();
        return new Vaga("Gupy", txt(j, "id"), txt(j, "careerPageName"), txt(j, "name"),
                txt(j, "jobUrl"), local, txt(j, "workplaceType"), pub, txt(j, "description"));
    }

    /** Texto do campo, ou vazio quando ausente/null (asText devolveria "null"). */
    private static String txt(JsonNode j, String campo) {
        JsonNode n = j.path(campo);
        return n.isMissingNode() || n.isNull() ? "" : n.asText();
    }

    @Override
    public Desfecho candidatar(Vaga vaga, Cv cv, boolean dryRun, BooleanSupplier continuar) {
        WebDriver d = navegador.driver();
        String applyUrl = vaga.url().replaceFirst("/job/.*$", "") + "/candidates/jobs/" + vaga.id() + "/apply";
        d.get(applyUrl);
        pausa(2500);
        String contexto = vaga.empresa() + " — " + vaga.cargo() + "\n" + vaga.descricao();
        String anterior = null;
        int parados = 0;
        for (int passo = 0; passo < 25 && continuar.getAsBoolean(); passo++) {
            try {
                String assinatura = d.getCurrentUrl() + "|" + texto(d).hashCode();
                parados = assinatura.equals(anterior) ? parados + 1 : 0;
                anterior = assinatura;
                if (parados >= 3)
                    return new Desfecho(Status.ERRO, "sem progresso: o botão não avança a página (campo obrigatório sem resposta?) · "
                            + diagnosticoPagina(d));
                Desfecho fim = passo(d, vaga, cv, dryRun, continuar, contexto, passo);
                if (fim != null) return fim;
            } catch (StaleElementReferenceException e) {
                pausa(1000); // a página mudou no meio do passo: reavalia do começo
            }
        }
        return new Desfecho(Status.ERRO, "fluxo não terminou em 25 passos · " + diagnosticoPagina(d));
    }

    /** URL, botões visíveis e fim do texto da página, para entender onde o fluxo travou. */
    private static String diagnosticoPagina(WebDriver d) {
        try {
            StringBuilder botoes = new StringBuilder();
            for (WebElement b : d.findElements(By.tagName("button")))
                if (b.isDisplayed() && !b.getText().isBlank()) botoes.append('[').append(b.getText().trim()).append(b.isEnabled() ? "" : " (desabilitado)").append(']');
            int radios = d.findElements(By.cssSelector("input[type=radio]")).size();
            int marcados = d.findElements(By.cssSelector("input[type=radio]:checked")).size();
            String t = texto(d).replaceAll("\\s+", " ");
            return "url=" + d.getCurrentUrl() + " botões=" + botoes + " radios=" + marcados + "/" + radios
                    + " inválidos=" + camposInvalidos(d) + " captura=" + capturar(d)
                    + " texto=…" + (t.length() > 300 ? t.substring(t.length() - 300) : t);
        } catch (Exception e) {
            return "diagnóstico indisponível";
        }
    }

    /** Campos visíveis que o navegador/a página marcam como inválidos (obrigatórios vazios): é o que impede o "Salvar e continuar". */
    private static String camposInvalidos(WebDriver d) {
        try {
            Object o = ((JavascriptExecutor) d).executeScript(
                    "var r=[];document.querySelectorAll('input,select,textarea').forEach(function(e){"
                            + "if(e.type==='hidden'||e.type==='radio'&&e.checked)return;"
                            + "var inv=e.getAttribute('aria-invalid')==='true'||(e.required&&!e.value&&e.type!=='radio'&&e.type!=='checkbox')||(e.type==='checkbox'&&e.required&&!e.checked);"
                            + "if(!inv||e.getClientRects().length===0&&!(e.labels&&e.labels[0]&&e.labels[0].getClientRects().length))return;"
                            + "var l=(e.labels&&e.labels[0])?e.labels[0].innerText:(e.getAttribute('aria-label')||e.name||e.id);"
                            + "r.push(e.tagName.toLowerCase()+'['+(e.type||'')+']:'+String(l).trim().substring(0,80));});"
                            + "return r.join(' | ');");
            return o == null || o.toString().isBlank() ? "nenhum" : o.toString();
        } catch (Exception e) {
            return "indisponível";
        }
    }

    /** Foto da janela do robô no momento do erro, em data/erros (só a janela do Firefox dirigido, não a sua tela). Usada também pelos outros portais. */
    static String capturar(WebDriver d) {
        try {
            Path dir = Path.of("data", "erros");
            Files.createDirectories(dir);
            Path png = dir.resolve("gupy-" + System.currentTimeMillis() + ".png");
            Files.write(png, ((TakesScreenshot) d).getScreenshotAs(OutputType.BYTES));
            return png.toString();
        } catch (Exception e) {
            return "indisponível";
        }
    }

    /** Página "/reproved": a Gupy eliminou a candidatura por uma pergunta eliminatória ou pela triagem. Não é falha do robô. */
    private static Desfecho reprovada(String corpo) {
        String t = corpo.replaceAll("\\s+", " ");
        int i = t.indexOf("Pergunta eliminatória:");
        String pergunta = i < 0 ? "" : t.substring(i + 22, Math.min(t.length(), i + 22 + 200)).trim();
        return new Desfecho(Status.PULADA, "reprovado pelo Gupy" + (pergunta.isEmpty() ? " na triagem automática" : " · eliminatória: " + pergunta));
    }

    /** Um passo do formulário. Devolve o desfecho final, ou null para seguir ao próximo passo. */
    private Desfecho passo(WebDriver d, Vaga vaga, Cv cv, boolean dryRun, BooleanSupplier continuar, String contexto,
                           int passo) {
        {
            String corpo = texto(d);
            String url = d.getCurrentUrl();
            if (corpo.contains("Candidatura finalizada")) return new Desfecho(Status.ENVIADA, "Candidatura finalizada");
            if (jaCandidatou(corpo)) return new Desfecho(Status.PULADA, "já candidatada nesta conta");
            if (url.contains("/reproved")) return reprovada(corpo);
            // 404 da Gupy ("Ops! Não encontramos a página"): a vaga foi removida/encerrada depois de anunciada
            if (url.contains("/not-found") || corpo.contains("Não encontramos a página"))
                return new Desfecho(Status.PULADA, "vaga encerrada (a Gupy não encontrou a página da vaga)");
            if (paginaDeLogin(d, url))
                return new Desfecho(Status.PRECISA_USUARIO, "login necessário no Gupy");
            if (corpo.toLowerCase().contains("captcha") || corpo.contains("verificação de segurança"))
                return new Desfecho(Status.PRECISA_USUARIO, "CAPTCHA/verificação");

            Desfecho r = preencherCampos(d, vaga, contexto, cv, continuar);
            if (r != null) return r;

            // aviso "Existem perguntas opcionais que não foram respondidas... Deseja enviar assim mesmo?": as opcionais
            // ficam em branco de propósito. No dry-run para aqui: depois desse botão não dá para voltar nem editar.
            WebElement assimMesmo = botaoVisivel(d, "Enviar assim mesmo");
            if (assimMesmo != null) {
                if (dryRun)
                    return new Desfecho(Status.PRONTA_DRY_RUN, "dry-run: parou no aviso de perguntas opcionais (\"Enviar assim mesmo\"), não enviado");
                ((JavascriptExecutor) d).executeScript("arguments[0].click()", assimMesmo);
                pausa(2000);
                return null;
            }

            WebElement botao = null;
            for (int t = 0; t < 10 && botao == null; t++) {
                botao = proximoBotao(d);
                if (botao == null) {
                    fecharCookies(d);
                    pausa(1000); // o botão pode estar desabilitado enquanto a etapa carrega
                }
            }
            if (botao == null && d.getCurrentUrl().contains("/reproved")) return reprovada(texto(d));
            // o redirect para o 404 pode chegar só depois da primeira checagem
            if (botao == null && (d.getCurrentUrl().contains("/not-found") || texto(d).contains("Não encontramos a página")))
                return new Desfecho(Status.PULADA, "vaga encerrada (a Gupy não encontrou a página da vaga)");
            if (botao == null) return new Desfecho(Status.ERRO, "nenhum botão de avanço encontrado (passo " + passo + ") · " + diagnosticoPagina(d));
            if (botao.getText().trim().equals("Finalizar candidatura") && dryRun)
                return new Desfecho(Status.PRONTA_DRY_RUN, "dry-run: formulário completo, não enviado");
            ((JavascriptExecutor) d).executeScript("arguments[0].click()", botao);
            pausa(2000);
        }
        return null;
    }

    /** A página de uma vaga já candidatada não tem botão de avanço: avisa em vez disso. */
    static boolean jaCandidatou(String corpo) {
        String n = Texto.normalizar(corpo);
        return n.contains("voce ja se candidatou") || n.contains("ja se candidatou") || n.contains("candidatura ja enviada")
                || n.contains("candidatura enviada") || n.contains("voce ja participa") || n.contains("acompanhar candidatura");
    }

    /**
     * Página de login = caminho /login ou /signin, ou campo de senha visível. Não usa o texto "Entrar na sua conta":
     * ele aparece também no cabeçalho de páginas com a sessão já ativa (falso positivo que prendia a retomada).
     */
    private static boolean paginaDeLogin(WebDriver d, String url) {
        String caminho = URI.create(url).getPath();
        if (caminho != null && (caminho.contains("/login") || caminho.contains("/signin"))) return true;
        return d.findElements(By.cssSelector("input[type=password]")).stream().anyMatch(WebElement::isDisplayed);
    }

    /** Preenche campos vazios e habilitados usando o rótulo como pergunta. Devolve desfecho se precisar parar. */
    private Desfecho preencherCampos(WebDriver d, Vaga vaga, String contexto, Cv cv, BooleanSupplier continuar) {
        // type="input" não existe no HTML (o navegador trata como texto), mas é o que a Gupy usa na "Pretensão salarial"
        for (WebElement el : d.findElements(By.cssSelector(
                "input[type=text],input[type=email],input[type=tel],input[type=url],input[type=number],input[type=input],"
                + "input:not([type]),textarea"))) {
            if (!el.isDisplayed() || !el.isEnabled() || !valor(el).isBlank()) continue;
            String pergunta = rotulo(d, el);
            if (pergunta.isBlank()) continue;
            if (Texto.perguntaEmIngles(pergunta)) return new Desfecho(Status.PULADA, "vaga em inglês: " + pergunta);
            boolean area = "textarea".equalsIgnoreCase(el.getTagName());
            var res = situacoes.resolver("Gupy", pergunta, contexto, cv, area, PortalWebDriver.limiteDoCampo(el, pergunta), continuar);
            switch (res.tipo()) {
                case SENSIVEL -> {
                    return new Desfecho(Status.PRECISA_USUARIO, "dado sensível: " + pergunta);
                }
                case SEM_RESPOSTA -> {
                    return new Desfecho(Status.PRECISA_USUARIO, "sem resposta para: " + pergunta);
                }
                default -> {
                    String valor = PortalWebDriver.ajustar(el, pergunta, res.resposta());
                    Long reais = PortalWebDriver.ehSalario(pergunta) && mascaraDeReais(el)
                            ? PortalWebDriver.valorSalario(pergunta, valor) : null;
                    if (reais != null) escreverReais(d, el, reais);
                    else escrever(d, el, valor);
                }
            }
        }
        marcarAceites(d);
        Desfecho anexo = anexarCurriculo(d, cv);
        if (anexo != null) return anexo;
        return Radios.preencher(d, situacoes, "Gupy", contexto, cv, continuar);
    }

    /**
     * Aceite de termos/privacidade feito com {@code button[role=checkbox]} (Radix/shadcn, ex.: "Candidatura rápida" do
     * vaga-ja.com): não é input[type=checkbox], então {@link Checkboxes} não o via e o "Continuar" não avançava.
     */
    private static final String MARCAR_ACEITES = """
            var n=0;
            document.querySelectorAll('[role=checkbox][aria-checked=false]').forEach(function(b){
              if(!b.getClientRects().length||b.disabled)return;
              var l=b.id?document.querySelector('label[for="'+b.id+'"]'):null;
              var t=((l&&l.innerText)||(b.parentElement&&b.parentElement.innerText)||'').toLowerCase();
              if(/concordo|aceito|li e aceito|termos|privacidade/.test(t)){b.scrollIntoView({block:'center'});b.click();n++;}
            });
            return n;
            """;

    static void marcarAceites(WebDriver d) {
        try {
            ((JavascriptExecutor) d).executeScript(MARCAR_ACEITES);
        } catch (WebDriverException e) {
            // sem aceite na página ou ela mudou: o laço principal confere de novo
        }
    }

    /** Texto do bloco da pergunta em volta do input de arquivo (o input fica escondido atrás de "Adicionar arquivo"). */
    private static final String BLOCO_DO_ARQUIVO = """
            var a=arguments[0].parentElement;
            for(var i=0;i<8&&a;i++){var t=(a.innerText||'').trim();
              if(t.split('\\n').filter(function(s){return s.trim();}).length>=3)return t;a=a.parentElement;}
            return a?(a.innerText||''):'';
            """;

    /** Nome de arquivo já anexado no bloco ("curriculo.pdf"); "Formatos aceitos: PDF" não conta. */
    private static final Pattern ARQUIVO_ANEXADO = Pattern.compile("[\\w-]\\.(pdf|docx?)\\b");

    /**
     * Pergunta "anexe o seu currículo": a Gupy pede o PDF dentro do formulário e o botão não avança sem ele.
     * Anexa o CV escolhido; anexo obrigatório que não é currículo (foto, documento) vai para o usuário.
     */
    static Desfecho anexarCurriculo(WebDriver d, Cv cv) {
        JavascriptExecutor js = (JavascriptExecutor) d;
        for (WebElement el : d.findElements(By.cssSelector("input[type=file]"))) {
            try {
                Desfecho desfecho = anexarEm(js, el, cv);
                if (desfecho != null) return desfecho;
            } catch (StaleElementReferenceException e) {
                // o React redesenhou o formulário depois do upload anterior: o input antigo sumiu
            }
        }
        return null;
    }

    private static Desfecho anexarEm(JavascriptExecutor js, WebElement el, Cv cv) {
        boolean vazio = Boolean.TRUE.equals(js.executeScript(
                "return !arguments[0].getAttribute('data-sj-anexo')&&(!arguments[0].files||arguments[0].files.length===0)", el));
        if (!vazio) return null;
        String bloco = String.valueOf(js.executeScript(BLOCO_DO_ARQUIVO, el));
        if (bloco.contains("Candidatura finalizada")) return null;
        // normalizar() troca "." e "*" por espaço: nome de arquivo e asterisco se conferem no texto cru
        String cru = bloco.toLowerCase();
        String n = " " + Texto.normalizar(bloco) + " ";
        if (ARQUIVO_ANEXADO.matcher(cru).find()) return null;
        boolean curriculo = n.contains("curricul") || n.contains(" cv ") || n.contains(" resume ");
        if (!curriculo) {
            // o bloco pode trazer a pergunta vizinha: só o enunciado (primeira linha) diz se este anexo é obrigatório
            String enunciado = bloco.strip().split("\n", 2)[0];
            if (!enunciado.contains("*") && !Texto.normalizar(enunciado).contains("obrigatori")) return null; // opcional: deixa sem
            return new Desfecho(Status.PRECISA_USUARIO, "anexo pedido que não é currículo: " + bloco.replace('\n', ' ').trim());
        }
        if (cv == null || cv.arquivoPdf() == null || !Files.isRegularFile(Path.of(cv.arquivoPdf())))
            return new Desfecho(Status.PRECISA_USUARIO, "a vaga pede o currículo anexado e o PDF do CV não foi encontrado");
        js.executeScript("arguments[0].style.display='block';arguments[0].style.visibility='visible';"
                + "arguments[0].style.opacity=1;arguments[0].removeAttribute('hidden');"
                + "arguments[0].setAttribute('data-sj-anexo','1');", el);
        el.sendKeys(Path.of(cv.arquivoPdf()).toAbsolutePath().toString());
        pausa(3000); // upload para a Gupy
        return null;
    }

    /**
     * Escreve por JavaScript (setter nativo + eventos de input/change, que o React do Gupy enxerga): digitar tecla a tecla
     * com {@code sendKeys} chegou a levar 2 minutos numa página pesada. Se o valor não grudar, digita.
     */
    private static void escrever(WebDriver d, WebElement el, String valor) {
        // resposta curta: digita de verdade. Só o valor por JS ficava na tela sem o React registrar ("4" com "Obrigatório")
        if (valor.length() <= 120) {
            try {
                ((JavascriptExecutor) d).executeScript("arguments[0].scrollIntoView({block:'center'})", el);
                el.clear();
                el.sendKeys(valor);
                if (valor.equals(valor(el))) return;
            } catch (WebDriverException e) {
                // cai no JavaScript abaixo
            }
        }
        try {
            ((JavascriptExecutor) d).executeScript(
                    "var e=arguments[0];e.scrollIntoView({block:'center'});e.focus();"
                            + "var set=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value').set;set.call(e,arguments[1]);"
                            + "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));"
                            + "e.dispatchEvent(new FocusEvent('focusout',{bubbles:true}));", el, valor);
            if (valor.equals(valor(el))) {
                // uma tecla real (espaço + apagar) para o React do Gupy registrar o valor escrito por JS
                try {
                    el.sendKeys(" ", org.openqa.selenium.Keys.BACK_SPACE);
                } catch (WebDriverException e) {
                    // campo que não aceita teclado ("element not interactable"): o valor por JS já ficou
                }
                return;
            }
        } catch (WebDriverException e) {
            // cai no teclado abaixo
        }
        el.clear();
        el.sendKeys(valor);
    }

    /** Campo com máscara de dinheiro: o exemplo ("Ex: R$ 2.000,00") ou o valor já formatado trazem "R$". */
    static boolean mascaraDeReais(WebElement el) {
        return String.valueOf(el.getAttribute("placeholder")).contains("R$") || valor(el).contains("R$");
    }

    /**
     * Valor em reais num campo com máscara. Há máscaras que formatam o número inteiro ("6000" → "R$ 6.000,00") e outras
     * que enchem os centavos primeiro ("6000" → "R$ 60,00"): digita, confere o que ficou e, se virou centavos, digita de
     * novo com "00" no fim. Digitação de verdade: a máscara só reage a tecla.
     */
    static void escreverReais(WebDriver d, WebElement el, long reais) {
        ((JavascriptExecutor) d).executeScript("arguments[0].scrollIntoView({block:'center'})", el);
        String[] tentativas = {String.valueOf(reais), reais + "00"};
        for (String t : tentativas) {
            el.sendKeys(Keys.chord(Keys.CONTROL, "a"), Keys.DELETE);
            el.sendKeys(t);
            pausa(300);
            if (Long.valueOf(reais).equals(lerReais(valor(el)))) return;
        }
        // máscara desconhecida: escreve formatado, como uma pessoa
        escrever(d, el, String.format(Locale.forLanguageTag("pt-BR"), "%,d", reais));
    }

    /** "R$ 6.000,00" → 6000; "R$ 60,00" → 60; null se não houver número. */
    static Long lerReais(String texto) {
        String s = texto == null ? "" : texto.replaceAll("[^0-9,.]", "");
        if (s.isEmpty()) return null;
        int virgula = s.lastIndexOf(',');
        String inteiro = (virgula >= 0 ? s.substring(0, virgula) : s).replace(".", "").replace(",", "");
        if (inteiro.isEmpty()) return 0L;
        try {
            return Long.parseLong(inteiro);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Pergunta do campo: o label (mesmo curto, como "UF") se não for só uma dica ("Máx. 1000 caracteres"); senão sobe pelos
     * ancestrais, parando antes de um que contenha mais de um campo (para não pegar a pergunta de outro).
     */
    static String rotulo(WebDriver d, WebElement el) {
        Object o = ((JavascriptExecutor) d).executeScript(
                "var e=arguments[0];var dica=/^(m[aá]x\\.?|min\\.?|obrigat|opcional|\\*|\\d+\\s*\\/\\s*\\d+)|caracteres\\s*$/i;"
                        + "function bom(t,min){t=(t||'').trim();return t.length>=min&&!dica.test(t);}"
                        + "var l=e.labels&&e.labels[0];if(l&&bom(l.innerText,1))return l.innerText;"
                        + "var a=e.parentElement;for(var i=0;i<6&&a;i++){"
                        + "if(a.querySelectorAll('input:not([type=hidden]):not([type=radio]),textarea,select').length>1)break;"
                        + "var ls=a.innerText.split('\\n').map(function(s){return s.trim();}).filter(function(s){return bom(s,3);});"
                        + "if(ls.length)return ls[0];a=a.parentElement;}"
                        + "var p=e.closest('label,div');return p?p.innerText:'';", el);
        return o == null ? "" : o.toString().trim();
    }

    private static String valor(WebElement el) {
        String v = el.getAttribute("value");
        return v == null ? "" : v;
    }

    private static WebElement proximoBotao(WebDriver d) {
        for (String t : BOTOES) {
            WebElement b = botaoVisivel(d, t);
            if (b != null) return b;
        }
        return null;
    }

    /** Botão visível e habilitado com exatamente este texto (sem acento/caixa), ou null. */
    static WebElement botaoVisivel(WebDriver d, String texto) {
        String alvo = Texto.normalizar(texto);
        for (WebElement b : d.findElements(By.tagName("button"))) {
            if (b.isDisplayed() && b.isEnabled() && Texto.normalizar(b.getText()).equals(alvo)
                    && !"true".equals(b.getAttribute("aria-disabled"))) return b;
        }
        return null;
    }

    /** O banner de cookies pode cobrir a página e atrapalhar a etapa: recusa se estiver visível. */
    private static void fecharCookies(WebDriver d) {
        try {
            for (WebElement b : d.findElements(By.tagName("button")))
                if (b.isDisplayed() && Texto.normalizar(b.getText()).matches("reject all|rejeitar todos|recusar")) {
                    ((JavascriptExecutor) d).executeScript("arguments[0].click()", b);
                    return;
                }
        } catch (RuntimeException e) {
            // banner sumiu no meio: ignora
        }
    }

    private static String texto(WebDriver d) {
        return d.findElement(By.tagName("body")).getText();
    }

    private static void pausa(long ms) {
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
