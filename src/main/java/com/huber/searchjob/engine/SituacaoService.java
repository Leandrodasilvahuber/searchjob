package com.huber.searchjob.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.huber.searchjob.db.Cv;
import com.huber.searchjob.db.KvRepo;
import com.huber.searchjob.db.Situacao;
import com.huber.searchjob.db.SituacaoRepo;
import com.huber.searchjob.db.TextoGeradoRepo;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;

/**
 * Núcleo do aprendizado:
 * 1) acha situação ativa (hash exato ou similaridade) e aplica sem LLM;
 * 2) senão pergunta à IA; se ela resolve, fica pendente_confirmacao e chama o usuário;
 * 3) se ela não resolve, fica aguardando_usuario e o usuário relata a resposta.
 */
@Service
public class SituacaoService {
    static final double LIMIAR_SIMILARIDADE = 0.8;

    public enum Tipo { APLICADA, CONFIRMADA_PELO_USUARIO, RESPONDIDA_PELO_USUARIO, SEM_RESPOSTA, SENSIVEL }

    public record Resultado(Tipo tipo, String resposta, long situacaoId) {}

    private static final String[] SENSIVEL = {"rg", "numero do rg", "nome do pai", "nome completo do pai",
            "senha", "conta bancaria", "agencia", "dados bancarios", "cartao"};

    private static final long BIP_A_CADA_MS = 10_000;
    private final SituacaoRepo repo;
    private final KvRepo kv;
    private final IaClient ia;
    private final CvContexto cvContexto;
    private final Aviso aviso;
    private final TextoGeradoRepo textos;

    public SituacaoService(SituacaoRepo repo, KvRepo kv, IaClient ia, CvContexto cvContexto, Aviso aviso,
                           TextoGeradoRepo textos) {
        this.aviso = aviso;
        this.textos = textos;
        this.repo = repo;
        this.kv = kv;
        this.ia = ia;
        this.cvContexto = cvContexto;
    }

    public Optional<Situacao> buscar(String portal, String pergunta) {
        String hash = Texto.hash(pergunta);
        Optional<Situacao> exata = repo.ativaPorHash(hash);
        if (exata.isPresent()) return exata;
        return repo.ativas().stream()
                .filter(s -> Texto.equivalentes(pergunta, s.padraoPergunta()))
                .max(Comparator.comparingDouble(s -> Texto.similaridade(pergunta, s.padraoPergunta())));
    }

    public static boolean sensivel(String pergunta) {
        String n = " " + Texto.normalizar(pergunta) + " ";
        for (String s : SENSIVEL) if (n.contains(" " + s + " ")) return true;
        return false;
    }

    /**
     * Resolve uma pergunta. {@code aguardarUsuario} é consultado em laço enquanto a situação não for
     * resolvida pela UI; devolve false para desistir (ex.: execução parada).
     */
    public Resultado resolver(String portal, String pergunta, String contextoVaga, BooleanSupplier continuar) {
        return resolver(portal, pergunta, contextoVaga, null, false, continuar);
    }

    private static final String[] DISCURSIVAS = {"apresent", "conte", "fale sobre", "descreva", "por que", "porque voce",
            "motivo", "motivacao", "carta", "sobre voce", "diferencial", "mensagem para", "fale um pouco"};
    static final String INSTRUCAO_PADRAO =
            "Responda só o que foi perguntado, curto e natural; cite experiência do currículo apenas se a pergunta for sobre experiência.";
    /** Instruções padrão anteriores, gravadas nas regras "personalizada" já existentes: vale a atual. */
    private static final java.util.Set<String> INSTRUCOES_ANTIGAS = java.util.Set.of(
            "Escreva uma resposta personalizada para esta vaga, destacando as experiências do currículo mais relevantes para ela.",
            "Responda direto ao que foi perguntado, de forma natural e curta, citando só a experiência do currículo que importa para esta vaga.");

    /** Campo de dado objetivo (salário, matrícula, links): resposta curta vinda dos dados/preferências, nunca um texto de apresentação. */
    private static final String[] FATUAIS = {"salari", "remunera", "pretens", "expectativa", "matricula", "indicad",
            "linkedin", "github", "portfolio", "site", "url", "link"};

