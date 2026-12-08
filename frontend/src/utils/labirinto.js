/**
 * Genera un labirinto a caso con l'algoritmo "della talpa"
 * (ricerca in profondita' con ritorno indietro).
 *
 * righe e colonne devono essere DISPARI: le caselle dispari sono le stanze,
 * quelle pari i muri tra una stanza e l'altra.
 *
 * @returns una mappa di 1 (muro) e 0 (corridoio), come la MAPPA scritta a mano
 */
export function generaLabirinto(righe, colonne) {
  // 1. Un blocco di terra pieno: tutto muro
  const mappa = Array.from({ length: righe }, () => Array(colonne).fill(1));

  // 2. La talpa parte dall'ingresso e lo scava
  mappa[1][1] = 0;
  const pila = [{ riga: 1, colonna: 1 }]; // la strada fatta, per poter tornare indietro

  while (pila.length > 0) {
    const attuale = pila[pila.length - 1]; // dove si trova adesso (l'ultima della pila)

    // 3. Le stanze a due caselle di distanza, dentro il bordo, ancora da scavare
    const vicine = [
      { riga: attuale.riga - 2, colonna: attuale.colonna }, // su
      { riga: attuale.riga + 2, colonna: attuale.colonna }, // giu'
      { riga: attuale.riga, colonna: attuale.colonna - 2 }, // sinistra
      { riga: attuale.riga, colonna: attuale.colonna + 2 }, // destra
    ].filter(
      (v) =>
        v.riga > 0 &&
        v.riga < righe - 1 &&
        v.colonna > 0 &&
        v.colonna < colonne - 1 &&
        mappa[v.riga][v.colonna] === 1,
    );

    // 5. Vicolo cieco: torna indietro di un passo
    if (vicine.length === 0) {
      pila.pop();
      continue;
    }

    // 4. Ne sceglie una a caso, abbatte il muro in mezzo e scava la stanza
    const scelta = vicine[Math.floor(Math.random() * vicine.length)];
    mappa[(attuale.riga + scelta.riga) / 2][
      (attuale.colonna + scelta.colonna) / 2
    ] = 0;
    mappa[scelta.riga][scelta.colonna] = 0;
    pila.push(scelta);
  }

  // 6. La pila e' vuota: la talpa e' tornata all'inizio, ha scavato tutto
  return mappa;
}

/**
 * Sceglie a caso dove mettere l'uscita, LONTANO da Giuseppino.
 *
 * Guarda tutte le stanze (le caselle dispari), le mette in fila dalla piu' lontana
 * alla piu' vicina e ne sceglie una a caso tra le piu' lontane (il primo quarto).
 * "Lontano" = distanza a quadretti (righe + colonne): nel labirinto la strada vera
 * e' sempre lunga ALMENO cosi'.
 *
 * @param da dove si trova Giuseppino: { riga, colonna }
 * @returns la stanza scelta per l'uscita: { riga, colonna }
 */
export function scegliUscita(righe, colonne, da) {
  // 1. Tutte le stanze, ognuna con la sua distanza da Giuseppino
  const stanze = [];
  for (let r = 1; r < righe - 1; r += 2) {
    for (let c = 1; c < colonne - 1; c += 2) {
      const distanza = Math.abs(r - da.riga) + Math.abs(c - da.colonna);
      stanze.push({ riga: r, colonna: c, distanza });
    }
  }

  // 2. In fila: dalla piu' lontana alla piu' vicina
  stanze.sort((a, b) => b.distanza - a.distanza);

  // 3. Il primo quarto della fila (almeno una stanza)
  const lontane = stanze.slice(0, Math.max(1, Math.floor(stanze.length / 4)));

  // 4. Una a caso tra quelle
  const scelta = lontane[Math.floor(Math.random() * lontane.length)];
  return { riga: scelta.riga, colonna: scelta.colonna };
}
