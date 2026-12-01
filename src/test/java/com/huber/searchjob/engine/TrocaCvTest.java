package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TrocaCvTest {
    @Test
    void reconheceOCvDesteSistemaPeloNomeExato() {
        assertTrue(TrocaCv.casa("Fulano_Silva_CV.pdf", "Fulano_Silva_CV.pdf\nEnviado em 10/11/2026"));
        assertTrue(TrocaCv.casa("Fulano_Silva_CV.pdf", "fulano_silva_cv"));
        assertTrue(TrocaCv.casa("Fulano_Silva_cv_b.pdf", "Fulano_Silva_cv_b.pdf"));
    }

    @Test
    void naoConfundeComOCvDoOutroSistema() {
        // v2 = Fulano_Silva_CV.pdf, SearchJob B = Fulano_Silva_cv_b.pdf: um nome contém o outro
        assertFalse(TrocaCv.casa("Fulano_Silva_CV.pdf", "Fulano_Silva_cv_b.pdf"));
        assertFalse(TrocaCv.casa("Fulano_Silva_cv_b.pdf", "Fulano_Silva_CV.pdf"));
        assertFalse(TrocaCv.casa("Fulano_Silva_CV.pdf", "Currículo do Indeed"));
    }
}
