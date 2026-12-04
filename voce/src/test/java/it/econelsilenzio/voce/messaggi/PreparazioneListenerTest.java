package it.econelsilenzio.voce.messaggi;

/*
 * Test di PreparazioneListener: senza Spring e senza RabbitMQ.
 * Il metodo prepara(...) si chiama direttamente, SintesiService e' finto (Mockito).
 *
 * Avvio (dalla cartella voce):
 *   ./mvnw test -Dtest=PreparazioneListenerTest     solo questa classe
 *   ./mvnw test                                     tutti i test di voce
 */

import it.econelsilenzio.voce.service.SintesiException;
import it.econelsilenzio.voce.service.SintesiService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PreparazioneListenerTest {

    @Mock
    private SintesiService sintesiService;

    @InjectMocks
    private PreparazioneListener listener;     // creato da Mockito con il service finto

    @Test
    @DisplayName("Una frase dalla coda → preparata IN ANTICIPO (bassa precedenza), mai come lettore")
    void preparaLaFrase() {
        listener.prepara(new FraseDaPreparare(5L, 4, "Era una notte buia.", null));

        verify(sintesiService).sintetizzaInAnticipo("Era una notte buia.", null);   // senza voce = quella dei properties
        verify(sintesiService, never()).sintetizza(anyString());   // la corsia del lettore non si tocca
        verify(sintesiService, never()).sintetizza(anyString(), any());
    }

    @Test
    @DisplayName("Spazi all'inizio e alla fine → tolti, come nel controller (stesso nome in cache)")
    void testoSenzaSpazi() {
        listener.prepara(new FraseDaPreparare(5L, 4, "   Era buio.  ", null));

        verify(sintesiService).sintetizzaInAnticipo("Era buio.", null);
    }

    @ParameterizedTest(name = "testo [{0}] → scartato")
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t\n"})
    @DisplayName("Testo mancante, vuoto o di soli spazi → scartato, la voce non viene chiamata")
    void testoVuotoScartato(String testo) {
        listener.prepara(new FraseDaPreparare(5L, 4, testo, null));

        verifyNoInteractions(sintesiService);
    }

    @Test
    @DisplayName("Testo oltre 1000 caratteri → scartato")
    void testoTroppoLungo() {
        listener.prepara(new FraseDaPreparare(5L, 4, "a".repeat(PreparazioneListener.MAX_CARATTERI + 1), null));

        verifyNoInteractions(sintesiService);
    }

    @Test
    @DisplayName("Testo di esattamente 1000 caratteri → preparato (il limite e' compreso)")
    void testoAlLimite() {
        String testo = "a".repeat(PreparazioneListener.MAX_CARATTERI);

        listener.prepara(new FraseDaPreparare(5L, 4, testo, null));

        verify(sintesiService).sintetizzaInAnticipo(testo, null);
    }

    @Test
    @DisplayName("Voce non disponibile (GPU occupata dal lettore, server spenti) → nessuna eccezione: il messaggio viene confermato")
    void voceNonDisponibile() {
        when(sintesiService.sintetizzaInAnticipo(anyString(), any()))
                .thenThrow(new SintesiException("Il server di Chatterbox non e' disponibile"));

        // se l'eccezione uscisse dal metodo, Spring non manderebbe l'ack
        assertThatCode(() -> listener.prepara(new FraseDaPreparare(5L, 4, "Era buio.", null)))
                .doesNotThrowAnyException();

        verify(sintesiService).sintetizzaInAnticipo("Era buio.", null);
    }

    // ===== La voce scelta dal lettore (V4) =====

    @Test
    @DisplayName("Messaggio con la voce scelta → preparato con quella voce")
    void preparaConLaVoceScelta() {
        listener.prepara(new FraseDaPreparare(5L, 4, "Era una notte buia.", "stella"));

        verify(sintesiService).sintetizzaInAnticipo("Era una notte buia.", "stella");
    }

    @ParameterizedTest(name = "voce [{0}] → quella dei properties")
    @ValueSource(strings = {"", "   "})
    @DisplayName("Voce vuota o di soli spazi → come se mancasse (null)")
    void voceVuotaComeMancante(String voce) {
        listener.prepara(new FraseDaPreparare(5L, 4, "Era buio.", voce));

        verify(sintesiService).sintetizzaInAnticipo("Era buio.", null);
    }

    @ParameterizedTest(name = "voce [{0}] → scartata")
    @ValueSource(strings = {"../stella", "Stella", "stella giuseppe", "abcdefghijklmnopqrstuvwxyz12345"})
    @DisplayName("Nome della voce non valido (percorso, maiuscole, spazi, oltre 30 caratteri) → scartato, la voce non viene chiamata")
    void nomeVoceNonValidoScartato(String voce) {
        listener.prepara(new FraseDaPreparare(5L, 4, "Era buio.", voce));

        verifyNoInteractions(sintesiService);
    }
}