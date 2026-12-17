import { normalizeMarks } from '../core/marks';
import type { BlockType, Mark } from '../data/records';
import { parseMarkup, type MarkupElement, type MarkupNode } from './markup';

/*
 * ENML (treść notatki Evernote, XHTML) → linie notatki Mind's Pen: typ bloku, tekst i formatowanie (marks).
 * Obsługujemy to, co ma odpowiednik w naszym modelu (api/README.md, rozdział 4); resztę upraszczamy:
 * tabela → wiersze z komórkami rozdzielonymi „ | ”, zaszyfrowany fragment → informacja w tekście.
 */

export interface ImportBlock {
  type: BlockType;
  text: string;
  marks: Mark[];
  level: number | null;
  indent: number;
  checked: boolean;
  /** Załącznik (image/file): MD5 bajtów z <en-media hash>. */
  media?: string;
}

export interface EnmlStats {
  tables: number;
  encrypted: number;
}

interface Style {
  bold?: boolean;
  italic?: boolean;
  underline?: boolean;
  strike?: boolean;
  code?: boolean;
  highlight?: boolean;
  href?: string;
  color?: string;
  font?: string;
  size?: string;
}

interface Ctx {
  style: Style;
  /** Białe znaki dosłownie (pre). */
  pre: boolean;
  /** Blok kodu (pre albo `-en-codeblock`). */
  code: boolean;
  heading: number | null;
  quote: boolean;
  /** Rodzaj bieżącej listy i jej zagłębienie (0 = poza listą). */
  list: 'bullet' | 'numbered' | 'checkbox' | null;
  depth: number;
  /** Jesteśmy w <li> — linia jest pozycją listy. */
  item: { kind: 'bullet' | 'numbered' | 'checkbox'; indent: number; checked: boolean } | null;
  /** Komórka tabeli: elementy blokowe nie łamią linii. */
  inline: boolean;
}

const MAX_INDENT = 6;
const MAX_HREF = 2048;

const BLOCK = new Set([
  'div', 'p', 'section', 'article', 'header', 'footer', 'center', 'address', 'dl', 'dt', 'dd', 'figure',
  'figcaption', 'main', 'nav', 'aside', 'en-note', 'details', 'summary', 'body', 'html', 'form', 'fieldset',
  'caption', 'legend',
]);
const SKIP = new Set([
  'script', 'style', 'head', 'title', 'object', 'embed', 'iframe', 'noscript', 'svg', 'button', 'select',
  'textarea', 'map', 'applet', 'video', 'audio', 'canvas',
]);

// ------------------------------------------------------------------ CSS i kolory

function parseCss(style: string | undefined): Record<string, string> {
  const out: Record<string, string> = {};
  if (!style) return out;
  for (const part of style.split(';')) {
    const colon = part.indexOf(':');
    if (colon < 0) continue;
    out[part.slice(0, colon).trim().toLowerCase()] = part.slice(colon + 1).trim().toLowerCase();
  }
  return out;
}

const NAMED: Record<string, string> = {
  black: '#000000', white: '#ffffff', red: '#ff0000', darkred: '#8b0000', maroon: '#800000', crimson: '#dc143c',
  orange: '#ffa500', darkorange: '#ff8c00', yellow: '#ffff00', gold: '#ffd700', green: '#008000', lime: '#00ff00',
  darkgreen: '#006400', olive: '#808000', teal: '#008080', blue: '#0000ff', navy: '#000080', darkblue: '#00008b',
  royalblue: '#4169e1', dodgerblue: '#1e90ff', aqua: '#00ffff', cyan: '#00ffff', purple: '#800080', violet: '#ee82ee',
  magenta: '#ff00ff', fuchsia: '#ff00ff', indigo: '#4b0082', pink: '#ffc0cb', brown: '#a52a2a', gray: '#808080',
  grey: '#808080', silver: '#c0c0c0', darkgray: '#a9a9a9', darkgrey: '#a9a9a9', lightgray: '#d3d3d3',
};

