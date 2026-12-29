import { normalizeMarks } from '../core/marks';
import type { BlockRecord, Mark } from '../data/records';

/*
 * Notatka Mind's Pen → element <note> pliku .enex (odwrotność import/enex.ts i import/enml.ts).
 * Kolejność elementów i dozwolone znaczniki: http://xml.evernote.com/pub/evernote-export4.dtd i enml2.dtd.
 * Zapis list zadań, kodu i zakreśleń (style `--en-…`) jak w Evernote 10.
 */

export type ExportBlock = Pick<BlockRecord, 'type' | 'text' | 'marks' | 'level' | 'indent' | 'checked' | 'attachmentId'>;

/** Plik wstawiony w treść; `missing` — nie udało się go zdobyć (w treści zostaje informacja). */
export type ExportMedia = { hash: string; mime: string } | { missing: string };

export interface ExportResource {
  /** Bajty w base64, w kawałkach (duży plik nie powinien być jednym napisem). */
  data: string[];
  mime: string;
  fileName: string;
  width: number | null;
  height: number | null;
}

export interface ExportNote {
  title: string;
  created: string;
  updated: string;
  tags: string[];
  /** Wynik `blocksToEnml`. */
  enml: string;
  resources: ExportResource[];
}

const DOCTYPE = '<!DOCTYPE en-export SYSTEM "http://xml.evernote.com/pub/evernote-export4.dtd">';
const NOTE_DOCTYPE = '<!DOCTYPE en-note SYSTEM "http://xml.evernote.com/pub/enml2.dtd">';

/** Tekst w XML: bez znaków, których XML nie dopuszcza (sterujące, połówki par UTF-16). */
export function escapeXml(s: string): string {
  return s
    .replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]/g, '')
    .replace(/[\ud800-\udbff](?![\udc00-\udfff])|(?<![\ud800-\udbff])[\udc00-\udfff]/g, '\ufffd')
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
}

/** ISO 8601 → `20231231T235959Z`. */
export const toEnexDate = (iso: string) => new Date(iso).toISOString().replace(/[-:]|\.\d+/g, '');

/** Bajty → base64 w kawałkach (każdy to pełne trójki bajtów, więc można je po prostu skleić). */
export function toBase64(bytes: Uint8Array): string[] {
  const out: string[] = [];
  const step = 3 * 8192;
  for (let i = 0; i < bytes.length; i += step) out.push(btoa(String.fromCharCode(...bytes.subarray(i, i + step))));
  return out;
}

// ------------------------------------------------------------------ tekst z formatowaniem

const COLORS: Record<string, string> = {
  red: '#c62828', orange: '#d35400', yellow: '#c9a100', green: '#2e7d32', blue: '#1565c0', purple: '#7b1fa2', gray: '#757575',
};
const FONTS: Record<string, string> = { serif: 'Georgia, serif', mono: 'Courier New, monospace', hand: 'Comic Sans MS, cursive' };
const SIZES: Record<string, string> = { small: '12px', large: '20px', huge: '28px' };

/** Tekst bez formatowania; spacje, które HTML by zwinął (na brzegach i podwójne), jako twarde. */
function plain(text: string, first: boolean, last: boolean): string {
  let s = text.replace(/\t/g, '    ').replace(/ {2,}/g, (m) => '\u00a0'.repeat(m.length - 1) + ' ');
  if (first) s = s.replace(/^ +/, (m) => '\u00a0'.repeat(m.length));
  if (last) s = s.replace(/ +$/, (m) => '\u00a0'.repeat(m.length));
  return escapeXml(s).replace(/\n/g, '<br/>');
}

function styled(html: string, marks: Mark[]): string {
  const has = (t: Mark['type']) => marks.some((m) => m.type === t);
  const value = (t: Mark['type']) => marks.find((m) => m.type === t)?.value ?? '';
  let s = html;
  if (has('code')) s = `<code>${s}</code>`;
  if (has('strike')) s = `<s>${s}</s>`;
  if (has('underline')) s = `<u>${s}</u>`;
  if (has('italic')) s = `<i>${s}</i>`;
  if (has('bold')) s = `<b>${s}</b>`;
  const css = [
    COLORS[value('color')] && `color:${COLORS[value('color')]};`,
    FONTS[value('font')] && `font-family:${FONTS[value('font')]};`,
    SIZES[value('size')] && `font-size:${SIZES[value('size')]};`,
    has('highlight') && '--en-highlight:yellow;background-color:#ffef9e;',
  ].filter(Boolean).join('');
  return css ? `<span style="${css}">${s}</span>` : s;
}

/** Linia tekstu z formatowaniem; pusta — `<br/>` (tak Evernote zapisuje pustą linię). */
export function inlineEnml(text: string, marks: Mark[]): string {
  if (text === '') return '<br/>';
  const all = normalizeMarks(marks.map((m) => ({ ...m, start: Math.max(0, m.start), end: Math.min(text.length, m.end) })));
  const cuts = [...new Set([0, text.length, ...all.flatMap((m) => [m.start, m.end])])].sort((a, b) => a - b);
  let out = '';
  let href: string | undefined;
  for (let i = 0; i + 1 < cuts.length; i++) {
    const [start, end] = [cuts[i], cuts[i + 1]];
    const here = all.filter((m) => m.start <= start && m.end >= end);
    const link = here.find((m) => m.type === 'link')?.href;
    if (link !== href) {
      if (href !== undefined) out += '</a>';
      if (link !== undefined) out += `<a href="${escapeXml(link)}">`;
      href = link;
    }
    out += styled(plain(text.slice(start, end), start === 0, end === text.length), here);
  }
  return href === undefined ? out : `${out}</a>`;
}

