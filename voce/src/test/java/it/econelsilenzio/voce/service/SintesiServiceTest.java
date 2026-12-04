package it.econelsilenzio.voce.service;

import com.sun.net.httpserver.HttpServer;
import it.econelsilenzio.voce.config.ChatterboxProperties;
import it.econelsilenzio.voce.config.VoceProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Test di SintesiService con un SERVER FINTO, avviato dentro il test, che fa sia Piper sia Chatterbox:
 *   /synthesize  → "Piper" (Riccardo)
 *   /chatterbox  → "Chatterbox" (la voce clonata)
 * Niente Docker, niente GPU: decidiamo noi cosa rispondono (e quando).
 *
 * Come si lanciano (dalla cartella voce):
 *   .\mvnw test -Dtest=SintesiServiceTest      solo questi test
 *   .\mvnw test                                tutti i test di voce
 * I test con ffmpeg vengono SALTATI se ffmpeg non e' installato.
 */
class SintesiServiceTest {

    private static final byte[] ERRORE_INTERNO = "errore interno".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path cartella;                              // la cartella degli mp3, cancellata a fine test

    private HttpServer serverFinto;
    private ExecutorService esecutore;          // il server finto risponde a piu' richieste INSIEME
    private String urlPiper;
    private String urlChatterbox;

    // Cosa ha ricevuto "Piper"
    private final AtomicInteger chiamate = new AtomicInteger();
    private volatile String corpoRicevuto;
    private volatile String tipoRicevuto;

    // Cosa risponde "Piper" (ogni test puo' cambiarlo)
    private volatile int statoRisposta = 200;
    private volatile byte[] rispostaPiper;

    // "Chatterbox": cosa riceve e cosa risponde
    private final AtomicInteger chiamateChatterbox = new AtomicInteger();
    private volatile String corpoChatterbox;
    private volatile int statoChatterbox = 200;
    private byte[] wavChatterbox;

    // Per i test con due richieste insieme
    private final CountDownLatch arrivataAPiper = new CountDownLatch(1);   // "Piper ha ricevuto la prima richiesta"
    private volatile CountDownLatch cancello;                              // se non e' null, Piper aspetta il "via"
    private volatile CountDownLatch cancelloChatterbox;                    // idem per Chatterbox

