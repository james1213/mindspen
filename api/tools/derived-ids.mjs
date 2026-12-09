// Deterministyczne identyfikatory: UUIDv3 = MD5 z bajtów UTF-8 nazwy, bez przestrzeni nazw.
// Zgodne z Java: UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).
import { createHash } from 'node:crypto';

export function nameUuid(name) {
  const b = createHash('md5').update(name, 'utf8').digest();
  b[6] = (b[6] & 0x0f) | 0x30; // wersja 3
  b[8] = (b[8] & 0x3f) | 0x80; // wariant IETF
  const h = b.toString('hex');
  return `${h.slice(0, 8)}-${h.slice(8, 12)}-${h.slice(12, 16)}-${h.slice(16, 20)}-${h.slice(20)}`;
}

export const conflictCopyId = (opId) => nameUuid(`conflict-copy:${opId.toLowerCase()}`);

export const noteTagId = (noteId, tagId) =>
  nameUuid(`note-tag:${noteId.toLowerCase()}:${tagId.toLowerCase()}`);
