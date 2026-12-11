import { sha256Hex } from '../core/hash';
import { prepareImage } from '../core/images';
import type { AppDb } from './db';

/** Limit serwera dla jednego pliku (api/README.md, rozdział 7) — sprawdzamy od razu, a nie dopiero przy wysyłce. */
export const MAX_FILE_SIZE = 100 * 1024 * 1024;

export class FileTooLargeError extends Error {
  constructor(readonly fileName: string) {
    super(`Plik „${fileName}” jest większy niż 100 MB`);
  }
}

/** Plik gotowy do dołączenia do notatki: zapisany w przeglądarce i czekający na wysyłkę. */
export interface ImportedFile {
  isImage: boolean;
  sha256: string;
  mimeType: string;
  fileName: string;
  size: number;
  width: number | null;
  height: number | null;
  thumbnailSha256: string | null;
}

/**
 * Przygotowuje plik: zdjęcia zmniejsza i dodaje miniaturę, liczy skróty SHA-256, zapisuje bajty
 * w przeglądarce i dopisuje je do kolejki wysyłki (wysyłka idzie przed rekordem załącznika — patrz SyncEngine).
 */
export async function importFile(db: AppDb, file: File): Promise<ImportedFile> {
  if (file.size > MAX_FILE_SIZE) throw new FileTooLargeError(file.name);
  const image = file.type.startsWith('image/') ? await prepareImage(file) : null;
  const data: Blob = image?.data ?? file;
  const sha256 = await sha256Hex(data);
  const thumbnailSha256 = image?.thumbnail ? await sha256Hex(image.thumbnail) : null;
  const now = Date.now();
  await db.transaction('rw', db.files, db.uploads, async () => {
    await db.files.put({ sha256, data, addedAt: now });
    await db.uploads.put({ sha256, addedAt: now });
    if (image?.thumbnail && thumbnailSha256) {
      await db.files.put({ sha256: thumbnailSha256, data: image.thumbnail, addedAt: now });
      await db.uploads.put({ sha256: thumbnailSha256, addedAt: now });
    }
  });
  const mimeType = image?.mimeType ?? (file.type || 'application/octet-stream');
  return {
    isImage: image !== null,
    sha256,
    mimeType,
    fileName: fileNameFor(file.name, mimeType, image !== null),
    size: data.size,
    width: image?.width ?? null,
    height: image?.height ?? null,
    thumbnailSha256,
  };
}

/** Nazwa pliku (do 255 znaków); po przekodowaniu zdjęcia do JPEG — z rozszerzeniem .jpg. */
export function fileNameFor(name: string, mimeType: string, isImage: boolean): string {
  let n = name.trim() || (isImage ? 'zdjecie' : 'plik');
  if (isImage && mimeType === 'image/jpeg' && !/\.jpe?g$/i.test(n)) n = n.replace(/\.[^.]{1,5}$/, '') + '.jpg';
  if (n.length <= 255) return n;
  const ext = /\.[^.]{1,10}$/.exec(n)?.[0] ?? '';
  return n.slice(0, 255 - ext.length) + ext;
}
