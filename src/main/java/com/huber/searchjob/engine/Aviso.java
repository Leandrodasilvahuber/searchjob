package com.huber.searchjob.engine;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import org.springframework.stereotype.Component;

/**
 * Avisos sonoros com trechos de música clássica (domínio público), sintetizados em onda triangular suave e gravados
 * uma vez num WAV temporário.
 * <ul>
 *   <li>enviada: Vivaldi, "A Primavera";</li>
 *   <li>chamar você: Bach, "Minueto em Sol";</li>
 *   <li>login/CAPTCHA: Beethoven, "Für Elise", repetida enquanto espera;</li>
 *   <li>pulada: Tchaikovsky, "O Lago dos Cisnes" (com intervalo mínimo, para rajadas de puladas não virarem barulho);</li>
 *   <li>fim da sessão: Beethoven, "Ode à Alegria".</li>
 * </ul>
 * Os sons tocam em fila, um por vez, com no mínimo {@link #INTERVALO_ENTRE_SONS_MS} de silêncio entre um e outro.
 */
@Component
public class Aviso {
    private static final long INTERVALO_PULADA_MS = 8000;
    /** Silêncio mínimo entre dois avisos seguidos, para um não emendar no outro. */
    static final long INTERVALO_ENTRE_SONS_MS = 2000;
    private static final int VOLUME = 65536; // 100%: a síntese já sai na altura certa
    private static final int TAXA = 22050;

    // frequências (Hz)
    private static final double PAUSA = 0;
    private static final double G4 = 392.00;
    private static final double A4 = 440.00;
    private static final double B4 = 493.88;
    private static final double C5 = 523.25;
    private static final double D5 = 587.33;
    private static final double E5 = 659.25;
    private static final double F5 = 698.46;
    private static final double G5 = 783.99;
    private static final double A5 = 880.00;
    private static final double B5 = 987.77;
    private static final double C6 = 1046.50;
    private static final double D6 = 1174.66;
    private static final double E6 = 1318.51;
    private static final double F6 = 1396.91;
    private static final double E4 = 329.63;
    private static final double GS4 = 415.30;
    private static final double CS5 = 554.37;
    private static final double DS5 = 622.25;
    private static final double FS5 = 739.99;
    private static final double GS5 = 830.61;

    // Melodias: pares {frequência, duração em ms}. Todas clássicas, de domínio público.

    /** Vivaldi, "A Primavera" (Quatro Estações): alegre, para a candidatura enviada. */
    private static final double[][] ENVIADA = {{E5, 190}, {GS5, 190}, {GS5, 190}, {GS5, 190}, {FS5, 95}, {E5, 95},
            {B5, 480}, {PAUSA, 60}, {B5, 95}, {A5, 95}, {GS5, 190}, {GS5, 190}, {GS5, 190}, {FS5, 95}, {E5, 95},
            {B5, 480}, {PAUSA, 60}, {B5, 95}, {A5, 95}, {GS5, 190}, {A5, 95}, {B5, 95}, {A5, 190}, {GS5, 190},
            {FS5, 380}};
    /** Bach, "Minueto em Sol": calmo, para chamar você. */
    private static final double[][] CHAMAR = {{D5, 300}, {G4, 150}, {A4, 150}, {B4, 150}, {C5, 150}, {D5, 300},
            {G4, 300}, {G4, 300}, {E5, 300}, {C5, 150}, {D5, 150}, {E5, 150}, {FS5, 150}, {G5, 300}, {G4, 300},
            {G4, 450}};
    /** Beethoven, "Für Elise": agradável, repetida enquanto espera o login. */
    private static final double[][] LOGIN = {{E5, 170}, {DS5, 170}, {E5, 170}, {DS5, 170}, {E5, 170}, {B4, 170},
            {D5, 170}, {C5, 170}, {A4, 420}, {PAUSA, 80}, {C5, 170}, {E5, 170}, {A5, 170}, {B5, 420}, {PAUSA, 80},
            {E5, 170}, {GS5, 170}, {B5, 170}, {C6, 520}};
    /** Tchaikovsky, "O Lago dos Cisnes": o tema triste, para a vaga pulada. */
    private static final double[][] PULADA = {{FS5, 420}, {B4, 140}, {CS5, 140}, {D5, 140}, {E5, 140}, {FS5, 560},
            {D5, 140}, {FS5, 560}};
    /** Beethoven, "Ode à Alegria": fim da sessão. */
    private static final double[][] FIM = {{E5, 260}, {E5, 260}, {F5, 260}, {G5, 260}, {G5, 260}, {F5, 260}, {E5, 260},
            {D5, 260}, {C5, 260}, {C5, 260}, {D5, 260}, {E5, 260}, {E5, 390}, {D5, 130}, {D5, 520}};
    /** Melodias por nome (o teste gera os WAVs para ouvir). */
    static final Map<String, double[][]> MELODIAS = Map.of("enviada", ENVIADA, "chamar", CHAMAR, "login", LOGIN,
            "pulada", PULADA, "fim", FIM);

