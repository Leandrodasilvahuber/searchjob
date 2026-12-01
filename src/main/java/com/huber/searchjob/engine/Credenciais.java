package com.huber.searchjob.engine;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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

    /** O que a tela "Portais e IA" mostra de cada login: o e-mail e se há senha, nunca a senha. */
    public record Resumo(String site, String nome, String email, boolean temSenha, boolean soEmail, String obs) {}

    /** Logins configuráveis pela tela (chave do .env, nome, só e-mail?, observação). "" = padrão SEARCHJOB_EMAIL/SENHA. */
    private static final List<String[]> CONFIGURAVEIS = List.of(
            new String[] {"linkedin", "LinkedIn", "", "também entra na Sólides e no ProgramaThor (botão LinkedIn)"},
            new String[] {"gupy", "Gupy", "", ""},
            new String[] {"catho", "Catho", "", ""},
            new String[] {"indeed", "Indeed", "", "o robô tenta antes o botão LinkedIn"},
            new String[] {"google", "Conta Google", "so-email", "só o e-mail: a sessão do Google fica no navegador do robô"},
            new String[] {"", "Padrão", "", "vale para o portal sem login próprio"});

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
        String p = prefixo(site);
        List<String> linhas = new ArrayList<>(ler());
        definir(linhas, p + "EMAIL", email);
        definir(linhas, p + "SENHA", senha);
        gravar(linhas);
    }

    /** Logins da tela, na ordem de {@link #CONFIGURAVEIS}. */
    public List<Resumo> resumos() {
        List<Resumo> r = new ArrayList<>();
        for (String[] c : CONFIGURAVEIS) {
            String p = prefixo(c[0]);
            r.add(new Resumo(c[0].isEmpty() ? "padrao" : c[0], c[1], valor(p + "EMAIL").orElse(""),
                    valor(p + "SENHA").isPresent(), !c[2].isEmpty(), c[3]));
        }
        return r;
    }

    /**
     * Configuração pela tela: troca o e-mail e, se veio, a senha (senha em branco mantém a atual). Só os sites de
     * {@link #CONFIGURAVEIS} ("padrao" = SEARCHJOB_EMAIL/SENHA): a tela não escolhe outra chave do .env.
     */
    public synchronized void configurar(String site, String email, String senha) {
        String[] c = configuravel(site);
        String p = prefixo(c[0]);
        List<String> linhas = new ArrayList<>(ler());
        definir(linhas, p + "EMAIL", limpo(email));
        if (c[2].isEmpty() && senha != null && !senha.isEmpty()) definir(linhas, p + "SENHA", senha);
        gravar(linhas);
    }

    /** Apaga e-mail e senha do site no .env. */
    public synchronized void remover(String site) {
        String p = prefixo(configuravel(site)[0]);
        List<String> linhas = new ArrayList<>(ler());
        linhas.removeIf(l -> l.startsWith(p + "EMAIL=") || l.startsWith(p + "SENHA="));
        gravar(linhas);
    }

    private static String[] configuravel(String site) {
        String s = "padrao".equals(site) ? "" : String.valueOf(site);
        for (String[] c : CONFIGURAVEIS) if (c[0].equals(s)) return c;
        throw new IllegalArgumentException("portal desconhecido: " + site);
    }

    private static String prefixo(String site) {
        return site == null || site.isEmpty() ? "SEARCHJOB_" : "SEARCHJOB_" + site.toUpperCase(Locale.ROOT) + "_";
    }

    private static String limpo(String v) {
        return v == null ? "" : v.replaceAll("[\\r\\n]", "").trim();
    }

    // Temporário já com 600 na mesma pasta e troca atômica: a senha nunca fica legível por outro usuário, e uma
    // queda no meio da gravação não deixa o .env pela metade
    private void gravar(List<String> linhas) {
        try {
            Path pai = arquivo.toAbsolutePath().getParent();
            Path pasta = pai != null ? pai : Path.of(".");
            Path tmp = Files.createTempFile(pasta, ".env", ".tmp",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            try {
                Files.write(tmp, linhas, StandardCharsets.UTF_8);
                Files.move(tmp, arquivo, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("não consegui gravar " + arquivo, e);
        }
    }

    private static void definir(List<String> linhas, String chave, String valor) {
        String linha = chave + "=" + valor.replace("\\", "\\\\").replace("\n", "").replace("\r", "");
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
