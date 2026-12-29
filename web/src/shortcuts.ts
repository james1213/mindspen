/* Skróty klawiszowe użytkownika — zapamiętane na tym urządzeniu. Zasady i lista działań: core/shortcuts.ts. */
import { useSyncExternalStore } from 'react';
import {
  actionFor, comboForTauri, comboLabel, comboOf, combosFor, EDITOR_ACTIONS, newNoteAction, parseCustom, shortcutProblem,
  type CustomShortcuts, type KeyLike, type ShortcutId,
} from './core/shortcuts';
import { invoke, isDesktop } from './platform';

const KEY = 'mindspen.shortcuts';
const mac = /Mac|iPhone|iPad/.test(globalThis.navigator?.platform ?? '');
export const NEW_NOTE = newNoteAction(isDesktop);
export const ACTIONS = [NEW_NOTE, ...EDITOR_ACTIONS];

interface State {
  custom: CustomShortcuts;
  /** Windows: skrótu nowej notatki nie da się włączyć, bo zajmuje go inny program. */
  globalTaken: boolean;
}

let state: State = { custom: parseCustom(globalThis.localStorage?.getItem(KEY) ?? null, ACTIONS), globalTaken: false };
const listeners = new Set<() => void>();

function update(next: Partial<State>) {
  state = { ...state, ...next };
  listeners.forEach((l) => l());
}

// Zmiana w innej karcie
globalThis.window?.addEventListener('storage', (e) => {
  if (e.key === KEY) update({ custom: parseCustom(e.newValue, ACTIONS) });
});

export const useShortcuts = () => useSyncExternalStore((l) => (listeners.add(l), () => listeners.delete(l)), () => state);

const action = (id: ShortcutId) => ACTIONS.find((a) => a.id === id)!;

function save(custom: CustomShortcuts) {
  localStorage.setItem(KEY, JSON.stringify(custom));
  update({ custom });
  void applyGlobalShortcut();
}

/** Przypisuje skrót (null — wyłącza); zwraca zdanie, dlaczego się nie da, albo null. */
export function setShortcut(id: ShortcutId, combo: string | null): string | null {
  const problem = combo === null ? null : shortcutProblem(combo, id, ACTIONS, state.custom, isDesktop);
  if (problem) return problem;
  const custom = { ...state.custom };
  if (combo === action(id).default) delete custom[id];
  else custom[id] = combo;
  save(custom);
  return null;
}

/** Przywraca skrót domyślny — o ile nie zajmuje go już inne działanie. */
export const resetShortcut = (id: ShortcutId) => setShortcut(id, action(id).default);
export const resetAllShortcuts = () => save({});

export const pressedCombo = (e: KeyLike) => comboOf(e, mac);
export const pressedAction = (e: KeyLike): ShortcutId | undefined => actionFor(pressedCombo(e), ACTIONS, state.custom)?.id;

/** Skrót działania do pokazania („Ctrl+Y”) albo null, gdy wyłączony. */
export function shortcutLabel(id: ShortcutId): string | null {
  const combo = combosFor(action(id), state.custom)[0];
  return combo ? comboLabel(combo) : null;
}

/** „Pogrubienie (Ctrl+B)” — podpowiedź przycisku. */
export function withShortcut(text: string, id: ShortcutId): string {
  const label = shortcutLabel(id);
  return label ? `${text} (${label})` : text;
}

// ------------------------------------------------------------------ skrót globalny (tylko aplikacja Windows)

let queue: Promise<void> = Promise.resolve();

/** Polecenia po kolei: wyłączenie na czas wybierania nie może wyprzedzić wcześniejszego włączenia. */
function register(combo: () => string | null): Promise<void> {
  if (!isDesktop) return Promise.resolve();
  queue = queue.then(async () => {
    const c = combo();
    try {
      await invoke('set_new_note_shortcut', { shortcut: c && comboForTauri(c), label: c && comboLabel(c) });
      if (state.globalTaken) update({ globalTaken: false });
    } catch (e) {
      console.warn('Nie udało się włączyć skrótu nowej notatki', e);
      update({ globalTaken: true });
    }
  });
  return queue;
}

export const applyGlobalShortcut = () => register(() => combosFor(NEW_NOTE, state.custom)[0] ?? null);
/** Na czas wybierania skrótu — inaczej jego naciśnięcie otworzyłoby nową notatkę. */
export const suspendGlobalShortcut = () => register(() => null);
