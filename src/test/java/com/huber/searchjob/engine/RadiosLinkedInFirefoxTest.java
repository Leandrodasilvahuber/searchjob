package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;

/**
 * LinkedIn: cada rádio tem como rótulo o texto da pergunta e o Yes/No só no aria-label do papel radio.
 * Antes a pergunta virava "Yes" e as duas opções eram a pergunta, e a resposta casava sempre com a primeira (Yes).
 */
class RadiosLinkedInFirefoxTest {
    private static final String Q = "Você tem experiência com VTEX?";

    @Test
    void opcoesRepetidas() {
        assertTrue(Radios.opcoesRepetidas(List.of(Q, Q)));
        assertFalse(Radios.opcoesRepetidas(List.of("Yes", "No")));
    }

    @Test
    void leAPerguntaEMarcaNo() {
        NavegadorFirefox nav = new NavegadorFirefox();
        try {
            WebDriver d;
            try {
                d = nav.driver();
            } catch (IllegalStateException e) {
                Assumptions.abort("Firefox indisponível: " + e.getMessage());
                return;
            }
            d.get("data:text/html;charset=utf-8,<fieldset>"
                    + "<div role=radio aria-label=Yes><input type=radio name=q1 id=a value=Yes><label for=a>" + Q + "</label></div>"
                    + "<div role=radio aria-label=No><input type=radio name=q1 id=b value=No><label for=b>" + Q + "</label></div>"
                    + "</fieldset>");
            SituacaoService svc = Mockito.mock(SituacaoService.class);
            Mockito.when(svc.resolver(ArgumentMatchers.eq("LinkedIn"),
                    ArgumentMatchers.eq(Q + " [opções: No | Yes]"), ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.anyBoolean(), ArgumentMatchers.any()))
                    .thenReturn(new SituacaoService.Resultado(SituacaoService.Tipo.APLICADA, "No", 1));
            assertNull(Radios.preencher(d, svc, "LinkedIn", "", null, () -> true));
            assertFalse(d.findElement(By.id("a")).isSelected());
            assertTrue(d.findElement(By.id("b")).isSelected());
            assertEquals("No", d.findElement(By.cssSelector("input:checked")).getAttribute("value"));
        } finally {
            nav.fechar();
        }
    }

    /** Markup real do LinkedIn (nov/2026): label vazio, pergunta no aria-label do input, Yes/No num <p> ao lado, sem value. */
    @Test
    void markupRealComTextoAoLado() {
        NavegadorFirefox nav = new NavegadorFirefox();
        try {
            WebDriver d;
            try {
                d = nav.driver();
            } catch (IllegalStateException e) {
                Assumptions.abort("Firefox indisponível: " + e.getMessage());
                return;
            }
            String op = "<div><div><div><input id=%s aria-label='" + Q + "' type=radio name=g><label for=%s></label></div>"
                    + "<div><p>%s</p></div></div></div>";
            d.get("data:text/html;charset=utf-8,<fieldset role=radiogroup><div>"
                    + String.format(op, "a", "a", "Yes") + String.format(op, "b", "b", "No") + "</div></fieldset>");
            SituacaoService svc = Mockito.mock(SituacaoService.class);
            Mockito.when(svc.resolver(ArgumentMatchers.eq("LinkedIn"),
                    ArgumentMatchers.eq(Q + " [opções: No | Yes]"), ArgumentMatchers.any(), ArgumentMatchers.any(),
                    ArgumentMatchers.anyBoolean(), ArgumentMatchers.any()))
                    .thenReturn(new SituacaoService.Resultado(SituacaoService.Tipo.APLICADA, "No", 1));
            assertNull(Radios.preencher(d, svc, "LinkedIn", "", null, () -> true));
            assertFalse(d.findElement(By.id("a")).isSelected());
            assertTrue(d.findElement(By.id("b")).isSelected());
        } finally {
            nav.fechar();
        }
    }
}
