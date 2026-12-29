/*
 * Różnice między przeglądarką a aplikacją Windows (desktop/, Tauri). Aplikacja Windows to ten sam kod zbudowany
 * z `--mode desktop`: pliki są w środku aplikacji, więc adres serwera trzeba znać, a refresh token — zamiast
 * w ciasteczku — trzyma Menedżer poświadczeń Windows (api/README.md, rozdział 8).
 */
export const isDesktop = import.meta.env.VITE_DESKTOP === 'true';

/** Typ sesji w API: decyduje, czy serwer odda refresh token w ciasteczku, czy w odpowiedzi. */
export const CLIENT: 'web' | 'desktop' = isDesktop ? 'desktop' : 'web';

/**
 * Skrót nowej notatki do pokazania w podpowiedziach. W Windows — globalny z lib.rs; Ctrl+Alt+N to na polskiej
 * klawiaturze AltGr+N, czyli „ń”.
 */
export const NEW_NOTE_SHORTCUT = isDesktop ? 'Win+Alt+N' : 'Ctrl+Alt+N';

interface Tauri {
  core: { invoke<T>(command: string, args?: Record<string, unknown>): Promise<T> };
  event: { listen(event: string, handler: () => void): Promise<() => void> };
}

const tauri = () => (globalThis as unknown as { __TAURI__: Tauri }).__TAURI__;

/** Polecenie części natywnej (desktop/src-tauri/src/lib.rs). */
export const invoke = <T = void>(command: string, args?: Record<string, unknown>) => tauri().core.invoke<T>(command, args);
export const listen = (event: string, handler: () => void) => tauri().event.listen(event, handler);

// ------------------------------------------------------------------ adres serwera

const SERVER_KEY = 'mindspen.server';
export const DEFAULT_SERVER = 'https://mindspen.com';

/** Adres serwera (bez ukośnika na końcu). Aplikacja webowa jest serwowana z tej samej domeny co API. */
export function serverUrl(): string {
  if (isDesktop) return localStorage.getItem(SERVER_KEY) ?? DEFAULT_SERVER;
  return globalThis.location?.origin ?? 'http://localhost';
}

/** „mindspen.com/” → „https://mindspen.com”; null — to nie jest adres. HTTP tylko dla serwera na tym komputerze. */
export function normalizeServerUrl(input: string): string | null {
  const text = input.trim();
  if (!text) return null;
  try {
    const url = new URL(/^https?:\/\//i.test(text) ? text : `https://${text}`);
    const local = url.hostname === 'localhost' || url.hostname === '127.0.0.1';
    if (url.protocol !== 'https:' && !local) return null;
    if (!local && !url.hostname.includes('.')) return null;
    return url.origin;
  } catch {
    return null;
  }
}

/** Zapamiętuje adres i wczytuje aplikację od nowa (cały klient API korzysta już z nowego adresu). */
export function changeServer(url: string) {
  localStorage.setItem(SERVER_KEY, url);
  location.reload();
}

// ------------------------------------------------------------------ refresh token (tylko aplikacja Windows)

export const refreshTokenStore = {
  load: () => invoke<string | null>('load_refresh_token'),
  save: (token: string) => invoke('save_refresh_token', { token }),
  clear: () => invoke('clear_refresh_token'),
};

// ------------------------------------------------------------------ linki

/** Otwiera link w przeglądarce (w aplikacji Windows — w domyślnej przeglądarce systemu). */
export function openExternal(url: string) {
  if (isDesktop) void invoke('open_url', { url }).catch((e) => console.warn('Nie udało się otworzyć linku', e));
  else window.open(url, '_blank', 'noopener');
}