    public static boolean fatual(String pergunta) {
        String n = Texto.normalizar(pergunta);
        for (String k : FATUAIS) if (n.contains(k)) return true;
        return false;
    }

    /** Texto livre (área de texto ou pergunta aberta): a IA escreve sob medida para cada vaga em vez de reaproveitar. */
    public static boolean discursiva(String pergunta, boolean areaDeTexto) {
        if (areaDeTexto) return true;
        String n = Texto.normalizar(pergunta);
        for (String k : DISCURSIVAS) if (n.contains(k)) return true;
        return false;
    }

    /**
     * @param cv currículo escolhido para a vaga (usado nos textos personalizados)
     * @param areaDeTexto true quando o campo é um textarea
     */
    public Resultado resolver(String portal, String pergunta, String contextoVaga, Cv cv, boolean areaDeTexto,
                              BooleanSupplier continuar) {
        return resolver(portal, pergunta, contextoVaga, cv, areaDeTexto, null, continuar);
    }

    /** @param limite restrição do campo (tamanho máximo, só número) repassada à IA; null quando não há */
    public Resultado resolver(String portal, String pergunta, String contextoVaga, Cv cv, boolean areaDeTexto,
                              String limite, BooleanSupplier continuar) {
        this.limite = limite == null || limite.isBlank() ? "" : "\n\nLIMITE DO CAMPO (obrigatório, a resposta tem que caber inteira e continuar completa e natural):\n" + limite;
        long inicio = System.currentTimeMillis();
        ia.esquecerModelo();
        Resultado r = resolverPergunta(portal, pergunta, contextoVaga, cv, areaDeTexto, continuar);
        EventoJson.pergunta(portal, contextoVaga, pergunta, areaDeTexto, r, System.currentTimeMillis() - inicio, ia.ultimoModelo());
        return r;
    }

    private volatile String limite = "";

    private Resultado resolverPergunta(String portal, String pergunta, String contextoVaga, Cv cv, boolean areaDeTexto,
                                       BooleanSupplier continuar) {
        if (!sensivel(pergunta) && !fatual(pergunta) && discursiva(pergunta, areaDeTexto)) {
            Resultado r = gerarPersonalizado(portal, pergunta, contextoVaga, cv);
            if (r != null) return r;
        }
        if (sensivel(pergunta)) return new Resultado(Tipo.SENSIVEL, null, 0); // a vaga é pulada: dado sensível não vira resposta salva

        // toda pergunta objetiva vai para a IA a cada vaga; as respostas salvas entram no pedido só como referência.
        // Falha da IA sobe: o Orquestrador para a busca e avisa (não há caminho sem IA)
        String hash = Texto.hash(pergunta);
        Optional<Situacao> salva = repo.ativaPorHash(hash).filter(s -> "pergunta".equals(s.tipo()));
        JsonNode r = ia.conversarJson(SYSTEM, montarPedido(pergunta, contextoVaga, limite));
        if (r != null && r.path("resolvido").asBoolean(false) && !nulo(r.path("resposta").asText(""))) {
            String resposta = completarMultipla(pergunta, r.path("resposta").asText());
            return new Resultado(Tipo.APLICADA, resposta, gravarDaIa(portal, pergunta, hash, resposta, contextoVaga, salva));
        }
        // a IA diz que falta dado, mas você já respondeu esta pergunta em Pendências: vale a sua resposta
        Optional<Situacao> sua = salva.filter(s -> !"ia".equals(s.origem()) && !nulo(s.promptOuResposta()));
        if (sua.isPresent()) {
            repo.incrementarUso(sua.get().id());
            return new Resultado(Tipo.APLICADA, sua.get().promptOuResposta(), sua.get().id());
        }
        // campo declarado opcional e sem dado para preencher: segue em branco em vez de chamar o usuário
        if (opcional(pergunta)) return new Resultado(Tipo.APLICADA, "", 0);
        // já existe pendência aberta para esta pergunta (outra tentativa ou rodada): reusa em vez de duplicar
        Optional<Situacao> aberta = repo.pendentePorHash(hash);
        long id = aberta.map(Situacao::id).orElseGet(() -> repo.inserir(portal, "pergunta", pergunta, hash, null, "usuario",
                SituacaoRepo.AGUARDANDO_USUARIO, contextoVaga));
        if (naoInteragir()) return new Resultado(Tipo.SEM_RESPOSTA, null, id);
        Tipo tipoOk = aberta.isPresent() && SituacaoRepo.PENDENTE_CONFIRMACAO.equals(aberta.get().status())
                ? Tipo.CONFIRMADA_PELO_USUARIO : Tipo.RESPONDIDA_PELO_USUARIO;
        return aguardar(portal, pergunta, id, tipoOk, continuar);
    }

