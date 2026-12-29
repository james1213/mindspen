import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { beforeAll, describe, expect, it } from 'vitest';
import { sha256Hex } from '../core/hash';
import { AppDb } from '../data/db';
import { LocalStore } from '../data/localStore';
import { NotesRepo } from '../data/notesRepo';
import type { Mark } from '../data/records';
import { blocksToEnml, type ExportBlock, type ExportMedia } from '../export/enexWriter';
import { exportToEnex } from '../export/evernoteExport';
import { enmlToBlocks } from '../import/enml';
import { importNoteFiles } from '../import/importFiles';
import { exportToNative } from './nativeExport';

/*
 * Wspólne przypadki web i Androida (api/fixtures/transfer): obie aplikacje muszą tak samo czytać i pisać ENML
 * oraz wczytywać nawzajem swoje pliki. Drugą stronę sprawdza TransferFixturesTest.kt.
 * Po świadomej zmianie formatu: UPDATE_FIXTURES=1 npx vitest run src/native/shared.test.ts
 */
const DIR = new URL('../../../api/fixtures/transfer/', import.meta.url);
const UPDATE = process.env.UPDATE_FIXTURES === '1';
const path = (name: string) => new URL(name, DIR);
const json = (name: string) => JSON.parse(readFileSync(path(name), 'utf8'));
const save = (name: string, value: unknown) => writeFileSync(path(name), `${JSON.stringify(value, null, 1)}\n`);

const ENML = [
  '<div>Pierwsza   linia</div><div><br/></div><div>\n  Druga&nbsp;linia </div>',
  'Tekst<br/>po br<div>a<br/></div><div>b</div>',
  '<div><br/></div><div>x</div><div><br/></div>',
  '<p>Za&#380;&oacute;&#x142;&#263; &amp; &quot;g&#281;&#347;l&#261;&quot; &mdash; &nieznana; 🎄</p>',
  '<div>a <b>bold</b> <i>it</i> <u>u</u> <s>s</s> <a href="https://x.pl?a=1&amp;b=2">link</a> <a href="evernote:///view/1">wew</a></div>',
  '<div><span style="color: rgb(227, 0, 0);">red</span> <span style="background-color: rgb(255, 250, 165);">hl</span> <span style="font-family: \'Courier New\';">mono</span> <span style="font-size: 24pt;">big</span> <span style="font-weight: bold; color:#000000">b</span> <font color="#0000ff" size="1">blue</font></div>',
  '<div><span style="color:#888">s</span><span style="color:#ff8c00">o</span><span style="color:rgba(24,168,65,0.9)">g</span><span style="color:#7030a0">p</span><span style="color:gold">y</span><span style="font-size:x-large;font-family:Georgia">h</span><span style="font-size:80%;font-family:Comic Sans MS">m</span></div>',
  '<div><en-todo checked="true"/>Mleko</div><div><en-todo checked="false"/>Chleb</div><div><en-todo/></div><div>przed<en-todo/>po</div>',
  '<ul style="--en-todo:true;"><li style="--en-checked:true;"><div>Zrobione</div></li><li style="--en-checked:false;"><div>Do zrobienia</div></li></ul>',
  '<ul><li>Jeden</li><li><div>Dwa</div><ul><li>Dwa a</li><li>Dwa b<ol><li>głęboko</li></ol></li></ul></li></ul><ol><li>Pierwszy</li></ol><div>po liście</div>',
  '<h1>Tytuł</h1><h2>Pod</h2><h4>Mały</h4><blockquote><div>Cytat</div></blockquote><hr/><div>Koniec</div>',
  '<div style="box-sizing: border-box; font-family: Monaco, monospace; -en-codeblock: true;"><div>if (x) {</div><div>&nbsp;&nbsp;go();</div><div><br/></div><div>}</div></div><pre>a\n  b\n</pre>',
  '<table><tbody><tr><th>Imię</th><th>Wiek</th></tr><tr><td><div>Ala</div><div>B</div></td><td>7<en-todo checked="true"/></td></tr></tbody></table>',
  '<div>Przed<en-media hash="ABC" type="image/png"/>po</div><en-media hash="def" type="application/pdf"/><en-crypt cipher="AES">xx</en-crypt>',
  '<div>niezamknięte <b>pogrubienie<i>x</div><!-- komentarz --><script>zły()</script><div title="a>b">ok < 5</div>',
  '<div><strong>S</strong><em>E</em><del>D</del><ins>I</ins><code>c</code><mark>m</mark><small>s</small><big>b</big><span style="text-decoration: underline line-through">ul</span></div>',
];

