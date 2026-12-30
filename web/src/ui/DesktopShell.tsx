import { useCallback, useEffect, useState, useSyncExternalStore } from 'react';
import { scheduler, session } from '../container';
import { saveDrafts } from '../data/drafts';
import { invoke, listen } from '../platform';
import { applyGlobalShortcut, shortcutLabel } from '../shortcuts';
import { Modal } from './Modal';
import { navigate } from './router';

/** Co robi krzyżyk okna: `tray` — aplikacja działa dalej obok zegara, `quit` — kończy działanie. */
export type OnClose = 'tray' | 'quit';
const KEY = 'mindspen.onClose';
const listeners = new Set<() => void>();

function getOnClose(): OnClose | null {
  const v = localStorage.getItem(KEY);
  return v === 'tray' || v === 'quit' ? v : null;
}

export function setOnClose(v: OnClose) {
  localStorage.setItem(KEY, v);
  listeners.forEach((l) => l());
}

export const useOnClose = () =>
  useSyncExternalStore((l) => (listeners.add(l), () => listeners.delete(l)), getOnClose);

/** Kończy aplikację — najpierw próbuje wysłać to, co jeszcze nie trafiło na serwer (część natywna i tak czeka najwyżej 8 s). */
async function quit() {
  await saveDrafts().catch(() => {});
  if (session.current.status === 'loggedIn') {
    await Promise.race([scheduler.now().catch(() => {}), new Promise((r) => setTimeout(r, 5_000))]);
  }
  await invoke('quit');
}

/** Zachowania aplikacji Windows: zamykanie okna, „Nowa notatka” ze skrótu i menu przy zegarze. */
export function DesktopShell() {
  const [asking, setAsking] = useState(false);

  const close = useCallback(async (mode: OnClose) => {
    await invoke('hide_window');
    if (mode === 'quit') await quit();
  }, []);

  useEffect(() => {
    // Prośba, żeby nie usuwać bazy, gdy na dysku brakuje miejsca (są w niej też niewysłane zmiany)
    void navigator.storage?.persist?.();
    const subscriptions = [
      listen('new-note', () => {
        if (session.current.status === 'loggedIn') navigate('/new');
      }),
      listen('close-requested', () => {
        const mode = getOnClose();
        if (mode) void close(mode);
        else setAsking(true);
      }),
      listen('quit-requested', () => void quit()),
    ];
    void Promise.all(subscriptions).then(() => invoke('frontend_ready')).then(applyGlobalShortcut);
    return () => subscriptions.forEach((s) => void s.then((off) => off()));
  }, [close]);

  const cancel = useCallback(() => setAsking(false), []);
  const choose = (mode: OnClose) => {
    setOnClose(mode);
    setAsking(false);
    void close(mode);
  };

  if (!asking) return null;
  const newNoteKeys = shortcutLabel('newNote');
  return (
    <Modal title="Co robić po zamknięciu okna?" onClose={cancel}>
      <div className="modal-body">
        <p>
          Aplikacja może działać dalej w tle, z ikoną obok zegara. Notatki synchronizują się wtedy na bieżąco
          {newNoteKeys && <>, a skrót <b>{newNoteKeys}</b> od razu otwiera nową notatkę</>}.
        </p>
        <p className="muted">Wybór można zmienić w menu pod swoim imieniem.</p>
        <div className="modal-actions">
          <button type="button" onClick={() => choose('quit')}>Zamykaj całkiem</button>
          <button type="button" className="primary" onClick={() => choose('tray')}>Działaj w tle</button>
        </div>
      </div>
    </Modal>
  );
}
