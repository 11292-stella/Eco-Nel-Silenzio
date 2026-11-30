# 🐇 RabbitMQ – guida pratica (Eco nel Silenzio, Fase 3)

> Quaderno personale, come `ECO_NEL_SILENZIO_PIANO.md`.
> Le immagini stanno nella cartella `img/` accanto a questo file.

---

## 1. Cos'è, in una frase

RabbitMQ è un **ufficio postale tra i servizi**: chi deve chiedere qualcosa **lascia un messaggio in una coda** e torna subito al suo lavoro; un altro servizio prende i messaggi dalla coda e li lavora quando può.

| Senza RabbitMQ (HTTP) | Con RabbitMQ |
|---|---|
| chi chiama **aspetta** la risposta | chi manda **non aspetta** |
| se l'altro servizio è spento → errore, la richiesta è persa | se l'altro servizio è spento → il messaggio **resta in coda** |
| chi chiama deve sapere **chi** risponde e dove | chi manda conosce solo l'**exchange** (disaccoppiamento) |

---

## 2. I pezzi

| Pezzo | Cos'è | In Eco nel Silenzio |
|---|---|---|
| **Producer** | chi manda il messaggio | `libri` |
| **Exchange** | lo smistatore: riceve il messaggio e decide in quale coda va | `eco.voce` |
| **Routing key** | l'"etichetta" del messaggio, usata dall'exchange per smistare | `prepara` |
| **Binding** | la regola "dall'exchange X, i messaggi con etichetta Y vanno nella coda Z" | `eco.voce` + `prepara` → `voce.preparazione` |
| **Queue** (coda) | la cassetta dove i messaggi aspettano | `voce.preparazione` |
| **Consumer** | chi legge e lavora i messaggi | `voce` |
| **Ack** | la ricevuta: "fatto, puoi cancellarlo" | se `voce` cade a metà, il messaggio non è perso |

```
producer ──messaggio + routing key──▶ [EXCHANGE] ──binding──▶ [CODA] ──▶ consumer
                                                                  ▲          │
                                                                  └── ack ───┘  (solo dopo l'ack il messaggio sparisce)
```

---

## 3. Il flusso in Eco nel Silenzio

```
Frontend apre la pagina 3
        │  GET /api/libri/5/pagine/3
        ▼
     libri ──risponde subito con la pagina 3──▶ frontend
        │
        │  e intanto pubblica un messaggio per ogni frase della pagina 4:
        │  { "testo": "Era una notte buia..." }
        ▼
  [exchange eco.voce] ──prepara──▶ [coda voce.preparazione]
                                           │
                                           ▼
                        voce (consumer), UNA frase alla volta
                        → Piper → ffmpeg → mp3 in cache

Il lettore arriva alla pagina 4 → GET /api/voce/sintesi trova l'mp3 GIÀ in cache
```

**Perché funziona senza collegare niente:** il nome dell'mp3 in cache si calcola da *testo + impostazioni*.
La frase generata in background e quella chiesta dal frontend hanno **lo stesso nome** → la seconda è un "cache hit".

**Perché una frase alla volta:** Piper è uno solo. Se `voce` lavorasse 20 frasi in parallelo, la frase che il lettore sta aspettando *adesso* resterebbe in fila dietro a quelle in anticipo.

---

## 4. Avviare RabbitMQ in Docker

Da un terminale qualsiasi (la cartella non conta: l'immagine si scarica già pronta, non c'è un Dockerfile da costruire):

```bash
docker run -d --name eco-rabbitmq -p 5672:5672 -p 15672:15672 --restart unless-stopped rabbitmq:4-management
```

| Parte | Cosa fa |
|---|---|
| `-d` | in background, il terminale resta libero |
| `--name eco-rabbitmq` | il nome del container (come `eco-piper`) |
| `-p 5672:5672` | la porta dove i servizi Spring mandano e leggono i messaggi (protocollo **AMQP**) |
| `-p 15672:15672` | il **pannello web** di gestione |
| `--restart unless-stopped` | riparte da solo quando si apre Docker Desktop |
| `rabbitmq:4-management` | RabbitMQ 4 con il pannello web incluso |

