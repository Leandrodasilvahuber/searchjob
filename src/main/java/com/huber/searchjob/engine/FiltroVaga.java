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

    /**
     * Presencial e híbrido só nos estados das Preferências (ver {@link Localidade}). Só descarta quando a modalidade e o
     * estado estão escritos no local/modalidade da vaga; sem isso a vaga passa e a avaliação da IA decide.
     */
    public Optional<String> motivoLocal(Vaga v) {
        String t = " " + Texto.normalizar(nvl(v.modalidade()) + " " + nvl(v.local()) + " " + nvl(v.cargo())) + " ";
        if (t.contains(" remot") || t.contains(" remote ") || t.contains(" home office ")) return Optional.empty();
        boolean presencial = t.contains(" presencial ") || t.contains(" on site ") || t.contains(" onsite ");
        boolean hibrido = t.contains(" hibrid") || t.contains(" hybrid ");
        if (!presencial && !hibrido) return Optional.empty();
        String uf = Localidade.estado(nvl(v.local()));
        if (uf == null || Localidade.de(kv).aceita(uf, hibrido)) return Optional.empty();
        return Optional.of((hibrido ? "híbrido" : "presencial") + " fora da região aceita (" + v.local().trim() + ")");
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    /** Vaga escrita em inglês é sempre descartada. */
    public Optional<String> motivoIdioma(Vaga v) {
        return Texto.emIngles(v.cargo() + " " + v.descricao()) ? Optional.of("vaga em inglês") : Optional.empty();
    }
}
