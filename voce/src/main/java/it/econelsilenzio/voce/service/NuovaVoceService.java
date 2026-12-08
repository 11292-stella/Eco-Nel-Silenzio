package it.econelsilenzio.voce.service;

import it.econelsilenzio.voce.config.ChatterboxProperties;
import it.econelsilenzio.voce.config.VoceProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Una voce nuova registrata dal browser (POST /api/voce/voci).
 *
 *   1. controlli: Chatterbox acceso, nome presente (max 40 caratteri), registrazione non vuota (max 15 MB)
 *   2. ffmpeg: la registrazione del browser (webm/opus, ogg, mp4...) → .wav mono 24000 Hz
 *   3. POST :5051/voci (multipart nome + campione): Chatterbox sceglie l'id, controlla la durata (5-60 s),
 *      analizza la voce e la salva in campioni/ → da quel momento compare in GET /api/voce/voci
 *
 * I file temporanei stanno in una cartella tutta loro, cancellata alla fine anche se qualcosa va storto.
 * Gli errori diventano NuovaVoceException con lo stato giusto (400/409/413/503) e un messaggio da mostrare.
 *
 * Eliminare una voce (DELETE /api/voce/voci/{nome}) → DELETE :5051/voci/{nome}: Chatterbox la toglie
 * dalla RAM e cancella il suo campione. La voce predefinita non si elimina (403 da Chatterbox).
 * Gli mp3 gia' generati con quella voce restano nella cache finche' la pulizia notturna non li toglie.
 */
@Slf4j
@Service
public class NuovaVoceService {

    // Lo stesso limite di Chatterbox (MAX_CONTENT_LENGTH) e di spring.servlet.multipart.max-file-size
    static final long MAX_BYTES = 15L * 1024 * 1024;

    // ffmpeg su una registrazione di 60 s ci mette meno di un secondo: oltre, e' bloccato
    private static final long TIMEOUT_FFMPEG_SECONDI = 30;

    // Chatterbox analizza la voce dalla fila della GPU: puo' aspettare una frase in lettura (fino a 60 s)
    // e poi l'analisi stessa. Meglio aspettare un po' che rispondere "non disponibile" a voce gia' salvata
    private static final Duration TIMEOUT_CHATTERBOX = Duration.ofSeconds(150);

    // Gli stessi id ammessi di VociService e di server.py: l'id finisce nell'indirizzo di Chatterbox
    private static final Pattern NOME_VOCE = Pattern.compile("[a-z0-9_-]{1,30}");

    // La frequenza di Chatterbox: il campione arriva gia' come lo vuole il modello
    private static final int FREQUENZA_CAMPIONE = 24000;

    /** La risposta 201 di Chatterbox e di POST /api/voce/voci: l'id scelto e il nome da mostrare. */
    public record VoceAggiunta(String nome, String titolo) {}

    // Gli errori di server.py: {"errore": "..."}
    private record ErroreChatterbox(String errore) {}

    private final ChatterboxProperties chatterbox;
    private final VoceProperties props;
    private final RestClient client;

    public NuovaVoceService(ChatterboxProperties chatterbox, VoceProperties props) {
        this.chatterbox = chatterbox;
        this.props = props;

        SimpleClientHttpRequestFactory fabbrica = new SimpleClientHttpRequestFactory();
        fabbrica.setConnectTimeout(Duration.ofSeconds(2));    // spento → lo sappiamo subito
        fabbrica.setReadTimeout(TIMEOUT_CHATTERBOX);

        this.client = RestClient.builder()
                .requestFactory(fabbrica)
                .build();
    }

