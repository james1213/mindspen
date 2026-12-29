/*
 * Skróty klawiszowe: lista działań, rozpoznawanie wciśniętych klawiszy i zasady, czego nie wolno przypisać.
 * Skrót to napis „Ctrl+Shift+X”: modyfikatory zawsze w kolejności Win, Ctrl, Alt, Shift, na końcu klawisz.
 */

export type ShortcutId =
  | 'newNote' | 'bold' | 'italic' | 'underline' | 'strike' | 'link' | 'undo' | 'redo'
  | 'indent' | 'outdent' | 'moveUp' | 'moveDown';

export interface ShortcutAction {
  id: ShortcutId;
  name: string;
  default: string;
  /** Dodatkowe skróty, które działają, dopóki użytkownik nie wybierze własnego. */
  aliases?: string[];
}

export const EDITOR_ACTIONS: ShortcutAction[] = [
  { id: 'bold', name: 'Pogrubienie', default: 'Ctrl+B' },
  { id: 'italic', name: 'Kursywa', default: 'Ctrl+I' },
  { id: 'underline', name: 'Podkreślenie', default: 'Ctrl+U' },
  { id: 'strike', name: 'Przekreślenie', default: 'Ctrl+Shift+X' },
  { id: 'link', name: 'Link z zaznaczonego tekstu', default: 'Ctrl+K' },
  { id: 'undo', name: 'Cofnij', default: 'Ctrl+Z' },
  { id: 'redo', name: 'Ponów', default: 'Ctrl+Y', aliases: ['Ctrl+Shift+Z'] },
  { id: 'indent', name: 'Zwiększ wcięcie listy', default: 'Tab' },
  { id: 'outdent', name: 'Zmniejsz wcięcie listy', default: 'Shift+Tab' },
  { id: 'moveUp', name: 'Przesuń linię lub blok w górę', default: 'Alt+Shift+ArrowUp' },
  { id: 'moveDown', name: 'Przesuń linię lub blok w dół', default: 'Alt+Shift+ArrowDown' },
];

/** W Windows skrót nowej notatki jest globalny; Ctrl+Alt+N to na polskiej klawiaturze AltGr+N, czyli „ń”. */
export const newNoteAction = (desktop: boolean): ShortcutAction => ({
  id: 'newNote', name: 'Nowa notatka', default: desktop ? 'Win+Alt+N' : 'Ctrl+Alt+N',
});

/** Własne skróty użytkownika: brak wpisu = domyślny, null = wyłączony. */
export type CustomShortcuts = Partial<Record<ShortcutId, string | null>>;

// ------------------------------------------------------------------ rozpoznawanie klawiszy

export interface KeyLike {
  key: string;
  code: string;
  ctrlKey: boolean;
  altKey: boolean;
  shiftKey: boolean;
  metaKey: boolean;
}

const PUNCTUATION: Record<string, string> = {
  Minus: '-', Equal: '=', Comma: ',', Period: '.', Slash: '/', Semicolon: ';', Quote: "'",
  BracketLeft: '[', BracketRight: ']', Backslash: '\\', Backquote: '`',
};
const NAMED = new Set([
  'Tab', 'Enter', 'Escape', 'Backspace', 'Delete', 'Insert', 'Home', 'End', 'PageUp', 'PageDown',
  'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight',
]);
const ARROWS: Record<string, string> = { ArrowUp: '↑', ArrowDown: '↓', ArrowLeft: '←', ArrowRight: '→' };

/** Nazwa klawisza niezależna od Shift; litera według układu klawiatury, więc AltGr+N to „Ń”, a nie „N”. */
function keyName(e: KeyLike): string | null {
  if (e.key === ' ') return 'Space';
  if (NAMED.has(e.key) || /^F\d{1,2}$/.test(e.key)) return e.key;
  if (/^\p{L}$/u.test(e.key)) return e.key.toUpperCase();
  const digit = /^Digit(\d)$/.exec(e.code);
  return digit ? digit[1] : (PUNCTUATION[e.code] ?? null);
}

/** Wciśnięty skrót albo null (sam modyfikator, nieobsługiwany klawisz). Na Macu Cmd działa jak Ctrl. */
export function comboOf(e: KeyLike, mac = false): string | null {
  const key = keyName(e);
  if (!key) return null;
  const mods = [
    e.metaKey && !mac && 'Win', (e.ctrlKey || (mac && e.metaKey)) && 'Ctrl', e.altKey && 'Alt', e.shiftKey && 'Shift',
  ].filter(Boolean);
  return [...mods, key].join('+');
}

