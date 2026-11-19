package com.huber.searchjob;

import com.huber.searchjob.engine.Credenciais;
import com.huber.searchjob.engine.FabricaDrivers;
import com.huber.searchjob.engine.LoginAutomatico;
import com.huber.searchjob.engine.NavegadorFirefox;
import com.huber.searchjob.engine.PortalDriver;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Teste manual (abre o Chrome do robô de verdade): em cada portal confere o login e, deslogado, entra sozinho pelo
 * LinkedIn. Não candidata em nada. Rodar com {@code mvn test -Dtest=LoginTodosPortaisManualTest -Dsearchjob.teste-login=true}
 * (opcional: {@code -Dsearchjob.teste-login.portais=gupy,solides}).
 */
@SpringBootTest
@EnabledIfSystemProperty(named = "searchjob.teste-login", matches = "true")
class LoginTodosPortaisManualTest extends BaseIT {
    @Autowired FabricaDrivers fabrica;
    @Autowired Credenciais credenciais;

    @Test
    void entraSozinhoPeloLinkedinEmTodosOsPortais() {
        String lista = System.getProperty("searchjob.teste-login.portais", "linkedin,gupy,solides,programathor,catho,indeed");
        NavegadorFirefox nav = NavegadorFirefox.chrome();
        NavegadorFirefox firefox = new NavegadorFirefox();
        Map<String, String> resultado = new LinkedHashMap<>();
        try {
            for (String portal : lista.split(",")) {
                PortalDriver driver = fabrica.criar(portal, nav).orElseThrow();
                String r = tentar(driver, nav, "Chrome");
                if (!r.startsWith("ENTROU") && !r.startsWith("já")) // travou no Chrome: recomeça no Firefox, como a sessão
                    r = r + " | " + tentar(fabrica.criar(portal, firefox).orElseThrow(), firefox, "Firefox");
                resultado.put(portal, r);
                System.out.println("[LOGIN] >>> " + portal + ": " + r);
            }
        } finally {
            nav.fechar();
            firefox.fechar();
        }
        resultado.forEach((p, r) -> System.out.println("[RESUMO] " + p + ": " + r));
    }

    private String tentar(PortalDriver driver, NavegadorFirefox nav, String nome) {
        try {
            if (Boolean.TRUE.equals(driver.logado())) return "já logado (" + nome + ")";
            driver.abrirLogin();
            boolean entrou = LoginAutomatico.entrarSozinho(driver, nav.driver(), credenciais,
                    (tipo, texto) -> System.out.println("[LOGIN] " + tipo + " " + texto));
            return (entrou ? "ENTROU" : "NÃO entrou — " + driver.diagnostico()) + " (" + nome + ")";
        } catch (RuntimeException e) {
            return "ERRO " + e.getMessage() + " (" + nome + ")";
        }
    }
}
