package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.huber.searchjob.db.KvRepo;
import org.junit.jupiter.api.Test;

/** Cargos de fora de software (PCP, CNC, CAM...) caem por código, com títulos reais da Catho e da Sólides. */
class FiltroCargoTest {
    private static Vaga vaga(String cargo) {
        return new Vaga("Catho", "1", "Acme", cargo, "https://x", "Brasil", "remote", null, "");
    }

    private static FiltroVaga filtro() {
        KvRepo kv = mock(KvRepo.class);
        when(kv.get(eq(KvRepo.PREF), anyString(), anyString())).thenAnswer(i -> i.getArgument(2));
        when(kv.get(KvRepo.PREF, "stack_proibida", "")).thenReturn(".net,csharp,c#,python");
        return new FiltroVaga(kv);
    }

    @Test
    void descartaCargosQueNaoSaoSoftware() {
        FiltroVaga f = filtro();
        for (String c : new String[] {"Programador de PCP", "Programador Cam", "PROGRAMADOR E OPERADOR CNC",
                "Programador de Escala", "Programador de PCM", "Soldador", "Engenharia de Dados",
                "Analista de Infraestrutura", "Técnico em Tecnologia da Informação", "Cientista de Dados Pleno",
                "Técnico planejamento programação e manutenção i", "Programador de frota", "Programador de Serviços",
                "Professor(a) de Programação - Técnico em Desenvolvimento de Sistemas", "Analista de Suporte N1/N2",
                "SUPERVISOR DE SERVIÇOS PROGRAMAÇÃO ", "Python Developer", "Desenvolvedor .NET Sênior",
                "Senior C# Developer", "Software Engineer (USD-based pay)"," Futures | Programa de Trainee da Softplan"})
            assertTrue(f.motivoCargo(vaga(c)).isPresent(), c);
    }

    @Test
    void mantemCargosDeDesenvolvimento() {
        FiltroVaga f = filtro();
        for (String c : new String[] {"Desenvolvedor", "Desenvolvedor(a) Fullstack (React | Java | Node.js)",
                "Pessoa Desenvolvedora Fullstack Node/React Especialista I", "Analista Desenvolvedor",
                "Engenheiro(a) de Software Full Stack Sênior", "Senior React Full-stack Developer",
                "Tech Lead Fullstack - Híbrido", "Arquiteto de Software", "Programador PHP Sênior",
                "Desenvolvedor(a) de Software - Armários Inteligentes", "Back-end Java Sênior",
                "Analista de Desenvolvimento de Sistemas SR", "Líder Técnico III (React/NodeJS)", "Analista de Sistemas II"})
            assertTrue(f.motivoCargo(vaga(c)).isEmpty(), c);
    }
}