/** Skrót do pokazania: „Alt+Shift+↑”. */
export function comboLabel(combo: string): string {
  return combo.split('+').map((k) => ARROWS[k] ?? (k === 'Space' ? 'Spacja' : k)).join('+');
}

/** Zapis dla części natywnej (tauri-plugin-global-shortcut): „Super+Alt+N”. */
export const comboForTauri = (combo: string) => combo.replace(/^Win\+/, 'Super+');

// ------------------------------------------------------------------ przypisania

/** Skróty działania: własny albo domyślny z dodatkowymi; pusta lista — wyłączony. */
export function combosFor(action: ShortcutAction, custom: CustomShortcuts): string[] {
  const own = custom[action.id];
  if (own === undefined) return [action.default, ...(action.aliases ?? [])];
  return own === null ? [] : [own];
}

/** Które działanie ma ten skrót. */
export function actionFor(combo: string | null, actions: ShortcutAction[], custom: CustomShortcuts): ShortcutAction | undefined {
  return combo === null ? undefined : actions.find((a) => combosFor(a, custom).includes(combo));
}

/** Odczyt zapisanych ustawień: pomija nieznane działania i uszkodzone wpisy. */
export function parseCustom(json: string | null, actions: ShortcutAction[]): CustomShortcuts {
  const out: CustomShortcuts = {};
  try {
    const raw = JSON.parse(json ?? '{}') as Record<string, unknown> | null;
    for (const { id } of actions) {
      const v = raw?.[id];
      if (v === null || (typeof v === 'string' && v !== '')) out[id] = v;
    }
  } catch { /* uszkodzony zapis — skróty domyślne */ }
  return out;
}

const CLIPBOARD = new Set(['Ctrl+C', 'Ctrl+V', 'Ctrl+X', 'Ctrl+A', 'Ctrl+Shift+V']);
const BROWSER = new Set(['Ctrl+T', 'Ctrl+N', 'Ctrl+W', 'Ctrl+Shift+T', 'Ctrl+Shift+N', 'Ctrl+Shift+W']);
const TYPING = new Set(['Enter', 'Escape', 'Backspace', 'Delete', 'Insert', 'Home', 'End', 'PageUp', 'PageDown']);

/** Dlaczego nie można przypisać tego skrótu do działania; null — można. */
export function shortcutProblem(
  combo: string, id: ShortcutId, actions: ShortcutAction[], custom: CustomShortcuts, desktop: boolean,
): string | null {
  const parts = combo.split('+');
  const key = parts[parts.length - 1];
  const mods = parts.slice(0, -1);
  const global = desktop && id === 'newNote';
  if (/^[^\x00-\x7f]$/.test(key)) return `Na tej klawiaturze to litera „${key.toLowerCase()}”. Wybierz inny skrót.`;
  if (key === 'Tab') {
    if ((id !== 'indent' && id !== 'outdent') || mods.some((m) => m !== 'Shift')) return 'Tab działa tylko jako wcięcie listy.';
  } else {
    if (TYPING.has(key) || (key.startsWith('Arrow') && !mods.includes('Alt')) || CLIPBOARD.has(combo)) {
      return 'Ten skrót jest potrzebny do zwykłego pisania i kopiowania.';
    }
    if (combo === 'Alt+F4' || combo === 'Alt+Space') return 'Tego skrótu używa system.';
    if (!desktop && BROWSER.has(combo)) return 'Tego skrótu używa przeglądarka.';
    if (mods.includes('Win') && !global) {
      return desktop ? 'Klawisz Win działa tylko w skrócie nowej notatki.' : 'Klawisz Win nie działa w przeglądarce.';
    }
    // Globalny skrót działa w każdym programie, więc sam Ctrl+litera zabrałby go wszystkim innym
    if (global && mods.length < 2) return 'Ten skrót działa we wszystkich programach — użyj co najmniej dwóch klawiszy z Win, Ctrl, Alt, Shift.';
    if (!mods.some((m) => m !== 'Shift') && !/^F\d+$/.test(key)) return 'Dodaj Ctrl lub Alt.';
  }
  const taken = actionFor(combo, actions, custom);
  return taken && taken.id !== id ? `${comboLabel(combo)} ma już działanie „${taken.name}”.` : null;
}
