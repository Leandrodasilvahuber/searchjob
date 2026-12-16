package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.huber.searchjob.db.KvRepo;
import java.time.Year;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** As perguntas que o modelo grátis errava em candidaturas reais, agora respondidas por regra. */
class RespostasFixasTest {
    private static final String SP = "VAGA: Grupo Caio — Analista Programador (Botucatu, SP, presencial)\nPHP";
    private static final String BH = "VAGA: Acme — Dev Node (Belo Horizonte, MG, híbrido)\nNode";
    private static final String REMOTO = "VAGA: Hitss — Dev PHP (Brasil, remoto)\nPHP";
    private RespostasFixas fixas;
    private final int ano = Year.now().getValue();

    @BeforeEach
    void cria() {
        KvRepo kv = mock(KvRepo.class);
        when(kv.get(anyString(), anyString(), anyString())).thenAnswer(i -> i.getArgument(2));
        when(kv.get(eq(KvRepo.DADO), eq(RespostasFixas.ANOS), anyString()))
                .thenReturn("PHP desde 2007; Node.js/NodeJS desde 2015; Laravel desde 2021; MySQL desde 2015; Java: 1 ano; Python: 0");
        fixas = new RespostasFixas(kv);
    }

    private Optional<String> r(String pergunta, String vaga) {
        return fixas.responder(pergunta, vaga);
    }

    @Test
    void presencialOuMudancaForaDaRegiaoEhNao() {
        assertTrue(r("Essa vaga é para atuação presencial na cidade de Botucatu/SP, você possui disponibilidade de mudança?", SP)
                .orElseThrow().startsWith("Não"));
        assertTrue(r("Tem disponibilidade de segunda a quinta proximo ao metro Brigadeiro?", SP).orElseThrow().startsWith("Não"));
        assertEquals("Não", r("Aceita trabalhar presencial em Curitiba/PR? [opções: Não | Sim]", REMOTO).orElseThrow());
    }

    @Test
    void presencialOuHibridoNoNordesteEMgEhSim() {
        assertEquals("Sim", r("Você tem disponibilidade para o modelo híbrido em Belo Horizonte? [opções: Não | Sim]", BH).orElseThrow());
        assertEquals("Sim.", r("Pode trabalhar presencialmente em Salvador?", REMOTO).orElseThrow());
        assertEquals("Sim.", r("Pode trabalhar presencial em Belo Horizonte?", REMOTO).orElseThrow());
        assertEquals("Sim.", r("Tem disponibilidade para trabalho presencial em Recife?", REMOTO).orElseThrow());
    }

    @Test
    void mudancaSoParaRegiaoAceita() {
        assertEquals("Sim, tenho disponibilidade para mudança.",
                r("Você tem disponibilidade de mudança para Fortaleza?", "VAGA: Acme — Dev PHP (Fortaleza, CE, presencial)\nPHP")
                        .orElseThrow());
        assertTrue(r("Você tem disponibilidade de mudança para Curitiba/PR?", REMOTO).orElseThrow().startsWith("Não"));
    }

    @Test
    void semEstadoClaroOuRemotoNaoDecide() {
        assertTrue(r("Tem disponibilidade para trabalho presencial?", "VAGA: Acme — Dev (Brasil, )").isEmpty());
        assertTrue(r("Tem disponibilidade para trabalho remoto?", SP).isEmpty());
    }

    @Test
    void cadastroLgpdParentescoPcdIndicacaoEInicio() {
        assertEquals("Sim, estou ciente.", r("Ao me cadastrar nesta vaga, estou ciente que os meus dados pessoais serão tratados conforme o Aviso de Privacidade", REMOTO).orElseThrow());
        assertEquals("Não tenho parentes na empresa.", r("Você possui algum vínculo familiar com colaborador(a) atual da Softplan?", REMOTO).orElseThrow());
        assertEquals("Não.", r("Você é uma pessoa com deficiência? Se sim, necessita de algum recurso?", REMOTO).orElseThrow());
        assertEquals("Ninguém me indicou.", r("Não encontrou na lista a organização que o encaminhou? Informe o nome abaixo:", REMOTO).orElseThrow());
        assertEquals("Imediata.", r("Em caso de aprovação, qual a sua disponibilidade para inicio?", REMOTO).orElseThrow());
    }

