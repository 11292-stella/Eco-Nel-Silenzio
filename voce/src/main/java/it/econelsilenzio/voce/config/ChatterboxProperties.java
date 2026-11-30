package it.econelsilenzio.voce.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Chatterbox: la voce clonata (server Python in voce/chatterbox, sulla GPU).
 * Se e' attivo si prova PRIMA Chatterbox; se non risponde, la frase la legge Riccardo (Piper).
 *
 * voce.chatterbox.attivo=true                              →  attivo()
 * voce.chatterbox.url=http://127.0.0.1:5051/synthesize     →  url()
 * voce.chatterbox.voce=giuseppe                            →  voce()
 *
 * Record separato da VoceProperties: cosi' i test che costruiscono VoceProperties non cambiano.
 * @DefaultValue: senza righe in application.properties Chatterbox e' SPENTO e legge Riccardo
 * (es. nei test e per chi clona il progetto senza una GPU).
 */
@ConfigurationProperties(prefix = "voce.chatterbox")
public record ChatterboxProperties(
        @DefaultValue("false") boolean attivo,                              // false = solo Riccardo
        @DefaultValue("http://127.0.0.1:5051/synthesize") String url,       // il server di voce/chatterbox
        String voce,                                                        // es. "giuseppe"; vuota = quella con cui e' partito il server
        @DefaultValue("1.0") double tonalita,                               // 1.0 = la voce clonata non si abbassa
        @DefaultValue("24000") int frequenza                                // Chatterbox produce audio a 24000 Hz
) {}
