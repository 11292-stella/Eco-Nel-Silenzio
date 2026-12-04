package it.econelsilenzio.libri.controller;

import it.econelsilenzio.libri.dto.LibroDto;
import it.econelsilenzio.libri.dto.PaginaDto;
import it.econelsilenzio.libri.exception.ValidationException;
import it.econelsilenzio.libri.service.LibroService;
import it.econelsilenzio.libri.service.PreparazioneAudioService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

@Slf4j
@RestController
@RequestMapping("/api/libri")
@RequiredArgsConstructor
public class LibroController {

    private final LibroService libroService;
    private final PreparazioneAudioService preparazioneAudioService;

    // Il nome della voce: la stessa regola del servizio voce (niente "../", maiuscole o nomi lunghissimi)
    private static final Pattern NOME_VOCE = Pattern.compile("[a-z0-9_-]{1,30}");

    /**
     * Carica un PDF: lo divide in pagine e frasi e lo salva.
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public LibroDto carica(@RequestParam("file") MultipartFile file,
                           @RequestParam(value = "titolo", required = false) String titolo) {
        controllaPdf(file);
        try {
            return LibroDto.da(
                    libroService.carica(titolo, file.getOriginalFilename(), file.getBytes()));
        } catch (IOException e) {
            throw new ValidationException("Impossibile leggere il file caricato");
        }
    }

    /**
     * Elenco dei libri, dal più recente.
     */
    @GetMapping
    public List<LibroDto> elenco() {
        return libroService.elenco().stream()
                .map(LibroDto::da)
                .toList();
    }

    /**
     * Una pagina del libro con le sue frasi.
     * Intanto (in background) manda in coda le frasi delle pagine successive,
     * cosi' voce ne prepara l'audio prima che il lettore ci arrivi, con la voce che sta ascoltando:
     *   GET /api/libri/5/pagine/3?voce=stella
     * Senza voce decide il servizio voce. Una voce con un nome non valido NON blocca la lettura:
     * la pagina arriva lo stesso, si salta solo la preparazione (sarebbe lavoro della GPU sprecato).
     */
    @GetMapping("/{id}/pagine/{numero}")
    public PaginaDto pagina(@PathVariable Long id, @PathVariable int numero,
                            @RequestParam(required = false) String voce) {
        PaginaDto pagina = libroService.pagina(id, numero);      // 404 se non esiste: si ferma qui

        String voceScelta = (voce == null || voce.isBlank()) ? null : voce;
        if (voceScelta == null || NOME_VOCE.matcher(voceScelta).matches()) {
            preparazioneAudioService.preparaDopo(id, numero, voceScelta);   // @Async: non aspetta
        } else {
            log.warn("Libro {}, pagina {}: nome della voce non valido, niente preparazione in anticipo", id, numero);
        }
        return pagina;
    }

    // Controlli sul file prima di passarlo al service
    private void controllaPdf(MultipartFile file) {
        if (file.isEmpty()) {
            throw new ValidationException("Il file è vuoto");
        }
        String nome = file.getOriginalFilename();
        if (nome == null || !nome.toLowerCase().endsWith(".pdf")) {
            throw new ValidationException("Il file deve essere un PDF");
        }
    }

    /**
     * Cancella un libro con tutte le sue pagine e frasi.
     * 204 se lo cancella, 404 se non esiste.
     */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void elimina(@PathVariable Long id) {
        libroService.elimina(id);
    }
}