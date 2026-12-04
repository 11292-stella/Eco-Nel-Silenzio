package it.econelsilenzio.voce.service;

import it.econelsilenzio.voce.config.ChatterboxProperties;
import it.econelsilenzio.voce.config.VoceProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Trasforma una frase in un file mp3.
 *   1. il motore della voce → testo in .wav (chiamata HTTP a un server sempre acceso):
 *        - Chatterbox (voce clonata, es. Giuseppe), se attivo: prima scelta
 *        - Piper (Riccardo): riserva, frase per frase, se Chatterbox e' spento o sbaglia (es. "3.")
 *   2. ffmpeg → regola la tonalita' e converte in .mp3 (programma esterno)
 * Due modi di chiedere:
 *   - sintetizza(...)           il LETTORE: precedenza su Chatterbox, Riccardo come riserva
 *   - sintetizzaInAnticipo(...) RabbitMQ:   bassa precedenza; se Chatterbox non ce la fa, si salta
 * Il lettore puo' scegliere la voce: "riccardo" = solo Piper; un altro nome = quella voce di Chatterbox;
 * nessuna = quella di application.properties.
 * Gli mp3 restano salvati: la stessa frase con la stessa voce non viene generata due volte (cache su disco).
 * La data di ogni mp3 = l'ultima volta che e' stato usato: la pulizia cancella quelli non ascoltati da tempo.
 * Se la stessa frase e' GIA' in preparazione, chi arriva dopo aspetta quella ("single-flight"),
 * ma il lettore non aspetta mai un anticipo (potrebbe essere fermo in fila dietro di lui).
 */
@Slf4j
@Service
public class SintesiService {

    // Il nome con cui il lettore sceglie Piper
    public static final String RICCARDO = "riccardo";

    // Oltre questo tempo il motore o ffmpeg si considerano bloccati
    private static final long TIMEOUT_SECONDI = 60;

    // Chi aspetta una frase gia' in preparazione: al massimo motore + ffmpeg
    private static final long ATTESA_MASSIMA_SECONDI = TIMEOUT_SECONDI * 2;

    // Le due corsie di Chatterbox (server.py) e del single-flight
    private static final String LETTORE = "lettore";
    private static final String ANTICIPO = "anticipo";

    // Per il costruttore "solo Riccardo"
    private static final ChatterboxProperties CHATTERBOX_SPENTO =
            new ChatterboxProperties(false, null, null, 1.0, 24000);

    private final VoceProperties props;
    private final ChatterboxProperties chatterbox;
    private final RestClient client;

    // Le frasi in preparazione ADESSO: "corsia:nome dell'mp3" → la "promessa" del risultato.
    // ConcurrentHashMap: ci lavorano insieme i thread delle richieste HTTP e quello di RabbitMQ
    private final Map<String, CompletableFuture<Path>> inPreparazione = new ConcurrentHashMap<>();

    /**
     * Un motore della voce: a chi chiedere il .wav e come passarlo a ffmpeg.
     * parametri = cosa va nel JSON oltre al testo; impronta = cio' che distingue la voce nel nome dell'mp3.
     */
    private record Motore(String nome, String url, Map<String, Object> parametri, String impronta,
                          double tonalita, int frequenza) {}

    // Quello che usa Spring: con due costruttori bisogna dirgli quale
    @Autowired
    public SintesiService(VoceProperties props, ChatterboxProperties chatterbox) {
        this.props = props;
        this.chatterbox = chatterbox;

        // Timeout: se un server e' spento lo sappiamo in 2 secondi, non restiamo appesi
        SimpleClientHttpRequestFactory fabbrica = new SimpleClientHttpRequestFactory();
        fabbrica.setConnectTimeout(Duration.ofSeconds(2));
        fabbrica.setReadTimeout(Duration.ofSeconds(TIMEOUT_SECONDI));

        this.client = RestClient.builder()
                .requestFactory(fabbrica)
                .build();
    }

    // Solo Riccardo (Chatterbox spento): lo usano i test che non riguardano la voce clonata
    public SintesiService(VoceProperties props) {
        this(props, CHATTERBOX_SPENTO);
    }

    /** Il LETTORE, con la voce di application.properties. */
    public Path sintetizza(String testo) {
        return sintetizza(testo, null);
    }

