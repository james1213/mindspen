/** Identyfikatory — api/README.md, rozdział 2. */
import { md5, toHex } from './md5';

/** UUIDv3 = MD5 z bajtów UTF-8 nazwy, bez przestrzeni nazw (jak Java `UUID.nameUUIDFromBytes`). */
export function nameUuid(name: string): string {
  const b = md5(new TextEncoder().encode(name));
  b[6] = 0x30 | (b[6] & 0x0f); // wersja 3
  b[8] = 0x80 | (b[8] & 0x3f); // wariant RFC 4122
  const h = toHex(b);
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

/** Id powiązania notatka–tag: ten sam na każdym urządzeniu, więc bez duplikatów. */
export const noteTagId = (noteId: string, tagId: string) =>
  nameUuid(`note-tag:${noteId.toLowerCase()}:${tagId.toLowerCase()}`);

/** UUIDv7: czas w ms + losowość — rekordy tworzone w przeglądarce, także offline. */
export function uuidv7(now: number = Date.now()): string {
  const b = new Uint8Array(16);
  crypto.getRandomValues(b);
  let ms = now;
  for (let i = 5; i >= 0; i--) {
    b[i] = ms % 256;
    ms = Math.floor(ms / 256);
  }
  b[6] = 0x70 | (b[6] & 0x0f); // wersja 7
  b[8] = 0x80 | (b[8] & 0x3f); // wariant RFC 4122
  const h = Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}
