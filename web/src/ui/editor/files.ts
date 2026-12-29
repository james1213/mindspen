import { useEffect, useState } from 'react';
import { downloadBlob } from '../../api/client';
import { db } from '../../container';

/*
 * Pliki do wyświetlenia: najpierw z pamięci przeglądarki, a gdy ich tam nie ma — z serwera (z nagłówkiem
 * Authorization, więc przez fetch i URL.createObjectURL, nie przez <img src>). Pobrane zostają w IndexedDB.
 */

const urls = new Map<string, string>();
const loading = new Map<string, Promise<string>>();

export function fileUrl(sha256: string, mimeType?: string): Promise<string> {
  const cached = urls.get(sha256);
  if (cached) return Promise.resolve(cached);
  let p = loading.get(sha256);
  if (!p) {
    p = (async () => {
      let data = (await db.files.get(sha256))?.data;
      if (!data) {
        data = await downloadBlob(sha256);
        await db.files.put({ sha256, data, addedAt: Date.now() });
      }
      // Serwer oddaje application/octet-stream — właściwy typ potrzebny przy otwieraniu i pobieraniu
      if (mimeType && data.type !== mimeType) data = new Blob([data], { type: mimeType });
      const url = URL.createObjectURL(data);
      urls.set(sha256, url);
      return url;
    })().finally(() => loading.delete(sha256));
    loading.set(sha256, p);
  }
  return p;
}

/** Adres pliku do wyświetlenia; `error` — nie udało się pobrać (np. offline albo plik jeszcze niewysłany). */
export function useFileUrl(sha256: string | null | undefined, mimeType?: string): { url?: string; error: boolean } {
  const [state, setState] = useState<{ sha?: string; url?: string; error: boolean }>({ error: false });
  useEffect(() => {
    if (!sha256) return;
    let alive = true;
    let retry: ReturnType<typeof setTimeout> | undefined;
    const load = (attempt: number) =>
      fileUrl(sha256, mimeType).then(
        (url) => alive && setState({ sha: sha256, url, error: false }),
        () => {
          if (!alive) return;
          setState({ sha: sha256, error: true });
          // Plik mógł jeszcze nie dotrzeć na serwer z innego urządzenia — spróbuj ponownie później
          if (attempt < 5) retry = setTimeout(() => load(attempt + 1), 5000 * 2 ** attempt);
        },
      );
    void load(0);
    return () => {
      alive = false;
      clearTimeout(retry);
    };
  }, [sha256, mimeType]);
  return state.sha === sha256 ? { url: state.url, error: state.error } : { error: false };
}

/** Zapisuje plik na dysku (przycisk „Pobierz”). */
export async function saveFile(sha256: string, fileName: string, mimeType: string) {
  clickDownload(await fileUrl(sha256, mimeType), fileName);
}

/** Zapisuje na dysku plik utworzony w aplikacji (np. eksport). */
export function saveBlob(data: Blob, fileName: string) {
  const url = URL.createObjectURL(data);
  clickDownload(url, fileName);
  setTimeout(() => URL.revokeObjectURL(url), 5 * 60_000); // przeglądarka może jeszcze pytać, gdzie zapisać
}

function clickDownload(url: string, fileName: string) {
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  document.body.append(a);
  a.click();
  a.remove();
}
