package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.huber.searchjob.db.KvRepo;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

/** FiltroVaga sem Spring nem banco: o KvRepo é simulado. */
class FiltroVagaUnitTest {
    private static final LocalDate HOJE = LocalDate.of(2026, 10, 16);
    private FiltroVaga filtro;

    @BeforeEach
    void prepara() {
        KvRepo kv = mock(KvRepo.class);
        when(kv.inteiro(anyString(), anyString(), ArgumentMatchers.anyInt())).thenReturn(14);
        filtro = new FiltroVaga(kv);
    }

    private static Vaga vaga(String cargo, String desc, LocalDate pub) {
        return new Vaga("Gupy", "1", "Acme", cargo, "https://x", "Brasil", "remote", pub, desc);
    }

    @Test
    void descartaPorRecenciaNoLimite() {
        assertTrue(filtro.motivoRecencia(vaga("Dev", "", HOJE.minusDays(14)), HOJE).isEmpty());
        assertTrue(filtro.motivoRecencia(vaga("Dev", "", HOJE.minusDays(15)), HOJE).isPresent());
        assertTrue(filtro.motivoRecencia(vaga("Dev", "", null), HOJE).isEmpty());
    }

    @Test
    void descartaVagaEscritaEmIngles() {
        String en = "We are looking for a developer to join our team. You will work with the product team and your experience "
                + "with React is a plus. This is a role for the best of the team and we are growing.";
        assertEquals(Optional.of("vaga em inglês"), filtro.motivoIdioma(vaga("Fullstack Engineer", en, HOJE)));
        String pt = "Buscamos uma pessoa desenvolvedora para a nossa equipe, com experiência em React e Node para atuar na vaga.";
        assertTrue(filtro.motivoIdioma(vaga("Desenvolvedor Fullstack", pt, HOJE)).isEmpty());
    }

    private static Vaga local(String local, String modalidade) {
        return new Vaga("Gupy", "1", "Acme", "Dev Full Stack", "https://x", local, modalidade, HOJE, "");
    }

    @Test
    void localPresencialEHibridoSoNoNordesteEMg() {
        assertTrue(filtro.motivoLocal(local("Porto Alegre Rio Grande do Sul Brasil", "on-site")).isPresent());
        assertTrue(filtro.motivoLocal(local("Belo Horizonte, MG", "presencial")).isEmpty());
        assertTrue(filtro.motivoLocal(local("Recife - PE", "presencial")).isEmpty());
        assertTrue(filtro.motivoLocal(local("Fortaleza, Ceará", "hybrid")).isEmpty());
        assertTrue(filtro.motivoLocal(local("Juiz de Fora", "presencial")).isEmpty());
        assertTrue(filtro.motivoLocal(local("São Paulo, SP", "presencial")).isPresent());
        assertTrue(filtro.motivoLocal(local("Salvador Bahia Brasil", "on-site")).isEmpty());
        assertTrue(filtro.motivoLocal(local("Belo Horizonte, Minas Gerais, Brasil (Híbrido)", "")).isEmpty());
        assertTrue(filtro.motivoLocal(local("Florianópolis - SC", "hybrid")).isPresent());
        assertTrue(filtro.motivoLocal(local("Campo Grande, Mato Grosso do Sul", "hybrid")).isPresent());
        assertTrue(filtro.motivoLocal(local("São Paulo, SP", "remote")).isEmpty());
        // sem estado ou sem modalidade: quem decide é a IA
        assertTrue(filtro.motivoLocal(local("Brasil", "on-site")).isEmpty());
        assertTrue(filtro.motivoLocal(local("Curitiba, PR", "")).isEmpty());
    }

    @Test
    void estadoPeloNomeMaisLongoOuSigla() {
        assertEquals("ms", Localidade.estado(" campo grande mato grosso do sul "));
        assertEquals("mt", Localidade.estado(" cuiaba mato grosso "));
        assertEquals("rs", Localidade.estado(" porto alegre rio grande do sul brasil "));
        assertEquals("ba", Localidade.estado(" salvador ba "));
        assertEquals(null, Localidade.estado(" brasil "));
    }
}