    @Test
    void anosSaemDaTabelaESempreIguais() {
        assertEquals(String.valueOf(ano - 2007), r("Quantos anos de experiência você tem com PHP?", REMOTO).orElseThrow());
        assertEquals("1", r("Quantos anos de experiência com Java?", REMOTO).orElseThrow());
        String multi = r("Qual seu nível de experiência com PHP, Laravel, MySQL, Python e Node.js? Há quanto tempo trabalha com elas?", REMOTO).orElseThrow();
        assertTrue(multi.startsWith("PHP: " + (ano - 2007) + " anos, Laravel: " + (ano - 2021) + " anos, MySQL: "), multi);
        assertTrue(multi.contains("Python só conheço o básico"), multi);
        assertTrue(r("Quantos anos de experiência na área de tecnologia?", REMOTO).isEmpty(), "carreira fica com a IA");
        assertTrue(r("Quantos anos de experiência com Rust?", REMOTO).isEmpty(), "fora da tabela fica com a IA");
    }

    @Test
    void anosEscolhemAFaixa() {
        assertEquals("Mais de 5 anos", r("Há quanto tempo trabalha com PHP? [opções: 1 a 3 anos | 3 a 5 anos | Mais de 5 anos]", REMOTO).orElseThrow());
        assertEquals("1 a 3 anos", r("Há quanto tempo usa Java? [opções: 1 a 3 anos | 3 a 5 anos | Menos de 1 ano]", REMOTO).orElseThrow());
    }

    @Test
    void soOCandidatoSabe() {
        assertTrue(RespostasFixas.soOCandidatoSabe("7. Informe seu pacote de benefícios atual ou último: *"));
        assertTrue(RespostasFixas.soOCandidatoSabe("Possui experiência na função? Qual é o tamanho do seu time? *"));
        assertTrue(RespostasFixas.soOCandidatoSabe("Qual o seu salário atual?"));
        assertFalse(RespostasFixas.soOCandidatoSabe("Qual sua pretensão salarial?"));
    }

    @Test
    void multiplaEscolhaFicaComAIa() {
        assertTrue(r(Checkboxes.MARCADOR + "Quais você usou com PHP? [opções: Laravel | Symfony]", REMOTO).isEmpty());
    }

    @Test
    void tabelaAceitaDesdeEAnosFixos() {
        List<RespostasFixas.Tecnologia> t = RespostasFixas.tecnologias("PHP desde 2007; Vue.js/Vue desde 2021; Docker: 8 anos; lixo", 2026);
        assertEquals(3, t.size());
        assertEquals(19, t.get(0).anos());
        assertEquals(List.of("Vue.js", "Vue"), t.get(1).nomes());
        assertEquals(8, t.get(2).anos());
    }

    @Test
    void estadoPelaCidadeOuSiglaComSeparador() {
        assertEquals("sp", Localidade.estado("Botucatu/SP"));
        assertEquals("pe", Localidade.estado("Recife"));
        assertEquals("sp", Localidade.estado("SP"));
        assertEquals(null, Localidade.estado("Se você tem disponibilidade para trabalhar"), "\"se\" solto é palavra");
    }

    private static final String GB = "VAGA: Grupo Boticário — Dev Fullstack Java (Brasil, remoto)\nJava";

    @Test
    void jaTrabalhouNaEmpresaDaVagaEhNao() {
        assertEquals(Optional.of("Não"), r("1. Você já trabalhou no Grupo Boticário? [opções: Não | Sim, como efetivo | Sim, como temporário]", GB));
        assertEquals(Optional.of("Não."), r("Já trabalhou conosco anteriormente?", GB));
        assertFalse(r("Você já trabalhou em projetos com Kafka?", GB).isPresent(), "não é sobre a empresa");
        assertFalse(r("Você já trabalhou com microsserviços?", GB).isPresent());
    }

