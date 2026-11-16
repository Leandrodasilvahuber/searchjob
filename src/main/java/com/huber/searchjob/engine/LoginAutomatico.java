package com.huber.searchjob.engine;

import java.util.List;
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
        try {
            b.click(); // clique nativo: o botão social às vezes ignora o clique sintético
        } catch (WebDriverException e) {
            js.executeScript("arguments[0].click()", b); // coberto pelo banner de cookies: clique por JS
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
