package com.huber.searchjob.engine;

import java.util.Locale;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

/** Apoio à tela de login do Firefox do robô: abre, confere a sessão e descreve a página. O login é feito pelo usuário. */
public final class TelaDeLogin {
    private TelaDeLogin() {}

    /** URL atual e mensagem de erro/aviso visível na página (para o log quando o login não confere). */
    public static String diagnostico(WebDriver d) {
        try {
            StringBuilder b = new StringBuilder("página: ").append(d.getCurrentUrl());
            for (WebElement e : d.findElements(By.cssSelector(
                    ".alert, .flash, [role=alert], .invalid-feedback, .error, .errors, .notice, #flash_alert"))) {
                String t = e.getText().trim();
                if (e.isDisplayed() && !t.isEmpty()) b.append(" · aviso: ").append(t.length() > 160 ? t.substring(0, 160) : t);
            }
            String corpo = d.findElement(By.tagName("body")).getText().toLowerCase();
            if (corpo.contains("captcha") || corpo.contains("verify you are human") || corpo.contains("verificação"))
                b.append(" · a página pede verificação/CAPTCHA");
            return b.toString();
        } catch (WebDriverException e) {
            return "página indisponível após o login";
        }
    }

    /**
     * Abre {@code url} (página da área logada) e confere se o portal mantém o navegador nela: deslogado, ele redireciona
     * para o login ou para a home. Espera até 5 s porque em SPAs (Gupy) o redirecionamento só vem depois do JS carregar.
     */
    public static Boolean ficaNaAreaLogada(WebDriver d, String url) {
        String alvo = url.replaceFirst("^https?://", "").replaceFirst("/$", "");
        try {
            d.get(url);
            for (int i = 0; i < 5; i++) {
                dormir(1000);
                String atual = String.valueOf(d.getCurrentUrl()).replaceFirst("^https?://", "");
                if (!atual.startsWith(alvo)) return false;
            }
            return true;
        } catch (WebDriverException e) {
            return null;
        }
    }

    /**
     * True se a aba aberta é uma tela de login (campo de senha visível, ou página de login/autorização do LinkedIn,
     * Google ou do portal): é o que precisa estar na frente do usuário quando ele é chamado para entrar.
     */
    public static boolean telaDeLogin(WebDriver d) {
        try {
            String url = String.valueOf(d.getCurrentUrl()).toLowerCase(Locale.ROOT);
            if (url.matches(".*(linkedin\\.com/(login|uas|oauth|checkpoint)|accounts\\.google\\.com|/signin|/sign-in|/login|/entrar).*"))
                return true;
            for (WebElement e : d.findElements(By.cssSelector("input[type=password]")))
                if (e.isDisplayed()) return true;
            return false;
        } catch (WebDriverException e) {
            return false;
        }
    }

    /** Elemento na tela e maior que um pixel de rastreio (o widget do CAPTCHA tem pelo menos uns 30 px). */
    static boolean visivelComTamanho(WebElement e) {
        try {
            if (!e.isDisplayed()) return false;
            var r = e.getRect();
            return r.getWidth() >= 30 && r.getHeight() >= 30;
        } catch (WebDriverException ex) {
            return false;
        }
    }

    /** Abre a tela de login do portal. Devolve false se o navegador falhou. */
    public static boolean abrirLogin(WebDriver d, String url) {
        try {
            d.get(url);
            dormir(3000); // SPAs (Gupy, Catho) desenham o formulário depois do JS
            return true;
        } catch (WebDriverException e) {
            return false;
        }
    }

    /** True quando a página (depois de enviar o login) mostra CAPTCHA/reCAPTCHA. */
    public static boolean pedeCaptcha(WebDriver d) {
        try {
            // reCAPTCHA v2, hCaptcha e Cloudflare Turnstile podem usar iframe ou um elemento da página. Só conta o que
            // está visível e com tamanho: o LinkedIn (reCAPTCHA Enterprise) e outros deixam um iframe 0x0 em toda tela de login
            if (d.findElements(By.cssSelector(
                    "iframe[src*='challenges.cloudflare.com'],"
                    + "iframe[src*='recaptcha'],"
                    + "iframe[src*='hcaptcha'],"
                    + "iframe[title*='challenge' i],"
                    + "iframe[title*='captcha' i],"
                    + ".cf-turnstile,[data-sitekey],[class*='g-recaptcha' i],[class*='h-captcha' i],"
                    + "#challenge-form,#challenge-running,#captcha,.captcha")).stream().anyMatch(TelaDeLogin::visivelComTamanho))
                return true;
            String titulo = Texto.normalizar(d.getTitle());
            if (titulo.contains("um momento") || titulo.contains("just a moment")
                    || titulo.contains("attention required") || titulo.contains("verify you are human")
                    || titulo.contains("captcha") || titulo.contains("nao sou um robo")
                    || titulo.contains("confirme que voce e humano") || titulo.contains("verificacao de seguranca")) return true;
            String t = Texto.normalizar(d.findElement(By.tagName("body")).getText());
            return t.contains("captcha") || t.contains("security check")
                    || t.contains("verify you are human") || t.contains("nao sou um robo")
                    || t.contains("confirme que voce e humano") || t.contains("verifique que voce e humano")
                    || t.contains("verificacao de seguranca") || t.contains("additional verification required");
        } catch (WebDriverException e) {
            return false;
        }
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