    @BeforeEach
    void avviaServerFinto() throws Exception {
        rispostaPiper = wavFinto();
        wavChatterbox = wavFinto();

        // Porta 0 = una porta libera qualsiasi, scelta dal sistema
        serverFinto = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        serverFinto.createContext("/synthesize", scambio -> {
            chiamate.incrementAndGet();
            corpoRicevuto = new String(scambio.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            tipoRicevuto = scambio.getRequestHeaders().getFirst("Content-Type");

            // "Piper sta lavorando" finche' il test non apre il cancello
            arrivataAPiper.countDown();
            aspettaIlVia(cancello);

            byte[] risposta = rispostaPiper;
            // -1 = risposta senza corpo
            scambio.sendResponseHeaders(statoRisposta, risposta.length == 0 ? -1 : risposta.length);
            if (risposta.length > 0) {
                try (OutputStream out = scambio.getResponseBody()) {
                    out.write(risposta);
                }
            }
            scambio.close();
        });

        serverFinto.createContext("/chatterbox", scambio -> {
            chiamateChatterbox.incrementAndGet();
            corpoChatterbox = new String(scambio.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

            // "Chatterbox sta lavorando" (o la richiesta e' in fila) finche' il test non apre il cancello
            aspettaIlVia(cancelloChatterbox);

            // 200 → un .wav; altrimenti il JSON d'errore del nostro server.py (es. il caso "3.")
            byte[] risposta = statoChatterbox == 200
                    ? wavChatterbox
                    : "{\"errore\":\"Chatterbox non e' riuscito a leggere la frase\"}"
                    .getBytes(StandardCharsets.UTF_8);
            scambio.sendResponseHeaders(statoChatterbox, risposta.length);
            try (OutputStream out = scambio.getResponseBody()) {
                out.write(risposta);
            }
            scambio.close();
        });

        // Senza, il server finto risponde a una richiesta alla volta: la seconda resterebbe ferma dietro la prima
        esecutore = Executors.newCachedThreadPool();
        serverFinto.setExecutor(esecutore);
        serverFinto.start();

        int porta = serverFinto.getAddress().getPort();
        urlPiper = "http://127.0.0.1:" + porta + "/synthesize";
        urlChatterbox = "http://127.0.0.1:" + porta + "/chatterbox";
    }

    @AfterEach
    void fermaServerFinto() {
        // se un test fallisce a meta', il server finto non resta appeso
        if (cancello != null) cancello.countDown();
        if (cancelloChatterbox != null) cancelloChatterbox.countDown();
        serverFinto.stop(0);
        esecutore.shutdownNow();
    }

    // ===== Solo Riccardo (Piper) =====

    @Test
    @DisplayName("cache: se l'mp3 della frase esiste gia', Piper non viene chiamato")
    void cache() throws IOException {
        SintesiService service = service(urlPiper);
        String testo = "Era una notte buia.";

        // Mettiamo noi l'mp3 nella cartella, con il nome che il service si aspetta
        Path giaPronto = cartella.resolve(service.nomeFile(testo) + ".mp3");
        Files.writeString(giaPronto, "audio gia' generato");

        Path risultato = service.sintetizza(testo);

        assertThat(risultato).isEqualTo(giaPronto);
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("Piper spento → SintesiException (diventa 503) e nessun file lasciato a meta'")
    void piperSpento() {
        // Porta 1: non c'e' nessuno in ascolto
        SintesiService service = service("http://127.0.0.1:1/synthesize");

        assertThatThrownBy(() -> service.sintetizza("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(cartella).isEmptyDirectory();   // i file temporanei sono stati cancellati
    }

    @Test
    @DisplayName("Piper risponde 500 → SintesiException e nessun file lasciato a meta'")
    void piperInErrore() {
        piperInErrore500();

        assertThatThrownBy(() -> service(urlPiper).sintetizza("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamate.get()).isEqualTo(1);
        assertThat(cartella).isEmptyDirectory();
    }

    @Test
    @DisplayName("Piper risponde senza audio → SintesiException")
    void piperAudioVuoto() {
        rispostaPiper = new byte[0];

        assertThatThrownBy(() -> service(urlPiper).sintetizza("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(cartella).isEmptyDirectory();
    }

    @Test
    @DisplayName("stessa frase chiesta due volte INSIEME e Piper in errore → Piper chiamato una volta, errore a tutti e due, poi la frase non resta bloccata")
    void dueRichiesteInsiemeUnErrore() throws Exception {
        piperInErrore500();
        cancello = new CountDownLatch(1);
        SintesiService service = service(urlPiper);
        String testo = "Il vento soffiava sul porto.";

        // 1. la prima richiesta arriva a Piper e resta li', "in preparazione"
        FutureTask<Path> prima = avvia(() -> service.sintetizza(testo));
        assertThat(arrivataAPiper.await(5, TimeUnit.SECONDS)).isTrue();

        // 2. la seconda chiede la stessa frase: deve mettersi ad aspettare la prima
        FutureTask<Path> seconda = new FutureTask<>(() -> service.sintetizza(testo));
        Thread lettore = new Thread(seconda);
        lettore.start();
        aspettaCheSiaInAttesa(lettore);

        // 3. Piper risponde (500)
        cancello.countDown();

        assertThatThrownBy(() -> prima.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(SintesiException.class);
        assertThatThrownBy(() -> seconda.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(SintesiException.class);
        assertThat(chiamate.get()).isEqualTo(1);           // il cuore del test: UNA sola chiamata
        assertThat(cartella).isEmptyDirectory();

        // 4. la frase non resta "in preparazione per sempre": una richiesta nuova riprova davvero
        assertThatThrownBy(() -> service.sintetizza(testo))
                .isInstanceOf(SintesiException.class);
        assertThat(chiamate.get()).isEqualTo(2);
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("stessa frase chiesta due volte INSIEME → Piper chiamato una volta, stesso mp3 per tutti e due")
    void dueRichiesteInsiemeUnSoloAudio() throws Exception {
        cancello = new CountDownLatch(1);
        SintesiService service = service(urlPiper);
        String testo = "Il vento soffiava sul porto.";

        FutureTask<Path> prima = avvia(() -> service.sintetizza(testo));
        assertThat(arrivataAPiper.await(5, TimeUnit.SECONDS)).isTrue();

        FutureTask<Path> seconda = new FutureTask<>(() -> service.sintetizza(testo));
        Thread lettore = new Thread(seconda);
        lettore.start();
        aspettaCheSiaInAttesa(lettore);

        cancello.countDown();

        Path mp3Prima = prima.get(10, TimeUnit.SECONDS);
        Path mp3Seconda = seconda.get(10, TimeUnit.SECONDS);

        assertThat(mp3Seconda).isEqualTo(mp3Prima);
        assertThat(mp3Prima).exists();
        assertThat(chiamate.get()).isEqualTo(1);
        try (var file = Files.list(cartella)) {
            assertThat(file).containsExactly(mp3Prima);    // un solo mp3, niente temporanei
        }
    }

    @Test
    @EnabledIf("ffmpegInstallato")   // senza ffmpeg (es. su GitHub Actions) il test viene SALTATO, non fallisce
    @DisplayName("frase nuova: a Piper arriva il JSON giusto (accenti e «» intatti), nasce l'mp3, la seconda volta usa la cache")
    void sintesiCompleta() throws IOException {
        SintesiService service = service(urlPiper);
        String testo = "«Più forte», disse il sig. Rossi.";

        Path mp3 = service.sintetizza(testo);

        // Il JSON mandato a Piper
        assertThat(tipoRicevuto).startsWith("application/json");
        assertThat(corpoRicevuto)
                .contains("\"text\":\"«Più forte», disse il sig. Rossi.\"")
                .contains("\"length_scale\":1.1")
                .contains("\"noise_scale\":0.5");

        // L'mp3 creato da ffmpeg
        assertThat(mp3).exists();
        assertThat(Files.size(mp3)).isPositive();
        assertThat(mp3.getFileName().toString()).endsWith(".mp3");

        // Seconda volta: stesso file, Piper non viene richiamato
        assertThat(service.sintetizza(testo)).isEqualTo(mp3);
        assertThat(chiamate.get()).isEqualTo(1);

        // Nella cartella resta solo l'mp3: niente .wav o file temporanei
        try (var file = Files.list(cartella)) {
            assertThat(file).containsExactly(mp3);
        }
    }

    // ===== Chatterbox (voce clonata) con Riccardo come riserva =====

    @Test
    @DisplayName("Chatterbox spento nei properties (attivo=false) → non viene MAI chiamato, legge Riccardo")
    void chatterboxSpentoNeiProperties() {
        piperInErrore500();                        // basta contare le chiamate, niente ffmpeg
        SintesiService service = new SintesiService(props(urlPiper),
                new ChatterboxProperties(false, urlChatterbox, "giuseppe", 1.0, 24000));

        assertThatThrownBy(() -> service.sintetizza("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamateChatterbox.get()).isZero();
        assertThat(chiamate.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("Chatterbox risponde 500 → si prova Riccardo (una chiamata ciascuno); il lettore chiede con precedenza")
    void chatterboxInErroreProvaRiccardo() {
        statoChatterbox = 500;
        piperInErrore500();                        // anche Riccardo in errore: alla fine 503 (voce del browser)

        assertThatThrownBy(() -> serviceConChatterbox(urlChatterbox).sintetizza("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamateChatterbox.get()).isEqualTo(1);
        assertThat(chiamate.get()).isEqualTo(1);
        assertThat(corpoChatterbox).contains("\"priorita\":\"lettore\"");
        assertThat(cartella).isEmptyDirectory();
    }

    @Test
    @DisplayName("Chatterbox non raggiungibile (server spento) → si prova Riccardo")
    void chatterboxNonRaggiungibileProvaRiccardo() {
        piperInErrore500();

        assertThatThrownBy(() -> serviceConChatterbox("http://127.0.0.1:1/chatterbox").sintetizza("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamate.get()).isEqualTo(1);
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("Chatterbox legge: Riccardo non viene chiamato, a Chatterbox arriva la voce, mp3 diverso da quello di Riccardo, poi cache")
    void chatterboxLegge() throws IOException {
        SintesiService service = serviceConChatterbox(urlChatterbox);
        String testo = "Era una notte buia.";

        Path mp3 = service.sintetizza(testo);

        assertThat(mp3).exists();
        assertThat(chiamateChatterbox.get()).isEqualTo(1);
        assertThat(chiamate.get()).isZero();
        assertThat(corpoChatterbox)
                .contains("\"text\":\"Era una notte buia.\"")
                .contains("\"voce\":\"giuseppe\"");

        // voce diversa = file diverso: Giuseppe e Riccardo non si mescolano nella cache
        assertThat(mp3).isNotEqualTo(cartella.resolve(service.nomeFile(testo) + ".mp3"));

        // seconda volta: cache, Chatterbox non viene richiamato
        assertThat(service.sintetizza(testo)).isEqualTo(mp3);
        assertThat(chiamateChatterbox.get()).isEqualTo(1);
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("frase che Chatterbox non sa leggere (es. \"3.\") → la legge Riccardo, con l'mp3 di Riccardo")
    void fraseCheChatterboxNonSaLeggere() throws IOException {
        statoChatterbox = 500;
        SintesiService service = serviceConChatterbox(urlChatterbox);
        String testo = "3.";

        Path mp3 = service.sintetizza(testo);

        assertThat(mp3).isEqualTo(cartella.resolve(service.nomeFile(testo) + ".mp3"));   // il nome di Riccardo
        assertThat(mp3).exists();
        assertThat(chiamateChatterbox.get()).isEqualTo(1);
        assertThat(chiamate.get()).isEqualTo(1);
        try (var file = Files.list(cartella)) {
            assertThat(file).containsExactly(mp3);         // niente temporanei del tentativo fallito
        }
    }

    // ===== Le due corsie: lettore e anticipo (RabbitMQ) =====

    @Test
    @DisplayName("anticipo e Chatterbox non disponibile (es. 503: GPU occupata dal lettore) → si salta, Riccardo NON viene chiamato")
    void anticipoChatterboxInErroreNonUsaRiccardo() {
        statoChatterbox = 503;

        assertThatThrownBy(() -> serviceConChatterbox(urlChatterbox).sintetizzaInAnticipo("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamateChatterbox.get()).isEqualTo(1);
        assertThat(chiamate.get()).isZero();                       // niente Riccardo per un anticipo
        assertThat(corpoChatterbox).contains("\"priorita\":\"anticipo\"");
        assertThat(cartella).isEmptyDirectory();
    }

    @Test
    @DisplayName("anticipo con Chatterbox spento nei properties → lo prepara Riccardo, come prima")
    void anticipoConChatterboxSpentoUsaRiccardo() {
        piperInErrore500();
        SintesiService service = new SintesiService(props(urlPiper),
                new ChatterboxProperties(false, urlChatterbox, "giuseppe", 1.0, 24000));

        assertThatThrownBy(() -> service.sintetizzaInAnticipo("Ciao."))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamateChatterbox.get()).isZero();
        assertThat(chiamate.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("anticipo senza voce (messaggio vecchio) → la voce dei properties, con bassa precedenza")
    void anticipoSenzaVoceUsaQuellaDeiProperties() {
        statoChatterbox = 503;

        assertThatThrownBy(() -> serviceConChatterbox(urlChatterbox).sintetizzaInAnticipo("Ciao.", null))
                .isInstanceOf(SintesiException.class);

        assertThat(corpoChatterbox)
                .contains("\"voce\":\"giuseppe\"")
                .contains("\"priorita\":\"anticipo\"");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("anticipo con la voce scelta (stella) → arriva a Chatterbox al posto di quella dei properties, Riccardo NON viene chiamato")
    void anticipoConVoceScelta() {
        statoChatterbox = 503;

        assertThatThrownBy(() -> serviceConChatterbox(urlChatterbox).sintetizzaInAnticipo("Ciao.", "stella"))
                .isInstanceOf(SintesiException.class);

        assertThat(corpoChatterbox)
                .contains("\"voce\":\"stella\"")
                .contains("\"priorita\":\"anticipo\"")
                .doesNotContain("giuseppe");
        assertThat(chiamateChatterbox.get()).isEqualTo(1);
        assertThat(chiamate.get()).isZero();                       // niente Riccardo come riserva per un anticipo
    }

    @Test
    @DisplayName("anticipo con \"riccardo\" → lo prepara Piper, Chatterbox non viene chiamato")
    void anticipoConRiccardoUsaPiper() {
        piperInErrore500();                        // basta contare le chiamate, niente ffmpeg

        assertThatThrownBy(() -> serviceConChatterbox(urlChatterbox).sintetizzaInAnticipo("Ciao.", "riccardo"))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamateChatterbox.get()).isZero();
        assertThat(chiamate.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("il lettore NON aspetta un anticipo della stessa frase: chiede lui a Chatterbox (che gli da' la precedenza)")
    void lettoreNonAspettaUnAnticipo() throws Exception {
        statoChatterbox = 500;
        piperInErrore500();
        cancelloChatterbox = new CountDownLatch(1);
        SintesiService service = serviceConChatterbox(urlChatterbox);
        String testo = "Il vento soffiava sul porto.";

        // 1. l'anticipo (RabbitMQ) arriva a Chatterbox e resta li' (es. fermo per la cortesia)
        FutureTask<Path> anticipo = avvia(() -> service.sintetizzaInAnticipo(testo));
        aspettaChiamateChatterbox(1);

        // 2. il lettore chiede la stessa frase: deve andare LUI da Chatterbox, non aspettare l'anticipo
        FutureTask<Path> lettore = avvia(() -> service.sintetizza(testo));
        aspettaChiamateChatterbox(2);
        assertThat(chiamateChatterbox.get()).isEqualTo(2);

        // 3. Chatterbox risponde (500): l'anticipo si arrende, il lettore prova Riccardo
        cancelloChatterbox.countDown();

        assertThatThrownBy(() -> anticipo.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(SintesiException.class);
        assertThatThrownBy(() -> lettore.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(SintesiException.class);
        assertThat(chiamate.get()).isEqualTo(1);                   // Riccardo solo per il lettore
    }

    @Test
    @DisplayName("un anticipo della stessa frase che il lettore sta gia' preparando → aspetta il lettore, niente seconda chiamata")
    void anticipoAspettaIlLettore() throws Exception {
        statoChatterbox = 500;
        piperInErrore500();
        cancelloChatterbox = new CountDownLatch(1);
        SintesiService service = serviceConChatterbox(urlChatterbox);
        String testo = "Il vento soffiava sul porto.";

        // 1. il lettore arriva a Chatterbox e resta li'
        FutureTask<Path> lettore = avvia(() -> service.sintetizza(testo));
        aspettaChiamateChatterbox(1);

        // 2. l'anticipo chiede la stessa frase: deve aspettare il lettore
        FutureTask<Path> anticipo = new FutureTask<>(() -> service.sintetizzaInAnticipo(testo));
        Thread preparazione = new Thread(anticipo);
        preparazione.start();
        aspettaCheSiaInAttesa(preparazione);
        assertThat(chiamateChatterbox.get()).isEqualTo(1);

        // 3. Chatterbox risponde (500)
        cancelloChatterbox.countDown();

        assertThatThrownBy(() -> lettore.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(SintesiException.class);
        assertThatThrownBy(() -> anticipo.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(SintesiException.class);
        assertThat(chiamateChatterbox.get()).isEqualTo(1);         // il cuore del test: UNA sola chiamata
        assertThat(chiamate.get()).isEqualTo(1);                   // Riccardo solo per il lettore
    }

    // ===== Metodi di supporto =====

    // Le stesse impostazioni di application.properties, ma con il Piper che diciamo noi
    private VoceProperties props(String url) {
        return new VoceProperties(
                new VoceProperties.Piper(url, 1.1, 0.5),
                new VoceProperties.Ffmpeg("ffmpeg", 0.92, 16000),
                new VoceProperties.Audio(cartella.toString(), 7, 500)   // giorni e MB della pulizia
        );
    }

    // Solo Riccardo (il costruttore di prima: Chatterbox spento)
    private SintesiService service(String url) {
        return new SintesiService(props(url));
    }

    // Chatterbox attivo con la voce "giuseppe", Riccardo come riserva
    private SintesiService serviceConChatterbox(String url) {
        return new SintesiService(props(urlPiper),
                new ChatterboxProperties(true, url, "giuseppe", 1.0, 24000));
    }

    // "Piper" risponde 500: per i test che contano solo le chiamate (niente ffmpeg)
    private void piperInErrore500() {
        statoRisposta = 500;
        rispostaPiper = ERRORE_INTERNO;
    }

    // Il server finto aspetta che il test apra il cancello (se c'e')
    private static void aspettaIlVia(CountDownLatch c) {
        if (c == null) return;
        try {
            c.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // Esegue il lavoro in un altro thread (come una richiesta che arriva in parallelo)
    private static FutureTask<Path> avvia(Callable<Path> lavoro) {
        FutureTask<Path> compito = new FutureTask<>(lavoro);
        new Thread(compito).start();
        return compito;
    }

    // Aspetta (max 2 s) che "Chatterbox" abbia ricevuto almeno quante richieste
    private void aspettaChiamateChatterbox(int quante) throws InterruptedException {
        long fine = System.currentTimeMillis() + 2000;
        while (chiamateChatterbox.get() < quante && System.currentTimeMillis() < fine) {
            Thread.sleep(10);
        }
    }

    // Aspetta (max 2 s) che il thread sia fermo ad aspettare la frase dell'altro (CompletableFuture.get con timeout).
    // Senza il single-flight non succede mai: il thread chiama il motore invece di aspettare, e il test diventa rosso.
    private static void aspettaCheSiaInAttesa(Thread thread) throws InterruptedException {
        long fine = System.currentTimeMillis() + 2000;
        while (thread.getState() != Thread.State.TIMED_WAITING && System.currentTimeMillis() < fine) {
            Thread.sleep(10);
        }
    }

    // Un .wav vero: 0,1 secondi di silenzio, mono, 16000 Hz (come la voce di Riccardo)
    private static byte[] wavFinto() throws IOException {
        AudioFormat formato = new AudioFormat(16000, 16, 1, true, false);
        byte[] silenzio = new byte[16000 * 2 / 10];            // 2 byte per campione, 1/10 di secondo
        AudioInputStream audio = new AudioInputStream(
                new ByteArrayInputStream(silenzio), formato, silenzio.length / 2);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        AudioSystem.write(audio, AudioFileFormat.Type.WAVE, out);
        return out.toByteArray();
    }

    // Usato da @EnabledIf: true se il comando "ffmpeg" esiste su questo computer
    static boolean ffmpegInstallato() {
        try {
            Process p = new ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    @Test
    @DisplayName("il lettore sceglie \"riccardo\" → solo Piper, Chatterbox non viene chiamato")
    void voceRiccardoNonChiamaChatterbox() {
        piperInErrore500();                        // basta contare le chiamate, niente ffmpeg

        assertThatThrownBy(() -> serviceConChatterbox(urlChatterbox).sintetizza("Ciao.", "riccardo"))
                .isInstanceOf(SintesiException.class);

        assertThat(chiamateChatterbox.get()).isZero();
        assertThat(chiamate.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("il lettore sceglie un'altra voce → arriva a Chatterbox al posto di quella dei properties")
    void voceSceltaArrivaAChatterbox() {
        statoChatterbox = 500;
        piperInErrore500();

        assertThatThrownBy(() -> serviceConChatterbox(urlChatterbox).sintetizza("Ciao.", "stella"))
                .isInstanceOf(SintesiException.class);

        assertThat(corpoChatterbox)
                .contains("\"voce\":\"stella\"")
                .doesNotContain("giuseppe");
        assertThat(chiamate.get()).isEqualTo(1);   // voce non disponibile → Riccardo come riserva
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("stessa frase con due voci diverse → due mp3 diversi (Giuseppe e Stella non si mescolano)")
    void vociDiverseMp3Diversi() throws IOException {
        SintesiService service = serviceConChatterbox(urlChatterbox);

        Path giuseppe = service.sintetizza("Era una notte buia.", "giuseppe");
        Path stella = service.sintetizza("Era una notte buia.", "stella");

        assertThat(stella).isNotEqualTo(giuseppe);
        assertThat(chiamateChatterbox.get()).isEqualTo(2);
        assertThat(service.sintetizza("Era una notte buia.", null)).isEqualTo(giuseppe);   // senza voce = giuseppe
        assertThat(chiamateChatterbox.get()).isEqualTo(2);                              // ...ed e' gia' in cache
    }
}