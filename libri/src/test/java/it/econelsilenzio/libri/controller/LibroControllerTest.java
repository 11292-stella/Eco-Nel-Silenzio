package it.econelsilenzio.libri.controller;

import it.econelsilenzio.libri.dto.PaginaDto;
import it.econelsilenzio.libri.exception.NotFoundException;
import it.econelsilenzio.libri.model.Libro;
import it.econelsilenzio.libri.service.LibroService;
import it.econelsilenzio.libri.service.PreparazioneAudioService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// Carica solo il controller (+ l'handler delle eccezioni), niente database
@WebMvcTest(LibroController.class)
class LibroControllerTest {

    @Autowired
    private MockMvc mockMvc;          // "browser finto" che chiama le API

    @MockitoBean
    private LibroService libroService; // service finto: decidiamo noi cosa risponde

    @MockitoBean
    private PreparazioneAudioService preparazioneAudioService; // finto: niente RabbitMQ nei test del controller

    @Test
    @DisplayName("POST /api/libri con un PDF → 201 e il riepilogo del libro")
    void caricaPdf() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "racconto.pdf", "application/pdf", "contenuto finto".getBytes());

        when(libroService.carica(eq("Rosso Malpelo"), eq("racconto.pdf"), any()))
                .thenReturn(libroFinto(1L, "Rosso Malpelo", 12));

        mockMvc.perform(multipart("/api/libri")
                        .file(file)
                        .param("titolo", "Rosso Malpelo"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.titolo").value("Rosso Malpelo"))
                .andExpect(jsonPath("$.numeroPagine").value(12));
    }

    @Test
    @DisplayName("POST /api/libri con file vuoto → 400 e il service non viene chiamato")
    void fileVuoto() throws Exception {
        MockMultipartFile vuoto = new MockMultipartFile(
                "file", "racconto.pdf", "application/pdf", new byte[0]);

        mockMvc.perform(multipart("/api/libri").file(vuoto))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Il file è vuoto"))
                .andExpect(jsonPath("$.dataErrore").exists());

        verifyNoInteractions(libroService);
    }

    @Test
    @DisplayName("POST /api/libri con un file non PDF → 400")
    void fileNonPdf() throws Exception {
        MockMultipartFile testo = new MockMultipartFile(
                "file", "appunti.txt", "text/plain", "ciao".getBytes());

        mockMvc.perform(multipart("/api/libri").file(testo))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Il file deve essere un PDF"));

        verifyNoInteractions(libroService);
    }

    @Test
    @DisplayName("GET di una pagina esistente → 200 con le frasi in ordine e preparazione della pagina dopo")
    void paginaEsistente() throws Exception {
        PaginaDto pagina = new PaginaDto(1L, 3, 42, List.of(
                new PaginaDto.FraseDto(1, "Era una notte buia."),
                new PaginaDto.FraseDto(2, "Il sig. Rossi tornò a casa!")));

        when(libroService.pagina(1L, 3)).thenReturn(pagina);

        mockMvc.perform(get("/api/libri/1/pagine/3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.numero").value(3))
                .andExpect(jsonPath("$.totalePagine").value(42))
                .andExpect(jsonPath("$.frasi.length()").value(2))
                .andExpect(jsonPath("$.frasi[1].testo").value("Il sig. Rossi tornò a casa!"));

        // Fase 3: aperta la pagina 3, si chiede di preparare l'audio delle successive
        verify(preparazioneAudioService).preparaDopo(1L, 3, null);
    }

    // --- V4: la voce scelta dal lettore ---

    @Test
    @DisplayName("GET di una pagina con ?voce=stella → 200 e la pagina dopo si prepara con la voce stella")
    void paginaConVoce() throws Exception {
        when(libroService.pagina(1L, 3)).thenReturn(paginaDiProva());

        mockMvc.perform(get("/api/libri/1/pagine/3").param("voce", "stella"))
                .andExpect(status().isOk());

        verify(preparazioneAudioService).preparaDopo(1L, 3, "stella");
    }

    @ParameterizedTest(name = "voce [{0}] → come se mancasse")
    @ValueSource(strings = {"", "   "})
    @DisplayName("GET con ?voce vuota → 200 e preparazione senza voce (decide il servizio voce)")
    void paginaConVoceVuota(String voce) throws Exception {
        when(libroService.pagina(1L, 3)).thenReturn(paginaDiProva());

        mockMvc.perform(get("/api/libri/1/pagine/3").param("voce", voce))
                .andExpect(status().isOk());

        verify(preparazioneAudioService).preparaDopo(1L, 3, null);
    }

    @ParameterizedTest(name = "voce [{0}] → niente preparazione")
    @ValueSource(strings = {"../stella", "Stella", "stella giuseppe", "abcdefghijklmnopqrstuvwxyz12345"})
    @DisplayName("GET con un nome di voce non valido → la pagina arriva lo stesso (200), ma niente in coda")
    void paginaConVoceNonValida(String voce) throws Exception {
        when(libroService.pagina(1L, 3)).thenReturn(paginaDiProva());

        mockMvc.perform(get("/api/libri/1/pagine/3").param("voce", voce))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.numero").value(3));

        verifyNoInteractions(preparazioneAudioService);
    }

    private PaginaDto paginaDiProva() {
        return new PaginaDto(1L, 3, 42, List.of(new PaginaDto.FraseDto(1, "Era una notte buia.")));
    }

    @Test
    @DisplayName("GET di una pagina inesistente → 404 con ApiError e niente in coda")
    void paginaInesistente() throws Exception {
        when(libroService.pagina(1L, 99))
                .thenThrow(new NotFoundException("Pagina 99 del libro 1 non trovata"));

        mockMvc.perform(get("/api/libri/1/pagine/99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Pagina 99 del libro 1 non trovata"));

        // pagina sbagliata: non si prepara niente
        verifyNoInteractions(preparazioneAudioService);
    }

    @Test
    @DisplayName("GET con un id non numerico → 400 (non 500) e nessun service viene chiamato")
    void idNonNumerico() throws Exception {
        mockMvc.perform(get("/api/libri/abc/pagine/2"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message")
                        .value("Il parametro 'id' non è valido: deve essere un numero"));

        verifyNoInteractions(libroService, preparazioneAudioService);
    }

    @Test
    @DisplayName("GET con un numero di pagina non numerico → 400 che indica il parametro 'numero'")
    void numeroPaginaNonNumerico() throws Exception {
        mockMvc.perform(get("/api/libri/5/pagine/xyz"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value("Il parametro 'numero' non è valido: deve essere un numero"));

        verifyNoInteractions(libroService, preparazioneAudioService);
    }

    // --- Passo 44: DELETE /api/libri/{id} ---

    @Test
    @DisplayName("DELETE /api/libri/5 → 204 senza corpo e il service cancella il libro 5")
    void eliminaLibro() throws Exception {
        mockMvc.perform(delete("/api/libri/5"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        verify(libroService).elimina(5L);
    }

    @Test
    @DisplayName("DELETE di un libro che non esiste → 404 con il messaggio")
    void eliminaLibroInesistente() throws Exception {
        doThrow(new NotFoundException("Libro 99 non trovato"))
                .when(libroService).elimina(99L);

        mockMvc.perform(delete("/api/libri/99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Libro 99 non trovato"));
    }

    @Test
    @DisplayName("DELETE con un id non numerico → 400 e il service non viene chiamato")
    void eliminaIdNonNumerico() throws Exception {
        mockMvc.perform(delete("/api/libri/abc"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(libroService);
    }

    // Un Libro già "salvato", come lo restituirebbe il service vero
    private Libro libroFinto(Long id, String titolo, int numeroPagine) {
        Libro libro = new Libro();
        libro.setId(id);
        libro.setTitolo(titolo);
        libro.setNomeFile("racconto.pdf");
        libro.setNumeroPagine(numeroPagine);
        libro.setDataCaricamento(LocalDateTime.now());
        return libro;
    }
}