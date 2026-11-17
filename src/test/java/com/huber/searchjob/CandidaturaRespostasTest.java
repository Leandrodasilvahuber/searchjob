package com.huber.searchjob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.huber.searchjob.db.CandidaturaRepo;
import com.huber.searchjob.db.CandidaturaRepo.Resposta;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Perguntas e respostas de cada candidatura, guardadas para o Histórico. */
@SpringBootTest
class CandidaturaRespostasTest extends BaseIT {
    @Autowired CandidaturaRepo candidaturas;

    @Test
    void guardaTrocaEApagaAsRespostasDaCandidatura() {
        long id = candidaturas.gravar("Gupy", "Acme", "Dev", "https://acme.gupy.io/jobs/777", "cv", "pendente", "em andamento");
        candidaturas.gravarRespostas(id, List.of(new Resposta("Pretensão salarial?", "9000", "automatica"),
                new Resposta("Por que a Acme?", null, "sem_resposta")));
        List<Resposta> rs = candidaturas.respostas().get(id);
        assertEquals(List.of("Pretensão salarial?", "Por que a Acme?"), rs.stream().map(Resposta::pergunta).toList());
        assertEquals("", rs.get(1).resposta(), "sem resposta vira texto vazio");

        candidaturas.gravarRespostas(id, List.of()); // tentativa que não chegou ao formulário: mantém o que já havia
        assertEquals(2, candidaturas.respostas().get(id).size());

        candidaturas.gravarRespostas(id, List.of(new Resposta("Pretensão salarial?", "9500", "usuario")));
        assertEquals(List.of(new Resposta("Pretensão salarial?", "9500", "usuario")), candidaturas.respostas().get(id));

        candidaturas.excluir(id);
        assertNull(candidaturas.respostas().get(id));
    }
}
