import { useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { aggiungiVoce } from '../api/voce'
import '../styles/ConfermaElimina.css'   // la finestra di pergamena e i pulsanti antichi
import '../styles/RegistraVoce.css'

// Gli stessi limiti di Chatterbox (5-60 s) e del servizio voce (nome max 40 caratteri, 15 MB).
// Il minimo qui e' un po' piu' alto: il microfono parte con un attimo di ritardo e Chatterbox
// misura la durata del .wav, non quella del timer
const MIN_SECONDI = 7
const MAX_SECONDI = 60
const MAX_NOME = 40
const MAX_MB = 15

// Il formato della registrazione: il primo che il browser sa fare (Chrome/Firefox webm, Safari mp4)
const FORMATI = ['audio/webm;codecs=opus', 'audio/webm', 'audio/ogg;codecs=opus', 'audio/mp4']

// Il testo da leggere ad alta voce: circa 20 secondi, con frasi lunghe e corte, domande e pause,
// cosi' Chatterbox sente la voce in tanti modi diversi
const TESTO_DA_LEGGERE = `La candela era quasi consumata, ma nessuno nella stanza aveva voglia di accenderne un'altra.
Fuori la pioggia batteva sui vetri, lenta e paziente, come qualcuno che bussa senza fretta.
«Chi c'è?» chiese una voce dal fondo del corridoio. Nessuno rispose.
Allora aprii il libro alla prima pagina, presi fiato, e cominciai a leggere.`

/**
 * La finestra per registrare la propria voce e aggiungerla alla plancia.
 *
 *   pronto → 🎙 registra → (timer, max 60 s) ■ ferma → ▶ riascolta → nome → aggiungi
 *
 * La registrazione resta nel browser finche' non si preme "Aggiungi la voce":
 * solo allora va al servizio voce (POST /api/voce/voci), che la passa a Chatterbox.
 * La finestra va montata solo quando serve: chiudendola (smontandola) si spegne il microfono.
 *
 * @param onChiudi   chiusa senza aggiungere niente
 * @param onAggiunta la voce e' stata aggiunta: riceve { nome: "maria-rossi", titolo: "Maria Rossì" }
 */
export default function RegistraVoce({ onChiudi, onAggiunta }) {
  // pronto | registra | riascolta | invio
  const [fase, setFase] = useState('pronto')
  const [secondi, setSecondi] = useState(0)
  const [registrazione, setRegistrazione] = useState(null)   // { blob, url, secondi }
  const [nome, setNome] = useState('')
  const [errore, setErrore] = useState(null)

  const registratore = useRef(null)   // il MediaRecorder
  const microfono = useRef(null)      // lo stream: va spento, altrimenti il pallino rosso del browser resta acceso
  const timer = useRef(null)
  const urlAttuale = useRef(null)     // per liberare la memoria del riascolto
  const campoNome = useRef(null)

  // Chiudendo la finestra: microfono spento, timer fermo, memoria del riascolto liberata
  useEffect(() => {
    return () => {
      clearInterval(timer.current)
      if (registratore.current?.state === 'recording') {
        registratore.current.onstop = null
        registratore.current.stop()
      }
      spegniMicrofono()
      if (urlAttuale.current) URL.revokeObjectURL(urlAttuale.current)
    }
  }, [])

  // Esc chiude (ma non durante l'invio: la voce potrebbe arrivare lo stesso)
  useEffect(() => {
    function tasto(e) {
      if (e.key === 'Escape' && fase !== 'invio') onChiudi()
    }
    window.addEventListener('keydown', tasto)
    return () => window.removeEventListener('keydown', tasto)
  }, [fase, onChiudi])

  function spegniMicrofono() {
    microfono.current?.getTracks().forEach((traccia) => traccia.stop())
    microfono.current = null
  }

  async function inizia() {
    setErrore(null)
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
      setErrore('Questo browser non permette di registrare dal microfono.')
      return
    }

    let stream
    try {
      // qui il browser chiede il permesso del microfono (solo la prima volta)
      stream = await navigator.mediaDevices.getUserMedia({
        audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true },
      })
    } catch (err) {
      setErrore(messaggioMicrofono(err))
      return
    }
    microfono.current = stream

    const formato = FORMATI.find((f) => MediaRecorder.isTypeSupported(f))
    const recorder = new MediaRecorder(stream, formato ? { mimeType: formato } : undefined)
    const pezzi = []
    recorder.ondataavailable = (e) => {
      if (e.data.size > 0) pezzi.push(e.data)
    }
    recorder.onstop = () => {
      clearInterval(timer.current)
      spegniMicrofono()
      const durata = (Date.now() - inizio) / 1000
      const blob = new Blob(pezzi, { type: recorder.mimeType || formato || 'audio/webm' })
      if (urlAttuale.current) URL.revokeObjectURL(urlAttuale.current)
      urlAttuale.current = URL.createObjectURL(blob)
      setRegistrazione({ blob, url: urlAttuale.current, secondi: durata })
      setFase('riascolta')
      if (durata < MIN_SECONDI) {
        setErrore(`La registrazione è troppo corta: servono almeno ${MIN_SECONDI} secondi. Riprova leggendo tutto il testo.`)
      } else if (blob.size > MAX_MB * 1024 * 1024) {
        setErrore(`La registrazione supera i ${MAX_MB} MB. Riprova con una registrazione più corta.`)
      }
    }

    const inizio = Date.now()
    recorder.start()
    registratore.current = recorder
    setRegistrazione(null)
    setSecondi(0)
    setFase('registra')

    // il timer: si ferma da solo a 60 secondi
    timer.current = setInterval(() => {
      const passati = (Date.now() - inizio) / 1000
      setSecondi(Math.floor(passati))
      if (passati >= MAX_SECONDI) ferma()
    }, 250)
  }

  function ferma() {
    clearInterval(timer.current)
    if (registratore.current?.state === 'recording') registratore.current.stop()   // poi arriva onstop
  }

  function rifai() {
    setErrore(null)
    setRegistrazione(null)
    setFase('pronto')
  }

  const nomePulito = nome.trim()
  const nomeValido = nomePulito.length > 0 && nomePulito.length <= MAX_NOME && /[\p{L}\p{N}]/u.test(nomePulito)
  const registrazioneValida = registrazione
    && registrazione.secondi >= MIN_SECONDI
    && registrazione.blob.size <= MAX_MB * 1024 * 1024
  const puoiInviare = fase === 'riascolta' && registrazioneValida && nomeValido

  async function invia(evento) {
    evento.preventDefault()   // il form non deve ricaricare la pagina
    if (!puoiInviare) return

    setFase('invio')
    setErrore(null)
    try {
      const voce = await aggiungiVoce(nomePulito, registrazione.blob)
      onAggiunta(voce)
    } catch (err) {
      setFase('riascolta')
      setErrore(err.message)
      // nome gia' usato: si corregge il nome, la registrazione va bene cosi'
      if (err.status === 409) campoNome.current?.focus()
    }
  }

  return createPortal(
    <>
      <div
        className="modal d-block modal-pergamena"
        tabIndex="-1"
        role="dialog"
        aria-modal="true"
        aria-labelledby="titoloRegistraVoce"
        data-testid="registra-voce"
      >
        <div className="modal-dialog modal-dialog-centered modal-lg">
          <form className="modal-content" onSubmit={invia}>
            <div className="modal-header">
              <h5 className="modal-title" id="titoloRegistraVoce">🎙 Presta la tua voce al narratore</h5>
              <button
                type="button"
                className="btn-close"
                aria-label="Chiudi"
                onClick={onChiudi}
                disabled={fase === 'invio'}
              />
            </div>

            <div className="modal-body">
              <p className="registra-spiegazione">
                Leggi ad alta voce il testo qui sotto, con calma e con la tua voce di sempre,
                in una stanza silenziosa. Bastano <strong>15-20 secondi</strong> (da {MIN_SECONDI} a {MAX_SECONDI}).
              </p>

              <blockquote className="registra-testo" data-testid="registra-testo">
                {TESTO_DA_LEGGERE}
              </blockquote>

              {/* --- registra / ferma / timer --- */}
              <div className="registra-comandi">
                {fase === 'registra' ? (
                  <button type="button" className="btn btn-elimina-antico registra-pulsante" onClick={ferma} data-testid="registra-ferma">
                    ■ Ferma
                  </button>
                ) : (
                  <button
                    type="button"
                    className="btn btn-elimina-antico registra-pulsante"
                    onClick={fase === 'pronto' ? inizia : () => { rifai(); inizia() }}
                    disabled={fase === 'invio'}
                    data-testid="registra-inizia"
                  >
                    🎙 {fase === 'pronto' ? 'Registra' : 'Registra di nuovo'}
                  </button>
                )}

                {fase === 'registra' && (
                  <span className="registra-timer" aria-live="polite" data-testid="registra-timer">
                    <span className="registra-pallino" aria-hidden="true" />
                    {formatta(secondi)} / {formatta(MAX_SECONDI)}
                    {secondi < MIN_SECONDI && <span className="registra-timer-nota"> · continua a leggere…</span>}
                  </span>
                )}
              </div>

              {/* --- riascolto --- */}
              {registrazione && (
                <div className="registra-riascolto">
                  <span className="registra-etichetta">Riascolta prima di inviare ({formatta(Math.round(registrazione.secondi))}):</span>
                  <audio controls src={registrazione.url} data-testid="registra-riascolto" />
                </div>
              )}

              {/* --- nome --- */}
              {registrazione && (
                <div className="mt-3">
                  <label htmlFor="registra-nome" className="form-label registra-etichetta">
                    Come si chiama questa voce?
                  </label>
                  <input
                    id="registra-nome"
                    ref={campoNome}
                    type="text"
                    className="form-control registra-nome"
                    placeholder="es. Maria Rossi"
                    maxLength={MAX_NOME}
                    value={nome}
                    onChange={(e) => setNome(e.target.value)}
                    disabled={fase === 'invio'}
                    autoComplete="off"
                    data-testid="registra-nome"
                  />
                  <div className="form-text">Comparirà così nella plancia, accanto alle altre voci.</div>
                </div>
              )}

              {errore && (
                <div className="alert alert-danger mt-3 mb-0 py-2" role="alert" data-testid="registra-errore">
                  {errore}
                </div>
              )}
            </div>

            <div className="modal-footer">
              <button
                type="button"
                className="btn btn-annulla-antico"
                onClick={onChiudi}
                disabled={fase === 'invio'}
                data-testid="registra-annulla"
              >
                Annulla
              </button>
              <button
                type="submit"
                className="btn btn-elimina-antico"
                disabled={!puoiInviare}
                data-testid="registra-invia"
              >
                {fase === 'invio' ? (
                  <>
                    <span className="spinner-border spinner-border-sm me-2" role="status" />
                    Il narratore sta imparando la voce…
                  </>
                ) : (
                  'Aggiungi la voce'
                )}
              </button>
            </div>
          </form>
        </div>
      </div>
      <div className="modal-backdrop show" />
    </>,
    document.body,
  )
}

// 7 → "0:07"
function formatta(s) {
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
}

// Gli errori di getUserMedia in italiano
function messaggioMicrofono(err) {
  switch (err?.name) {
    case 'NotAllowedError':
    case 'SecurityError':
      return 'Il permesso del microfono è stato negato. Puoi riattivarlo dal lucchetto accanto all\'indirizzo, poi riprova.'
    case 'NotFoundError':
    case 'OverconstrainedError':
      return 'Non ho trovato nessun microfono collegato.'
    case 'NotReadableError':
      return 'Il microfono è usato da un altro programma. Chiudilo e riprova.'
    default:
      return 'Non è stato possibile usare il microfono.'
  }
}
