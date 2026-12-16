package com.huber.searchjob;

import static org.junit.jupiter.api.Assertions.*;

import com.huber.searchjob.db.CvRepo;
import com.huber.searchjob.db.KvRepo;
import com.huber.searchjob.engine.EscolhaCv;
import com.huber.searchjob.engine.FiltroVaga;
import com.huber.searchjob.engine.Vaga;
import com.huber.searchjob.importer.MdImporter;
import java.nio.file.Path;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
class FiltroEscolhaTest extends BaseIT {
    @Autowired FiltroVaga filtro;
    @Autowired EscolhaCv escolha;
    @Autowired CvRepo cvs;
    @Autowired MdImporter importer;
    @Autowired KvRepo kv;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void prepara() throws Exception {
        importer.importar(Path.of("/nao/existe")); // só sementes de preferências
        // o banco de teste é compartilhado entre as classes: outras deixam CVs com outros nomes
        jdbc.sql("DELETE FROM cv").update();
        cvs.salvar("Fulano_Silva_CV_NodeJS", "", "", "node,typescript,express,react");
        cvs.salvar("Fulano_Silva_CV_PHP_Laravel", "", "", "php,laravel,vue");
        cvs.salvar("Fulano_Silva_CV_Sistemas_Distribuidos", "", "", "kafka,microsservi,java,spring");
    }

    private Vaga vaga(String cargo, String desc, LocalDate pub) {
        return new Vaga("Gupy", "1", "Acme", cargo, "https://x", "Florianópolis SC Brasil", "remote", pub, desc);
    }

    @Test
    void motivoRecenciaIgnoraStackETitulo() {
        LocalDate hoje = LocalDate.of(2026, 7, 1);
        assertTrue(filtro.motivoRecencia(vaga("Dev PHP", "", hoje.minusDays(30)), hoje).isPresent());
        assertTrue(filtro.motivoRecencia(vaga("Estagiário de TI", "Reuniões em inglês", hoje), hoje).isEmpty());
    }

    @Test
    void escolheCvPelaStack() {
        LocalDate hoje = LocalDate.now();
        assertEquals("Fulano_Silva_CV_PHP_Laravel", escolha.escolher(vaga("Dev Laravel", "php vue", hoje)).orElseThrow().nome());
        assertEquals("Fulano_Silva_CV_Sistemas_Distribuidos", escolha.escolher(vaga("Dev Java", "kafka microsserviços spring", hoje)).orElseThrow().nome());
        assertEquals("Fulano_Silva_CV_NodeJS", escolha.escolher(vaga("Dev", "nada conhecido", hoje)).orElseThrow().nome());
    }

    @Test
    void javaNaoCasaComJavascript() {
        LocalDate hoje = LocalDate.now();
        // nenhuma stack clara: nada de mandar o CV de Java por engano
        assertEquals("Fulano_Silva_CV_NodeJS", escolha.escolher(vaga("Dev", "experiência sólida em javascript", hoje)).orElseThrow().nome());
    }

    @Test
    void priorizaLideranca() {
        LocalDate hoje = LocalDate.now();
        assertEquals("Fulano_Silva_CV_Sistemas_Distribuidos",
                escolha.escolher(vaga("Arquiteto de Software Sênior", "php laravel", hoje)).orElseThrow().nome());
        assertEquals("Fulano_Silva_CV_Sistemas_Distribuidos",
                escolha.escolher(vaga("Tech Lead Node", "typescript", hoje)).orElseThrow().nome());
    }

    private Vaga vaga(String cargo, String modalidade, String local, String desc) {
        return new Vaga("Catho", "1", "Acme", cargo, "https://x", local, modalidade, null, desc);
    }

    @Test
    void somenteRemotoDescartaPresencialEHibrido() {
        kv.put(KvRepo.PREF, "somente_remoto", "sim");
        assertTrue(filtro.motivoLocal(vaga("Dev Java", "remote", "SP", "")).isEmpty());
        assertTrue(filtro.motivoLocal(vaga("Dev Java", "", "Home Office", "")).isEmpty());
        assertTrue(filtro.motivoLocal(vaga("Dev Java", "", "São Paulo", "Trabalho 100% remoto")).isEmpty());
        assertTrue(filtro.motivoLocal(vaga("Dev Java", "presencial", "Salvador BA", "")).isPresent());
        assertTrue(filtro.motivoLocal(vaga("Dev Java", "híbrido", "Salvador BA", "pode ser remoto às sextas")).isPresent());
        assertTrue(filtro.motivoLocal(vaga("Dev Java", "", "São Paulo", "Venha trabalhar conosco")).isPresent());
    }

    @Test
    void salarioMinimo() {
        kv.put(KvRepo.PREF, "salario_minimo", "2000");
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "R$ 1.706,34 por mês")).isPresent());
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "De R$ 1.500 a R$ 2.500")).isEmpty());
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "A partir de R$ 5.000,00 + VR R$ 600")).isEmpty());
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "A combinar")).isEmpty());
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "R$ 25 por hora")).isEmpty());
        // benefício não é salário (vagas reais do LinkedIn descartadas por engano)
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "Remoto Benefícios: VA e VR (Swile): R$1.600,00/mês; Assistência médica")).isEmpty());
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "Home Office Benefícios:  - Ajuda de custo mensal de R$500 - TotalPass")).isEmpty());
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "Vale alimentação e refeição no cartão Sólides Benefícios com mais de R$ 1.200,00 mensais")).isEmpty());
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "Benefícios: VR. Salário: R$ 1.500,00")).isPresent(), "salário depois do benefício conta");
        assertTrue(filtro.motivoSalario(vaga("Dev", "", "", "Salário de R$ 1.500 + VR de R$ 800")).isPresent());
    }

    @Test
    void juniorSoComJavaPythonOuGo() {
        kv.put(KvRepo.PREF, "excluir_titulos", "estagio,junior,jr");
        kv.put(KvRepo.PREF, "junior_stacks", FiltroVaga.JUNIOR_STACKS_PADRAO);
        assertTrue(filtro.motivoTitulo(vaga("Desenvolvedor Java Júnior", "", "", "")).isEmpty());
        assertTrue(filtro.motivoTitulo(vaga("Dev Go Jr", "", "", "")).isEmpty());
        assertTrue(filtro.motivoTitulo(vaga("Desenvolvedor Júnior", "", "", "Stack: Python e Django")).isEmpty());
        assertTrue(filtro.motivoTitulo(vaga("Desenvolvedor PHP Júnior", "", "", "go live em março")).isPresent());
        assertTrue(filtro.motivoTitulo(vaga("Desenvolvedor JavaScript Jr", "", "", "")).isPresent());
        assertTrue(filtro.motivoTitulo(vaga("Desenvolvedor Pleno PHP", "", "", "")).isEmpty());
        assertTrue(filtro.motivoTitulo(vaga("Estágio em Java", "", "", "")).isPresent());
    }
}
