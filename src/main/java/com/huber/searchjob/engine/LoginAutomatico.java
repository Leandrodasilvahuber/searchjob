package com.huber.searchjob.engine;

import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Keys;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

/**
 * Preenche o formulário de login aberto no Firefox do robô: usuário e senha na mesma página ou em duas etapas
 * (usuário → continuar → senha). Não resolve CAPTCHA nem confirmação no celular: aí o robô chama você.
 */
public final class LoginAutomatico {
    private static final String CAMPO_USUARIO = "input[type=email], input[autocomplete=username], input[name*=mail i], "
            + "input[name*=user i], input[name*=login i], input[id*=mail i], input[id*=user i], input[id*=login i], input[type=text]";
    private static final String CAMPO_SENHA = "input[type=password]";
    private static final String[] BOTOES_ENVIO = {"Entrar", "Acessar", "Fazer login", "Login", "Continuar", "Avançar",
            "Próximo", "Sign in", "Log in"};

    private static final String POST_DO_LINK = """
            var a=arguments[0],f=document.createElement('form');f.method='post';f.action=a.href;
            var t=document.querySelector('meta[name=csrf-token]'),p=document.querySelector('meta[name=csrf-param]');
            if(t){var i=document.createElement('input');i.type='hidden';i.name=p?p.content:'authenticity_token';i.value=t.content;f.appendChild(i);}
            document.body.appendChild(f);f.submit();
            """;

    private LoginAutomatico() {}

    /** Preenche e envia; true se enviou (não garante que o portal aceitou a senha). */
    public static boolean entrar(WebDriver d, String usuario, String senha) {
        WebElement campoUsuario = visivel(d, CAMPO_USUARIO);
        WebElement campoSenha = visivel(d, CAMPO_SENHA);
        if (campoUsuario == null && campoSenha == null) return false;
        if (campoUsuario != null) digitar(campoUsuario, usuario);
        if (campoSenha == null) { // duas etapas: avança e espera a senha aparecer
            enviar(d, campoUsuario);
            for (int i = 0; i < 20 && campoSenha == null; i++) {
                dormir(500);
                campoSenha = visivel(d, CAMPO_SENHA);
            }
            if (campoSenha == null) return false;
        }
        digitar(campoSenha, senha);
        lembrar(d);
        String url = d.getCurrentUrl();
        enviar(d, campoSenha);
        aguardarResposta(d, url);
        return true;
    }