    public VoceAggiunta aggiungi(String nome, MultipartFile registrazione) {
        // --- 1. controlli, prima di toccare il disco ---
        if (!chatterbox.attivo()) {
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Le voci registrate richiedono Chatterbox, che non è attivo");
        }
        String titolo = nome == null ? "" : nome.strip();
        if (titolo.isEmpty()) {
            throw new NuovaVoceException(HttpStatus.BAD_REQUEST, "Manca il nome della voce");
        }
        if (titolo.length() > VociService.MAX_TITOLO) {
            throw new NuovaVoceException(HttpStatus.BAD_REQUEST,
                    "Il nome della voce può avere al massimo " + VociService.MAX_TITOLO + " caratteri");
        }
        if (registrazione == null || registrazione.isEmpty()) {
            throw new NuovaVoceException(HttpStatus.BAD_REQUEST, "Manca la registrazione della voce");
        }
        if (registrazione.getSize() > MAX_BYTES) {
            throw new NuovaVoceException(HttpStatus.CONTENT_TOO_LARGE,
                    "La registrazione è troppo grande (al massimo 15 MB)");
        }

        Path cartella = null;
        try {
            cartella = Files.createTempDirectory("eco-voce-nuova-");
            // il nome del file NON viene dal browser: lo scegliamo noi (niente path traversal)
            Path originale = cartella.resolve("registrazione");
            Path campione = cartella.resolve("campione.wav");
            registrazione.transferTo(originale);

            // --- 2. ffmpeg ---
            long inizio = System.currentTimeMillis();
            convertiInWav(originale, campione);
            long msFfmpeg = System.currentTimeMillis() - inizio;

            // --- 3. Chatterbox ---
            inizio = System.currentTimeMillis();
            VoceAggiunta aggiunta = mandaAChatterbox(titolo, campione);
            log.info("Voce nuova aggiunta: {} (\"{}\"), ffmpeg {} ms, Chatterbox {} ms",
                    aggiunta.nome(), aggiunta.titolo(), msFfmpeg, System.currentTimeMillis() - inizio);
            return aggiunta;
        } catch (IOException e) {
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Non è stato possibile preparare la registrazione, riprova più tardi", e);
        } finally {
            cancella(cartella);
        }
    }

    /**
     * Elimina una voce registrata.
     *   400 id non ammesso | 403 la voce predefinita (o riccardo) | 404 non c'e' | 503 Chatterbox spento o in errore
     */
    public void elimina(String nome) {
        if (!chatterbox.attivo()) {
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Le voci registrate richiedono Chatterbox, che non è attivo");
        }
        // controllo PRIMA di costruire l'indirizzo: niente "../" o "/" verso Chatterbox
        if (nome == null || !NOME_VOCE.matcher(nome).matches()) {
            throw new NuovaVoceException(HttpStatus.BAD_REQUEST, "Nome di voce non valido");
        }
        if (nome.equals(SintesiService.RICCARDO)) {
            // Riccardo e' Piper, non sta in Chatterbox: inutile chiederglielo
            throw new NuovaVoceException(HttpStatus.FORBIDDEN, "La voce di Riccardo non si può eliminare");
        }

        try {
            // http://127.0.0.1:5051/synthesize → http://127.0.0.1:5051/voci/maria-rossi
            String url = URI.create(chatterbox.url()).resolve("/voci/" + nome).toString();
            client.delete()
                    .uri(url)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Voce eliminata: {}", nome);
        } catch (RestClientResponseException e) {
            int codice = e.getStatusCode().value();
            String messaggio = messaggioDi(e);
            if (codice == 400 || codice == 403 || codice == 404) {
                String riserva = codice == 404 ? "Voce non trovata: " + nome : "Questa voce non si può eliminare";
                throw new NuovaVoceException(HttpStatus.valueOf(codice), messaggio != null ? messaggio : riserva, e);
            }
            log.error("Chatterbox ha risposto {} su DELETE /voci/{}: {}", codice, nome, messaggio);
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Chatterbox non è riuscito a eliminare la voce, riprova più tardi", e);
        } catch (RestClientException | IllegalArgumentException e) {
            log.warn("Chatterbox non risponde su DELETE /voci/{}: {}", nome, e.getMessage());
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Chatterbox non è disponibile in questo momento, riprova più tardi", e);
        }
    }

    // --- 2. ffmpeg: qualsiasi audio → .wav mono 24000 Hz, 16 bit ---
    private void convertiInWav(Path originale, Path campione) {
        List<String> comando = List.of(
                props.ffmpeg().comando(), "-y", "-loglevel", "error",
                "-i", originale.toString(),
                "-vn",                                     // se il browser manda un video, solo l'audio
                "-ac", "1",                                // mono
                "-ar", String.valueOf(FREQUENZA_CAMPIONE),
                "-c:a", "pcm_s16le",                       // wav classico, quello che legge Chatterbox
                campione.toString()
        );

        Process processo;
        try {
            processo = new ProcessBuilder(comando).redirectErrorStream(true).start();
        } catch (IOException e) {
            // ffmpeg non installato o non nel PATH: colpa del server
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "La conversione dell'audio non è disponibile in questo momento", e);
        }

