import { createRoot } from 'react-dom/client';
import { App } from './App';
import { session } from './container';
import './styles.css';

// Bez StrictMode: edytor tworzy notatkę przy otwarciu, a podwójne montowanie w trybie deweloperskim
// skasowałoby ją jako „pustą” zaraz po utworzeniu.
createRoot(document.getElementById('root')!).render(<App />);
void session.start();