    /**
     * Entra sozinho no portal, tela a tela: portal → "Entrar com LinkedIn" → login do LinkedIn (com o login do
     * .env, se a sessão do LinkedIn caiu) → "Permitir" → de volta ao portal. Portal com
     * {@link PortalDriver#loginSoPeloLinkedin()} (Sólides, ProgramaThor) nunca usa o e-mail/senha próprio; os outros
     * usam o login próprio do .env quando há. Para no CAPTCHA, na confirmação pelo celular ou na senha recusada.
     * {@code log} recebe (tipo, texto) de cada passo.
     */
    public static boolean entrarSozinho(PortalDriver driver, WebDriver d, Credenciais credenciais, BiConsumer<String, String> log) {
        boolean soLinkedin = driver.loginSoPeloLinkedin();
        int cliquesLinkedin = 0;
        for (int tela = 0; tela < 8; tela++) {
            String site = Credenciais.chaveDoSite(d.getCurrentUrl());
            boolean noLinkedin = "linkedin".equals(site);
            // no LinkedIn vale a checagem genérica: a do portal (ProgramaThor) toma o iframe oculto da tela de login por CAPTCHA
            if ((noLinkedin ? TelaDeLogin.pedeCaptcha(d) : driver.pedeCaptcha()) || pedeCelular(d)) break;
            Optional<Credenciais.Login> login = credenciais.de(site);
            boolean loginProprio = !soLinkedin && site != null && !noLinkedin && login.isPresent()
                    && !login.equals(credenciais.de("linkedin"));
            // portal só pelo LinkedIn: até 4 cliques, porque o ProgramaThor às vezes devolve "Invalid credentials" na
            // volta do LinkedIn sem motivo e entra na tentativa seguinte
            if (!noLinkedin && !loginProprio && cliquesLinkedin < (soLinkedin ? 4 : 1)
                    && (soLinkedin || credenciais.de("linkedin").isPresent()) && entrarComLinkedin(d)) {
                cliquesLinkedin++;
                log.accept("info", driver.nome() + ": cliquei em \"Entrar com LinkedIn\""
                        + (cliquesLinkedin > 1 ? " de novo (o portal recusou a volta do LinkedIn; tentativa " + cliquesLinkedin + ")" : ""));
                if (voltouLogado(driver, d, log)) return true;
                continue; // caiu na tela de login do LinkedIn: a próxima volta preenche
            }
            if (soLinkedin && !noLinkedin) { // nunca o e-mail/senha do portal
                log.accept("info", driver.nome() + (cliquesLinkedin > 0 ? ": o LinkedIn não entrou — " + TelaDeLogin.diagnostico(d)
                        : ": não achei o botão \"Entrar com LinkedIn\" — " + TelaDeLogin.diagnostico(d)));
                break;
            }
            if (noLinkedin && permitir(d)) { // primeira vez do portal na conta: o LinkedIn pede para autorizar
                log.accept("info", driver.nome() + ": autorizei o acesso no LinkedIn (\"Permitir\")");
                if (voltouLogado(driver, d, log)) return true;
                continue;
            }
            // ainda no LinkedIn sem formulário (redirecionando): espera, sem digitar nada
            if (noLinkedin && !TelaDeLogin.telaDeLogin(d)) {
                if (voltouLogado(driver, d, log)) return true;
                continue;
            }
            if (login.isEmpty() || !entrar(d, login.get().email(), login.get().senha())) break;
            log.accept("info", driver.nome() + ": entrei com o login do .env (" + site + ")");
            if (senhaRecusada(d)) {
                log.accept("erro", driver.nome() + ": senha recusada em " + site + " — confira o .env");
                return false;
            }
            if (pedeCelular(d)) {
                log.accept("info", driver.nome() + ": " + site + " pediu confirmação no celular");
                return false;
            }
            if (voltouLogado(driver, d, log)) return true;
        }
        return false;
    }

    /**
     * Depois do clique/envio: espera a volta do LinkedIn ao portal (até ~24 s) e só então confere o login. A conferência
     * navega, então só roda com a página parada (mesmo endereço em duas leituras, fora do callback): no meio do
     * retorno ela cancelava a autenticação e o portal voltava para o login. Na tela do LinkedIn (login ou "Permitir")
     * devolve false para o loop tratar.
     */
    private static boolean voltouLogado(PortalDriver driver, WebDriver d, BiConsumer<String, String> log) {
        String anterior = null;
        for (int i = 0; i < 12; i++) {
            String url = String.valueOf(d.getCurrentUrl());
            boolean parada = url.equals(anterior) && !url.contains("/callback") && !url.contains("/auth/");
            anterior = url;
            if (parada && url.contains("linkedin.com")) {
                if (TelaDeLogin.telaDeLogin(d)) return false;
            } else if (parada && !TelaDeLogin.telaDeLogin(d)) {
                if (!Boolean.TRUE.equals(driver.logado())) return false;
                log.accept("info", driver.nome() + ": logado");
                return true;
            } else if (parada && linkedinRecusado(d)) {
                return false; // de volta ao login do portal com a recusa na tela: não adianta esperar
            }
            dormir(2000);
        }
        return false;
    }

    /**
     * O portal voltou do LinkedIn para o próprio login avisando que não autenticou (ProgramaThor: "Invalid credentials").
     * Só vale em página carregada depois do clique: a anterior, que fica na tela enquanto o LinkedIn responde, pode
     * ainda mostrar a recusa da tentativa passada, e clicar de novo ali cancelaria a autenticação em andamento.
     */
    static boolean linkedinRecusado(WebDriver d) {
        try {
            if (Boolean.TRUE.equals(((JavascriptExecutor) d).executeScript(
                    "return document.body.hasAttribute('data-sj-antes-do-clique')"))) return false;
            String t = Texto.normalizar(d.findElement(By.tagName("body")).getText());
            return t.contains("nao foi possivel se autenticar com linkedin") || t.contains("could not authenticate you from linkedin");
        } catch (WebDriverException e) {
            return false;
        }
    }