Comandi utili:
```bash
docker logs eco-rabbitmq      # cosa sta facendo
docker stop eco-rabbitmq      # ferma
docker start eco-rabbitmq     # riavvia
```

**Pannello:** http://localhost:15672 → utente `guest`, password `guest` (funziona solo da `localhost`).

---

## 5. Usare il pannello web (prova a mano, senza codice)

### 5.1 Creare una coda e mandare un messaggio
1. Tab **Queues and Streams** → in fondo *Add a new queue* → Name `prova` → **Add queue**.
2. Nella tabella, clic sul **nome** della coda (`prova`) → si apre la pagina della singola coda.
3. Sezione **Publish message** (clic sul triangolino ▸) → Payload `ciao` → **Publish message**.

Tornando all'elenco delle code:

![Elenco delle code: la coda prova con 1 messaggio Ready](img/rabbitmq-01-elenco-code.png)

| Colonna | Valore | Significato |
|---|---|---|
| **Features: D** | Durable | la **coda** sopravvive al riavvio di RabbitMQ |
| **State** | running | la coda è attiva |
| **Ready** | 1 | messaggi che **aspettano** un consumer |
| **Unacked** | 0 | messaggi consegnati ma **non ancora confermati** (ack) |
| **Total** | 1 | Ready + Unacked |

> 💡 *Get messages* **non** è in questa pagina: sta nella pagina della **singola coda** (clic sul nome).

### 5.2 Leggere un messaggio (Get messages)
Nella pagina della coda → sezione **Get messages** → **Get Message(s)**.

![Get messages: il messaggio ciao con exchange, routing key e proprietà](img/rabbitmq-02-get-message.png)

| Campo | Valore | Significato |
|---|---|---|
| **Exchange** | `(AMQP default)` | non è stato scelto un exchange → quello **predefinito**, che manda il messaggio alla coda **con lo stesso nome della routing key** |
| **Routing Key** | `prova` | l'etichetta, qui uguale al nome della coda |
| **Redelivered** | `○` | prima consegna |
| **delivery_mode** | `1` | messaggio **non persistente**: se RabbitMQ si riavvia va perso, anche se la coda è Durable. Con `2` viene salvato su disco. **Spring manda già i messaggi con `2`** |
| **Payload** | `ciao` (4 bytes) | il contenuto. Nel progetto sarà un JSON: `{"testo":"..."}` |

**Ack Mode** (la tendina in alto):
| Modalità | Cosa succede al messaggio letto |
|---|---|
| *Nack message requeue true* (predefinita) | **torna in coda**: lo guardi senza consumarlo |
| *Automatic ack* | **sparisce**: è stato consumato |
| *Reject requeue false* | sparisce (o va nella dead letter, se configurata) |

### 5.3 Il messaggio torna indietro: Redelivered
Secondo clic su **Get Message(s)** → stesso `ciao`, ma con **Redelivered ●**.

![Redelivered pieno e sezione Delete aperta](img/rabbitmq-03-redelivered-delete.png)

➡️ È esattamente quello che farà `voce`: se il consumer va in **errore senza ack**, RabbitMQ **rimette il messaggio in coda** e lo segna come "già consegnato una volta". Nessun messaggio perso.

### 5.4 Pulizia
| Sezione | Cosa fa |
|---|---|
| **Purge** → Purge Messages | svuota la coda (la coda resta) |
| **Delete** → Delete Queue | elimina la coda con i messaggi |
| **Move messages** | sposta i messaggi in un'altra coda (serve il plugin shovel) |

---

## 6. 🐞 Il caso del "doppio RabbitMQ" (25/11)

