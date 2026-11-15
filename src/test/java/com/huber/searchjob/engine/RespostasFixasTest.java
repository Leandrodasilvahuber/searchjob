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
    void hibridoEmMgEPresencialEmSalvadorEhSim() {
        assertEquals("Sim", r("Você tem disponibilidade para o modelo híbrido em Belo Horizonte? [opções: Não | Sim]", BH).orElseThrow());
        assertEquals("Sim.", r("Pode trabalhar presencialmente em Salvador?", REMOTO).orElseThrow());
        assertTrue(r("Pode trabalhar presencial em Belo Horizonte?", REMOTO).orElseThrow().startsWith("Não"), "MG só híbrido");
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
}
