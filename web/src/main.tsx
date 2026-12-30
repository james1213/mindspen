import { createRoot } from 'react-dom/client';
import { App } from './App';
import { repo, session } from './container';
import { recoverDrafts, saveDraftsOnLeave } from './data/drafts';
import './styles.css';
import { initTheme } from './theme';

// Bez StrictMode: edytor tworzy notatkę przy otwarciu, a podwójne montowanie w trybie deweloperskim
// skasowałoby ją jako „pustą” zaraz po utworzeniu.
initTheme(); // przed pierwszym rysowaniem — bez mignięcia jasnego tła przy ciemnym motywie
createRoot(document.getElementById('root')!).render(<App />);
saveDraftsOnLeave();
// Najpierw tekst z nagle zamkniętej karty (zwykle nie ma nic do zrobienia), potem notatki na ekran
void recoverDrafts(repo).then(() => session.start());
