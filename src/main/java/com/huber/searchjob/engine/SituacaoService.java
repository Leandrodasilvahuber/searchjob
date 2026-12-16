package com.huber.searchjob.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.huber.searchjob.db.CandidaturaRepo;
import com.huber.searchjob.db.Cv;
import com.huber.searchjob.db.KvRepo;
import com.huber.searchjob.db.Situacao;
import com.huber.searchjob.db.SituacaoRepo;
import com.huber.searchjob.db.TextoGeradoRepo;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Responde as perguntas dos formulários, nesta ordem:
 * <ol>
 *   <li>dado sensível (RG, pai, senha, banco): nunca responde, a vaga é pulada;</li>
 *   <li>regra fixa ({@link RespostasFixas}): presencial/mudança, LGPD, parentesco, PcD, indicação, início, anos;</li>
 *   <li>o que só o candidato sabe (benefícios, time atual...): resposta salva dele ou Pendências, sem IA;</li>
 *   <li>texto livre: a IA escreve sob medida para a vaga e {@link ConferenciaTexto} confere;</li>
 *   <li>pergunta objetiva: a IA responde em JSON com as respostas salvas de referência; sem resposta, Pendências.</li>
 * </ol>
 */
@Service
public class SituacaoService {
    public enum Tipo { APLICADA, CONFIRMADA_PELO_USUARIO, RESPONDIDA_PELO_USUARIO, SEM_RESPOSTA, SENSIVEL }

    public record Resultado(Tipo tipo, String resposta, long situacaoId) {}

    /** Pergunta que está pausando a vaga agora (o painel mostra o alerta com o link para Pendências). */
    public record Espera(String portal, String pergunta) {}

    /** Resposta de um modelo no teste de textos: o que iria para o campo e qual caminho do sistema respondeu. */
    public record Teste(String caminho, String resposta, String motivo, long ms) {}

    static final String INSTRUCAO_PADRAO =
            "Responda só o que foi perguntado, curto e natural; cite experiência do currículo apenas se a pergunta for sobre experiência.";
    /** Instruções padrão antigas gravadas nas regras "personalizada": vale a atual. */
    private static final Set<String> INSTRUCOES_ANTIGAS = Set.of(
            "Escreva uma resposta personalizada para esta vaga, destacando as experiências do currículo mais relevantes para ela.",
            "Responda direto ao que foi perguntado, de forma natural e curta, citando só a experiência do currículo que importa para esta vaga.");

    private static final String[] SENSIVEL = {"rg", "numero do rg", "nome do pai", "nome completo do pai",
            "senha", "conta bancaria", "agencia", "dados bancarios", "cartao"};
    private static final String[] DISCURSIVAS = {"apresent", "conte", "fale sobre", "descreva", "por que", "porque voce",
            "motivo", "motivacao", "carta", "sobre voce", "diferencial", "mensagem para", "fale um pouco"};
    /** Dado objetivo (salário, matrícula, links): resposta curta dos dados, nunca um texto de apresentação. */
    private static final String[] FATUAIS = {"salari", "remunera", "pretens", "expectativa", "matricula", "indicad",
            "linkedin", "github", "portfolio", "site", "url", "link"};
    private static final Pattern FORA_DAS_OPCOES =
            Pattern.compile("^a resposta \"[\\s\\S]*\" não corresponde a nenhuma opção de: ([\\s\\S]+)$");
    private static final long BIP_A_CADA_MS = 10_000;

    private static final String SYSTEM_TEXTO = recurso("prompts/texto.txt");
    private static final String SYSTEM_OBJETIVA = recurso("prompts/objetiva.txt");

    private final SituacaoRepo repo;
    private final KvRepo kv;
    private final IaClient ia;
    private final CvContexto contexto;
    private final RespostasFixas fixas;
    private final Aviso aviso;
    private final TextoGeradoRepo textos;

    /** Perguntas respondidas na vaga em andamento, pela pergunta (a tentativa seguinte troca a resposta da anterior). */
    private final Map<String, CandidaturaRepo.Resposta> respondidas = Collections.synchronizedMap(new LinkedHashMap<>());
    private volatile Espera esperando;
    private volatile boolean pularEspera;

