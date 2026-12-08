# Server di Chatterbox (voce clonata) per il servizio voce.
# Parla "come Piper": POST /synthesize con {"text": ...} → risponde con un .wav.
# Sa tenere PIU' VOCI: ogni file campioni/<id>.wav e' una voce, analizzata UNA volta all'avvio.
# Si caricano TUTTI i campioni che trova nella cartella: non serve piu' scriverli nel comando.
# Il nome da mostrare (con spazi e accenti, es. "Maria Rossì") sta in campioni/voci.json:
#   {"giuseppe": "Giuseppe", "maria-rossi": "Maria Rossì"}
# Senza voci.json (o senza la riga di una voce) il nome si ricava dall'id: "maria-rossi" → "Maria Rossi".
# Le voci analizzate restano nella RAM del PC: sulla GPU va solo quella che sta leggendo, il tempo di una frase.
# Fila a due corsie: le frasi del LETTORE passano sempre davanti a quelle preparate in ANTICIPO (RabbitMQ).
#
# Come si avvia (PowerShell). Per ora usa l'ambiente di prova-voce (Chatterbox + torch con la GPU):
#   cd "C:\Users\stell\Desktop\ultimi progetti\Eco_Nel_Silenzio\voce\chatterbox"
#   & "C:\Users\stell\Desktop\ultimi progetti\prova-voce\.venv\Scripts\Activate.ps1"
#   python server.py giuseppe            (tutte le voci di campioni/, Giuseppe e' quella predefinita)
#   python server.py                     (tutte le voci di campioni/, predefinita la prima in ordine alfabetico;
#                                         con la cartella vuota, solo la voce di serie di Chatterbox)
# ⚠️ Nel terminale Ctrl+C FERMA il server: per copiare usare Ctrl+Maiusc+C.
#
# Prove da un secondo PowerShell:
#   Invoke-RestMethod http://127.0.0.1:5051/voci
#   Invoke-WebRequest -Uri http://127.0.0.1:5051/synthesize -Method Post -ContentType "application/json; charset=utf-8" -Body '{"text":"Era una notte buia."}' -OutFile prova.wav
#   Invoke-WebRequest -Uri http://127.0.0.1:5051/synthesize -Method Post -ContentType "application/json; charset=utf-8" -Body '{"text":"Il vento soffiava sul porto.","priorita":"anticipo"}' -OutFile anticipo.wav
#   Invoke-WebRequest -Uri http://127.0.0.1:5051/synthesize -Method Post -ContentType "application/json; charset=utf-8" -Body '{"text":"3."}'
#     → 500 con {"errore": ...}: bug di Chatterbox con i testi cortissimi (il servizio voce usera' Riccardo)
#   Una voce NUOVA, senza riavvio (un .wav di 5-60 secondi e il nome da mostrare):
#   curl.exe -F "nome=Prova Voce" -F "campione=@campioni\stella.wav" http://127.0.0.1:5051/voci
#     → 201 {"nome":"prova-voce","titolo":"Prova Voce"}; di nuovo → 409 (esiste gia')
#   Eliminare una voce registrata (non la predefinita):
#   curl.exe -i -X DELETE http://127.0.0.1:5051/voci/prova-voce
#     → 204; di nuovo → 404; curl.exe -i -X DELETE http://127.0.0.1:5051/voci/giuseppe → 403
#
# Se va lento (Sampling sotto 20 it/s, o "rapporto" nel log sopra 2):
#   - prima di tutto RIAVVIARE il PC (non sospendere): l'08/12 la stessa prova e' passata da 1.92 a 1.40
#   - "memoria GPU" nel log vicina a 4 GB → la memoria trabocca nella RAM: meno voci, chiudere altri programmi
#   - nvidia-smi durante la generazione dice P8 → riavviare il PC (non sospendere)
# I campioni sono voci di persone: NON vanno su GitHub (cartella campioni/ nel .gitignore).

import io
import json
import os
import re
import sys
import tempfile
import threading
import time
import unicodedata
from functools import partial
import wave
from pathlib import Path

import numpy as np
import torch
from flask import Flask, Response, jsonify, request

from chatterbox.mtl_tts import ChatterboxMultilingualTTS

