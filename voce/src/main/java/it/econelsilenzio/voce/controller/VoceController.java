package it.econelsilenzio.voce.controller;

import it.econelsilenzio.voce.service.SintesiService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.time.Duration;

// Niente @Validated: @NotBlank, @Size e @Pattern li controlla Spring MVC da solo e lancia
// HandlerMethodValidationException, che il GestoreErrori trasforma in 400.
// Con @Validated arrivava ConstraintViolationException → 500 (bug trovato da VoceControllerTest)
@RestController
@RequestMapping("/api/voce")
@RequiredArgsConstructor
public class VoceController {

    private final SintesiService sintesiService;

    /**
     * La frase letta ad alta voce, come file mp3.
     * Esempi:
     *   GET /api/voce/sintesi?testo=C'era una volta un piccolo porto              (la voce dei properties)
     *   GET /api/voce/sintesi?testo=C'era una volta un piccolo porto&voce=stella  (una voce clonata)
     *   GET /api/voce/sintesi?testo=C'era una volta un piccolo porto&voce=riccardo (Piper)
     */
    @GetMapping("/sintesi")
    public ResponseEntity<Resource> sintesi(
            @RequestParam @NotBlank @Size(max = 1000) String testo,
            // facoltativa; se c'e', solo minuscole, numeri, - e _ (come i nomi dei campioni): niente "..", "/"
            @RequestParam(required = false) @Pattern(regexp = "[a-z0-9_-]{1,30}") String voce) {

        Path mp3 = sintesiService.sintetizza(testo.strip(), voce);

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("audio/mpeg"))
                // la stessa frase con la stessa voce da' sempre lo stesso audio: il browser puo' tenerlo per un giorno
                // (la voce e' nell'indirizzo, quindi voci diverse hanno indirizzi diversi)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(1)))
                .body(new FileSystemResource(mp3));
    }
}