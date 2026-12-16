package com.huber.searchjob.engine;

import com.huber.searchjob.db.KvRepo;
import java.time.Year;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Perguntas que têm resposta certa por regra e não passam pela IA: o modelo grátis errava justamente estas (aceitava
 * mudança para Botucatu, inventava benefícios e tamanho de time, mudava os anos de PHP de uma vaga para outra).
 *
 * <p>{@link #responder} devolve a resposta pronta; {@link #soOCandidatoSabe} marca o que nenhuma IA pode responder
 * (vai direto para a resposta salva ou para Pendências).
 */
@Component
public class RespostasFixas {
    /** Dado fixo com o tempo de cada tecnologia: "PHP desde 2007; Node.js/NodeJS desde 2015; Java: 1 ano; Python: 0". */
    public static final String ANOS = "anos_por_tecnologia";
    public static final String ANOS_PADRAO = "PHP desde 2007; JavaScript desde 2007; Node.js/NodeJS/Node desde 2015;"
            + " MySQL desde 2015; Laravel desde 2021; Vue.js/VueJS/Vue desde 2021; Kafka/Apache Kafka desde 2021;"
            + " AWS desde 2021; MongoDB desde 2023; Elasticsearch desde 2023; Redis desde 2023; Docker: 8 anos;"
            + " React: 3 anos; NestJS: 3 anos; Azure: 2 anos; Terraform: 2 anos; Datadog: 2 anos; Keycloak: 2 anos;"
            + " Java: 1 ano; Python: 0; Go/Golang: 0";

    private final KvRepo kv;

    public RespostasFixas(KvRepo kv) {
        this.kv = kv;
    }

    /** Tecnologia com seus nomes alternativos e os anos de experiência profissional (0 = só conhece). */
    record Tecnologia(String nome, List<String> nomes, int anos) {}

    private static final Pattern DESDE = Pattern.compile("(?i)^(.+?)\\s+desde\\s+(\\d{4})$");
    // aceita "Java: mais de 4 anos (N2, SPOT)" e "Python: 0 profissional (projetos próprios)": antes essas entradas eram
    // ignoradas e a pergunta de anos de Java/Python ia para a IA
    private static final Pattern FIXO = Pattern.compile(
            "(?i)^([^:(]+?)\\s*:\\s*(?:mais de\\s+|cerca de\\s+|\\+\\s*)?(\\d+)\\+?(\\s*anos?)?(\\s+profissiona(?:l|is))?(\\s*\\(.*\\))?$");

    /** Lê {@code anos_por_tecnologia}; entradas fora do formato são ignoradas. */
    static List<Tecnologia> tecnologias(String tabela, int anoAtual) {
        List<Tecnologia> out = new ArrayList<>();
        for (String item : tabela.split(";")) {
            String s = item.trim();
            Matcher d = DESDE.matcher(s);
            Matcher f = FIXO.matcher(s);
            String nomes;
            int anos;
            if (d.matches()) {
                nomes = d.group(1);
                anos = Math.max(0, anoAtual - Integer.parseInt(d.group(2)));
            } else if (f.matches()) {
                nomes = f.group(1);
                anos = Integer.parseInt(f.group(2));
            } else continue;
            List<String> lista = List.of(nomes.split("\\s*/\\s*"));
            out.add(new Tecnologia(lista.get(0).trim(), lista, anos));
        }
        return out;
    }

    List<Tecnologia> tecnologias() {
        return tecnologias(kv.get(KvRepo.DADO, ANOS, ANOS_PADRAO), Year.now().getValue());
    }

    /** Tabela de anos para o prompt da IA (os números que ela tem que usar). */
    public String anosParaPrompt() {
        return tecnologias().stream().map(t -> t.nome() + ": " + anosPorExtenso(t.anos())).collect(Collectors.joining("; "));
    }

    // ---------------------------------------------------------------- regras

    /**
     * Resposta por regra, ou vazio para seguir o fluxo normal (respostas salvas e IA).
     *
     * @param pergunta texto da pergunta, com " [opções: a | b]" no fim quando é radio/select/checkbox
     * @param contextoVaga primeira linha "VAGA: Empresa — Cargo (local, modalidade)" e a descrição
     */
    public Optional<String> responder(String pergunta, String contextoVaga) {
        return responder(pergunta, contextoVaga, null);
    }

    /** @param portal portal em que a vaga foi achada (responde "onde soube da vaga"); null quando não se sabe */
    public Optional<String> responder(String pergunta, String contextoVaga, String portal) {
        String q = semOpcoes(pergunta);
        String n = " " + Texto.normalizar(q) + " ";
        List<String> opcoes = opcoes(pergunta);
        // checkbox só com Sim/Não é escolha única: passa pelas regras como um radio
        if (pergunta.startsWith(Checkboxes.MARCADOR) && !simOuNao(opcoes)) return motivosDaCandidatura(n, opcoes); // o resto fica com a IA
        Optional<String> origem = ondeSoube(n, opcoes, portal);
        if (origem.isPresent()) return origem;
        Optional<String> r = local(q, n, contextoVaga)
                .or(() -> ultimoSalario(n))
                .or(() -> opcoes.isEmpty() ? pretensao(n) : Optional.empty())
                .or(() -> jaTrabalhouNaEmpresa(n, contextoVaga))
                .or(() -> ciente(n))
                .or(() -> parentesco(n))
                .or(() -> pcd(n))
                .or(() -> indicacao(n))
                .or(() -> inicio(n))
                .or(() -> anos(q, n, !opcoes.isEmpty()));
        return r.flatMap(resposta -> opcoes.isEmpty() ? Optional.of(resposta) : escolherOpcao(resposta, opcoes));
    }

    /** Fatos que só o candidato sabe e a IA inventava: benefícios, time atual, salário atual, motivo de saída. */
    public static boolean soOCandidatoSabe(String pergunta) {
        String n = " " + Texto.normalizar(semOpcoes(pergunta)) + " ";
        return n.contains(" beneficio") || n.matches(".* tamanho d[oa] (seu |sua )?(time|equipe) .*")
                || n.matches(".* quantas pessoas .*(time|equipe|lider|gerenci).*")
                || n.matches(".* (salario|remuneracao) (atual|ultim[oa]) .*") || n.matches(".* (ultim[oa]|atual) (salario|remuneracao) .*")
                || n.matches(".* motivo d[ae] (sua )?saida .*") || n.matches(".* por que (voce )?(saiu|deixou|quer sair) .*");
    }

    private static final String[] LOCAL = {" presencial ", " presencialmente ", " mudanca ", " mudar ", " se mudar ",
            " reloca", " realoca", " residir ", " deslocamento ", " deslocar ", " hibrid", " escritorio ", " metro ",
            " proximo a", " proximo ao ", " na cidade ", " ir ate "};

    /** Presencial, híbrido ou mudança: aceita só nos estados das Preferências (mudança, só onde aceita presencial); sem estado claro, não decide. */
    private Optional<String> local(String q, String n, String contextoVaga) {
        boolean fala = false;
        for (String k : LOCAL) fala |= n.contains(k);
        if (!fala || n.contains(" remot")) return Optional.empty();
        String linhaVaga = primeiraLinha(contextoVaga);
        String uf = Optional.ofNullable(Localidade.estado(q)).orElseGet(() -> Localidade.estado(linhaVaga));
        if (uf == null) return Optional.empty();
        boolean hibrido = n.contains(" hibrid") || Texto.normalizar(linhaVaga).contains("hibrid");
        boolean mudanca = n.contains(" mudanca ") || n.contains(" mudar ") || n.contains(" reloca") || n.contains(" realoca");
        Localidade regiao = Localidade.de(kv);
        // mudança só para onde aceita presencial: aceitar presencial num estado já supõe ir morar lá
        if (mudanca) return Optional.of(regiao.aceita(uf, false) ? "Sim, tenho disponibilidade para mudança."
                : "Não tenho disponibilidade para mudança. Topo trabalhar remoto.");
        if (regiao.aceita(uf, hibrido)) return Optional.of("Sim.");
        return Optional.of("Não. Para essa região só consigo trabalhar remoto.");
    }

    private static Optional<String> ciente(String n) {
        boolean termo = n.contains(" estou ciente ") || n.contains(" esta ciente ") || n.contains(" declaro ")
                || n.contains(" aviso de privacidade ") || n.contains(" lgpd ") || n.contains(" politica de privacidade ")
                || n.contains(" concordo ") || n.contains(" aceito os termos ") || n.contains(" autorizo ");
        return termo ? Optional.of("Sim, estou ciente.") : Optional.empty();
    }

    private static Optional<String> parentesco(String n) {
        boolean p = n.contains(" parente") || n.contains(" vinculo familiar ") || n.contains(" grau de parentesco ")
                || n.matches(".* familiar(es)? .*(trabalh|colaborador|empregad|funcionari|atua).*");
        return p ? Optional.of("Não tenho parentes na empresa.") : Optional.empty();
    }

    private static Optional<String> pcd(String n) {
        return n.contains(" pessoa com deficiencia ") || n.contains(" pcd ") || n.contains(" portador de deficiencia ")
                ? Optional.of("Não.") : Optional.empty();
    }

    private static Optional<String> indicacao(String n) {
        boolean ind = n.matches(".* conhece (alguem|algum colaborador|alguma pessoa|pessoas?) .*(trabalh|empresa|conosco|time).*")
                || n.contains(" encaminhou ") || n.contains(" encaminhado ") || n.contains(" foi indicad")
                || n.contains(" indicacao de ") || n.contains(" quem te indicou ") || n.contains(" quem indicou ");
        return ind ? Optional.of("Ninguém me indicou.") : Optional.empty();
    }

    /**
     * "Você já trabalhou no Grupo X?": não, a menos que a empresa da vaga seja uma das {@code areas_de_atuacao} (onde
     * ele trabalhou). A IA levava mais de um minuto para responder isto e às vezes marcava "Sim".
     */
    private Optional<String> jaTrabalhouNaEmpresa(String n, String contextoVaga) {
        if (n.contains(" parente") || n.contains(" familiar")) return Optional.empty();
        String empresa = Texto.normalizar(empresaDaVaga(contextoVaga));
        List<String> nomes = java.util.Arrays.stream(empresa.split(" ")).filter(p -> p.length() >= 4).toList();
        boolean trabalhou = n.matches(".* (trabalhou|atuou|foi colaborador[a]?|foi funcionari[oa]|prestou servico[s]?) .*");
        boolean daEmpresa = n.matches(".* (conosco|aqui|com a gente|nesta empresa|nessa empresa|na empresa|no grupo|na companhia) .*")
                || nomes.stream().anyMatch(p -> n.contains(" " + p + " "));
        boolean ex = n.contains(" ex colaborador") || n.contains(" ex funcionari");
        if (!(trabalhou && daEmpresa) && !(ex && daEmpresa)) return Optional.empty();
        String ondeTrabalhou = Texto.normalizar(kv.get(KvRepo.DADO, CvContexto.AREAS, CvContexto.AREAS_PADRAO));
        for (String palavra : nomes) if (Texto.contemPalavra(ondeTrabalhou, palavra)) return Optional.empty();
        return Optional.of("Não.");
    }

    /**
     * Pretensão/expectativa salarial em campo aberto: CLT pelo padrão ({@code pretensao_clt}), PJ quando a pergunta só
     * fala de PJ e as duas quando pede as duas. A IA free alternava entre 6.000 e 8.000 para a mesma pergunta.
     */
    private Optional<String> pretensao(String n) {
        boolean pede = n.contains(" pretens") || n.matches(".* expectativa (salarial|de salario|de remuneracao).*");
        if (!pede || n.contains(" hora ") || n.contains(" compativel ") || n.contains(" esta de acordo ")) return Optional.empty();
        String clt = kv.get(KvRepo.PREF, "pretensao_clt", "6000");
        String pj = kv.get(KvRepo.PREF, "pretensao_pj", "8000");
        boolean falaPj = n.contains(" pj ") || n.contains(" cooperado ") || n.contains(" pessoa juridica ");
        boolean falaClt = n.contains(" clt ");
        if (falaPj && falaClt) return Optional.of("CLT: R$ " + milhar(clt) + " / PJ: R$ " + milhar(pj));
        return Optional.of((falaPj ? pj : clt).trim()); // sem ponto: campo numérico do LinkedIn recusa "6.000"
    }

    /** "6000" → "6.000" (já formatado ou não numérico: como está). */
    static String milhar(String valor) {
        String v = valor.trim();
        if (!v.matches("\\d{4,}")) return v;
        return String.format(java.util.Locale.forLanguageTag("pt-BR"), "%,d", Long.parseLong(v));
    }

    /** Dado fixo com o último salário/remuneração atual; vazio mantém a pergunta em Pendências. */
    public static final String ULTIMO_SALARIO = "ultimo_salario";

    /**
     * "Último salário", "remuneração atual", "salário atual ou o último": cada redação nova virava pendência e parava a
     * busca, embora a resposta seja sempre a mesma. Pretensão e expectativa não entram aqui.
     */
    private Optional<String> ultimoSalario(String n) {
        boolean atual = n.matches(".* (salario|remuneracao|faixa salarial|pacote)( \\w+){0,3} (atual|ultim[oa]|anterior) .*")
                || n.matches(".* (ultim[oa]|atual) (salario|remuneracao|faixa salarial|pacote) .*")
                || n.contains(" quanto voce ganha ") || n.contains(" quanto ganha hoje ");
        if (!atual || n.contains(" pretens") || n.contains(" expectativa")) return Optional.empty();
        String valor = kv.get(KvRepo.DADO, ULTIMO_SALARIO, "").trim();
        return valor.isEmpty() ? Optional.empty() : Optional.of(valor);
    }

    /** Opções que não são tecnologia nem fato do CV: nunca se marcam só por aparecerem no texto do currículo. */
    static final java.util.Set<String> PALAVRAS_COMUNS = java.util.Set.of("sim", "nao", "yes", "no", "outro", "outros",
            "outra", "outras", "nenhum", "nenhuma", "todos", "todas", "talvez", "prefiro nao informar");

    /** Opções do tipo Sim/Não (com ou sem complemento: "Sim, como efetivo", "Não"). */
    static boolean simOuNao(List<String> opcoes) {
        if (opcoes.size() < 2) return false;
        boolean sim = false;
        boolean nao = false;
        for (String op : opcoes) {
            String o = Texto.normalizar(op);
            if (o.startsWith("sim") || o.equals("yes")) sim = true;
            else if (o.startsWith("nao") || o.equals("no")) nao = true;
            else return false;
        }
        return sim && nao;
    }

    /** "VAGA: Empresa — Cargo (local)" → "Empresa". */
    static String empresaDaVaga(String contextoVaga) {
        String l = primeiraLinha(contextoVaga).replaceFirst("^VAGA:\\s*", "");
        int i = l.indexOf(" — ");
        return i < 0 ? "" : l.substring(0, i);
    }

    /**
     * "Onde/como você soube da vaga?": o portal em que o robô achou a vaga. Com opções, a que cita o portal; se nenhuma
     * cita, LinkedIn (o perfil está lá) e por fim "Outro". Sem portal conhecido, fica com o fluxo normal.
     */
    static Optional<String> ondeSoube(String n, List<String> opcoes, String portal) {
        boolean pergunta = n.matches(".* (onde|como|por onde|atraves de que|por qual meio|qual (canal|meio)) (voce |vc )?"
                + "(encontrou|viu|conheceu|soube|ficou sabendo|chegou|tomou conhecimento|teve conhecimento).*")
                || n.contains(" como soube ") || n.contains(" fonte de recrutamento ") || n.contains(" como chegou ate ");
        if (!pergunta || portal == null || portal.isBlank()) return Optional.empty();
        if (opcoes.isEmpty() || opcoes.equals(List.of("Sem opções"))) return Optional.of(portal);
        for (String alvo : List.of(portal, "linkedin"))
            for (String op : opcoes) if (Texto.contemPalavra(op, alvo)) return Optional.of(op);
        for (String op : opcoes) {
            String o = Texto.normalizar(op);
            if (o.startsWith("outro") || o.startsWith("outra")) return Optional.of(op);
        }
        return Optional.empty();
    }

    private static final List<String> MOTIVOS = List.of("crescimento profissional", "desenvolvimento profissional",
            "inovacao", "tecnologia", "desafio", "carreira", "aprendizado");

    /**
     * Múltipla escolha "o que influenciou/motivou a sua candidatura": crescimento e inovação, nunca salário ou
     * benefícios (a IA marcava "Remuneração / benefícios").
     */
    static Optional<String> motivosDaCandidatura(String n, List<String> opcoes) {
        boolean pergunta = (n.contains(" fatores ") || n.contains(" motivo") || n.contains(" motivou ") || n.contains(" influenci")
                || n.contains(" atraiu ") || n.contains(" chamou sua atencao ")) && (n.contains(" candidat") || n.contains(" vaga ")
                || n.contains(" empresa "));
        if (!pergunta) return Optional.empty();
        List<String> marcadas = new ArrayList<>();
        for (String op : opcoes) {
            String o = " " + Texto.normalizar(op) + " ";
            if (o.contains(" remuneracao ") || o.contains(" salario ") || o.contains(" beneficio")) continue;
            if (MOTIVOS.stream().anyMatch(m -> o.contains(" " + m))) marcadas.add(op);
            if (marcadas.size() == 2) break;
        }
        return marcadas.isEmpty() ? Optional.empty() : Optional.of(String.join(" | ", marcadas));
    }

    private Optional<String> inicio(String n) {
        boolean ini = n.matches(".* disponibilidade (para|de) (o )?inicio .*") || n.contains(" quando pode comecar ")
                || n.contains(" prazo para inicio ") || n.contains(" data de inicio ") || n.contains(" pode iniciar ");
        return ini ? Optional.of(kv.get(KvRepo.DADO, "disponibilidade_inicio", "Imediata.")) : Optional.empty();
    }

    /**
     * Anos com tecnologias da tabela. Uma só ("quantos anos de PHP?") → o número; várias → "PHP: 19 anos, Laravel:
     * 5 anos". Pergunta que cita tecnologia fora da tabela fica com a IA para não responder pela metade.
     */
    private Optional<String> anos(String q, String n, boolean temOpcoes) {
        boolean pedeTempo = n.contains(" anos ") || n.contains(" quanto tempo ") || n.contains(" tempo de experiencia ");
        if (!pedeTempo || n.contains(" carreira ") || n.contains(" area ") || n.contains(" total ")) return Optional.empty();
        List<Tecnologia> citadas = tecnologias().stream()
                .filter(t -> t.nomes().stream().anyMatch(nome -> Texto.contemPalavra(q, nome)))
                .sorted(java.util.Comparator.comparingInt(t -> posicao(q, t))) // na ordem em que a pergunta cita
                .toList();
        if (citadas.isEmpty()) return Optional.empty();
        if (citadas.size() == 1) {
            int a = citadas.get(0).anos();
            return Optional.of(temOpcoes || !n.contains(" quantos anos ") ? anosPorExtenso(a) : String.valueOf(a));
        }
        Map<String, Integer> porNome = new LinkedHashMap<>();
        citadas.forEach(t -> porNome.put(t.nome(), t.anos()));
        String lista = porNome.entrySet().stream().filter(e -> e.getValue() > 0)
                .map(e -> e.getKey() + ": " + anosPorExtenso(e.getValue())).collect(Collectors.joining(", "));
        String sem = porNome.entrySet().stream().filter(e -> e.getValue() == 0).map(Map.Entry::getKey)
                .collect(Collectors.joining(" e "));
        return Optional.of(lista + (lista.isEmpty() ? "" : ". ") + (sem.isEmpty() ? "" : sem + " só conheço o básico, sem uso no trabalho."));
    }

    /** Onde a tecnologia aparece primeiro na pergunta (qualquer um dos nomes). */
    private static int posicao(String q, Tecnologia t) {
        String n = Texto.normalizar(q);
        int menor = Integer.MAX_VALUE;
        for (String nome : t.nomes()) {
            var m = java.util.regex.Pattern.compile("(?<![a-z0-9])" + java.util.regex.Pattern.quote(Texto.normalizar(nome))
                    + "(?![a-z0-9])").matcher(n);
            if (m.find()) menor = Math.min(menor, m.start());
        }
        return menor;
    }

    static String anosPorExtenso(int anos) {
        return anos == 0 ? "sem experiência profissional" : anos == 1 ? "1 ano" : anos + " anos";
    }

    // ---------------------------------------------------------------- opções

    /** Opção que corresponde à resposta: "Sim"/"Não" pela primeira palavra, anos pela faixa que os contém. */
    static Optional<String> escolherOpcao(String resposta, List<String> opcoes) {
        String r = Texto.normalizar(resposta);
        boolean nao = r.startsWith("nao") || r.startsWith("ninguem") || r.startsWith("sem ");
        boolean sim = r.startsWith("sim");
        Matcher num = Pattern.compile("^(\\d+)").matcher(r);
        for (String op : opcoes) {
            String o = Texto.normalizar(op);
            if (nao && (o.startsWith("nao") || o.startsWith("nenhum"))) return Optional.of(op);
            if (sim && (o.startsWith("sim") || o.startsWith("estou ciente") || o.startsWith("concordo") || o.startsWith("li e"))) return Optional.of(op);
        }
        if (num.find()) {
            int a = Integer.parseInt(num.group(1));
            for (String op : opcoes) if (dentroDaFaixa(a, Texto.normalizar(op))) return Optional.of(op);
        }
        return Optional.empty();
    }

    /** "1 a 3 anos", "de 3 a 5", "mais de 5 anos", "acima de 10", "menos de 1 ano", "5+". */
    static boolean dentroDaFaixa(int anos, String o) {
        Matcher m = Pattern.compile("(\\d+)\\s*(a|ate|e)\\s*(\\d+)").matcher(o);
        if (m.find()) return anos >= Integer.parseInt(m.group(1)) && anos <= Integer.parseInt(m.group(3));
        m = Pattern.compile("(mais de|acima de|a partir de|superior a)\\s*(\\d+)").matcher(o);
        if (m.find()) return anos > Integer.parseInt(m.group(2)) || o.contains("a partir") && anos == Integer.parseInt(m.group(2));
        m = Pattern.compile("(menos de|abaixo de|ate)\\s*(\\d+)").matcher(o);
        if (m.find()) return anos < Integer.parseInt(m.group(2));
        m = Pattern.compile("^(\\d+)\\s*(anos?)?$").matcher(o);
        return m.find() && anos == Integer.parseInt(m.group(1));
    }

    static List<String> opcoes(String pergunta) {
        int i = pergunta.lastIndexOf("[opções:");
        if (i < 0 || !pergunta.endsWith("]")) return List.of();
        return List.of(pergunta.substring(i + 8, pergunta.length() - 1).trim().split("\\s*\\|\\s*"));
    }

    static String semOpcoes(String pergunta) {
        String p = pergunta.replace(Checkboxes.MARCADOR, "");
        int i = p.lastIndexOf("[opções:");
        return i < 0 ? p : p.substring(0, i).trim();
    }

    private static String primeiraLinha(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }
}
