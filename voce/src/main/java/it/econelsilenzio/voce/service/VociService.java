package it.econelsilenzio.voce.service;

import it.econelsilenzio.voce.config.ChatterboxProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Le voci che il lettore puo' scegliere nella plancia.
 *   - Riccardo (Piper) c'e' sempre, per primo
 *   - le voci clonate sono quelle caricate ADESSO nel server di Chatterbox (GET :5051/voci)
 * Chatterbox spento, in errore o disattivato nei properties → solo Riccardo:
 * nella plancia non compare mai una voce che non funziona.
 * Il nome da mostrare ("Stella Marucelli", "Maria Rossì") arriva da Chatterbox (campioni/voci.json);
 * se manca o non va bene, si usa l'id con la maiuscola ("stella" → "Stella").
 */
@Slf4j
@Service
public class VociService {

    // Gli stessi nomi ammessi del controller e di server.py: anche cio' che arriva dal server passa dalla whitelist
    private static final Pattern NOME_VOCE = Pattern.compile("[a-z0-9_-]{1,30}");

    // La voce di serie di Chatterbox: non e' italiana, non la proponiamo
    private static final String PREDEFINITA_CHATTERBOX = "predefinita";

    // Il nome da mostrare finisce in un pulsante della plancia: non troppo lungo
    static final int MAX_TITOLO = 40;

    /** Una voce da mostrare nella plancia. clonata = Chatterbox (false = Riccardo). */
    public record Voce(String nome, String titolo, boolean clonata) {}

    /** La risposta di GET /api/voce/voci. predefinita = la voce che si sente senza scegliere niente. */
    public record ElencoVoci(List<Voce> voci, String predefinita) {}

    /**
     * Quello che risponde server.py su GET /voci.
     * titoli = id → nome da mostrare; puo' mancare (server vecchio): allora e' null.
     */
    public record RispostaChatterbox(List<String> voci, String predefinita, Map<String, String> titoli) {}

    private static final Voce RICCARDO = new Voce(SintesiService.RICCARDO, "Riccardo", false);
    private static final RispostaChatterbox NESSUNA = new RispostaChatterbox(List.of(), null, Map.of());

    private final ChatterboxProperties chatterbox;
    private final RestClient client;

    public VociService(ChatterboxProperties chatterbox) {
        this.chatterbox = chatterbox;

        // Timeout corti: e' solo l'elenco per la plancia, non deve far aspettare la pagina
        SimpleClientHttpRequestFactory fabbrica = new SimpleClientHttpRequestFactory();
        fabbrica.setConnectTimeout(Duration.ofSeconds(1));
        fabbrica.setReadTimeout(Duration.ofSeconds(2));

        this.client = RestClient.builder()
                .requestFactory(fabbrica)
                .build();
    }

    public ElencoVoci voci() {
        RispostaChatterbox risposta = chiediAChatterbox();

        // le voci clonate: valide, senza la voce di serie e senza doppioni di "riccardo", in ordine alfabetico
        List<String> clonate = risposta.voci().stream()
                .filter(nome -> nome != null && NOME_VOCE.matcher(nome).matches())
                .filter(nome -> !nome.equals(PREDEFINITA_CHATTERBOX) && !nome.equals(SintesiService.RICCARDO))
                .distinct()
                .sorted()
                .toList();

        List<Voce> voci = new ArrayList<>();
        voci.add(RICCARDO);
        Map<String, String> titoli = risposta.titoli() == null ? Map.of() : risposta.titoli();
        clonate.forEach(nome -> voci.add(new Voce(nome, titolo(nome, titoli.get(nome)), true)));

        return new ElencoVoci(List.copyOf(voci), predefinita(clonate, risposta.predefinita()));
    }

    // La voce che SintesiService userebbe davvero senza scelta del lettore
    private String predefinita(List<String> clonate, String predefinitaDelServer) {
        String dalleProperties = chatterbox.voce();
        if (dalleProperties != null && !dalleProperties.isBlank()) {
            // voce dei properties non caricata nel server → Chatterbox risponderebbe 404 → legge Riccardo
            return clonate.contains(dalleProperties) ? dalleProperties : SintesiService.RICCARDO;
        }
        // nessuna voce nei properties: il server usa quella con cui e' partito
        return clonate.contains(predefinitaDelServer) ? predefinitaDelServer : SintesiService.RICCARDO;
    }

    private RispostaChatterbox chiediAChatterbox() {
        if (!chatterbox.attivo()) {
            return NESSUNA;
        }
        try {
            // http://127.0.0.1:5051/synthesize → http://127.0.0.1:5051/voci
            String url = URI.create(chatterbox.url()).resolve("/voci").toString();
            RispostaChatterbox risposta = client.get()
                    .uri(url)
                    .retrieve()
                    .body(RispostaChatterbox.class);
            return (risposta != null && risposta.voci() != null) ? risposta : NESSUNA;
        } catch (RestClientException | IllegalArgumentException e) {
            // spento, errore, risposta non JSON...: non e' grave, c'e' sempre Riccardo
            log.info("Chatterbox non risponde, voci disponibili: solo Riccardo ({})", e.getMessage());
            return NESSUNA;
        }
    }

    // Il nome che arriva da Chatterbox, se c'e' e non e' troppo lungo; altrimenti l'id con la maiuscola
    private static String titolo(String nome, String dalServer) {
        if (dalServer != null) {
            String pulito = dalServer.strip();
            if (!pulito.isEmpty() && pulito.length() <= MAX_TITOLO) {
                return pulito;
            }
        }
        return maiuscola(nome);
    }

    // "giuseppe" → "Giuseppe"
    private static String maiuscola(String nome) {
        return nome.substring(0, 1).toUpperCase(Locale.ITALIAN) + nome.substring(1);
    }
}