    public SituacaoService(SituacaoRepo repo, KvRepo kv, IaClient ia, CvContexto contexto, RespostasFixas fixas,
                           Aviso aviso, TextoGeradoRepo textos) {
        this.repo = repo;
        this.kv = kv;
        this.ia = ia;
        this.contexto = contexto;
        this.fixas = fixas;
        this.aviso = aviso;
        this.textos = textos;
    }

    // ---------------------------------------------------------------- classificação

    public static boolean sensivel(String pergunta) {
        return contemTermo(pergunta, SENSIVEL);
    }

    /** Documento de outra pessoa ("RG da mãe", "CPF do dependente"): não é o do candidato. */
    private static final Pattern DE_TERCEIRO = Pattern.compile(
            "\\b(pai|mae|conjuge|esposa|marido|filho|filha|dependente|responsavel|parente|indicacao|indicou)\\b");

    /** Pergunta é o número do RG / identidade do candidato (não a filiação nem outro documento). */
    static boolean pedeRg(String pergunta) {
        String t = " " + Texto.normalizar(pergunta == null ? "" : pergunta) + " ";
        if (DE_TERCEIRO.matcher(t).find()) return false;
        return t.contains(" rg ") || t.contains(" carteira de identidade ") || t.trim().equals("identidade");
    }

    private static final Pattern SO_NUMERO = Pattern.compile("^\\d{1,3}(\\.\\d{3})*(,\\d+)?$|^\\d+$");

    /**
     * Número sozinho numa caixa de texto vira frase com unidade ("10" → "10 anos", "63" → "R$ 63 por hora"): é como um
     * humano escreve ali, e há portais (Catho) que recusam a caixa com menos de alguns caracteres.
     */
    static String comUnidade(String pergunta, String resposta) {
        String r = resposta.trim();
        if (!SO_NUMERO.matcher(r).matches()) return resposta;
        String t = " " + Texto.normalizar(pergunta == null ? "" : pergunta) + " ";
        boolean dinheiro = t.contains("salari") || t.contains("pretens") || t.contains("remunera") || t.contains("expectativa")
                || t.contains(" valor ");
        if (dinheiro && t.contains(" hora ")) return "R$ " + r + " por hora";
        if (dinheiro) return "R$ " + r;
        // só duração ("quantos anos", "anos de experiência", "há quanto tempo"); "ano de conclusão: 2015" fica como veio
        boolean duracao = t.contains(" quantos ") || t.contains(" quanto tempo ") || t.contains(" anos de ")
                || t.contains(" tempo de ") || t.contains(" meses de ");
        if (!duracao || r.matches("(19|20)\\d{2}")) return resposta;
        if (t.contains(" anos ") || t.contains(" ano ")) return r + ("1".equals(r) ? " ano" : " anos");
        if (t.contains(" meses ") || t.contains(" mes ")) return r + ("1".equals(r) ? " mês" : " meses");
        return resposta;
    }

    /** Pergunta é o número do CPF. */
    static boolean pedeCpf(String pergunta) {
        String p = pergunta == null ? "" : pergunta;
        return Texto.contemPalavra(p, "cpf") && !DE_TERCEIRO.matcher(Texto.normalizar(p)).find();
    }

    /** Pergunta de RG ou CPF do candidato: a resposta é o documento dele e não vai para log. */
    static boolean pedeDocumento(String pergunta) {
        return pedeRg(pergunta) || pedeCpf(pergunta);
    }

    public static boolean fatual(String pergunta) {
        String n = Texto.normalizar(pergunta);
        for (String k : FATUAIS) if (n.contains(k)) return true;
        return false;
    }

    /** Texto livre (área de texto ou pergunta aberta): a IA escreve sob medida para cada vaga. */
    public static boolean discursiva(String pergunta, boolean areaDeTexto) {
        if (areaDeTexto) return true;
        String n = Texto.normalizar(pergunta);
        for (String k : DISCURSIVAS) if (n.contains(k)) return true;
        return false;
    }

    public static boolean opcional(String pergunta) {
        String n = Texto.normalizar(pergunta);
        return !n.contains("opcoes") && (n.contains("opcional") || n.contains("nao e necessario o preenchimento")
                || n.contains("caso voce") || n.contains("se aplicavel") || n.contains("quando aplicavel"));
    }

    private static boolean contemTermo(String pergunta, String[] termos) {
        String n = " " + Texto.normalizar(pergunta) + " ";
        for (String s : termos) if (n.contains(" " + s + " ")) return true;
        return false;
    }