### Il sintomo
Il log di `libri` diceva che tutto era andato bene:
```
INFO 263792 --- [libri] [task-1] PreparazioneAudioService : Libro 10, aperta pagina 1: 34 frasi mandate in coda per voce
```
…ma nel pannello l'exchange `eco.voce` **non c'era**:

![Gli exchange: eco.voce manca](img/rabbitmq-04-exchange-mancante.png)

…e le connessioni erano **zero**:

![Connections: nessuna connessione](img/rabbitmq-05-zero-connessioni.png)

### Il ragionamento
- Se `libri` non avesse trovato **nessun** RabbitMQ, sarebbe partito il nostro `log.warn` (`AmqpException`). Invece niente errori.
- Quindi su `127.0.0.1:5672` **ha risposto qualcun altro**.

### La prova: `netstat` e il PID
```powershell
Get-Service *rabbit*                 # → Running  RabbitMQ   (un vecchio RabbitMQ installato su Windows!)
netstat -ano | findstr :5672         # chi ascolta sulla porta, con il PID (ultima colonna)
```
![netstat: due RabbitMQ sulla stessa porta](img/rabbitmq-06-netstat-due-broker.png)

| PID | Chi è | Indizio |
|---|---|---|
| **5748** | il **vecchio RabbitMQ di Windows** | ascolta su `0.0.0.0:5672` (IPv4) |
| **263792** | **`libri`** | lo stesso numero del log: `INFO 263792 --- [libri]` |
| 231844, 237020 | Docker (`eco-rabbitmq`) | ascolta anche su `[::1]` = `localhost` in IPv6 |

La riga `127.0.0.1:56829 ↔ 127.0.0.1:5672 ESTABLISHED` tra **263792** e **5748** = `libri` era collegato al RabbitMQ **sbagliato**.

| Chi | Indirizzo | Chi rispondeva |
|---|---|---|
| io, dal browser | `localhost:15672` → IPv6 | il container Docker |
| `libri` | `127.0.0.1:5672` → IPv4 | il vecchio RabbitMQ di Windows |

### La soluzione (PowerShell **come amministratore**)
```powershell
Stop-Service RabbitMQ
Set-Service RabbitMQ -StartupType Disabled      # non riparte piu' con il PC
netstat -ano | findstr :5672                     # controllo: il PID 5748 non c'e' piu'
```
Poi **Rerun** di `libri` (il vecchio collegamento restava aperto).
⚠️ Senza "Esegui come amministratore" → *Accesso negato*. Da amministratore il percorso è `C:\WINDOWS\system32` e il titolo della finestra comincia con **"Amministratore:"**.

### Le lezioni
- **`convertAndSend` non aspetta conferme**: "mandate" vuol dire *partite*, non *arrivate*. Per avere la "raccomandata" servono le **publisher confirms**.
- **Fidarsi dei log, ma verificare dall'altra parte** (il pannello del broker).
- **`netstat -ano` + PID** dice sempre chi c'è davvero dietro una porta.

---

## 7. Il codice

### 7.1 `libri` (producer)

📄 `application.properties`
```properties
spring.rabbitmq.host=127.0.0.1
spring.rabbitmq.port=5672
spring.rabbitmq.username=guest
spring.rabbitmq.password=guest

eco.preparazione.exchange=eco.voce
eco.preparazione.routing-key=prepara
eco.preparazione.pagine-avanti=1
```

📄 `config/RabbitConfig.java` – l'exchange e il formato JSON
```java
@Bean
public DirectExchange exchangePreparazione(PreparazioneProperties props) {
    return ExchangeBuilder.directExchange(props.exchange()).durable(true).build();
}

@Bean
public MessageConverter convertitoreJson() {
    return new JacksonJsonMessageConverter();      // Jackson 3 (Spring Boot 4)
}
```

📄 `messaggi/FraseDaPreparare.java` – il contratto
```java
public record FraseDaPreparare(Long libroId, int pagina, String testo) {}
```

