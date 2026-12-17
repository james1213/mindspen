/*
 * Wyrozumiały parser XML/XHTML do importu z Evernote. Nie wymaga przeglądarki (DOMParser),
 * więc działa też w testach. Nie zgłasza błędów: niezamknięte znaczniki domyka sam,
 * nieznane encje zostawia jako tekst.
 */

export interface MarkupElement {
  name: string;
  attrs: Record<string, string>;
  children: MarkupNode[];
}
export type MarkupNode = MarkupElement | string;

/** Znaczniki bez zawartości (w ENML zwykle i tak zapisane jako `<br/>`). */
const VOID = new Set(['br', 'hr', 'img', 'en-media', 'en-todo', 'col', 'input', 'meta', 'link', 'wbr', 'area', 'source']);

const ENTITIES: Record<string, string> = {
  amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: '\u00a0', ensp: ' ', emsp: ' ', thinsp: ' ',
  ndash: '–', mdash: '—', hellip: '…', laquo: '«', raquo: '»', lsquo: '‘', rsquo: '’', sbquo: '‚',
  ldquo: '“', rdquo: '”', bdquo: '„', bull: '•', middot: '·', copy: '©', reg: '®', trade: '™', deg: '°',
  euro: '€', pound: '£', yen: '¥', cent: '¢', sect: '§', para: '¶', times: '×', divide: '÷', plusmn: '±',
  frac12: '½', frac14: '¼', frac34: '¾', sup2: '²', sup3: '³', micro: 'µ', larr: '←', rarr: '→', uarr: '↑',
  darr: '↓', harr: '↔', check: '✓', iexcl: '¡', iquest: '¿', shy: '',
  aacute: 'á', Aacute: 'Á', eacute: 'é', Eacute: 'É', iacute: 'í', Iacute: 'Í', oacute: 'ó', Oacute: 'Ó',
  uacute: 'ú', Uacute: 'Ú', agrave: 'à', egrave: 'è', ograve: 'ò', acirc: 'â', ecirc: 'ê', ocirc: 'ô',
  auml: 'ä', Auml: 'Ä', ouml: 'ö', Ouml: 'Ö', uuml: 'ü', Uuml: 'Ü', szlig: 'ß', ccedil: 'ç', ntilde: 'ñ',
  aring: 'å', oslash: 'ø', aelig: 'æ',
};

/** Zamienia encje (`&amp;`, `&#261;`, `&#x105;`) na znaki. */
export function decodeEntities(s: string): string {
  if (!s.includes('&')) return s;
  return s.replace(/&(#x[0-9a-f]+|#\d+|[a-z][a-z0-9]*);/gi, (all, e: string) => {
    if (e[0] === '#') {
      const code = e[1] === 'x' || e[1] === 'X' ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
      return code > 0 && code <= 0x10ffff ? String.fromCodePoint(code) : all;
    }
    return ENTITIES[e] ?? ENTITIES[e.toLowerCase()] ?? all;
  });
}

function parseAttrs(src: string): Record<string, string> {
  const attrs: Record<string, string> = {};
  const re = /([^\s=/]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+)))?/g;
  let m: RegExpExecArray | null;
  while ((m = re.exec(src))) attrs[m[1].toLowerCase()] = decodeEntities(m[2] ?? m[3] ?? m[4] ?? '');
  return attrs;
}

/** Drzewo dokumentu. Korzeń ma nazwę `#root`. */
export function parseMarkup(src: string): MarkupElement {
  const root: MarkupElement = { name: '#root', attrs: {}, children: [] };
  const stack: MarkupElement[] = [root];
  const top = () => stack[stack.length - 1];
  const text = (s: string) => {
    if (s) top().children.push(s);
  };
  let i = 0;
  while (i < src.length) {
    const lt = src.indexOf('<', i);
    if (lt < 0) {
      text(decodeEntities(src.slice(i)));
      break;
    }
    if (lt > i) text(decodeEntities(src.slice(i, lt)));
    if (src.startsWith('<![CDATA[', lt)) {
      const end = src.indexOf(']]>', lt);
      text(src.slice(lt + 9, end < 0 ? src.length : end));
      i = end < 0 ? src.length : end + 3;
    } else if (src.startsWith('<!--', lt)) {
      const end = src.indexOf('-->', lt);
      i = end < 0 ? src.length : end + 3;
    } else if (src[lt + 1] === '!' || src[lt + 1] === '?') {
      // <!DOCTYPE …> (może zawierać [ … ]) i <?xml … ?>
      let end = src.indexOf('>', lt);
      const bracket = src.indexOf('[', lt);
      if (bracket >= 0 && end >= 0 && bracket < end) end = src.indexOf('>', src.indexOf(']', bracket));
      i = end < 0 ? src.length : end + 1;
    } else if (src[lt + 1] === '/') {
      const end = src.indexOf('>', lt);
      const name = src.slice(lt + 2, end < 0 ? src.length : end).trim().toLowerCase();
      // Zamykamy do pasującego znacznika; zamknięcie bez otwarcia ignorujemy
      const at = stack.map((e) => e.name).lastIndexOf(name);
      if (at > 0) stack.length = at;
      i = end < 0 ? src.length : end + 1;
    } else {
      // Znacznik otwierający; '>' w cudzysłowie atrybutu nie kończy znacznika
      let j = lt + 1;
      let quote = '';
      while (j < src.length) {
        const ch = src[j];
        if (quote) {
          if (ch === quote) quote = '';
        } else if (ch === '"' || ch === "'") quote = ch;
        else if (ch === '>') break;
        j++;
      }
      const body = src.slice(lt + 1, j);
      const nameMatch = /^[^\s/>]+/.exec(body);
      if (!nameMatch) {
        text('<');
        i = lt + 1;
        continue;
      }
      const name = nameMatch[0].toLowerCase();
      const selfClosing = body.endsWith('/') || VOID.has(name);
      const el: MarkupElement = { name, attrs: parseAttrs(body.slice(name.length).replace(/\/$/, '')), children: [] };
      top().children.push(el);
      if (!selfClosing) stack.push(el);
      i = j + 1;
    }
  }
  return root;
}

/** Cały tekst elementu (bez znaczników). */
export function textContent(node: MarkupNode): string {
  return typeof node === 'string' ? node : node.children.map(textContent).join('');
}

/** Pierwsze dziecko o nazwie. */
export function child(el: MarkupElement, name: string): MarkupElement | undefined {
  return el.children.find((c): c is MarkupElement => typeof c !== 'string' && c.name === name);
}

/** Wszystkie dzieci o nazwie. */
export function children(el: MarkupElement, name: string): MarkupElement[] {
  return el.children.filter((c): c is MarkupElement => typeof c !== 'string' && c.name === name);
}
