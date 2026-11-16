package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** maxlength grande (textarea da Gupy) não desliga o teto de 300 caracteres; limite apertado ou numérico, sim. */
class LimiteCurtoTest {
    @Test
    void soLimiteApertadoSubstituiOTeto() {
        assertFalse(SituacaoService.limiteCurto(""));
        assertFalse(SituacaoService.limiteCurto(null));
        assertFalse(SituacaoService.limiteCurto(PortalWebDriver.limite(false, "Qual seu nível de conhecimento em IA?", "3000")));
        assertTrue(SituacaoService.limiteCurto(PortalWebDriver.limite(false, "Conte sobre você", "200")));
        assertTrue(SituacaoService.limiteCurto(PortalWebDriver.limite(true, "Quantos anos de PHP?", "")));
    }
}
