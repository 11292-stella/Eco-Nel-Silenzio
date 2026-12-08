import { useEffect, useRef, useState } from "react";
import { urlVoce } from "../api/voce";

// La voce del browser (Web Speech API): la riserva, se il servizio "voce" non risponde
const VOCE_BROWSER =
  typeof window !== "undefined" && "speechSynthesis" in window;

// Quanti secondi di lavoro servono per un secondo di audio con le voci clonate.
// Serve a decidere quando si puo' partire: con 1.5 si parte al 60% del foglio.
// Misurato l'08/12 sulla RTX 2050 con S3Gen a 5 passi: ~1.13 sulle frasi lunghe, 2-3 su quelle cortissime
// (e ~2 prima, con 10 passi): 1.5 lascia margine. Se compaiono pause a meta' foglio, alzarlo.
const RAPPORTO_GENERAZIONE = 1.5;

// La chiave di una frase gia' generata (nella cache del servizio voce): stessa voce + stesso testo
function chiaveFrase(voce, testo) {
  return `${voce ?? ""}|${testo}`;
}

// Le velocita' disponibili (1 = normale)
export const VELOCITA = [0.8, 1, 1.15, 1.3];
const CHIAVE_VELOCITA = "eco-velocita";

// Una voce italiana, se il sistema ne ha una
function voceItaliana() {
  return (
    window.speechSynthesis
      .getVoices()
      .find((v) => v.lang.toLowerCase().startsWith("it")) ?? null
  );
}

// La velocita' salvata nel browser; se manca o e' strana, 1
function leggiVelocita() {
  try {
    const salvata = Number(localStorage.getItem(CHIAVE_VELOCITA));
    return VELOCITA.includes(salvata) ? salvata : 1;
  } catch {
    return 1;
  }
}

function salvaVelocita(valore) {
  try {
    localStorage.setItem(CHIAVE_VELOCITA, String(valore));
  } catch {
    // storage non disponibile: la velocita' vale solo finche' la pagina resta aperta
  }
}

// La voce scelta dal lettore ("riccardo", "giuseppe"...), una sola per tutti i libri (come la velocita').
// null = nessuna scelta: decide il servizio voce (application.properties)
const CHIAVE_VOCE = "eco-voce";
// Stessa regola del servizio voce: solo minuscole, numeri, - e _
const NOME_VOCE = /^[a-z0-9_-]{1,30}$/;

// Esportata: la usa anche Lettura.jsx, per dire a libri con quale voce preparare la pagina dopo
export function leggiVoce() {
  try {
    const salvata = localStorage.getItem(CHIAVE_VOCE);
    return salvata && NOME_VOCE.test(salvata) ? salvata : null;
  } catch {
    return null;
  }
}

// Una voce eliminata dalla pagina "Le voci": se era quella scelta, la scelta si dimentica
// (il lettore torna alla voce predefinita invece di ricordarsi una voce che non c'e' piu')
export function dimenticaVoce(nome) {
  try {
    if (localStorage.getItem(CHIAVE_VOCE) === nome) localStorage.removeItem(CHIAVE_VOCE);
  } catch {
    // storage non disponibile: niente da dimenticare
  }
}

function salvaVoce(nome) {
  try {
    localStorage.setItem(CHIAVE_VOCE, nome);
  } catch {
    // storage non disponibile: la scelta vale solo finche' la pagina resta aperta
  }
}

