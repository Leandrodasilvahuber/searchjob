package com.huber.searchjob.engine;

import com.huber.searchjob.db.KvRepo;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Descartes objetivos feitos antes da IA (data e idioma). Devolve o motivo, ou vazio se a vaga passa. */
@Component
public class FiltroVaga {
    private final KvRepo kv;

    public FiltroVaga(KvRepo kv) {
        this.kv = kv;
    }

    /** Stack, nível, local e inglês oral são julgamento: ficam com a IA. */
    public Optional<String> motivoRecencia(Vaga v, LocalDate hoje) {
        int dias = kv.inteiro(KvRepo.PREF, "recencia_dias", 14);
        if (v.publicada() != null && v.publicada().isBefore(hoje.minusDays(dias)))
            return Optional.of("fora da recência (" + dias + " dias)");
        return Optional.empty();
    }

    private static final String[][] ESTADOS = {{"ac", "acre"}, {"al", "alagoas"}, {"ap", "amapa"}, {"am", "amazonas"},
            {"ba", "bahia"}, {"ce", "ceara"}, {"df", "distrito federal"}, {"es", "espirito santo"}, {"go", "goias"},
            {"ma", "maranhao"}, {"mt", "mato grosso"}, {"ms", "mato grosso do sul"}, {"mg", "minas gerais"},
            {"pa", "para"}, {"pb", "paraiba"}, {"pr", "parana"}, {"pe", "pernambuco"}, {"pi", "piaui"},
            {"rj", "rio de janeiro"}, {"rn", "rio grande do norte"}, {"rs", "rio grande do sul"}, {"ro", "rondonia"},
            {"rr", "roraima"}, {"sc", "santa catarina"}, {"sp", "sao paulo"}, {"se", "sergipe"}, {"to", "tocantins"}};

    /**
     * Presencial só na Bahia (Salvador e região) e híbrido na Bahia ou em MG. Só descarta quando a modalidade e o
     * estado estão escritos no local/modalidade da vaga; sem isso a vaga passa e a avaliação da IA decide.
     */
    public Optional<String> motivoLocal(Vaga v) {
        String t = " " + Texto.normalizar(nvl(v.modalidade()) + " " + nvl(v.local()) + " " + nvl(v.cargo())) + " ";
        if (t.contains(" remot") || t.contains(" remote ") || t.contains(" home office ")) return Optional.empty();
        boolean presencial = t.contains(" presencial ") || t.contains(" on site ") || t.contains(" onsite ");
        boolean hibrido = t.contains(" hibrid") || t.contains(" hybrid ");
        if (!presencial && !hibrido) return Optional.empty();
        String uf = estado(" " + Texto.normalizar(nvl(v.local())) + " ");
        if (uf == null || "ba".equals(uf) || (hibrido && "mg".equals(uf))) return Optional.empty();
        return Optional.of((hibrido ? "híbrido" : "presencial") + " fora de Salvador (" + v.local().trim() + ")");
    }

    /** Sigla do estado citado no local (nome por extenso ou sigla isolada), ou null. */
    static String estado(String local) {
        String achado = null;
        int tam = 0;
        for (String[] e : ESTADOS) {
            // o nome mais longo vence: "mato grosso do sul" antes de "mato grosso", "rio grande do sul" antes de "rio"
            if (local.contains(" " + e[1] + " ") && e[1].length() > tam) {
                achado = e[0];
                tam = e[1].length();
            }
        }
        if (achado != null) return achado;
        for (String[] e : ESTADOS) if (local.contains(" " + e[0] + " ")) return e[0];
        return null;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    /** Vaga escrita em inglês é sempre descartada. */
    public Optional<String> motivoIdioma(Vaga v) {
        return Texto.emIngles(v.cargo() + " " + v.descricao()) ? Optional.of("vaga em inglês") : Optional.empty();
    }
}
