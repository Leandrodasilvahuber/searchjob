package com.huber.searchjob.engine;

import com.huber.searchjob.db.KvRepo;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Onde o candidato aceita trabalhar: remoto sempre; presencial e híbrido só nos estados das Preferências
 * {@code presencial_estados} e {@code hibrido_estados}. Uma regra só para o filtro de vagas, as respostas fixas e o prompt.
 */
public final class Localidade {
    /** Os nove estados do Nordeste e Minas Gerais: presencial, híbrido e remoto. */
    public static final String NORDESTE_MG = "al,ba,ce,ma,pb,pe,pi,rn,se,mg";
    public static final String PRESENCIAL = "presencial_estados";
    public static final String HIBRIDO = "hibrido_estados";
    public static final String PRESENCIAL_PADRAO = NORDESTE_MG;
    public static final String HIBRIDO_PADRAO = NORDESTE_MG;

    private static final Map<String, String> NOMES = Map.ofEntries(Map.entry("acre", "ac"), Map.entry("alagoas", "al"),
            Map.entry("amapa", "ap"), Map.entry("amazonas", "am"), Map.entry("bahia", "ba"), Map.entry("ceara", "ce"),
            Map.entry("distrito federal", "df"), Map.entry("espirito santo", "es"), Map.entry("goias", "go"),
            Map.entry("maranhao", "ma"), Map.entry("mato grosso", "mt"), Map.entry("mato grosso do sul", "ms"),
            Map.entry("minas gerais", "mg"), Map.entry("para", "pa"), Map.entry("paraiba", "pb"), Map.entry("parana", "pr"),
            Map.entry("pernambuco", "pe"), Map.entry("piaui", "pi"), Map.entry("rio de janeiro", "rj"),
            Map.entry("rio grande do norte", "rn"), Map.entry("rio grande do sul", "rs"), Map.entry("rondonia", "ro"),
            Map.entry("roraima", "rr"), Map.entry("santa catarina", "sc"), Map.entry("sao paulo", "sp"),
            Map.entry("sergipe", "se"), Map.entry("tocantins", "to"),
            // capitais e cidades que aparecem sem o estado
            Map.entry("salvador", "ba"), Map.entry("lauro de freitas", "ba"), Map.entry("camacari", "ba"),
            Map.entry("feira de santana", "ba"), Map.entry("belo horizonte", "mg"), Map.entry("uberlandia", "mg"),
            Map.entry("contagem", "mg"), Map.entry("curitiba", "pr"), Map.entry("porto alegre", "rs"),
            Map.entry("florianopolis", "sc"), Map.entry("recife", "pe"), Map.entry("fortaleza", "ce"),
            Map.entry("brasilia", "df"), Map.entry("campinas", "sp"), Map.entry("goiania", "go"), Map.entry("manaus", "am"),
            Map.entry("belem", "pa"), Map.entry("vitoria", "es"), Map.entry("natal", "rn"), Map.entry("joao pessoa", "pb"),
            Map.entry("maceio", "al"), Map.entry("aracaju", "se"), Map.entry("teresina", "pi"), Map.entry("sao luis", "ma"),
            Map.entry("cuiaba", "mt"), Map.entry("campo grande", "ms"),
            // Nordeste e MG (região aceita): cidades grandes do interior que aparecem sem o estado
            Map.entry("vitoria da conquista", "ba"), Map.entry("ilheus", "ba"), Map.entry("itabuna", "ba"),
            Map.entry("juazeiro", "ba"), Map.entry("juazeiro do norte", "ce"), Map.entry("sobral", "ce"),
            Map.entry("caucaia", "ce"), Map.entry("olinda", "pe"), Map.entry("jaboatao dos guararapes", "pe"),
            Map.entry("caruaru", "pe"), Map.entry("petrolina", "pe"), Map.entry("campina grande", "pb"),
            Map.entry("mossoro", "rn"), Map.entry("parnamirim", "rn"), Map.entry("arapiraca", "al"),
            Map.entry("imperatriz", "ma"), Map.entry("parnaiba", "pi"), Map.entry("nossa senhora do socorro", "se"),
            Map.entry("juiz de fora", "mg"), Map.entry("betim", "mg"), Map.entry("uberaba", "mg"),
            Map.entry("montes claros", "mg"), Map.entry("ipatinga", "mg"), Map.entry("governador valadares", "mg"),
            Map.entry("nova lima", "mg"), Map.entry("pocos de caldas", "mg"));
    private static final Set<String> SIGLAS = Set.copyOf(NOMES.values());
    /** Sigla em maiúsculas depois de "/", "-", "," ou "(" ("Botucatu/SP", "Recife - PE"): "se" e "para" soltos são palavras. */
    private static final Pattern SIGLA = Pattern.compile("[/,(\\-–]\\s*([A-Z]{2})\\b");

    private final Set<String> presencial;
    private final Set<String> hibrido;

    public Localidade(String presencial, String hibrido) {
        this.presencial = siglas(presencial);
        this.hibrido = siglas(hibrido);
    }

    public static Localidade de(KvRepo kv) {
        return new Localidade(Objects.requireNonNullElse(kv.get(KvRepo.PREF, PRESENCIAL, PRESENCIAL_PADRAO), PRESENCIAL_PADRAO),
                Objects.requireNonNullElse(kv.get(KvRepo.PREF, HIBRIDO, HIBRIDO_PADRAO), HIBRIDO_PADRAO));
    }

    private static Set<String> siglas(String lista) {
        return Arrays.stream(lista.toLowerCase().split("[,;\\s]+")).filter(SIGLAS::contains).collect(Collectors.toSet());
    }

    /** O candidato aceita trabalhar no estado {@code uf} nessa modalidade (híbrido também vale onde aceita presencial). */
    public boolean aceita(String uf, boolean ehHibrido) {
        return presencial.contains(uf) || ehHibrido && hibrido.contains(uf);
    }

    /** Sigla do estado citado no texto (cidade, nome por extenso ou sigla), ou null. O nome mais longo vence. */
    public static String estado(String texto) {
        String n = " " + Texto.normalizar(texto) + " ";
        String achado = null;
        int tam = 0;
        boolean para = texto != null && texto.toLowerCase(java.util.Locale.ROOT).contains("pará");
        for (var e : NOMES.entrySet()) {
            // "para" sem acento é a preposição: o Pará só vale escrito "Pará" (ou com a sigla)
            if (e.getKey().equals("para") && !para) continue;
            // "mato grosso do sul" antes de "mato grosso", "rio grande do sul" antes de "rio"
            if (e.getKey().length() > tam && n.contains(" " + e.getKey() + " ")) {
                achado = e.getValue();
                tam = e.getKey().length();
            }
        }
        if (achado != null) return achado;
        String t = texto == null ? "" : texto.trim();
        if (SIGLAS.contains(t.toLowerCase()) && t.length() == 2) return t.toLowerCase(); // o local é só "SP"
        Matcher m = SIGLA.matcher(t);
        while (m.find()) if (SIGLAS.contains(m.group(1).toLowerCase())) return m.group(1).toLowerCase();
        return null;
    }

    /** Frase para o prompt da IA, gerada das Preferências. */
    public String regraParaPrompt() {
        return "Modalidade: remoto de qualquer lugar do Brasil; presencial só em " + nomes(presencial)
                + "; híbrido só em " + nomes(hibrido) + ". Fora disso, ou mudança de cidade: não (topa remoto).";
    }

    private static String nomes(Set<String> ufs) {
        return ufs.isEmpty() ? "nenhum estado" : ufs.stream().sorted().map(String::toUpperCase).collect(Collectors.joining(", "));
    }
}
