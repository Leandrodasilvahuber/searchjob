package com.huber.searchjob.engine;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openqa.selenium.SessionNotCreatedException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WindowType;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeDriverService;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;
import org.openqa.selenium.firefox.GeckoDriverService;
import org.openqa.selenium.remote.http.ClientConfig;

/**
 * Firefox dirigido por Selenium com perfil persistente em data/firefox-profile
 * (faça login uma vez e a sessão fica salva). Não usa o Firefox aberto do usuário para não travar o perfil.
 * <p>
 * Com {@link #chrome()}, abre o Google Chrome (perfil em data/chrome-profile) em vez do Firefox: usado no Indeed,
 * onde o Cloudflare prende o Firefox do Selenium no "não sou um robô" sem fim.
 */
public class NavegadorFirefox {
    private WebDriver driver;
    private final boolean chrome;
    /** Processo do Chrome aberto por nós (o Selenium só se conecta a ele): fechar() encerra. */
    private Process processoChrome;
    /** Janela comum (sem automação) aberta para você entrar: ninguém pode abrir o Firefox do robô no mesmo perfil. */
    private volatile boolean loginManual;

    public NavegadorFirefox() {
        this(false);
    }

    private NavegadorFirefox(boolean chrome) {
        this.chrome = chrome;
    }

    /** Navegador Chrome com perfil próprio, para os portais que barram o Firefox automatizado. */
    public static NavegadorFirefox chrome() {
        return new NavegadorFirefox(true);
    }

    /** Nome do navegador para as mensagens ("resolva na janela do …"). */
    public String nome() {
        return chrome ? "Chrome" : "Firefox";
    }
    /** Traz a janela para a frente (login, CAPTCHA, ação manual). Janela morta não derruba o chamado. */
    public synchronized void mostrar() {
        if (driver == null) return;
        try {
            driver.manage().window().maximize();
            driver.switchTo().window(driver.getWindowHandle());
        } catch (WebDriverException e) {
            // sem janela para mostrar: o próximo driver() abre outra
        }
    }

    public synchronized WebDriver driver() {
        if (driver != null) {
            try {
                driver.getWindowHandle(); // sessão viva?
            } catch (WebDriverException e) {
                fechar(); // Firefox/geckodriver morreu (ou foi fechado): abre outro em vez de falhar todas as vagas seguintes
            }
        }
        if (driver == null && chrome) {
            try {
                driver = abrirChrome();
            } catch (Exception e) {
                fechar();
                throw new IllegalStateException("Não foi possível abrir o Chrome: " + e.getMessage(), e);
            }
        }
        if (driver == null) {
            try {
                Path perfil = Path.of(System.getProperty("searchjob.firefox-profile", "data/firefox-profile")).toAbsolutePath();
                Files.createDirectories(perfil);
                apontarGeckodriver();
                FirefoxOptions o = new FirefoxOptions();
                String binario = binarioFirefox();
                if (binario != null) o.setBinary(binario);
                o.addArguments("-profile", perfil.toString());
                // sites multilíngues (InHire, Greenhouse) abrem em inglês sem isto e a IA pula achando que a vaga é em inglês
                o.addPreference("intl.accept_languages", "pt-BR, pt, en-US, en");
                if (Boolean.getBoolean("searchjob.headless")) o.addArguments("-headless");
                o.setPageLoadTimeout(Duration.ofSeconds(60));
                o.setScriptTimeout(Duration.ofSeconds(30));
                // página em loop de JavaScript deixa o Firefox sem responder: sem este limite o Selenium espera 3 min por comando
                var cliente = ClientConfig.defaultConfig().readTimeout(Duration.ofSeconds(45));
                try {
                    driver = new FirefoxDriver(GeckoDriverService.createDefaultService(), o, cliente);
                } catch (SessionNotCreatedException e) {
                    // Firefox órfão (de uma execução anterior do app) segurando o perfil: libera e tenta de novo
                    if (!liberarPerfil(perfil)) throw e;
                    driver = new FirefoxDriver(GeckoDriverService.createDefaultService(), o, cliente);
                }
            } catch (Exception e) {
                throw new IllegalStateException("Não foi possível abrir o Firefox: " + e.getMessage(), e);
            }
        }
        return driver;
    }

