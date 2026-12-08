package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

/**
 * "Pretensão salarial" da etapa Dados adicionais da Gupy: input com type="input" e máscara de R$. Cobre a máscara que
 * formata o inteiro ("R$ 6.000") e a que enche os centavos primeiro, e o botão "Enviar assim mesmo".
 */
class GupyReaisFirefoxTest {
    private static String pagina(String html) {
        return "data:text/html;charset=utf-8," + URLEncoder.encode(html, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static final String MASCARAS = "<script>"
            + "function dig(e){return e.value.replace(/\\D/g,'');}"
            + "document.getElementById('inteiro').addEventListener('input',function(){var d=dig(this);"
            + " this.value=d?'R$ '+Number(d).toLocaleString('pt-BR'):'';});"
            + "document.getElementById('centavos').addEventListener('input',function(){var d=dig(this);"
            + " this.value=d?'R$ '+(Number(d)/100).toLocaleString('pt-BR',{minimumFractionDigits:2}):'';});"
            + "</script>";

    @Test
    void preencheReaisNasDuasMascaras() {
        NavegadorFirefox nav = new NavegadorFirefox();
        try {
            WebDriver d;
            try {
                d = nav.driver();
            } catch (IllegalStateException e) {
                Assumptions.abort("Firefox indisponível: " + e.getMessage());
                return;
            }
            d.get(pagina("<form>"
                    + "<label for=inteiro>Pretensão salarial</label>"
                    + "<input type=input id=inteiro placeholder='Ex: R$ 2.000,00'>"
                    + "<label for=centavos>Pretensão salarial</label>"
                    + "<input type=input id=centavos placeholder='Ex: R$ 2.000,00'>"
                    + "<label for=nome>Nome</label><input type=text id=nome>"
                    + "</form>" + MASCARAS));

            // o seletor do preenchimento acha o campo type="input"
            assertEquals(3, d.findElements(By.cssSelector(
                    "input[type=text],input[type=url],input[type=number],input[type=input],input:not([type]),textarea")).size());

            WebElement inteiro = d.findElement(By.id("inteiro"));
            WebElement centavos = d.findElement(By.id("centavos"));
            assertTrue(GupyDriver.mascaraDeReais(inteiro));
            assertTrue(!GupyDriver.mascaraDeReais(d.findElement(By.id("nome"))));

            GupyDriver.escreverReais(d, inteiro, 6000);
            assertEquals("R$ 6.000", inteiro.getAttribute("value"));
            GupyDriver.escreverReais(d, centavos, 6000);
            assertEquals("R$ 6.000,00", centavos.getAttribute("value"));

            d.get(pagina("<div role=dialog><p>Existem perguntas opcionais que não foram respondidas.</p>"
                    + "<button>Enviar assim mesmo</button><button>Voltar e responder</button></div>"));
            assertNotNull(GupyDriver.botaoVisivel(d, "Enviar assim mesmo"));
            assertNull(GupyDriver.botaoVisivel(d, "Salvar e continuar"));
        } finally {
            nav.fechar();
        }
    }
}
