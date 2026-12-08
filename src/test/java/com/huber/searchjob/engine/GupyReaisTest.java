package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** Valor em reais lido de campo com máscara e pretensão com os dois regimes. */
class GupyReaisTest {
    @Test
    void leValorDaMascara() {
        assertEquals(6000L, GupyDriver.lerReais("R$ 6.000,00"));
        assertEquals(60L, GupyDriver.lerReais("R$ 60,00"));
        assertEquals(6000L, GupyDriver.lerReais("6000"));
        assertEquals(0L, GupyDriver.lerReais("R$ 0,60"));
        assertNull(GupyDriver.lerReais("R$ "));
        assertNull(GupyDriver.lerReais(""));
    }

    @Test
    void pretensaoComOsDoisRegimesFicaInteira() {
        String pergunta = "3. Qual o valor da sua pretensão salarial CLT ou PJ? (Especificar o valor de cada modelo) *";
        String resposta = "CLT: R$ 6.000 / PJ: R$ 8.000";
        assertEquals(resposta, PortalWebDriver.ajustar(false, pergunta, resposta, null));
        // campo numérico só aceita um número: fica o primeiro
        assertEquals("6000", PortalWebDriver.ajustar(true, pergunta, resposta, null));
        // pergunta de um regime só: vale o valor daquele regime
        assertEquals("8.000", PortalWebDriver.ajustar(false, "Qual sua pretensão PJ?", resposta, null));
        assertEquals("6.000", PortalWebDriver.ajustar(false, "Qual sua pretensão CLT?", resposta, null));
    }
}
