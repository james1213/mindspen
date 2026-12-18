import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { nameUuid, noteTagId } from '../core/ids';
import { md5, toHex } from '../core/md5';
import { AppDb } from '../data/db';
import { LocalStore } from '../data/localStore';
import { NotesRepo } from '../data/notesRepo';
import { enexDate, enexNotes, isEnex } from './enex';
import { enmlToBlocks, mapColor, mapSize } from './enml';
import { importEnexFiles, notebookNameFor } from './evernoteImport';

const ids = JSON.parse(readFileSync(new URL('../../../api/fixtures/derived-ids.json', import.meta.url), 'utf8'));

const note = (body: string) => `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE en-note SYSTEM "http://xml.evernote.com/pub/enml2.dtd"><en-note>${body}</en-note>`;
const lines = (body: string) => enmlToBlocks(note(body)).blocks;
const texts = (body: string) => lines(body).map((b) => b.text);

describe('MD5 i UUIDv3 — wspólne wektory z api/fixtures (te same co serwer i Android)', () => {
  it('MD5 znanych tekstów', () => {
    const enc = (s: string) => new TextEncoder().encode(s);
    expect(toHex(md5(enc('')))).toBe('d41d8cd98f00b204e9800998ecf8427e');
    expect(toHex(md5(enc('The quick brown fox jumps over the lazy dog')))).toBe('9e107d9d372bb6826bd81d3542a419d6');
    expect(toHex(md5(enc('a'.repeat(1000))))).toBe('cabe45dcc9ae5b66ba86600cca6b8ba8');
  });

  it.each(ids.nameUuid as { name: string; expected: string }[])('nameUuid($name)', ({ name, expected }) => {
    expect(nameUuid(name)).toBe(expected);
  });

  it.each(ids.noteTag as { noteId: string; tagId: string; expected: string }[])('noteTag', ({ noteId, tagId, expected }) => {
    expect(noteTagId(noteId, tagId)).toBe(expected);
  });
});