    /**
     * Il LETTORE: la frase che qualcuno sta ascoltando adesso, con la voce scelta.
     * voce = "riccardo" → solo Piper; un altro nome → quella voce di Chatterbox (Riccardo come riserva);
     * null o vuota → quella di application.properties.
     * Il nome arriva gia' controllato dal controller ([a-z0-9_-]).
     */
    public Path sintetizza(String testo, String voce) {
        boolean sceltoRiccardo = RICCARDO.equals(voce);

        if (chatterbox.attivo() && !sceltoRiccardo) {
            String voceChatterbox = (voce == null || voce.isBlank()) ? chatterbox.voce() : voce;
            try {
                return sintetizzaCon(motoreChatterbox(LETTORE, voceChatterbox), testo, false);
            } catch (SintesiException e) {
                // Chatterbox spento, voce inesistente, frase che non sa leggere ("3.")...: tocca a Riccardo
                log.info("Chatterbox non ha letto la frase, la legge Riccardo: {}", e.getMessage());
            }
        }
        return sintetizzaCon(motorePiper(), testo, false);
    }

    /** RabbitMQ: una frase in ANTICIPO con la voce di application.properties (i messaggi senza "voce"). */
    public Path sintetizzaInAnticipo(String testo) {
        return sintetizzaInAnticipo(testo, null);
    }

    /**
     * RabbitMQ: una frase preparata in ANTICIPO, con la voce che il lettore sta ascoltando. Bassa precedenza su Chatterbox.
     * voce = "riccardo" → Piper; un altro nome → quella voce di Chatterbox; null o vuota → quella di application.properties.
     * Se Chatterbox non ce la fa (GPU occupata dal lettore, spento...) NON si ripiega su Riccardo:
     * Riccardo ci mette 200 ms, prepararlo prima non serve. Con Chatterbox spento nei properties si prepara Riccardo
     * (e' lui che leggera' la frase). Il nome arriva gia' controllato ([a-z0-9_-]).
     */
    public Path sintetizzaInAnticipo(String testo, String voce) {
        boolean sceltoRiccardo = RICCARDO.equals(voce);

        if (chatterbox.attivo() && !sceltoRiccardo) {
            String voceChatterbox = (voce == null || voce.isBlank()) ? chatterbox.voce() : voce;
            return sintetizzaCon(motoreChatterbox(ANTICIPO, voceChatterbox), testo, true);
        }
        return sintetizzaCon(motorePiper(), testo, true);
    }

    // Cache + single-flight a due corsie + generazione, con un motore preciso
    private Path sintetizzaCon(Motore motore, String testo, boolean anticipo) {
        Path cartella = Path.of(props.audio().cartella());
        String nome = nomeFile(motore, testo) + ".mp3";
        Path mp3 = cartella.resolve(nome);

        // 1. gia' pronto: cache
        if (Files.exists(mp3)) {
            log.debug("Audio gia' pronto: {}", nome);
            segnaComeUsato(mp3);                          // "appena ascoltato": la pulizia lo lascia stare
            return mp3;
        }

        // 2a. un anticipo che trova il LETTORE gia' al lavoro sulla stessa frase: aspetta lui
        if (anticipo) {
            CompletableFuture<Path> lettoreInCorso = inPreparazione.get(LETTORE + ":" + nome);
            if (lettoreInCorso != null) {
                log.debug("Il lettore sta gia' preparando la frase, l'anticipo aspetta lui: {}", nome);
                return aspettaChiGiaGenera(lettoreInCorso);
            }
        }

        // 2b. qualcuno della STESSA corsia la sta gia' preparando? putIfAbsent e' atomico: uno solo "vince".
        //     Il lettore non guarda la corsia degli anticipi: un anticipo potrebbe essere fermo in fila dietro di lui
        String chiave = (anticipo ? ANTICIPO : LETTORE) + ":" + nome;
        CompletableFuture<Path> mia = new CompletableFuture<>();
        CompletableFuture<Path> giaInCorso = inPreparazione.putIfAbsent(chiave, mia);
        if (giaInCorso != null) {
            log.info("Frase gia' in preparazione, aspetto quella: {}", nome);
            return aspettaChiGiaGenera(giaInCorso);
        }

        // 3. tocca a noi: generiamo e manteniamo la promessa (con l'mp3 o con l'errore)
        try {
            Path pronto = generaSeManca(motore, testo, cartella, mp3);
            mia.complete(pronto);
            return pronto;
        } catch (RuntimeException e) {
            mia.completeExceptionally(e);                 // chi aspettava riceve lo stesso errore
            throw e;
        } finally {
            inPreparazione.remove(chiave, mia);           // toglie SOLO la nostra promessa
        }
    }

