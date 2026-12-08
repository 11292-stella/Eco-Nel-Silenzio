package it.econelsilenzio.voce.controller;

import it.econelsilenzio.voce.service.NuovaVoceException;
import it.econelsilenzio.voce.service.NuovaVoceService;
import it.econelsilenzio.voce.service.VociService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/*
 * Test del controller delle voci: carica solo il controller (e GestoreErrori),
 * VociService e NuovaVoceService sono finti.
 *   GET  /api/voce/voci   l'elenco per la plancia
 *   POST /api/voce/voci   una voce registrata dal browser (multipart nome + registrazione)
 *
 * Avvio (dalla cartella voce):
 *   .\mvnw test -Dtest=VociControllerTest     solo questa classe
 *   .\mvnw test                               tutti i test di voce
 */
@WebMvcTest(VociController.class)
class VociControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private VociService vociService;

    // serve al costruttore del controller (POST /api/voce/voci)
    @MockitoBean
    private NuovaVoceService nuovaVoceService;

    @Test
    @DisplayName("GET /api/voce/voci → 200, JSON con le voci in ordine e la predefinita, niente cache")
    void elencoVoci() throws Exception {
        when(vociService.voci()).thenReturn(new VociService.ElencoVoci(
                List.of(new VociService.Voce("riccardo", "Riccardo", false),
                        new VociService.Voce("giuseppe", "Giuseppe", true)),
                "giuseppe"));

        mockMvc.perform(get("/api/voce/voci"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.voci.length()").value(2))
                .andExpect(jsonPath("$.voci[0].nome").value("riccardo"))
                .andExpect(jsonPath("$.voci[0].titolo").value("Riccardo"))
                .andExpect(jsonPath("$.voci[0].clonata").value(false))
                .andExpect(jsonPath("$.voci[1].nome").value("giuseppe"))
                .andExpect(jsonPath("$.voci[1].clonata").value(true))
                .andExpect(jsonPath("$.predefinita").value("giuseppe"));
    }

    @Test
    @DisplayName("solo Riccardo (Chatterbox spento) → 200 con una voce sola")
    void soloRiccardo() throws Exception {
        when(vociService.voci()).thenReturn(new VociService.ElencoVoci(
                List.of(new VociService.Voce("riccardo", "Riccardo", false)),
                "riccardo"));

        mockMvc.perform(get("/api/voce/voci"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voci.length()").value(1))
                .andExpect(jsonPath("$.predefinita").value("riccardo"));
    }

    // --- POST /api/voce/voci ---

    private static final MockMultipartFile REGISTRAZIONE =
            new MockMultipartFile("registrazione", "voce.webm", "audio/webm", new byte[]{1, 2, 3});

    @Test
    @DisplayName("POST con nome e registrazione → 201 con id e titolo; il service riceve proprio quei dati")
    void voceAggiunta() throws Exception {
        when(nuovaVoceService.aggiungi(eq("Maria Rossì"), any(MultipartFile.class)))
                .thenReturn(new NuovaVoceService.VoceAggiunta("maria-rossi", "Maria Rossì"));

        mockMvc.perform(multipart("/api/voce/voci").file(REGISTRAZIONE).param("nome", "Maria Rossì"))
                .andExpect(status().isCreated())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.nome").value("maria-rossi"))
                .andExpect(jsonPath("$.titolo").value("Maria Rossì"));

        verify(nuovaVoceService).aggiungi(eq("Maria Rossì"),
                argThat(file -> file != null && file.getSize() == 3 && "voce.webm".equals(file.getOriginalFilename())));
    }

    @Test
    @DisplayName("POST senza nome e senza registrazione → arriva al service (null, null): il messaggio e' il suo, non \"Manca il testo da leggere\"")
    void campiMancanti() throws Exception {
        when(nuovaVoceService.aggiungi(isNull(), isNull()))
                .thenThrow(new NuovaVoceException(HttpStatus.BAD_REQUEST, "Manca il nome della voce"));

        mockMvc.perform(multipart("/api/voce/voci"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Manca il nome della voce"))
                .andExpect(jsonPath("$.dataErrore").exists());
    }

    @Test
    @DisplayName("nome gia' usato (NuovaVoceException 409) → 409 con il messaggio dell'eccezione")
    void nomeGiaUsato() throws Exception {
        when(nuovaVoceService.aggiungi(any(), any()))
                .thenThrow(new NuovaVoceException(HttpStatus.CONFLICT, "Esiste gia' una voce con questo nome: stella"));

        mockMvc.perform(multipart("/api/voce/voci").file(REGISTRAZIONE).param("nome", "Stella"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.message").value("Esiste gia' una voce con questo nome: stella"));
    }

    @Test
    @DisplayName("Chatterbox non disponibile (NuovaVoceException 503) → 503")
    void chatterboxNonDisponibile() throws Exception {
        when(nuovaVoceService.aggiungi(any(), any()))
                .thenThrow(new NuovaVoceException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Chatterbox non è disponibile in questo momento, riprova più tardi"));

        mockMvc.perform(multipart("/api/voce/voci").file(REGISTRAZIONE).param("nome", "Maria"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.message").value("Chatterbox non è disponibile in questo momento, riprova più tardi"));
    }

    @Test
    @DisplayName("oltre il limite di Spring (MaxUploadSizeExceededException) → 413 con un messaggio in italiano")
    void registrazioneTroppoGrande() throws Exception {
        // MockMvc non applica spring.servlet.multipart.max-file-size: simuliamo l'eccezione che lancerebbe Spring
        when(nuovaVoceService.aggiungi(any(), any()))
                .thenThrow(new MaxUploadSizeExceededException(15L * 1024 * 1024));

        mockMvc.perform(multipart("/api/voce/voci").file(REGISTRAZIONE).param("nome", "Maria"))
                .andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.status").value(413))
                .andExpect(jsonPath("$.message").value("La registrazione è troppo grande (al massimo 15 MB)"));
    }

    @Test
    @DisplayName("POST con JSON invece del multipart → 415, e il service non viene chiamato")
    void nonMultipart() throws Exception {
        mockMvc.perform(post("/api/voce/voci")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nome\":\"Maria\"}"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));

        verifyNoInteractions(nuovaVoceService);
    }

    // --- DELETE /api/voce/voci/{nome} ---

    @Test
    @DisplayName("DELETE /api/voce/voci/maria-rossi → 204 senza corpo; il service riceve l'id")
    void voceEliminata() throws Exception {
        mockMvc.perform(delete("/api/voce/voci/maria-rossi"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        verify(nuovaVoceService).elimina("maria-rossi");
    }

    @Test
    @DisplayName("DELETE della predefinita (NuovaVoceException 403) → 403 con il messaggio")
    void eliminaPredefinita() throws Exception {
        doThrow(new NuovaVoceException(HttpStatus.FORBIDDEN, "La voce 'giuseppe' non si può eliminare: è quella predefinita"))
                .when(nuovaVoceService).elimina("giuseppe");

        mockMvc.perform(delete("/api/voce/voci/giuseppe"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.message").value("La voce 'giuseppe' non si può eliminare: è quella predefinita"));
    }

    // --- errori di chi chiama riconosciuti da Spring: non devono diventare 500 ---

    @Test
    @DisplayName("DELETE /api/voce/voci → 405 con Allow: GET, POST (non 500)")
    void metodoNonAmmesso() throws Exception {
        mockMvc.perform(delete("/api/voce/voci"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("GET"), org.hamcrest.Matchers.containsString("POST"))))
                .andExpect(jsonPath("$.status").value(405));
    }

    @Test
    @DisplayName("GET /api/voce/inesistente → 404 (non 500)")
    void indirizzoInesistente() throws Exception {
        mockMvc.perform(get("/api/voce/inesistente"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }
}
