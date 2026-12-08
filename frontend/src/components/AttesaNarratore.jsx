import '../styles/AttesaNarratore.css'

/**
 * L'attesa sopra la pagina di testo, mentre il narratore prepara il foglio (come un video che carica).
 * Una piuma che scrive, la candela che tremola e una riga d'inchiostro che si allunga.
 * Compare con mezzo secondo di ritardo (nel CSS): se il foglio e' gia' pronto, non lampeggia.
 *
 * @param valore quanto e' pronto, tra 0 e 1 (1 = il narratore parte)
 */
export default function AttesaNarratore({ valore }) {
  const percentuale = Math.round(Math.min(Math.max(valore, 0), 1) * 100)

  return (
    <div className="attesa-narratore" role="status" aria-live="polite" data-testid="lettura-attesa">
      <div className="attesa-scena" aria-hidden="true">
        <span className="attesa-candela">
          <span className="attesa-fiamma" />
        </span>
        <span className="attesa-piuma">✒</span>
      </div>

      <p className="attesa-testo">Il narratore si prepara…</p>

      <div
        className="attesa-inchiostro"
        role="progressbar"
        aria-label="Preparazione della voce"
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={percentuale}
      >
        <span className="attesa-inchiostro-riga" style={{ width: `${percentuale}%` }} />
      </div>
      <p className="attesa-nota">Le pagine già ascoltate partono subito</p>
    </div>
  )
}
