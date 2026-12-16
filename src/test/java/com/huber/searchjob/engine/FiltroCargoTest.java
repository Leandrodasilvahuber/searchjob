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
        when(kv.get(KvRepo.PREF, "stack_proibida", "")).thenReturn(".net,csharp,c#");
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
                "SUPERVISOR DE SERVIÇOS PROGRAMAÇÃO ", "Desenvolvedor .NET Sênior",
                "Senior C# Developer", "Software Engineer (USD-based pay)"," Futures | Programa de Trainee da Softplan",
                "ENGENHEIRO CIVIL - ORÇAMENTISTA", "Engenheiro de vendas - Automação Industrial", "Sales Engineer",
                // passavam por "engenheiro"/"engineer" e foram enviadas: só vaga de dev
                "Engenheiro de Dados Sênior", "SRE Engineer - REMOTO", "Engenheiro SRE Sênior / DevOps", "Senior Cloud Engineer (AWS)",
                "Engenheiro(a) DevOps Sênior", "Analista de Dados Sênior", "Engenheiro de QA Pleno", "Pessoa Desenvolvedora BackEnd C# Especialista I"})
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
                "Analista de Desenvolvimento de Sistemas SR", "Líder Técnico III (React/NodeJS)", "Analista de Sistemas II",
                // títulos reais que caíam em "título sem termo de software" antes de engenheiro/engineer no padrão
                "Sr AWS Cloud Integration Engineer - Remote", "Product Engineer", "Staff Backend Engineer",
                "Engenheiro(a) de IA Generativa (GenAI Engineer)", "Analista de desenvolvimento pe", "Líder Técnico",
                "Desenvolvedor Salesforce Sênior", "Analista de Desenvolvimento em TI", "AI Engineer - Python",
                "Senior AI Agent Engineer – Banking (AI Native)", "Líder Técnico de Dados (Cooperado)",
                "Pessoa Engenheira de IA (Agentic Commerce) - Sênior/Lead(HOME OFFICE)", "Desenvolvedor Java e Python", "Python Developer"})
            assertTrue(f.motivoCargo(vaga(c)).isEmpty(), c);
    }
}
