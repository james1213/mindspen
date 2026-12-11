import { useCallback, useEffect, useRef, useState } from 'react';
import { repo } from '../container';
import { Editor } from './editor/Editor';
import { NotesList } from './NotesList';
import { navigate } from './router';

/** Notatki utworzone w tej karcie — pusta nowa notatka znika po zamknięciu. */
const createdHere = new Set<string>();

interface Toast {
  text: string;
  action?: { label: string; run: () => void };
}

/** Główny ekran: lista po lewej, notatka po prawej (na telefonie — jedno albo drugie). */
export function MainScreen({ url }: { url: URL }) {
  const match = /^\/n\/([0-9a-f-]{36})$/.exec(url.pathname);
  const noteId = match?.[1] ?? null;
  const [toast, setToast] = useState<Toast | null>(null);
  const creating = useRef(false);

  const newNote = useCallback(async (text = '') => {
    if (creating.current) return;
    creating.current = true;
    try {
      const id = await repo.createNote(text);
      createdHere.add(id);
      navigate(`/n/${id}`);
    } finally {
      creating.current = false;
    }
  }, []);

  // /new — skrót z ikony aplikacji i „Udostępnij” na telefonie (share_target w manifeście)
  useEffect(() => {
    if (url.pathname !== '/new') return;
    const p = url.searchParams;
    const text = [p.get('title'), p.get('text'), p.get('url')]
      .filter((s): s is string => !!s && s.trim().length > 0)
      .filter((s, i, all) => all.indexOf(s) === i)
      .join('\n');
    history.replaceState(null, '', '/');
    void newNote(text);
  }, [url, newNote]);

  // Ctrl+Alt+N — nowa notatka z dowolnego miejsca
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.altKey && e.key.toLowerCase() === 'n') {
        e.preventDefault();
        void newNote();
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [newNote]);

  useEffect(() => {
    if (!toast) return;
    const t = setTimeout(() => setToast(null), 6000);
    return () => clearTimeout(t);
  }, [toast]);

  const back = useCallback(() => navigate('/'), []);
  const trashed = useCallback((id: string) => {
    navigate('/');
    setToast({
      text: 'Notatka przeniesiona do kosza',
      action: { label: 'Cofnij', run: () => void repo.restoreFromTrash(id).then(() => navigate(`/n/${id}`)) },
    });
  }, []);

  return (
    <div className={`main${noteId ? ' has-note' : ''}`}>
      <NotesList selectedId={noteId} onOpen={(id) => navigate(`/n/${id}`)} onNew={() => void newNote()} />
      {noteId ? (
        <Editor key={noteId} noteId={noteId} isNew={createdHere.has(noteId)} onBack={back} onTrashed={trashed}
          onMessage={(text) => setToast({ text })} />
      ) : (
        <section className="editor empty-editor only-wide">
          <p>Wybierz notatkę z listy albo</p>
          <button type="button" className="primary" onClick={() => void newNote()}>Zacznij nową notatkę</button>
          <p className="hint">Skrót: Ctrl+Alt+N</p>
        </section>
      )}
      {toast && (
        <div className="toast" role="status">
          {toast.text}
          {toast.action && (
            <button type="button" onClick={() => { toast.action!.run(); setToast(null); }}>{toast.action.label}</button>
          )}
        </div>
      )}
    </div>
  );
}
