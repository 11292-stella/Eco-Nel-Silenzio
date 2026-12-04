package it.econelsilenzio.voce.service;

import com.sun.net.httpserver.HttpServer;
import it.econelsilenzio.voce.config.ChatterboxProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/*
 * Test di VociService con un CHATTERBOX FINTO (HttpServer di Java) che risponde su /voci.
 * Niente GPU, niente Python: decidiamo noi cosa risponde.
 *
 * Avvio (dalla cartella voce):
 *   .\mvnw test -Dtest=VociServiceTest     solo questa classe
 *   .\mvnw test                            tutti i test di voce
 */
class VociServiceTest {

    private HttpServer chatterboxFinto;
    private String urlSintesi;                 // come in application.properties: .../synthesize

    private final AtomicInteger chiamate = new AtomicInteger();
    private volatile int stato = 200;
    private volatile String rispostaJson = """
            {"voci":["giuseppe","predefinita","stella"],"predefinita":"giuseppe"}""";

    @BeforeEach
    void avviaChatterboxFinto() throws Exception {
        chatterboxFinto = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        chatterboxFinto.createContext("/voci", scambio -> {
            chiamate.incrementAndGet();
            byte[] risposta = rispostaJson.getBytes(StandardCharsets.UTF_8);
            scambio.getResponseHeaders().add("Content-Type", "application/json");
            scambio.sendResponseHeaders(stato, risposta.length);
            try (OutputStream out = scambio.getResponseBody()) {
                out.write(risposta);
            }
            scambio.close();
        });
        chatterboxFinto.start();
        urlSintesi = "http://127.0.0.1:" + chatterboxFinto.getAddress().getPort() + "/synthesize";
    }

    @AfterEach
    void fermaChatterboxFinto() {
        chatterboxFinto.stop(0);
    }

    @Test
    @DisplayName("Chatterbox spento nei properties → solo Riccardo, e Chatterbox non viene chiamato")
    void chatterboxSpentoNeiProperties() {
        VociService.ElencoVoci elenco = service(false, urlSintesi, "giuseppe").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::nome).containsExactly("riccardo");
        assertThat(elenco.predefinita()).isEqualTo("riccardo");
        assertThat(chiamate.get()).isZero();
    }

    @Test
    @DisplayName("Chatterbox acceso (risposta senza titoli, come un server vecchio) → Riccardo per primo, poi le voci clonate con la maiuscola, predefinita giuseppe")
    void elencoDaChatterbox() {
        VociService.ElencoVoci elenco = service(true, urlSintesi, "giuseppe").voci();

        assertThat(elenco.voci()).containsExactly(
                new VociService.Voce("riccardo", "Riccardo", false),
                new VociService.Voce("giuseppe", "Giuseppe", true),
                new VociService.Voce("stella", "Stella", true));
        assertThat(elenco.predefinita()).isEqualTo("giuseppe");
        assertThat(chiamate.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("Chatterbox non raggiungibile (server spento) → solo Riccardo")
    void chatterboxNonRaggiungibile() {
        VociService.ElencoVoci elenco = service(true, "http://127.0.0.1:1/synthesize", "giuseppe").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::nome).containsExactly("riccardo");
        assertThat(elenco.predefinita()).isEqualTo("riccardo");
    }

    @Test
    @DisplayName("Chatterbox risponde 500 → solo Riccardo")
    void chatterboxInErrore() {
        stato = 500;
        rispostaJson = "{\"errore\":\"qualcosa\"}";

        VociService.ElencoVoci elenco = service(true, urlSintesi, "giuseppe").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::nome).containsExactly("riccardo");
    }

    @Test
    @DisplayName("Chatterbox risponde con qualcosa che non e' JSON → solo Riccardo, nessuna eccezione")
    void rispostaNonJson() {
        rispostaJson = "questo non e' JSON";

        VociService.ElencoVoci elenco = service(true, urlSintesi, "giuseppe").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::nome).containsExactly("riccardo");
    }

    @Test
    @DisplayName("nomi non ammessi o doppioni di riccardo dal server → scartati")
    void nomiNonAmmessiScartati() {
        rispostaJson = """
                {"voci":["../x","Stella","stella","riccardo","stella"],"predefinita":"stella"}""";

        VociService.ElencoVoci elenco = service(true, urlSintesi, "stella").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::nome).containsExactly("riccardo", "stella");
    }

    @Test
    @DisplayName("la voce dei properties non e' caricata nel server → predefinita riccardo (e' quella che si sentirebbe)")
    void voceDeiPropertiesNonCaricata() {
        rispostaJson = """
                {"voci":["predefinita","stella"],"predefinita":"stella"}""";

        VociService.ElencoVoci elenco = service(true, urlSintesi, "giuseppe").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::nome).containsExactly("riccardo", "stella");
        assertThat(elenco.predefinita()).isEqualTo("riccardo");
    }

    // ===== I nomi da mostrare (campioni/voci.json di Chatterbox) =====

    @Test
    @DisplayName("titoli dal server → nella plancia il nome con spazi e accenti, l'id resta quello tecnico")
    void titoliDalServer() {
        rispostaJson = """
                {"voci":["giuseppe","maria-rossi","stella"],"predefinita":"giuseppe",
                 "titoli":{"giuseppe":"Giuseppe","maria-rossi":"Maria Rossì","stella":"Stella Marucelli"}}""";

        VociService.ElencoVoci elenco = service(true, urlSintesi, "giuseppe").voci();

        assertThat(elenco.voci()).containsExactly(
                new VociService.Voce("riccardo", "Riccardo", false),
                new VociService.Voce("giuseppe", "Giuseppe", true),
                new VociService.Voce("maria-rossi", "Maria Rossì", true),
                new VociService.Voce("stella", "Stella Marucelli", true));
    }

    @Test
    @DisplayName("titolo mancante, vuoto, di soli spazi, null o troppo lungo → l'id con la maiuscola; spazi ai lati tolti")
    void titoliNonValidi() {
        String lungo = "a".repeat(VociService.MAX_TITOLO + 1);
        rispostaJson = """
                {"voci":["anna","bruno","carla","dario","elena","fabio"],"predefinita":"anna",
                 "titoli":{"bruno":"","carla":"   ","dario":null,"elena":"%s","fabio":"  Fabio Neri  "}}"""
                .formatted(lungo);

        VociService.ElencoVoci elenco = service(true, urlSintesi, "anna").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::titolo)
                .containsExactly("Riccardo", "Anna", "Bruno", "Carla", "Dario", "Elena", "Fabio Neri");
    }

    @Test
    @DisplayName("un titolo per una voce che il server non ha → ignorato, non compare nessuna voce in piu'")
    void titoloSenzaVoce() {
        rispostaJson = """
                {"voci":["stella"],"predefinita":"stella","titoli":{"stella":"Stella","fantasma":"Voce Fantasma"}}""";

        VociService.ElencoVoci elenco = service(true, urlSintesi, "stella").voci();

        assertThat(elenco.voci()).extracting(VociService.Voce::nome).containsExactly("riccardo", "stella");
    }

    // ===== Metodi di supporto =====

    private VociService service(boolean attivo, String url, String voce) {
        return new VociService(new ChatterboxProperties(attivo, url, voce, 1.0, 24000));
    }
}
