package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Textos reais que a IA mandou e que o verificador tem que pegar. */
class ConferenciaTextoTest {
    private static final String CV = "Desenvolvedor PHP / Laravel | Hammer Consult 06/2023 - Atual. Kafka, comarcas de Minas Gerais."
            + " DigiFarmz 03/2021 - 04/2023, 1,5 milhão de hectares, 500 mil no Paraguai. Data Cempro Software 2017."
            + " Node.js, TypeScript, AWS. mais de 15 anos. GitHub Copilot, MCP.";

    @Test
    void pegaNumeroEPessoaInventados() {
        String t = "Sim, tenho experiência como coordenador de infraestrutura. Meu time atual tem 5 pessoas.";
        assertEquals(Set.of("5"), ConferenciaTexto.numerosInventados(t, CV));
    }

    @Test
    void pegaNomeProprioInventado() {
        String t = "Na DigiFarmz trabalhei com Kafka e no Banco Inter fiz o app de gamificação.";
        assertEquals(Set.of("Banco", "Inter"), ConferenciaTexto.nomesInventados(t, CV));
    }

    @Test
    void aceitaFatosDoCurriculoComGrafiaDiferente() {
        String t = "Hoje trabalho com PHP e Kafka na Hammer Consult. Antes, na Datacempro e na DigiFarmz, com Node.js e AWS.";
        assertTrue(ConferenciaTexto.nomesInventados(t, CV).isEmpty(), ConferenciaTexto.nomesInventados(t, CV).toString());
        assertTrue(ConferenciaTexto.numerosInventados("Mais de 15 anos, 1,5 milhão de hectares.", CV).isEmpty());
    }

    @Test
    void pegaRepeticaoDaPergunta() {
        String q = "Ao me cadastrar nesta vaga, estou ciente que os meus dados pessoais serão tratados conforme descrito";
        assertTrue(ConferenciaTexto.repetePergunta("Sim, estou ciente que os meus dados pessoais serão tratados conforme o aviso.", q));
        assertTrue(!ConferenciaTexto.repetePergunta("Sim, estou ciente.", q));
    }

    @Test
    void listaOsProblemasParaAReescrita() {
        List<String> p = ConferenciaTexto.problemas("Quero trabalhar na Acme porque domino Kafka!", "Por que você quer?", "Acme",
                CV + " Acme", false);
        assertTrue(p.contains("tirar \"domino\""), p.toString());
        assertTrue(p.contains("não citar o nome da empresa (Acme)"), p.toString());
        assertTrue(p.contains("sem travessão e sem exclamação"), p.toString());
    }
}