describe('ENML → linie notatki', () => {
  it('akapity, puste linie i białe znaki jak w przeglądarce', () => {
    expect(texts('<div>Pierwsza   linia</div><div><br/></div><div>\n  Druga&nbsp;linia </div>'))
      .toEqual(['Pierwsza linia', '', 'Druga linia']);
    expect(texts('Tekst<br/>po br<div>a<br/></div><div>b</div>')).toEqual(['Tekst', 'po br', 'a', 'b']);
    expect(texts('<div><br/></div><div>x</div><div><br/></div>')).toEqual(['x']);
  });

  it('encje i polskie znaki', () => {
    expect(texts('<p>Za&#380;&oacute;&#x142;&#263; &amp; &quot;g&#281;&#347;l&#261;&quot; &mdash; ok</p>'))
      .toEqual(['Zażółć & "gęślą" — ok']);
    expect(texts('<p>&#380;&#243;&#322;w &amp; &lt;tag&gt;</p>')).toEqual(['żółw & <tag>']);
  });

  it('pogrubienie, kursywa, podkreślenie, przekreślenie, link', () => {
    const [b] = lines('<div>a <b>bold</b> <i>it</i> <u>u</u> <s>s</s> <a href="https://x.pl">link</a> <a href="evernote:///view/1">wew</a></div>');
    expect(b.text).toBe('a bold it u s link wew');
    expect(b.marks).toEqual([
      { type: 'bold', start: 2, end: 6 },
      { type: 'italic', start: 7, end: 9 },
      { type: 'underline', start: 10, end: 11 },
      { type: 'strike', start: 12, end: 13 },
      { type: 'link', start: 14, end: 18, href: 'https://x.pl' },
    ]);
  });

  it('style CSS: kolor, zakreślenie, czcionka, rozmiar, waga', () => {
    const [b] = lines(
      '<div><span style="color: rgb(227, 0, 0);">red</span> <span style="background-color: rgb(255, 250, 165);">hl</span> ' +
      '<span style="font-family: \'Courier New\';">mono</span> <span style="font-size: 24pt;">big</span> ' +
      '<span style="font-weight: bold; color:#000000">b</span> <font color="#0000ff" size="1">blue</font></div>',
    );
    expect(b.text).toBe('red hl mono big b blue');
    expect(b.marks).toEqual([
      { type: 'color', start: 0, end: 3, value: 'red' },
      { type: 'highlight', start: 4, end: 6 },
      { type: 'font', start: 7, end: 11, value: 'mono' },
      { type: 'size', start: 12, end: 15, value: 'huge' },
      { type: 'bold', start: 16, end: 17 },
      { type: 'color', start: 18, end: 22, value: 'blue' },
      { type: 'size', start: 18, end: 22, value: 'small' },
    ]);
  });

  it('mapowanie kolorów i rozmiarów', () => {
    expect(mapColor('#000')).toBeUndefined();
    expect(mapColor('rgb(51, 51, 51)')).toBeUndefined();
    expect(mapColor('#ffffff')).toBeUndefined();
    expect(mapColor('#888888')).toBe('gray');
    expect(mapColor('#ff8c00')).toBe('orange');
    expect(mapColor('rgb(24, 168, 65)')).toBe('green');
    expect(mapColor('#7030a0')).toBe('purple');
    expect(mapColor('#ffd700')).toBe('yellow');
    expect(mapSize('16px')).toBeUndefined();
    expect(mapSize('10px')).toBe('small');
    expect(mapSize('14pt')).toBe('large');
    expect(mapSize('x-large')).toBe('huge');
  });

  it('listy zadań: stary zapis (en-todo) i Evernote 10 (--en-todo)', () => {
    const old = lines('<div><en-todo checked="true"/>Mleko</div><div><en-todo checked="false"/>Chleb</div><div><en-todo/></div>');
    expect(old.map((b) => [b.type, b.text, b.checked])).toEqual([
      ['checkbox', 'Mleko', true], ['checkbox', 'Chleb', false], ['checkbox', '', false],
    ]);
    const v10 = lines('<ul style="--en-todo:true;"><li style="--en-checked:true;"><div>Zrobione</div></li><li style="--en-checked:false;"><div>Do zrobienia</div></li></ul>');
    expect(v10.map((b) => [b.type, b.text, b.checked])).toEqual([['checkbox', 'Zrobione', true], ['checkbox', 'Do zrobienia', false]]);
  });

  it('listy wypunktowane i numerowane z wcięciami', () => {
    const b = lines('<ul><li>Jeden</li><li><div>Dwa</div><ul><li>Dwa a</li><li>Dwa b<ol><li>głęboko</li></ol></li></ul></li></ul><ol><li>Pierwszy</li></ol><div>po liście</div>');
    expect(b.map((x) => [x.type, x.text, x.indent])).toEqual([
      ['bullet', 'Jeden', 0], ['bullet', 'Dwa', 0], ['bullet', 'Dwa a', 1], ['bullet', 'Dwa b', 1],
      ['numbered', 'głęboko', 2], ['numbered', 'Pierwszy', 0], ['paragraph', 'po liście', 0],
    ]);
  });

  it('nagłówki, cytat, linia pozioma', () => {
    const b = lines('<h1>Tytuł</h1><h2>Pod</h2><h4>Mały</h4><blockquote><div>Cytat</div></blockquote><hr/><div>Koniec</div>');
    expect(b.map((x) => [x.type, x.text, x.level])).toEqual([
      ['heading', 'Tytuł', 1], ['heading', 'Pod', 2], ['heading', 'Mały', 3], ['quote', 'Cytat', null],
      ['divider', '', null], ['paragraph', 'Koniec', null],
    ]);
  });

  it('blok kodu Evernote i <pre> zachowują wcięcia', () => {
    const b = lines(
      '<div style="box-sizing: border-box; font-family: Monaco, monospace; -en-codeblock: true;">' +
      '<div>if (x) {</div><div>&nbsp;&nbsp;go();</div><div><br/></div><div>}</div></div>' +
      '<pre>a\n  b\n</pre>',
    );
    expect(b.map((x) => [x.type, x.text])).toEqual([
      ['code', 'if (x) {'], ['code', '  go();'], ['code', ''], ['code', '}'], ['code', 'a'], ['code', '  b'],
    ]);
    expect(b.every((x) => x.marks.length === 0)).toBe(true);
  });

  it('tabela → wiersze tekstu', () => {
    const r = enmlToBlocks(note('<table><tbody><tr><th>Imię</th><th>Wiek</th></tr><tr><td><div>Ala</div></td><td>7</td></tr></tbody></table>'));
    expect(r.blocks.map((b) => b.text)).toEqual(['Imię | Wiek', 'Ala | 7']);
    expect(r.blocks[0].marks).toEqual([{ type: 'bold', start: 0, end: 4 }, { type: 'bold', start: 7, end: 11 }]);
    expect(r.stats.tables).toBe(1);
  });

  it('załączniki i zaszyfrowane fragmenty', () => {
    const r = enmlToBlocks(note('<div>Przed<en-media hash="ABC" type="image/png"/>po</div><en-media hash="def" type="application/pdf"/><en-crypt cipher="AES">xx</en-crypt>'));
    expect(r.blocks.map((b) => [b.type, b.text, b.media])).toEqual([
      ['paragraph', 'Przed', undefined], ['image', '', 'abc'], ['paragraph', 'po', undefined], ['file', '', 'def'],
      ['paragraph', '🔒 Zaszyfrowany fragment z Evernote — nie da się go zaimportować', undefined],
    ]);
    expect(r.stats.encrypted).toBe(1);
  });
});