📄 `service/PreparazioneAudioService.java` – il cuore
```java
@Async                               // la GET della pagina non aspetta (serve @EnableAsync)
@Transactional(readOnly = true)      // frasi e' LAZY
public void preparaDopo(Long libroId, int numero) {
    int inviate = 0;
    try {
        for (int n = numero + 1; n <= numero + props.pagineAvanti(); n++) {
            Optional<Pagina> pagina = paginaRepository.findByLibroIdAndNumero(libroId, n);
            if (pagina.isEmpty()) break;                       // fine del libro
            for (Frase frase : pagina.get().getFrasi()) {      // gia' in ordine (@OrderBy)
                rabbitTemplate.convertAndSend(props.exchange(), props.routingKey(),
                        new FraseDaPreparare(libroId, n, frase.getTesto()));
                inviate++;
            }
        }
        log.info("Libro {}, aperta pagina {}: {} frasi mandate in coda per voce", libroId, numero, inviate);
    } catch (AmqpException e) {
        log.warn("Preparazione in anticipo non riuscita ...");  // la lettura funziona lo stesso
    }
}
```

📄 `controller/LibroController.java`
```java
@GetMapping("/{id}/pagine/{numero}")
public PaginaDto pagina(@PathVariable Long id, @PathVariable int numero) {
    PaginaDto pagina = libroService.pagina(id, numero);      // 404 se non esiste: si ferma qui
    preparazioneAudioService.preparaDopo(id, numero);         // @Async: non aspetta
    return pagina;
}
```
Nel log il thread si chiama **`task-1`, `task-2`…** (non `http-nio-...`): è la prova che `@Async` funziona.

### 7.2 `voce` (consumer)

📄 `application.properties`
```properties
spring.rabbitmq.host=127.0.0.1
# ... port, username, password come in libri

spring.rabbitmq.listener.simple.concurrency=1          # un solo thread legge
spring.rabbitmq.listener.simple.max-concurrency=1
spring.rabbitmq.listener.simple.prefetch=1             # un messaggio alla volta
spring.rabbitmq.listener.simple.default-requeue-rejected=false   # niente giro infinito

eco.preparazione.coda=voce.preparazione
eco.preparazione.exchange=eco.voce
eco.preparazione.routing-key=prepara
```

📄 `config/RabbitConfig.java` – coda, exchange, binding
```java
@Bean
public Queue codaPreparazione(PreparazioneProperties props) {
    return QueueBuilder.durable(props.coda()).build();
}

@Bean
public DirectExchange exchangePreparazione(PreparazioneProperties props) {
    return ExchangeBuilder.directExchange(props.exchange()).durable(true).build();
}

@Bean
public Binding bindingPreparazione(Queue codaPreparazione, DirectExchange exchangePreparazione,
                                   PreparazioneProperties props) {
    return BindingBuilder.bind(codaPreparazione).to(exchangePreparazione).with(props.routingKey());
}

@Bean
public MessageConverter convertitoreJson() {
    return new JacksonJsonMessageConverter();
}
```

📄 `messaggi/PreparazioneListener.java`
```java
@RabbitListener(queues = "${eco.preparazione.coda}")
public void prepara(FraseDaPreparare frase) {            // il record di VOCE, non quello di libri
    String testo = frase.testo() == null ? "" : frase.testo().trim();   // trim come nel controller → stessa cache
    if (testo.isEmpty() || testo.length() > MAX_CARATTERI) {
        log.warn("Frase scartata ...");
        return;                                           // ack
    }
    try {
        sintesiService.sintetizza(testo);                 // gia' in cache → niente Piper
    } catch (SintesiException e) {
        log.warn("Preparazione non riuscita ...");        // ack: non si riprova all'infinito
    }
}
```

