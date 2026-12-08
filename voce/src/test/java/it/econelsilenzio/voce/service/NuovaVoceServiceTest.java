package it.econelsilenzio.voce.service;

import com.sun.net.httpserver.HttpServer;
import it.econelsilenzio.voce.config.ChatterboxProperties;
import it.econelsilenzio.voce.config.VoceProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/*
 * Test di NuovaVoceService (POST /api/voce/voci) con un CHATTERBOX FINTO (HttpServer di Java) su /voci.
 * Niente GPU, niente Python: decidiamo noi cosa risponde, e guardiamo cosa gli arriva.
 * I test che passano da ffmpeg vengono SALTATI se ffmpeg non e' installato.
 *
 * Avvio (dalla cartella voce):
 *   .\mvnw test -Dtest=NuovaVoceServiceTest     solo questa classe
 *   .\mvnw test                                 tutti i test di voce
 */
class NuovaVoceServiceTest {

    private HttpServer chatterboxFinto;
    private String urlSintesi;                 // come in application.properties: .../synthesize

    // cosa risponde il finto
    private volatile int stato = 201;
    private volatile String tipoRisposta = "application/json";
    private volatile String risposta = """
            {"nome":"maria-rossi","titolo":"Maria Rossì"}""";

    // cosa gli e' arrivato
    private final AtomicInteger chiamate = new AtomicInteger();
    private volatile String metodo;            // POST, DELETE
    private volatile String percorso;          // /voci, /voci/maria-rossi
    private volatile String tipoRichiesta;
    private volatile byte[] corpoRichiesta;

    @BeforeEach
    void avviaChatterboxFinto() throws Exception {
        chatterboxFinto = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        chatterboxFinto.createContext("/voci", scambio -> {
            chiamate.incrementAndGet();
            metodo = scambio.getRequestMethod();
            percorso = scambio.getRequestURI().getPath();
            tipoRichiesta = scambio.getRequestHeaders().getFirst("Content-Type");
            try (InputStream in = scambio.getRequestBody()) {
                corpoRichiesta = in.readAllBytes();
            }
            byte[] corpo = risposta.getBytes(StandardCharsets.UTF_8);
            scambio.getResponseHeaders().add("Content-Type", tipoRisposta);
            if (stato == 204) {
                scambio.sendResponseHeaders(204, -1);           // 204: niente corpo
            } else {
                scambio.sendResponseHeaders(stato, corpo.length);
                try (OutputStream out = scambio.getResponseBody()) {
                    out.write(corpo);
                }
            }
            scambio.close();
        });
        chatterboxFinto.start();
        urlSintesi = "http://127.0.0.1:" + chatterboxFinto.getAddress().getPort() + "/synthesize";
    }

    @AfterEach
    void fermaChatterboxFinto() {
        chatterboxFinto.stop(0);
    }

    // --- controlli prima di ffmpeg e di Chatterbox (non serve ffmpeg) ---