    /**
     * O Chrome é aberto como um Chrome comum (sem as flags de automação que o chromedriver põe) e o Selenium só se
     * conecta pela porta de depuração. Assim o navigator.webdriver fica false e o desafio do Cloudflare/"não sou um
     * robô" do Indeed passa sozinho ou com um clique seu, em vez de voltar sem fim.
     */
    private WebDriver abrirChrome() throws Exception {
        Path perfil = Path.of(System.getProperty("searchjob.chrome-profile", "data/chrome-profile")).toAbsolutePath();
        Files.createDirectories(perfil);
        Path porta = perfil.resolve("DevToolsActivePort");
        for (int tentativa = 1; ; tentativa++) {
            Files.deleteIfExists(porta);
            List<String> cmd = new ArrayList<>(List.of(binarioChrome(), "--user-data-dir=" + perfil,
                    "--remote-debugging-port=0", "--remote-allow-origins=*", "--no-first-run", "--no-default-browser-check",
                    "--lang=pt-BR", "--password-store=basic", "--start-maximized"));
            if (Boolean.getBoolean("searchjob.headless")) cmd.add("--headless=new");
            cmd.add("about:blank");
            processoChrome = new ProcessBuilder(cmd).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            String endereco = null;
            for (int i = 0; i < 150 && endereco == null && processoChrome.isAlive(); i++) {
                if (Files.exists(porta)) {
                    List<String> linhas = Files.readAllLines(porta);
                    if (!linhas.isEmpty() && !linhas.get(0).isBlank()) endereco = "127.0.0.1:" + linhas.get(0).trim();
                }
                if (endereco == null) Thread.sleep(200);
            }
            if (endereco != null) {
                ChromeOptions o = new ChromeOptions();
                o.setExperimentalOption("debuggerAddress", endereco);
                o.setPageLoadTimeout(Duration.ofSeconds(60));
                o.setScriptTimeout(Duration.ofSeconds(30));
                var cliente = ClientConfig.defaultConfig().readTimeout(Duration.ofSeconds(45));
                ChromeDriver c = new ChromeDriver(ChromeDriverService.createDefaultService(), o, cliente);
                // ao conectar, o chromedriver pode ficar preso numa aba que o Chrome fechou ao abrir: vai para uma viva
                try {
                    c.getWindowHandle();
                    c.getTitle();
                } catch (WebDriverException e) {
                    var abas = c.getWindowHandles();
                    if (abas.isEmpty()) c.switchTo().newWindow(WindowType.TAB);
                    else c.switchTo().window(abas.iterator().next());
                }
                // o Cloudflare olha navigator.webdriver: esconde em toda página nova
                try {
                    c.executeCdpCommand("Page.addScriptToEvaluateOnNewDocument", Map.of("source",
                            "Object.defineProperty(Navigator.prototype,'webdriver',{get:()=>false,configurable:true});"));
                } catch (WebDriverException e) {
                    // sem CDP: segue assim mesmo
                }
                return c;
            }
            processoChrome.destroyForcibly();
            // Chrome órfão (execução anterior) segurando o perfil: o novo só repassa a URL para ele e sai
            if (tentativa >= 2 || !liberarPerfilChrome(perfil))
                throw new IllegalStateException("o Chrome não abriu a porta de depuração (perfil " + perfil + " em uso?)");
        }
    }

    /** true enquanto a janela de login manual está aberta (Indeed): aí {@link #driver()} não deve ser chamado. */
    public boolean emLoginManual() {
        return loginManual;
    }

    /**
     * Login/CAPTCHA à mão no Chrome: o Google recusa login ("Esse navegador ou app pode não ser seguro") em Chrome
     * com porta de depuração. Fecha o Chrome do robô e abre um Chrome comum, com o mesmo perfil, na página em que o
     * robô estava. Você entra; os cookies ficam no perfil e o robô reabre o dele já logado ({@link #fecharLoginManual}).
     * No Firefox é igual: o Cloudflare do Indeed prende o Firefox do Selenium no "não sou um robô", mas não um Firefox
     * comum com o mesmo perfil.
     */
    public synchronized void abrirLoginManual() {
        loginManual = true;
        foraDoDesafio = 0;
        abertoEm = System.currentTimeMillis();
        String url = "about:blank";
        if (driver != null) {
            try {
                url = driver.getCurrentUrl();
            } catch (WebDriverException e) {
                // janela morta: abre em branco
            }
        }
        fechar();
        if (!chrome) {
            try {
                Path perfil = Path.of(System.getProperty("searchjob.firefox-profile", "data/firefox-profile")).toAbsolutePath();
                liberarPerfil(perfil);
                // fora do geckodriver, o Firefox do snap só abre pelo atalho (o executável interno pede as libs do snap)
                String binario = Files.isExecutable(Path.of("/snap/bin/firefox")) ? "/snap/bin/firefox"
                        : binarioFirefox() != null ? binarioFirefox() : "firefox";
                processoChrome = new ProcessBuilder(binario, "-profile", perfil.toString(),
                        "-no-remote", "-new-instance", url == null || url.isBlank() ? "about:blank" : url)
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            } catch (IOException e) {
                processoChrome = null;
            }
            return;
        }
        try {
            Path perfil = Path.of(System.getProperty("searchjob.chrome-profile", "data/chrome-profile")).toAbsolutePath();
            Files.createDirectories(perfil);
            liberarPerfilChrome(perfil);
            processoChrome = new ProcessBuilder(binarioChrome(), "--user-data-dir=" + perfil, "--no-first-run",
                    "--no-default-browser-check", "--lang=pt-BR", "--password-store=basic", "--start-maximized",
                    url == null || url.isBlank() ? "about:blank" : url)
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        } catch (IOException e) {
            processoChrome = null;
        }
    }