/** Kolor CSS → [r, g, b, alfa] albo null. */
function rgb(color: string): [number, number, number, number] | null {
  const c = color.trim().toLowerCase().replace(/\s*!important$/, '');
  if (c === 'transparent' || c === 'inherit' || c === 'initial' || c === 'currentcolor') return null;
  const hex = NAMED[c] ?? c;
  let m = /^#([0-9a-f]{3})$/.exec(hex);
  if (m) return [...m[1]].map((x) => parseInt(x + x, 16)).concat(1) as [number, number, number, number];
  m = /^#([0-9a-f]{6})(?:[0-9a-f]{2})?$/.exec(hex);
  if (m) return [0, 2, 4].map((i) => parseInt(m![1].slice(i, i + 2), 16)).concat(1) as [number, number, number, number];
  m = /^rgba?\(\s*(\d+)[\s,]+(\d+)[\s,]+(\d+)(?:[\s,/]+([\d.]+%?))?\s*\)$/.exec(c);
  if (m) {
    const a = m[4] === undefined ? 1 : m[4].endsWith('%') ? parseFloat(m[4]) / 100 : parseFloat(m[4]);
    return [+m[1], +m[2], +m[3], a];
  }
  return null;
}

/** Kolor tekstu → jedna z nazw z api/README.md; czarny/biały/domyślny → brak koloru. */
export function mapColor(color: string): string | undefined {
  const c = rgb(color);
  if (!c || c[3] < 0.3) return undefined;
  const [r, g, b] = c.map((x) => x / 255);
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) / 2;
  const s = max === min ? 0 : (max - min) / (1 - Math.abs(2 * l - 1));
  if (s < 0.25 || max - min < 0.12) return l > 0.4 && l < 0.8 ? 'gray' : undefined;
  let h = 0;
  if (max === r) h = 60 * (((g - b) / (max - min)) % 6);
  else if (max === g) h = 60 * ((b - r) / (max - min) + 2);
  else h = 60 * ((r - g) / (max - min) + 4);
  if (h < 0) h += 360;
  if (h < 15 || h >= 330) return 'red';
  if (h < 40) return 'orange';
  if (h < 70) return 'yellow';
  if (h < 170) return 'green';
  if (h < 260) return 'blue';
  return 'purple';
}

/** Tło fragmentu = zakreślenie (o ile to nie biel ani przezroczystość). */
function isHighlight(color: string): boolean {
  // `background` może mieć więcej niż kolor — bierzemy pierwszy kolor
  const token = /#[0-9a-f]{3,8}|rgba?\([^)]*\)|[a-z]+/i.exec(color)?.[0];
  const c = token ? rgb(token) : null;
  return !!c && c[3] > 0.2 && !(c[0] > 240 && c[1] > 240 && c[2] > 240);
}

export function mapFont(family: string): string | undefined {
  const f = family.toLowerCase();
  if (/mono|courier|consolas|menlo|monaco|source code|fira code/.test(f)) return 'mono';
  if (/comic|hand|marker|script|caveat|brush|chalk|cursive|kalam|indie/.test(f)) return 'hand';
  if (/sans/.test(f)) return undefined;
  if (/serif|times|georgia|garamond|cambria|palatino|book antiqua|baskerville/.test(f)) return 'serif';
  return undefined;
}

/** Rozmiar CSS (px/pt/em/słowa) → small/large/huge; zwykły → undefined. */
export function mapSize(size: string): string | undefined {
  const s = size.trim().toLowerCase();
  const words: Record<string, string | undefined> = {
    'xx-small': 'small', 'x-small': 'small', small: 'small', medium: undefined, large: 'large', 'x-large': 'huge',
    'xx-large': 'huge', 'xxx-large': 'huge', smaller: 'small', larger: 'large',
  };
  if (s in words) return words[s];
  const m = /^([\d.]+)(px|pt|em|rem|%)?$/.exec(s);
  if (!m) return undefined;
  let px = parseFloat(m[1]);
  if (m[2] === 'pt') px = (px * 4) / 3;
  else if (m[2] === 'em' || m[2] === 'rem') px *= 16;
  else if (m[2] === '%') px = (px * 16) / 100;
  if (px < 12.5) return 'small';
  if (px < 18.5) return undefined;
  if (px < 25) return 'large';
  return 'huge';
}

