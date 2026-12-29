import { useEffect, useRef, useState } from 'react';
import { comboLabel, combosFor, EDITOR_ACTIONS, type ShortcutAction, type ShortcutId } from '../core/shortcuts';
import { isDesktop } from '../platform';
import {
  applyGlobalShortcut, NEW_NOTE, pressedCombo, resetAllShortcuts, resetShortcut, setShortcut, suspendGlobalShortcut, useShortcuts,
} from '../shortcuts';
import { RestoreIcon } from './icons';
import { Modal } from './Modal';

/** Znaki na początku linii — stałe, takie same na telefonie (core/blockShortcuts.ts). */
const LINE_STARTS: [string, string][] = [
  ['- lub *', 'Lista punktowana'], ['1.', 'Lista numerowana'], ['[]', 'Pole do odhaczania'],
  ['#, ##, ###', 'Nagłówek duży, średni, mały'], ['>', 'Cytat'],
];

/** Lista skrótów klawiszowych; kliknięcie skrótu pozwala wcisnąć nowy. Ustawienia zostają na tym urządzeniu. */
export function ShortcutsDialog({ onClose }: { onClose: () => void }) {
  const { custom, globalTaken } = useShortcuts();
  const [recording, setRecording] = useState<ShortcutId | null>(null);
  const [error, setError] = useState<{ id: ShortcutId; text: string } | null>(null);

  useEffect(() => {
    if (!recording) return;
    void suspendGlobalShortcut();
    // W fazie przechwytywania: wciśnięte klawisze nie mogą zadziałać nigdzie indziej (także Esc nie zamyka okna)
    const onKey = (e: KeyboardEvent) => {
      e.preventDefault();
      e.stopImmediatePropagation();
      if (e.repeat) return;
      const combo = pressedCombo(e);
      if (!combo) return; // sam Ctrl, Alt, Shift — czekamy na resztę
      if (combo === 'Escape') {
        setError(null);
        setRecording(null);
        return;
      }
      const problem = setShortcut(recording, combo);
      setError(problem ? { id: recording, text: problem } : null);
      if (!problem) setRecording(null);
    };
    window.addEventListener('keydown', onKey, true);
    return () => {
      window.removeEventListener('keydown', onKey, true);
      void applyGlobalShortcut();
    };
  }, [recording]);

  const row = (action: ShortcutAction) => {
    const { id } = action;
    const combos = combosFor(action, custom);
    const active = recording === id;
    const problem = error?.id === id ? error.text
      : id === NEW_NOTE.id && globalTaken ? 'Ten skrót zajmuje inny program. Wybierz inny.' : null;
    return (
      <li key={id}>
        <div className="shortcut-row">
          <span>{action.name}{id === NEW_NOTE.id && isDesktop && <span className="muted"> — z każdego programu</span>}</span>
          {active && (
            // onMouseDown: przycisk nie może najpierw zakończyć wybierania (onBlur)
            <button type="button" className="text-button" onMouseDown={(e) => e.preventDefault()} onClick={() => {
              setShortcut(id, null);
              setError(null);
              setRecording(null);
            }}>Wyłącz skrót</button>
          )}
          {!active && custom[id] !== undefined && (
            <button type="button" className="icon-button" title={`Przywróć ${comboLabel(action.default)}`}
              aria-label={`${action.name}: przywróć ${comboLabel(action.default)}`} onClick={() => {
                const text = resetShortcut(id);
                setError(text ? { id, text } : null);
              }}><RestoreIcon size={16} /></button>
          )}
          <KeysButton label={active ? 'Naciśnij klawisze…' : combos.length > 0 ? combos.map(comboLabel).join(' lub ') : 'wyłączony'}
            name={action.name} recording={active} off={combos.length === 0}
            onStart={() => {
              setError(null);
              setRecording(id);
            }}
            onStop={() => setRecording((r) => (r === id ? null : r))} />
        </div>
        {problem && <p className="error" role="alert">{problem}</p>}
      </li>
    );
  };

  return (
    <Modal title="Skróty klawiszowe" onClose={onClose} wide>
      <div className="modal-body">
        <p className="muted">Kliknij skrót, aby go zmienić, i naciśnij nowe klawisze. Esc anuluje.</p>
        <ul className="shortcut-list">
          {row(NEW_NOTE)}
          <h3>W notatce</h3>
          {EDITOR_ACTIONS.map(row)}
          <h3>Na początku linii (znak i spacja) — stałe</h3>
          {LINE_STARTS.map(([keys, name]) => (
            <li key={keys}><div className="shortcut-row"><span>{name}</span><span className="keys off">{keys}</span></div></li>
          ))}
        </ul>
        <p className="muted">Ctrl+klik otwiera link. Skróty zapamiętują się na tym urządzeniu.</p>
        {Object.keys(custom).length > 0 && (
          <div className="modal-actions">
            <button type="button" onClick={() => {
              setError(null);
              resetAllShortcuts();
            }}>Przywróć wszystkie domyślne</button>
          </div>
        )}
      </div>
    </Modal>
  );
}

function KeysButton({ label, name, recording, off, onStart, onStop }: {
  label: string;
  name: string;
  recording: boolean;
  off: boolean;
  onStart: () => void;
  onStop: () => void;
}) {
  const ref = useRef<HTMLButtonElement>(null);
  return (
    <button ref={ref} type="button" className={`keys${recording ? ' recording' : ''}${off && !recording ? ' off' : ''}`}
      aria-label={`${name}: ${label}`} onBlur={onStop} onClick={() => {
        ref.current?.focus(); // Safari nie przenosi fokusu na kliknięty przycisk
        if (recording) onStop();
        else onStart();
      }}>{label}</button>
  );
}
