import { createRoot } from 'react-dom/client';
import { App } from './App';
import { startApp } from './container';
import { saveDraftsOnLeave } from './data/drafts';
import './styles.css';
import { initTheme } from './theme';

// Bez StrictMode: edytor tworzy notatkę przy otwarciu, a podwójne montowanie w trybie deweloperskim
// skasowałoby ją jako „pustą” zaraz po utworzeniu.
initTheme(); // przed pierwszym rysowaniem — bez mignięcia jasnego tła przy ciemnym motywie
createRoot(document.getElementById('root')!).render(<App />);
saveDraftsOnLeave();
void startApp();
