package it.econelsilenzio.voce.controller;

import it.econelsilenzio.voce.service.VociService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/*
 * Test del controller dell'elenco delle voci: carica solo il controller, VociService e' finto.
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
}
