package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.huber.searchjob.db.Cv;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;

/** "3. Gentileza, anexe o seu currículo atualizado. *": o PDF do CV vai para o input de arquivo escondido. */
class GupyAnexoFirefoxTest {
    @Test
    void anexaOCurriculo() throws Exception {
        // fora do /tmp: o Firefox snap não enxerga o /tmp do sistema
        Path pdf = Files.writeString(Files.createDirectories(Path.of("target/teste-anexo")).resolve("cv.pdf"), "%PDF-1.4 teste");
        NavegadorFirefox nav = new NavegadorFirefox();
        try {
            WebDriver d;
            try {
                d = nav.driver();
            } catch (IllegalStateException e) {
                Assumptions.abort("Firefox indisponível: " + e.getMessage());
                return;
            }
            d.get("data:text/html;charset=utf-8,<div><p>3. Gentileza, anexe o seu currículo atualizado. *</p>"
                    + "<p>Este arquivo será encaminhado à empresa sem nenhuma alteração.</p>"
                    + "<label><input type=file id=f style='display:none'><span>Adicionar arquivo</span></label>"
                    + "<p>Envie arquivos em formato PDF, JPG, JPEG ou PNG, com até 15MB.</p></div>");
            Cv cv = new Cv(1L, "CV", pdf.toString(), "", "");
            assertNull(GupyDriver.anexarCurriculo(d, cv));
            Object qtd = ((JavascriptExecutor) d).executeScript("return document.getElementById('f').files.length");
            assertEquals(1L, ((Number) qtd).longValue());
            assertEquals("cv.pdf", ((JavascriptExecutor) d).executeScript("return document.getElementById('f').files[0].name"));
            assertNull(GupyDriver.anexarCurriculo(d, cv)); // já anexado: não reenvia
            assertEquals(1, d.findElements(By.cssSelector("input[data-sj-anexo]")).size());
        } finally {
            nav.fechar();
        }
    }
}
