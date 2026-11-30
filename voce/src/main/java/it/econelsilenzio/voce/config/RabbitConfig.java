package it.econelsilenzio.voce.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.JacksonJsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ lato voce (consumer): la coda da cui leggere, l'exchange di libri
 * e il binding che li collega. Spring li crea su RabbitMQ al primo collegamento
 * (se esistono gia' uguali, li lascia come sono).
 *
 * ⚠️ Gli argomenti di una coda gia' esistente (es. il TTL) NON si possono cambiare:
 * RabbitMQ risponde PRECONDITION_FAILED. Se li cambi: pannello (http://localhost:15672)
 * → Queues → voce.preparazione → Delete, poi Rerun di VoceApplication (la ricrea lei).
 */
@Configuration
public class RabbitConfig {

    // La coda "voce.preparazione":
    //   durable = sopravvive al riavvio di RabbitMQ
    //   ttl     = una frase che aspetta in coda piu' di N secondi viene buttata da RabbitMQ:
    //             se il lettore ha smesso di leggere o ha cambiato libro, non serve piu' (e non ruba la GPU)
    @Bean
    public Queue codaPreparazione(PreparazioneProperties props,
                                  @Value("${eco.preparazione.ttl-secondi:300}") int ttlSecondi) {
        return QueueBuilder.durable(props.coda())
                .ttl(ttlSecondi * 1000)                       // RabbitMQ vuole i millisecondi
                .build();
    }

    // Lo stesso exchange di libri: chi arriva per primo lo crea, l'altro lo trova gia' pronto
    @Bean
    public DirectExchange exchangePreparazione(PreparazioneProperties props) {
        return ExchangeBuilder.directExchange(props.exchange())
                .durable(true)
                .build();
    }

    // La regola: dall'exchange "eco.voce", i messaggi "prepara" vanno nella coda "voce.preparazione"
    @Bean
    public Binding bindingPreparazione(Queue codaPreparazione, DirectExchange exchangePreparazione,
                                       PreparazioneProperties props) {
        return BindingBuilder.bind(codaPreparazione)
                .to(exchangePreparazione)
                .with(props.routingKey());
    }

    // I messaggi arrivano in JSON e diventano il record FraseDaPreparare di voce
    @Bean
    public MessageConverter convertitoreJson() {
        return new JacksonJsonMessageConverter();
    }
}