const b = (type: ExportBlock['type'], text = '', extra: Partial<ExportBlock> = {}): ExportBlock =>
  ({ type, text, marks: [], level: null, indent: 0, checked: false, attachmentId: null, ...extra });
const m = (type: Mark['type'], start: number, end: number, extra: Partial<Mark> = {}): Mark => ({ type, start, end, ...extra });
const WRITE: ExportBlock[][] = [
  [b('heading', 'Duży', { level: 1 }), b('heading', 'Mały', { level: 3 }), b('paragraph', 'Zażółć & <b> "gęślą" ]]> 🎄\u0001'), b('paragraph'),
    b('paragraph', '  wcięte  i\tpodwójne '), b('paragraph', 'dwie\nlinie')],
  [b('bullet', 'a'), b('bullet', 'a1', { indent: 1 }), b('numbered', 'a1x', { indent: 2 }), b('bullet', 'b'), b('numbered', 'raz'), b('numbered'),
    b('checkbox', 'tak', { checked: true }), b('checkbox', 'pod', { indent: 1 }), b('checkbox', 'głęboko', { indent: 4 }), b('paragraph', 'koniec')],
  [b('quote', 'cytat 1'), b('quote'), b('divider'), b('code', 'if (x) {', { marks: [m('bold', 0, 2)] }), b('code', '    go();'), b('code'), b('quote', 'inny')],
  [b('paragraph', 'pogrubiony i kursywa z linkiem oraz kolory', {
    marks: [m('bold', 0, 20), m('italic', 11, 30), m('underline', 2, 4), m('strike', 3, 6), m('highlight', 12, 15), m('code', 40, 42),
      m('link', 13, 30, { href: 'https://example.com/?a=1&b="2"' }), m('color', 5, 9, { value: 'red' }), m('font', 5, 14, { value: 'hand' }), m('size', 7, 9, { value: 'huge' })],
  })],
  [b('image', 'podpis', { attachmentId: 'img' }), b('file', '', { attachmentId: 'brak' })],
];
const media = (id: string | null): ExportMedia => (id === 'img' ? { hash: '0'.repeat(32), mime: 'image/png' } : { missing: 'umowa <1>.pdf' });

let n = 0;
async function account(me: string) {
  const db = new AppDb(`shared-${Date.now()}-${++n}`);
  const store = new LocalStore(db, () => me);
  const inbox = '0190a000-0000-7000-8001-000000000001';
  const repo = new NotesRepo(store, () => inbox, () => {}, () => me);
  await store.put({ id: inbox, entity: 'notebook', kind: 'inbox', name: 'Skrzynka', ownerId: me, version: 1, seq: 1, createdAt: '', createdBy: me, updatedAt: '', updatedBy: me, deleted: false });
  return { db, store, repo, inbox };
}

/** Zawartość konta bez identyfikatorów — do porównania między aplikacjami. */
async function snapshot({ db, repo }: Awaited<ReturnType<typeof account>>) {
  const tags = new Map((await db.tags.toArray()).map((t) => [t.id, t.name]));
  const names = new Map((await repo.notebooks()).map((x) => [x.notebook.id, x.name]));
  const out = [];
  for (const note of await db.notes.toArray()) {
    const blocks = await repo.blocks(note.id);
    const groups = [...new Set(blocks.map((x) => x.groupId).filter((g) => g))];
    const files = new Map((await db.attachments.where('noteId').equals(note.id).toArray()).map((a) => [a.id, a]));
    out.push({
      notebook: names.get(note.notebookId), title: note.title, pinned: note.pinned,
      createdAt: Date.parse(note.createdAt), editedAt: Date.parse(note.editedAt),
      tags: (await db.noteTags.where('noteId').equals(note.id).toArray()).map((t) => tags.get(t.tagId)).sort(),
      blocks: blocks.map((x) => {
        const f = files.get(x.attachmentId ?? '');
        return {
          type: x.type, text: x.text, marks: x.marks, level: x.level, indent: x.indent, checked: x.checked, language: x.language,
          group: x.groupId ? groups.indexOf(x.groupId) : null, conflictOf: x.conflictOf ? blocks.findIndex((y) => y.id === x.conflictOf) : null,
          file: f ? { sha256: f.sha256, mimeType: f.mimeType, fileName: f.fileName, size: f.size, width: f.width, height: f.height, thumbnail: f.thumbnailSha256 } : null,
        };
      }),
    });
  }
  return { notebooks: [...names.values()], notes: out.sort((x, y) => x.createdAt - y.createdAt) };
}

