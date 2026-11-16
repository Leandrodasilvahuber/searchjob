package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PedeRgTest {
    @Test
    void reconheceRg() {
        assertTrue(SituacaoService.pedeRg("RG"));
        assertTrue(SituacaoService.pedeRg("RG*"));
        assertTrue(SituacaoService.pedeRg("Número do RG"));
        assertTrue(SituacaoService.pedeRg("Carteira de identidade"));
    }

    @Test
    void naoConfundeComOutrasPerguntas() {
        assertFalse(SituacaoService.pedeRg("Nome do pai"));
        assertFalse(SituacaoService.pedeRg("Cargo"));
        assertFalse(SituacaoService.pedeRg("Pretensão salarial"));
        assertFalse(SituacaoService.pedeRg("Organização"));
    }

    @Test
    void reconheceCpf() {
        assertTrue(SituacaoService.pedeCpf("CPF*"));
        assertTrue(SituacaoService.pedeCpf("Informe seu CPF"));
        assertFalse(SituacaoService.pedeCpf("RG"));
        assertFalse(SituacaoService.pedeRg("CPF"));
    }

    @Test
    void documentoDeOutraPessoaNaoEhODoCandidato() {
        assertFalse(SituacaoService.pedeRg("RG da mãe"));
        assertFalse(SituacaoService.pedeRg("Número do RG do responsável"));
        assertFalse(SituacaoService.pedeCpf("CPF do dependente"));
        assertFalse(SituacaoService.pedeCpf("CPF de quem indicou você"));
        assertTrue(SituacaoService.pedeDocumento("Informe seu CPF"));
        assertTrue(SituacaoService.pedeDocumento("RG"));
    }

    @Test
    void campoRgDaSolides() {
        assertTrue(Texto.contemPalavra("rg insira seu rg", "rg"));
        assertTrue(Texto.contemPalavra("other.rg null", "rg"));
        assertFalse(Texto.contemPalavra("other.organizacao cargo", "rg"));
    }
}
