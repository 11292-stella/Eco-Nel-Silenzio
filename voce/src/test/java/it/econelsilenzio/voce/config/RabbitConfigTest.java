package it.econelsilenzio.voce.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Test della coda di RabbitMQ, senza RabbitMQ: si controlla come viene DICHIARATA.
 *
 * Come si lancia (dalla cartella voce):
 *   .\mvnw test -Dtest=RabbitConfigTest
 */
class RabbitConfigTest {

    @Test
    @DisplayName("la coda voce.preparazione e' durable e butta le frasi dopo 5 minuti (x-message-ttl in millisecondi)")
    void codaConTtl() {
        PreparazioneProperties props = mock(PreparazioneProperties.class);
        when(props.coda()).thenReturn("voce.preparazione");

        Queue coda = new RabbitConfig().codaPreparazione(props, 300);

        assertThat(coda.getName()).isEqualTo("voce.preparazione");
        assertThat(coda.isDurable()).isTrue();
        assertThat(coda.getArguments()).containsEntry("x-message-ttl", 300_000);
    }
}