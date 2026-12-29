/*
 * Archiwum ZIP dla formatu .mindspen: zapis bez kompresji (zdjęcia i tak są skompresowane), odczyt także plików
 * spakowanych ponownie innym programem (deflate). Bez ZIP64, więc do 4 GB i 65 534 plików.
 */

const CRC_TABLE = Uint32Array.from({ length: 256 }, (_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  return c >>> 0;
});

export function crc32(bytes: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < bytes.length; i++) c = CRC_TABLE[(c ^ bytes[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

export class ZipError extends Error {}

const LOCAL = 0x04034b50;
const CENTRAL = 0x02014b50;
const END = 0x06054b50;
const UTF8 = 0x0800;
const MAX = 0xffffffff;

/** Pola wspólne nagłówka lokalnego i wpisu w spisie treści (od „wersji” do długości pola dodatkowego). */
function commonFields(v: DataView, at: number, crc: number, size: number, nameLength: number, time: number) {
  v.setUint16(at, 20, true);
  v.setUint16(at + 2, UTF8, true);
  v.setUint16(at + 4, 0, true); // bez kompresji
  v.setUint32(at + 6, time, true);
  v.setUint32(at + 10, crc, true);
  v.setUint32(at + 14, size, true);
  v.setUint32(at + 18, size, true);
  v.setUint16(at + 22, nameLength, true);
}

/** Składa archiwum z kawałków; zawartość plików może zostać na dysku (Blob). */
export class ZipWriter {
  private readonly parts: BlobPart[] = [];
  private readonly central: Uint8Array[] = [];
  private offset = 0;
  private readonly time: number;

  constructor(now = new Date()) {
    this.time = ((((now.getFullYear() - 1980) << 9) | ((now.getMonth() + 1) << 5) | now.getDate()) << 16
      | (now.getHours() << 11) | (now.getMinutes() << 5) | (now.getSeconds() >> 1)) >>> 0;
  }

  add(name: string, bytes: Uint8Array): void {
    const encoded = new TextEncoder().encode(name);
    const crc = crc32(bytes);
    if (this.offset + bytes.length + 1024 * 1024 > MAX || this.central.length >= 65_534) {
      throw new ZipError('Za dużo danych na jeden plik (najwyżej 4 GB). Wyeksportuj notatniki osobno.');
    }
    const local = new Uint8Array(30 + encoded.length);
    const lv = new DataView(local.buffer);
    lv.setUint32(0, LOCAL, true);
    commonFields(lv, 4, crc, bytes.length, encoded.length, this.time);
    local.set(encoded, 30);
    const entry = new Uint8Array(46 + encoded.length);
    const cv = new DataView(entry.buffer);
    cv.setUint32(0, CENTRAL, true);
    cv.setUint16(4, 20, true);
    commonFields(cv, 6, crc, bytes.length, encoded.length, this.time);
    cv.setUint32(42, this.offset, true);
    entry.set(encoded, 46);
    this.central.push(entry);
    this.parts.push(local, new Blob([bytes as BlobPart]));
    this.offset += local.length + bytes.length;
  }

  finish(type: string): Blob {
    const size = this.central.reduce((n, e) => n + e.length, 0);
    const end = new Uint8Array(22);
    const v = new DataView(end.buffer);
    v.setUint32(0, END, true);
    v.setUint16(8, this.central.length, true);
    v.setUint16(10, this.central.length, true);
    v.setUint32(12, size, true);
    v.setUint32(16, this.offset, true);
    return new Blob([...this.parts, ...(this.central as BlobPart[]), end], { type });
  }
}

/** Odczytuje plik z archiwum po nazwie; undefined — nie ma go. */
export type ZipReader = (name: string) => Promise<Uint8Array | undefined>;

const damaged = () => new ZipError('Plik jest uszkodzony albo niepełny');

/** Otwiera archiwum: czyta tylko spis treści, a zawartość dopiero na żądanie. */
export async function openZip(file: Blob): Promise<ZipReader> {
  const bytes = async (start: number, end: number) => {
    if (start < 0 || end > file.size || end < start) throw damaged();
    return new Uint8Array(await file.slice(start, end).arrayBuffer());
  };
  const tail = await bytes(Math.max(0, file.size - 65_557), file.size);
  const tv = new DataView(tail.buffer);
  let e = tail.length - 22;
  while (e >= 0 && tv.getUint32(e, true) !== END) e--;
  if (e < 0) throw damaged();
  const count = tv.getUint16(e + 10, true);
  const dirSize = tv.getUint32(e + 12, true);
  const dirStart = tv.getUint32(e + 16, true);
  if (dirStart === MAX || count === 0xffff) throw new ZipError('Plik jest za duży (ponad 4 GB)');
  const dir = await bytes(dirStart, dirStart + dirSize);
  const dv = new DataView(dir.buffer);
  const entries = new Map<string, { method: number; crc: number; packed: number; offset: number }>();
  for (let i = 0, at = 0; i < count; i++) {
    if (at + 46 > dir.length || dv.getUint32(at, true) !== CENTRAL) throw damaged();
    const nameLength = dv.getUint16(at + 28, true);
    const name = new TextDecoder().decode(dir.subarray(at + 46, at + 46 + nameLength));
    entries.set(name, {
      method: dv.getUint16(at + 10, true), crc: dv.getUint32(at + 16, true), packed: dv.getUint32(at + 20, true),
      offset: dv.getUint32(at + 42, true),
    });
    at += 46 + nameLength + dv.getUint16(at + 30, true) + dv.getUint16(at + 32, true);
  }

  return async (name) => {
    const entry = entries.get(name);
    if (!entry) return undefined;
    const head = new DataView((await bytes(entry.offset, entry.offset + 30)).buffer);
    if (head.getUint32(0, true) !== LOCAL) throw damaged();
    const start = entry.offset + 30 + head.getUint16(26, true) + head.getUint16(28, true);
    let data = await bytes(start, start + entry.packed);
    if (entry.method === 8) {
      try {
        const stream = new Blob([data as BlobPart]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
        data = new Uint8Array(await new Response(stream).arrayBuffer());
      } catch {
        throw damaged();
      }
    } else if (entry.method !== 0) throw new ZipError('Nieobsługiwany rodzaj kompresji');
    if (crc32(data) !== entry.crc) throw damaged();
    return data;
  };
}
