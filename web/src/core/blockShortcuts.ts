import type { BlockType } from '../data/records';

/** Skróty Markdown na początku bloku: „- ”, „1. ”, „[] ”, „# ”, „> ” (jak BlockShortcuts.kt na Androidzie). */
export interface ShortcutMatch {
  type: BlockType;
  level: number | null;
  text: string;
}

const RULES: [string, BlockType, number | null][] = [
  ['### ', 'heading', 3],
  ['## ', 'heading', 2],
  ['# ', 'heading', 1],
  ['- ', 'bullet', null],
  ['* ', 'bullet', null],
  ['1. ', 'numbered', null],
  ['[] ', 'checkbox', null],
  ['[ ] ', 'checkbox', null],
  ['> ', 'quote', null],
];

/** Nowy typ bloku i tekst bez znacznika albo null, gdy tekst nie zaczyna się od skrótu. */
export function detectShortcut(text: string): ShortcutMatch | null {
  for (const [prefix, type, level] of RULES) {
    if (text.startsWith(prefix)) return { type, level, text: text.slice(prefix.length) };
  }
  return null;
}
