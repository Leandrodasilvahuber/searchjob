package com.huber.searchjob;

import com.huber.searchjob.engine.CathoDriver;
import com.huber.searchjob.engine.GupyDriver;
import com.huber.searchjob.engine.IndeedDriver;
import com.huber.searchjob.engine.LinkedInDriver;
import com.huber.searchjob.engine.NavegadorFirefox;
import com.huber.searchjob.engine.PortalDriver;
import com.huber.searchjob.engine.ProgramaThorDriver;
import com.huber.searchjob.engine.SolidesDriver;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Teste manual da sessão de cada portal no Firefox do robô: abre a área logada, um portal por vez, e diz se está logado.
 * Não busca nem candidata. Rodar com o serviço parado (o perfil não abre em dois Firefox):
 * mvn test -Dtest=LoginsAoVivoTest -Dlive=true -Dsearchjob.firefox-profile=../searchjob/data/firefox-profile
 */
@EnabledIfSystemProperty(named = "live", matches = "true")
class LoginsAoVivoTest {
    @Test
    void confereCadaPortal() {
        NavegadorFirefox nav = new NavegadorFirefox();
        Map<String, PortalDriver> portais = new LinkedHashMap<>();
        portais.put("gupy", new GupyDriver(nav, null));
        portais.put("linkedin", new LinkedInDriver(nav, null));
        portais.put("solides", new SolidesDriver(nav, null));
        portais.put("catho", new CathoDriver(nav, null));
        portais.put("programathor", new ProgramaThorDriver(nav, null));
        portais.put("indeed", new IndeedDriver(nav, null, 14));
        try {
            portais.forEach((nome, d) -> {
                long t = System.currentTimeMillis();
                String r;
                try {
                    Boolean ok = d.logado();
                    r = ok == null ? "NAO_CONFERE · " + d.diagnostico() : ok ? "LOGADO" : "DESLOGADO · " + d.diagnostico();
                } catch (RuntimeException e) {
                    r = "ERRO · " + e.getClass().getSimpleName() + ": " + e.getMessage();
                }
                System.out.printf("LOGIN %-13s %s (%.0fs)%n", nome, r, (System.currentTimeMillis() - t) / 1000.0);
            });
        } finally {
            nav.fechar();
        }
    }
}
