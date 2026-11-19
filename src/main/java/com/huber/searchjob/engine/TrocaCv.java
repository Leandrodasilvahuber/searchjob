package com.huber.searchjob.engine;

import com.huber.searchjob.db.Cv;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

/**
 * Etapa "currículo" da candidatura (LinkedIn candidatura simplificada, Indeed): confere que o CV selecionado é o deste
 * sistema e troca antes de enviar. O SearchJob v2 e o SearchJob B usam as mesmas contas com CVs diferentes, então o
 * currículo que ficou marcado no portal pode ser o do outro. Não mexe no perfil do portal: só escolhe, na inscrição,
 * o arquivo certo (enviando o PDF se ele ainda não está na lista; em dry-run só registra que enviaria).
 */
final class TrocaCv {
    /** Resultado: {@code ok} false = não deu para garantir o CV certo (a vaga é pulada, nunca vai com o CV errado). */
    record Resultado(boolean ok, String mensagem) {
        static final Resultado NADA = new Resultado(true, null);
    }

    private TrocaCv() {}

    static Resultado garantir(WebDriver d, Cv cv, boolean dryRun) {
        List<WebElement> arquivos = d.findElements(By.cssSelector("input[type=file]"));
        if (arquivos.isEmpty() || !etapaDoCurriculo(d)) return Resultado.NADA;
        if (cv == null || cv.arquivoPdf() == null || !Files.isRegularFile(Path.of(cv.arquivoPdf())))
            return new Resultado(false, "etapa do currículo e o PDF do CV deste sistema não foi encontrado");
        Path pdf = Path.of(cv.arquivoPdf()).toAbsolutePath();
        String nome = pdf.getFileName().toString();
        WebElement item = itemDoArquivo(d, nome);
        if (item != null) {
            if (selecionado(item)) return Resultado.NADA;
            clicar(d, item);
            dormir(1200);
            item = itemDoArquivo(d, nome);
            if (item != null && selecionado(item)) return new Resultado(true, "CV trocado para " + nome);
            // o site não marca a seleção: só falha se outro PDF aparece como selecionado
            return outroSelecionado(d, nome) ? new Resultado(false, "não consegui selecionar o CV " + nome)
                    : new Resultado(true, "CV " + nome + " escolhido");
        }
        if (dryRun) return new Resultado(true, "dry-run: o CV " + nome + " não está na lista; enviaria o PDF");
        WebElement input = arquivos.stream().filter(TrocaCv::aceitaPdf).findFirst().orElse(arquivos.get(0));
        try {
            input.sendKeys(pdf.toString());
        } catch (WebDriverException e) {
            return new Resultado(false, "não consegui enviar o PDF do CV " + nome + ": " + e.getMessage());
        }
        for (int i = 0; i < 15; i++) {
            dormir(1000);
            item = itemDoArquivo(d, nome);
            if (item != null) {
                if (!selecionado(item)) clicar(d, item);
                return new Resultado(true, "CV " + nome + " enviado e selecionado");
            }
        }
        return new Resultado(false, "enviei o PDF " + nome + " mas ele não apareceu na lista de currículos");
    }

    /** A tela fala de currículo: o input de arquivo de outra etapa (foto, documento) não é o CV. */
    private static boolean etapaDoCurriculo(WebDriver d) {
        try {
            String t = Texto.normalizar(d.findElement(By.tagName("body")).getText());
            return t.contains("curricul") || t.contains("resume") || t.contains(" cv ");
        } catch (WebDriverException e) {
            return false;
        }
    }

    private static boolean aceitaPdf(WebElement e) {
        String a = String.valueOf(e.getAttribute("accept")).toLowerCase(Locale.ROOT);
        return a.equals("null") || a.isBlank() || a.contains("pdf");
    }

    /**
     * Elemento da lista que mostra exatamente este arquivo. Nome exato: "Leandro_Huber_CV.pdf" não pode casar com
     * "Leandro_Huber_cv_b.pdf" (o do outro sistema), nem o contrário.
     */
    static WebElement itemDoArquivo(WebDriver d, String nome) {
        Pattern exato = padraoExato(nome);
        WebElement melhor = null;
        for (WebElement e : d.findElements(By.xpath("//*[not(self::script) and not(self::style)]"
                + "[contains(translate(normalize-space(.),'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz'),'"
                + semExtensao(nome).toLowerCase(Locale.ROOT) + "')]"))) {
            try {
                String t = e.getText();
                if (t == null || t.length() > 300 || !exato.matcher(t).find() || !e.isDisplayed()) continue;
                melhor = e; // o XPath vem do mais externo ao mais interno: fica o menor que contém o nome
            } catch (WebDriverException ignorado) {
                // elemento trocado durante a leitura
            }
        }
        return melhor == null ? null : clicavel(d, melhor);
    }

    /** O nome com ou sem ".pdf", sem letra/número/sublinhado colado antes ou depois. */
    static Pattern padraoExato(String nome) {
        String base = Pattern.quote(semExtensao(nome));
        return Pattern.compile("(?i)(?<![\\p{L}\\p{N}_])" + base + "(\\.pdf)?(?![\\p{L}\\p{N}_])");
    }

    private static String semExtensao(String nome) {
        return nome.replaceFirst("(?i)\\.pdf$", "");
    }

    /** Sobe até o cartão/opção que se clica (label, radio, botão, cartão de documento). */
    private static WebElement clicavel(WebDriver d, WebElement e) {
        Object r = ((JavascriptExecutor) d).executeScript(
                "return arguments[0].closest('label,[role=radio],[role=option],[role=button],button,li,"
                        + "[class*=document-upload],[class*=resume],[data-testid*=resume]')||arguments[0];", e);
        return r instanceof WebElement w ? w : e;
    }

    /** Algum outro arquivo (".pdf"/".docx") da lista aparece como selecionado. */
    private static boolean outroSelecionado(WebDriver d, String nome) {
        Pattern exato = padraoExato(nome);
        for (WebElement e : d.findElements(By.xpath("//*[contains(.,'.pdf') or contains(.,'.PDF') or contains(.,'.docx')]"))) {
            try {
                String t = e.getText();
                if (t == null || t.length() > 300 || exato.matcher(t).find() || !e.isDisplayed()) continue;
                if (selecionado(clicavel(d, e))) return true;
            } catch (WebDriverException ignorado) {
                // elemento trocado durante a leitura
            }
        }
        return false;
    }

    static boolean selecionado(WebElement item) {
        try {
            for (String a : new String[] {"aria-checked", "aria-selected", "aria-pressed"})
                if ("true".equals(item.getAttribute(a))) return true;
            String classe = String.valueOf(item.getAttribute("class")).toLowerCase(Locale.ROOT);
            if (classe.contains("selected") || classe.contains("checked")) return true;
            for (WebElement r : item.findElements(By.cssSelector("input[type=radio],input[type=checkbox]")))
                if (r.isSelected()) return true;
            return false;
        } catch (WebDriverException e) {
            return false;
        }
    }

    private static void clicar(WebDriver d, WebElement e) {
        try {
            ((JavascriptExecutor) d).executeScript("arguments[0].scrollIntoView({block:'center'})", e);
            e.click();
        } catch (WebDriverException ex) {
            ((JavascriptExecutor) d).executeScript("arguments[0].click()", e);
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

    /** Para o teste: o nome do CV deste sistema casa com o texto da tela? */
    static boolean casa(String nome, String texto) {
        return padraoExato(nome).matcher(Optional.ofNullable(texto).orElse("")).find();
    }
}