const png = Uint8Array.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 4]);
const b64 = Buffer.from(png).toString('base64');
const hash = toHex(md5(png));

const ENEX = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE en-export SYSTEM "http://xml.evernote.com/pub/evernote-export4.dtd">
<en-export export-date="20240101T120000Z" application="Evernote" version="10.0">
  <note>
    <title>Zakupy &amp; spis</title>
    <created>20230105T081500Z</created>
    <updated>20230210T190000Z</updated>
    <tag>dom</tag>
    <tag>Lista</tag>
    <note-attributes><source-url>https://example.com/przepis</source-url></note-attributes>
    <content><![CDATA[${note('<div><en-todo checked="true"/>Mleko</div><div>Zdjęcie:</div><en-media hash="' + hash + '" type="image/png"/>')}]]></content>
    <resource>
      <data encoding="base64">
${b64.slice(0, 8)}
${b64.slice(8)}
      </data>
      <mime>image/png</mime>
      <resource-attributes><file-name>paragon.png</file-name></resource-attributes>
    </resource>
  </note>
  <note>
    <title>Pusta</title>
    <created>20230301T000000Z</created>
    <tag>dom</tag>
    <content><![CDATA[${note('')}]]></content>
  </note>
</en-export>`;

describe('plik .enex', () => {
  it('daty Evernote', () => {
    expect(enexDate('20230105T081500Z')).toBe('2023-01-05T08:15:00.000Z');
    expect(enexDate('zły')).toBeNull();
  });

  it('notatki, tagi, załączniki ze skrótem MD5', () => {
    expect(isEnex(ENEX)).toBe(true);
    expect(isEnex('<html></html>')).toBe(false);
    const notes = [...enexNotes(ENEX)];
    expect(notes).toHaveLength(2);
    expect(notes[0].title).toBe('Zakupy & spis');
    expect(notes[0].tags).toEqual(['dom', 'Lista']);
    expect(notes[0].created).toBe('2023-01-05T08:15:00.000Z');
    expect(notes[0].sourceUrl).toBe('https://example.com/przepis');
    expect(notes[0].resources).toHaveLength(1);
    expect(notes[0].resources[0]).toMatchObject({ mime: 'image/png', fileName: 'paragon.png', hash });
    expect(Array.from(notes[0].resources[0].data)).toEqual(Array.from(png));
    expect(notes[1].updated).toBeNull();
  });

  it('nazwa notatnika z nazwy pliku', () => {
    expect(notebookNameFor('Przepisy_babci.enex')).toBe('Przepisy babci');
    expect(notebookNameFor('.enex')).toBe('Evernote');
  });
});

describe('import do bazy', () => {
  it('tworzy notatnik, notatki z datami, linie, załącznik i tagi', async () => {
    const ME = '0190a000-0000-7000-8001-000000000001';
    const db = new AppDb(`import-${Date.now()}`);
    const repo = new NotesRepo(new LocalStore(db, () => ME), () => 'inbox', () => {}, () => ME);
    const file = new File([ENEX], 'Dom.enex');
    const progress: number[] = [];
    const r = await importEnexFiles([file], { kind: 'perFile' }, { repo, db }, (p) => progress.push(p.done));
    expect(r).toMatchObject({ notes: 2, attachments: 1, tags: 2, problems: [] });
    expect(progress.at(-1)).toBe(2);

    const [nb] = await repo.notebooks();
    expect(nb.name).toBe('Dom');
    const notes = (await db.notes.toArray()).sort((a, b) => a.createdAt.localeCompare(b.createdAt));
    expect(notes[0]).toMatchObject({ notebookId: nb.notebook.id, title: 'Zakupy & spis', createdAt: '2023-01-05T08:15:00.000Z', editedAt: '2023-02-10T19:00:00.000Z' });
    expect(notes[1].editedAt).toBe('2023-03-01T00:00:00.000Z');

    const blocks = await repo.blocks(notes[0].id);
    expect(blocks.map((b) => [b.type, b.text])).toEqual([
      ['checkbox', 'Mleko'], ['paragraph', 'Zdjęcie:'], ['file', ''], ['paragraph', 'Źródło: https://example.com/przepis'],
    ]);
    const att = await db.attachments.get(blocks[2].attachmentId!);
    expect(att).toMatchObject({ fileName: 'paragon.png', mimeType: 'image/png', size: png.length });
    expect(await db.uploads.get(att!.sha256)).toBeDefined();
    expect((await repo.blocks(notes[1].id)).map((b) => b.text)).toEqual(['']);

    // Tag „dom” użyty dwa razy — jeden rekord; powiązania z wyliczonym id
    const tags = await db.tags.toArray();
    expect(tags.map((t) => t.name).sort()).toEqual(['Lista', 'dom']);
    const links = await db.noteTags.toArray();
    expect(links).toHaveLength(3);
    for (const l of links) expect(l.id).toBe(noteTagId(l.noteId, l.tagId));
    // Wszystko czeka w kolejce do wysłania
    expect(await db.outbox.count()).toBe(1 + 2 + 5 + 1 + 2 + 3);
  });

  it('plik, który nie jest eksportem Evernote, jest zgłaszany', async () => {
    const db = new AppDb(`import-bad-${Date.now()}`);
    const repo = new NotesRepo(new LocalStore(db, () => 'me'), () => 'inbox', () => {}, () => 'me');
    const r = await importEnexFiles([new File(['<html/>'], 'strona.html')], { kind: 'perFile' }, { repo, db });
    expect(r.notes).toBe(0);
    expect(r.problems[0]).toContain('strona.html');
    expect(await db.notebooks.count()).toBe(0);
  });
});

describe('podglądy na liście (pamięć podręczna)', () => {
  it('odświeżają się po zmianie linii z serwera, bez zmiany notatki', async () => {
    const db = new AppDb(`summary-${Date.now()}`);
    const store = new LocalStore(db, () => 'me');
    const repo = new NotesRepo(store, () => 'inbox', () => {}, () => 'me');
    const id = await repo.createNote('Tytuł\nstara treść');
    expect((await repo.list(''))[0]).toMatchObject({ title: 'Tytuł', preview: 'stara treść' });
    const [, second] = await repo.blocks(id);
    // Jak pobranie z serwera: zapis rekordu bez dotykania notatki
    await store.tx(() => store.put({ ...second, text: 'nowa treść', version: 2 }));
    expect((await repo.list(''))[0].preview).toBe('nowa treść');
    await store.tx(() => store.delete('block', second.id));
    expect((await repo.list(''))[0].preview).toBe('');
  });
});
