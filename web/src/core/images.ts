/*
 * Przygotowanie zdjęć przed wysłaniem — api/README.md, rozdział 7: dłuższy bok najwyżej 2560 px (JPEG ~85%)
 * i miniatura 512 px wysyłana jako osobny plik. Tylko w przeglądarce (canvas).
 */

export const MAX_SIDE = 2560;
export const THUMB_SIDE = 512;
/** Małe zdjęcia PNG/GIF/WebP zostają bez zmian (zrzuty ekranu, animacje) — JPEG zawsze przekodowujemy (bez GPS z EXIF). */
const KEEP_AS_IS_MAX_BYTES = 2 * 1024 * 1024;
const KEEP_AS_IS_TYPES = new Set(['image/png', 'image/gif', 'image/webp']);

export interface PreparedImage {
  data: Blob;
  mimeType: string;
  width: number;
  height: number;
  thumbnail: Blob | null;
}

/** Zwraca przygotowane zdjęcie albo null, gdy przeglądarka nie umie go odczytać (np. HEIC) — wtedy zwykły plik. */
export async function prepareImage(file: Blob): Promise<PreparedImage | null> {
  let bitmap: ImageBitmap;
  try {
    bitmap = await createImageBitmap(file); // obrót z EXIF jest uwzględniany (image-orientation: from-image)
  } catch {
    return null;
  }
  try {
    const { width, height } = bitmap;
    const longest = Math.max(width, height);
    let data: Blob = file;
    let mimeType = file.type;
    let outW = width;
    let outH = height;
    const keep = KEEP_AS_IS_TYPES.has(file.type) && longest <= MAX_SIDE && file.size <= KEEP_AS_IS_MAX_BYTES;
    if (!keep) {
      const scale = Math.min(1, MAX_SIDE / longest);
      outW = Math.round(width * scale);
      outH = Math.round(height * scale);
      data = await encode(bitmap, outW, outH, 0.85);
      mimeType = 'image/jpeg';
    }
    // Miniatura tylko wtedy, gdy oryginał jest wyraźnie większy
    let thumbnail: Blob | null = null;
    if (longest > THUMB_SIDE * 1.25 || data.size > 300 * 1024) {
      const scale = Math.min(1, THUMB_SIDE / longest);
      thumbnail = await encode(bitmap, Math.round(width * scale), Math.round(height * scale), 0.8);
    }
    return { data, mimeType, width: outW, height: outH, thumbnail };
  } finally {
    bitmap.close();
  }
}

async function encode(bitmap: ImageBitmap, w: number, h: number, quality: number): Promise<Blob> {
  if (typeof OffscreenCanvas !== 'undefined') {
    const canvas = new OffscreenCanvas(w, h);
    const ctx = canvas.getContext('2d')!;
    ctx.fillStyle = '#fff'; // przezroczystość PNG → białe tło w JPEG
    ctx.fillRect(0, 0, w, h);
    ctx.drawImage(bitmap, 0, 0, w, h);
    return canvas.convertToBlob({ type: 'image/jpeg', quality });
  }
  const canvas = document.createElement('canvas');
  canvas.width = w;
  canvas.height = h;
  const ctx = canvas.getContext('2d')!;
  ctx.fillStyle = '#fff';
  ctx.fillRect(0, 0, w, h);
  ctx.drawImage(bitmap, 0, 0, w, h);
  return new Promise((resolve, reject) =>
    canvas.toBlob((b) => (b ? resolve(b) : reject(new Error('Nie udało się zapisać obrazu'))), 'image/jpeg', quality),
  );
}
