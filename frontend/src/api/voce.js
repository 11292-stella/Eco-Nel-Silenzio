// Le chiamate al servizio voce (Riccardo con Piper, le voci clonate con Chatterbox).
// Il percorso e' relativo: in sviluppo il proxy di Vite lo gira al gateway (8080), che lo manda a voce (8082).
const BASE = "/api/voce";

/**
 * L'indirizzo dell'mp3 di una frase.
 * Non serve fetch: lo si da' direttamente a new Audio(...) e il browser scarica e suona.
 * encodeURIComponent trasforma spazi, accenti e « » in caratteri sicuri per un indirizzo.
 *
 * @param testo la frase da leggere
 * @param voce  la voce scelta ("riccardo", "giuseppe"...); senza, decide il servizio (application.properties)
 */
export function urlVoce(testo, voce) {
  const url = `${BASE}/sintesi?testo=${encodeURIComponent(testo)}`;
  return voce ? `${url}&voce=${encodeURIComponent(voce)}` : url;
}

/**
 * Le voci che il lettore puo' scegliere, Riccardo sempre per primo.
 * { voci: [{ nome: "riccardo", titolo: "Riccardo", clonata: false }, ...], predefinita: "giuseppe" }
 * Se Chatterbox e' spento, c'e' solo Riccardo.
 */
export async function elencoVoci() {
  const risposta = await fetch(`${BASE}/voci`);
  if (!risposta.ok) {
    throw new Error(`Errore ${risposta.status} nel caricare le voci`);
  }
  return risposta.json();
}

/**
 * Una voce nuova registrata dal microfono (POST /api/voce/voci, multipart).
 * Il servizio voce la converte in .wav con ffmpeg e la passa a Chatterbox, che la analizza:
 * ci vogliono alcuni secondi.
 *
 * @param nome          il nome da mostrare, es. "Maria Rossì" (al massimo 40 caratteri)
 * @param registrazione il Blob di MediaRecorder (webm in Chrome/Firefox, mp4 in Safari), 5-60 secondi
 * @returns { nome: "maria-rossi", titolo: "Maria Rossì" }
 * @throws Error con il messaggio del servizio e lo stato in err.status
 *         (400 registrazione o nome non validi, 409 nome gia' usato, 413 troppo grande, 503 Chatterbox spento)
 */
export async function aggiungiVoce(nome, registrazione) {
  const dati = new FormData();
  dati.append("nome", nome.trim());
  // il nome del file non conta (il servizio sceglie il suo), ma l'estensione aiuta a leggere i log
  dati.append("registrazione", registrazione, `registrazione.${estensione(registrazione.type)}`);

  // NON mettere l'header Content-Type: lo scrive il browser, con il "boundary" giusto
  const risposta = await fetch(`${BASE}/voci`, { method: "POST", body: dati });

  if (!risposta.ok) {
    let messaggio = `Errore ${risposta.status} nell'aggiungere la voce`;
    try {
      const errore = await risposta.json();
      if (errore.message) messaggio = errore.message;
    } catch {
      // risposta senza JSON (es. il gateway spento): resta il messaggio generico
    }
    const err = new Error(messaggio);
    err.status = risposta.status;
    throw err;
  }

  return risposta.json();
}

// "audio/webm;codecs=opus" → "webm", "audio/mp4" → "mp4"
function estensione(tipo) {
  const sottotipo = (tipo || "").split(";")[0].split("/")[1];
  return sottotipo || "audio";
}

/**
 * Elimina una voce registrata (DELETE /api/voce/voci/{nome}): Chatterbox la toglie e cancella il campione.
 * @param nome l'id della voce, es. "maria-rossi"
 * @throws Error con il messaggio del servizio e lo stato in err.status
 *         (403 la voce predefinita o Riccardo, 404 non c'e' piu', 503 Chatterbox spento)
 */
export async function eliminaVoce(nome) {
  const risposta = await fetch(`${BASE}/voci/${encodeURIComponent(nome)}`, { method: "DELETE" });

  if (!risposta.ok) {
    let messaggio = `Errore ${risposta.status} nell'eliminare la voce`;
    try {
      const errore = await risposta.json();
      if (errore.message) messaggio = errore.message;
    } catch {
      // risposta senza JSON: resta il messaggio generico
    }
    const err = new Error(messaggio);
    err.status = risposta.status;
    throw err;
  }
  // 204: niente da leggere
}