    @Test
    void ondeSoubeDaVagaEhOPortal() {
        assertEquals(Optional.of("Gupy"), fixas.responder("Onde você encontrou essa vaga? (Opcional)", GB, "Gupy"));
        assertEquals(Optional.of("LinkedIn"), fixas.responder("Como soube da vaga? [opções: Glassdoor | Indeed | LinkedIn | Outro]", GB, "Gupy"));
        assertEquals(Optional.of("Portal Gupy"), fixas.responder("Como você ficou sabendo da vaga? [opções: Indicação | LinkedIn | Portal Gupy]", GB, "Gupy"));
        assertFalse(fixas.responder("Onde você encontrou essa vaga?", GB, null).isPresent(), "sem portal, segue o fluxo");
    }

    @Test
    void motivosDaCandidaturaNaoSaoSalario() {
        String p = Checkboxes.MARCADOR + "7. Quais foram os principais fatores que influenciaram a sua candidatura nesta vaga? [opções: "
                + "Crescimento profissional | Cultura organizacional | Empresa que foca em inovação, empreendedorismo e excelência"
                + " | Outros | Remuneração / benefícios]";
        assertEquals(Optional.of("Crescimento profissional | Empresa que foca em inovação, empreendedorismo e excelência"), r(p, GB));
        assertFalse(r(Checkboxes.MARCADOR + "Quais linguagens você domina? [opções: Java | PHP]", GB).isPresent());
    }

    @Test
    void ultimoSalarioVemDosDadosFixos() {
        KvRepo kv = mock(KvRepo.class);
        when(kv.get(anyString(), anyString(), anyString())).thenAnswer(i -> i.getArgument(2));
        when(kv.get(eq(KvRepo.DADO), eq(RespostasFixas.ULTIMO_SALARIO), anyString())).thenReturn("8000");
        RespostasFixas f = new RespostasFixas(kv);
        for (String p : List.of("5. Último Salario  *", "Qual a sua última / atual remuneração?", "Qual o seu salario atual ou o ultimo?",
                "1. Qual sua última faixa salarial?"))
            assertEquals(Optional.of("8000"), f.responder(p, GB), p);
        assertEquals(Optional.of("6000"), f.responder("Qual a sua pretensão salarial?", GB), "pretensão não é o último salário");
        assertFalse(r("5. Último Salario", GB).isPresent(), "sem o dado fixo, continua com você");
    }

    @Test
    void familiarOuConhecidoEmCheckboxSimNaoMarcaSoNao() {
        String m = Checkboxes.MARCADOR;
        assertEquals(Optional.of("Não"), r(m + "1. Você tem algum familiar atualmente empregado pela Funcional? [opções: Não | Sim]", GB));
        assertEquals(Optional.of("Não"), r(m + "2. Conhece alguém que trabalhe conosco? [opções: Não | Sim]", GB));
        assertTrue(RespostasFixas.simOuNao(List.of("Não", "Sim, como efetivo")));
        assertFalse(RespostasFixas.simOuNao(List.of("Java", "Não")));
    }

    @Test
    void pretensaoPeloPadraoClt() {
        assertEquals(Optional.of("6000"), r("6. Pretensão Salarial  *", GB));
        assertEquals(Optional.of("8000"), r("Qual sua pretensão salarial no modelo PJ?", GB));
        assertEquals(Optional.of("CLT: R$ 6.000 / PJ: R$ 8.000"), r("Qual a sua pretensão salarial CLT e PJ?", GB));
        assertFalse(r("Qual a sua pretensão hora de remuneração como PJ?", GB).isPresent());
        assertFalse(r("Pretensão Salarial [opções: Até R$ 3.000,00 | R$ 6.000,00 a R$ 7.000,00]", GB).isPresent());
    }

    @Test
    void tabelaDeAnosAceitaMaisDeEProfissional() {
        var t = RespostasFixas.tecnologias("Java: mais de 4 anos (N2, SPOT, Data Cempro); Python: 0 profissional (usado em projetos próprios);"
                + " Go/Golang: 0 profissional (projeto próprio Maya); PostgreSQL e DynamoDB em projetos próprios na AWS; Docker: 8 anos", 2026);
        assertEquals(List.of("Java:4", "Python:0", "Go:0", "Docker:8"), t.stream().map(x -> x.nome() + ":" + x.anos()).toList());
    }
}