    @Test
    @DisplayName("Chatterbox spento nei properties → 503, e Chatterbox non viene chiamato")
    void chatterboxSpentoNeiProperties() {
        NuovaVoceService service = service(false, urlSintesi, "ffmpeg");

        assertErrore(() -> service.aggiungi("Maria Rossì", wav("voce.wav")),
                HttpStatus.SERVICE_UNAVAILABLE, "Chatterbox");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("nome mancante o di soli spazi → 400 \"Manca il nome della voce\"")
    void nomeMancante() {
        NuovaVoceService service = service(true, urlSintesi, "ffmpeg");

        assertErrore(() -> service.aggiungi(null, wav("voce.wav")), HttpStatus.BAD_REQUEST, "Manca il nome");
        assertErrore(() -> service.aggiungi("   ", wav("voce.wav")), HttpStatus.BAD_REQUEST, "Manca il nome");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("nome di 41 caratteri → 400; 40 caratteri sono ancora ammessi (fino a ffmpeg)")
    void nomeTroppoLungo() {
        NuovaVoceService service = service(true, urlSintesi, "ffmpeg-che-non-esiste");

        assertErrore(() -> service.aggiungi("a".repeat(41), wav("voce.wav")), HttpStatus.BAD_REQUEST, "40");
        // 40 caratteri passano i controlli: si fermano dopo, perche' "ffmpeg" non esiste (503)
        assertErrore(() -> service.aggiungi("a".repeat(40), wav("voce.wav")), HttpStatus.SERVICE_UNAVAILABLE, "conversione");
    }

    @Test
    @DisplayName("registrazione mancante o vuota → 400 \"Manca la registrazione\"")
    void registrazioneMancante() {
        NuovaVoceService service = service(true, urlSintesi, "ffmpeg");
        MockMultipartFile vuota = new MockMultipartFile("registrazione", "voce.webm", "audio/webm", new byte[0]);

        assertErrore(() -> service.aggiungi("Maria", null), HttpStatus.BAD_REQUEST, "Manca la registrazione");
        assertErrore(() -> service.aggiungi("Maria", vuota), HttpStatus.BAD_REQUEST, "Manca la registrazione");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("registrazione di 15 MB + 1 byte → 413")
    void registrazioneTroppoGrande() {
        NuovaVoceService service = service(true, urlSintesi, "ffmpeg");
        MockMultipartFile grande = new MockMultipartFile("registrazione", "voce.webm", "audio/webm",
                new byte[(int) NuovaVoceService.MAX_BYTES + 1]);

        assertErrore(() -> service.aggiungi("Maria", grande), HttpStatus.CONTENT_TOO_LARGE, "troppo grande");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("ffmpeg non installato → 503 (colpa del server, non di chi registra)")
    void ffmpegMancante() {
        NuovaVoceService service = service(true, urlSintesi, "ffmpeg-che-non-esiste");

        assertErrore(() -> service.aggiungi("Maria", wav("voce.wav")), HttpStatus.SERVICE_UNAVAILABLE, "conversione");
        assertThat(chiamate.get()).isZero();
    }

    // --- con ffmpeg ---

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("tutto bene → Chatterbox riceve nome (con l'accento) e campione.wav mono 24000 Hz; risponde id e titolo; niente file temporanei lasciati")
    void voceAggiunta() throws Exception {
        long cartellePrima = cartelleTemporanee();

        NuovaVoceService.VoceAggiunta aggiunta =
                service(true, urlSintesi, "ffmpeg").aggiungi("  Maria Rossì  ", wav("voce.wav"));

        assertThat(aggiunta).isEqualTo(new NuovaVoceService.VoceAggiunta("maria-rossi", "Maria Rossì"));
        assertThat(chiamate.get()).isEqualTo(1);
        assertThat(tipoRichiesta).startsWith("multipart/form-data");

        String corpo = new String(corpoRichiesta, StandardCharsets.UTF_8);
        assertThat(corpo).contains("name=\"nome\"", "Maria Rossì");          // spazi tolti, accento intatto
        assertThat(corpo).doesNotContain("  Maria Rossì  ");
        assertThat(corpo).contains("name=\"campione\"", "filename=\"campione.wav\"");

        // il wav fatto da ffmpeg: RIFF/WAVE, 1 canale, 24000 Hz (l'originale era 16000 Hz)
        int riff = indice(corpoRichiesta, "RIFF".getBytes(StandardCharsets.US_ASCII));
        assertThat(riff).isNotNegative();
        ByteBuffer intestazione = ByteBuffer.wrap(corpoRichiesta, riff, 44).order(ByteOrder.LITTLE_ENDIAN);
        assertThat(intestazione.getShort(riff + 22)).isEqualTo((short) 1);    // canali
        assertThat(intestazione.getInt(riff + 24)).isEqualTo(24000);         // frequenza

        assertThat(cartelleTemporanee()).isEqualTo(cartellePrima);
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("file che non e' audio → 400 da ffmpeg, e Chatterbox non viene chiamato")
    void fileNonAudio() {
        MockMultipartFile testo = new MockMultipartFile("registrazione", "voce.webm", "audio/webm",
                "questo non e' audio".getBytes(StandardCharsets.UTF_8));

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").aggiungi("Maria", testo),
                HttpStatus.BAD_REQUEST, "non è un file audio valido");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("Chatterbox 409 → 409 con il messaggio di Chatterbox")
    void nomeGiaUsato() {
        stato = 409;
        risposta = """
                {"errore":"Esiste gia' una voce con questo nome: maria-rossi"}""";

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").aggiungi("Maria Rossì", wav("voce.wav")),
                HttpStatus.CONFLICT, "Esiste gia' una voce con questo nome: maria-rossi");
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("Chatterbox 400 (durata fuori da 5-60 s) → 400 con il messaggio di Chatterbox")
    void durataNonValida() {
        stato = 400;
        risposta = """
                {"errore":"Il campione deve durare tra 5 e 60 secondi"}""";

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").aggiungi("Maria", wav("voce.wav")),
                HttpStatus.BAD_REQUEST, "Il campione deve durare tra 5 e 60 secondi");
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("Chatterbox 413 con una pagina HTML (Flask) → 413 con un messaggio nostro")
    void troppoGrandePerChatterbox() {
        stato = 413;
        tipoRisposta = "text/html";
        risposta = "<!doctype html><title>413 Request Entity Too Large</title>";

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").aggiungi("Maria", wav("voce.wav")),
                HttpStatus.CONTENT_TOO_LARGE, "Chatterbox ha rifiutato la registrazione");
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("Chatterbox 500 (analisi fallita) → 503 generico: il dettaglio resta nel log")
    void analisiFallita() {
        stato = 500;
        risposta = """
                {"errore":"Chatterbox non e' riuscito ad analizzare la voce: RuntimeError"}""";

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").aggiungi("Maria", wav("voce.wav")),
                HttpStatus.SERVICE_UNAVAILABLE, "riprova più tardi");
    }

    @Test
    @EnabledIf("ffmpegInstallato")
    @DisplayName("Chatterbox acceso nei properties ma non in ascolto → 503")
    void chatterboxNonRisponde() {
        chatterboxFinto.stop(0);

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").aggiungi("Maria", wav("voce.wav")),
                HttpStatus.SERVICE_UNAVAILABLE, "non è disponibile");
    }

    // --- eliminare una voce (DELETE) ---

    @Test
    @DisplayName("elimina → DELETE /voci/<id> a Chatterbox, 204 = tutto bene")
    void voceEliminata() {
        stato = 204;

        service(true, urlSintesi, "ffmpeg").elimina("maria-rossi");

        assertThat(chiamate.get()).isEqualTo(1);
        assertThat(metodo).isEqualTo("DELETE");
        assertThat(percorso).isEqualTo("/voci/maria-rossi");
    }

    @Test
    @DisplayName("id non ammesso (maiuscole, ../, vuoto) → 400, e Chatterbox non viene chiamato")
    void eliminaIdNonAmmesso() {
        NuovaVoceService service = service(true, urlSintesi, "ffmpeg");

        assertErrore(() -> service.elimina("Maria"), HttpStatus.BAD_REQUEST, "non valido");
        assertErrore(() -> service.elimina("../campioni"), HttpStatus.BAD_REQUEST, "non valido");
        assertErrore(() -> service.elimina(""), HttpStatus.BAD_REQUEST, "non valido");
        assertErrore(() -> service.elimina(null), HttpStatus.BAD_REQUEST, "non valido");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("riccardo → 403 senza chiamare Chatterbox (e' Piper)")
    void eliminaRiccardo() {
        assertErrore(() -> service(true, urlSintesi, "ffmpeg").elimina("riccardo"), HttpStatus.FORBIDDEN, "Riccardo");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("Chatterbox 403 (la predefinita) → 403 con il suo messaggio")
    void eliminaPredefinita() {
        stato = 403;
        risposta = """
                {"errore":"La voce 'giuseppe' non si può eliminare: è quella predefinita"}""";

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").elimina("giuseppe"),
                HttpStatus.FORBIDDEN, "La voce 'giuseppe' non si può eliminare");
    }

    @Test
    @DisplayName("Chatterbox 404 → 404 con il suo messaggio")
    void eliminaInesistente() {
        stato = 404;
        risposta = """
                {"errore":"Voce non trovata: nessuna"}""";

        assertErrore(() -> service(true, urlSintesi, "ffmpeg").elimina("nessuna"),
                HttpStatus.NOT_FOUND, "Voce non trovata: nessuna");
    }

    @Test
    @DisplayName("Chatterbox 500, spento o disattivato → 503")
    void eliminaChatterboxNonDisponibile() {
        stato = 500;
        risposta = """
                {"errore":"Il campione della voce non si cancella: PermissionError"}""";
        assertErrore(() -> service(true, urlSintesi, "ffmpeg").elimina("maria-rossi"),
                HttpStatus.SERVICE_UNAVAILABLE, "riprova più tardi");

        assertErrore(() -> service(false, urlSintesi, "ffmpeg").elimina("maria-rossi"),
                HttpStatus.SERVICE_UNAVAILABLE, "non è attivo");

        chatterboxFinto.stop(0);
        assertErrore(() -> service(true, urlSintesi, "ffmpeg").elimina("maria-rossi"),
                HttpStatus.SERVICE_UNAVAILABLE, "non è disponibile");
        assertThat(chiamate.get()).isEqualTo(1);        // solo la prima: le altre non arrivano
    }

    // --- aiuti ---

    private NuovaVoceService service(boolean attivo, String url, String comandoFfmpeg) {
        ChatterboxProperties chatterbox = new ChatterboxProperties(attivo, url, "giuseppe", 1.0, 24000);
        VoceProperties props = new VoceProperties(
                new VoceProperties.Piper("http://127.0.0.1:1/synthesize", 1.1, 0.5),
                new VoceProperties.Ffmpeg(comandoFfmpeg, 0.92, 16000),
                new VoceProperties.Audio("audio", 7, 500));
        return new NuovaVoceService(chatterbox, props);
    }

    private static void assertErrore(Runnable chiamata, HttpStatus status, String nelMessaggio) {
        assertThatThrownBy(chiamata::run)
                .isInstanceOfSatisfying(NuovaVoceException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(status);
                    assertThat(e.getMessage()).contains(nelMessaggio);
                });
    }

    // Un vero .wav di 1 secondo (mono, 16000 Hz, 16 bit, un La a 440 Hz) costruito a mano:
    // diverso da quello che produce ffmpeg (24000 Hz), cosi' il test vede la conversione
    static MockMultipartFile wav(String nomeFile) {
        int frequenza = 16000;
        int campioni = frequenza;
        ByteBuffer b = ByteBuffer.allocate(44 + campioni * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + campioni * 2)
                .put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 1)                 // PCM, mono
                .putInt(frequenza).putInt(frequenza * 2)
                .putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(campioni * 2);
        for (int i = 0; i < campioni; i++) {
            b.putShort((short) (Math.sin(2 * Math.PI * 440 * i / frequenza) * 8000));
        }
        return new MockMultipartFile("registrazione", nomeFile, "audio/wav", b.array());
    }

    // Le cartelle temporanee di NuovaVoceService rimaste nella cartella dei file temporanei
    private static long cartelleTemporanee() throws IOException {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        try (Stream<Path> elenco = Files.list(tmp)) {
            return elenco.filter(p -> p.getFileName().toString().startsWith("eco-voce-nuova-")).count();
        }
    }

    private static int indice(byte[] dove, byte[] cosa) {
        outer:
        for (int i = 0; i <= dove.length - cosa.length; i++) {
            for (int j = 0; j < cosa.length; j++) {
                if (dove[i + j] != cosa[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    // Usato da @EnabledIf: true se il comando "ffmpeg" esiste su questo computer
    static boolean ffmpegInstallato() {
        try {
            Process p = new ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start();
            p.getInputStream().transferTo(new ByteArrayOutputStream());
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
