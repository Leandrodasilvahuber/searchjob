package com.huber.searchjob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.huber.searchjob.db.Cofre;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
class CofreTest extends BaseIT {
    @Autowired JdbcClient jdbc;
    @TempDir Path pasta;

    @Test
    void cofreCifraEDecifraEGeraChaveComPermissaoRestrita() throws Exception {
        Path chave = pasta.resolve("k.key");
        Cofre cofre = new Cofre(chave.toString());
        String c = cofre.cifrar("s3nh@ çãõ");
        assertNotEquals("s3nh@ çãõ", c);
        assertEquals("s3nh@ çãõ", cofre.decifrar(c));
        assertNotEquals(c, cofre.cifrar("s3nh@ çãõ"), "IV aleatório: mesma senha cifra diferente");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(chave)));
        assertEquals("s3nh@ çãõ", new Cofre(chave.toString()).decifrar(c), "a chave persiste entre execuções");
        assertThrows(IllegalStateException.class, () -> new Cofre(pasta.resolve("outra.key").toString()).decifrar(c));
    }
}
