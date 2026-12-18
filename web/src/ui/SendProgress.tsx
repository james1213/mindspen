import { useLiveQuery } from 'dexie-react-hooks';
import { useEffect, useRef, useSyncExternalStore } from 'react';
import { db, scheduler } from '../container';

/** Mniej zmian niż tyle wysyła się w mgnieniu oka — pasek tylko by mignął. */
const WORTH_SHOWING = 100;

/** Czy po tej operacji warto pokazać postęp wysyłania (dużo zmian i jest połączenie z serwerem). */
export async function worthShowingProgress(): Promise<boolean> {
  return scheduler.status !== 'offline' && navigator.onLine && (await db.outbox.count()) >= WORTH_SHOWING;
}

/**
 * Postęp wysyłania dużej zmiany (usunięcie notatnika, opróżnienie kosza) na serwer. Lokalnie zmiana jest już
 * zapisana, więc okno można zamknąć w każdej chwili — reszta wyśle się w tle. Samo się zamyka po wysłaniu
 * albo po utracie połączenia.
 */
export function SendProgress({ label, onClose }: { label: string; onClose: () => void }) {
  const status = useSyncExternalStore(scheduler.subscribe, scheduler.getSnapshot);
  const left = useLiveQuery(() => db.outbox.count(), []);
  const total = useRef(0);
  if (left !== undefined) total.current = Math.max(total.current, left);
  const sent = total.current - (left ?? total.current);
  const finished = left === 0 || status === 'offline';

  useEffect(() => scheduler.request(0), []);
  useEffect(() => {
    if (finished) onClose();
  }, [finished, onClose]);

  return (
    <div className="modal-body">
      <p>{label}</p>
      <progress max={total.current || 1} value={sent} className="import-progress" aria-label={label} />
      <p className="muted" role="status">
        {total.current > 0 ? `Wysłano ${sent} z ${total.current} zmian. ` : ''}Możesz zamknąć to okno — reszta wyśle się w tle.
      </p>
      <div className="modal-actions">
        <button type="button" onClick={onClose}>Zamknij</button>
      </div>
    </div>
  );
}
