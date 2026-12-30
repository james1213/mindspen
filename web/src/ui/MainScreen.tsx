import { useCallback, useEffect, useRef, useState } from 'react';
import { repo } from '../container';
import type { NoteFilter } from '../data/notesRepo';
import { pressedAction, shortcutLabel, useShortcuts } from '../shortcuts';
import { Editor } from './editor/Editor';
import { NotesList } from './NotesList';
import { navigate } from './router';
import { SidebarResizer } from './SidebarResizer';

/** Notatki utworzone w tej karcie — pusta nowa notatka znika po zamknięciu. */
const createdHere = new Set<string>();

interface Toast {
  text: string;
  action?: { label: string; run: () => void };
}

/** Główny ekran: lista po lewej, notatka po prawej (na telefonie — jedno albo drugie). */
const FILTER_KEY = 'mindspen.filter';

function savedFilter(): NoteFilter {
  try {
    const f = JSON.parse(localStorage.getItem(FILTER_KEY) ?? '') as NoteFilter;
    return f && ['all', 'shared', 'notebook', 'trash'].includes(f.kind) ? f : { kind: 'all' };
  } catch {
    return { kind: 'all' };
  }
}

export function MainScreen({ url }: { url: URL }) {
  const match = /^\/n\/([0-9a-f-]{36})$/.exec(url.pathname);
  const noteId = match?.[1] ?? null;
  const [toast, setToast] = useState<Toast | null>(null);
  const [filter, setFilterState] = useState<NoteFilter>(savedFilter);
  const filterRef = useRef(filter);
  const creating = useRef(false);

  const setFilter = useCallback((f: NoteFilter) => {
    filterRef.current = f;
    setFilterState(f);
    localStorage.setItem(FILTER_KEY, JSON.stringify(f));
  }, []);

  /** Nowa notatka w wybranym notatniku (jeśli wolno w nim pisać), inaczej w Skrzynce. */
  const newNote = useCallback(async (text = '', inbox = false) => {
    if (creating.current) return;
    creating.current = true;
    try {
      const f = filterRef.current;
      let notebookId: string | undefined;
      if (!inbox && f.kind === 'notebook') {
        const nb = (await repo.notebooks()).find((n) => n.notebook.id === f.id);
        if (nb && nb.role !== 'viewer') notebookId = nb.notebook.id;
      }
      if (f.kind === 'trash' || f.kind === 'shared') setFilter({ kind: 'all' }); // nowa notatka nie byłaby tam widoczna
      const id = await repo.createNote(text, undefined, notebookId);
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
    void newNote(text, true); // „Udostępnij” i skrót z ikony — zawsze do Skrzynki
  }, [url, newNote]);

  // Skrót nowej notatki z dowolnego miejsca (w Windows zwykle przejmuje go wcześniej skrót globalny)
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (pressedAction(e) === 'newNote') {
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

  useShortcuts();
  const newNoteKeys = shortcutLabel('newNote');

  const back = useCallback(() => navigate('/'), []);
  const open = useCallback((id: string) => navigate(`/n/${id}`), []);
  const trashed = useCallback((id: string) => {
    navigate('/');
    setToast({
      text: 'Notatka przeniesiona do kosza',
      action: { label: 'Cofnij', run: () => void repo.restoreFromTrash(id).then(() => navigate(`/n/${id}`)) },
    });
  }, []);

  return (
    <div className={`main${noteId ? ' has-note' : ''}`}>
      <NotesList filter={filter} onFilter={setFilter} selectedId={noteId} onOpen={open}
        onNew={() => void newNote()} />
      <SidebarResizer />
      {noteId ? (
        <Editor key={noteId} noteId={noteId} isNew={createdHere.has(noteId)} onBack={back} onTrashed={trashed}
          onMessage={(text) => setToast({ text })}
          onDeleted={() => {
            navigate('/');
            setToast({ text: 'Notatka usunięta na zawsze' });
          }} />
      ) : (
        <section className="editor empty-editor only-wide">
          <p>Wybierz notatkę z listy albo</p>
          <button type="button" className="primary" onClick={() => void newNote()}>Zacznij nową notatkę</button>
          {newNoteKeys && <p className="hint">Skrót: {newNoteKeys}</p>}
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