    // ---------------------------------------------------------------- resolver

    public Resultado resolver(String portal, String pergunta, String contextoVaga, BooleanSupplier continuar) {
        return resolver(portal, pergunta, contextoVaga, null, false, null, continuar);
    }

    public Resultado resolver(String portal, String pergunta, String contextoVaga, Cv cv, boolean areaDeTexto,
                              BooleanSupplier continuar) {
        return resolver(portal, pergunta, contextoVaga, cv, areaDeTexto, null, continuar);
    }

    /**
     * @param cv currículo escolhido para a vaga (base dos textos livres); null usa o principal
     * @param areaDeTexto true quando o campo é um textarea
     * @param limite restrição do campo (tamanho máximo, só número) repassada à IA; null quando não há
     * @param continuar consultado enquanto espera o usuário; false desiste (ex.: sessão parada)
     */
    public Resultado resolver(String portal, String pergunta, String contextoVaga, Cv cv, boolean areaDeTexto,
                              String limite, BooleanSupplier continuar) {
        long inicio = System.currentTimeMillis();
        ia.esquecerModelo();
        Resultado r = resolverPergunta(portal, pergunta, contextoVaga, cv, areaDeTexto, textoDoLimite(limite), continuar);
        EventoJson.pergunta(portal, contextoVaga, pergunta, areaDeTexto, r, System.currentTimeMillis() - inicio, ia.ultimoModelo());
        anotar(pergunta, r);
        return r;
    }

    /** Começa uma vaga: esquece as perguntas respondidas na anterior. */
    public void iniciarVaga() {
        respondidas.clear();
    }

    /** Perguntas e respostas da vaga em andamento, para o Histórico. */
    public List<CandidaturaRepo.Resposta> respondidas() {
        synchronized (respondidas) {
            return new ArrayList<>(respondidas.values());
        }
    }

    private void anotar(String pergunta, Resultado r) {
        String texto = pergunta.startsWith(Checkboxes.MARCADOR) ? pergunta.substring(Checkboxes.MARCADOR.length()) : pergunta;
        int opcoes = texto.lastIndexOf(" [opções: ");
        if (opcoes >= 0 && texto.endsWith("]")) texto = texto.substring(0, opcoes);
        // RG e CPF não ficam em texto puro no histórico (como no eventos.jsonl)
        String resposta = r.resposta() == null ? "" : pedeDocumento(texto) ? "[documento omitido]" : r.resposta();
        String origem = switch (r.tipo()) {
            case APLICADA -> "automatica";
            case CONFIRMADA_PELO_USUARIO, RESPONDIDA_PELO_USUARIO -> "usuario";
            case SEM_RESPOSTA -> "sem_resposta";
            case SENSIVEL -> "sensivel";
        };
        respondidas.put(texto, new CandidaturaRepo.Resposta(texto, resposta, origem));
    }

    private Resultado resolverPergunta(String portal, String pergunta, String contextoVaga, Cv cv, boolean areaDeTexto,
                                       String limite, BooleanSupplier continuar) {
        // RG e CPF gravados em Dados fixos (você autorizou): vai direto do cadastro para o campo, nunca passa pela IA
        String documento = pedeRg(pergunta) ? "rg" : pedeCpf(pergunta) ? "cpf" : null;
        if (documento != null) {
            String valor = kv.get(KvRepo.DADO, documento, "").trim();
            if (!valor.isEmpty()) return new Resultado(Tipo.APLICADA, valor, 0);
        }
        if (sensivel(pergunta)) return new Resultado(Tipo.SENSIVEL, null, 0); // a vaga é pulada
        Optional<String> fixa = fixas.responder(pergunta, contextoVaga, portal);
        if (fixa.isPresent()) return new Resultado(Tipo.APLICADA, fixa.get(), 0);

        String hash = Texto.hash(pergunta);
        Optional<Situacao> salva = repo.ativaPorHash(hash).filter(s -> "pergunta".equals(s.tipo()));
        Optional<Situacao> doCandidato = salva.filter(s -> !"ia".equals(s.origem()) && !nulo(s.promptOuResposta()));
        if (RespostasFixas.soOCandidatoSabe(pergunta)) {
            if (doCandidato.isPresent()) return usar(doCandidato.get());
            return pedirAoUsuario(portal, pergunta, hash, contextoVaga, continuar);
        }

        if (!fatual(pergunta) && discursiva(pergunta, areaDeTexto)) {
            Optional<Resultado> texto = textoPersonalizado(portal, pergunta, contextoVaga, cv, limite);
            if (texto.isPresent()) return texto.get();
        }

        // pergunta objetiva: vai à IA a cada vaga, com as respostas salvas como referência.
        // Falha da IA sobe: o Orquestrador para a busca e avisa
        JsonNode r = ia.conversarJson(SYSTEM_OBJETIVA, pedidoObjetivo(pergunta, contextoVaga, limite));
        if (r != null && r.path("resolvido").asBoolean(false) && !nulo(r.path("resposta").asText(""))) {
            String resposta = completarMultipla(pergunta, formatarValor(pergunta, r.path("resposta").asText()));
            return new Resultado(Tipo.APLICADA, resposta, gravarDaIa(portal, pergunta, hash, resposta, contextoVaga, salva));
        }
        if (doCandidato.isPresent()) return usar(doCandidato.get()); // a IA não resolveu, mas você já respondeu
        if (opcional(pergunta)) return new Resultado(Tipo.APLICADA, "", 0); // opcional sem dado: fica em branco
        return pedirAoUsuario(portal, pergunta, hash, contextoVaga, continuar);
    }

