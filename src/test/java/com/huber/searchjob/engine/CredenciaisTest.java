package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

    @Test
    void telaConfiguraSemDevolverSenhaESoNosSitesConhecidos() throws Exception {
        Path env = pasta.resolve(".env");
        Credenciais c = new Credenciais(env);
        c.configurar("linkedin", " eu@li.com\r\n", "s3gr\\edo");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(env)), "criado já com 600");
        assertEquals(new Credenciais.Login("eu@li.com", "s3gr\\edo"), c.de("linkedin").orElseThrow());

        c.configurar("linkedin", "outro@li.com", "");
        assertEquals(new Credenciais.Login("outro@li.com", "s3gr\\edo"), c.de("linkedin").orElseThrow(), "senha em branco mantém");

        c.configurar("google", "g@gmail.com", "ignorada");
        assertEquals("g@gmail.com", c.email("google").orElseThrow());
        assertFalse(Files.readString(env).contains("SEARCHJOB_GOOGLE_SENHA"), "Google é só e-mail");

        c.configurar("padrao", "geral@x.com", "geral");
        assertEquals(new Credenciais.Login("geral@x.com", "geral"), c.de("catho").orElseThrow());

        var li = c.resumos().stream().filter(r -> r.site().equals("linkedin")).findFirst().orElseThrow();
        assertEquals("outro@li.com", li.email());
        assertTrue(li.temSenha());
        assertFalse(li.toString().contains("s3gr"), "o resumo não leva a senha");

        c.remover("linkedin");
        assertEquals(new Credenciais.Login("geral@x.com", "geral"), c.de("linkedin").orElseThrow(), "volta ao padrão");
        assertThrows(IllegalArgumentException.class, () -> c.configurar("../OUTRA", "x", "y"));
        assertThrows(IllegalArgumentException.class, () -> c.remover("cofre"));
    }
}
