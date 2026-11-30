import { useEffect, useState } from 'react'
import { elencoVoci } from '../api/voce'
import '../styles/SelettoreVoce.css'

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

  // L'elenco si carica una volta sola, quando si apre il libro
  useEffect(() => {
    let attivo = true
    elencoVoci()
      .then((dati) => { if (attivo) setElenco(dati) })
      .catch((err) => console.warn('Voci non disponibili:', err.message))
    return () => { attivo = false }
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
