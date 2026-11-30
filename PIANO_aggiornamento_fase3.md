# Da incollare in ECO_NEL_SILENZIO_PIANO.md

> Due blocchi: il primo **sostituisce** la sezione "🚀 Per ripartire in una nuova chat",
> il secondo **sostituisce** la sezione 7 (Fase 3).
> La guida completa con codice e screenshot è in `RABBITMQ_GUIDA.md`.

---

## 🚀 Per ripartire in una nuova chat (stato al 25/11/2026)

**Eco nel Silenzio**: lettore di PDF con voce narrante, a microservizi. Monorepo in `C:\Users\stell\Desktop\ultimi progetti\Eco_Nel_Silenzio`.

| Pezzo | Stato | Porta |
|---|---|---|
| `gateway` (Spring Cloud Gateway: `/api/libri`, `/api/voce`, `/api/immagini`) | ✅ | 8080 |
| `libri` (PDF → pagine e frasi, PostgreSQL, Flyway; **producer RabbitMQ**) | ✅ 40 test | 8081 |
| `voce` (Piper + ffmpeg, cache con pulizia automatica; **consumer RabbitMQ**) | ✅ 30 test | 8082 |
| `immagini` (catalogo delle atmosfere: cartelle + `tema.json`, path traversal) | ✅ 35 test | 8083 |
| `eco-piper` (server di Piper in Docker, voce Riccardo) | ✅ | 5050 |
| `eco-rabbitmq` (RabbitMQ 4 in Docker, pannello su 15672) | ✅ 25/11 | 5672 |
| `frontend` (React + Vite, libreria + pagina di lettura, atmosfere in dissolvenza, selettore nella plancia) | ✅ | 5173 |
| Fase 3: RabbitMQ per il pre-caricamento dell'audio | ✅ 25/11 | – |
| `assistente` (Ollama), CI, Playwright | ⏳ **prossimo passo** | – |

**Ordine di avvio**: Docker Desktop (partono `eco-piper`, `eco-rabbitmq` e il Postgres di `libri`) → `LibriApplication` → `GatewayApplication` → `VoceApplication` → `ImmaginiApplication` → `npm run dev` in `frontend`.
⚠️ Dopo ogni modifica a Java o `application.properties`: **Rerun** del servizio toccato (non si aggiorna da solo).
⚠️ Il vecchio servizio Windows `RabbitMQ` è **disabilitato**: se un giorno `libri` dice "frasi mandate" ma il pannello ha 0 connessioni → `Get-Service *rabbit*` e `netstat -ano | findstr :5672`.

**Come lavoriamo**
- Un file alla volta, finito e provato prima del successivo; file **completi** quando si modifica qualcosa.
- I test nascono **insieme** al codice, con la prova "il test sa fallire?".
- Commit con i Conventional Commits (`feat`, `fix`, `test`, `refactor`, `perf`, `build`, `docs`).
- Prima di `git commit`: `git status` e `git add .` **dalla cartella del servizio** (IntelliJ aggiunge i file nuovi quando sono ancora vuoti!).
- Attenzione ricorrente: nel CSS, ciò che va "in fondo al file" va **dopo l'ultima `}`**, non dentro una `@media`.

**Prossimo passo**: Fase 4-5, servizio **`assistente`** con Ollama (sezione 8). Il primo evento vero tra servizi: `LibroCaricatoEvent` su RabbitMQ.

**Frase per la nuova chat**:
> *"Sto sviluppando Eco nel Silenzio (stato nel file allegato). La Fase 3 con RabbitMQ è fatta (libri producer, voce consumer, test con Testcontainers). Ora voglio fare la Fase 4: il servizio `assistente` con Ollama. Spiegami prima come funziona e poi guidami un file alla volta."*

---

## 7. ✅ Fatto: Fase 3 – RabbitMQ per il pre-caricamento dell'audio (25/11, Passi 100-118)

