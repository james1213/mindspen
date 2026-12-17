import { md5, toHex } from '../core/md5';
import { child, children, parseMarkup, textContent } from './markup';

/*
 * Plik eksportu Evernote (.enex): <en-export> z listą <note>. Treść notatki to ENML (XHTML w CDATA),
 * załączniki są w <resource> zakodowane base64, a ENML wskazuje je skrótem MD5 bajtów (<en-media hash>).
 */

export interface EnexResource {
  data: Uint8Array;
  mime: string;
  fileName: string | null;
  /** MD5 bajtów (hex) — tak wskazuje go <en-media hash="…">. */
  hash: string;
}

export interface EnexNote {
  title: string;
  created: string | null;
  updated: string | null;
  tags: string[];
  /** ENML (XHTML z elementami en-note, en-media, en-todo, en-crypt). */
  content: string;
  resources: EnexResource[];
  sourceUrl: string | null;
}

/** Data Evernote `20231231T235959Z` → ISO 8601; null, gdy niepoprawna. */
export function enexDate(s: string | undefined): string | null {
  const m = /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z$/.exec(s?.trim() ?? '');
  if (!m) return null;
  const d = new Date(Date.UTC(+m[1], +m[2] - 1, +m[3], +m[4], +m[5], +m[6]));
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

export function base64ToBytes(b64: string): Uint8Array {
  const bin = atob(b64.replace(/[^A-Za-z0-9+/=]/g, ''));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

/** Czy tekst wygląda na eksport Evernote. */
export function isEnex(text: string): boolean {
  return /<en-export[\s>]/.test(text.slice(0, 4096));
}

/** Notatki z pliku po kolei (plik dzielimy na <note>, żeby nie budować drzewa całego, często dużego pliku). */
export function* enexNotes(text: string): Generator<EnexNote> {
  let i = 0;
  for (;;) {
    const start = text.indexOf('<note>', i);
    if (start < 0) return;
    const endTag = text.indexOf('</note>', start);
    const end = endTag < 0 ? text.length : endTag + 7;
    i = end;
    const note = child(parseMarkup(text.slice(start, end)), 'note');
    if (!note) continue;
    const field = (name: string) => {
      const el = child(note, name);
      return el ? textContent(el).trim() : undefined;
    };
    const attrs = child(note, 'note-attributes');
    const resources: EnexResource[] = [];
    for (const r of children(note, 'resource')) {
      const dataEl = child(r, 'data');
      if (!dataEl) continue;
      let data: Uint8Array;
      try {
        data = base64ToBytes(textContent(dataEl));
      } catch {
        continue; // uszkodzony base64 — pomijamy ten plik
      }
      const ra = child(r, 'resource-attributes');
      const fileName = ra && child(ra, 'file-name') ? textContent(child(ra, 'file-name')!).trim() : '';
      resources.push({
        data,
        mime: (child(r, 'mime') ? textContent(child(r, 'mime')!).trim() : '') || 'application/octet-stream',
        fileName: fileName || null,
        hash: toHex(md5(data)),
      });
    }
    yield {
      title: field('title') ?? '',
      created: enexDate(field('created')),
      updated: enexDate(field('updated')),
      tags: children(note, 'tag').map((t) => textContent(t).trim()).filter((t) => t.length > 0),
      content: field('content') ?? '',
      resources,
      sourceUrl: (attrs && child(attrs, 'source-url') ? textContent(child(attrs, 'source-url')!).trim() : '') || null,
    };
  }
}