    private final Map<String, Path> cache = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor fila = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "searchjob-aviso");
                t.setDaemon(true);
                return t;
            });
    private volatile Process tocando;
    /** Muda a cada {@link #silenciar()}: som pedido antes dele não toca, mesmo que já tenha saído da fila. */
    private final AtomicInteger geracao = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicLong ultimaPulada = new java.util.concurrent.atomic.AtomicLong();

    public void chamarUsuario() {
        tocar("chamar", CHAMAR);
    }

    public void enviada() {
        tocar("enviada", ENVIADA);
    }

    /** Login ou CAPTCHA pendente: repetido enquanto espera. */
    public void login() {
        tocar("login", LOGIN);
    }

    /** Fim da sessão. */
    public void fim() {
        tocar("fim", FIM);
    }

    /** Para o som que está tocando e descarta os da fila (ex.: você entrou, o chamado acabou). */
    public void silenciar() {
        geracao.incrementAndGet();
        fila.getQueue().clear();
        Process p = tocando;
        if (p != null) p.destroy();
    }

    public void pulada() {
        long agora = System.currentTimeMillis();
        long antes = ultimaPulada.get();
        if (agora - antes < INTERVALO_PULADA_MS || !ultimaPulada.compareAndSet(antes, agora)) return;
        tocar("pulada", PULADA);
    }

    private void tocar(String nome, double[][] melodia) {
        Path som = cache.computeIfAbsent(nome, n -> sintetizar(n, melodia));
        if (som != null) tocarArquivo(som.toString());
    }

    /**
     * Onda triangular (suave), com ataque curto e queda suave em cada nota, sem estalo entre elas.
     * Null se não der para gravar o WAV (a tela também sinaliza).
     */
    static Path sintetizar(String nome, double[][] melodia) {
        try {
            int total = 0;
            for (double[] n : melodia) total += (int) (TAXA * n[1] / 1000);
            ByteBuffer pcm = ByteBuffer.allocate(total * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (double[] n : melodia) {
                int amostras = (int) (TAXA * n[1] / 1000);
                int ataque = Math.min(amostras / 4, TAXA * 4 / 1000);
                for (int i = 0; i < amostras; i++) {
                    double valor = 0;
                    if (n[0] > 0) {
                        double fase = (i * n[0] / TAXA) % 1.0;
                        double queda = Math.pow(1 - i / (double) amostras, 0.6);
                        double entrada = ataque == 0 ? 1 : Math.min(1, i / (double) ataque);
                        double onda = 1 - 4 * Math.abs(fase - 0.5); // triangular
                        valor = onda * queda * entrada * 0.38;
                    }
                    pcm.putShort((short) (valor * Short.MAX_VALUE));
                }
            }
            Path arquivo = Files.createTempFile("searchjob-" + nome, ".wav");
            arquivo.toFile().deleteOnExit();
            AudioFormat formato = new AudioFormat(TAXA, 16, 1, true, false);
            try (AudioInputStream in = new AudioInputStream(new ByteArrayInputStream(pcm.array()), formato, total)) {
                AudioSystem.write(in, AudioFileFormat.Type.WAVE, arquivo.toFile());
            }
            return arquivo;
        } catch (Exception ignorado) {
            return null;
        }
    }

    private void tocarArquivo(String arquivo) {
        int pedido = geracao.get();
        fila.execute(() -> {
            if (pedido != geracao.get()) return; // silenciado depois de pedir: não toca
            try {
                Process p = new ProcessBuilder("paplay", "--volume=" + VOLUME, arquivo).redirectErrorStream(true).start();
                tocando = p;
                // silenciar() entre o start() e a linha acima não viu o processo: confere de novo
                if (pedido != geracao.get()) p.destroy();
                p.getInputStream().transferTo(OutputStream.nullOutputStream());
                if (!p.waitFor(15, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception ignorado) {
                // sem áudio disponível: a tela também sinaliza a pendência
            } finally {
                tocando = null;
            }
            // silêncio antes do próximo da fila (silenciar() limpa a fila, então não atrasa nada depois dele)
            try {
                Thread.sleep(INTERVALO_ENTRE_SONS_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }
}
