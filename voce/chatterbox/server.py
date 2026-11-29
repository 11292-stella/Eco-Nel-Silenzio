# Server di Chatterbox (voce clonata) per il servizio voce.
# Parla "come Piper": POST /synthesize con {"text": ...} → risponde con un .wav.
# In piu' sa tenere PIU' VOCI: ogni file campioni/<nome>.wav e' una voce, analizzata UNA volta all'avvio.
#
# Come si avvia (PowerShell). Per ora usa l'ambiente di prova-voce (Chatterbox + torch con la GPU):
#   cd "C:\Users\stell\Desktop\ultimi progetti\Eco_Nel_Silenzio\voce\chatterbox"
#   & "C:\Users\stell\Desktop\ultimi progetti\prova-voce\.venv\Scripts\Activate.ps1"
#   python server.py giuseppe        (giuseppe = la voce usata quando la richiesta non ne chiede una)
#   python server.py                 (senza nome: la voce predefinita di Chatterbox)
#
# Prove da un secondo PowerShell:
#   Invoke-RestMethod http://127.0.0.1:5051/voci
#   Invoke-WebRequest -Uri http://127.0.0.1:5051/synthesize -Method Post -ContentType "application/json; charset=utf-8" -Body '{"text":"Era una notte buia.","voce":"stella"}' -OutFile prova.wav
#   Invoke-WebRequest -Uri http://127.0.0.1:5051/synthesize -Method Post -ContentType "application/json; charset=utf-8" -Body '{"text":"3."}'
#     → 500 con {"errore": ...}: bug di Chatterbox con i testi cortissimi (il servizio voce usera' Riccardo)
#
# Prima di usarlo: riavviare il PC se la GPU e' rimasta in P8 dopo una sospensione (nvidia-smi durante la generazione: P0/P2).
# I campioni sono voci di persone: NON vanno su GitHub (cartella campioni/ nel .gitignore).

import io
import re
import sys
import threading
import time
import wave
from pathlib import Path

import numpy as np
import torch
from flask import Flask, Response, jsonify, request

from chatterbox.mtl_tts import ChatterboxMultilingualTTS

PORTA = 5051                 # Piper e' sulla 5050: possono restare accesi tutti e due
SEME = 42                    # seme fisso: la voce resta piu' uguale da una frase all'altra
LINGUA = "it"
PREDEFINITA = "predefinita"  # la voce che Chatterbox ha di suo

CARTELLA_CAMPIONI = Path(__file__).resolve().parent / "campioni"
# Nomi ammessi: come i temi di immagini. Il nome arriva da fuori (JSON): niente "..", "/", spazi
NOME_VOCE = re.compile(r"[a-z0-9_-]+")

app = Flask(__name__)

# La GPU e' una sola e il modello anche: una frase alla volta.
# Il lucchetto protegge ANCHE il cambio di voce (modello.conds): senza, due richieste insieme
# potrebbero leggere una frase con la voce dell'altra.
gpu = threading.Lock()

print("Carico il modello (la prima volta ci vuole un po')...")
inizio = time.time()
modello = ChatterboxMultilingualTTS.from_pretrained(device="cuda")
print(f"Modello caricato in {time.time() - inizio:.1f} s")

# nome della voce → il campione gia' analizzato (le "conditionals" di Chatterbox)
voci = {}
if modello.conds is not None:
    voci[PREDEFINITA] = modello.conds


def carica_voci():
    """Analizza una volta sola ogni campioni/<nome>.wav (e' la parte lenta: dopo, ogni frase costa meno)."""
    if not CARTELLA_CAMPIONI.is_dir():
        print(f"ATTENZIONE: cartella dei campioni non trovata: {CARTELLA_CAMPIONI}")
        return
    for campione in sorted(CARTELLA_CAMPIONI.glob("*.wav")):
        nome = campione.stem
        if not NOME_VOCE.fullmatch(nome):
            print(f"ATTENZIONE: nome non ammesso, salto il file: {campione.name}")
            continue
        inizio_voce = time.time()
        modello.prepare_conditionals(str(campione))
        voci[nome] = modello.conds          # prepare_conditionals crea un oggetto nuovo ogni volta
        print(f"Voce '{nome}' pronta in {time.time() - inizio_voce:.1f} s")


carica_voci()

voce_iniziale = sys.argv[1] if len(sys.argv) > 1 else PREDEFINITA
if voce_iniziale not in voci:
    print(f"ERRORE: la voce '{voce_iniziale}' non esiste. Voci disponibili: {sorted(voci)}")
    sys.exit(1)
print(f"Voci disponibili: {sorted(voci)} — senza richiesta si usa: {voce_iniziale}")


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
    return jsonify(voci=sorted(voci), predefinita=voce_iniziale)


@app.post("/synthesize")
def sintetizza():
    dati = request.get_json(silent=True) or {}
    testo = (dati.get("text") or "").strip()
    if not testo:
        return jsonify(errore="Manca il testo"), 400

    voce = dati.get("voce") or voce_iniziale
    if voce not in voci:
        # 404: voce sconosciuta. Il servizio voce lo trattera' come "Chatterbox non disponibile" → Riccardo
        return jsonify(errore=f"Voce non trovata: {voce}"), 404
    # length_scale e noise_scale (di Piper) vengono ignorati

    arrivo = time.time()
    with gpu:
        attesa = time.time() - arrivo          # quanto e' rimasta in fila dietro ad altre frasi
        try:
            modello.conds = voci[voce]         # la voce di questa frase
            torch.manual_seed(SEME)
            inizio_frase = time.time()
            audio = modello.generate(testo, language_id=LINGUA)
            tempo = time.time() - inizio_frase
        except Exception as e:
            # Es. testi cortissimi come "3.": Chatterbox va in IndexError (bug della libreria).
            # Niente pagina HTML: un JSON chiaro e una riga leggibile nel log. Il server resta acceso.
            print(f"[{voce:>11}] ERRORE su {testo!r}: {type(e).__name__}: {e}")
            return jsonify(errore=f"Chatterbox non e' riuscito a leggere la frase: {type(e).__name__}"), 500

    durata = audio.shape[-1] / modello.sr
    rapporto = tempo / durata if durata > 0 else 0
    print(f"[{voce:>11}] [{len(testo):4d} car.] fila {attesa:5.1f} s | generata in {tempo:5.1f} s | "
          f"audio {durata:5.1f} s | rapporto {rapporto:.2f} | {testo[:40]}")

    return Response(in_wav(audio, modello.sr), mimetype="audio/wav")


if __name__ == "__main__":
    # 127.0.0.1 e non localhost (la solita storia di IPv6 su Windows)
    app.run(host="127.0.0.1", port=PORTA, threaded=True)