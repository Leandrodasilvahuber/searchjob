package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ComUnidadeTest {
    @Test
    void numeroSozinhoGanhaUnidade() {
        assertEquals("R$ 63 por hora", SituacaoService.comUnidade("Qual a sua pretensão hora de remuneração como PJ? *", "63"));
        assertEquals("10 anos", SituacaoService.comUnidade("Tem quantos anos de experiência em arquitetura de soluções?", "10"));
        assertEquals("1 ano", SituacaoService.comUnidade("Quantos anos de experiência com Java?", "1"));
        assertEquals("R$ 7.000", SituacaoService.comUnidade("Qual sua pretensão salarial?", "7.000"));
    }

    @Test
    void textoEOutrasPerguntasFicamIguais() {
        assertEquals("Imediata.", SituacaoService.comUnidade("Qual sua disponibilidade para início?", "Imediata."));
        assertEquals("3", SituacaoService.comUnidade("Quantas pessoas no time?", "3"));
        assertEquals("CLT: 7.000 / PJ: 10.000", SituacaoService.comUnidade("Pretensão CLT e PJ?", "CLT: 7.000 / PJ: 10.000"));
    }

    @Test
    void anoDoCalendarioNaoViraDuracao() {
        assertEquals("2015", SituacaoService.comUnidade("Ano de conclusão do curso", "2015"));
        assertEquals("2", SituacaoService.comUnidade("Em que ano do curso você está?", "2"));
        assertEquals("6 meses", SituacaoService.comUnidade("Há quanto tempo, em meses, usa Go?", "6"));
    }
}