    /**
     * Guarda a resposta da IA sem duplicar a regra: a dela mesma é atualizada; a sua (Pendências) não é sobrescrita.
     * Devolve o id da regra.
     */
    private long gravarDaIa(String portal, String pergunta, String hash, String resposta, String contextoVaga,
                            Optional<Situacao> salva) {
        if (salva.isEmpty())
            return repo.inserir(portal, "pergunta", pergunta, hash, resposta, "ia", SituacaoRepo.ATIVA, contextoVaga);
        Situacao s = salva.get();
        if ("ia".equals(s.origem()))
            repo.atualizar(s.id(), s.padraoPergunta(), s.hash(), resposta, SituacaoRepo.ATIVA, "ia");
        repo.incrementarUso(s.id());
        return s.id();
    }

    /** Modo "não interagir": pergunta sem resposta vira vaga pulada, sem bip nem espera (a pendência fica registrada). */
    private boolean naoInteragir() {
        return kv.booleano(KvRepo.CONFIG, "nao_interagir", false);
    }

    /** Pergunta que está pausando a vaga agora (o painel mostra o alerta com o link para Pendências). */
    public record Espera(String portal, String pergunta) {}

    private volatile Espera esperando;
    private volatile boolean pularEspera;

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
                if (s.isEmpty()) return new Resultado(Tipo.SEM_RESPOSTA, null, id);
                if (SituacaoRepo.ATIVA.equals(s.get().status()))
                    return new Resultado(tipoOk, s.get().promptOuResposta(), id);
                if (SituacaoRepo.INATIVA.equals(s.get().status())) return new Resultado(Tipo.SEM_RESPOSTA, null, id);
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

    private Resultado gerarPersonalizado(String portal, String pergunta, String contextoVaga, Cv cv) {
        Optional<Situacao> achada = buscar(portal, pergunta);
        String instrucao = INSTRUCAO_PADRAO;
        String aprovada = "";
        long id;
        if (achada.isPresent()) {
            Situacao s = achada.get();
            id = s.id();
            // regra "personalizada" guarda instrução (as antigas valem como a padrão); só "pergunta" traz resposta aprovada
            if ("personalizada".equals(s.tipo())) {
                if (!INSTRUCOES_ANTIGAS.contains(s.promptOuResposta())) instrucao = nvl(s.promptOuResposta(), INSTRUCAO_PADRAO);
            } else if (!"ia".equals(s.origem())) aprovada = nvl(s.promptOuResposta(), ""); // só a sua vale de base
            repo.incrementarUso(id);
        } else {
            id = repo.inserir(portal, "personalizada", pergunta, Texto.hash(pergunta), INSTRUCAO_PADRAO,
                    "ia", SituacaoRepo.ATIVA, "");
        }
        // falha da IA sobe: o Orquestrador para a busca e avisa
        String texto = escreverTexto(pedido -> ia.conversar(SYSTEM_TEXTO, pedido),
                pedidoTexto(pergunta, instrucao, aprovada, limite, contextoVaga, cv), empresaDaVaga(contextoVaga), !limite.isBlank());
        if ("null".equalsIgnoreCase(texto)) return null; // a IA disse que não tem o que escrever: segue o fluxo das perguntas
        textos.inserir(portal, pergunta, primeiraLinha(contextoVaga), cv == null ? "" : cv.nome(), texto);
        return new Resultado(Tipo.APLICADA, texto, id);
    }

