package com.huber.searchjob.engine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.openqa.selenium.WebDriver;

/**
 * ProgramaThor: a listagem pública /jobs (poucas páginas) traz todas as vagas abertas; o portal não tem busca por texto
 * (/jobs?search= é ignorado e /jobs-&lt;skill&gt; só existe para o nome exato de uma skill, ex.: "node" e "full stack"
 * davam 404), então o termo é procurado no card (título e skills). A candidatura exige login e usa o botão
 * "Quero me candidatar".
 */
public class ProgramaThorDriver extends PortalWebDriver {
    private static final Pattern INICIO = Pattern.compile("<a href=\"(/jobs/[^\"]+)\">");
    private static final Pattern TITULO = Pattern.compile("<h3[^>]*>(.*?)</h3>", Pattern.DOTALL);
    private static final Pattern SPAN = Pattern.compile("<span><i class='[^']*'></i>([^<]*)</span>");
    /** O portal só tem vagas de desenvolvimento: estes termos valem por "todas". */
    private static final Set<String> GENERICOS = Set.of("programador", "programadora", "desenvolvedor", "desenvolvedora",
            "dev", "developer", "software", "ti");
    private static final int MAX_PAGINAS = 10;

    /** Todas as vagas abertas, lidas uma vez por sessão (os termos seguintes filtram a mesma lista). */
    private List<Vaga> abertas;

    public ProgramaThorDriver(NavegadorFirefox navegador, SituacaoService situacoes) {
        super(navegador, situacoes);
    }

    @Override
    public String nome() {
        return "ProgramaThor";
    }

    @Override
    public List<Vaga> buscar(String termo, int max) throws Exception {
        if (abertas == null) abertas = listarAbertas();
        List<Vaga> out = new ArrayList<>();
        for (Vaga v : abertas) if (casa(termo, v)) out.add(v);
        // a listagem não traz data e mistura vagas em destaque antigas: o id é sequencial, então id maior = mais nova
        out.sort(Comparator.comparingLong((Vaga v) -> numero(v.id())).reversed());
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    private List<Vaga> listarAbertas() throws Exception {
        Map<String, Vaga> porId = new LinkedHashMap<>();
        for (int pagina = 1; pagina <= MAX_PAGINAS; pagina++) {
            if (pagina > 1) pausa(1500); // o portal responde 429 a pedidos em sequência
            String html = get("https://programathor.com.br/jobs" + (pagina == 1 ? "" : "/page/" + pagina));
            List<Vaga> vagas = parse(html, Integer.MAX_VALUE);
            for (Vaga v : vagas) porId.putIfAbsent(v.id(), v);
            if (vagas.isEmpty() || !html.contains("/jobs/page/" + (pagina + 1))) break;
        }
        return new ArrayList<>(porId.values());
    }

    /**
     * O termo aparece no título ou no card (empresa, local, skills) como palavra inteira ("java" não casa "javascript");
     * termo de várias palavras também casa junto ou com hífen ("full stack" = "fullstack" = "full-stack").
     */
    static boolean casa(String termo, Vaga v) {
        String t = Texto.normalizar(termo);
        if (t.isEmpty() || GENERICOS.contains(t)) return true;
        String card = " " + Texto.normalizar(v.cargo() + " " + v.descricao()) + " ";
        if (card.contains(" " + t + " ")) return true;
        return t.contains(" ") && card.contains(" " + t.replace(" ", "") + " ");
    }

    private static long numero(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            return 0; // id fora do padrão vai para o fim
        }
    }

    static List<Vaga> parse(String html, int max) {
        List<Vaga> out = new ArrayList<>();
        Matcher m = INICIO.matcher(html);
        List<int[]> pos = new ArrayList<>();
        List<String> paths = new ArrayList<>();
        while (m.find()) {
            pos.add(new int[] {m.end()});
            paths.add(m.group(1));
        }
        for (int i = 0; i < paths.size() && out.size() < max; i++) {
            int fim = i + 1 < pos.size() ? pos.get(i + 1)[0] : html.length();
            String bloco = html.substring(pos.get(i)[0], fim);
            int fecha = bloco.indexOf("</a>"); // o card acaba no </a>: depois vêm anúncios e, no último, o rodapé com todas as skills
            if (fecha >= 0) bloco = bloco.substring(0, fecha);
            Matcher t = TITULO.matcher(bloco);
            if (!t.find()) continue; // links de menu/rodapé para /jobs não têm card
            List<String> spans = new ArrayList<>();
            Matcher s = SPAN.matcher(bloco);
            while (s.find()) spans.add(Html.texto(s.group(1)));
            String path = paths.get(i);
            String id = path.replaceAll("^/jobs/(\\d+).*", "$1");
            String empresa = spans.size() > 0 ? spans.get(0) : "";
            String local = spans.size() > 1 ? spans.get(1) : "";
            String regime = spans.size() > 4 ? spans.get(4) : "";
            // a listagem não traz data de publicação: fica nula e passa no filtro de recência
            out.add(new Vaga("ProgramaThor", id, empresa, Html.texto(t.group(1)),
                    "https://programathor.com.br" + path, local, local, null, regime + " " + Html.texto(bloco)));
        }
        return out;
    }

    /** Edição da conta: deslogado, redireciona para /users/sign_in. */
    @Override
    protected String paginaLogada() {
        return "https://programathor.com.br/users/edit";
    }

    @Override
    protected String paginaLogin() {
        return "https://programathor.com.br/users/sign_in";
    }

    /** Deslogado, sai de /users/edit; com o "não sou um robô" na frente, chama você em vez de travar ou dar logado. */
    @Override
    public Boolean logado() {
        return logadoPassandoDesafio("https://programathor.com.br/users/edit");
    }

    @Override
    public boolean abrirLogin() {
        return abrirLoginPassandoDesafio();
    }

    @Override
    public boolean loginSoPeloLinkedin() {
        return true;
    }

    @Override
    public boolean pedeCaptcha() {
        return desafio(navegador.driver()) || super.pedeCaptcha();
    }

    @Override
    protected Optional<Desfecho> casoEspecial(WebDriver d, String corpo) {
        return desafioNaCandidatura(d);
    }

    @Override
    protected String[] textosBloqueio() {
        // ex.: "Você não pode se candidatar: esta vaga requer habilidade(s) que você não possui."
        // a segunda frase é a página de erro 500 do próprio portal (algumas vagas quebram até logado)
        return new String[] {"voce nao pode se candidatar", "ha algo de errado com essa pagina"};
    }

    @Override
    protected String[] botoesAvanco() {
        return new String[] {"Continuar", "Próximo"};
    }

    @Override
    protected String[] botoesEnvio() {
        return new String[] {"Quero me candidatar", "Candidatar-se", "Candidatar", "Enviar candidatura"};
    }

    @Override
    protected String[] textosSucesso() {
        return new String[] {"candidatura enviada", "voce se candidatou com sucesso", "candidatura realizada"};
    }
}