### Il flusso
```
GET /api/libri/{id}/pagine/3 ──▶ libri ──risponde subito──▶ frontend
                                   │ @Async (thread task-N)
                                   ▼
             exchange eco.voce (direct) ──"prepara"──▶ coda voce.preparazione
                                                            │ prefetch 1
                                                            ▼
                               voce: @RabbitListener → trim → SintesiService.sintetizza → mp3 in cache
Il lettore arriva alla pagina 4 → GET /api/voce/sintesi → l'mp3 c'e' gia'
```

### I passi
| Passo | Servizio | File | Cosa |
|---|---|---|---|
| 100 | – | Docker | `docker run -d --name eco-rabbitmq -p 5672:5672 -p 15672:15672 --restart unless-stopped rabbitmq:4-management` + prova a mano nel pannello (coda `prova`, Publish, Get, Redelivered) |
| 101 | `libri` | `pom.xml` | `spring-boot-starter-amqp` |
| 102 | `libri` | `application.properties` | `spring.rabbitmq.*` (127.0.0.1) + `eco.preparazione.exchange/routing-key/pagine-avanti` |
| 103 | `libri` | `config/PreparazioneProperties` | record con `@DefaultValue` + `@ConfigurationPropertiesScan` su `LibriApplication` |
| 104 | `libri` | `config/RabbitConfig` | `DirectExchange` durable + `JacksonJsonMessageConverter` |
| 105 | `libri` | `messaggi/FraseDaPreparare` | `record(Long libroId, int pagina, String testo)` |
| 106 | `libri` | `service/PreparazioneAudioService` | `@Async` + `@Transactional(readOnly)`, `break` a fine libro, `catch (AmqpException)` + `@EnableAsync` |
| 107 | `libri` | `controller/LibroController` | `preparaDopo` **dopo** `libroService.pagina` (404 → niente in coda) |
| – | `libri` | `LibroControllerTest` | `@MockitoBean PreparazioneAudioService`, `verify(...).preparaDopo(1L, 3)`, `verifyNoInteractions` nei 404/400 |
| 108 | `libri` | `PreparazioneAudioServiceTest` (5) | `ArgumentCaptor`, pagine avanti, fine libro, RabbitMQ spento |
| 109-110 | `voce` | `pom.xml`, `application.properties` | starter AMQP; `concurrency=1`, `prefetch=1`, `default-requeue-rejected=false`, `eco.preparazione.coda/exchange/routing-key` |
| 111 | `voce` | `config/PreparazioneProperties` | record separato (non dentro `VoceProperties`, per non rompere i test esistenti) |
| 112 | `voce` | `config/RabbitConfig` | `Queue` durable, `DirectExchange`, `Binding`, convertitore JSON |
| 113 | `voce` | `messaggi/FraseDaPreparare` | copia del contratto (stesso JSON, package di voce) |
| 114 | `voce` | `messaggi/PreparazioneListener` | `@RabbitListener`, `trim` come il controller, scarta vuoti e > 1000, `catch (SintesiException)` |
| 115 | `voce` | `PreparazioneListenerTest` (9) | trim, `@NullAndEmptySource`, valore limite 1000/1001, Piper spento |
| 116-117 | `voce` | `pom.xml`, `TestcontainersConfiguration` | `spring-boot-testcontainers`, `testcontainers-junit-jupiter`, `testcontainers-rabbitmq`; `RabbitMQContainer` + `@ServiceConnection` |
| 118 | `voce` | `PreparazioneIntegrationTest` (3) | messaggio "come libri" con `__TypeId__` di libri; `after(2000).times(1)` = niente giro infinito; poison message |
| – | `voce` | `VoceApplicationTests` | `@Import(TestcontainersConfiguration.class)`: non tocca più `eco-rabbitmq` |

### Decisioni prese
- **Un messaggio per frase** (non per pagina): se una fallisce si perde solo quella.
- **`pagine-avanti = 1`**: Piper risponde in 100-300 ms, più anticipo riempirebbe la cache per niente.
- **Chi dichiara cosa**: `libri` l'exchange; `voce` coda + binding (+ exchange, così funziona anche se parte prima). Le dichiarazioni sono idempotenti.
- **Contratto = JSON**, un record per servizio (niente modulo condiviso). Il `__TypeId__` di libri viene ignorato: il convertitore usa il tipo del parametro del listener.
- **Errori → scarto**, non requeue: la preparazione è solo un anticipo.

