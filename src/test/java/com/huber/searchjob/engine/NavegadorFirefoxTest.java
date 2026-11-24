package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NavegadorFirefoxTest {

    @Test
    void apagaLockDeixadoPorFirefoxQueJaMorreu(@TempDir Path perfil) throws Exception {
        Files.createSymbolicLink(perfil.resolve("lock"), Path.of("127.0.1.1:+4010486"));
        Files.createFile(perfil.resolve(".parentlock"));

        assertTrue(NavegadorFirefox.liberarPerfil(perfil));
        assertFalse(Files.exists(perfil.resolve("lock"), LinkOption.NOFOLLOW_LINKS));
        assertFalse(Files.exists(perfil.resolve(".parentlock")));
    }

    @Test
    void perfilLivreNaoTemNadaParaLiberar(@TempDir Path perfil) {
        assertFalse(NavegadorFirefox.liberarPerfil(perfil));
    }

    @Test
    void usaCopiaDoPerfilQuandoOChromeDoUsuarioExiste(@TempDir Path chrome) throws Exception {
        Files.createDirectories(chrome.resolve("Default"));
        System.setProperty("searchjob.chrome-origem", chrome.toString());
        try {
            assertTrue(NavegadorFirefox.usaPerfilDoUsuario());
            assertTrue(NavegadorFirefox.perfilChrome().endsWith(Path.of("searchjob", "chrome")));
        } finally {
            System.clearProperty("searchjob.chrome-origem");
        }
    }

    @Test
    void voltaAoPerfilProprioSemChromeOuComPerfilForcado(@TempDir Path vazio) {
        System.setProperty("searchjob.chrome-origem", vazio.toString());
        try {
            assertFalse(NavegadorFirefox.usaPerfilDoUsuario());
            assertEquals(Path.of("data/chrome-profile").toAbsolutePath(), NavegadorFirefox.perfilChrome());
        } finally {
            System.clearProperty("searchjob.chrome-origem");
        }
        System.setProperty("searchjob.chrome-profile", vazio.toString());
        try {
            assertFalse(NavegadorFirefox.usaPerfilDoUsuario());
            assertEquals(vazio, NavegadorFirefox.perfilChrome());
        } finally {
            System.clearProperty("searchjob.chrome-profile");
        }
    }

    @Test
    void confereIntegridadeDoBancoDeCookies(@TempDir Path dir) throws Exception {
        assertTrue(NavegadorFirefox.bancoIntegro(dir.resolve("nao-existe")));
        Path ok = dir.resolve("ok");
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + ok)) {
            c.createStatement().execute("create table cookies(x)");
        }
        assertTrue(NavegadorFirefox.bancoIntegro(ok));
        Path ruim = dir.resolve("ruim");
        Files.write(ruim, "SQLite format 3\0 isto não é um banco de verdade".repeat(50).getBytes());
        assertFalse(NavegadorFirefox.bancoIntegro(ruim));
    }
}