        String output;
        try (InputStream out = processo.getInputStream()) {
            output = new String(out.readAllBytes(), StandardCharsets.UTF_8);   // leggere evita che si blocchi
            if (!processo.waitFor(TIMEOUT_FFMPEG_SECONDI, TimeUnit.SECONDS)) {
                processo.destroyForcibly();
                throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                        "La conversione dell'audio non ha risposto in tempo");
            }
        } catch (IOException e) {
            processo.destroyForcibly();
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "La conversione dell'audio non è disponibile in questo momento", e);
        } catch (InterruptedException e) {
            processo.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE, "Conversione dell'audio interrotta", e);
        }

        if (processo.exitValue() != 0) {
            // ffmpeg c'e' ma non capisce il file: non e' audio (o e' rovinato) → colpa di chi l'ha mandato
            log.info("ffmpeg non ha convertito la registrazione (codice {}): {}", processo.exitValue(), output.strip());
            throw new NuovaVoceException(HttpStatus.BAD_REQUEST, "La registrazione non è un file audio valido");
        }
    }

    // --- 3. POST :5051/voci ---
    private VoceAggiunta mandaAChatterbox(String titolo, Path campione) {
        MultiValueMap<String, Object> parti = new LinkedMultiValueMap<>();
        parti.add("nome", titolo);
        parti.add("campione", new FileSystemResource(campione));   // nome del file: campione.wav

        try {
            // http://127.0.0.1:5051/synthesize → http://127.0.0.1:5051/voci
            String url = URI.create(chatterbox.url()).resolve("/voci").toString();
            VoceAggiunta aggiunta = client.post()
                    .uri(url)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(parti)
                    .retrieve()
                    .body(VoceAggiunta.class);
            if (aggiunta == null || aggiunta.nome() == null) {
                throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Chatterbox ha dato una risposta inattesa");
            }
            return aggiunta;
        } catch (RestClientResponseException e) {
            throw erroreDaChatterbox(e);
        } catch (RestClientException | IllegalArgumentException e) {
            // spento, timeout, url sbagliato...
            log.warn("Chatterbox non risponde su POST /voci: {}", e.getMessage());
            throw new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Chatterbox non è disponibile in questo momento, riprova più tardi", e);
        }
    }

    // Chatterbox ha risposto con un errore: 400/409/413 si passano al browser con il suo messaggio,
    // il resto (500 analisi fallita, 503...) e' un problema del server
    private NuovaVoceException erroreDaChatterbox(RestClientResponseException e) {
        int codice = e.getStatusCode().value();
        String messaggio = messaggioDi(e);

        if (codice == 400 || codice == 409 || codice == 413) {
            HttpStatus status = HttpStatus.valueOf(codice);
            return new NuovaVoceException(status,
                    messaggio != null ? messaggio : "Chatterbox ha rifiutato la registrazione", e);
        }
        log.error("Chatterbox ha risposto {} su POST /voci: {}", codice, messaggio);
        return new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                "Chatterbox non è riuscito ad aggiungere la voce, riprova più tardi", e);
    }

    // Il campo "errore" del JSON di server.py, se c'e'
    private static String messaggioDi(RestClientResponseException e) {
        try {
            ErroreChatterbox errore = e.getResponseBodyAs(ErroreChatterbox.class);
            if (errore != null && errore.errore() != null && !errore.errore().isBlank()) {
                return errore.errore().strip();
            }
        } catch (RuntimeException ignorata) {
            // corpo vuoto o non JSON (es. la pagina HTML di un 413 di Flask)
        }
        return null;
    }

    private static void cancella(Path cartella) {
        if (cartella == null) {
            return;
        }
        try {
            FileSystemUtils.deleteRecursively(cartella);
        } catch (IOException e) {
            log.warn("Cartella temporanea non cancellata: {}", cartella, e);
        }
    }
}
