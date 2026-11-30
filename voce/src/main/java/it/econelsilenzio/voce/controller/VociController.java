package it.econelsilenzio.voce.controller;

import it.econelsilenzio.voce.service.VociService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Le voci che il lettore puo' scegliere nella plancia.
 * Esempio: GET /api/voce/voci
 *   {"voci":[{"nome":"riccardo","titolo":"Riccardo","clonata":false}, ...], "predefinita":"giuseppe"}
 */
@RestController
@RequestMapping("/api/voce")
@RequiredArgsConstructor
public class VociController {

    private final VociService vociService;

    @GetMapping("/voci")
    public ResponseEntity<VociService.ElencoVoci> voci() {
        return ResponseEntity.ok()
                // niente cache nel browser: se accendo o spengo Chatterbox, l'elenco deve cambiare subito
                .cacheControl(CacheControl.noStore())
                .body(vociService.voci());
    }
}