PORTA = 5051                 # Piper e' sulla 5050: possono restare accesi tutti e due
# Su che indirizzo risponde il server:
#   avviato a mano su Windows → 127.0.0.1 (solo questo PC; e non localhost, la solita storia di IPv6)
#   dentro Docker → 0.0.0.0 (lo imposta il Dockerfile), altrimenti da fuori dal container non si raggiunge
HOST = os.environ.get("ECO_HOST", "127.0.0.1")
SEME = 42                    # seme fisso: la voce resta piu' uguale da una frase all'altra
# I passi di S3Gen (token → audio). Chatterbox ne usa 10; misurato l'08/12 sulla RTX 2050:
#   10 passi → rapporto 1.40, 7 → 1.21, 5 → 1.13 (S3Gen da 6.9 s a 3.6 s su 3 frasi), senza differenze all'ascolto.
# Si cambia senza toccare il codice: docker run ... -e ECO_PASSI_S3GEN=7 ...
PASSI_S3GEN = int(os.environ.get("ECO_PASSI_S3GEN", "5"))
LINGUA = "it"
PREDEFINITA = "predefinita"  # la voce che Chatterbox ha di suo

LETTORE = "lettore"          # la frase che qualcuno sta ascoltando ADESSO
ANTICIPO = "anticipo"        # una frase preparata in anticipo (RabbitMQ)
CORTESIA_SECONDI = 8         # un anticipo parte solo se il lettore non chiede niente da 8 secondi
ATTESA_ANTICIPO_SECONDI = 20 # un anticipo non aspetta piu' di cosi': poi rinuncia (503). Meno dei 60 s di voce

CARTELLA_CAMPIONI = Path(__file__).resolve().parent / "campioni"
FILE_TITOLI = CARTELLA_CAMPIONI / "voci.json"
# Id ammessi: la stessa regola del servizio voce (Java). L'id arriva da fuori (JSON, nome del file):
# niente "..", "/", spazi, maiuscole o nomi lunghissimi
NOME_VOCE = re.compile(r"[a-z0-9_-]{1,30}")

# Una voce registrata: limiti del campione
DURATA_MINIMA_SECONDI = 5        # meno di cosi' Chatterbox non capisce bene la voce
DURATA_MASSIMA_SECONDI = 60      # di piu' non serve (basta ~10-20 s) e rallenta l'analisi
MAX_TITOLO = 40                  # come in Java (VociService.MAX_TITOLO): finisce in un pulsante della plancia
RISERVATI = {"riccardo", "predefinita"}   # riccardo = Piper; predefinita = la voce di serie di Chatterbox

app = Flask(__name__)
# Un .wav di 60 s a 48 kHz stereo 16 bit sono ~11 MB: oltre, Flask risponde 413 da solo
app.config["MAX_CONTENT_LENGTH"] = 15 * 1024 * 1024


class FilaGpu:
    """
    La GPU e il modello sono uno solo: una frase alla volta, ma con due corsie.
      - lettore:  aspetta solo che la GPU si liberi
      - anticipo: aspetta che la GPU sia libera E che nessun lettore sia in attesa o attivo
                  negli ultimi CORTESIA_SECONDI; dopo un'attesa massima rinuncia
    Protegge ANCHE il cambio di voce (modello.conds, spostata sulla GPU): senza, due richieste insieme
    potrebbero leggere una frase con la voce dell'altra.
    """

    def __init__(self):
        self._condizione = threading.Condition()
        self._occupata = False
        self._lettori_in_attesa = 0
        self._ultimo_lettore = 0.0          # time.monotonic() dell'ultima attivita' del lettore

    def entra_lettore(self):
        with self._condizione:
            self._lettori_in_attesa += 1
            self._ultimo_lettore = time.monotonic()
            while self._occupata:
                self._condizione.wait()
            self._lettori_in_attesa -= 1
            self._occupata = True

    def entra_anticipo(self, attesa_massima: float) -> bool:
        """True = la GPU e' sua. False = ha aspettato troppo: il lettore aveva la precedenza."""
        scadenza = time.monotonic() + attesa_massima
        with self._condizione:
            while True:
                adesso = time.monotonic()
                lettore_attivo = (self._lettori_in_attesa > 0
                                  or adesso - self._ultimo_lettore < CORTESIA_SECONDI)
                if not self._occupata and not lettore_attivo:
                    self._occupata = True
                    return True
                rimasto = scadenza - adesso
                if rimasto <= 0:
                    return False
                # si sveglia quando la GPU si libera, o al massimo tra 1 s per ricontrollare la cortesia
                self._condizione.wait(timeout=min(rimasto, 1.0))

    def esci(self, era_lettore: bool):
        with self._condizione:
            self._occupata = False
            if era_lettore:
                self._ultimo_lettore = time.monotonic()   # la cortesia conta dalla FINE della sua frase
            self._condizione.notify_all()


