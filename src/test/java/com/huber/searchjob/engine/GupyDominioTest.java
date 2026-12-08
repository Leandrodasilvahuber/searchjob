package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GupyDominioTest {
    @Test
    void aceitaSoVagasDaGupy() {
        assertTrue(GupyDriver.daGupy("https://empresa.gupy.io/jobs/123?jobBoardSource=gupy_portal"));
        assertTrue(GupyDriver.daGupy("https://gupy.io/jobs/1"));
        assertFalse(GupyDriver.daGupy("https://vaga-ja.com/vagas/empresa/dev?jobBoardSource=gupy_portal"));
        assertFalse(GupyDriver.daGupy("https://naogupy.io/jobs/1"));
        assertFalse(GupyDriver.daGupy(""));
        assertFalse(GupyDriver.daGupy("nao e url"));
    }
}
