import { useLiveQuery } from 'dexie-react-hooks';
import { useRef, useState } from 'react';
import { db, repo } from '../container';
import { plural } from '../core/plural';
import { importState } from '../import/importState';
import { importNoteFiles, type ImportProgress, type ImportResult } from '../import/importFiles';
import { Modal } from './Modal';

const PER_FILE = 'perFile';

/** Import notatek z plików .mindspen i .enex (Evernote). */
export function ImportDialog({ onClose, onDone }: { onClose: () => void; onDone: (notebookId: string | null) => void }) {
  const notebooks = useLiveQuery(() => repo.notebooks(), []);
  const [files, setFiles] = useState<File[]>([]);
  const [target, setTarget] = useState(PER_FILE);
  const [progress, setProgress] = useState<ImportProgress | null>(null);
  const [result, setResult] = useState<ImportResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const abort = useRef<AbortController | null>(null);
  const [skipExisting, setSkipExisting] = useState(true);
  const native = files.some((f) => /\.mindspen$/i.test(f.name));
  const enex = files.some((f) => !/\.mindspen$/i.test(f.name));
  const running = progress !== null && result === null;

  const close = () => {
    if (running) {
      if (!confirm('Przerwać import? Notatki zaimportowane do tej pory zostaną.')) return;
      abort.current?.abort();
    }
    onClose();
  };

  const start = async () => {
    setError(null);
    abort.current = new AbortController();
    setProgress({ fileName: files[0].name, fileIndex: 0, fileCount: files.length, done: 0, total: 0 });
    importState.set(true);
    try {
      const r = await importNoteFiles(
        files, target === PER_FILE ? { kind: 'perFile' } : { kind: 'notebook', id: target }, { repo, db },
        setProgress, abort.current.signal, skipExisting,
      );
      setResult(r);
    } catch (e) {
      console.error(e);
      setProgress(null);
      setError(`Import się nie udał: ${e instanceof Error ? e.message : String(e)}`);
    } finally {
      importState.set(false);
    }
  };

  const writable = (notebooks ?? []).filter((n) => n.role !== 'viewer');

  return (
    <Modal title="Import notatek" onClose={close} wide>
      <div className="modal-body">
        {!progress && (
          <>
            <p>
              Wskaż pliki <b>.mindspen</b> (z „Eksport notatek…”) albo <b>.enex</b> z Evernote. Możesz kilka naraz.
            </p>
            <p className="muted">
              W Evernote kliknij notatnik prawym przyciskiem i wybierz „Eksportuj notatnik…” w formacie ENEX.
            </p>
            <input type="file" accept=".mindspen,.enex" multiple aria-label="Pliki .mindspen albo .enex"
              onChange={(e) => setFiles([...(e.target.files ?? [])])} />
            <label className="import-target">
              Dokąd
              <select value={target} onChange={(e) => setTarget(e.target.value)}>
                <option value={PER_FILE}>{native && !enex ? 'Te same notatniki co w pliku' : native ? 'Notatniki jak w plikach' : 'Nowy notatnik dla każdego pliku (nazwa jak plik)'}</option>
                {writable.map((n) => <option key={n.notebook.id} value={n.notebook.id}>{n.name}</option>)}
              </select>
            </label>
            {native && (
              <label className="check-row">
                <input type="checkbox" checked={skipExisting} onChange={(e) => setSkipExisting(e.target.checked)} />
                Pomiń notatki, które już tu są
              </label>
            )}
            {error && <p className="error">{error}</p>}
            <div className="modal-actions">
              <button type="button" onClick={close}>Anuluj</button>
              <button type="button" className="primary" disabled={files.length === 0} onClick={() => void start()}>
                Importuj
              </button>
            </div>
          </>
        )}
        {running && progress && (
          <>
            <p>
              {progress.fileCount > 1 && `Plik ${progress.fileIndex + 1} z ${progress.fileCount}: `}
              <b>{progress.fileName}</b>
            </p>
            <progress max={progress.total || 1} value={progress.done} className="import-progress" />
            <p className="muted">
              {progress.total > 0 ? `${progress.done} z ${plural(progress.total, 'notatki', 'notatek', 'notatek')}` : 'Wczytuję plik…'}
            </p>
            <div className="modal-actions">
              <button type="button" onClick={close}>Przerwij</button>
            </div>
          </>
        )}
        {result && (
          <>
            <p>
              Zaimportowano <b>{plural(result.notes, 'notatkę', 'notatki', 'notatek')}</b>
              {result.attachments > 0 && <> i {plural(result.attachments, 'załącznik', 'załączniki', 'załączników')}</>}.
              {abort.current?.signal.aborted && ' Import przerwano.'}
            </p>
            {result.skipped > 0 && (
              <p className="muted">Pominięto {plural(result.skipped, 'notatkę', 'notatki', 'notatek')}, bo już tu {result.skipped === 1 ? 'jest' : 'są'}.</p>
            )}
            {result.notes > 0 && (
              <p className="muted">Notatki wyślą się na serwer w tle i pojawią na pozostałych urządzeniach.</p>
            )}
            {result.tags > 0 && (
              <p className="muted">
                Zapisano też {plural(result.tags, 'tag', 'tagi', 'tagów')} — pojawią się, gdy aplikacja dostanie obsługę tagów.
              </p>
            )}
            {result.tables > 0 && (
              <p className="muted">Tabele ({result.tables}) zamieniono na wiersze tekstu z komórkami rozdzielonymi „|”.</p>
            )}
            {result.encrypted > 0 && (
              <p className="muted">Zaszyfrowanych fragmentów ({result.encrypted}) nie da się przenieść — zostały oznaczone w notatkach.</p>
            )}
            {result.problems.length > 0 && (
              <ul className="import-problems">
                {result.problems.map((p, i) => <li key={i}>{p}</li>)}
              </ul>
            )}
            <div className="modal-actions">
              <button type="button" className="primary"
                onClick={() => onDone(result.notebookIds.length === 1 ? result.notebookIds[0] : null)}>Gotowe</button>
            </div>
          </>
        )}
      </div>
    </Modal>
  );
}
