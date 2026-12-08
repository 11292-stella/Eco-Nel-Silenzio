package it.econelsilenzio.voce.exception;

import it.econelsilenzio.voce.service.NuovaVoceException;
import it.econelsilenzio.voce.service.SintesiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.time.LocalDateTime;

/**
 * Trasforma le eccezioni in risposte JSON, nella stessa forma del servizio libri:
 * { "status": ..., "message": ..., "dataErrore": ... }
 */
@Slf4j
@RestControllerAdvice
public class GestoreErrori {

    public record ApiError(int status, String message, LocalDateTime dataErrore) {}

    // Manca il parametro "testo" → 400
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiError> parametroMancante(MissingServletRequestParameterException ex) {
        return risposta(HttpStatus.BAD_REQUEST, "Manca il testo da leggere");
    }

    // Testo vuoto o oltre 1000 caratteri (@NotBlank, @Size) → 400
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ApiError> testoNonValido(HandlerMethodValidationException ex) {
        return risposta(HttpStatus.BAD_REQUEST, "Il testo deve avere tra 1 e 1000 caratteri");
    }

    // Piper o ffmpeg non funzionano → 503: il servizio c'e', ma la voce adesso non e' disponibile
    @ExceptionHandler(SintesiException.class)
    public ResponseEntity<ApiError> voceNonDisponibile(SintesiException ex) {
        log.error("Sintesi fallita: {}", ex.getMessage(), ex);
        return risposta(HttpStatus.SERVICE_UNAVAILABLE, "La voce narrante non è disponibile in questo momento");
    }

    // Una voce registrata non aggiunta: lo stato e il messaggio li decide chi lancia l'eccezione
    // (400 registrazione non valida, 409 nome gia' usato, 413 troppo grande, 503 Chatterbox o ffmpeg)
    @ExceptionHandler(NuovaVoceException.class)
    public ResponseEntity<ApiError> nuovaVoceRifiutata(NuovaVoceException ex) {
        if (ex.getStatus().is5xxServerError()) {
            log.error("Voce nuova non aggiunta: {}", ex.getMessage(), ex);
        } else {
            log.info("Voce nuova rifiutata ({}): {}", ex.getStatus().value(), ex.getMessage());
        }
        return risposta(ex.getStatus(), ex.getMessage());
    }

    // Registrazione oltre i 15 MB (spring.servlet.multipart.max-file-size) → 413:
    // la ferma Spring prima del controller
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> registrazioneTroppoGrande(MaxUploadSizeExceededException ex) {
        return risposta(HttpStatus.CONTENT_TOO_LARGE, "La registrazione è troppo grande (al massimo 15 MB)");
    }

    // Multipart rovinato o richiesta che non e' multipart → 400
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiError> multipartNonValido(MultipartException ex) {
        return risposta(HttpStatus.BAD_REQUEST, "La registrazione non è arrivata correttamente");
    }

    // Errori di chi chiama che Spring riconosce da solo: senza questi gestori finirebbero
    // nel gestore generico qui sotto e diventerebbero 500, con lo stack trace nel log come un guasto

    // Tipo di contenuto sbagliato (es. JSON su POST /api/voce/voci, che vuole multipart) → 415
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> tipoNonSupportato(HttpMediaTypeNotSupportedException ex) {
        return risposta(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Formato della richiesta non supportato", ex);
    }

    // Metodo sbagliato (es. DELETE /api/voce/voci) → 405, con l'intestazione Allow (i metodi ammessi)
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiError> metodoNonAmmesso(HttpRequestMethodNotSupportedException ex) {
        return risposta(HttpStatus.METHOD_NOT_ALLOWED, "Operazione non ammessa su questo indirizzo", ex);
    }

    // Indirizzo che non esiste (es. /api/voce/inesistente) → 404
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> indirizzoInesistente(NoResourceFoundException ex) {
        return risposta(HttpStatus.NOT_FOUND, "Indirizzo non trovato", ex);
    }

    // Qualsiasi altro errore → 500
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> erroreGenerico(Exception ex) {
        log.error("Errore imprevisto", ex);
        return risposta(HttpStatus.INTERNAL_SERVER_ERROR, "Errore interno del server");
    }

    // Come risposta(), ma con le intestazioni che Spring prepara per quell'errore (es. Allow per il 405)
    private ResponseEntity<ApiError> risposta(HttpStatus status, String message, ErrorResponse ex) {
        log.info("Richiesta rifiutata ({}): {}", status.value(), ex.getBody().getDetail());
        return ResponseEntity.status(status)
                .headers(ex.getHeaders())
                .body(new ApiError(status.value(), message, LocalDateTime.now()));
    }

    private ResponseEntity<ApiError> risposta(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(new ApiError(status.value(), message, LocalDateTime.now()));
    }
}