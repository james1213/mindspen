import { describe, expect, it } from 'vitest';
import {
  actionFor, comboForTauri, comboLabel, comboOf, combosFor, EDITOR_ACTIONS, newNoteAction, parseCustom, shortcutProblem,
  type CustomShortcuts, type KeyLike, type ShortcutId,
} from './shortcuts';

const press = (key: string, code: string, mods = ''): KeyLike => ({
  key, code, ctrlKey: mods.includes('c'), altKey: mods.includes('a'), shiftKey: mods.includes('s'), metaKey: mods.includes('m'),
});
const web = [newNoteAction(false), ...EDITOR_ACTIONS];
const desktop = [newNoteAction(true), ...EDITOR_ACTIONS];
const problem = (combo: string, id: ShortcutId, custom: CustomShortcuts = {}) => shortcutProblem(combo, id, web, custom, false);
const desktopProblem = (combo: string, id: ShortcutId) => shortcutProblem(combo, id, desktop, {}, true);

describe('skróty klawiszowe', () => {
  it('rozpoznaje klawisze niezależnie od Shift, Caps Lock i układu', () => {
    expect(comboOf(press('b', 'KeyB', 'c'))).toBe('Ctrl+B');
    expect(comboOf(press('X', 'KeyX', 'cs'))).toBe('Ctrl+Shift+X');
    expect(comboOf(press('!', 'Digit1', 'cs'))).toBe('Ctrl+Shift+1');
    expect(comboOf(press('ArrowUp', 'ArrowUp', 'as'))).toBe('Alt+Shift+ArrowUp');
    expect(comboOf(press('n', 'KeyN', 'ma'))).toBe('Win+Alt+N');
    expect(comboOf(press('b', 'KeyB', 'm'), true)).toBe('Ctrl+B'); // Cmd na Macu
    expect(comboOf(press('Control', 'ControlLeft', 'c'))).toBeNull();
  });

  it('AltGr+N to litera „ń”, a nie skrót Ctrl+Alt+N', () => {
    const combo = comboOf(press('ń', 'KeyN', 'ca'))!;
    expect(actionFor(combo, web, {})).toBeUndefined();
    expect(problem(combo, 'bold')).toContain('„ń”');
  });

  it('domyślne skróty przechodzą własne zasady i nie powtarzają się', () => {
    for (const [list, isDesktop] of [[web, false], [desktop, true]] as const) {
      const all = list.flatMap((a) => combosFor(a, {}));
      expect(new Set(all).size).toBe(all.length);
      for (const a of list) for (const c of combosFor(a, {})) expect(shortcutProblem(c, a.id, list, {}, isDesktop)).toBeNull();
    }
  });

  it('własny skrót zastępuje domyślny i zwalnia go dla innych', () => {
    const custom: CustomShortcuts = { bold: 'Ctrl+J', redo: 'Ctrl+Shift+Y', link: null };
    expect(actionFor('Ctrl+J', web, custom)?.id).toBe('bold');
    expect(actionFor('Ctrl+B', web, custom)).toBeUndefined();
    expect(actionFor('Ctrl+Shift+Z', web, custom)).toBeUndefined();
    expect(actionFor('Ctrl+K', web, custom)).toBeUndefined();
    expect(problem('Ctrl+B', 'italic', custom)).toBeNull();
    expect(problem('Ctrl+J', 'italic', custom)).toContain('Pogrubienie');
  });

  it('odrzuca skróty, które psułyby pisanie, system albo przeglądarkę', () => {
    for (const c of ['B', 'Shift+B', 'Ctrl+C', 'Ctrl+V', 'Enter', 'Ctrl+ArrowLeft', 'Tab', 'Alt+F4', 'Ctrl+T', 'Win+B']) {
      expect(problem(c, 'bold'), c).not.toBeNull();
    }
    for (const c of ['F2', 'Alt+B', 'Ctrl+Shift+1', 'Alt+ArrowUp', 'Ctrl+.']) expect(problem(c, 'bold'), c).toBeNull();
  });

  it('skrót globalny w Windows: co najmniej dwa modyfikatory; Win tylko tam', () => {
    expect(desktopProblem('Ctrl+M', 'newNote')).toContain('we wszystkich programach');
    expect(desktopProblem('Win+Shift+M', 'newNote')).toBeNull();
    expect(desktopProblem('Win+Alt+B', 'bold')).toContain('Win');
    expect(comboForTauri('Win+Alt+N')).toBe('Super+Alt+N');
  });

  it('zapis: pomija nieznane i uszkodzone wpisy', () => {
    expect(parseCustom('{"bold":"Ctrl+J","link":null,"italic":5,"stare":"Ctrl+Q"}', web)).toEqual({ bold: 'Ctrl+J', link: null });
    for (const bad of [null, 'null', '{', '[]']) expect(parseCustom(bad, web)).toEqual({});
    expect(comboLabel('Alt+Shift+ArrowUp')).toBe('Alt+Shift+↑');
  });
});
