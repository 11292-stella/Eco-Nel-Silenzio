package it.econelsilenzio.libri.messaggi;

/**
 * Messaggio per RabbitMQ: una frase di cui voce deve preparare l'audio in anticipo.
 * Viaggia in JSON, per esempio:
 * {"libroId":5,"pagina":4,"testo":"Era una notte buia e il vento soffiava sul porto.","voce":"stella"}
 * Contratto uguale a it.econelsilenzio.voce.messaggi.FraseDaPreparare: se cambi i campi qui, cambiali anche in voce.
 */
public record FraseDaPreparare(
        Long libroId,      // solo per i log di voce: "preparo libro 5, pagina 4"
        int pagina,
        String testo,      // quello che voce deve leggere
        String voce        // la voce che il lettore sta ascoltando; null = quella di application.properties di voce
) {}