    private String pedidoTexto(String pergunta, String instrucao, String aprovada, String limite, String contextoVaga, Cv cv) {
        return "PERGUNTA/CAMPO:\n" + pergunta + "\n\nINSTRUÇÕES DO CANDIDATO PARA ESTE TIPO DE CAMPO:\n" + instrucao
                + (aprovada.isBlank() ? "" : "\n\nRESPOSTA APROVADA ANTERIORMENTE (base de fatos e de tom):\n" + aprovada)
                + limite
                + "\n\nVAGA:\n" + nvl(contextoVaga, "")
                + "\n\nDADOS FIXOS:\n" + cvContexto.dadosParaPrompt()
                + "\n\nCURRÍCULO (fonte de verdade):\n"
                + (cv != null && cv.textoExtraido() != null ? cv.textoExtraido() : cvContexto.textoCvs())
                + correcoesAoCv();
    }

    /**
     * Vai depois do currículo: o modelo pequeno segue o último que leu e ficava com o CV onde o candidato o corrigiu
     * (inglês "básico (A2)" no CV, intermediário de fato; híbrido em MG aceito, o CV só cita Salvador).
     */
    private String correcoesAoCv() {
        String fora = kv.get(KvRepo.DADO, "conhecimentos_fora_do_cv", "");
        return "\n\nVALE SOBRE O CURRÍCULO (o próprio candidato corrigiu; onde o currículo diz outra coisa, vale isto):\n"
                + (fora.isBlank() ? "" : "- " + fora + "\n")
                + "- Modalidade: remoto de qualquer lugar do Brasil; presencial só em Salvador e região; híbrido em Salvador"
                + " e região ou em qualquer cidade de Minas Gerais (ex.: Belo Horizonte). Fora disso, não.\n"
                + "- Números, porcentagens, nomes de colegas e resultados: só os que estão escritos no currículo.\n"
                + "- Áreas em que trabalhou: judiciário (Hammer Consult), agronegócio (DigiFarmz), ERP de gestão empresarial"
                + " (Data Cempro, SYGECOM, com cupom fiscal, NFC-e, NF-e, PIX e contábil, ou seja, sistema fiscal,"
                + " financeiro e de pagamento), monitoramento (SPOT), varejo (James Tip). Qualquer outra área: não tem"
                + " experiência.\n"
                + "- Tempo de uma tecnologia conta do primeiro emprego em que ela aparece: Kafka desde 2021, Laravel desde"
                + " 2021, Node.js desde 2015, PHP desde 2007. Os 15 anos são de carreira, não de cada tecnologia.";
    }

    static final java.util.List<String> PROIBIDAS = java.util.List.of("possuo", "atuo", "atuando", "atuacao", "domino",
            "no entanto", "alem disso", "agregar valor", "apaixonado", "dinamico", "solida", "robusto", "alta escala",
            "desafio", "expertise", "focado");
    static final int TAMANHO_MAXIMO_TEXTO = 300;

    /** Nome da empresa no contexto da vaga ("VAGA: Empresa — Cargo (...)" na busca, "Empresa — Cargo" no teste). */
    static String empresaDaVaga(String contextoVaga) {
        String l = primeiraLinha(nvl(contextoVaga, "")).replaceFirst("^VAGA:\\s*", "");
        int i = l.indexOf(" — ");
        return i < 0 ? "" : l.substring(0, i).trim();
    }

    /** O que o texto da IA quebra das regras que dá para conferir sem IA; vazio quando está ok. */
    static java.util.List<String> problemasDoTexto(String texto, String empresa, boolean temLimite) {
        java.util.List<String> p = new java.util.ArrayList<>();
        String n = " " + Texto.normalizar(texto) + " ";
        for (String w : PROIBIDAS) if (n.contains(" " + w + " ")) p.add("tirar a palavra \"" + w + "\"");
        String e = Texto.normalizar(empresa);
        if (e.length() >= 3 && n.contains(" " + e + " ")) p.add("não citar o nome da empresa (" + empresa + ")");
        if (texto.contains("—") || texto.contains("!")) p.add("sem travessão e sem exclamação");
        if (!temLimite && texto.length() > TAMANHO_MAXIMO_TEXTO)
            p.add("encurtar para até 250 caracteres, com um caso só (está com " + texto.length() + ")");
        return p;
    }

