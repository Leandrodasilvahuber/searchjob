package com.huber.searchjob.engine;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.Test;

/** Gera as vinhetas (cópias em target/sons para ouvir) e confere que viraram WAV com duração. */
class AvisoSonsTest {
    @Test
    void geraAsVinhetas() throws Exception {
        Path destino = Path.of("target/sons");
        Files.createDirectories(destino);
        for (var e : Aviso.MELODIAS.entrySet()) {
            Path wav = Aviso.sintetizar(e.getKey(), e.getValue());
            assertNotNull(wav);
            assertTrue(Files.size(wav) > 1000);
            Files.copy(wav, destino.resolve(e.getKey() + ".wav"), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