    private Resultado usar(Situacao s) {
        repo.incrementarUso(s.id());
        return new Resultado(Tipo.APLICADA, s.promptOuResposta(), s.id());
    }

    /** Abre (ou reaproveita) a pendência e espera a resposta em Pendências; no modo "não interagir" a vaga é pulada. */
    private Resultado pedirAoUsuario(String portal, String pergunta, String hash, String contextoVaga, BooleanSupplier continuar) {
        Optional<Situacao> aberta = repo.pendentePorHash(hash);
        long id = aberta.map(Situacao::id).orElseGet(() -> repo.inserir(portal, "pergunta", pergunta, hash, null, "usuario",
                SituacaoRepo.AGUARDANDO_USUARIO, contextoVaga));
        if (kv.booleano(KvRepo.CONFIG, "nao_interagir", false)) return new Resultado(Tipo.SEM_RESPOSTA, null, id);
        Tipo tipoOk = aberta.isPresent() && SituacaoRepo.PENDENTE_CONFIRMACAO.equals(aberta.get().status())
                ? Tipo.CONFIRMADA_PELO_USUARIO : Tipo.RESPONDIDA_PELO_USUARIO;
        return aguardar(portal, pergunta, id, tipoOk, continuar);
    }

    /** Guarda a resposta da IA sem duplicar a regra: a dela mesma é atualizada; a sua (Pendências) não é sobrescrita. */
    private long gravarDaIa(String portal, String pergunta, String hash, String resposta, String contextoVaga,
                            Optional<Situacao> salva) {
        if (salva.isEmpty())
            return repo.inserir(portal, "pergunta", pergunta, hash, resposta, "ia", SituacaoRepo.ATIVA, contextoVaga);
        Situacao s = salva.get();
        if ("ia".equals(s.origem())) repo.atualizar(s.id(), s.padraoPergunta(), s.hash(), resposta, SituacaoRepo.ATIVA, "ia");
        repo.incrementarUso(s.id());
        return s.id();
    }

    // ---------------------------------------------------------------- espera pelo usuário

    public Espera esperando() {
        return esperando;
    }

    /** O usuário escolheu pular a vaga em vez de responder. */
    public void pularEspera() {
        if (esperando != null) pularEspera = true;
    }

