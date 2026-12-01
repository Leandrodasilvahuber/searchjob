package com.huber.searchjob;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base dos testes de integração: SQLite e .env em arquivos temporários, sem importação automática. */
public abstract class BaseIT {
    static final Path DB;

    static {
        try {
            DB = Files.createTempFile("searchjob-test", ".db");
            // os testes nunca leem nem gravam o .env de verdade (logins dos portais)
            Path env = Files.createTempFile("searchjob-test", ".env");
            Files.delete(env);
            System.setProperty("searchjob.env", env.toString());
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB);
        r.add("searchjob.pasta-origem", () -> "/nao/existe");
        r.add("searchjob.cofre-chave", () -> DB + ".key");
    }
}
