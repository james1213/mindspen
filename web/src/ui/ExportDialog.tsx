import { useLiveQuery } from 'dexie-react-hooks';
import { useRef, useState, useSyncExternalStore } from 'react';
import { downloadBlob } from '../api/client';
import { db, repo, scheduler } from '../container';
import { formatSize } from '../core/hash';
import { plural } from '../core/plural';
import type { ExportedFile, ExportProgress, ExportResult } from '../export/collect';
import { exportToEnex } from '../export/evernoteExport';
import { exportToNative } from '../native/nativeExport';
import { APP_VERSION } from '../version';
import { saveBlob } from './editor/files';
import { Modal } from './Modal';

const ALL = 'all';

const FORMATS = [
  {
    id: 'mindspen', name: 'Mind\'s Pen (.mindspen)', run: exportToNative,
    hint: 'Przenosi wszystko: bloki, przypięcia, notatniki, tagi i pliki. Do kopii i przenosin między kontami.',
  },
  {
    id: 'enex', name: 'Evernote (.enex)', run: exportToEnex,
    hint: 'Do wczytania w Evernote i innych programach. Bez bloków i przypięć.',
  },
] as const;

/** Zapisuje pliki po kolei; przerwa, bo przeglądarka potrafi pominąć pobrania zaczęte w tej samej chwili. */
async function saveAll(files: ExportedFile[]) {
  for (const f of files) {
    saveBlob(f.data, f.fileName);
    await new Promise((r) => setTimeout(r, 400));
  }
}

/** Eksport notatników do pliku .mindspen (pełny) albo plików .enex (Evernote). `notebookId` — notatnik wybrany na liście. */
export function ExportDialog({ notebookId, onClose }: { notebookId: string | null; onClose: () => void }) {
  const notebooks = useLiveQuery(() => repo.notebooks(), []);
  const syncing = useSyncExternalStore(scheduler.subscribe, scheduler.getProgress);
  const [source, setSource] = useState(notebookId ?? ALL);
  const [format, setFormat] = useState<(typeof FORMATS)[number]>(FORMATS[0]);
  const [progress, setProgress] = useState<ExportProgress | null>(null);
  const [result, setResult] = useState<ExportResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const abort = useRef<AbortController | null>(null);

  const close = () => {
    abort.current?.abort();
    onClose();
  };

  const start = async () => {
    setError(null);
    const controller = new AbortController();
    abort.current = controller;
    setProgress({ name: '', done: 0, total: 0 });
    try {
      const ids = source === ALL ? (notebooks ?? []).map((n) => n.notebook.id) : [source];
      const r = await format.run(ids, { repo, db, download: downloadBlob, version: APP_VERSION }, setProgress, controller.signal);
      if (r.aborted) return;
      setResult(r);
      await saveAll(r.files);
    } catch (e) {
      console.error(e);
      setProgress(null);
      setError(`Eksport się nie udał: ${e instanceof Error ? e.message : String(e)}`);
    }
  };

  return (
    <Modal title="Eksport notatek" onClose={close} wide>
      <div className="modal-body">
        {!progress && (
          <>
            <div className="export-formats" role="radiogroup" aria-label="Format pliku">
              {FORMATS.map((f) => (
                <label key={f.id} className="export-format">
                  <input type="radio" name="format" checked={format === f} onChange={() => setFormat(f)} />
                  <span><b>{f.name}</b><small>{f.hint}</small></span>
                </label>
              ))}
            </div>
            <label className="import-target">
              Co wyeksportować
              <select value={source} onChange={(e) => setSource(e.target.value)}>
                <option value={ALL}>Wszystkie notatniki{format.id === 'enex' && ' (osobny plik dla każdego)'}</option>
                {(notebooks ?? []).map((n) => <option key={n.notebook.id} value={n.notebook.id}>{n.name}</option>)}
              </select>
            </label>
            <p className="muted">Notatki w koszu są pomijane.</p>
            {syncing?.phase === 'pull' && (
              <p className="muted">Trwa pobieranie notatek z serwera. Poczekaj, aż się skończy — inaczej w pliku będzie tylko to, co już tu jest.</p>
            )}
            {error && <p className="error" role="alert">{error}</p>}
            <div className="modal-actions">
              <button type="button" onClick={close}>Anuluj</button>
              <button type="button" className="primary" disabled={!notebooks} onClick={() => void start()}>Eksportuj</button>
            </div>
          </>
        )}
        {progress && !result && (
          <>
            <p>{progress.name ? <>Notatnik <b>{progress.name}</b></> : 'Przygotowuję…'}</p>
            <progress max={progress.total || 1} value={progress.done} className="import-progress" />
            <p className="muted">{progress.total > 0 && `${progress.done} z ${plural(progress.total, 'notatki', 'notatek', 'notatek')}`}</p>
            <div className="modal-actions">
              <button type="button" onClick={close}>Przerwij</button>
            </div>
          </>
        )}
        {result && result.notes === 0 && <p>Nie ma czego eksportować — tu nie ma żadnych notatek.</p>}
        {result && result.notes > 0 && (
          <>
            <p>
              Wyeksportowano <b>{plural(result.notes, 'notatkę', 'notatki', 'notatek')}</b>
              {result.attachments > 0 && <> i {plural(result.attachments, 'załącznik', 'załączniki', 'załączników')}</>}.
              {' '}{result.files.length === 1 ? 'Plik jest' : 'Pliki są'} w folderze pobranych.
            </p>
            {result.problems.length > 0 && (
              <>
                <p className="error" role="alert">
                  Nie udało się pobrać {plural(result.problems.length, 'pliku', 'plików', 'plików')} z serwera. W notatkach jest
                  zamiast nich „[Brak pliku: …]”. Sprawdź połączenie i wyeksportuj jeszcze raz.
                </p>
                <ul className="import-problems">{result.problems.map((p, i) => <li key={i}>{p}</li>)}</ul>
              </>
            )}
            <ul className="shortcut-list">
              {result.files.map((f) => (
                <li key={f.fileName}>
                  <div className="shortcut-row">
                    <span>{f.fileName} <span className="muted">· {plural(f.notes, 'notatka', 'notatki', 'notatek')} · {formatSize(f.data.size)}</span></span>
                    <button type="button" className="text-button" onClick={() => saveBlob(f.data, f.fileName)}>Zapisz ponownie</button>
                  </div>
                </li>
              ))}
            </ul>
          </>
        )}
        {result && <div className="modal-actions"><button type="button" className="primary" onClick={close}>Gotowe</button></div>}
      </div>
    </Modal>
  );
}
