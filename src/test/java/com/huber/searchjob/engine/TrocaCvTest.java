package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TrocaCvTest {
    @Test
    void reconheceOCvDesteSistemaPeloNomeExato() {
        assertTrue(TrocaCv.casa("Leandro_Huber_CV.pdf", "Leandro_Huber_CV.pdf\nEnviado em 10/11/2026"));
        assertTrue(TrocaCv.casa("Leandro_Huber_CV.pdf", "leandro_huber_cv"));
        assertTrue(TrocaCv.casa("Leandro_Huber_cv_b.pdf", "Leandro_Huber_cv_b.pdf"));
    }

    @Test
    void naoConfundeComOCvDoOutroSistema() {
        // v2 = Leandro_Huber_CV.pdf, SearchJob B = Leandro_Huber_cv_b.pdf: um nome contém o outro
        assertFalse(TrocaCv.casa("Leandro_Huber_CV.pdf", "Leandro_Huber_cv_b.pdf"));
        assertFalse(TrocaCv.casa("Leandro_Huber_cv_b.pdf", "Leandro_Huber_CV.pdf"));
        assertFalse(TrocaCv.casa("Leandro_Huber_CV.pdf", "Currículo do Indeed"));
    }
}
