package com.huber.searchjob.engine;

import com.huber.searchjob.db.KvRepo;
import java.time.LocalDate;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
        if (remota(t)) return Optional.empty();
        boolean presencial = t.contains(" presencial ") || t.contains(" on site ") || t.contains(" onsite ");
        boolean hibrido = t.contains(" hibrid") || t.contains(" hybrid ");
        if (somenteRemoto()) {
            // modalidade/local sem "remoto": vale a descrição, desde que o cartão não diga presencial/híbrido
            if (!presencial && !hibrido && remota(" " + Texto.normalizar(nvl(v.descricao())) + " ")) return Optional.empty();
            return Optional.of("não é remota (somente_remoto)");
        }
        if (!presencial && !hibrido) return Optional.empty();
        String uf = Localidade.estado(nvl(v.local()));
        if (uf == null || Localidade.de(kv).aceita(uf, hibrido)) return Optional.empty();
        return Optional.of((hibrido ? "híbrido" : "presencial") + " fora da região aceita (" + v.local().trim() + ")");
    }

    /** Preferência {@code somente_remoto} ("sim" liga): presencial e híbrido são descartados em qualquer estado. */
    public boolean somenteRemoto() {
        return Texto.normalizar(kv.get(KvRepo.PREF, "somente_remoto", "nao")).matches("sim|s|true|1");
    }

    private static boolean remota(String t) {
        return t.contains(" remot") || t.contains(" remote ") || t.contains(" home office ") || t.contains(" homeoffice ")
                || t.contains(" 100% remot") || t.contains(" anywhere ");
    }

    private static final Pattern REAIS = Pattern.compile("r\\$\\s*(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,\\d{1,2})?(\\s*mil\\b|\\s*k\\b)?");

    /**
     * Salário escrito na vaga abaixo de {@code salario_minimo} (padrão 2000): vale o maior valor em R$ da vaga
     * (faixa "R$ 1.500 a R$ 2.500" passa). Valor abaixo de R$ 300 é por hora/dia ou benefício e não conta. Vaga sem
     * salário escrito passa ("a combinar").
     */
    public Optional<String> motivoSalario(Vaga v) {
        int minimo = kv.inteiro(KvRepo.PREF, "salario_minimo", 2000);
        if (minimo <= 0) return Optional.empty();
        Long maior = maiorValor(nvl(v.cargo()) + " " + nvl(v.descricao()));
        if (maior == null || maior >= minimo) return Optional.empty();
        return Optional.of("salário abaixo de R$ " + minimo + " (R$ " + maior + ")");
    }

    static Long maiorValor(String texto) {
        String t = texto.toLowerCase();
        Matcher m = REAIS.matcher(t);
        Long maior = null;
        while (m.find()) {
            long valor = Long.parseLong(m.group(1).replace(".", ""));
            if (m.group(2) != null) valor *= 1000;
            if (valor >= 300 && !beneficio(t, m.start()) && (maior == null || valor > maior)) maior = valor;
        }
        return maior;
    }

    private static final Pattern BENEFICIO = Pattern.compile("benef[ií]cio|\\bva\\b|\\bvr\\b|vale|alimenta[cç][aã]o|refei[cç][aã]o"
            + "|aux[ií]lio|ajuda de custo|b[oô]nus|\\bplr\\b|premia[cç][aã]o|seguro|gympass|wellhub|totalpass|flash|caju|swile|"
            + "home office no valor|day off|anivers[aá]rio");
    private static final Pattern SALARIO = Pattern.compile("sal[aá]rio|remunera[cç][aã]o|faixa|bolsa|pagamento|clt|\\bpj\\b|mensal bruto|bruto");

    /**
     * Valor em R$ de benefício (VA/VR, auxílio, ajuda de custo, bônus): "Benefícios: VA e VR R$ 1.600" e "ajuda de custo
     * de R$ 500" descartavam vagas sem salário escrito. Vale o termo mais próximo antes do valor, na mesma frase.
     */
    static boolean beneficio(String texto, int posicaoValor) {
        String antes = texto.substring(Math.max(0, posicaoValor - 70), posicaoValor);
        // "R$ 1.600,00" tem ponto: corta só em ponto seguido de espaço (fim de frase)
        int fimFrase = antes.lastIndexOf(". ");
        antes = antes.substring(Math.max(fimFrase, Math.max(antes.lastIndexOf('\n'), antes.lastIndexOf(';'))) + 1);
        int b = ultimo(BENEFICIO, antes);
        return b >= 0 && b > ultimo(SALARIO, antes);
    }

    private static int ultimo(Pattern p, String s) {
        Matcher m = p.matcher(s);
        int i = -1;
        while (m.find()) i = m.start();
        return i;
    }

    /** Padrão de {@code stacks_aceitas}: linguagens que a IA aceita em qualquer nível, mesmo sem anos de experiência. */
    public static final String STACKS_ACEITAS_PADRAO = "java,python";

    /** Padrão de {@code junior_stacks}: júnior só entra com uma destas linguagens no título ou na descrição. */
    public static final String JUNIOR_STACKS_PADRAO = "java,python,golang,go";

    private static boolean ehTermoJunior(String termo) {
        String t = Texto.normalizar(termo);
        return t.equals("junior") || t.equals("jr");
    }

    /** Vaga júnior com uma das {@code junior_stacks}; "go" sozinho só vale no título (na descrição é "go live"...). */
    public boolean juniorPermitida(Vaga v) {
        String stacks = kv.get(KvRepo.PREF, "junior_stacks", JUNIOR_STACKS_PADRAO);
        for (String termo : (stacks == null ? JUNIOR_STACKS_PADRAO : stacks).split(",")) {
            String t = termo.trim();
            if (t.isEmpty()) continue;
            if (Texto.contemPalavra(nvl(v.cargo()), t)) return true;
            if (!Texto.normalizar(t).equals("go") && Texto.contemPalavra(nvl(v.descricao()), t)) return true;
        }
        return false;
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
            if (t.isEmpty() || !Texto.contemPalavra(nvl(v.cargo()), t)) continue;
            if (ehTermoJunior(t)) {
                if (juniorPermitida(v)) continue;
                return Optional.of("júnior fora de Java/Python/Go (junior_stacks)");
            }
            return Optional.of("título excluído (" + t + ")");
        }
        return Optional.empty();
    }

    /** Padrão de {@code exigir_titulos}: o título precisa ter um destes para ser vaga de software. */
    public static final String EXIGIR_TITULOS_PADRAO = "desenvolvedor,desenvolvedora,developer,dev,programador,programadora,"
            + "software,arquiteto,arquiteta,architect,full stack,fullstack,backend,back end,frontend,front end,"
            + "tech lead,techlead,lider tecnico,lider de desenvolvimento,analista de sistemas,analista de desenvolvimento,"
            + "desenvolvimento de sistemas,analista desenvolvedor,engenheiro,engenheira,engineer,"
            + "java,php,node,nodejs,react,laravel,vue,javascript,typescript,python,golang";

    /** Padrão de {@code excluir_cargos}: "programador" de indústria, logística ou manutenção, não de software. */
    public static final String EXCLUIR_CARGOS_PADRAO = "pcp,pcm,cnc,cam,cad,clp,plc,escala,producao,usinagem,torno,"
            + "operador,operadora,soldador,mecanico,eletricista,manutencao,montagem,tripulantes,desenvolvedor de negocios,"
            + "desenvolvedora de negocios,desenvolvimento de negocios,desenvolvedor comercial,frota,logistica,transporte,"
            + "programador de servicos,usd,dolar,professor,professora,instrutor,instrutora,trainee,suporte,supervisor,supervisora,"
            + "civil,vendas,sales,quimico,ambiental,agronomo,seguranca do trabalho,orcamentista,"
            // "engenheiro"/"engineer" em exigir_titulos deixava passar dados, SRE, cloud, DevOps e QA: só vaga de dev
            + "sre,site reliability,engenheiro de dados,engenheira de dados,engenheiro a de dados,engenharia de dados,"
            + "data engineer,analista de dados,cientista de dados,ciencia de dados,data scientist,cloud engineer,"
            + "engenheiro cloud,engenheiro de cloud,engenheiro devops,engenheira devops,engenheiro a devops,devops engineer,"
            + "qa,quality assurance,tester,analista de testes,engenheiro de testes,test engineer,dba,"
            + "infraestrutura,service desk,help desk";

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