    // Chi arriva dopo aspetta il lavoro dell'altro, senza chiamare il motore
    private Path aspettaChiGiaGenera(CompletableFuture<Path> giaInCorso) {
        try {
            Path pronto = giaInCorso.get(ATTESA_MASSIMA_SECONDI, TimeUnit.SECONDS);
            segnaComeUsato(pronto);
            return pronto;
        } catch (ExecutionException e) {
            // la generazione dell'altro e' fallita: stesso esito anche per noi
            throw new SintesiException("Impossibile generare l'audio: " + e.getCause().getMessage(), e.getCause());
        } catch (TimeoutException e) {
            throw new SintesiException("L'audio non e' stato pronto in " + ATTESA_MASSIMA_SECONDI + " secondi", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SintesiException("Attesa dell'audio interrotta", e);
        }
    }

    private Path generaSeManca(Motore motore, String testo, Path cartella, Path mp3) {
        try {
            Files.createDirectories(cartella);

            // Ricontrollo: un altro potrebbe aver finito proprio mentre entravamo nella mappa
            if (Files.exists(mp3)) {
                segnaComeUsato(mp3);
                return mp3;
            }

            // File temporanei con nome unico: due richieste insieme non si pestano i piedi
            // (i prefissi "piper-" e "voce-" li riconosce la pulizia, anche per Chatterbox)
            Path wav = Files.createTempFile(cartella, "piper-", ".wav");
            Path mp3Temp = Files.createTempFile(cartella, "voce-", ".mp3");
            try {
                long inizio = System.currentTimeMillis();
                generaWav(motore, testo, wav);
                long dopoMotore = System.currentTimeMillis();
                convertiInMp3(motore, wav, mp3Temp);
                long fine = System.currentTimeMillis();

                // Solo alla fine diventa il file "vero": nessuno legge mai un mp3 a meta'
                Files.move(mp3Temp, mp3, StandardCopyOption.REPLACE_EXISTING);

                // Tempi separati: cosi' sappiamo quanto pesa il motore e quanto ffmpeg
                log.info("Audio generato in {} ms ({} {} ms, ffmpeg {} ms, {} caratteri): {}",
                        fine - inizio, motore.nome(), dopoMotore - inizio, fine - dopoMotore,
                        testo.length(), mp3.getFileName());
                return mp3;
            } finally {
                Files.deleteIfExists(wav);
                Files.deleteIfExists(mp3Temp);
            }
        } catch (IOException e) {
            throw new SintesiException("Impossibile generare l'audio", e);
        }
    }

    // Come il comando "touch": la data del file diventa adesso.
    // Se non ci riesce (file bloccato, permessi...) non e' grave: l'audio si ascolta lo stesso,
    // al massimo verra' cancellato un po' prima e poi rigenerato
    private void segnaComeUsato(Path mp3) {
        try {
            Files.setLastModifiedTime(mp3, FileTime.from(Instant.now()));
        } catch (IOException e) {
            log.debug("Impossibile aggiornare la data di {}: {}", mp3.getFileName(), e.getMessage());
        }
    }

    // --- I due motori ---

    private Motore motorePiper() {
        VoceProperties.Piper piper = props.piper();
        VoceProperties.Ffmpeg ffmpeg = props.ffmpeg();
        return new Motore(
                "Piper",
                piper.url(),
                Map.of("length_scale", piper.lengthScale(), "noise_scale", piper.noiseScale()),
                piper + "|" + ffmpeg,                     // come prima: la cache di Riccardo resta valida
                ffmpeg.tonalita(),
                ffmpeg.frequenza());
    }

    // priorita' = la corsia nel server di Chatterbox ("lettore" o "anticipo"). Non entra nell'impronta:
    // la stessa frase preparata in anticipo e' lo stesso mp3 che poi chiede il lettore.
    // voce = entra nell'impronta: Giuseppe e Stella hanno mp3 diversi
    private Motore motoreChatterbox(String priorita, String voce) {
        Map<String, Object> parametri = new HashMap<>();
        parametri.put("priorita", priorita);
        if (voce != null && !voce.isBlank()) {
            parametri.put("voce", voce);                  // senza "voce" il server usa quella con cui e' partito
        }
        return new Motore(
                "Chatterbox",
                chatterbox.url(),
                Map.copyOf(parametri),
                "chatterbox|" + voce + "|" + chatterbox.tonalita() + "|" + chatterbox.frequenza(),
                chatterbox.tonalita(),
                chatterbox.frequenza());
    }

    // --- 1. Il motore: testo → wav, con una chiamata al suo server HTTP ---
    private void generaWav(Motore motore, String testo, Path wav) throws IOException {
        // Lo stesso JSON provato da PowerShell: "text" + i parametri del motore
        Map<String, Object> richiesta = new HashMap<>(motore.parametri());
        richiesta.put("text", testo);

        byte[] audio;
        try {
            audio = client.post()
                    .uri(motore.url())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(richiesta)                      // la Map diventa JSON (UTF-8: accenti e «» ok)
                    .retrieve()
                    .body(byte[].class);                  // la risposta e' il file .wav
        } catch (RestClientException e) {
            // Server spento, errore, timeout, voce inesistente (404), GPU occupata (503 per un anticipo)...
            log.warn("Il server di {} non risponde su {}: {}", motore.nome(), motore.url(), e.getMessage());
            throw new SintesiException("Il server di " + motore.nome() + " non e' disponibile", e);
        }

        if (audio == null || audio.length == 0) {
            throw new SintesiException(motore.nome() + " ha restituito un audio vuoto");
        }
        Files.write(wav, audio);
    }

    // --- 2. ffmpeg: wav → mp3, con la tonalita' del motore ---
    private void convertiInMp3(Motore motore, Path wav, Path mp3) throws IOException {
        // es. Riccardo 16000 * 0.92 = 14720: l'audio "suona" piu' lento, quindi piu' basso
        // Chatterbox 24000 * 1.0 = 24000: nessun cambiamento
        long frequenzaCambiata = Math.round(motore.frequenza() * motore.tonalita());
        String filtro = "asetrate=" + frequenzaCambiata + ",aresample=" + motore.frequenza();

        List<String> comando = List.of(
                props.ffmpeg().comando(), "-y", "-loglevel", "error",
                "-i", wav.toString(),
                "-af", filtro,
                "-codec:a", "libmp3lame", "-q:a", "4",   // mp3 di buona qualita', leggero
                mp3.toString()
        );
        aspetta(new ProcessBuilder(comando).redirectErrorStream(true).start(), "ffmpeg");
    }

    // Aspetta che il programma finisca; se va male, mette il suo messaggio nel log
    private void aspetta(Process processo, String nome) throws IOException {
        String output;
        try (InputStream out = processo.getInputStream()) {
            output = new String(out.readAllBytes(), StandardCharsets.UTF_8);   // leggere evita che si blocchi
        }
        try {
            if (!processo.waitFor(TIMEOUT_SECONDI, TimeUnit.SECONDS)) {
                processo.destroyForcibly();
                throw new SintesiException(nome + " non ha risposto in " + TIMEOUT_SECONDI + " secondi");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SintesiException(nome + " interrotto", e);
        }
        if (processo.exitValue() != 0) {
            log.error("{} e' terminato con codice {}:\n{}", nome, processo.exitValue(), output);
            throw new SintesiException(nome + " non e' riuscito a generare l'audio");
        }
    }

    // Il nome dell'mp3 con la voce di Riccardo.
    // Non e' private: il test della cache lo usa per sapere come si chiamera' l'mp3
    String nomeFile(String testo) {
        return nomeFile(motorePiper(), testo);
    }

    // Il nome del file: un'impronta (SHA-256) del testo e della voce.
    // Stessa frase + stessa voce = stesso nome. Voce diversa (o tonalita' diversa) = file diverso.
    private String nomeFile(Motore motore, String testo) {
        String chiave = testo + "|" + motore.impronta();
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(chiave.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);   // 32 caratteri bastano
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);              // SHA-256 c'e' sempre in Java
        }
    }
}