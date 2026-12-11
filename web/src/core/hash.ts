/** SHA-256 pliku jako 64 znaki hex (małe litery) — adres pliku na serwerze (api/README.md, rozdział 7). */
export async function sha256Hex(data: Blob | ArrayBuffer): Promise<string> {
  const buf = data instanceof Blob ? await data.arrayBuffer() : data;
  const digest = await crypto.subtle.digest('SHA-256', buf);
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('');
}

/** Rozmiar pliku dla ludzi: „840 KB”, „3,2 MB”. */
export function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const units = ['KB', 'MB', 'GB'];
  let v = bytes / 1024;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v.toLocaleString('pl-PL', { maximumFractionDigits: v < 10 ? 1 : 0 })} ${units[i]}`;
}