    /** Tela de autorização do LinkedIn ("X quer acessar sua conta"): clica em "Permitir"; true se clicou. */
    static boolean permitir(WebDriver d) {
        if (!String.valueOf(d.getCurrentUrl()).contains("linkedin.com/oauth")) return false;
        for (WebElement b : d.findElements(By.cssSelector("button, input[type=submit]"))) {
            try {
                String t = Texto.normalizar(b.getText() + " " + b.getAttribute("value"));
                if (!b.isDisplayed() || !b.isEnabled() || !(" " + t + " ").matches(".* (permitir|allow) .*")) continue;
                b.click();
                dormir(4000);
                return true;
            } catch (WebDriverException ignorado) {
                // botão trocado/coberto: tenta o próximo
            }
        }
        return false;
    }

    /** Clica em "Entrar com LinkedIn" se a tela oferece (Sólides); true se clicou. */
    public static boolean entrarComLinkedin(WebDriver d) {
        JavascriptExecutor js = (JavascriptExecutor) d;
        // o botão "LinkedIn" fica abaixo do formulário (Gupy: "Ou entrar com"): rola a tela até o fim antes de procurar
        js.executeScript("window.scrollTo(0, document.body.scrollHeight)");
        dormir(1000);
        WebElement b = botaoSocial(d, "linkedin");
        if (b == null) return false;
        js.executeScript("arguments[0].scrollIntoView({block:'center'})", b);
        dormir(500);
        // marca a página de antes do clique: ela fica na tela até o LinkedIn responder (ver linkedinRecusado)
        js.executeScript("document.body.setAttribute('data-sj-antes-do-clique','1')");
        if ("post".equalsIgnoreCase(b.getAttribute("data-method"))) {
            // ProgramaThor: link que o JS da página transforma em POST; se esse JS ainda não carregou, o clique vira um
            // GET que o portal recusa e devolve para o login. Envia o POST direto, com o token da página.
            js.executeScript(POST_DO_LINK, b);
        } else {
            try {
                b.click(); // clique nativo: o botão social às vezes ignora o clique sintético
            } catch (WebDriverException e) {
                js.executeScript("arguments[0].click()", b); // coberto pelo banner de cookies: clique por JS
            }
        }
        dormir(6000);
        return true;
    }

    /** {usuário, senha} digitados agora nos campos visíveis, null onde não há; para salvar o login que você fez à mão. */
    public static String[] ler(WebDriver d) {
        try {
            return new String[] {valor(visivel(d, CAMPO_USUARIO)), valor(visivel(d, CAMPO_SENHA))};
        } catch (WebDriverException e) {
            return new String[] {null, null}; // a página trocou no meio da leitura (o formulário acabou de ser enviado)
        }
    }

    /** A tela mostra "usuário ou senha inválido" ou equivalente. */
    public static boolean senhaRecusada(WebDriver d) {
        try {
            String t = Texto.normalizar(d.findElement(By.tagName("body")).getText());
            return t.contains("senha invalid") || t.contains("senha incorret") || t.contains("invalid password")
                    || t.contains("incorrect password") || t.contains("invalid credentials") || t.contains("wrong password")
                    || t.contains("e mail e ou senha") || t.contains("usuario ou senha");
        } catch (WebDriverException e) {
            return false;
        }
    }

