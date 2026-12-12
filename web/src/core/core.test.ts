import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { detectShortcut } from './blockShortcuts';
import { keyBetween } from './fractionalIndex';
import { formatSize, sha256Hex } from './hash';
import { uuidv7 } from './ids';
import { adjustMarks, normalizeMarks, segments, setMarkValue, splitMarks, toggleMark, valueOn } from './marks';
import { fold, words } from './textFold';

const fixtures = JSON.parse(readFileSync(new URL('../../../api/fixtures/fractional-index.json', import.meta.url), 'utf8'));

describe('keyBetween — wspólne wektory z api/fixtures (te same co serwer i Android)', () => {
  it.each(fixtures.between as { a: string | null; b: string | null; expected: string }[])(
    'keyBetween($a, $b) = $expected',
    ({ a, b, expected }) => expect(keyBetween(a, b)).toBe(expected),
  );

  it.each(fixtures.invalid as { a: string | null; b: string | null; why: string }[])('błąd: $why ($a, $b)', ({ a, b }) => {
    expect(() => keyBetween(a, b)).toThrow();
  });

  const generators: Record<string, (p: string | null) => string> = {
    append: (p) => keyBetween(p, null),
    prepend: (p) => keyBetween(null, p),
    insertAfterFirst: (p) => keyBetween('a0', p ?? 'a1'),
  };
  it.each(Object.keys(fixtures.sequences))('sekwencja %s', (name) => {
    const expected: string[] = fixtures.sequences[name].keys;
    let prev: string | null = null;
    const actual = expected.map(() => (prev = generators[name](prev)));
    expect(actual).toEqual(expected);
  });
});

describe('identyfikatory', () => {
  it('UUIDv7 ma wersję 7, wariant RFC i czas na początku', () => {
    const id = uuidv7(Date.UTC(2026, 11, 11));
    expect(id).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    expect(parseInt(id.replace(/-/g, '').slice(0, 12), 16)).toBe(Date.UTC(2026, 11, 11));
    expect(uuidv7()).not.toBe(uuidv7());
  });
});

describe('pliki', () => {
  it('SHA-256 jako hex małymi literami (jak na serwerze)', async () => {
    expect(await sha256Hex(new TextEncoder().encode('abc').buffer as ArrayBuffer)).toBe(
      'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad',
    );
  });

  it('rozmiar dla ludzi', () => {
    expect(formatSize(512)).toBe('512 B');
    expect(formatSize(1536)).toBe('1,5 KB');
    expect(formatSize(3.2 * 1024 * 1024)).toBe('3,2 MB');
  });
});

describe('wyszukiwanie bez polskich znaków', () => {
  it('ujednolica jak Android', () => {
    expect(fold('Żółty Łabędź')).toBe('zolty labedz');
    expect(words('Kupić mleko, mleko!')).toEqual(['kupic', 'mleko']);
  });
});

describe('skróty Markdown', () => {
  it('rozpoznaje znaczniki na początku', () => {
    expect(detectShortcut('- mleko')).toEqual({ type: 'bullet', level: null, text: 'mleko' });
    expect(detectShortcut('## Plan')).toEqual({ type: 'heading', level: 2, text: 'Plan' });
    expect(detectShortcut('[] ')).toEqual({ type: 'checkbox', level: null, text: '' });
    expect(detectShortcut('1. raz')?.type).toBe('numbered');
    expect(detectShortcut('zwykły tekst')).toBeNull();
  });
});

describe('formatowanie', () => {
  const bold = (start: number, end: number) => ({ type: 'bold' as const, start, end });

  it('pisanie przed zakresem go przesuwa, za nim — nie rozszerza', () => {
    expect(adjustMarks('abc', 'Xabc', [bold(0, 3)])).toEqual([bold(1, 4)]);
    expect(adjustMarks('abc', 'abcX', [bold(0, 3)])).toEqual([bold(0, 3)]);
    expect(adjustMarks('abc', 'aXbc', [bold(0, 3)])).toEqual([bold(0, 4)]);
    expect(adjustMarks('abc', 'ac', [bold(1, 2)])).toEqual([]);
  });

  it('podział bloku dzieli zakresy', () => {
    expect(splitMarks([bold(0, 5)], 2)).toEqual([[bold(0, 2)], [bold(0, 3)]]);
  });

  it('normalizacja scala stykające się zakresy i sortuje', () => {
    expect(normalizeMarks([bold(3, 5), bold(0, 3), { type: 'italic', start: 1, end: 1 }])).toEqual([bold(0, 5)]);
  });

  it('Ctrl+B włącza i wyłącza pogrubienie zaznaczenia', () => {
    const on = toggleMark([], 'bold', 1, 4);
    expect(on).toEqual([bold(1, 4)]);
    expect(toggleMark(on, 'bold', 2, 3)).toEqual([bold(1, 2), bold(3, 4)]);
    expect(toggleMark([bold(0, 2)], 'bold', 0, 5)).toEqual([bold(0, 5)]);
  });

  it('kolor / czcionka / rozmiar: zastąpienie wartości, zdjęcie, scalanie tylko tej samej wartości', () => {
    const red = setMarkValue([], 'color', 0, 5, 'red');
    expect(red).toEqual([{ type: 'color', start: 0, end: 5, value: 'red' }]);
    const blue = setMarkValue(red, 'color', 2, 4, 'blue');
    expect(blue).toEqual([
      { type: 'color', start: 0, end: 2, value: 'red' },
      { type: 'color', start: 2, end: 4, value: 'blue' },
      { type: 'color', start: 4, end: 5, value: 'red' },
    ]);
    expect(valueOn(blue, 'color', 2, 4)).toBe('blue');
    expect(setMarkValue(blue, 'color', 0, 5, null)).toEqual([]);
    expect(normalizeMarks([{ type: 'size', start: 0, end: 2, value: 'large' }, { type: 'size', start: 2, end: 4, value: 'large' }]))
      .toEqual([{ type: 'size', start: 0, end: 4, value: 'large' }]);
  });

  it('odcinki do rysowania', () => {
    expect(segments('abcd', [bold(1, 3)]).map((s) => [s.text, s.marks.length])).toEqual([['a', 0], ['bc', 1], ['d', 0]]);
  });
});