    private Resultado aguardar(String portal, String pergunta, long id, Tipo tipoOk, BooleanSupplier continuar) {
        pularEspera = false;
        esperando = new Espera(portal, pergunta);
        long ultimoBip = 0;
        try {
            while (continuar.getAsBoolean() && !pularEspera) {
                Optional<Situacao> s = repo.porId(id);
                if (s.isEmpty() || SituacaoRepo.INATIVA.equals(s.get().status())) return new Resultado(Tipo.SEM_RESPOSTA, null, id);
                if (SituacaoRepo.ATIVA.equals(s.get().status())) return new Resultado(tipoOk, s.get().promptOuResposta(), id);
                long agora = System.currentTimeMillis();
                if (agora - ultimoBip >= BIP_A_CADA_MS) {
                    ultimoBip = agora;
                    aviso.chamarUsuario();
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return new Resultado(Tipo.SEM_RESPOSTA, null, id);
        } finally {
            esperando = null;
            pularEspera = false;
        }
    }

    // ---------------------------------------------------------------- texto livre

    /** Vazio quando a IA diz que não tem o que escrever (null): a pergunta segue como objetiva. */
    private Optional<Resultado> textoPersonalizado(String portal, String pergunta, String contextoVaga, Cv cv, String limite) {
        Optional<Situacao> achada = buscar(pergunta);
        String instrucao = INSTRUCAO_PADRAO;
        String aprovada = "";
        long id;
        if (achada.isPresent()) {
            Situacao s = achada.get();
            id = s.id();
            // "personalizada" guarda a instrução; "pergunta" do candidato serve de base de fatos e tom
            if ("personalizada".equals(s.tipo())) {
                if (!INSTRUCOES_ANTIGAS.contains(s.promptOuResposta())) instrucao = nvl(s.promptOuResposta(), INSTRUCAO_PADRAO);
            } else if (!"ia".equals(s.origem())) aprovada = nvl(s.promptOuResposta(), "");
            repo.incrementarUso(id);
        } else {
            id = repo.inserir(portal, "personalizada", pergunta, Texto.hash(pergunta), INSTRUCAO_PADRAO, "ia", SituacaoRepo.ATIVA, "");
        }
        String cvTexto = cv != null && cv.textoExtraido() != null ? cv.textoExtraido() : contexto.textoCvs();
        String texto = escreverTexto(p -> ia.conversar(SYSTEM_TEXTO, p), pedidoTexto(pergunta, instrucao, aprovada, limite,
                contextoVaga, cvTexto), pergunta, contextoVaga, cvTexto, limiteCurto(limite));
        if (nulo(texto)) return Optional.empty();
        textos.inserir(portal, pergunta, primeiraLinha(contextoVaga), cv == null ? "" : cv.nome(), texto);
        return Optional.of(new Resultado(Tipo.APLICADA, texto, id));
    }

    /** Situação ativa da pergunta: hash exato ou, senão, a equivalente mais parecida. */
    Optional<Situacao> buscar(String pergunta) {
        Optional<Situacao> exata = repo.ativaPorHash(Texto.hash(pergunta));
        if (exata.isPresent()) return exata;
        return repo.ativas().stream()
                .filter(s -> Texto.equivalentes(pergunta, s.padraoPergunta()))
                .max(Comparator.comparingDouble(s -> Texto.similaridade(pergunta, s.padraoPergunta())));
    }

    /**
     * Pede o texto e, se ele quebra uma regra conferível (fato fora do currículo, palavra de LinkedIn, empresa,
     * tamanho), pede uma reescrita dizendo o que corrigir. A segunda versão vale mesmo que ainda tenha algo, para não
     * travar a vaga; se ela piorou (mais problemas), fica a primeira.
     */
    private String escreverTexto(UnaryOperator<String> chamar, String pedido, String pergunta, String contextoVaga,
                                 String cvTexto, boolean temLimite) {
        String texto = limpar(chamar.apply(pedido));
        if (nulo(texto)) return null;
        String empresa = empresaDaVaga(contextoVaga);
        String fonte = contexto.fonteDeVerdade(pergunta, contextoVaga, cvTexto);
        List<String> problemas = ConferenciaTexto.problemas(texto, pergunta, empresa, fonte, temLimite);
        if (problemas.isEmpty()) return texto;
        String refeito = limpar(chamar.apply(pedido + "\n\nSUA RESPOSTA ANTERIOR (rejeitada):\n" + texto
                + "\n\nREESCREVA corrigindo: " + String.join("; ", problemas)
                + ". Mantenha só fatos das fontes, sem acrescentar nada. Responda SOMENTE com o texto final."));
        if (nulo(refeito)) return texto;
        return ConferenciaTexto.problemas(refeito, pergunta, empresa, fonte, temLimite).size() > problemas.size() ? texto : refeito;
    }

    private static final Pattern MAXIMO = Pattern.compile(
            Pattern.quote(PortalWebDriver.MAXIMO_ANTES) + "(\\d+)" + Pattern.quote(PortalWebDriver.MAXIMO_DEPOIS));

    /**
     * O limite do campo substitui o teto padrão de tamanho só quando é mais apertado que ele (ou é campo numérico):
     * um textarea da Gupy com maxlength 3000 deixava passar resposta de 500 caracteres listando todos os projetos.
     */
    static boolean limiteCurto(String limite) {
        if (limite == null || limite.isBlank()) return false;
        var m = MAXIMO.matcher(limite);
        if (m.find()) return Integer.parseInt(m.group(1)) <= ConferenciaTexto.TAMANHO_MAXIMO;
        return true; // numérico ou salário: o próprio pedido já manda responder só o valor
    }

    /** Tira aspas e espaços que os modelos põem em volta do texto. */
    static String limpar(String texto) {
        if (texto == null) return "";
        String t = texto.trim();
        if (t.length() > 1 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("“") && t.endsWith("”")))
            t = t.substring(1, t.length() - 1).trim();
        return t;
    }

    private String pedidoTexto(String pergunta, String instrucao, String aprovada, String limite, String contextoVaga,
                               String cvTexto) {
        return "PERGUNTA/CAMPO:\n" + pergunta
                + "\n\nINSTRUÇÕES DO CANDIDATO PARA ESTE TIPO DE CAMPO:\n" + instrucao
                + (aprovada.isBlank() ? "" : "\n\nRESPOSTA APROVADA ANTERIORMENTE (base de fatos e de tom):\n" + aprovada)
                + limite
                + "\n\nVAGA:\n" + nvl(contextoVaga, "")
                + "\n\nDADOS FIXOS:\n" + contexto.dadosParaPrompt()
                + "\n\nCURRÍCULO:\n" + cvTexto
                + "\n\nANOS POR TECNOLOGIA:\n" + contexto.anosPorTecnologia()
                + "\n\nFATOS DO CANDIDATO (valem sobre o currículo):\n" + contexto.fatosDoCandidato();
    }

    private String pedidoObjetivo(String pergunta, String contextoVaga, String limite) {
        String formato = !pergunta.contains("[opções:") ? ""
                : pergunta.startsWith(Checkboxes.MARCADOR) ? "\n(Responda com o texto exato das opções que se aplicam, separadas por \" | \".)"
                : "\n(Responda com o texto exato de UMA das opções.)";
        return "DATA DE HOJE: " + LocalDate.now() + "\n\nPERGUNTA DO FORMULÁRIO:\n" + pergunta + formato + limite
                + "\n\nVAGA:\n" + nvl(contextoVaga, "")
                + "\n\nDADOS FIXOS:\n" + contexto.dadosParaPrompt()
                + "\n\nPREFERÊNCIAS:\n" + kv.todos(KvRepo.PREF)
                + "\n\nRESPOSTAS JÁ SALVAS (as mais parecidas com a pergunta):\n" + contexto.respostasSalvas(pergunta, 40)
                + "\n\nCURRÍCULO:\n" + contexto.textoCvs()
                + "\n\nANOS POR TECNOLOGIA:\n" + contexto.anosPorTecnologia()
                + "\n\nFATOS DO CANDIDATO (valem sobre o currículo):\n" + contexto.fatosDoCandidato();
    }

    private static String textoDoLimite(String limite) {
        return limite == null || limite.isBlank() ? ""
                : "\n\nLIMITE DO CAMPO (obrigatório, a resposta tem que caber inteira e continuar completa e natural):\n" + limite;
    }

    /** Pretensão e valores em texto livre: "7000" vira "7.000" (o formato pedido); campo de opções fica como veio. */
    static String formatarValor(String pergunta, String resposta) {
        if (pergunta.contains("[opções:") || !fatual(pergunta) || !resposta.trim().matches("\\d{4,6}")) return resposta;
        String n = resposta.trim();
        return n.substring(0, n.length() - 3) + "." + n.substring(n.length() - 3);
    }

    /** Nome da empresa no contexto da vaga ("VAGA: Empresa — Cargo (...)" na busca, "Empresa — Cargo" no teste). */
    static String empresaDaVaga(String contextoVaga) {
        String l = primeiraLinha(nvl(contextoVaga, "")).replaceFirst("^VAGA:\\s*", "");
        int i = l.indexOf(" — ");
        return i < 0 ? "" : l.substring(0, i).trim();
    }

    /**
     * Múltipla escolha: o modelo pequeno esquece opções que estão no currículo ou em conhecimentos_fora_do_cv
     * (Kubernetes, Terraform). Marca também toda opção curta escrita com essas palavras lá, fora a stack proibida.
     */
    String completarMultipla(String pergunta, String resposta) {
        if (!pergunta.startsWith(Checkboxes.MARCADOR) || !pergunta.contains("[opções:")) return resposta;
        // grupo Sim/Não em checkbox: "sim" e "não" aparecem no texto do CV e ele marcava as duas ("Não | Sim")
        if (RespostasFixas.simOuNao(RespostasFixas.opcoes(pergunta))) return resposta;
        String fonte = " " + Texto.normalizar(contexto.textoCvs() + " " + kv.get(KvRepo.DADO, "conhecimentos_fora_do_cv", "")) + " ";
        Set<String> proibida = new HashSet<>();
        for (String t : kv.get(KvRepo.PREF, "stack_proibida", "").split(","))
            if (!Texto.normalizar(t).isEmpty()) proibida.add(Texto.normalizar(t));
        Set<String> marcadas = new LinkedHashSet<>();
        for (String r : resposta.split("\\s*\\|\\s*")) if (!r.isBlank()) marcadas.add(r.trim());
        boolean somou = false;
        for (String op : RespostasFixas.opcoes(pergunta)) {
            String n = Texto.normalizar(op);
            if (n.isEmpty() || n.split(" ").length > 3 || proibida.contains(n) || marcadas.contains(op.trim())
                    || RespostasFixas.PALAVRAS_COMUNS.contains(n)) continue;
            if (fonte.contains(" " + n + " ")) {
                marcadas.add(op.trim());
                somou = true;
            }
        }
        if (somou) marcadas.removeIf(m -> Texto.normalizar(m).startsWith("nenhum"));
        return String.join(" | ", marcadas);
    }

    // ---------------------------------------------------------------- teste de textos e sugestão

    /**
     * Teste de textos do painel: passa pelo mesmo caminho da busca (regras fixas, texto livre conferido ou JSON das
     * objetivas) chamando só o {@code modelo}. Não usa respostas salvas como atalho e não grava nada.
     *
     * @param tipo texto, area, escolha (radio/select) ou multipla (checkboxes)
     */
    public Teste testar(String pergunta, String tipo, List<String> opcoes, String contextoVaga, String modelo) {
        List<String> ordenadas = new ArrayList<>(opcoes);
        Collections.sort(ordenadas); // igual a Radios/Selects/Checkboxes
        String chave = switch (tipo) {
            case "escolha" -> pergunta + " [opções: " + String.join(" | ", ordenadas) + "]";
            case "multipla" -> Checkboxes.MARCADOR + pergunta + " [opções: " + String.join(" | ", ordenadas) + "]";
            default -> pergunta;
        };
        long inicio = System.currentTimeMillis();
        if (sensivel(chave)) return new Teste("sensível", "", "dado sensível: a busca pula a vaga", 0);
        Optional<String> fixa = fixas.responder(chave, contextoVaga);
        if (fixa.isPresent()) return new Teste("regra fixa", fixa.get(), "", System.currentTimeMillis() - inicio);
        if (RespostasFixas.soOCandidatoSabe(chave))
            return new Teste("pendência", "", "só você sabe responder: a busca usa a sua resposta salva ou chama você", 0);
        if (!fatual(chave) && discursiva(chave, "area".equals(tipo))) {
            String cvTexto = contexto.textoCvs();
            String texto = escreverTexto(p -> ia.conversarCom(modelo, SYSTEM_TEXTO, p),
                    pedidoTexto(chave, INSTRUCAO_PADRAO, "", "", contextoVaga, cvTexto), chave, contextoVaga, cvTexto, false);
            if (!nulo(texto)) return new Teste("texto personalizado", texto, "", System.currentTimeMillis() - inicio);
        }
        JsonNode r = IaClient.extrairJson(ia.conversarCom(modelo, SYSTEM_OBJETIVA, pedidoObjetivo(chave, contextoVaga, "")));
        boolean ok = r.path("resolvido").asBoolean(false) && !nulo(r.path("resposta").asText(""));
        return new Teste(ok ? "resposta objetiva" : "não resolvido (vira pendência)",
                ok ? completarMultipla(chave, formatarValor(chave, r.path("resposta").asText())) : "",
                r.path("motivo").asText(""), System.currentTimeMillis() - inicio);
    }

    /** Rascunho da IA para uma pendência (botão da tela de pendências): texto livre ou uma das opções, sem gravar nada. */
    public String sugerirResposta(long id) {
        Situacao s = repo.porId(id).orElseThrow(() -> new IllegalArgumentException("pendência não encontrada"));
        boolean escolha = s.padraoPergunta().contains("[opções:");
        String pedido = "PERGUNTA/CAMPO:\n" + s.padraoPergunta()
                + (escolha ? "\n\nResponda SOMENTE com o texto exato de UMA das opções, sem mais nada." : "")
                + "\n\nINSTRUÇÕES DO CANDIDATO PARA ESTE TIPO DE CAMPO:\n" + INSTRUCAO_PADRAO
                + "\n\nVAGA:\n" + nvl(s.contexto(), "")
                + "\n\nDADOS FIXOS:\n" + contexto.dadosParaPrompt()
                + "\n\nRESPOSTAS JÁ SALVAS (as mais parecidas com a pergunta):\n" + contexto.respostasSalvas(s.padraoPergunta(), 40)
                + "\n\nCURRÍCULO:\n" + contexto.textoCvs()
                + "\n\nANOS POR TECNOLOGIA:\n" + contexto.anosPorTecnologia()
                + "\n\nFATOS DO CANDIDATO (valem sobre o currículo):\n" + contexto.fatosDoCandidato();
        ia.esquecerModelo();
        String texto = limpar(ia.conversar(SYSTEM_TEXTO, pedido));
        EventoJson.sugestao(s.portal(), s.padraoPergunta(), s.contexto(), texto, ia.ultimoModelo());
        return nulo(texto) ? "" : texto;
    }

    // ---------------------------------------------------------------- pendências

    /**
     * Garante que a pergunta de um chamado de pendência apareça em Pendências. Hoje só a resposta salva que não casa
     * com as opções do campo chega aqui: a regra exata é desativada (com essas opções ela nunca vai servir) e abre-se a
     * pendência. Devolve o id, ou 0 se o chamado não é uma pergunta respondível em Pendências.
     */
    public long abrirPendencia(String portal, String motivo, String contextoVaga) {
        Matcher m = FORA_DAS_OPCOES.matcher(motivo == null ? "" : motivo);
        if (!m.matches()) return 0;
        String pergunta = m.group(1);
        String hash = Texto.hash(pergunta);
        Optional<Situacao> aberta = repo.pendentePorHash(hash);
        if (aberta.isPresent()) return aberta.get().id();
        repo.ativaPorHash(hash).ifPresent(s -> repo.definirStatus(s.id(), SituacaoRepo.INATIVA));
        return repo.inserir(portal, "pergunta", pergunta, hash, null, "usuario", SituacaoRepo.AGUARDANDO_USUARIO, contextoVaga);
    }

    /** A pendência {@code id} já tem resposta salva (ou foi descartada): a vaga parada nela pode seguir. */
    public boolean pendenciaFechada(long id) {
        return repo.porId(id).map(s -> !SituacaoRepo.AGUARDANDO_USUARIO.equals(s.status())
                && !SituacaoRepo.PENDENTE_CONFIRMACAO.equals(s.status())).orElse(true);
    }

    /** Usuário confirma (ou corrige) a resposta da IA: vira regra ativa, origem ia_confirmada. */
    public void confirmar(long id, String respostaFinal) {
        Situacao s = repo.porId(id).orElseThrow();
        repo.atualizar(id, s.padraoPergunta(), s.hash(), respostaFinal, SituacaoRepo.ATIVA, "ia_confirmada");
    }

    /** Usuário relata a resposta quando a IA não resolveu: vira regra ativa, origem usuario. */
    public void responder(long id, String resposta) {
        Situacao s = repo.porId(id).orElseThrow();
        repo.atualizar(id, s.padraoPergunta(), s.hash(), resposta, SituacaoRepo.ATIVA, "usuario");
    }

    // ---------------------------------------------------------------- utilidades

    private static boolean nulo(String s) {
        return s == null || s.isBlank() || "null".equalsIgnoreCase(s.trim());
    }

    private static String nvl(String s, String padrao) {
        return s == null || s.isBlank() ? padrao : s;
    }

    private static String primeiraLinha(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    private static String recurso(String caminho) {
        try (InputStream in = SituacaoService.class.getClassLoader().getResourceAsStream(caminho)) {
            if (in == null) throw new IllegalStateException("recurso ausente: " + caminho);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
