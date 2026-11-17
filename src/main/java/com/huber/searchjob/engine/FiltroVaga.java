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

    /**
     * Título com um termo de {@code excluir_titulos} (estágio, júnior, jovem aprendiz...), como palavra inteira:
     * antes a preferência só era semeada e cada uma dessas vagas gastava uma avaliação da IA.
     */
    public Optional<String> motivoTitulo(Vaga v) {
        for (String termo : kv.get(KvRepo.PREF, "excluir_titulos", "").split(",")) {
            String t = termo.trim();
            if (!t.isEmpty() && Texto.contemPalavra(nvl(v.cargo()), t)) return Optional.of("título excluído (" + t + ")");
        }
        return Optional.empty();
    }

    /** Padrão de {@code exigir_titulos}: o título precisa ter um destes para ser vaga de software. */
    public static final String EXIGIR_TITULOS_PADRAO = "desenvolvedor,desenvolvedora,developer,dev,programador,programadora,"
            + "software,arquiteto,arquiteta,architect,full stack,fullstack,backend,back end,frontend,front end,"
            + "tech lead,techlead,lider tecnico,lider de desenvolvimento,analista de sistemas,analista de desenvolvimento,"
            + "desenvolvimento de sistemas,java,php,node,nodejs,react,laravel,vue,javascript,typescript";

    /** Padrão de {@code excluir_cargos}: "programador" de indústria, logística ou manutenção, não de software. */
    public static final String EXCLUIR_CARGOS_PADRAO = "pcp,pcm,cnc,cam,cad,clp,plc,escala,producao,usinagem,torno,"
            + "operador,operadora,soldador,mecanico,eletricista,manutencao,montagem,tripulantes,desenvolvedor de negocios,"
            + "desenvolvedora de negocios,desenvolvimento de negocios,desenvolvedor comercial,frota,logistica,transporte,"
            + "programador de servicos,usd,dolar,professor,professora,instrutor,instrutora,trainee,suporte,supervisor,supervisora";

    /**
     * Cargo fora de software, por código: a busca por "programador" traz "Programador de PCP", "Programador CAM",
     * "Programador de Escala"... e a IA free às vezes aprovava. Descarta quando o título tem um termo de
     * {@code excluir_cargos} ou não tem nenhum de {@code exigir_titulos}.
     */
    public Optional<String> motivoCargo(Vaga v) {
        String cargo = nvl(v.cargo());
        for (String termo : kv.get(KvRepo.PREF, "excluir_cargos", EXCLUIR_CARGOS_PADRAO).split(",")) {
            String t = termo.trim();
            if (!t.isEmpty() && Texto.contemPalavra(cargo, t)) return Optional.of("cargo fora de software (" + t + ")");
        }
        // linguagem que você não tem no título ("Python Developer", "Desenvolvedor .NET"): a IA free chegava a aprovar
        for (String termo : kv.get(KvRepo.PREF, "stack_proibida", "").split(",")) {
            String t = termo.trim();
            if (!t.isEmpty() && CathoDriver.mencionaTermo(cargo, t)) return Optional.of("stack fora do perfil no título (" + t + ")");
        }
        String exigir = kv.get(KvRepo.PREF, "exigir_titulos", EXIGIR_TITULOS_PADRAO);
        if (exigir.isBlank()) return Optional.empty();
        for (String termo : exigir.split(",")) {
            String t = termo.trim();
            if (!t.isEmpty() && Texto.contemPalavra(cargo, t)) return Optional.empty();
        }
        return Optional.of("título sem termo de software (exigir_titulos)");
    }

    /** Vaga escrita em inglês é sempre descartada. */
    public Optional<String> motivoIdioma(Vaga v) {
        return Texto.emIngles(v.cargo() + " " + v.descricao()) ? Optional.of("vaga em inglês") : Optional.empty();
    }
}