    /** Fecha o Chrome do login manual; o próximo {@link #driver()} reabre o do robô com o mesmo perfil (já logado). */
    public synchronized void fecharLoginManual() {
        loginManual = false;
        if (driver == null) fechar();
    }

    /** Encerra os Chrome que ainda usam o perfil e apaga os locks. Devolve false se não havia nada para liberar. */
    static boolean liberarPerfilChrome(Path perfil) {
        boolean liberou = false;
        for (ProcessHandle p : ProcessHandle.allProcesses().toList()) {
            if (p.pid() == ProcessHandle.current().pid()) continue;
            String cmd = p.info().commandLine().orElse("");
            if (cmd.contains("chrom") && !cmd.contains("chromedriver") && cmd.contains("--user-data-dir=" + perfil)) {
                p.destroyForcibly();
                try {
                    p.onExit().get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    // segue: o lock é apagado mesmo assim
                }
                liberou = true;
            }
        }
        for (String lock : new String[] {"SingletonLock", "SingletonSocket", "SingletonCookie"}) {
            try {
                liberou |= Files.deleteIfExists(perfil.resolve(lock));
            } catch (IOException e) {
                // sem permissão: o erro original sobe
            }
        }
        return liberou;
    }

    /** google-chrome do sistema; pode ser forçado com -Dsearchjob.chrome-binary. */
    static String binarioChrome() {
        String forcado = System.getProperty("searchjob.chrome-binary");
        if (forcado != null && !forcado.isBlank()) return forcado;
        for (String b : new String[] {"/usr/bin/google-chrome-stable", "/usr/bin/google-chrome", "/usr/bin/chromium",
                "/usr/bin/chromium-browser", "/snap/bin/chromium"})
            if (Files.isExecutable(Path.of(b))) return b;
        return "google-chrome";
    }

    /**
     * Encerra os Firefox que ainda usam o perfil e apaga o lock que ficou para trás.
     * Devolve false se não havia nada para liberar (o erro é outro).
     */
    static boolean liberarPerfil(Path perfil) {
        boolean liberou = false;
        for (ProcessHandle p : ProcessHandle.allProcesses().toList()) {
            if (p.pid() == ProcessHandle.current().pid()) continue; // o próprio app (o caminho do perfil pode estar no -D)
            String cmd = p.info().commandLine().orElse("");
            // só o executável do Firefox: o Maven/Java que recebeu o caminho do perfil num -D não é o dono do perfil
            if (p.info().command().orElse("").contains("firefox") && !cmd.contains("geckodriver") && cmd.contains(perfil.toString())) {
                p.destroyForcibly();
                try {
                    p.onExit().get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    // segue: o lock é apagado mesmo assim
                }
                liberou = true;
            }
        }
        for (String lock : new String[] {"lock", ".parentlock"}) {
            try {
                liberou |= Files.deleteIfExists(perfil.resolve(lock));
            } catch (IOException e) {
                // sem permissão: o Firefox reclama de novo e o erro original sobe
            }
        }
        return liberou;
    }

    /**
     * Firefox instalado por snap: /snap/bin/firefox é um atalho que o geckodriver não aceita
     * ("binary is not a Firefox executable"), então usa o executável real. Pode ser forçado com -Dsearchjob.firefox-binary.
     */
    static String binarioFirefox() {
        String forcado = System.getProperty("searchjob.firefox-binary");
        if (forcado != null && !forcado.isBlank()) return forcado;
        Path snap = Path.of("/snap/firefox/current/usr/lib/firefox/firefox");
        return Files.isExecutable(snap) ? snap.toString() : null;
    }

    /**
     * Usa o geckodriver do PATH (pré-requisito do README). Sem isso o Selenium Manager tenta baixar o Firefox
     * e registra um aviso 404 em ftp.mozilla.org. Pode ser forçado com -Dwebdriver.gecko.driver.
     */
    static void apontarGeckodriver() {
        if (System.getProperty("webdriver.gecko.driver") != null) return;
        String path = System.getenv("PATH");
        if (path == null) return;
        for (String dir : path.split(File.pathSeparator)) {
            Path g = Path.of(dir, "geckodriver");
            if (Files.isExecutable(g)) {
                System.setProperty("webdriver.gecko.driver", g.toString());
                return;
            }
        }
    }

