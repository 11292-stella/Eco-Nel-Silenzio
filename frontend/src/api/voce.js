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