    /** Verificação do LinkedIn (checkpoint, "confira seu app") ou do Google no celular: só você confirma. */
    public static boolean pedeCelular(WebDriver d) {
        try {
            String url = String.valueOf(d.getCurrentUrl());
            if (url.contains("linkedin.com/checkpoint") || url.matches(".*accounts\\.google\\.com/.*challenge.*")) return true;
            String t = Texto.normalizar(d.findElement(By.tagName("body")).getText());
            return t.contains("check your linkedin app") || t.contains("verifique seu app") || t.contains("confira seu celular")
                    || t.contains("check your phone") || t.contains("verifique seu telefone") || t.contains("codigo de verificacao");
        } catch (WebDriverException e) {
            return false;
        }
    }

    /** Espera o portal responder ao envio (até 20 s): a página troca, o campo de senha some ou a senha é recusada. */
    private static void aguardarResposta(WebDriver d, String url) {
        dormir(2000);
        for (int i = 0; i < 18; i++) {
            try {
                if (!String.valueOf(d.getCurrentUrl()).equals(url) || visivel(d, CAMPO_SENHA) == null) break;
                if (senhaRecusada(d)) return;
            } catch (WebDriverException e) {
                break; // página trocando no meio da leitura
            }
            dormir(1000);
        }
        dormir(2000); // a página nova ainda grava o cookie da sessão
    }

    /** Marca "lembrar-me": sem isso o cookie de login some quando o Firefox do robô fecha. */
    private static void lembrar(WebDriver d) {
        for (WebElement c : d.findElements(By.cssSelector("input[type=checkbox]"))) {
            String id = (c.getAttribute("name") + " " + c.getAttribute("id")).toLowerCase();
            if (!id.contains("remember") && !id.contains("lembr") && !id.contains("manter") && !id.contains("keep")) continue;
            try {
                if (!c.isSelected()) ((JavascriptExecutor) d).executeScript("arguments[0].click()", c);
            } catch (WebDriverException ignorado) {
                // opcional: segue sem marcar
            }
        }
    }

    /** Botão de login social visível; ignora links de rodapé (nova aba, perfil da empresa, loja de apps). */
    private static WebElement botaoSocial(WebDriver d, String rede) {
        for (WebElement e : d.findElements(By.cssSelector("button,a,[role=button]"))) {
            try {
                String rotulo = (e.getText() + " " + e.getAttribute("aria-label") + " " + e.getAttribute("class")
                        + " " + e.getAttribute("title") + " " + e.getAttribute("data-testid")).toLowerCase();
                String href = String.valueOf(e.getAttribute("href")).toLowerCase();
                if (!rotulo.contains(rede) || !e.isDisplayed() || !e.isEnabled()) continue;
                if ("_blank".equals(e.getAttribute("target")) || href.matches(".*linkedin\\.com/(company|in|school)/.*")
                        || href.contains("play.google.com")) continue;
                return e;
            } catch (StaleElementReferenceException ignorado) {
                // elemento trocado durante a leitura
            }
        }
        return null;
    }

    private static String valor(WebElement e) {
        if (e == null) return null;
        String v = e.getAttribute("value");
        return v == null || v.isEmpty() ? null : v;
    }

    private static void digitar(WebElement campo, String texto) {
        campo.click();
        campo.clear();
        campo.sendKeys(texto);
    }

    private static void enviar(WebDriver d, WebElement campo) {
        WebElement botao = visivel(d, "button[type=submit], input[type=submit]");
        if (botao == null) {
            for (WebElement b : d.findElements(By.cssSelector("button, [role=button]"))) {
                if (!b.isDisplayed() || !b.isEnabled()) continue;
                String t = b.getText().trim();
                for (String alvo : BOTOES_ENVIO) if (t.equalsIgnoreCase(alvo)) botao = b;
                if (botao != null) break;
            }
        }
        if (botao != null) ((JavascriptExecutor) d).executeScript("arguments[0].click()", botao);
        else campo.sendKeys(Keys.ENTER);
    }

    private static WebElement visivel(WebDriver d, String css) {
        List<WebElement> todos = d.findElements(By.cssSelector(css));
        for (WebElement e : todos) if (e.isDisplayed() && e.isEnabled()) return e;
        return null;
    }

    private static void dormir(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SessaoParada();
        }
    }
}
