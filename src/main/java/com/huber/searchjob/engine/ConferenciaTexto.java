package com.huber.searchjob.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Confere sem IA o texto que a IA escreveu: palavras de LinkedIn, nome da empresa, tamanho, repetição da pergunta e,
 * principalmente, fato inventado (nome próprio ou número que não está no currículo, nos dados, na pergunta nem na vaga).
 * Cada problema vira uma instrução curta para a reescrita.
 */
final class ConferenciaTexto {
    private ConferenciaTexto() {}

    static final List<String> PROIBIDAS = List.of("possuo", "atuo", "atuei", "atuando", "atuacao", "domino", "no entanto",
            "alem disso", "agregar valor", "apaixonado", "dinamico", "solida", "robusto", "alta escala", "desafio",
            "expertise", "focado", "contribui significativamente", "sinergia", "proatividade");
    static final int TAMANHO_MAXIMO = 300;

    /** Palavras com maiúscula que não são fato: começo de frase já é ignorado; estas aparecem no meio. */
    private static final Set<String> COMUNS = Set.of("Sim", "Não", "Eu", "Hoje", "Também", "Já", "Na", "No", "Em", "Uso",
            "Brasil", "PJ", "CLT", "API", "APIs", "REST", "RESTful", "JSON", "SQL", "CI", "CD", "IA", "LLM", "LLMs", "TI");
    private static final Pattern PALAVRA_MAIUSCULA = Pattern.compile("(?<![\\p{L}\\d])(\\p{Lu}[\\p{L}\\d.+#-]*)");
    private static final Pattern NUMERO = Pattern.compile("(?<![\\d.,])(\\d+(?:[.,]\\d+)*)");

    /**
     * @param fonte tudo que é verdade para esta resposta (currículo, dados fixos, tabela de anos, pergunta e vaga)
     * @param temLimite o campo tem limite próprio: o teto de tamanho padrão não vale
     */
    static List<String> problemas(String texto, String pergunta, String empresa, String fonte, boolean temLimite) {
        List<String> p = new ArrayList<>();
        String n = " " + Texto.normalizar(texto) + " ";
        for (String w : PROIBIDAS) if (n.contains(" " + w + " ")) p.add("tirar \"" + w + "\"");
        String e = Texto.normalizar(empresa);
        if (e.length() >= 3 && n.contains(" " + e + " ")) p.add("não citar o nome da empresa (" + empresa + ")");
        if (texto.contains("—") || texto.contains("!")) p.add("sem travessão e sem exclamação");
        if (!temLimite && texto.length() > TAMANHO_MAXIMO)
            p.add("encurtar para até 250 caracteres, com um caso só (está com " + texto.length() + ")");
        if (repetePergunta(texto, pergunta)) p.add("não repetir a pergunta: comece direto pela resposta");
        Set<String> nomes = nomesInventados(texto, fonte);
        if (!nomes.isEmpty()) p.add("tirar o que não está no currículo: " + String.join(", ", nomes));
        Set<String> numeros = numerosInventados(texto, fonte);
        if (!numeros.isEmpty()) p.add("tirar os números que não estão no currículo: " + String.join(", ", numeros));
        return p;
    }

    /** As 5 primeiras palavras da resposta (sem "sim/não") são as da pergunta: o modelo parafraseou em vez de responder. */
    static boolean repetePergunta(String texto, String pergunta) {
        String t = Texto.normalizar(texto).replaceFirst("^(sim|nao)\\s+", "");
        String q = " " + Texto.normalizar(RespostasFixas.semOpcoes(pergunta)) + " ";
        String[] w = t.split(" ");
        if (w.length < 6) return false;
        return q.contains(" " + String.join(" ", Arrays.copyOfRange(w, 0, 5)) + " ");
    }

    /** Nome próprio (maiúscula fora do começo de frase) que não aparece na fonte. */
    static Set<String> nomesInventados(String texto, String fonte) {
        String f = " " + Texto.normalizar(fonte) + " ";
        String colado = f.replace(" ", ""); // "Datacempro" vale para "Data Cempro"
        Set<String> out = new LinkedHashSet<>();
        for (String frase : texto.split("(?<=[.!?:;])\\s+|\\n+")) {
            Matcher m = PALAVRA_MAIUSCULA.matcher(frase.trim());
            boolean primeira = true;
            while (m.find()) {
                String w = m.group(1).replaceAll("[.\\-]+$", "");
                boolean inicio = primeira && m.start() == 0;
                primeira = false;
                if (inicio || w.length() < 2 || COMUNS.contains(w)) continue;
                String nw = Texto.normalizar(w);
                if (!nw.isEmpty() && !f.contains(" " + nw + " ") && !colado.contains(nw.replace(" ", ""))) out.add(w);
            }
        }
        return out;
    }

    /** Número (anos, %, pessoas, valores) que não aparece na fonte. */
    static Set<String> numerosInventados(String texto, String fonte) {
        Set<String> conhecidos = new LinkedHashSet<>();
        Matcher f = NUMERO.matcher(fonte);
        while (f.find()) conhecidos.add(semPontuacao(f.group(1)));
        Set<String> out = new LinkedHashSet<>();
        Matcher m = NUMERO.matcher(texto);
        while (m.find()) {
            String num = semPontuacao(m.group(1));
            if (!conhecidos.contains(num)) out.add(m.group(1));
        }
        return out;
    }

    private static String semPontuacao(String n) {
        return n.replaceAll("[.,]", "");
    }
}
