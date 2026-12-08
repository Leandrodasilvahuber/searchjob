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
 * Avisos sonoros: vinhetas curtas de interface, sintetizadas com timbre de instrumento (parciais com decaimento
 * próprio, notas que soam por cima umas das outras e um eco leve) e gravadas uma vez num WAV temporário. Cada uma
 * tem o formato do que avisa:
 * <ul>
 *   <li>enviada: marimba subindo dó-mi-sol-dó, "deu certo";</li>
 *   <li>chamar você: campainha de sino, "ding-dong";</li>
 *   <li>login/CAPTCHA: duas batidas que sobem, como uma pergunta, repetidas enquanto espera;</li>
 *   <li>pulada: duas notas curtas descendo, baixinho (com intervalo mínimo, para rajadas não virarem barulho);</li>
 *   <li>fim da sessão: arpejo de piano elétrico que pousa num acorde, "concluído".</li>
 * </ul>
 * Os sons tocam em fila, um por vez, com no mínimo {@link #INTERVALO_ENTRE_SONS_MS} de silêncio entre um e outro.
 */
@Component
public class Aviso {
    private static final long INTERVALO_PULADA_MS = 8000;
    /** Silêncio mínimo entre dois avisos seguidos, para um não emendar no outro. */
    static final long INTERVALO_ENTRE_SONS_MS = 2000;
    private static final int VOLUME = 65536; // 100%: a síntese já sai na altura certa
    private static final int TAXA = 44100;
    /** Quanto uma nota soa no máximo, antes do eco. */
    private static final double SOA_MAX_S = 2.2;

    // frequências (Hz)
    private static final double C4 = 261.63;
    private static final double E4 = 329.63;
    private static final double G4 = 392.00;
    private static final double A4 = 440.00;
    private static final double C5 = 523.25;
    private static final double E5 = 659.25;
    private static final double G5 = 783.99;
    private static final double C6 = 1046.50;

    /** Timbre: parciais (múltiplos da frequência), a força de cada uma e quão rápido cada uma some (1/s). */
    record Timbre(double[] parciais, double[] forca, double[] queda) {}

    /** Sino: parciais inarmônicas, longas. */
    static final Timbre SINO = new Timbre(new double[] {1, 2.0, 2.76, 5.4}, new double[] {1, .35, .22, .08},
            new double[] {2.2, 3.5, 5, 9});
    /** Marimba: fundamental redonda e um toque de madeira que some logo. */
    static final Timbre MARIMBA = new Timbre(new double[] {1, 4.0, 9.2}, new double[] {1, .22, .05},
            new double[] {4.5, 14, 30});
    /** Piano elétrico: harmônicos suaves. */
    static final Timbre PIANO = new Timbre(new double[] {1, 2, 3, 4}, new double[] {1, .38, .14, .06},
            new double[] {2.6, 4, 6, 8});
    /** Dedilhado abafado: curto e discreto. */
    static final Timbre ABAFADO = new Timbre(new double[] {1, 2, 3}, new double[] {1, .2, .05},
            new double[] {11, 18, 28});

    /** Vinheta: timbre, pico de volume (0..1) e notas {início em ms, frequência, força}. */
    record Som(Timbre timbre, double pico, double[][] notas) {}

    /** Candidatura enviada: sobe e abre num acorde. */
    private static final Som ENVIADA = new Som(MARIMBA, 0.62, new double[][] {
            {0, C5, .8}, {85, E5, .85}, {170, G5, .9}, {290, C6, 1}, {290, G5, .45}});
    /** Preciso de você: campainha. */
    private static final Som CHAMAR = new Som(SINO, 0.55, new double[][] {{0, E5, 1}, {430, C5, 1}});
    /** Login/CAPTCHA: duas batidas que sobem, como uma pergunta. Repete enquanto espera, então é curta e macia. */
    private static final Som LOGIN = new Som(PIANO, 0.5, new double[][] {
            {0, A4, .75}, {140, E5, 1}, {620, A4, .7}, {760, E5, .9}});
    /** Vaga pulada: desce, baixinho. */
    private static final Som PULADA = new Som(ABAFADO, 0.28, new double[][] {{0, A4, 1}, {110, E4, .9}});
    /** Fim da sessão: arpejo que pousa num acorde de dó maior. */
    private static final Som FIM = new Som(PIANO, 0.55, new double[][] {
            {0, C4, .7}, {110, G4, .7}, {220, C5, .8}, {330, E5, .9}, {450, G5, 1}, {450, C5, .35}, {450, E5, .35}});

    /** Vinhetas por nome (o teste gera os WAVs para ouvir). */
    static final Map<String, Som> MELODIAS = Map.of("enviada", ENVIADA, "chamar", CHAMAR, "login", LOGIN,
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

    private void tocar(String nome, Som melodia) {
        Path som = cache.computeIfAbsent(nome, n -> sintetizar(n, melodia));
        if (som != null) tocarArquivo(som.toString());
    }

    /**
     * Soma as notas (cada parcial com o seu decaimento, ataque de 4 ms para não estalar), deixa umas soarem por cima
     * das outras, passa por um eco curto e normaliza para o pico da vinheta. Null se não der para gravar o WAV
     * (a tela também sinaliza).
     */
    static Path sintetizar(String nome, Som som) {
        try {
            double fimMs = 0;
            for (double[] n : som.notas()) fimMs = Math.max(fimMs, n[0]);
            int total = (int) (TAXA * (fimMs / 1000 + SOA_MAX_S + 0.35));
            double[] mix = new double[total];
            Timbre t = som.timbre();
            int ataque = TAXA * 4 / 1000;
            int soa = (int) (TAXA * SOA_MAX_S);
            int saida = TAXA * 250 / 1000; // últimos 250 ms da nota: some até zero
            for (double[] n : som.notas()) {
                int inicio = (int) (TAXA * n[0] / 1000);
                for (int i = 0; i < soa && inicio + i < total; i++) {
                    double seg = i / (double) TAXA;
                    double v = 0;
                    for (int p = 0; p < t.parciais().length; p++) {
                        double f = n[1] * t.parciais()[p];
                        if (f >= TAXA / 2.0) continue;
                        v += t.forca()[p] * Math.exp(-t.queda()[p] * seg) * Math.sin(2 * Math.PI * f * seg);
                    }
                    double env = Math.min(1, i / (double) ataque) * Math.min(1, (soa - i) / (double) saida);
                    mix[inicio + i] += v * env * n[2];
                }
            }
            // eco curto: três atrasos com realimentação baixa, dá corpo sem embolar
            int[] atrasos = {TAXA * 37 / 1000, TAXA * 53 / 1000, TAXA * 79 / 1000};
            double[] eco = new double[total];
            for (int i = 0; i < total; i++) {
                double e = 0;
                for (int a : atrasos) if (i >= a) e += (mix[i - a] + eco[i - a]) * 0.22;
                eco[i] = e / atrasos.length;
            }
            double maior = 1e-9;
            for (int i = 0; i < total; i++) {
                mix[i] += eco[i] * 0.9;
                maior = Math.max(maior, Math.abs(mix[i]));
            }
            // corta o silêncio do fim (os sons tocam em fila: cauda muda só atrasaria o próximo)
            int ultimo = total - 1;
            while (ultimo > 0 && Math.abs(mix[ultimo]) < maior * 0.003) ultimo--;
            total = Math.min(total, ultimo + 1 + TAXA / 20);
            ByteBuffer pcm = ByteBuffer.allocate(total * 2).order(ByteOrder.LITTLE_ENDIAN);
            double ganho = som.pico() / maior;
            int fade = TAXA / 20;
            for (int i = 0; i < total; i++) {
                double fimSuave = Math.min(1, (total - i) / (double) fade);
                pcm.putShort((short) Math.round(mix[i] * ganho * fimSuave * Short.MAX_VALUE));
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