/** Konto wzorcowe: wszystko, co formaty przenoszą. */
async function sample() {
  const a = await account('wzor');
  const dom = await a.repo.createNotebook('Dom i ogród');
  await a.repo.createNotebook('Pusty');
  const files = new Map<string, Blob>();
  const file = async (text: string) => {
    const blob = new Blob([text]);
    const sha = await sha256Hex(blob);
    files.set(sha, blob);
    return sha;
  };
  const pdf = { isImage: false, sha256: await file('treść umowy'), mimeType: 'application/pdf', fileName: 'umowa & aneks.pdf', size: 12, width: null, height: null, thumbnailSha256: null };
  const image = { isImage: true, sha256: await file('oryginał'), mimeType: 'image/webp', fileName: 'kot.webp', size: 9, width: 800, height: 600, thumbnailSha256: await file('miniatura') };
  pdf.size = files.get(pdf.sha256)!.size;
  image.size = files.get(image.sha256)!.size;
  const line = (x: ExportBlock, extra: object = {}) => ({ type: x.type, text: x.text, marks: x.marks, level: x.level, indent: x.indent, checked: x.checked, ...extra });
  await a.repo.importNotes([
    { notebookId: dom, title: 'Własny & tytuł', pinned: true, createdAt: '2023-01-05T08:15:00.000Z', editedAt: '2023-02-10T19:00:01.000Z', tags: ['dom', 'Żółty'],
      blocks: [...WRITE[1].map((x) => line(x)), ...WRITE[3].map((x) => line(x)), line(b('file'), { file: pdf }), line(b('code', '  kod'))] },
    { notebookId: a.inbox, title: null, createdAt: '2024-03-01T10:00:00.123Z', editedAt: '2024-03-02T10:00:00.456Z', tags: ['a, b'],
      blocks: [line(b('paragraph', 'Zwykła 🎄 linia')), line(b('paragraph', 'blok 1'), { group: 7 }), line(b('checkbox', 'blok 2', { checked: true }), { group: 7 }),
        line(b('code', 'int x;'), { language: 'java' }), line(b('paragraph', 'inna wersja'), { conflictOf: 0 }), line(b('image', 'podpis'), { file: image }), line(b('paragraph', 'inny blok'), { group: 3 })] },
  ]);
  const deps = { ...a, version: 'wzór', download: async (sha: string) => files.get(sha)! };
  return { ...a, dom, deps };
}

beforeAll(async () => {
  if (!UPDATE) return;
  mkdirSync(DIR, { recursive: true });
  save('enml-read.json', ENML.map((enml) => ({ enml, ...enmlToBlocks(enml) })));
  save('enml-write.json', WRITE.map((blocks) => ({ blocks, enml: blocksToEnml(blocks, media) })));
  const a = await sample();
  const native = await exportToNative((await a.repo.notebooks()).map((x) => x.notebook.id), a.deps);
  const enex = await exportToEnex([a.dom], a.deps);
  writeFileSync(path('web.mindspen'), new Uint8Array(await native.files[0].data.arrayBuffer()));
  writeFileSync(path('web.enex'), new Uint8Array(await enex.files[0].data.arrayBuffer()));
  for (const [name, source] of [['expected-mindspen.json', 'web.mindspen'], ['expected-enex.json', 'web.enex']]) {
    save(name, await imported(source));
  }
});

async function imported(name: string) {
  const c = await account('odbiorca');
  const r = await importNoteFiles([new File([readFileSync(path(name))], name.replace(/^\w+/, 'Dom'))], { kind: 'perFile' }, c);
  expect(r.problems).toEqual([]);
  return snapshot(c);
}

describe('wspólne przypadki web i Androida', () => {
  it.each(ENML.map((_, i) => i))('odczyt ENML %i', (i) => {
    const { enml, ...expected } = json('enml-read.json')[i];
    expect(enml).toBe(ENML[i]);
    expect(JSON.parse(JSON.stringify(enmlToBlocks(enml)))).toEqual(expected);
  });

  it.each(WRITE.map((_, i) => i))('zapis ENML %i', (i) => {
    expect(blocksToEnml(WRITE[i], media)).toBe(json('enml-write.json')[i].enml);
  });

  it.each(['web', 'android'])('pliki zapisane przez: %s', async (app) => {
    for (const type of ['mindspen', 'enex']) {
      if (app === 'android' && UPDATE && !existsSync(path(`android.${type}`))) continue; // powstanie w teście Androida
      expect(await imported(`${app}.${type}`), type).toEqual(json(`expected-${type}.json`));
    }
  });
});