    /**
     * Pede o texto e, se ele quebra uma regra conferível (palavra proibida, nome da empresa, tamanho), pede uma vez
     * a reescrita dizendo o que corrigir. O modelo grátis ignora parte do prompt; a segunda versão vale mesmo que
     * ainda tenha algo, para não travar a vaga.
     */
    private String escreverTexto(java.util.function.UnaryOperator<String> chamar, String pedido, String empresa,
                                 boolean temLimite) {
        String texto = chamar.apply(pedido).trim();
        if ("null".equalsIgnoreCase(texto)) return texto;
        java.util.List<String> p = problemasDoTexto(texto, empresa, temLimite);
        if (p.isEmpty()) return texto;
        String refeito = chamar.apply(pedido + "\n\nSUA RESPOSTA ANTERIOR (rejeitada):\n" + texto
                + "\n\nREESCREVA corrigindo: " + String.join("; ", p)
                + ". Mantenha os mesmos fatos, sem acrescentar nada. Responda SOMENTE com o texto final.").trim();
        return refeito.isBlank() || "null".equalsIgnoreCase(refeito) ? texto : refeito;
    }

    /**
     * Múltipla escolha: o modelo pequeno esquece opções que estão no currículo ou em conhecimentos_fora_do_cv
     * (Kubernetes, Terraform). Marca também toda opção curta escrita com essas palavras lá, fora a stack proibida.
     */
    String completarMultipla(String pergunta, String resposta) {
        if (!pergunta.startsWith(Checkboxes.MARCADOR) || !pergunta.contains("[opções:")) return resposta;
        String lista = pergunta.substring(pergunta.lastIndexOf("[opções:") + 8, pergunta.lastIndexOf(']'));
        String fonte = " " + Texto.normalizar(cvContexto.textoCvs() + " " + kv.get(KvRepo.DADO, "conhecimentos_fora_do_cv", "")) + " ";
        java.util.Set<String> proibida = new java.util.HashSet<>();
        for (String t : kv.get(KvRepo.PREF, "stack_proibida", "").split(",")) if (!Texto.normalizar(t).isEmpty()) proibida.add(Texto.normalizar(t));
        java.util.LinkedHashSet<String> marcadas = new java.util.LinkedHashSet<>();
        for (String r : resposta.split("\\s*\\|\\s*")) if (!r.isBlank()) marcadas.add(r.trim());
        boolean somou = false;
        for (String op : lista.split("\\s*\\|\\s*")) {
            String n = Texto.normalizar(op);
            if (n.isEmpty() || n.split(" ").length > 3 || proibida.contains(n) || marcadas.contains(op.trim())) continue;
            if (fonte.contains(" " + n + " ")) { marcadas.add(op.trim()); somou = true; }
        }
        if (somou) marcadas.removeIf(m -> Texto.normalizar(m).startsWith("nenhum"));
        return String.join(" | ", marcadas);
    }

    /** Resposta de um modelo no teste de textos: o que iria para o campo e qual dos dois caminhos do sistema respondeu. */
    public record Teste(String caminho, String resposta, String motivo, long ms) {}

