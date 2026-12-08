import { useEffect, useRef, useState } from 'react'
import giuseppinoUrl from '../assets/giuseppino.png'
import { generaLabirinto, scegliUscita } from '../utils/labirinto'

// Le misure del labirinto: DISPARI, per la talpa (le stanze stanno sulle caselle dispari)
const RIGHE = 15
const COLONNE = 21

const CELLA = 32 // lato di una casella, in pixel

// Ogni quanto il labirinto cambia, finche' la porta e' chiusa (in millisecondi: 20000 = 20 secondi)
const CAMBIO_OGNI_MS = 20000

// L'ingresso: da dove parte Giuseppino
const INGRESSO = { riga: 1, colonna: 1 }

// Per ogni freccia: di quanto cambiano riga e colonna
const DIREZIONI = {
  ArrowUp:    { riga: -1, colonna: 0 },
  ArrowDown:  { riga: 1,  colonna: 0 },
  ArrowLeft:  { riga: 0,  colonna: -1 },
  ArrowRight: { riga: 0,  colonna: 1 },
}

/**
 * Il labirinto di Giuseppino.
 *
 * @param portaAperta false = porta chiusa col lucchetto (il narratore si sta preparando):
 *                    il labirinto e la porta cambiano ogni CAMBIO_OGNI_MS.
 *                    true = porta aperta: il labirinto si ferma e si puo' uscire.
 *                    Lo decide chi usa il labirinto.
 */
export default function Labirinto({ portaAperta = false }) {
  const canvasRef = useRef(null)

  // Il labirinto: la talpa lo scava quando il componente compare (la freccia () => = una volta sola).
  // Finche' la porta e' chiusa, ogni tanto ne scava uno nuovo (setMappa)
  const [mappa, setMappa] = useState(() => generaLabirinto(RIGHE, COLONNE))

  // L'uscita: una stanza lontana dall'ingresso; cambia insieme al labirinto (setUscita)
  const [uscita, setUscita] = useState(() => scegliUscita(RIGHE, COLONNE, INGRESSO))

  // Dove si trova Giuseppino: parte dall'ingresso
  const [pos, setPos] = useState(INGRESSO)

  // Una scatolina con la posizione sempre aggiornata, per chi gira da solo (l'intervallo).
  // Cambiarla NON fa ridisegnare: e' solo un promemoria
  const posRef = useRef(pos)
  useEffect(() => {
    posRef.current = pos
  }, [pos])

  // L'immagine di Giuseppino: null finche' il browser non l'ha caricata
  const [immagine, setImmagine] = useState(null)

  // Giuseppino e' arrivato? Non e' uno stato: si calcola dalla posizione (valore derivato)
  const arrivato = pos.riga === uscita.riga && pos.colonna === uscita.colonna

  // Carica l'immagine una volta sola
  useEffect(() => {
    const img = new Image()
    img.onload = () => setImmagine(img) // pronta: lo stato cambia e il canvas si ridisegna
    img.src = giuseppinoUrl
  }, [])

  // Il labirinto che si muove: finche' la porta e' chiusa, ogni CAMBIO_OGNI_MS
  // la talpa scava di nuovo e la porta si sposta lontano da Giuseppino
  useEffect(() => {
    if (portaAperta) return // porta aperta: il labirinto sta fermo, si puo' vincere

    const intervallo = setInterval(() => {
      const dove = posRef.current // dove si trova Giuseppino adesso

      const nuova = generaLabirinto(RIGHE, COLONNE)

      // La regola d'oro: la casella di Giuseppino resta sempre libera (mai dentro un muro)
      nuova[dove.riga][dove.colonna] = 0

      setMappa(nuova)
      setUscita(scegliUscita(RIGHE, COLONNE, dove)) // la porta nuova, lontano da lui
    }, CAMBIO_OGNI_MS)

    // Uscendo (o quando la porta si apre): spegne l'intervallo
    return () => clearInterval(intervallo)
  }, [portaAperta])

  // Le frecce della tastiera muovono Giuseppino
  useEffect(() => {
    function tasto(evento) {
      const passo = DIREZIONI[evento.key]
      if (!passo) return // non è una freccia: non ci interessa

      evento.preventDefault() // le frecce non fanno scorrere la pagina

      setPos((attuale) => {
        const nuova = {
          riga: attuale.riga + passo.riga,
          colonna: attuale.colonna + passo.colonna,
        }
        // Collisione: se lì c'è un muro, Giuseppino resta dov'è
        if (mappa[nuova.riga][nuova.colonna] === 1) return attuale

        // La porta chiusa e' un muro anche lei
        const suPorta = nuova.riga === uscita.riga && nuova.colonna === uscita.colonna
        if (suPorta && !portaAperta) return attuale

        return nuova
      })
    }

    window.addEventListener('keydown', tasto)
    return () => window.removeEventListener('keydown', tasto)
  }, [mappa, uscita, portaAperta]) // labirinto o porta nuovi, porta aperta: l'orecchio si riattacca aggiornato

  // Il disegno: si rifà quando cambia qualcosa di quello che si vede
  useEffect(() => {
    const canvas = canvasRef.current
    const ctx = canvas.getContext('2d')

    // Prima il fondo: tutto il foglio color pergamena (i corridoi)
    ctx.fillStyle = '#f3e6c8'
    ctx.fillRect(0, 0, canvas.width, canvas.height)

    // Poi i muri
    mappa.forEach((riga, r) => {
      riga.forEach((cella, c) => {
        if (cella === 1) {
          ctx.fillStyle = '#5b3a1e'
          ctx.fillRect(c * CELLA, r * CELLA, CELLA, CELLA)
        }
      })
    })

    // L'uscita: lucchetto se chiusa, porta se aperta
    ctx.font = `${CELLA - 6}px serif`
    ctx.textAlign = 'center'      // x = il centro del testo (non l'inizio)
    ctx.textBaseline = 'middle'   // y = il centro del testo (non la riga di base)
    ctx.fillText(
      portaAperta ? '🚪' : '🔒',
      uscita.colonna * CELLA + CELLA / 2,
      uscita.riga * CELLA + CELLA / 2
    )

    // Per ultimo Giuseppino, sopra a tutto (anche sopra la porta, quando ci arriva)
    if (immagine) {
      // drawImage(immagine, x, y, larghezza, altezza): come fillRect, ma con un disegno
      ctx.drawImage(immagine, pos.colonna * CELLA, pos.riga * CELLA, CELLA, CELLA)
    } else {
      // Riserva: finche' l'immagine non e' pronta, il pallino rosso
      ctx.fillStyle = '#c0392b'
      ctx.beginPath()
      ctx.arc(
        pos.colonna * CELLA + CELLA / 2, // x del centro
        pos.riga * CELLA + CELLA / 2,    // y del centro
        CELLA / 2 - 3,                   // raggio (un po' più piccolo della casella)
        0,
        Math.PI * 2                      // da 0 a 2π = il giro completo
      )
      ctx.fill()
    }
  }, [mappa, uscita, pos, immagine, portaAperta])

  return (
    <div>
      <canvas
        ref={canvasRef}
        width={COLONNE * CELLA}
        height={RIGHE * CELLA}
        data-testid="labirinto"
      />
      {arrivato && (
        <p className="text-light fs-4 mt-3" data-testid="labirinto-vittoria">
          Ce l'hai fatta! 🎉
        </p>
      )}
    </div>
  )
}