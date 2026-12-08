import { useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { elencoVoci, eliminaVoce, urlVoce } from '../api/voce'
import CorniceAntica from '../components/CorniceAntica'
import RegistraVoce from '../components/RegistraVoce'
import { dimenticaVoce } from '../hooks/useVoceNarrante'
import '../styles/Libreria.css'          // titolo, sottotitolo e fregio come la libreria
import '../styles/ConfermaElimina.css'   // la finestra di conferma di pergamena
import '../styles/Voci.css'

/**
 * La pagina delle voci: /voci
 * Tutte le voci che possono leggere i libri, con un ascolto di prova.
 * Si registra una voce nuova (lo stesso registratore della plancia) e si eliminano quelle registrate.
 * Non si eliminano Riccardo (Piper) e la voce predefinita: il servizio risponderebbe 403.
 */
export default function Voci() {
  const [elenco, setElenco] = useState({ voci: [], predefinita: null })
  const [caricamento, setCaricamento] = useState(true)
  const [errore, setErrore] = useState(null)

  const [registratoreAperto, setRegistratoreAperto] = useState(false)
  const [appenaAggiunta, setAppenaAggiunta] = useState(null)   // per evidenziare la voce nuova

  // --- Eliminazione ---
  const [daEliminare, setDaEliminare] = useState(null)
  const [eliminazioneInCorso, setEliminazioneInCorso] = useState(false)
  const [erroreEliminazione, setErroreEliminazione] = useState(null)

  // --- Ascolto di prova: una voce alla volta ---
  const [inAscolto, setInAscolto] = useState(null)        // { nome, stato: 'prepara' | 'suona' }
  const audio = useRef(null)

  useEffect(() => {
    let attivo = true
    elencoVoci()
      .then((dati) => {
        if (attivo) setElenco(dati)
      })
      .catch((err) => {
        if (attivo) setErrore(err.message)
      })
      .finally(() => {
        if (attivo) setCaricamento(false)
      })
    return () => {
      attivo = false
      spegni(audio)                    // uscendo dalla pagina, la prova smette di suonare
    }
  }, [])

  function ricarica() {
    return elencoVoci()
      .then(setElenco)
      .catch((err) => setErrore(err.message))
  }

  // --- Ascolto di prova ---
  function fermaAudio() {
    spegni(audio)
  }

  function ascolta(voce) {
    const giaQuesta = inAscolto?.nome === voce.nome
    fermaAudio()
    setInAscolto(null)
    if (giaQuesta) return              // secondo clic sulla stessa voce: stop

    // la frase si genera al momento: con le voci clonate ci vogliono alcuni secondi
    const prova = new Audio(urlVoce(fraseDiProva(voce.titolo), voce.nome))
    audio.current = prova
    setInAscolto({ nome: voce.nome, stato: 'prepara' })
    prova.onplaying = () => setInAscolto({ nome: voce.nome, stato: 'suona' })
    prova.onended = () => {
      if (audio.current === prova) setInAscolto(null)
    }
    prova.onerror = () => {
      if (audio.current === prova) setInAscolto(null)
    }
    prova.play().catch(() => {
      if (audio.current === prova) setInAscolto(null)
    })
  }

  // --- Registrazione ---
  function voceAggiunta(voce) {
    setRegistratoreAperto(false)
    setAppenaAggiunta(voce.nome)
    ricarica()
  }

  // --- Eliminazione ---
  function chiediConferma(voce) {
    setErroreEliminazione(null)
    setDaEliminare(voce)
  }

  function annulla() {
    setDaEliminare(null)
    setErroreEliminazione(null)
  }

  async function confermaEliminazione() {
    setEliminazioneInCorso(true)
    setErroreEliminazione(null)
    try {
      await eliminaVoce(daEliminare.nome)
      eliminata(daEliminare.nome)
    } catch (err) {
      if (err.status === 404) {
        eliminata(daEliminare.nome)      // non c'era piu' (eliminata da un'altra finestra): va bene lo stesso
      } else {
        setErroreEliminazione(err.message)   // la finestra resta aperta e mostra l'errore
      }
    } finally {
      setEliminazioneInCorso(false)
    }
  }

  function eliminata(nome) {
    if (inAscolto?.nome === nome) {
      fermaAudio()
      setInAscolto(null)
    }
    dimenticaVoce(nome)                  // se era la voce scelta nel lettore, si torna alla predefinita
    setElenco((attuale) => ({ ...attuale, voci: attuale.voci.filter((v) => v.nome !== nome) }))
    setDaEliminare(null)
  }

  const chatterboxAcceso = elenco.voci.some((v) => v.clonata)

  return (
    <CorniceAntica>
      <h2 className="libreria-titolo">Le voci</h2>
      <p className="libreria-sottotitolo">Chi legge le tue storie</p>
      <span className="libreria-fregio" aria-hidden="true">✦ ❦ ✦</span>

      <div className="voci-registra">
        <button
          type="button"
          className="btn btn-apri-registra"
          onClick={() => {
            fermaAudio()
            setInAscolto(null)
            setRegistratoreAperto(true)
          }}
          disabled={caricamento || !chatterboxAcceso}
          data-testid="voci-registra"
        >
          🎙 Registra una nuova voce
        </button>
        {!caricamento && !errore && !chatterboxAcceso && (
          <p className="voci-nota" data-testid="voci-chatterbox-spento">
            Le voci clonate compaiono quando Chatterbox è acceso (all'avvio ci mette fino a 2 minuti).
          </p>
        )}
      </div>

      {caricamento ? (
        <div className="stato-libreria" data-testid="voci-caricamento">
          <div className="spinner-border spinner-border-sm me-2" role="status" />
          Caricamento delle voci...
        </div>
      ) : errore ? (
        <div className="alert alert-danger" role="alert" data-testid="voci-errore">
          {errore}
        </div>
      ) : (
        <ul className="voci-elenco" data-testid="voci-elenco">
          {elenco.voci.map((v) => {
            const predefinita = v.nome === elenco.predefinita
            const eliminabile = v.clonata && !predefinita
            const stato = inAscolto?.nome === v.nome ? inAscolto.stato : null
            return (
              <li
                key={v.nome}
                className={`voce-scheda ${v.nome === appenaAggiunta ? 'voce-scheda-nuova' : ''}`}
                data-testid={`voci-voce-${v.nome}`}
              >
                <div className="voce-scheda-nome">
                  {v.clonata && <span className="voce-scheda-stella" aria-hidden="true">✦</span>}
                  {v.titolo}
                </div>
                <div className="voce-scheda-tipo">
                  {v.clonata ? 'voce clonata' : 'voce sintetica (Piper)'}
                  {predefinita && <span className="voce-scheda-predefinita">predefinita</span>}
                </div>

                <div className="voce-scheda-azioni">
                  <button
                    type="button"
                    className="btn btn-annulla-antico btn-sm"
                    onClick={() => ascolta(v)}
                    aria-pressed={stato !== null}
                    data-testid={`voci-ascolta-${v.nome}`}
                  >
                    {stato === 'prepara' ? (
                      <>
                        <span className="spinner-border spinner-border-sm me-1" role="status" />
                        preparo…
                      </>
                    ) : stato === 'suona' ? '■ ferma' : '▶ ascolta'}
                  </button>

                  {eliminabile && (
                    <button
                      type="button"
                      className="btn btn-elimina-antico btn-sm"
                      onClick={() => chiediConferma(v)}
                      data-testid={`voci-elimina-${v.nome}`}
                    >
                      elimina
                    </button>
                  )}
                </div>
              </li>
            )
          })}
        </ul>
      )}

      {registratoreAperto && (
        <RegistraVoce onChiudi={() => setRegistratoreAperto(false)} onAggiunta={voceAggiunta} />
      )}

      {daEliminare && (
        <ConfermaEliminaVoce
          voce={daEliminare}
          inCorso={eliminazioneInCorso}
          errore={erroreEliminazione}
          onConferma={confermaEliminazione}
          onAnnulla={annulla}
        />
      )}
    </CorniceAntica>
  )
}

// Ferma l'ascolto di prova e libera l'audio (fuori dal componente: la usa anche la pulizia dell'effetto)
function spegni(audioRef) {
  if (audioRef.current) {
    audioRef.current.pause()
    audioRef.current.removeAttribute('src')   // smette di scaricare (src = '' chiederebbe la pagina stessa)
    audioRef.current = null
  }
}

// La frase dell'ascolto di prova: si presenta con il suo nome
function fraseDiProva(titolo) {
  return `Buonasera, sono ${titolo}. Stasera leggerò io la tua storia.`
}

/**
 * La conferma prima di eliminare una voce: la stessa pergamena di ConfermaElimina (quella dei libri),
 * con il testo adatto a una voce. Portale nel <body>, come l'altra (la cornice intrappola i position: fixed).
 */
function ConfermaEliminaVoce({ voce, inCorso, errore, onConferma, onAnnulla }) {
  return createPortal(
    <>
      <div
        className="modal d-block modal-pergamena"
        tabIndex="-1"
        role="dialog"
        aria-modal="true"
        aria-labelledby="titoloEliminaVoce"
        data-testid="conferma-elimina-voce"
      >
        <div className="modal-dialog modal-dialog-centered">
          <div className="modal-content">
            <div className="modal-header">
              <h5 className="modal-title" id="titoloEliminaVoce">Eliminare la voce?</h5>
              <button type="button" className="btn-close" aria-label="Chiudi" onClick={onAnnulla} disabled={inCorso} />
            </div>

            <div className="modal-body">
              <p className="mb-0">
                Vuoi davvero eliminare la voce <strong>«{voce.titolo}»</strong>?
                La registrazione viene cancellata e la voce non potrà più leggere i libri.
                Per riaverla bisognerà registrarla di nuovo.
              </p>
              {errore && (
                <div className="alert alert-danger mt-3 mb-0" role="alert" data-testid="conferma-elimina-voce-errore">
                  {errore}
                </div>
              )}
            </div>

            <div className="modal-footer">
              <button
                type="button"
                className="btn btn-annulla-antico"
                onClick={onAnnulla}
                disabled={inCorso}
                data-testid="conferma-elimina-voce-annulla"
              >
                Annulla
              </button>
              <button
                type="button"
                className="btn btn-elimina-antico"
                onClick={onConferma}
                disabled={inCorso}
                data-testid="conferma-elimina-voce-ok"
              >
                {inCorso ? 'Eliminazione...' : 'Elimina'}
              </button>
            </div>
          </div>
        </div>
      </div>
      <div className="modal-backdrop fade show" />
    </>,
    document.body,
  )
}
