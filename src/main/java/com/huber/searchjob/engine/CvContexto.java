package com.huber.searchjob.engine;

import com.huber.searchjob.db.CvRepo;
import com.huber.searchjob.db.KvRepo;
import com.huber.searchjob.db.Situacao;
import com.huber.searchjob.db.SituacaoRepo;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Monta o contexto (CV + respostas salvas) enviado à IA. Sempre lido do banco, nunca do .md. */
@Component
public class CvContexto {
    private final CvRepo cvs;
    private final SituacaoRepo situacoes;
    private final KvRepo kv;
    private final RespostasFixas fixas;

    public CvContexto(CvRepo cvs, SituacaoRepo situacoes, KvRepo kv, RespostasFixas fixas) {
        this.kv = kv;
        this.fixas = fixas;
        this.cvs = cvs;
        this.situacoes = situacoes;
    }

    /** Texto completo do primeiro CV com texto (hoje há um só: Leandro_Huber_CV, a fonte de verdade). */
    public String textoCvs() {
        return cvs.todos().stream().filter(c -> c.textoExtraido() != null && !c.textoExtraido().isBlank())
                .map(c -> "### " + c.nome() + "\n" + c.textoExtraido())
                .limit(1).collect(Collectors.joining("\n"));
    }

    private static final Pattern CPF = Pattern.compile("\\d{3}\\.?\\d{3}\\.?\\d{3}-?\\d{2}");
    private static final Set<String> CHAVES_SENSIVEIS =
            Set.of("cpf", "rg", "pai", "mae", "senha", "nascimento", "banc", "documento");

    /** Dados fixos que podem ir a um LLM: sem CPF, RG, filiação, nascimento nem dados bancários. */
    public Map<String, String> dadosParaPrompt() {
        Map<String, String> out = new LinkedHashMap<>();
        kv.todos(KvRepo.DADO).forEach((k, v) -> {
            if (!sensivel(k) && !CPF.matcher(v).find()) out.put(k, v);
        });
        return out;
    }

    private static boolean sensivel(String texto) {
        String n = Texto.normalizar(texto);
        return Arrays.stream(n.split(" ")).anyMatch(CHAVES_SENSIVEIS::contains)
                || n.contains("nome da mae") || n.contains("banc");
    }

    /** As {@code max} respostas salvas mais parecidas com a pergunta (a base inteira não cabe no pedido à IA). */
    public String respostasSalvas(String pergunta, int max) {
        return situacoes.ativas().stream()
                .filter(s -> !"personalizada".equals(s.tipo())) // instrução para a IA, não é resposta
                // só as que você deu ou confirmou: as da própria IA puxavam valores antigos errados (Java 8 anos sem emprego em Java)
                .filter(s -> !"ia".equals(s.origem()))
                .filter(s -> !sensivel(s.padraoPergunta()) && !CPF.matcher(String.valueOf(s.promptOuResposta())).find())
                .sorted(Comparator.comparingDouble((Situacao s) -> -Texto.similaridade(pergunta, s.padraoPergunta())))
                .limit(max)
                .map((Situacao s) -> "- " + s.padraoPergunta() + " => " + s.promptOuResposta())
                .collect(Collectors.joining("\n"));
    }

    /** Dado fixo com as áreas de negócio em que o candidato trabalhou (o resto ele não tem). */
    public static final String AREAS = "areas_de_atuacao";
    public static final String AREAS_PADRAO = "judiciário (Hammer Consult), agronegócio (DigiFarmz), ERP de gestão empresarial"
            + " (Data Cempro, SYGECOM: cupom fiscal, NFC-e, NF-e, PIX e contábil, ou seja, sistema fiscal, financeiro e de"
            + " pagamento), monitoramento (SPOT) e varejo (James Tip)";

    /**
     * O que o próprio candidato corrigiu ou completou no currículo, em lista. Vai depois do currículo no pedido: o modelo
     * pequeno segue o último que leu.
     */
    public String fatosDoCandidato() {
        String fora = kv.get(KvRepo.DADO, "conhecimentos_fora_do_cv", "");
        return (fora.isBlank() ? "" : "- " + fora + "\n")
                + "- " + Localidade.de(kv).regraParaPrompt() + "\n"
                + "- Áreas em que trabalhou: " + kv.get(KvRepo.DADO, AREAS, AREAS_PADRAO) + ". Qualquer outra área: não tem"
                + " experiência.\n"
                + "- Números, porcentagens, nomes de colegas e resultados: só os que estão escritos no currículo.";
    }

    /** Tempo de cada tecnologia, já calculado (o pedido manda usar estes números). */
    public String anosPorTecnologia() {
        return fixas.anosParaPrompt();
    }

    /** Tudo que é verdade para conferir um texto da IA: currículo, dados fixos, preferências, tabela de anos, pergunta e vaga. */
    public String fonteDeVerdade(String pergunta, String contextoVaga, String cvTexto) {
        return String.join("\n", cvTexto == null ? textoCvs() : cvTexto, String.valueOf(kv.todos(KvRepo.DADO)),
                String.valueOf(kv.todos(KvRepo.PREF)), anosPorTecnologia(), kv.get(KvRepo.DADO, RespostasFixas.ANOS, ""),
                pergunta, contextoVaga == null ? "" : contextoVaga);
    }
}
