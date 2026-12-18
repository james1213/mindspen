import { useCallback, useEffect, useState } from 'react';
import { invoke } from '../platform';
import { Modal } from './Modal';
import { navigate } from './router';

interface Info {
  path: string;
  default: string;
  isDefault: boolean;
  bytes: number;
}

const size = (bytes: number) =>
  bytes < 1_000_000_000 ? `${Math.max(1, Math.round(bytes / 1_000_000))} MB` : `${(bytes / 1_000_000_000).toFixed(1).replace('.', ',')} GB`;

/** Aplikacja Windows: gdzie leży lokalna baza i jej przeniesienie w inne miejsce. */
export function DataFolderDialog({ onClose }: { onClose: () => void }) {
  const [info, setInfo] = useState<Info | null>(null);
  const [target, setTarget] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    invoke<Info>('data_dir_info').then(setInfo, (e) => setError(String(e)));
  }, []);

  /** `path` = null — systemowe okno wyboru folderu. */
  const choose = async (path: string | null) => {
    setError(null);
    setBusy(true);
    try {
      const picked = await invoke<string | null>('choose_data_dir', { path });
      if (picked) setTarget(picked);
    } catch (e) {
      setError(String(e));
    } finally {
      setBusy(false);
    }
  };
  const move = async () => {
    setBusy(true);
    // Zamknięcie notatki zapisuje to, co właśnie wpisano; okno zaraz zniknie razem z całą stroną
    navigate('/');
    await new Promise((r) => setTimeout(r, 400));
    try {
      await invoke('change_data_dir', { path: target });
    } catch (e) {
      setError(String(e));
      setBusy(false);
    }
  };

  return (
    <Modal title="Folder z danymi" onClose={onClose} wide>
      <div className="modal-body">
        {!target ? (
          <>
            <p>
              Tutaj leży lokalna kopia notatek{info && info.bytes > 0 && <> ({size(info.bytes)})</>}. Możesz ją przenieść, np. na inny dysk.
            </p>
            <p className="data-path">{info?.path ?? '…'}</p>
            {error && <p className="error" role="alert">{error}</p>}
            <div className="modal-actions">
              <button type="button" onClick={() => void invoke('open_data_dir').catch((e) => setError(String(e)))}>Otwórz folder</button>
              {info && !info.isDefault && (
                <button type="button" disabled={busy} onClick={() => void choose(info.default)}>Przywróć domyślny</button>
              )}
              <button type="button" className="primary" disabled={busy || !info} onClick={() => void choose(null)}>Zmień…</button>
            </div>
          </>
        ) : (
          <>
            <p>Notatki zostaną przeniesione tutaj:</p>
            <p className="data-path">{target}</p>
            <p className="muted">Okno na chwilę zniknie i otworzy się ponownie. Logowanie i ustawienia zostaną.</p>
            {error && <p className="error" role="alert">{error}</p>}
            <div className="modal-actions">
              <button type="button" disabled={busy} onClick={() => setTarget(null)}>Wróć</button>
              <button type="button" className="primary" disabled={busy} onClick={() => void move()}>{busy ? 'Przenoszę…' : 'Przenieś'}</button>
            </div>
          </>
        )}
      </div>
    </Modal>
  );
}

/** Wynik przenoszenia zrobionego przy zamkniętym oknie (albo przy starcie, po wyborze w instalatorze). */
export function MoveReport() {
  const [report, setReport] = useState<{ ok: boolean; text: string } | null>(null);
  useEffect(() => {
    invoke<{ ok: boolean; text: string } | null>('take_move_report').then(setReport, () => {});
  }, []);
  const close = useCallback(() => setReport(null), []);
  if (!report) return null;
  return (
    <Modal title={report.ok ? 'Notatki przeniesione' : 'Nie udało się przenieść notatek'} onClose={close}>
      <div className="modal-body">
        <p>{report.ok ? 'Lokalna kopia notatek jest teraz tutaj:' : report.text}</p>
        {report.ok ? <p className="data-path">{report.text}</p> : <p className="muted">Nic nie zginęło — notatki są tam, gdzie były.</p>}
        <div className="modal-actions"><button type="button" className="primary" onClick={close}>OK</button></div>
      </div>
    </Modal>
  );
}
