package com.huber.searchjob.db;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Portais fixos da busca e quais estão marcados no painel. */
@Repository
public class PortalRepo {
    /** Chave em config com os portais desmarcados no painel; o LinkedIn começa fora da busca. */
    public static final String FORA_DA_BUSCA = "portais_fora_busca";

    public record Portal(String chave, String nome) {}

    private final JdbcClient jdbc;
    private final KvRepo kv;

    public PortalRepo(JdbcClient jdbc, KvRepo kv) {
        this.jdbc = jdbc;
        this.kv = kv;
    }

    /** Cria os portais que faltam; não mexe nos já cadastrados. */
    public void semear() {
        String[][] padrao = {{"gupy", "Gupy"}, {"linkedin", "LinkedIn"}, {"solides", "Sólides"},
            {"indeed", "Indeed"}, {"catho", "Catho"}, {"programathor", "ProgramaThor"}};
        for (int i = 0; i < padrao.length; i++)
            jdbc.sql("INSERT OR IGNORE INTO portal(chave, nome, ordem) VALUES (?,?,?)")
                    .param(padrao[i][0]).param(padrao[i][1]).param(i).update();
    }

    public List<Portal> todos() {
        return jdbc.sql("SELECT chave, nome FROM portal ORDER BY ordem, nome")
                .query((rs, i) -> new Portal(rs.getString(1), rs.getString(2))).list();
    }

    /** Portais desmarcados no painel: a sessão não busca neles. */
    public Set<String> foraDaBusca() {
        Set<String> fora = new HashSet<>();
        for (String c : kv.get(KvRepo.CONFIG, FORA_DA_BUSCA, "linkedin").split(","))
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