| Regola d'oro | Perché |
|---|---|
| il metodo finisce senza eccezioni → **ack** | il messaggio sparisce dalla coda |
| eccezione + `default-requeue-rejected=false` → **scartato** | senza, tornerebbe in coda e fallirebbe all'infinito |
| il contratto è il **JSON**, non la classe Java | ogni servizio ha il suo record `FraseDaPreparare`; il `__TypeId__` di `libri` viene ignorato perché il convertitore usa il tipo del parametro del metodo |

---

## 8. Il flusso dal vivo

**Le due connessioni** (una di `libri`, una di `voce`; il nome `rabbitConnectionFactory` è quello di Spring):

![Due connessioni](img/rabbitmq-13-due-connessioni.png)

**L'exchange `eco.voce`** creato da `RabbitConfig` (`direct`, `durable: true`):

![Exchange eco.voce](img/rabbitmq-08-exchange-eco-voce.png)

**Il binding** `eco.voce` → `prepara` → `voce.preparazione` (Exchanges → `eco.voce` → ▸ Bindings → *Add binding from this exchange*):

![Binding](img/rabbitmq-09-binding.png)

**I messaggi che aspettano** (aperta pagina 2 → le 24 frasi della pagina 3 in coda, `voce` ancora spento):

![24 messaggi Ready](img/rabbitmq-10-coda-24-ready.png)

**Un messaggio vero** (Get messages, *Nack requeue true*):

![Il messaggio JSON](img/rabbitmq-11-messaggio-json.png)

| Campo | Valore | Significato |
|---|---|---|
| Exchange | `eco.voce` | il nostro smistatore (non più *AMQP default*) |
| delivery_mode | **2** | persistente: Spring lo fa da solo |
| `__TypeId__` | `it.econelsilenzio.libri.messaggi.FraseDaPreparare` | la classe di `libri`: in `voce` non esiste, e va ignorata |
| content_type | `application/json` | merito del `JacksonJsonMessageConverter` |
| Payload | `{"libroId":10,"pagina":3,"testo":"3."}` | 🐞 il numero del capitolo diventa una frase: il bug dei titoli, reso visibile dalla coda |

**`voce` acceso → la coda si svuota** (Ready 0, Unacked 0):

![Coda svuotata](img/rabbitmq-12-coda-svuotata.png)

Nel log di `voce`, sul thread del listener (`ntContainer#0-1`), una frase dopo l'altra:
```
[ntContainer#0-1] SintesiService : Audio generato in 177 ms (Piper 92 ms, ffmpeg 85 ms, 35 caratteri): 4aa80e08....mp3
[ntContainer#0-1] SintesiService : Audio generato in 117 ms (Piper 33 ms, ffmpeg 84 ms, 8 caratteri): 90b2eacd....mp3
```
Poi, arrivati alla pagina 3 nel frontend, le richieste `[nio-8082-exec-1]` **non** generano niente: l'audio era già in cache. ✅

---

## 9. I test

| Servizio | Classe | Tipo | Cosa prova |
|---|---|---|---|
| `libri` | `LibroControllerTest` | MockMvc | pagina esistente → `preparaDopo(1L, 3)`; 404 e 400 → `verifyNoInteractions` |
| `libri` | `PreparazioneAudioServiceTest` (5) | Mockito | messaggi in ordine (`ArgumentCaptor`), pagine avanti, fine del libro, `break`, RabbitMQ spento |
| `voce` | `PreparazioneListenerTest` (9) | Mockito | `trim`, vuoto/null/spazi, 1000 sì / 1001 no, Piper spento |
| `voce` | `PreparazioneIntegrationTest` (3) | **Testcontainers** | contratto con `libri` (`__TypeId__` di libri), niente giro infinito, messaggio rotto non blocca la coda |

### Testcontainers (Testcontainers 2 + Spring Boot 4)
📄 `pom.xml` (test)
```xml
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-testcontainers</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>testcontainers-junit-jupiter</artifactId>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>testcontainers-rabbitmq</artifactId>
    <scope>test</scope>
</dependency>
```

