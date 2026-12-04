# 📖 Eco nel Silenzio

Lettore di PDF con voce narrante, costruito a **microservizi**.

Carichi un PDF (un racconto, un libro) e l'applicazione lo mostra come un **libro aperto** su una scrivania a lume di candela:
- pagina sinistra: il testo, con la **frase letta evidenziata**
- pagina destra: **illustrazioni d'atmosfera** in dissolvenza (notte, pioggia, bosco, mare…), scelte dal lettore
- intanto una **voce** legge il testo, frase per frase, e gira pagina da sola: una voce sintetica italiana oppure una **voce clonata** da pochi secondi di registrazione

> 🚧 Progetto in sviluppo. `libri`, `gateway`, `voce`, `immagini`, RabbitMQ, la voce clonata e il `frontend` funzionano; la scelta della voce dal frontend e il servizio `assistente` (Ollama) sono in arrivo.

## Architettura

```
                 Frontend React (libro aperto)                     porta 5173
                              │
                         API Gateway                                porta 8080
                    (Spring Cloud Gateway)
          ┌───────────────────┼────────────────────┐
        libri               voce               immagini
     Spring Boot        Spring Boot           Spring Boot
     PostgreSQL              │              catalogo su file
      porta 8081         porta 8082           porta 8083
          │                  │ HTTP
          │        ┌─────────┴──────────┐
          │   Chatterbox           server di Piper                  porte 5051 / 5050
          │   (Docker, GPU)        (Docker, voce italiana)
          │   voce clonata         riserva
          │                  ▲
          └──▶ RabbitMQ ─────┘                                      porta 5672
           (frasi da preparare in anticipo)
```

Ogni servizio è un'applicazione Spring Boot indipendente, con le proprie dipendenze e (se serve) il proprio database.
Il client parla solo con il **gateway**, che inoltra le richieste al servizio giusto.
Il codice è organizzato in un **monorepo**: un repository, una cartella per servizio.

| Servizio | Cosa fa | Porta | Stato |
|---|---|---|---|
| `gateway` | unico punto di ingresso, instrada `/api/libri/**`, `/api/voce/**` e `/api/immagini/**` | 8080 | ✅ |
| `libri` | riceve il PDF, estrae il testo (PDFBox), toglie intestazioni e piè di pagina ripetuti, lo divide in pagine e frasi (gestisce abbreviazioni, iniziali, dialoghi). Quando si apre una pagina, manda su **RabbitMQ** le frasi della pagina successiva | 8081 | ✅ |
| `voce` | trasforma una frase in mp3: **voce clonata** con Chatterbox (se attivo) o voce sintetica con **Piper**, poi **ffmpeg**; cache su disco. Legge da **RabbitMQ** le frasi da preparare in anticipo | 8082 | ✅ |
| Chatterbox (`voce/chatterbox`) | server Python in Docker, sulla **GPU**, che legge con una **voce clonata** da un breve campione | 5051 | ✅ (facoltativo, solo in locale) |
| Piper (`voce/piper`) | server di sintesi vocale in Docker, voce italiana maschile | 5050 | ✅ |
| `immagini` | catalogo delle atmosfere: una cartella per tema con le immagini e un `tema.json`, nessun database | 8083 | ✅ |
| `frontend` | libreria con caricamento ed eliminazione dei PDF, pagina di lettura a libro aperto con voce narrante, plancia dei comandi con la scelta della voce e dell'atmosfera | 5173 | ✅ |
| RabbitMQ | coda delle frasi da preparare in anticipo (`libri` → `voce`) | 5672 | ✅ |
| `assistente` | suggerisce l'atmosfera del libro con Ollama (in locale) | – | ⏳ |

### La voce
Tre livelli, dal migliore al più semplice: se uno non risponde, la frase la legge il successivo.

```
voce clonata (Chatterbox) ──non risponde / sbaglia la frase──▶ Riccardo (Piper) ──non risponde──▶ voce del browser
```