// ------------------------------------------------------------------ linie notatki

type ListKind = 'bullet' | 'numbered' | 'checkbox';
const isList = (t: ExportBlock['type']): t is ListKind => t === 'bullet' || t === 'numbered' || t === 'checkbox';
const openList = (kind: ListKind) => (kind === 'numbered' ? '<ol>' : kind === 'checkbox' ? '<ul style="--en-todo:true;">' : '<ul>');
const closeList = (kind: ListKind) => (kind === 'numbered' ? '</li></ol>' : '</li></ul>');

/** Treść notatki jako dokument ENML. */
export function blocksToEnml(blocks: ExportBlock[], media: (attachmentId: string | null) => ExportMedia): string {
  let out = '';
  /** Otwarte listy od zewnętrznej; w każdej otwarty jest też <li>. */
  const lists: ListKind[] = [];
  const closeLists = (depth: number) => {
    while (lists.length > depth) out += closeList(lists.pop()!);
  };

  for (let i = 0; i < blocks.length; i++) {
    const b = blocks[i];
    const html = () => inlineEnml(b.text, b.marks);
    if (isList(b.type)) {
      const depth = Math.max(0, b.indent) + 1;
      closeLists(depth);
      const li = b.type === 'checkbox' ? `<li style="--en-checked:${b.checked};">` : '<li>';
      if (lists.length === depth && lists[depth - 1] === b.type) out += `</li>${li}`;
      else {
        closeLists(depth - 1);
        // Wcięcie głębsze o więcej niż jeden poziom: pośrednie pozycje bez treści i bez znacznika
        while (lists.length < depth - 1) {
          lists.push('bullet');
          out += '<ul><li style="list-style:none;">';
        }
        lists.push(b.type);
        out += openList(b.type) + li;
      }
      out += `<div>${html()}</div>`;
      continue;
    }
    closeLists(0);
    switch (b.type) {
      case 'heading': {
        const tag = `h${Math.min(3, Math.max(1, b.level ?? 1))}`;
        out += `<${tag}>${html()}</${tag}>`;
        break;
      }
      case 'quote':
      case 'code': {
        // Kolejne linie to jeden cytat albo blok kodu
        if (blocks[i - 1]?.type !== b.type) {
          out += b.type === 'quote' ? '<blockquote>'
            : '<div style="--en-codeblock:true;box-sizing:border-box;padding:8px;font-family:Monaco,Menlo,Consolas,monospace;">';
        }
        out += b.type === 'quote' ? `<div>${html()}</div>`
          : b.text.split('\n').map((l) => `<div>${inlineEnml(l, [])}</div>`).join('');
        if (blocks[i + 1]?.type !== b.type) out += b.type === 'quote' ? '</blockquote>' : '</div>';
        break;
      }
      case 'divider':
        out += '<hr/>';
        break;
      case 'image':
      case 'file': {
        const m = media(b.attachmentId);
        out += 'missing' in m ? `<div><i>[Brak pliku: ${escapeXml(m.missing)}]</i></div>`
          : `<div><en-media type="${escapeXml(m.mime)}" hash="${m.hash}"/></div>`;
        if (b.text) out += `<div>${html()}</div>`; // podpis
        break;
      }
      default:
        out += `<div>${html()}</div>`;
    }
  }
  closeLists(0);
  return `<?xml version="1.0" encoding="UTF-8" standalone="no"?>${NOTE_DOCTYPE}<en-note>${out}</en-note>`;
}

// ------------------------------------------------------------------ plik

/** Tytuł i tag: jedna linia, bez spacji na brzegach, do `max` znaków. */
const oneLine = (s: string, max: number) => s.replace(/[\s\x00-\x1f\x7f-\x9f\u2028\u2029]+/g, ' ').trim().slice(0, max).trim();

export function enexHeader(version: string, now = new Date()): string {
  return `<?xml version="1.0" encoding="UTF-8"?>\n${DOCTYPE}\n` +
    `<en-export export-date="${toEnexDate(now.toISOString())}" application="Mind's Pen" version="${escapeXml(version)}">\n`;
}
export const ENEX_FOOTER = '</en-export>\n';

/** Element <note> w kawałkach do złożenia pliku. */
export function noteToEnex(note: ExportNote): string[] {
  const tags = [...new Set(note.tags.map((t) => oneLine(t.replace(/,/g, ' '), 100)).filter(Boolean))];
  const out = [
    `<note><title>${escapeXml(oneLine(note.title, 255) || 'Bez tytułu')}</title>`,
    // W ENML nie ma „]]>”: znak > jest zawsze zapisany jako &gt;
    `<content><![CDATA[${note.enml}]]></content>`,
    `<created>${toEnexDate(note.created)}</created><updated>${toEnexDate(note.updated)}</updated>`,
    ...tags.map((t) => `<tag>${escapeXml(t)}</tag>`),
  ];
  for (const r of note.resources) {
    out.push('<resource><data encoding="base64">', ...r.data, `</data><mime>${escapeXml(r.mime)}</mime>`);
    if (r.width && r.height) out.push(`<width>${Math.round(r.width)}</width><height>${Math.round(r.height)}</height>`);
    out.push(`<resource-attributes><file-name>${escapeXml(oneLine(r.fileName, 255))}</file-name></resource-attributes></resource>`);
  }
  out.push('</note>\n');
  return out;
}