    /**
     * Teste de textos do painel: monta o pedido igual à busca (texto livre personalizado ou JSON das perguntas objetivas)
     * e chama só o {@code modelo}. Não consulta as respostas salvas como atalho nem grava nada.
     *
     * @param tipo texto, area, escolha (radio/select) ou multipla (checkboxes)
     */
    public Teste testar(String pergunta, String tipo, java.util.List<String> opcoes, String contextoVaga, String modelo) {
        boolean areaDeTexto = "area".equals(tipo);
        java.util.List<String> ordenadas = new java.util.ArrayList<>(opcoes);
        java.util.Collections.sort(ordenadas); // igual a Radios/Selects/Checkboxes
        String chave = switch (tipo) {
            case "escolha" -> pergunta + " [opções: " + String.join(" | ", ordenadas) + "]";
            case "multipla" -> Checkboxes.MARCADOR + pergunta + " [opções: " + String.join(" | ", ordenadas) + "]";
            default -> pergunta;
        };
        long inicio = System.currentTimeMillis();
        if (sensivel(chave)) return new Teste("sensível", "", "dado sensível: a busca chama você", 0);
        if (!fatual(chave) && discursiva(chave, areaDeTexto)) {
            String texto = escreverTexto(pedido -> ia.conversarCom(modelo, SYSTEM_TEXTO, pedido),
                    pedidoTexto(chave, INSTRUCAO_PADRAO, "", "", contextoVaga, null), empresaDaVaga(contextoVaga), false);
            return new Teste("texto personalizado", texto, "", System.currentTimeMillis() - inicio);
        }
        JsonNode r = IaClient.extrairJson(ia.conversarCom(modelo, SYSTEM, montarPedido(chave, contextoVaga, "")));
        boolean ok = r.path("resolvido").asBoolean(false) && !nulo(r.path("resposta").asText(""));
        return new Teste(ok ? "resposta objetiva" : "não resolvido (vira pendência)",
                ok ? completarMultipla(chave, r.path("resposta").asText()) : "",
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
                + "\n\nDADOS FIXOS:\n" + cvContexto.dadosParaPrompt()
                + "\n\nRESPOSTAS JÁ SALVAS (as mais parecidas com a pergunta):\n" + cvContexto.respostasSalvas(s.padraoPergunta(), 40)
                + "\n\nCURRÍCULOS:\n" + cvContexto.textoCvs();
        ia.esquecerModelo();
        String texto = ia.conversar(SYSTEM_TEXTO, pedido).trim();
        EventoJson.sugestao(s.portal(), s.padraoPergunta(), s.contexto(), texto, ia.ultimoModelo());
        return texto;
    }

    public static boolean opcional(String pergunta) {
        String n = Texto.normalizar(pergunta);
        return !n.contains("opcoes") && (n.contains("opcional") || n.contains("nao e necessario o preenchimento")
                || n.contains("caso voce") || n.contains("se aplicavel") || n.contains("quando aplicavel"));
    }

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

    private static final String SYSTEM_TEXTO = """
            Você escreve, em primeira pessoa e em português do Brasil, a resposta de um candidato para um campo de texto
            de uma candidatura. Ele é um dev sênior respondendo rápido, como responderia a um recrutador no chat: direto,
            sem se vender. Se houver LIMITE DO CAMPO no pedido, ele manda.

            Tamanho (é regra, não sugestão):
            - Logística ou cadastro (disponibilidade, início, modalidade, mudança, PcD, parentes na empresa, certificações,
              nome, CEP, formação): só a resposta, sem falar de experiência. Ex.: "Imediata.", "Não tenho certificações.",
              "Tecnólogo em ADS pela UNIASSELVI, concluído em 2025.".
            - Sim/não sobre experiência: 1 frase, até 150 caracteres. Ex.: "Sim, uso Kafka desde 2021, na DigiFarmz e hoje
              na Hammer Consult.".
            - Experiência, situação ou apresentação ("conte", "descreva", "comente", "fale sobre você", "por que"): até 2
              frases curtas, 250 caracteres no total, com um caso só.

            Conteúdo:
            - Comece pela resposta. Não repita nem parafraseie a pergunta.
            - O CURRÍCULO é a fonte de verdade, junto com conhecimentos_fora_do_cv (nos dados fixos), que o próprio candidato
              informou e vale sobre o currículo. Use os fatos do jeito que estão lá, sem criar empresa, tecnologia, tempo,
              causa, número ou personagem, e sem juntar fatos de empregos diferentes numa história só. Meta (SLO) não é
              resultado alcançado. Se o currículo não traz o detalhe, uma resposta genérica e verdadeira é melhor.
            - Tecnologia que ele não tem: diga numa frase e cite no máximo a mais próxima que ele usa. Ex.: "Não trabalhei
              com C#. No backend uso Node.js, PHP e Java.". Não recite a stack inteira.
            - Stack, quando perguntada: comece pelo que a vaga pede e que ele tem. Se a vaga pede PHP, cite PHP/Laravel.
            - A VAGA diz o que a empresa pede, não o que ele tem: nunca afirme algo só porque a vaga pede. Ele "tem
              experiência" com o que está num emprego do currículo; o que só está nas competências ele "conhece" ou "já
              usou", nunca "domina". Os fortes dele são Node.js, TypeScript, PHP/Laravel, Kafka, AWS e microsserviços.
            - Cidade, regime e idiomas: os do currículo. Presencial só em Salvador e região; híbrido em Salvador e região
              ou em Minas Gerais. Fora disso, ou mudança de cidade: diga que não e que topa remoto. Inglês: intermediário,
              nunca fluência ou conversação.
            - "Por que a vaga" ou "o que te fez se candidatar": fale do que ele já faz que bate com a vaga (os fortes
              acima). Tecnologia ou área que a vaga pede e ele não tem forte (ex.: Java) não entra.
            - A pergunta pede um caso que o currículo não descreve (mentoria, conflito, erro, feedback): conte em uma
              ou duas frases gerais o que ele faz, usando conhecimentos_fora_do_cv se tiver, sem criar pessoa,
              tecnologia, situação ou resultado.
            - Modalidade, disponibilidade e salário só entram se a pergunta pedir. Numa apresentação, não fale de remoto,
              híbrido ou início.
            - Valores: só o número com ponto, ex.: 7.000.

            Natural e simples: escreva como ele digitaria num chat com o recrutador, em ordem direta (sujeito, verbo,
            fato), frases curtas, sem currículo em forma de frase nem lista de tecnologias. Leia a resposta em voz alta:
            se soa como texto de LinkedIn, simplifique.
            Ex. bom (apresentação): "Sou dev backend há mais de 15 anos. Hoje trabalho com PHP, Laravel e Kafka na Hammer
            Consult, processando eventos de todas as comarcas de Minas Gerais."
            Ex. ruim: "Engenheiro de Software Sênior focado em sistemas distribuídos, atuando da arquitetura ao deploy."

            Tom: palavras simples, como dev fala ("tenho", "trabalhei", "usei", "fiz"). Palavras PROIBIDAS (reescreva a
            frase se aparecerem): "possuo", "atuo", "atuando", "atuação", "domino", "no entanto", "além disso", "agregar
            valor", "apaixonado", "dinâmico", "sólida", "robusto", "alta escala", "desafio", "expertise", "focado".
            Sem saudação, sem frase de fechamento, sem nome da empresa da vaga, sem travessão, sem exclamação. Não comece
            toda resposta com "Sim,".
            Sem markdown, títulos, aspas ou inglês. Responda SOMENTE com o texto final, pronto para colar no campo.
            """;


    private static final java.util.regex.Pattern FORA_DAS_OPCOES =
            java.util.regex.Pattern.compile("^a resposta \"[\\s\\S]*\" não corresponde a nenhuma opção de: ([\\s\\S]+)$");

    /**
     * Garante que a pergunta de um chamado de pendência apareça em Pendências para o usuário responder. Hoje só a
     * resposta salva que não casa com as opções do campo chega aqui sem formulário: a regra exata é desativada (com
     * essas opções ela nunca vai servir) e abre-se a pendência. Devolve o id, ou 0 se o chamado não é uma pergunta
     * respondível em Pendências (dado sensível, campo ilegível, teste do portal).
     */
    public long abrirPendencia(String portal, String motivo, String contextoVaga) {
        java.util.regex.Matcher m = FORA_DAS_OPCOES.matcher(motivo == null ? "" : motivo);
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

    private static final String SYSTEM = """
            Você preenche um formulário de candidatura em nome de um dev sênior. Responda SOMENTE com JSON:
            {"resolvido": true|false, "resposta": "...", "motivo": "por quê"}.
            A resposta é o mínimo que responde: a opção, uma palavra, um número ou uma frase curta (até 100 caracteres).
            Começa pelo fato, não repete a pergunta, sem "possuo"/"atuo" e sem falar de experiência quando não pedem.
            Se houver LIMITE DO CAMPO (tamanho máximo ou só número), respeite.

            Fonte: o CURRÍCULO, os dados fixos, as preferências e as respostas já salvas (dadas pelo candidato). O currículo
            manda: se uma resposta salva contradiz o currículo, vale o currículo. Exceção: conhecimentos_fora_do_cv (nos dados
            fixos) foi dito pelo próprio candidato e vale sobre o currículo. Nunca invente experiência.
            A VAGA só diz o que a empresa pede; ela nunca é prova de que o candidato tem algo.
            - "Sim" sobre experiência, área ou domínio (ex.: sistemas financeiros, pagamentos, saúde, Flutter) só se o
              currículo ou conhecimentos_fora_do_cv citam isso com essas palavras ou equivalentes diretos. Parecido não
              conta (API REST não é sistema de pagamento). Na dúvida, "Não".
            - Tecnologia, ferramenta ou área que não aparece no currículo nem em conhecimentos_fora_do_cv: "Não", "Nenhum"
              ou "0" (resolvido true). Se as opções são só faixas de tempo sem zero, resolvido false.
            - Múltipla escolha: confira cada opção, uma a uma, no currículo e em conhecimentos_fora_do_cv, e marque todas
              as que aparecem em qualquer um dos dois.
            - Nível: Avançado para o que está no resumo, num emprego ou é ferramenta do dia a dia listada (Git, Linux, SQL);
              Intermediário para o que só está nas competências ou em projeto pessoal; Básico para o que só tangencia o
              currículo; Nenhum para o que não aparece.
            - Anos de experiência: só o número, do primeiro ao último emprego em que a tecnologia aparece ("Atual" vai até a
              DATA DE HOJE), nunca acima do tempo de carreira do currículo. Projeto pessoal não conta. Só nas competências,
              sem emprego: resolvido false. Em faixas, marque UMA.
            - Pretensão: só o valor mensal com ponto, sem R$ (ex.: 7.000). Regime: o da pergunta; se ela não diz, o da VAGA
              (cooperado = PJ); sem regime em lugar nenhum, CLT. Valores das PREFERÊNCIAS. Em faixas, a que contém o valor.
            - Cidade, idiomas e formação: os do currículo. Presencial só em Salvador e região; híbrido em Salvador e região
              ou em Minas Gerais; fora disso, ou mudança de cidade: "Não". Idioma que o currículo não cita: o nível mais baixo.
            - Dados sensíveis (RG, nome do pai, senhas, bancários): resolvido false.
            - Faltou informação: {"resolvido": false, "resposta": "", "motivo": "o que falta"}.
            """;

    private String montarPedido(String pergunta, String contextoVaga, String limite) {
        StringBuilder sb = new StringBuilder();
        sb.append("DATA DE HOJE: ").append(java.time.LocalDate.now()).append(" (use para calcular tempo de experiência)\n\n")
                .append("PERGUNTA DO FORMULÁRIO:\n").append(pergunta)
                .append(pergunta.contains("[opções:")
                        ? pergunta.startsWith(Checkboxes.MARCADOR) ? "\n(Responda com o texto exato das opções que se aplicam, separadas por \" | \".)"
                        : "\n(Responda com o texto exato de UMA das opções.)" : "")
                .append(limite)
                .append("\n\nVAGA:\n").append(contextoVaga == null ? "" : contextoVaga);
        sb.append("\n\nDADOS FIXOS:\n").append(cvContexto.dadosParaPrompt());
        sb.append("\n\nPREFERÊNCIAS:\n").append(kv.todos(KvRepo.PREF));
        sb.append("\n\nRESPOSTAS JÁ SALVAS (as mais parecidas com a pergunta):\n").append(cvContexto.respostasSalvas(pergunta, 40));
        sb.append("\n\nCURRÍCULO:\n").append(cvContexto.textoCvs());
        sb.append(correcoesAoCv());
        return sb.toString();
    }
}
