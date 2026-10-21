package com.huber.searchjob.db;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Portais e o modo de login de cada um (Google, LinkedIn ou e-mail e senha do próprio portal). */
@Repository
public class PortalRepo {
    public static final String GOOGLE = "google";
    public static final String LINKEDIN = "linkedin";
    public static final String PORTAL = "portal";
    public static final Set<String> MODOS = Set.of(GOOGLE, LINKEDIN, PORTAL);
    /** Chave em config com os portais desmarcados no painel; o LinkedIn começa fora da busca. */
    public static final String FORA_DA_BUSCA = "portais_fora_busca";

    public record Portal(String chave, String nome, String modoLogin) {}

    private final JdbcClient jdbc;
    private final KvRepo kv;

    public PortalRepo(JdbcClient jdbc, KvRepo kv) {
        this.jdbc = jdbc;
        this.kv = kv;
    }

    /** Cria os portais que faltam com o modo que entrou ao vivo em cada um; não mexe nos já configurados. */
    public void semear() {
        Object[][] padrao = {
            {"gupy", "Gupy", GOOGLE}, {"linkedin", "LinkedIn", PORTAL}, {"solides", "Sólides", LINKEDIN},
            {"indeed", "Indeed", GOOGLE}, {"catho", "Catho", GOOGLE}, {"programathor", "ProgramaThor", PORTAL}};
        for (int i = 0; i < padrao.length; i++)
            jdbc.sql("INSERT OR IGNORE INTO portal(chave, nome, modo_login, ordem) VALUES (?,?,?,?)")
                    .param(padrao[i][0]).param(padrao[i][1]).param(padrao[i][2]).param(i).update();
    }

    public List<Portal> todos() {
        return jdbc.sql("SELECT chave, nome, modo_login FROM portal ORDER BY ordem, nome")
                .query((rs, i) -> new Portal(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    /** Modo de login do portal (aceita o nome de exibição, ex. "Sólides"); Google se o portal não está cadastrado. */
    public String modo(String portal) {
        return jdbc.sql("SELECT modo_login FROM portal WHERE chave = ?").param(chave(portal))
                .query(String.class).optional().filter(MODOS::contains).orElse(GOOGLE);
    }

    public void definirModo(String portal, String modo) {
        if (!MODOS.contains(modo)) throw new IllegalArgumentException("modo de login inválido: " + modo);
        jdbc.sql("UPDATE portal SET modo_login = ? WHERE chave = ?").param(modo).param(chave(portal)).update();
    }

    /** Ordem das tentativas de login: o modo escolhido primeiro e depois os outros (Google → LinkedIn → portal). */
    public static List<String> ordemLogin(String modo) {
        List<String> ordem = new ArrayList<>(List.of(GOOGLE, LINKEDIN, PORTAL));
        if (ordem.remove(modo)) ordem.add(0, modo);
        return ordem;
    }

    /** Portais desmarcados no painel: a sessão não busca neles. */
    public Set<String> foraDaBusca() {
        Set<String> fora = new HashSet<>();
        for (String c : kv.get(KvRepo.CONFIG, FORA_DA_BUSCA, LINKEDIN).split(","))
            if (!c.isBlank()) fora.add(chave(c));
        return fora;
    }

    /** Se ao menos um portal cadastrado está marcado para a busca. */
    public boolean algumNaBusca() {
        Set<String> fora = foraDaBusca();
        return todos().stream().anyMatch(p -> !fora.contains(p.chave()));
    }

    /** Marca ou desmarca o portal na busca; portal não cadastrado é ignorado e devolve false. */
    public boolean buscar(String portal, boolean ligado) {
        String c = chave(portal);
        if (todos().stream().noneMatch(p -> p.chave().equals(c))) return false;
        Set<String> fora = new TreeSet<>(foraDaBusca());
        if (ligado) fora.remove(c);
        else fora.add(c);
        kv.put(KvRepo.CONFIG, FORA_DA_BUSCA, String.join(",", fora));
        return true;
    }

    static String chave(String portal) {
        return Normalizer.normalize(portal.trim().toLowerCase(), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }
}