/**
 * La voce narrante: legge le frasi del foglio una alla volta e dice quale evidenziare.
 * La voce e' quella scelta dal lettore (Riccardo o una voce clonata, dal servizio voce);
 * se il servizio non risponde si passa alla voce del browser.
 *
 * @param frasi         le frasi del foglio visibile: [{ numero, testo }, ...]
 * @param pronto        false mentre la pagina si sta caricando (la voce aspetta)
 * @param ceSuccessivo  true se dopo questo foglio c'e' altro da leggere
 * @param onFineFoglio  chiamata quando il foglio e' finito (per girare pagina)
 * @param frasiDopo     le frasi del foglio successivo (stessa pagina), da preparare mentre si legge
 *
 * Come un video in streaming: prima di leggere un foglio, la voce chiede al servizio le sue frasi
 * una alla volta (vengono generate e restano nella cache) e parte quando la parte pronta basta
 * a non doversi fermare: mentre legge quella, il servizio finisce il resto. Poi prepara il foglio dopo.
 * Con le frasi gia' in cache (pagina gia' ascoltata, o Riccardo che e' velocissimo) si parte subito.
 *
 * @returns inAscolto          la voce sta leggendo?
 *          fraseLetta         il numero della frase da evidenziare (o null)
 *          alterna()          ascolta / pausa (il clic sul sigillo)
 *          azzera()           riparte dalla prima frase, senza evidenziazione (cambio di foglio a mano)
 *          velocita           la velocita' attuale (es. 1.15)
 *          prossimaVelocita() passa alla velocita' successiva della lista (dopo l'ultima torna alla prima)
 *          fraseSuccessiva()  frase dopo (all'ultima del foglio gira pagina)
 *          frasePrecedente()  frase prima (sulla prima la ricomincia)
 *          voceScelta         la voce scelta ("riccardo", "giuseppe"...) o null (decide il servizio)
 *          cambiaVoce(nome)   sceglie un'altra voce: la frase in corso riparte da capo con la voce nuova
 *          inPreparazione     true mentre si aspetta che il foglio sia pronto (per l'animazione d'attesa)
 *          preparazione       quanto manca: un numero tra 0 e 1
 */
