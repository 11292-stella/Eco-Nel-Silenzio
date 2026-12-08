package it.econelsilenzio.voce.controller;

import it.econelsilenzio.voce.service.NuovaVoceService;
import it.econelsilenzio.voce.service.VociService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Le voci che il lettore puo' scegliere nella plancia.
 * Esempio: GET /api/voce/voci
 *   {"voci":[{"nome":"riccardo","titolo":"Riccardo","clonata":false}, ...], "predefinita":"giuseppe"}
 *
 * Una voce nuova registrata dal browser: POST /api/voce/voci (multipart)
 *   nome          = il nome da mostrare, es. "Maria Rossì"
 *   registrazione = l'audio del microfono (webm, ogg, mp4, wav...), 5-60 secondi
 *   → 201 {"nome":"maria-rossi","titolo":"Maria Rossì"}
 *   → 400 / 409 / 413 / 503 con {status, message, dataErrore} (GestoreErrori)
 *
 * Eliminare una voce registrata: DELETE /api/voce/voci/maria-rossi
 *   → 204; 400 id non valido, 403 la voce predefinita o Riccardo, 404 non c'e', 503 Chatterbox spento
 */
@RestController
@RequestMapping("/api/voce")
@RequiredArgsConstructor
public class VociController {

    private final VociService vociService;
    private final NuovaVoceService nuovaVoceService;

    @GetMapping("/voci")
    public ResponseEntity<VociService.ElencoVoci> voci() {
        return ResponseEntity.ok()
                // niente cache nel browser: se accendo o spengo Chatterbox, l'elenco deve cambiare subito
                .cacheControl(CacheControl.noStore())
                .body(vociService.voci());
    }

    // required = false: se manca un campo lo dice il service con un messaggio giusto
    // (il gestore di MissingServletRequestParameterException direbbe "Manca il testo da leggere")
    @PostMapping(value = "/voci", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<NuovaVoceService.VoceAggiunta> aggiungi(
            @RequestParam(value = "nome", required = false) String nome,
            @RequestParam(value = "registrazione", required = false) MultipartFile registrazione) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(nuovaVoceService.aggiungi(nome, registrazione));
    }

    @DeleteMapping("/voci/{nome}")
    public ResponseEntity<Void> elimina(@PathVariable String nome) {
        nuovaVoceService.elimina(nome);
        return ResponseEntity.noContent().build();
    }
}
