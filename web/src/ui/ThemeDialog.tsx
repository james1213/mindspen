import { useSyncExternalStore } from 'react';
import { getTheme, setTheme, subscribeTheme, THEMES } from '../theme';
import { Modal } from './Modal';

/** Wybór motywu kolorystycznego (zapamiętany w tej przeglądarce). */
export function ThemeDialog({ onClose }: { onClose: () => void }) {
  const current = useSyncExternalStore(subscribeTheme, getTheme);
  return (
    <Modal title="Motyw" onClose={onClose} wide>
      <div className="modal-body">
        <div className="theme-list" role="radiogroup" aria-label="Motyw">
          {THEMES.map((t) => (
            <button key={t.id} type="button" role="radio" aria-checked={current === t.id}
              className={`theme-option${current === t.id ? ' current' : ''}`} onClick={() => setTheme(t.id)}>
              <span className="swatch" aria-hidden="true">
                <span style={{ background: t.colors[0] }} />
                <span style={{ background: t.colors[1] }} />
                <span style={{ background: t.colors[2], flex: '0 0 18%' }} />
              </span>
              <b>{t.name}</b>
              <small>{t.hint}</small>
            </button>
          ))}
        </div>
        <p className="muted">Motyw zapamiętuje się na tym urządzeniu.</p>
      </div>
    </Modal>
  );
}