export function useVoceNarrante({ frasi, pronto, ceSuccessivo, onFineFoglio, frasiDopo }) {
  const [inAscolto, setInAscolto] = useState(false);
  const [fraseLetta, setFraseLetta] = useState(null);
  const [velocita, setVelocita] = useState(leggiVelocita);
  // La voce scelta: e' tra le dipendenze dell'effetto, cosi' cambiandola la frase riparte con la voce nuova
  const [voceScelta, setVoceScelta] = useState(leggiVoce);
  // Cambia a ogni salto di frase (⏮ ⏭): e' tra le dipendenze dell'effetto, cosi' la lettura riparte dalla frase nuova
  const [giro, setGiro] = useState(0);
  const daFrase = useRef(0); // da quale frase del foglio ripartire
  const riccardoOk = useRef(true); // false se il servizio voce non ha risposto (allora legge il browser)

  // La velocita' la legge l'effetto della voce, ma cambiarla NON deve far ripartire la lettura:
  // per questo sta anche in un ref, che l'effetto legge senza averlo tra le dipendenze
  const velocitaRef = useRef(velocita);
  const audioRef = useRef(null); // l'mp3 che sta suonando, per cambiargli la velocita' al volo

  // --- L'attesa prima di leggere un foglio (il "buffer") ---
  const pronte = useRef(new Set()); // le frasi gia' generate: chiaveFrase(voce, testo)
  // Il foglio (e la voce) per cui l'attesa e' finita: finche' non e' quello attuale, la voce aspetta
  const [partitoPer, setPartitoPer] = useState(null);
  // Quanto e' pronto del foglio attuale: { frasi, voce, valore tra 0 e 1 }
  const [avanzamentoPreparazione, setAvanzamentoPreparazione] = useState(null);
  const partito = partitoPer?.frasi === frasi && partitoPer?.voce === voceScelta;

  // L'effetto della voce deve poter girare pagina da solo: gli passiamo sempre l'ultima versione della funzione
  const onFineFoglioRef = useRef(onFineFoglio);
  useEffect(() => {
    onFineFoglioRef.current = onFineFoglio;
  });

  // --- Prepara le frasi del foglio (e poi di quello dopo), una alla volta, mentre si ascolta ---
  useEffect(() => {
    if (!inAscolto || !pronto || !frasi?.length) return;

    let annullato = false;
    const interrompi = new AbortController();
    const voce = voceScelta;
    const daPreparare = [...frasi, ...(frasiDopo ?? [])];

    // Si puo' partire? La parte pronta DALL'INIZIO (in fila, senza buchi) deve durare abbastanza
    // da dare al servizio il tempo di generare il resto: pronta >= resto * rapporto.
    // Piu' veloce si ascolta (1.3x), prima finisce la parte pronta: serve piu' margine
    function controlla() {
      if (annullato) return;
      const restanti = frasi.slice(daFrase.current);
      const totale = restanti.reduce((somma, f) => somma + f.testo.length, 0);
      let inFila = 0;
      for (const f of restanti) {
        if (!pronte.current.has(chiaveFrase(voce, f.testo))) break;
        inFila += f.testo.length;
      }
      const rapporto = RAPPORTO_GENERAZIONE * velocitaRef.current;
      const soglia = (totale * rapporto) / (1 + rapporto); // con rapporto 2: i due terzi del foglio
      const valore = soglia > 0 ? Math.min(inFila / soglia, 1) : 1;

      setAvanzamentoPreparazione({ frasi, voce, valore });
      if (valore >= 1 && inFila > 0) setPartitoPer({ frasi, voce });
      else if (totale === 0) setPartitoPer({ frasi, voce });
    }

    async function prepara() {
      controlla(); // magari e' gia' tutto pronto (foglio gia' ascoltato)
      for (const frase of daPreparare) {
        if (annullato) return;
        const chiave = chiaveFrase(voce, frase.testo);
        if (pronte.current.has(chiave)) continue;
        try {
          // la stessa richiesta della lettura: il servizio genera l'mp3 e lo mette in cache.
          // Risponde quando l'audio e' pronto: il corpo non serve, lo scaricera' la lettura
          const risposta = await fetch(urlVoce(frase.testo, voce), { signal: interrompi.signal });
          risposta.body?.cancel();
        } catch {
          if (annullato) return;
          // servizio spento o errore: non deve bloccare l'attesa (al momento di leggere c'e' la riserva)
        }
        pronte.current.add(chiave);
        controlla();
      }
    }

    prepara();

    // Pausa, foglio o voce cambiati, uscita dalla pagina: si smette di preparare
    return () => {
      annullato = true;
      interrompi.abort();
    };
  }, [inAscolto, pronto, frasi, frasiDopo, voceScelta]);

  // --- La voce legge il foglio, una frase alla volta (quando l'attesa e' finita) ---
  useEffect(() => {
    if (!inAscolto || !pronto || !partito) return;

    let annullato = false;
    let audioCorrente = null; // l'mp3 che sta suonando
    let prossimo = null; // l'mp3 della frase dopo, scaricato in anticipo

    // Finito il foglio: si gira pagina da soli, oppure ci si ferma alla fine del libro
    function fineFoglio() {
      daFrase.current = 0;
      if (ceSuccessivo) {
        onFineFoglioRef.current();
      } else {
        setInAscolto(false);
        setFraseLetta(null);
      }
    }

    // Riccardo non risponde (servizio spento, 503...): da qui in poi legge la voce del browser
    function passaAlBrowser(i) {
      if (annullato) return;
      console.warn("Voce di Riccardo non disponibile: uso la voce del browser");
      riccardoOk.current = false;
      leggi(i);
    }

    // --- Riccardo: gli mp3 del servizio voce ---
    function leggiConRiccardo(i) {
      const audio =
        prossimo?.indice === i
          ? prossimo.audio
          : new Audio(urlVoce(frasi[i].testo, voceScelta));
      audioCorrente = audio;
      audioRef.current = audio;
      // piu' veloce o piu' lento, ma con la stessa tonalita' (il browser la mantiene da solo)
      audio.playbackRate = velocitaRef.current;

      // Intanto prepariamo la frase dopo: quando questa finisce, l'audio e' gia' pronto
      if (i + 1 < frasi.length) {
        const dopo = new Audio(urlVoce(frasi[i + 1].testo, voceScelta));
        dopo.preload = "auto";
        prossimo = { indice: i + 1, audio: dopo };
      } else {
        prossimo = null;
      }

      audio.onplaying = () => {
        if (!annullato) setFraseLetta(frasi[i].numero); // evidenzia la frase
      };
      audio.onended = () => {
        if (!annullato) leggi(i + 1); // e passa alla prossima
      };
      audio.onerror = () => passaAlBrowser(i);

      if (audio.error) {
        passaAlBrowser(i); // era gia' fallito mentre si preparava
        return;
      }
      audio.play().catch(() => {
        if (!annullato) passaAlBrowser(i);
      });
    }

    // --- Riserva: la voce del browser ---
    function leggiConBrowser(i) {
      const voce = new SpeechSynthesisUtterance(frasi[i].testo);
      voce.lang = "it-IT";
      voce.voice = voceItaliana();
      // 0.95 = un po' piu' lenta, da racconto; la velocita' scelta vale dalla frase successiva
      voce.rate = 0.95 * velocitaRef.current;

      voce.onstart = () => {
        if (!annullato) setFraseLetta(frasi[i].numero);
      };
      voce.onend = () => {
        if (!annullato) leggi(i + 1);
      };
      window.speechSynthesis.speak(voce);
    }

    function leggi(i) {
      if (annullato) return;
      if (i >= frasi.length) {
        fineFoglio();
        return;
      }

      daFrase.current = i;
      if (riccardoOk.current) {
        leggiConRiccardo(i);
      } else if (VOCE_BROWSER) {
        leggiConBrowser(i);
      } else {
        setInAscolto(false); // nessuna voce disponibile
      }
    }

    leggi(daFrase.current);

    // Pausa, cambio di foglio, salto di frase o uscita dalla pagina: la voce si ferma
    return () => {
      annullato = true;
      audioCorrente?.pause();
      audioRef.current = null;
      if (VOCE_BROWSER) window.speechSynthesis.cancel();
    };
  }, [inAscolto, pronto, partito, frasi, ceSuccessivo, giro, voceScelta]);

  // Clic sul sigillo: ascolta / pausa. In pausa la frase resta evidenziata e si riparte da li'
  function alterna() {
    if (!inAscolto) riccardoOk.current = true; // a ogni "ascolta" si riprova con Riccardo
    setInAscolto((prima) => !prima);
  }

  // Cambio di foglio fatto a mano (Avanti / Indietro): si riparte dalla prima frase
  function azzera() {
    daFrase.current = 0;
    setFraseLetta(null);
  }

  // Nuova velocita': vale SUBITO per Riccardo (anche a meta' frase), dalla frase dopo per la voce del browser
  function cambiaVelocita(valore) {
    setVelocita(valore);
    velocitaRef.current = valore;
    salvaVelocita(valore);
    if (audioRef.current) audioRef.current.playbackRate = valore;
  }

  // Clic sul pulsante della velocita': 0.8 → 1 → 1.15 → 1.3 → di nuovo 0.8
  function prossimaVelocita() {
    const posizione = VELOCITA.indexOf(velocita);
    cambiaVelocita(VELOCITA[(posizione + 1) % VELOCITA.length]);
  }

  // Il lettore sceglie un'altra voce: la ricordo e, se sta leggendo, la frase in corso riparte con quella.
  // Si riprova anche il servizio voce (magari prima non rispondeva e leggeva il browser)
  function cambiaVoce(nome) {
    if (!NOME_VOCE.test(nome) || nome === voceScelta) return;
    riccardoOk.current = true;
    setVoceScelta(nome);
    salvaVoce(nome);
  }

  // Salta a una frase del foglio: la illumina e, se la voce sta leggendo, riparte da li'
  function vaiAFrase(i) {
    daFrase.current = i;
    setFraseLetta(frasi[i].numero);
    setGiro((g) => g + 1);
  }

  // ⏭ Frase dopo; all'ultima del foglio si gira pagina (come quando la voce finisce il foglio)
  function fraseSuccessiva() {
    if (frasi.length === 0) return;
    const dopo = daFrase.current + 1;
    if (dopo < frasi.length) {
      vaiAFrase(dopo);
    } else if (ceSuccessivo) {
      onFineFoglioRef.current();
    }
  }

  // ⏮ Frase prima; sulla prima frase del foglio la ricomincia
  function frasePrecedente() {
    if (frasi.length === 0) return;
    vaiAFrase(Math.max(daFrase.current - 1, 0));
  }

  return {
    inAscolto,
    fraseLetta,
    alterna,
    azzera,
    velocita,
    prossimaVelocita,
    fraseSuccessiva,
    frasePrecedente,
    voceScelta,
    cambiaVoce,
    inPreparazione: inAscolto && pronto && !partito,
    preparazione:
      avanzamentoPreparazione?.frasi === frasi && avanzamentoPreparazione?.voce === voceScelta
        ? avanzamentoPreparazione.valore
        : 0,
  };
}
