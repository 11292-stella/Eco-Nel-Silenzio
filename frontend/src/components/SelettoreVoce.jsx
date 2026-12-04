import { useEffect, useState } from 'react'
import { elencoVoci } from '../api/voce'
import '../styles/SelettoreVoce.css'

// Chatterbox ci mette fino a 2 minuti a caricare il modello: finche' c'e' solo Riccardo
// si richiede l'elenco ogni 30 s, per al massimo 10 minuti
// (online, senza GPU, Chatterbox non c'e' proprio: inutile insistere per sempre)
const RIPROVA_OGNI_MS = 30_000
const MAX_TENTATIVI = 20

/**
 * Le etichette delle voci, nella plancia: [Riccardo] [Giuseppe] [Stella]
 * Le voci arrivano dal servizio voce (GET /api/voce/voci): Riccardo c'e' sempre,
 * le voci clonate solo se Chatterbox risponde. Con una voce sola non c'e' niente da scegliere: non compare.
 *
 * @param voceScelta  la voce scelta dal lettore, o null (nessuna scelta: vale la predefinita del servizio)
 * @param onCambia    il lettore sceglie un'altra voce
 */
export default function SelettoreVoce({ voceScelta, onCambia }) {
  const [elenco, setElenco] = useState({ voci: [], predefinita: null })

  // L'elenco si carica quando si apre il libro; se le voci clonate non ci sono ancora, si riprova da solo
  useEffect(() => {
    let attivo = true
    let timer = null
    let tentativi = 0

    function carica() {
      tentativi++
      elencoVoci()
        .then((dati) => {
          if (!attivo) return
          setElenco(dati)
          if (!dati.voci.some((v) => v.clonata)) riprova()   // solo Riccardo: Chatterbox spento o ancora in caricamento
        })
        .catch((err) => {
          if (!attivo) return
          console.warn('Voci non disponibili:', err.message)
          riprova()
        })
    }

    function riprova() {
      if (tentativi < MAX_TENTATIVI) timer = setTimeout(carica, RIPROVA_OGNI_MS)
    }

    carica()
    // uscendo dal libro: niente piu' tentativi e niente setElenco su un componente che non c'e' piu'
    return () => {
      attivo = false
      clearTimeout(timer)
    }
  }, [])

  if (elenco.voci.length < 2) return null

  // La voce che si sente davvero: quella scelta, se c'e' nell'elenco; altrimenti la predefinita.
  // (es. scelta "stella" ma Chatterbox spento: legge Riccardo, e l'etichetta accesa e' Riccardo.
  //  La scelta resta salvata: quando Chatterbox torna, torna anche Stella)
  const attiva = elenco.voci.some((v) => v.nome === voceScelta) ? voceScelta : elenco.predefinita

  return (
    <div className="selettore-voci" role="group" aria-label="Voce narrante" data-testid="selettore-voce">
      <span className="selettore-voci-titolo" aria-hidden="true">voce</span>
      {elenco.voci.map((v) => (
        <button
          key={v.nome}
          type="button"
          className={`etichetta-voce ${v.nome === attiva ? 'etichetta-voce-attiva' : ''}`}
          aria-pressed={v.nome === attiva}
          title={v.clonata ? `Voce clonata di ${v.titolo}` : 'Voce sintetica (Piper)'}
          onClick={() => onCambia(v.nome)}
          data-testid={`voce-${v.nome}`}
        >
          {v.clonata && <span className="etichetta-voce-stella" aria-hidden="true">✦</span>}
          {v.titolo}
        </button>
      ))}
    </div>
  )
}