fila = FilaGpu()


def memoria_gpu() -> str:
    """Quanta memoria della scheda usa PyTorch: occupata davvero / tenuta da parte."""
    occupata = torch.cuda.memory_allocated() / 1024 ** 3
    riservata = torch.cuda.memory_reserved() / 1024 ** 3
    return f"{occupata:.2f} GB occupati, {riservata:.2f} GB riservati"


print("Carico il modello (la prima volta ci vuole un po')...")
inizio = time.time()
modello = ChatterboxMultilingualTTS.from_pretrained(device="cuda")
print(f"Modello caricato in {time.time() - inizio:.1f} s — memoria GPU: {memoria_gpu()}")

# generate() non passa i passi a S3Gen: li fissiamo qui una volta per tutte (parametro ufficiale di s3gen.inference)
modello.s3gen.inference = partial(modello.s3gen.inference, n_cfm_timesteps=PASSI_S3GEN)
print(f"S3Gen: {PASSI_S3GEN} passi (Chatterbox di serie: 10)")

# nome della voce → il campione gia' analizzato (le "conditionals" di Chatterbox)
voci = {}
GPU = "cuda"
RAM = "cpu"

# La voce di serie di Chatterbox: anche lei nella RAM, la GPU resta libera
if modello.conds is not None:
    voci[PREDEFINITA] = modello.conds.to(RAM)
    modello.conds = None
torch.cuda.empty_cache()
print(f"Voce di serie spostata nella RAM — memoria GPU: {memoria_gpu()}")


def prepara_voce(nome, campione):
    """Analizza UNA volta un campione e tiene la voce nella RAM. La usera' anche la registrazione dal browser."""
    inizio_voce = time.time()
    # inference_mode: senza, PyTorch si tiene sulla GPU tutti i passaggi intermedi dell'analisi
    # (servirebbero solo per addestrare il modello): ~270 MB per voce che restavano attaccati alla voce
    with torch.inference_mode():
        modello.prepare_conditionals(str(campione))
    # prepare_conditionals crea un oggetto nuovo sulla GPU: lo spostiamo nella RAM e liberiamo la GPU
    voci[nome] = modello.conds.to(RAM)
    modello.conds = None
    torch.cuda.empty_cache()
    print(f"Voce '{nome}' pronta in {time.time() - inizio_voce:.1f} s (nella RAM) — memoria GPU: {memoria_gpu()}")


def carica_tutte_le_voci():
    """Ogni campioni/<id>.wav con un id ammesso diventa una voce. I file con un nome sbagliato si saltano."""
    if not CARTELLA_CAMPIONI.is_dir():
        # chi clona il progetto: i campioni non sono su GitHub. Si parte con la voce di serie
        print(f"ATTENZIONE: cartella dei campioni non trovata: {CARTELLA_CAMPIONI}")
        return
    for campione in sorted(CARTELLA_CAMPIONI.glob("*.wav")):
        nome = campione.stem                           # "maria-rossi.wav" → "maria-rossi"
        if not NOME_VOCE.fullmatch(nome) or nome == PREDEFINITA:
            # Solo un avviso, mai sys.exit: dentro Docker (--restart unless-stopped)
            # il server ripartirebbe e si richiuderebbe all'infinito
            print(f"ATTENZIONE: salto {campione.name}: nome non ammesso (solo minuscole, numeri, - e _, max 30)")
            continue
        prepara_voce(nome, campione)