### 🐞 Problemi risolti
| Sintomo | Causa | Soluzione |
|---|---|---|
| log "34 frasi mandate", ma `eco.voce` assente e **0 connessioni** | un vecchio **RabbitMQ installato su Windows** (servizio) rispondeva su `127.0.0.1:5672` in IPv4; il container rispondeva su `localhost` in IPv6 | `netstat -ano` → PID di libri collegato al PID del servizio Windows → `Stop-Service RabbitMQ` + `Set-Service ... -StartupType Disabled` (PowerShell **come amministratore**) |
| `Accesso negato` fermando il servizio | PowerShell normale | "Esegui come amministratore" (percorso `C:\WINDOWS\system32`) |
| messaggi mandati senza binding = persi in silenzio | exchange senza code collegate | coda + binding (prima a mano nel pannello, poi in `RabbitConfig` di voce) |
| 10 test di `LibroControllerTest` in **Errors** | `@WebMvcTest` non trova `PreparazioneAudioService` | `@MockitoBean` |
| primo commit con 16 righe | IntelliJ aveva aggiunto i file nuovi a Git quando erano vuoti; `git add libri` da dentro `libri` non faceva niente | `git add .` + `git commit --amend --no-edit` (prima del push) |
| `long` vs `int` in `getMessageCount()` | Spring AMQP 4 restituisce `long` | metodo `long messaggiInCoda()` |

### 📌 Da fare più avanti (trovati in questa fase)
- 🐞 Il bug dei **titoli** si vede anche nella coda: `{"testo":"3."}` → Piper dice "tre". (Già segnato nella Fase A.)
- **Publisher confirms** in `libri`: oggi "mandate" vuol dire "partite", non "arrivate".
- **Dead letter queue** per le frasi fallite (attenzione: cambiare gli argomenti della coda → *PRECONDITION_FAILED*, va cancellata e ricreata).
- RabbitMQ nel **`compose.yaml` della radice** (Fase 6).
- Prove a mano rimaste: `docker stop eco-piper` (warn e coda che si svuota), `docker stop eco-rabbitmq` (la lettura funziona lo stesso).

### Commit
- `feat(libri): pubblica su RabbitMQ le frasi della pagina successiva per preparare l'audio in anticipo`
- `test(libri): test di PreparazioneAudioService (messaggi in ordine, fine del libro, RabbitMQ spento)`
- `feat(voce): consumer RabbitMQ che prepara in anticipo l'audio delle frasi mandate da libri`
- `test(voce): test di PreparazioneListener (trim, testo vuoto o troppo lungo, Piper spento)`
- `test(voce): test di integrazione con RabbitMQ in Testcontainers (contratto con libri, niente giro infinito, messaggio rotto)`
- da fare: `docs: README con RabbitMQ, servizio immagini e numero dei test aggiornato`

### 💬 Storie da colloquio nuove
- 🐇 **RabbitMQ per disaccoppiare**: `libri` pubblica e non aspetta (`@Async`), `voce` consuma una frase alla volta (`prefetch 1`). Se `voce` è spento i messaggi aspettano; se RabbitMQ è spento la lettura funziona lo stesso.
- 🕵️ **Il doppio broker**: "il log diceva OK, il pannello 0 connessioni" → `netstat -ano`, PID del log = PID collegato al vecchio servizio Windows. Lezione: `convertAndSend` non conferma la consegna.
- 🔁 **Niente giro infinito**: eccezione nel listener + requeue = loop; `default-requeue-rejected=false` + `catch`, provato con `after(2000).times(1)`.
- 📜 **Contratto tra servizi**: test di integrazione che pubblica il messaggio **esattamente come libri** (con il `__TypeId__` di una classe che in voce non esiste).
- ☠️ **Poison message**: un messaggio non JSON non blocca la coda, quello dopo passa (provato).
- 🐳 **Testcontainers 2 + `@ServiceConnection`**: RabbitMQ usa e getta su porta casuale, i test non toccano mai il broker di sviluppo.