    /** Leituras seguidas da janela manual já fora da verificação. */
    private int foraDoDesafio;
    /** Quando a janela manual abriu: nos primeiros segundos o título ainda é o da aba carregando. */
    private long abertoEm;

    /**
     * Detecta o fim do "não sou um robô" na janela manual do Firefox. Quando o título deixa de
     * indicar desafio por 3 leituras seguidas, a sessão retoma sem exigir novo clique em Resolvido.
     */
    public synchronized boolean desafioManualPassou() {
        if (!loginManual) return false;
        String titulo = tituloJanelaManual(chrome);
        if (titulo == null || titulo.isBlank()) {
            foraDoDesafio = 0;
            return false;
        }
        // recém-aberta, a janela mostra "Mozilla Firefox" ou a URL antes do Cloudflare montar o desafio: não conta
        if (ehDesafio(titulo) || !paginaCarregada(titulo) || System.currentTimeMillis() - abertoEm < 8000) {
            foraDoDesafio = 0;
            return false;
        }
        return ++foraDoDesafio >= 4;
    }

    /** Título de página de verdade (ex.: "Vagas de Full Stack | Indeed"), não o da aba vazia/carregando. */
    static boolean paginaCarregada(String titulo) {
        String t = titulo.replaceFirst("\\s*[—-]\\s*(Mozilla Firefox|Google Chrome|Chromium)\\s*$", "").trim();
        if (t.isEmpty() || t.equalsIgnoreCase("Mozilla Firefox") || t.equalsIgnoreCase("Google Chrome")
                || t.equalsIgnoreCase("Nova guia") || t.equalsIgnoreCase("Nova aba")
                || t.equalsIgnoreCase("New Tab")) return false;
        return !t.contains("://") && !t.matches("(?i)^[a-z0-9.-]+\\.[a-z]{2,}(/.*)?$");
    }

    static boolean ehDesafio(String titulo) {
        String t = Texto.normalizar(titulo);
        return t.contains("um momento") || t.contains("just a moment") || t.contains("attention required")
                || t.contains("não sou um robô") || t.contains("nao sou um robo")
                || t.contains("confirme que voce e humano") || t.contains("verifique que voce e humano")
                || t.contains("verificacao de seguranca") || t.contains("verify you are human")
                || t.contains("additional verification required") || t.contains("captcha");
    }

    /** Obtém o título da janela (Firefox ou Chrome) do perfil do robô via xdotool. */
    private static String tituloJanelaManual(boolean chrome) {
        String perfil = chrome
                ? Path.of(System.getProperty("searchjob.chrome-profile", "data/chrome-profile")).toAbsolutePath().toString()
                : Path.of(System.getProperty("searchjob.firefox-profile", "data/firefox-profile")).toAbsolutePath().toString();
        try {
            Process busca = new ProcessBuilder("xdotool", "search", "--name", chrome ? "Google Chrome|Chromium" : "Mozilla Firefox")
                    .redirectErrorStream(true).start();
            List<String> janelas = new String(busca.getInputStream().readAllBytes()).lines().map(String::trim)
                    .filter(s -> s.matches("\\d+")).toList();
            busca.waitFor(3, TimeUnit.SECONDS);
            for (String w : janelas) {
                Process pid = new ProcessBuilder("xdotool", "getwindowpid", w).redirectErrorStream(true).start();
                String p = new String(pid.getInputStream().readAllBytes()).trim();
                pid.waitFor(3, TimeUnit.SECONDS);
                if (!p.matches("\\d+")) continue;
                boolean doRobo = ProcessHandle.of(Long.parseLong(p)).flatMap(h -> h.info().commandLine())
                        .map(c -> c.contains(perfil)).orElse(false);
                if (!doRobo) continue;
                Process nome = new ProcessBuilder("xdotool", "getwindowname", w).redirectErrorStream(true).start();
                String titulo = new String(nome.getInputStream().readAllBytes()).trim();
                nome.waitFor(3, TimeUnit.SECONDS);
                return titulo;
            }
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return null;
    }

    public synchronized void fechar() {
        if (driver != null) {
            try {
                driver.quit();
            } catch (WebDriverException e) {
                // já estava morto
            } finally {
                driver = null;
            }
        }
        if (processoChrome != null) {
            // conectado pela porta de depuração, o quit() não fecha o Chrome: encerra o processo. SIGTERM primeiro, para
            // o Chrome gravar os cookies (o login feito à mão) antes de sair; só depois mata o que sobrou
            var filhos = processoChrome.descendants().toList();
            processoChrome.destroy();
            try {
                if (!processoChrome.waitFor(10, TimeUnit.SECONDS)) processoChrome.destroyForcibly();
            } catch (InterruptedException e) {
                processoChrome.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            filhos.forEach(ProcessHandle::destroyForcibly);
            processoChrome = null;
        }
    }
}