📄 `TestcontainersConfiguration.java`
```java
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {
    @Bean
    @ServiceConnection                    // Spring usa porta e password di QUESTO container
    RabbitMQContainer rabbitContainer() {
        return new RabbitMQContainer(DockerImageName.parse("rabbitmq:4-management"));
    }
}
```

📄 Pubblicare "come libri", con `send` (byte così come sono, niente convertitore):
```java
MessageProperties proprieta = new MessageProperties();
proprieta.setContentType(MessageProperties.CONTENT_TYPE_JSON);
proprieta.setHeader("__TypeId__", "it.econelsilenzio.libri.messaggi.FraseDaPreparare");
rabbitTemplate.send("eco.voce", "prepara",
        new Message("{\"libroId\":5,\"pagina\":4,\"testo\":\"Uno.\"}".getBytes(UTF_8), proprieta));
```

📄 Aspettare un altro thread con Mockito:
```java
verify(sintesiService, timeout(5000)).sintetizza("Uno.");          // FINO A 5 s: si ferma appena arriva
verify(sintesiService, after(2000).times(1)).sintetizza("Uno.");   // SEMPRE 2 s: per provare che NON succede altro
amqpAdmin.getQueueInfo("voce.preparazione").getMessageCount();     // long (non int!)
```

🧪 **I test sanno fallire?**
| Modifica | Diventa rosso |
|---|---|
| commento `preparaDopo` nel controller | `paginaEsistente` |
| `preparaDopo` prima di `libroService.pagina` | `paginaInesistente` |
| `break` → `continue` | `siFermaAFineLibro` |
| tolto il `try/catch` nel service di libri | `rabbitSpento` |
| tolto `.trim()` nel listener | `testoSenzaSpazi` |
| `>` → `>=` nel listener | `testoAlLimite` |
| routing key `preparaX` in voce | `messaggioDiLibri` |
| tolti `default-requeue-rejected=false` e il `try/catch` del listener | `piperSpentoNessunGiroInfinito` |

---

## 10. Prove da QA (a mano)
- ✅ `voce` spento → apro una pagina → *Ready* sale e **resta** → riaccendo `voce` → *Ready* scende a 0. (I messaggi aspettano.)
- ✅ Aperta una pagina → arrivato alla pagina dopo, nel log di `voce` nessun "Audio generato" (cache).
- ⏳ Piper spento (`docker stop eco-piper`) → nel log di `voce` dei `warn`, la coda si svuota comunque, nessun giro infinito.
- ⏳ RabbitMQ spento (`docker stop eco-rabbitmq`) → la lettura funziona lo stesso; nel log di `libri` il `warn` della preparazione.

---

## 11. Parole da colloquio
- **Asincrono / disaccoppiato**: il producer non sa chi consuma e non aspetta. `libri` non sa nemmeno che `voce` esiste.
- **At-least-once**: un messaggio può arrivare **più di una volta** (Redelivered) → il consumer deve essere **idempotente**. Il nostro lo è: rigenerare una frase già in cache non fa niente.
- **Durable + persistent**: coda durable *e* messaggio `delivery_mode 2` → sopravvivono al riavvio.
- **Prefetch / concurrency = 1**: un messaggio alla volta, per non intasare Piper mentre il lettore ascolta.
- **Poison message**: un messaggio rotto non deve bloccare la coda → scartato (provato nel test).
- **Dead letter queue** (prossimo passo possibile): dove parcheggiare i messaggi falliti invece di scartarli.
- **Publisher confirms** (prossimo passo possibile): la "raccomandata" del producer.
- **Contratto tra servizi = JSON**, non una classe Java condivisa.
- 🐞 **Storia**: *"il log diceva OK, il pannello diceva zero connessioni: due broker sulla stessa porta (uno vecchio su Windows in IPv4, quello in Docker in IPv6). Trovato con `netstat -ano` confrontando il PID con quello del log."*