/** Styl po wejściu w element (znacznik + atrybut style). */
function styleFor(el: MarkupElement, base: Style, inCode: boolean): Style {
  const s: Style = { ...base };
  switch (el.name) {
    case 'b': case 'strong': s.bold = true; break;
    case 'i': case 'em': case 'cite': case 'dfn': case 'var': s.italic = true; break;
    case 'u': case 'ins': s.underline = true; break;
    case 's': case 'strike': case 'del': s.strike = true; break;
    case 'code': case 'tt': case 'kbd': case 'samp': if (!inCode) s.code = true; break;
    case 'mark': s.highlight = true; break;
    case 'small': s.size = 'small'; break;
    case 'big': s.size = 'large'; break;
    case 'a': {
      const href = el.attrs.href?.trim();
      if (href && href.length <= MAX_HREF && /^(https?:|mailto:|tel:|ftp:)/i.test(href)) s.href = href;
      break;
    }
    case 'font': {
      if (el.attrs.color) s.color = mapColor(el.attrs.color);
      if (el.attrs.face) s.font = mapFont(el.attrs.face);
      const n = parseInt(el.attrs.size ?? '', 10);
      if (n > 0) s.size = n <= 2 ? 'small' : n === 3 ? undefined : n <= 5 ? 'large' : 'huge';
      break;
    }
  }
  const css = parseCss(el.attrs.style);
  const weight = css['font-weight'];
  if (weight) s.bold = weight === 'bold' || weight === 'bolder' || parseInt(weight, 10) >= 600;
  if (css['font-style']) s.italic = /italic|oblique/.test(css['font-style']);
  const deco = css['text-decoration'] ?? css['text-decoration-line'];
  if (deco) {
    if (deco.includes('underline')) s.underline = true;
    if (deco.includes('line-through')) s.strike = true;
    if (deco === 'none') s.underline = s.strike = false;
  }
  if (css.color) s.color = mapColor(css.color);
  const bg = css['background-color'] ?? css.background;
  if (css['--en-highlight'] || css['-evernote-highlight'] === 'true' || (bg && isHighlight(bg))) s.highlight = true;
  if (css['font-family']) s.font = inCode ? undefined : mapFont(css['font-family']);
  if (css['font-size']) s.size = mapSize(css['font-size']);
  return s;
}

function marksFor(style: Style, start: number, end: number): Mark[] {
  const out: Mark[] = [];
  const add = (type: Mark['type']) => out.push({ type, start, end });
  if (style.bold) add('bold');
  if (style.italic) add('italic');
  if (style.underline) add('underline');
  if (style.strike) add('strike');
  if (style.code) add('code');
  if (style.highlight) add('highlight');
  if (style.href) out.push({ type: 'link', start, end, href: style.href });
  if (style.color) out.push({ type: 'color', start, end, value: style.color });
  if (style.font) out.push({ type: 'font', start, end, value: style.font });
  if (style.size) out.push({ type: 'size', start, end, value: style.size });
  return out;
}

const isTrue = (v: string | undefined) => v?.replace(/\s/g, '') === 'true';

// ------------------------------------------------------------------ zamiana na linie