def leggi_titoli():
    """I nomi da mostrare, da campioni/voci.json. Mancante o rotto → {} (si usano gli id)."""
    try:
        dati = json.loads(FILE_TITOLI.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return {}
    except (json.JSONDecodeError, UnicodeDecodeError) as e:
        print(f"ATTENZIONE: {FILE_TITOLI.name} non e' un JSON valido, uso gli id come nomi: {e}")
        return {}
    if not isinstance(dati, dict):
        return {}
    # solo testi non vuoti e non lunghissimi: finiscono nella plancia
    return {nome: titolo.strip() for nome, titolo in dati.items()
            if isinstance(titolo, str) and 0 < len(titolo.strip()) <= 40}


def titolo_da_id(nome):
    """'maria-rossi' → 'Maria Rossi': il nome da mostrare quando voci.json non lo dice."""
    return re.sub(r"[-_]+", " ", nome).strip().title()


carica_tutte_le_voci()
titoli = leggi_titoli()

# La voce predefinita (quella usata quando la richiesta non ne chiede una):
#   quella scritta nel comando, se e' stata caricata; altrimenti la prima in ordine alfabetico;
#   con nessun campione, la voce di serie di Chatterbox
clonate = sorted(nome for nome in voci if nome != PREDEFINITA)
richiesta = sys.argv[1] if len(sys.argv) > 1 else None
if richiesta and richiesta not in voci:
    print(f"ATTENZIONE: la voce predefinita '{richiesta}' non c'e' tra i campioni")
voce_iniziale = richiesta if richiesta in voci else (clonate[0] if clonate else PREDEFINITA)

print(f"Voci disponibili: {sorted(voci)} — senza richiesta si usa: {voce_iniziale}")
print(f"Memoria GPU dopo l'avvio: {memoria_gpu()}")


def in_wav(audio: torch.Tensor, frequenza: int) -> bytes:
    """Tensore float (-1..1) → file .wav a 16 bit, in memoria."""
    campioni = audio.squeeze().detach().cpu().numpy()
    campioni = (np.clip(campioni, -1.0, 1.0) * 32767).astype(np.int16)
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as file:
        file.setnchannels(1)
        file.setsampwidth(2)          # 16 bit
        file.setframerate(frequenza)  # 24000 per Chatterbox
        file.writeframes(campioni.tobytes())
    return buffer.getvalue()


@app.get("/voci")
def elenco_voci():
    # "titoli": il nome da mostrare per ogni voce (i client vecchi lo ignorano e usano solo "voci")
    return jsonify(voci=sorted(voci), predefinita=voce_iniziale,
                   titoli={nome: titoli.get(nome) or titolo_da_id(nome) for nome in sorted(voci)})


@app.post("/synthesize")
def sintetizza():
    dati = request.get_json(silent=True) or {}
    testo = (dati.get("text") or "").strip()
    if not testo:
        return jsonify(errore="Manca il testo"), 400

    voce = dati.get("voce") or voce_iniziale
    # la voce si prende UNA volta qui: se nel frattempo qualcuno la elimina (DELETE /voci/<id>),
    # questa frase la finisce lo stesso con la copia che ha in mano
    conds = voci.get(voce)
    if conds is None:
        # 404: voce sconosciuta (o non caricata all'avvio, o eliminata). Il servizio voce usera' Riccardo
        return jsonify(errore=f"Voce non trovata: {voce}"), 404

    priorita = dati.get("priorita") or LETTORE      # senza indicazione: e' il lettore
    if priorita not in (LETTORE, ANTICIPO):
        return jsonify(errore=f"Priorita' non valida: {priorita} (lettore o anticipo)"), 400
    lettore = priorita == LETTORE
    # length_scale e noise_scale (di Piper) vengono ignorati

    arrivo = time.time()
    if lettore:
        fila.entra_lettore()
    elif not fila.entra_anticipo(ATTESA_ANTICIPO_SECONDI):
        print(f"[{voce:>11}|anticipo] rinuncio dopo {ATTESA_ANTICIPO_SECONDI} s: il lettore ha la precedenza | {testo[:40]}")
        return jsonify(errore="GPU occupata: il lettore ha la precedenza"), 503
    attesa = time.time() - arrivo                    # quanto e' rimasta in fila

    try:
        # la voce di questa frase: dalla RAM alla GPU (pochi millisecondi), solo per il tempo della frase
        modello.conds = conds.to(GPU)
        torch.manual_seed(SEME)
        inizio_frase = time.time()
        with torch.inference_mode():                 # niente memoria per l'addestramento: serve solo leggere
            audio = modello.generate(testo, language_id=LINGUA)
        tempo = time.time() - inizio_frase
        audio = audio.detach().cpu()                 # l'audio lascia la GPU subito
    except Exception as e:
        # Es. testi cortissimi come "3.": Chatterbox va in IndexError (bug della libreria).
        # Niente pagina HTML: un JSON chiaro e una riga leggibile nel log. Il server resta acceso.
        print(f"[{voce:>11}|{priorita:>8}] ERRORE su {testo!r}: {type(e).__name__}: {e}")
        return jsonify(errore=f"Chatterbox non e' riuscito a leggere la frase: {type(e).__name__}"), 500
    finally:
        if modello.conds is not None:
            modello.conds.to(RAM)                    # la voce torna nella RAM (to() la sposta "sul posto")
            modello.conds = None
        torch.cuda.empty_cache()                     # la memoria di lavoro della frase torna libera
        fila.esci(lettore)                           # SEMPRE, anche dopo un errore: altrimenti la GPU resta "occupata"

    durata = audio.shape[-1] / modello.sr
    rapporto = tempo / durata if durata > 0 else 0
    print(f"[{voce:>11}|{priorita:>8}] [{len(testo):4d} car.] fila {attesa:5.1f} s | generata in {tempo:5.1f} s | "
          f"audio {durata:5.1f} s | rapporto {rapporto:.2f} | {testo[:40]}")
    print(f"              memoria GPU: {memoria_gpu()}")

    return Response(in_wav(audio, modello.sr), mimetype="audio/wav")


# ===== Una voce nuova dal browser (passando dal servizio voce) =====

registrazione = threading.Lock()     # due registrazioni insieme non devono scegliere lo stesso id


def id_da_titolo(titolo):
    """'Maria Rossì' → 'maria-rossi': senza accenti, minuscolo, solo [a-z0-9-], al massimo 30 caratteri."""
    senza_accenti = unicodedata.normalize("NFKD", titolo).encode("ascii", "ignore").decode("ascii")
    nome = re.sub(r"[^a-z0-9]+", "-", senza_accenti.lower()).strip("-")
    return nome[:30].rstrip("-")


def durata_wav(percorso):
    """Durata in secondi di un .wav; None se non e' un .wav valido."""
    try:
        with wave.open(str(percorso), "rb") as file:
            frequenza = file.getframerate()
            return file.getnframes() / frequenza if frequenza > 0 else None
    except (wave.Error, EOFError):
        return None


def salva_titoli():
    """Riscrive campioni/voci.json in modo atomico: prima un file temporaneo, poi lo scambio."""
    temporaneo = FILE_TITOLI.with_suffix(".json.part")
    temporaneo.write_text(json.dumps(titoli, ensure_ascii=False, indent=2, sort_keys=True), encoding="utf-8")
    os.replace(temporaneo, FILE_TITOLI)


@app.post("/voci")
def nuova_voce():
    """
    multipart/form-data: nome = il nome da mostrare ("Maria Rossì"), campione = un .wav di 5-60 secondi.
    201 {"nome": id, "titolo": ...} | 400 dati sbagliati | 409 id gia' usato o riservato | 413 file troppo grande
    | 500 Chatterbox non riesce ad analizzare il campione (il file non resta in campioni/).
    """
    titolo = (request.form.get("nome") or "").strip()
    if not titolo or len(titolo) > MAX_TITOLO:
        return jsonify(errore=f"Il nome e' obbligatorio, al massimo {MAX_TITOLO} caratteri"), 400
    nome = id_da_titolo(titolo)
    if not NOME_VOCE.fullmatch(nome):
        return jsonify(errore="Il nome deve contenere almeno una lettera o un numero"), 400
    file = request.files.get("campione")
    if file is None:
        return jsonify(errore="Manca il campione della voce (campo 'campione')"), 400

    with registrazione:
        if nome in RISERVATI or nome in voci:
            return jsonify(errore=f"Esiste gia' una voce con questo nome: {nome}"), 409

        CARTELLA_CAMPIONI.mkdir(exist_ok=True)
        # Prima in un file temporaneo ".nuova-xxxx.wav" (finisce in .wav: chi legge l'audio guarda anche l'estensione).
        # Se restasse li' dopo un crash, all'avvio verrebbe saltato: il punto nel nome non e' ammesso.
        # In campioni/<id>.wav arriva solo un campione controllato e analizzato
        fd, nome_temporaneo = tempfile.mkstemp(prefix=".nuova-", suffix=".wav", dir=CARTELLA_CAMPIONI)
        os.close(fd)
        temporaneo = Path(nome_temporaneo)
        try:
            file.save(temporaneo)
            durata = durata_wav(temporaneo)
            if durata is None:
                return jsonify(errore="Il campione deve essere un file .wav"), 400
            if not DURATA_MINIMA_SECONDI <= durata <= DURATA_MASSIMA_SECONDI:
                return jsonify(errore=f"Il campione deve durare tra {DURATA_MINIMA_SECONDI} e "
                                      f"{DURATA_MASSIMA_SECONDI} secondi (questo: {durata:.1f} s)"), 400

            # L'analisi usa la GPU e modello.conds: passa dalla fila come un lettore (e' una persona che aspetta)
            fila.entra_lettore()
            try:
                prepara_voce(nome, temporaneo)
            except Exception as e:
                print(f"ERRORE nell'analisi del campione di '{nome}': {type(e).__name__}: {e}")
                return jsonify(errore=f"Chatterbox non e' riuscito ad analizzare la voce: {type(e).__name__}"), 500
            finally:
                if modello.conds is not None:      # in caso di errore a meta'
                    modello.conds = None
                torch.cuda.empty_cache()
                fila.esci(True)

            os.replace(temporaneo, CARTELLA_CAMPIONI / f"{nome}.wav")   # la voce e' buona: diventa definitiva
            titoli[nome] = titolo
            salva_titoli()
        finally:
            temporaneo.unlink(missing_ok=True)     # se qualcosa e' andato storto, niente file a meta'

    print(f"Voce nuova: '{nome}' ({titolo}), {durata:.1f} s — voci disponibili: {sorted(voci)}")
    return jsonify(nome=nome, titolo=titolo), 201



@app.delete("/voci/<nome>")
def elimina_voce(nome):
    """
    Elimina una voce: esce dalla RAM, campioni/<id>.wav e la sua riga di voci.json vengono cancellati.
    204 eliminata | 400 id non ammesso | 403 voce che non si puo' eliminare | 404 non c'e'
    | 500 il file non si cancella (la voce resta com'era).
    Non si eliminano: riccardo (Piper), la voce di serie e la predefinita del server (giuseppe nel Dockerfile):
    senza, le richieste senza voce non avrebbero piu' chi le legge.
    """
    if not NOME_VOCE.fullmatch(nome):
        return jsonify(errore=f"Nome di voce non valido: {nome}"), 400
    if nome in RISERVATI or nome == voce_iniziale:
        return jsonify(errore=f"La voce '{nome}' non si può eliminare: è quella predefinita"), 403

    with registrazione:                     # niente eliminazioni a meta' di una registrazione (e viceversa)
        if nome not in voci:
            return jsonify(errore=f"Voce non trovata: {nome}"), 404
        # prima il file: se non si cancella (es. permessi), la voce resta intera e funzionante
        try:
            (CARTELLA_CAMPIONI / f"{nome}.wav").unlink(missing_ok=True)
        except OSError as e:
            print(f"ERRORE: non riesco a cancellare il campione di '{nome}': {e}")
            return jsonify(errore=f"Il campione della voce non si cancella: {type(e).__name__}"), 500
        del voci[nome]                      # la RAM si libera appena nessuna frase in corso la sta usando
        if titoli.pop(nome, None) is not None:
            salva_titoli()

    print(f"Voce eliminata: '{nome}' — voci disponibili: {sorted(voci)}")
    return "", 204


if __name__ == "__main__":
    app.run(host=HOST, port=PORTA, threaded=True)