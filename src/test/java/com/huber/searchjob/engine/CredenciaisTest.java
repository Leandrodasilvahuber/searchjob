package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CredenciaisTest {
    @TempDir Path pasta;

    @Test
    void lePortalComFallbackGeralESalvaComPermissao600() throws Exception {
        Path env = pasta.resolve(".env");
        Files.writeString(env, "# comentário\nOUTRA=1\nSEARCHJOB_EMAIL=eu@x.com\nSEARCHJOB_SENHA=geral\nSEARCHJOB_LINKEDIN_SENHA=\"@li#1\"\n");
        Credenciais c = new Credenciais(env);
        assertEquals(new Credenciais.Login("eu@x.com", "@li#1"), c.de("linkedin").orElseThrow());
        assertEquals(new Credenciais.Login("eu@x.com", "geral"), c.de("gupy").orElseThrow());
        assertTrue(c.de(null).isEmpty());

        c.salvar("gupy", "g@x.com", "nova");
        assertEquals(new Credenciais.Login("g@x.com", "nova"), c.de("gupy").orElseThrow());
        c.salvar("gupy", "g@x.com", "trocada");
        String txt = Files.readString(env);
        assertEquals(1, txt.split("SEARCHJOB_GUPY_SENHA=").length - 1, "troca a linha em vez de duplicar");
        assertTrue(txt.startsWith("# comentário\nOUTRA=1\n"), "mantém as outras linhas");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(env)));
    }

    @Test
    void siteDaUrl() {
        assertEquals("linkedin", Credenciais.chaveDoSite("https://www.linkedin.com/uas/login?x=1"));
        assertEquals("gupy", Credenciais.chaveDoSite("https://login.gupy.io/candidates/signin"));
        assertEquals("solides", Credenciais.chaveDoSite("https://auth.vagas.solides.com.br/x"));
        assertEquals(null, Credenciais.chaveDoSite("https://evil.com/?r=linkedin.com"));
    }
}
