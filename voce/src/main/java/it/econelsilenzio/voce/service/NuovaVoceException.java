package it.econelsilenzio.voce.service;

import org.springframework.http.HttpStatus;

/**
 * Una voce registrata dal browser non e' stata aggiunta.
 * A differenza di SintesiException, qui l'errore puo' essere di chi chiama
 * (nome gia' usato, registrazione troppo corta...): per questo porta con se' lo stato HTTP
 * e un messaggio in italiano da mostrare cosi' com'e' nel registratore.
 *
 *   400  registrazione vuota, non audio, troppo corta o troppo lunga; nome non valido
 *   409  esiste gia' una voce con quel nome
 *   413  file troppo grande
 *   503  Chatterbox spento o ffmpeg non funziona
 */
public class NuovaVoceException extends RuntimeException {

    private final HttpStatus status;

    public NuovaVoceException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public NuovaVoceException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
