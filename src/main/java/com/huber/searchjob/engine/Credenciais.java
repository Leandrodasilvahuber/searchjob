package com.huber.searchjob.engine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Logins dos portais no arquivo {@code .env} da pasta do projeto (fora do git, permissão 600), nunca no banco nem na
 * tela: {@code SEARCHJOB_LINKEDIN_EMAIL}, {@code SEARCHJOB_LINKEDIN_SENHA}, {@code SEARCHJOB_GUPY_EMAIL}... Sem o do
 * portal, valem {@code SEARCHJOB_EMAIL} e {@code SEARCHJOB_SENHA}. Lido a cada uso: o que o robô salva vale na hora.
 * Sólides e ProgramaThor entram só pelo LinkedIn ({@link PortalDriver#loginSoPeloLinkedin()}): o login próprio deles não é usado.
 */
@Component
public class Credenciais {
    public record Login(String email, String senha) {}

    private final Path arquivo;

    public Credenciais() {
        this(Path.of(System.getProperty("searchjob.env", ".env")));
    }

    Credenciais(Path arquivo) {
        this.arquivo = arquivo;
    }

    /** Chave do site no .env pela URL (linkedin, gupy, solides, catho, programathor, indeed), ou null. */
    public static String chaveDoSite(String url) {
        String u = String.valueOf(url).toLowerCase(Locale.ROOT);
        for (String s : List.of("linkedin", "gupy", "solides", "catho", "programathor", "indeed"))
            if (u.matches("^https?://([^/]*\\.)?" + s + "\\.[^/]*(/.*)?$")) return s;
        return null;
    }

    public Optional<Login> de(String site) {
        if (site == null) return Optional.empty();
        String p = "SEARCHJOB_" + site.toUpperCase(Locale.ROOT) + "_";
        String email = valor(p + "EMAIL").or(() -> valor("SEARCHJOB_EMAIL")).orElse("");
        String senha = valor(p + "SENHA").or(() -> valor("SEARCHJOB_SENHA")).orElse("");
        return email.isBlank() || senha.isBlank() ? Optional.empty() : Optional.of(new Login(email, senha));
    }

    /** Só o e-mail do site (ex.: a conta Google, que entra sem senha porque a sessão do Google fica no perfil). */
    public Optional<String> email(String site) {
        return valor("SEARCHJOB_" + site.toUpperCase(Locale.ROOT) + "_EMAIL").filter(v -> !v.isBlank());
    }

    /** Grava (ou troca) o login do site no .env, mantendo as outras linhas. */
    public synchronized void salvar(String site, String email, String senha) {
        String p = "SEARCHJOB_" + site.toUpperCase(Locale.ROOT) + "_";
        List<String> linhas = new ArrayList<>(ler());
        definir(linhas, p + "EMAIL", email);
        definir(linhas, p + "SENHA", senha);
        try {
            Files.write(arquivo, linhas, StandardCharsets.UTF_8);
            Files.setPosixFilePermissions(arquivo, PosixFilePermissions.fromString("rw-------"));
        } catch (IOException e) {
            throw new UncheckedIOException("não consegui gravar " + arquivo, e);
        }
    }

    private static void definir(List<String> linhas, String chave, String valor) {
        String linha = chave + "=" + valor.replace("\\", "\\\\").replace("\n", "");
        for (int i = 0; i < linhas.size(); i++) {
            if (linhas.get(i).startsWith(chave + "=")) {
                linhas.set(i, linha);
                return;
            }
        }
        linhas.add(linha);
    }

    private Optional<String> valor(String chave) {
        for (String l : ler()) {
            if (l.startsWith(chave + "=")) {
                String v = l.substring(chave.length() + 1).trim().replace("\\\\", "\\");
                if (v.length() > 1 && (v.startsWith("\"") && v.endsWith("\"") || v.startsWith("'") && v.endsWith("'")))
                    v = v.substring(1, v.length() - 1);
                return v.isBlank() ? Optional.empty() : Optional.of(v);
            }
        }
        return Optional.empty();
    }

    private List<String> ler() {
        try {
            return Files.exists(arquivo) ? Files.readAllLines(arquivo, StandardCharsets.UTF_8) : List.of();
        } catch (IOException e) {
            return List.of();
        }
    }
}
