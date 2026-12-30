import { useEffect, useRef, useState } from 'react';
import { repo } from '../../container';
import { saveDelay } from '../../core/saveDelay';
import { addDraftSource } from '../../data/drafts';
import type { EditorModel } from './editorModel';

/**
 * Tytuł notatki. Pusty = tytułem jest pierwsza linijka (widać ją jako podpowiedź); wpisany — własny tytuł.
 * Zapis po krótkiej przerwie w pisaniu i przy wyjściu z pola.
 */
export function TitleField({ model, title, readOnly }: { model: EditorModel; title: string | null; readOnly: boolean }) {
  const [value, setValue] = useState(title ?? '');
  const focused = useRef(false);
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  /** Od kiedy zmiana czeka na zapis. */
  const since = useRef(0);
  const latest = useRef(value);

  // Zmiana z innego urządzenia — tylko gdy ktoś akurat nie pisze w tym polu
  useEffect(() => {
    if (!focused.current) {
      setValue(title ?? '');
      latest.current = title ?? '';
    }
  }, [title]);

  const save = () => {
    clearTimeout(timer.current);
    timer.current = undefined;
    return repo.setTitle(model.noteId, latest.current);
  };
  useEffect(() => {
    const saveWaiting = async () => {
      if (timer.current !== undefined) await save();
    };
    const forget = addDraftSource({
      drafts: () => (timer.current === undefined ? [] : [{ noteId: model.noteId, title: latest.current }]),
      save: saveWaiting,
    });
    return () => {
      forget();
      void saveWaiting(); // zamknięcie notatki w trakcie pisania
    };
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  const auto = model.blocks.find((b) => b.text.trim())?.text.trim() ?? '';
  return (
    <input
      className="note-title-input"
      aria-label="Tytuł notatki"
      title="Tytuł — zostaw pusty, a tytułem będzie pierwsza linijka notatki"
      placeholder={auto || 'Tytuł'}
      maxLength={200}
      readOnly={readOnly}
      value={value}
      onChange={(e) => {
        setValue(e.target.value);
        latest.current = e.target.value;
        const now = Date.now();
        if (timer.current === undefined) since.current = now;
        clearTimeout(timer.current);
        timer.current = setTimeout(() => void save(), saveDelay(600, since.current, now));
      }}
      onFocus={() => (focused.current = true)}
      onBlur={() => {
        focused.current = false;
        if (timer.current !== undefined) void save();
      }}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || (e.key === 'ArrowDown' && !e.shiftKey)) {
          e.preventDefault();
          model.focusStart();
        }
      }}
    />
  );
}
