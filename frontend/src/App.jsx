import { Route, Routes } from 'react-router'
import Navbar from './components/Navbar'
import Libreria from './components/Libreria'
import Lettura from './pages/Lettura'
import Voci from './pages/Voci'
import Labirinto from './components/Labirinto'

function App() {
  return (
    <>
      {/* La navbar c'e' su tutte le pagine */}
      <Navbar />

      <main className="container py-4">
        {/* Cambia solo questa parte, in base all'indirizzo */}
        <Routes>
          <Route path="/" element={<Libreria />} />
          <Route path="/libri/:id" element={<Lettura />} />
          <Route path="/voci" element={<Voci />} />
          {/* Pagina di prova (temporanea): il labirinto da solo */}
          <Route path="/prova-labirinto" element={<Labirinto />} />
        </Routes>
      </main>
    </>
  )
}

export default App