/** Zamienia treść ENML na linie notatki. */
export function enmlToBlocks(enml: string): { blocks: ImportBlock[]; stats: EnmlStats } {
  const blocks: ImportBlock[] = [];
  const stats: EnmlStats = { tables: 0, encrypted: 0 };

  let text = '';
  let marks: Mark[] = [];
  let todo: boolean | null = null;
  /** Kontekst z chwili, gdy linia dostała pierwszą treść (decyduje o typie linii). */
  let lineCtx: Ctx | null = null;

  const append = (raw: string, ctx: Ctx) => {
    let s = raw;
    if (!ctx.pre) {
      s = s.replace(/[ \t\r\n\f]+/g, ' ');
      if (text === '' || text.endsWith(' ')) s = s.replace(/^ /, '');
      s = s.replace(/ /g, ' ');
    }
    if (!s) return;
    if (ctx.pre && s.includes('\n')) {
      const parts = s.replace(/\r\n?/g, '\n').split('\n');
      parts.forEach((p, i) => {
        if (i > 0) flush(ctx, true);
        if (p) append(p, { ...ctx, pre: true });
      });
      return;
    }
    if (!lineCtx) lineCtx = ctx;
    const start = text.length;
    text += s;
    marks.push(...marksFor(ctx.style, start, text.length));
  };

  const emit = (b: ImportBlock) => blocks.push(b);

  const flush = (ctx: Ctx, forced = false) => {
    const c = lineCtx ?? ctx;
    const code = c.code;
    // Białe znaki na brzegach linii (w kodzie zostawiamy wcięcie na początku)
    const lead = code ? 0 : text.length - text.trimStart().length;
    const body = code ? text.trimEnd() : text.trim();
    const empty = body.length === 0;
    if (empty && !forced && todo === null) {
      text = '';
      marks = [];
      lineCtx = null;
      return;
    }
    const lineMarks = normalizeMarks(
      marks
        .map((m) => ({ ...m, start: Math.max(0, m.start - lead), end: Math.min(body.length, m.end - lead) }))
        .filter((m) => m.end > m.start),
    );
    let type: BlockType = 'paragraph';
    let level: number | null = null;
    let indent = 0;
    let checked = false;
    if (todo !== null) {
      type = 'checkbox';
      checked = todo;
      indent = c.item ? c.item.indent : 0;
    } else if (code) type = 'code';
    else if (c.heading) {
      type = 'heading';
      level = c.heading;
    } else if (c.item) {
      type = c.item.kind;
      indent = c.item.indent;
      checked = c.item.checked;
    } else if (c.quote) type = 'quote';
    emit({ type, text: body, marks: type === 'code' ? lineMarks.filter((m) => m.type !== 'font') : lineMarks, level, indent, checked });
    text = '';
    marks = [];
    todo = null;
    lineCtx = null;
  };

  const blockBreak = (ctx: Ctx) => {
    if (ctx.inline) {
      if (text && !text.endsWith(' ')) append(' ', { ...ctx, pre: true });
    } else flush(ctx);
  };

  const walk = (node: MarkupNode, ctx: Ctx) => {
    if (typeof node === 'string') {
      append(node, ctx);
      return;
    }
    const el = node;
    const name = el.name;
    if (SKIP.has(name)) return;
    const css = parseCss(el.attrs.style);
    const style = styleFor(el, ctx.style, ctx.code);
    const inner: Ctx = { ...ctx, style };
    const kids = (c: Ctx) => el.children.forEach((k) => walk(k, c));

    switch (name) {
      case 'br':
        if (ctx.inline) blockBreak(ctx);
        else flush(ctx, true);
        return;
      case 'hr':
        if (ctx.inline) return;
        flush(ctx);
        emit({ type: 'divider', text: '', marks: [], level: null, indent: 0, checked: false });
        return;
      case 'en-media': {
        const hash = el.attrs.hash?.toLowerCase();
        if (!hash || ctx.inline) return;
        flush(ctx);
        const image = (el.attrs.type ?? '').startsWith('image/');
        emit({ type: image ? 'image' : 'file', text: '', marks: [], level: null, indent: 0, checked: false, media: hash });
        return;
      }
      case 'en-todo':
        if (text.trim() && !ctx.inline) flush(ctx);
        if (ctx.inline) append(isTrue(el.attrs.checked) ? '☑ ' : '☐ ', ctx);
        else {
          todo = isTrue(el.attrs.checked);
          if (!lineCtx) lineCtx = ctx;
        }
        return;
      case 'en-crypt':
        stats.encrypted++;
        blockBreak(ctx);
        append('🔒 Zaszyfrowany fragment z Evernote — nie da się go zaimportować', { ...ctx, style: { italic: true } });
        blockBreak(ctx);
        return;
      case 'img': {
        const alt = el.attrs.alt?.trim();
        if (alt) append(alt, inner);
        return;
      }
      case 'table':
        stats.tables++;
        blockBreak(ctx);
        tableRows(el).forEach((row) => {
          row.forEach((cell, i) => {
            if (i > 0) {
              const kept = text.trimEnd().length;
              text = text.slice(0, kept);
              marks = marks.map((m) => ({ ...m, end: Math.min(m.end, kept) })).filter((m) => m.end > m.start);
              append(' | ', { ...ctx, pre: true, style: {} });
            }
            const cellStyle = styleFor(cell, style, ctx.code);
            cell.children.forEach((k) => walk(k, { ...inner, inline: true, style: cell.name === 'th' ? { ...cellStyle, bold: true } : cellStyle }));
          });
          blockBreak(ctx);
        });
        return;
      case 'ul':
      case 'ol': {
        if (ctx.inline) return kids(inner);
        flush(ctx);
        const kind = isTrue(css['--en-todo']) ? 'checkbox' : name === 'ol' ? 'numbered' : 'bullet';
        kids({ ...inner, list: kind, depth: ctx.depth + 1, item: null });
        flush(ctx);
        return;
      }
      case 'li': {
        if (ctx.inline) return kids(inner);
        flush(ctx);
        const kind = ctx.list ?? 'bullet';
        kids({
          ...inner,
          item: { kind, indent: Math.min(MAX_INDENT, Math.max(0, ctx.depth - 1)), checked: isTrue(css['--en-checked']) },
        });
        flush({ ...inner, item: { kind, indent: Math.min(MAX_INDENT, Math.max(0, ctx.depth - 1)), checked: false } });
        return;
      }
      case 'h1': case 'h2': case 'h3': case 'h4': case 'h5': case 'h6':
        blockBreak(ctx);
        kids({ ...inner, heading: Math.min(3, +name[1]), style: { ...style, size: undefined } });
        blockBreak(ctx);
        return;
      case 'blockquote':
        blockBreak(ctx);
        kids({ ...inner, quote: true });
        blockBreak(ctx);
        return;
      case 'pre':
        blockBreak(ctx);
        kids({ ...inner, pre: true, code: !ctx.inline, style: { ...style, code: false, font: undefined } });
        blockBreak(ctx);
        return;
    }

    if (isTrue(css['-en-codeblock']) || isTrue(css['--en-codeblock'])) {
      blockBreak(ctx);
      kids({ ...inner, code: !ctx.inline, style: { ...style, code: false, font: undefined } });
      blockBreak(ctx);
      return;
    }
    if (BLOCK.has(name)) {
      blockBreak(ctx);
      kids(inner);
      blockBreak(ctx);
      return;
    }
    kids(inner); // element w tekście (span, a, b, font…)
  };

  const root = parseMarkup(enml);
  const start: Ctx = {
    style: {}, pre: false, code: false, heading: null, quote: false, list: null, depth: 0, item: null, inline: false,
  };
  walk(root, start);
  flush(start);

  // Puste linie na początku i końcu notatki są zbędne
  const blank = (b: ImportBlock) => b.type === 'paragraph' && b.text === '';
  while (blocks.length > 0 && blank(blocks[0])) blocks.shift();
  while (blocks.length > 0 && blank(blocks[blocks.length - 1])) blocks.pop();
  return { blocks, stats };
}

/** Wiersze tabeli (także w thead/tbody/tfoot i zagnieżdżonych pojemnikach) jako listy komórek. */
function tableRows(table: MarkupElement): MarkupElement[][] {
  const rows: MarkupElement[][] = [];
  const visit = (el: MarkupElement) => {
    for (const c of el.children) {
      if (typeof c === 'string') continue;
      if (c.name === 'tr') rows.push(c.children.filter((x): x is MarkupElement => typeof x !== 'string' && (x.name === 'td' || x.name === 'th')));
      else if (c.name !== 'table') visit(c);
    }
  };
  visit(table);
  return rows;
}
