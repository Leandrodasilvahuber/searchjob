package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.huber.searchjob.db.KvRepo;
import org.junit.jupiter.api.Test;

/** excluir_titulos descarta pelo título, como palavra inteira e sem acento. */
class FiltroTituloTest {
    private static Vaga vaga(String cargo) {
        return new Vaga("Gupy", "1", "Acme", cargo, "https://x", "Brasil", "remote", null, "");
    }

    @Test
    void descartaTermoDoTitulo() {
        KvRepo kv = mock(KvRepo.class);
        when(kv.get(KvRepo.PREF, "excluir_titulos", "")).thenReturn("estagio,estagiario,jovem aprendiz,junior,jr");
        FiltroVaga f = new FiltroVaga(kv);
        assertEquals("título excluído (estagiario)", f.motivoTitulo(vaga("Estagiário")).orElse(""));
        assertEquals("título excluído (jovem aprendiz)", f.motivoTitulo(vaga("Programa Jovem Aprendiz - Sul")).orElse(""));
        when(kv.get(KvRepo.PREF, "junior_stacks", FiltroVaga.JUNIOR_STACKS_PADRAO)).thenReturn(FiltroVaga.JUNIOR_STACKS_PADRAO);
        assertEquals("júnior fora de Java/Python/Go (junior_stacks)", f.motivoTitulo(vaga("Backend PHP Jr | IBBA")).orElse(""));
        assertTrue(f.motivoTitulo(vaga("Backend Java/Kotlin Jr | IBBA")).isEmpty()); // júnior Java pode
        assertTrue(f.motivoTitulo(vaga("DEVELOPER JAVA (Pl, Sr & Spec)")).isEmpty());
        assertTrue(f.motivoTitulo(vaga("Desenvolvedor Full Stack Sênior")).isEmpty());
    }
}
