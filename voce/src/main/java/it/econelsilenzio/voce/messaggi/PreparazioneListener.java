package it.econelsilenzio.voce.messaggi;

import it.econelsilenzio.voce.service.SintesiException;
import it.econelsilenzio.voce.service.SintesiService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Legge dalla coda le frasi mandate da libri e ne prepara l'audio in anticipo.
 * L'mp3 finisce nella stessa cache di GET /api/voce/sintesi: quando il lettore
 * arriva a quella frase, l'audio e' gia' pronto.
 * Chiede con BASSA precedenza (sintetizzaInAnticipo): le frasi che il lettore ascolta adesso passano davanti.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PreparazioneListener {

    // Lo stesso limite del controller (@Size(max = 1000)): oltre, il frontend non la chiederebbe mai
    static final int MAX_CARATTERI = 1000;

    // La stessa regola del controller per il nome della voce: niente "../", maiuscole o nomi lunghissimi
    private static final Pattern NOME_VOCE = Pattern.compile("[a-z0-9_-]{1,30}");

    private final SintesiService sintesiService;

    /**
     * Una frase alla volta (concurrency e prefetch = 1 in application.properties).
     * Se il metodo finisce normalmente → ack, il messaggio sparisce dalla coda.
     */
    @RabbitListener(queues = "${eco.preparazione.coda}")
    public void prepara(FraseDaPreparare frase) {
        // trim come nel controller: stesso testo = stesso nome dell'mp3 in cache
        String testo = frase.testo() == null ? "" : frase.testo().trim();

        if (testo.isEmpty() || testo.length() > MAX_CARATTERI) {
            log.warn("Frase scartata (libro {}, pagina {}): vuota o oltre {} caratteri",
                    frase.libroId(), frase.pagina(), MAX_CARATTERI);
            return;                                   // ack: un messaggio sbagliato non va riprovato
        }

        // senza voce (messaggio vecchio o lettore che non ha scelto) → null = la voce di application.properties
        String voce = (frase.voce() == null || frase.voce().isBlank()) ? null : frase.voce();
        if (voce != null && !NOME_VOCE.matcher(voce).matches()) {
            log.warn("Frase scartata (libro {}, pagina {}): nome della voce non valido",
                    frase.libroId(), frase.pagina());
            return;                                   // ack: meglio non preparare che preparare con la voce sbagliata
        }

        try {
            log.debug("Preparo libro {}, pagina {} con la voce {}: {}", frase.libroId(), frase.pagina(), voce, testo);
            sintesiService.sintetizzaInAnticipo(testo, voce);   // corsia "anticipo": il lettore passa davanti
        } catch (SintesiException e) {
            // GPU occupata dal lettore, Chatterbox o Piper spenti...: la frase si generera' al momento della lettura
            log.info("Preparazione saltata (libro {}, pagina {}): {}",
                    frase.libroId(), frase.pagina(), e.getMessage());
        }
    }
}