- **Piper** (text-to-speech neurale, in locale, gratuito) legge con una voce italiana maschile. Gira come **server HTTP sempre acceso** in Docker: il modello si carica una volta sola. Misurato dal log: da circa **3800 ms** per frase (avviando Piper ogni volta) a **100-300 ms**.
- **Chatterbox Multilingual** (Resemble AI, licenza MIT) legge con una **voce clonata** da 10-20 secondi di registrazione, senza addestramento ("zero-shot"). Gira sulla **GPU**, più lento di Piper (circa 1,6-1,8 secondi di lavoro per ogni secondo di audio su una RTX 2050).
- La scelta avviene **frase per frase**: se Chatterbox è spento o non sa leggere una frase (per esempio un numero da solo come "3."), quella frase la legge Riccardo e la successiva torna alla voce clonata.
- **ffmpeg** regola la tonalità (Riccardo un po' più basso, la voce clonata invariata) e converte in mp3.
- Gli mp3 restano in **cache** su disco: la stessa frase con la stessa voce non viene generata due volte. Nel nome del file entra anche la voce, quindi voci diverse non si mescolano.
- Se la stessa frase è **già in preparazione** (per esempio da RabbitMQ e dal lettore insieme), chi arriva dopo aspetta quella invece di generarla di nuovo (*single-flight* con `ConcurrentHashMap.putIfAbsent` e `CompletableFuture`).
- La cache si **pulisce da sola** (all'avvio e ogni notte): via gli audio non ascoltati da 7 giorni e, oltre i 500 MB, i meno usati (LRU).
- Mentre una frase suona, il frontend **scarica già la successiva**.
- Se il servizio voce non risponde, il frontend passa alla **voce del browser** (Web Speech API): il sistema degrada in modo controllato invece di rompersi.

### La preparazione in anticipo (RabbitMQ)
```
GET pagina 3 ──▶ libri ──risponde subito──▶ frontend
                   │ (@Async)
                   └─▶ exchange eco.voce ──prepara──▶ coda voce.preparazione ──▶ voce
                       una frase per messaggio, in JSON     (TTL 5 min)     una alla volta, bassa precedenza → cache
```
- Quando il lettore apre una pagina, `libri` manda in coda le frasi della **pagina successiva**; `voce` le genera in background. Quando il lettore ci arriva, l'audio è **già in cache**.
- Ogni messaggio porta la **voce che il lettore sta ascoltando** (`GET .../pagine/3?voce=stella`): la pagina dopo si prepara con quella voce, non con la predefinita. Un messaggio senza `voce` (per esempio uno vecchio rimasto in coda) usa la voce predefinita; un nome non valido non blocca la lettura, salta solo la preparazione.
- `libri` **non aspetta** (`@Async`) e non sa nemmeno che `voce` esiste: conosce solo l'exchange.
- Se `voce` è spento, i messaggi **aspettano in coda**, ma al massimo **5 minuti** (TTL): una frase rimasta in coda più a lungo vuol dire che il lettore ha smesso o ha cambiato libro, e viene buttata. Se RabbitMQ è spento, la lettura funziona lo stesso (l'audio si genera al momento).
- **Il lettore passa sempre davanti**: con la voce clonata la GPU è una sola, quindi il server di Chatterbox ha una fila a **due corsie**. Le frasi preparate in anticipo partono solo se il lettore non chiede niente da qualche secondo, e rinunciano dopo un'attesa massima. Una frase in anticipo che non trova posto viene saltata: si genererà quando serve.
- `voce` lavora **una frase alla volta** (`prefetch = 1`).
- Una frase che fallisce o un messaggio rotto vengono **scartati**: niente giri infiniti.
- Il contratto tra i due servizi è il **JSON**, non una classe Java condivisa.

### Le atmosfere
- Il catalogo è una cartella: `immagini/catalogo/<tema>/` con le immagini (WebP 800×800, sfondo trasparente) e un `tema.json` (titolo, descrizione, ordine).
- Si aggiunge un'immagine e compare **senza ricompilare né riavviare**.
- Protezione dal **path traversal** con due difese indipendenti: nomi ammessi solo con una whitelist di caratteri + percorso normalizzato che deve restare dentro la cartella del tema.
- Il lettore sceglie l'atmosfera dalla plancia; la scelta si ricorda **per ogni libro**.

### Voce clonata e privacy
- I **campioni di voce** (`voce/chatterbox/campioni/*.wav`) **non sono nel repository**: sono voci di persone reali, registrate con il loro consenso. Chi clona il progetto usa i propri campioni.
- Chatterbox inserisce in ogni audio un **watermark** invisibile (PerTh) che lo identifica come generato dall'AI.
- La voce clonata gira **solo in locale**: nella demo pubblica resta la voce di Piper.

## Stack

**Backend**: Java 21 · Spring Boot 4 · Spring Cloud Gateway · Spring Data JPA · Spring AMQP · PostgreSQL · Flyway · PDFBox · Swagger/OpenAPI · Docker / Docker Compose

**Messaggi**: RabbitMQ

**Voce**: Piper (text-to-speech) · Chatterbox Multilingual (voice cloning) · Python · Flask · PyTorch (CUDA) · ffmpeg

**Frontend**: React · Vite · React Router · Bootstrap 5

**In arrivo**: Ollama · Playwright · GitHub Actions

## Grafica
Immagini d'atmosfera e dell'interfaccia generate con l'AI (Gemini) e rielaborate da me (bordi, sfondo trasparente, WebP); logo disegnato da me.

## Test

Il progetto segue la **piramide dei test**. I test nascono **insieme** al codice, e per ognuno si verifica che "sappia fallire".

| Livello | Strumenti | Stato |
|---|---|---|
| Unit | JUnit 6, AssertJ, Mockito | ✅ |
| Integrazione | Testcontainers (PostgreSQL e RabbitMQ veri in Docker) | ✅ |
| Controller | MockMvc | ✅ |
| API black-box (via gateway) | da definire | ⏳ |
| E2E | Playwright (i componenti hanno già i `data-testid`) | ⏳ |
| CI | GitHub Actions | ⏳ |

| Servizio | Test | Dettaglio |
|---|---|---|
| `libri` | **48** | 24 unit, 6 di integrazione (PostgreSQL in Testcontainers), 17 di controller (compresa la voce scelta per la preparazione), 1 di avvio |
| `voce` | **72** | 15 di controller (sintesi con la scelta della voce, elenco delle voci); 22 della sintesi con un **server finto** che fa sia Piper sia Chatterbox (cache, errori, riserva su Riccardo, voce scelta, richieste contemporanee, le due corsie lettore/anticipo, la voce scelta anche per l'anticipo); 7 dell'elenco delle voci (Chatterbox spento, in errore o con nomi non ammessi → solo Riccardo); 6 della pulizia della cache; 16 del listener RabbitMQ (anche voce mancante, vuota o con un nome non valido); 1 della coda con TTL; 4 di integrazione con **RabbitMQ in Testcontainers**; 1 di avvio. I test che usano ffmpeg vengono saltati se ffmpeg non è installato |
| `immagini` | **35** | 22 del catalogo (compreso il path traversal), 12 di controller, 1 di avvio |

Le richieste contemporanee si provano in modo deterministico: il server finto **trattiene la risposta** finché il test non dà il via (`CountDownLatch`), così due richieste si sovrappongono davvero.

## Avviare il progetto

Requisiti:
- **Java 21+**
- **Docker Desktop** avviato
- **Node.js 20.19+** (per il frontend)
- **ffmpeg** nel PATH (per il servizio `voce`; su Windows: `winget install Gyan.FFmpeg`)
- solo per la voce clonata (facoltativa): una **GPU NVIDIA** con almeno 4 GB e Docker Desktop che la vede (su Windows tramite WSL2, vedi il passo 5)

**1. Server di Piper e RabbitMQ** (una volta sola: poi ripartono da soli con Docker Desktop)

```bash
cd voce/piper
docker build -t eco-piper .
docker run -d --name eco-piper -p 5050:5050 --restart unless-stopped eco-piper

docker run -d --name eco-rabbitmq -p 5672:5672 -p 15672:15672 --restart unless-stopped rabbitmq:4-management
```

La voce italiana viene scaricata **durante la build**: il modello non è nel repository.
Pannello di RabbitMQ: http://localhost:15672 (utente e password `guest`).

> ⚠️ Su Windows, se è installato anche un RabbitMQ "classico" come servizio, va fermato (`Stop-Service RabbitMQ` da PowerShell come amministratore): altrimenti risponde lui sulla porta 5672 al posto del container.

**2. Servizio `libri`** (avvia anche PostgreSQL dal `compose.yaml`)

```bash
cd libri
./mvnw spring-boot:run
```

**3. Gateway, `voce` e `immagini`** (ognuno in un altro terminale)

```bash
cd gateway
./mvnw spring-boot:run
```
```bash
cd voce
./mvnw spring-boot:run
```
```bash
cd immagini
./mvnw spring-boot:run
```

**4. Frontend** (in un altro terminale)

```bash
cd frontend
npm install
npm run dev
```

Poi apri **http://localhost:5173**.
In sviluppo il frontend chiama solo `/api/...`: il proxy di Vite inoltra le richieste al gateway, quindi non servono configurazioni CORS.

**5. Voce clonata con Chatterbox (facoltativa)**

Senza questo passo l'applicazione funziona lo stesso: legge Riccardo (Piper).

*Prima di tutto*: Docker deve vedere la GPU. Se questo comando mostra la tabella con la scheda NVIDIA, si può proseguire:

```powershell
docker run --rm --gpus all nvidia/cuda:12.4.1-base-ubuntu22.04 nvidia-smi
```

*I campioni di voce*: un file per voce in `voce/chatterbox/campioni/`, con il nome della voce (minuscole, senza spazi né accenti: `giuseppe.wav`). Servono 10-20 secondi di lettura naturale, in una stanza silenziosa. I campioni **non sono nel repository** (sono voci di persone): chi clona il progetto usa i propri. Per convertire una registrazione del telefono (taglia il silenzio iniziale, uniforma il volume, WAV mono a 24 kHz):

```powershell
ffmpeg -i registrazione.m4a -af "silenceremove=start_periods=1:start_threshold=-45dB:start_silence=0.1,loudnorm=I=-20:TP=-2:LRA=11" -ac 1 -ar 24000 voce/chatterbox/campioni/giuseppe.wav
```

*Una volta sola*: immagine e container (poi riparte da solo con Docker Desktop, come Piper e RabbitMQ).

```powershell
cd voce/chatterbox
docker build -t eco-chatterbox .
docker run -d --name eco-chatterbox --gpus all -p 127.0.0.1:5051:5051 -v eco-chatterbox-modello:/cache/huggingface -v "${PWD}\campioni:/app/campioni:ro" --restart unless-stopped eco-chatterbox
docker logs -f eco-chatterbox
```

- La prima build dura una decina di minuti: PyTorch con CUDA pesa qualche GB. Le versioni delle librerie sono bloccate in `requirements.txt`.
- Il **modello** (circa 3 GB) non è nell'immagine: si scarica al primo avvio nel volume `eco-chatterbox-modello` e resta lì.
- I **campioni** restano sul PC: il container li legge dalla cartella `campioni/`, in sola lettura. Non finiscono mai dentro un'immagine (`.dockerignore`).
- Le voci da caricare sono scritte nel `CMD` del `Dockerfile` (`giuseppe stella`; la prima è quella predefinita). Un campione mancante non blocca il server: viene saltato con un avviso.
- È pronto quando il log scrive `Running on http://0.0.0.0:5051`: a ogni avvio servono da 30 secondi a un paio di minuti per caricare il modello. Fino ad allora `voce` usa Riccardo e nella plancia compare solo lui: poi basta ricaricare la pagina.
- `docker stop eco-chatterbox` libera i circa 3 GB della GPU; `docker start eco-chatterbox` lo riaccende.

> ⚠️ **Memoria di WSL2 (Windows)**: il container deve caricare il modello in RAM prima di spostarlo sulla GPU. Se in `docker stats` il limite di memoria è intorno ai 4 GB, va alzato nel file `%USERPROFILE%\.wslconfig` (`[wsl2]` → `memory=8GB`), poi `wsl --shutdown` e riavvio di Docker Desktop.

> ⚠️ **GPU da 4 GB**: il modello ne occupa circa 3. Le voci analizzate restano nella RAM e vanno sulla GPU solo il tempo di una frase, quindi la memoria della GPU non cresce con il numero delle voci. Se la generazione è lenta (`Sampling` sotto 20 it/s), `nvidia-smi` durante la lettura dice perché: `P8` = scheda in risparmio energetico (su alcuni portatili succede dopo una sospensione: si risolve riavviando), memoria vicina a 4096 MiB = un altro programma sta usando la scheda.

La voce predefinita di `voce` si sceglie in `voce/src/main/resources/application.properties` (`voce.chatterbox.voce=giuseppe`); con `voce.chatterbox.attivo=false` si usa solo Riccardo. Il lettore può comunque scegliere la voce dalla plancia.

*Senza Docker* (per sviluppare `server.py`): un ambiente Python 3.11 con `pip install -r requirements.txt`, poi `python server.py giuseppe stella`, che risponde su `127.0.0.1:5051`. Il container va fermato prima: due modelli non stanno insieme nella GPU.

**Test** (con Docker Desktop avviato), in ogni servizio:

```bash
cd libri        # oppure voce, immagini
./mvnw test
```

### Indirizzi utili

| Cosa | Indirizzo |
|---|---|
| Applicazione | http://localhost:5173 |
| API (passando dal gateway) | http://localhost:8080/api/libri |
| Swagger di `libri` | http://localhost:8081/swagger-ui.html |
| Pannello di RabbitMQ | http://localhost:15672 |
| Voci caricate in Chatterbox | http://127.0.0.1:5051/voci |
| Health check gateway | http://localhost:8080/actuator/health |
| Health check `libri` | http://localhost:8081/actuator/health |
| Health check `voce` | http://localhost:8082/actuator/health |
| Health check `immagini` | http://localhost:8083/actuator/health |

### Endpoint (via gateway, porta 8080)

| Metodo | URL | Descrizione | Risposte |
|---|---|---|---|
| `POST` | `/api/libri` | carica un PDF (multipart: `file`, `titolo` facoltativo) | 201, 400, 413 |
| `GET` | `/api/libri` | elenco dei libri, dal più recente | 200 |
| `GET` | `/api/libri/{id}/pagine/{numero}?voce=stella` | una pagina con le sue frasi (e prepara in anticipo l'audio della successiva, con la voce indicata; `voce` facoltativo) | 200, 400, 404 |
| `DELETE` | `/api/libri/{id}` | elimina un libro con pagine e frasi | 204, 400, 404 |
| `GET` | `/api/voce/sintesi?testo=...&voce=stella` | l'audio della frase (`audio/mpeg`); `voce` facoltativo (`riccardo` o una voce clonata), senza vale la predefinita | 200, 400, 503 |
| `GET` | `/api/voce/voci` | le voci che il lettore può scegliere: Riccardo sempre, le voci clonate solo se Chatterbox risponde | 200 |
| `GET` | `/api/immagini/temi` | i temi del catalogo, in ordine | 200 |
| `GET` | `/api/immagini/temi/{tema}` | le immagini di un tema | 200, 404 |
| `GET` | `/api/immagini/file/{tema}/{nome}` | il file dell'immagine | 200, 404 |

Gli errori hanno sempre la stessa forma:

```json
{ "status": 404, "message": "Pagina 9 del libro 5 non trovata", "dataErrore": "2026-11-10T09:30:00" }
```

### Server interni della voce (chiamati solo da `voce`)

| Server | Metodo e URL | Corpo | Risposta |
|---|---|---|---|
| Piper | `POST :5050/synthesize` | `{"text": "...", "length_scale": 1.1, "noise_scale": 0.5}` | `.wav` |
| Chatterbox | `POST :5051/synthesize` | `{"text": "...", "voce": "giuseppe", "priorita": "lettore"}` (`priorita`: `lettore` o `anticipo`) | `.wav`; 404 voce sconosciuta, 500 frase non letta, 503 GPU occupata (solo `anticipo`) |
| Chatterbox | `GET :5051/voci` | – | `{"voci": [...], "predefinita": "giuseppe"}` |

### Messaggi su RabbitMQ

| Exchange | Routing key | Coda | Da → a | Contenuto |
|---|---|---|---|---|
| `eco.voce` (direct) | `prepara` | `voce.preparazione` (durable, TTL 5 minuti) | `libri` → `voce` | `{"libroId":5,"pagina":4,"testo":"Era una notte buia.","voce":"stella"}` (`voce` può mancare) |

## Autrice

**Stella Marucelli** – QA Automation Engineer
Portfolio: https://portfolio-loading.vercel.app/