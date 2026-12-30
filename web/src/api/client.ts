import createClient from 'openapi-fetch';
import { isDesktop, refreshTokenStore, serverUrl } from '../platform';
import { ApiError, type SyncApi } from '../sync/syncEngine';
import type { components, paths } from './schema';

export type User = components['schemas']['User'];
export type TokenResponse = components['schemas']['TokenResponse'];

/** Adres API: w przeglądarce ta sama domena co aplikacja (nginx, w dev — proxy Vite), w aplikacji Windows — wybrany serwer. */
export const API_BASE = `${serverUrl()}/api/v1`;

/**
 * Tokeny: access token tylko w pamięci karty, refresh token w ciasteczku HttpOnly, a w aplikacji Windows
 * w Menedżerze poświadczeń (api/README.md, rozdział 8).
 * Odświeżenie jest jednorazowe (każde wydaje nowy token, a ponowne użycie starego kończy sesję),
 * więc karty odświeżają po kolei — blokada Web Locks.
 */
export class Tokens {
  private accessToken: string | undefined;
  private expiresAt = 0;
  private refreshing: Promise<TokenResponse | null> | undefined;
  /** Wywoływane po każdym odświeżeniu; false — tokeny należą do kogoś innego i nie wolno ich tu użyć. */
  onTokens: (t: TokenResponse) => boolean = () => true;
  /** Czy ta strona ma zalogowaną osobę; bez niej nie sięgamy po tokeny (ciasteczko mogło zostać po kimś innym). */
  hasSession: () => boolean = () => true;
  /** Sesja zakończona (refresh zwrócił 401) — trzeba zalogować się ponownie. */
  onSessionLost: () => void = () => {};

  /** Zapamiętuje refresh token (w przeglądarce robi to ciasteczko). */
  async remember(t: TokenResponse) {
    if (isDesktop && t.refreshToken) await refreshTokenStore.save(t.refreshToken);
  }

  clear() {
    this.accessToken = undefined;
    this.expiresAt = 0;
  }

  /** Koniec sesji na tym urządzeniu: także zapamiętany refresh token (w przeglądarce ciasteczko usuwa serwer). */
  async forget() {
    this.clear();
    if (isDesktop) await refreshTokenStore.clear();
  }

  /** Ważny access token (odświeża go, gdy wygasa w ciągu 30 s); null = brak sesji. */
  async get(): Promise<string | null> {
    if (!this.hasSession()) return null;
    if (this.accessToken && this.expiresAt - Date.now() > 30_000) return this.accessToken;
    const t = await this.refresh();
    return t?.accessToken ?? null;
  }

  /** Odświeża tokeny (ciasteczko albo zapamiętany token); null = sesja nieważna. Błąd sieci jest przekazywany dalej. */
  refresh(): Promise<TokenResponse | null> {
    this.refreshing ??= withLock('mindspen-refresh', async () => {
      const refreshToken = isDesktop ? await refreshTokenStore.load() : undefined;
      if (isDesktop && !refreshToken) {
        this.clear();
        this.onSessionLost();
        return null;
      }
      const res = await fetch(`${API_BASE}/auth/refresh`, {
        method: 'POST',
        credentials: 'same-origin',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ refreshToken }), // undefined → {} (token jest w ciasteczku)
      });
      if (res.status === 401 || res.status === 400) {
        await this.forget();
        this.onSessionLost();
        return null;
      }
      if (!res.ok) throw await toError(res);
      const t = (await res.json()) as TokenResponse;
      // Najpierw zapis: poprzedni refresh token jest już nieważny, a jego ponowne użycie kończy sesję
      await this.remember(t);
      if (!this.onTokens(t)) {
        this.clear();
        return null;
      }
      this.accessToken = t.accessToken;
      this.expiresAt = Date.parse(t.accessTokenExpiresAt);
      return t;
    }).finally(() => (this.refreshing = undefined));
    return this.refreshing;
  }

  /** Kończy na serwerze sesję z ciasteczka, nie korzystając z niej w aplikacji (po wylogowaniu bez sieci). */
  revoke(): Promise<void> {
    return withLock('mindspen-refresh', async () => {
      const post = (path: string, headers: Record<string, string>) =>
        fetch(`${API_BASE}/auth/${path}`, { method: 'POST', credentials: 'same-origin', headers, body: '{}' });
      const res = await post('refresh', { 'Content-Type': 'application/json' });
      if (res.status === 401 || res.status === 400) return; // sesja już nie istnieje
      if (!res.ok) throw await toError(res);
      const t = (await res.json()) as TokenResponse;
      const out = await post('logout', { 'Content-Type': 'application/json', Authorization: `Bearer ${t.accessToken}` });
      if (!out.ok && out.status !== 401) throw await toError(out);
    });
  }

  /** fetch z nagłówkiem Authorization; po 401 odświeża token i ponawia raz. */
  fetch = async (request: Request): Promise<Response> => {
    const retry = request.clone();
    const token = await this.get();
    if (token) request.headers.set('Authorization', `Bearer ${token}`);
    const res = await fetch(request);
    if (res.status !== 401 || !token) return res;
    const code = await res.clone().json().then((b) => b?.code, () => undefined);
    if (code === 'session_revoked') {
      await this.forget();
      this.onSessionLost();
      return res;
    }
    this.clear();
    const fresh = await this.get();
    if (!fresh) return res;
    retry.headers.set('Authorization', `Bearer ${fresh}`);
    return fetch(retry);
  };
}

export const tokens = new Tokens();
export const api = createClient<paths>({ baseUrl: API_BASE, fetch: tokens.fetch });

/** Zamienia odpowiedź openapi-fetch na dane albo wyjątek ApiError. */
export function unwrap<T>(r: { data?: T; error?: unknown; response: Response }): T {
  if (r.response.ok) return r.data as T;
  const p = (r.error ?? {}) as { code?: string; detail?: string; title?: string };
  throw new ApiError(r.response.status, p.code, p.detail ?? p.title ?? `HTTP ${r.response.status}`);
}

export async function toError(res: Response): Promise<ApiError> {
  const p = await res.json().catch(() => ({}) as Record<string, string>);
  return new ApiError(res.status, p.code, p.detail ?? p.title ?? `HTTP ${res.status}`);
}

/** Wykonuje `fn` pod blokadą współdzieloną przez wszystkie karty (gdy przeglądarka jej nie ma — bez blokady). */
export function withLock<T>(name: string, fn: () => Promise<T>): Promise<T> {
  const locks = globalThis.navigator?.locks;
  return locks ? (locks.request(name, fn) as Promise<T>) : fn();
}

/** Pobiera plik z serwera (GET /blobs/{sha256} wymaga nagłówka Authorization, więc nie przez <img src>). */
export async function downloadBlob(sha256: string): Promise<Blob> {
  // Bez pamięci podręcznej przeglądarki: plik i tak zostaje w bazie tej osoby, a z niej znika po wylogowaniu
  const res = await tokens.fetch(new Request(`${API_BASE}/blobs/${sha256}`, { cache: 'no-store' }));
  if (!res.ok) throw await toError(res);
  return res.blob();
}

/** Synchronizacja przez API. */
export const syncApi: SyncApi = {
  async push(changes) {
    const r = await api.POST('/sync/push', { body: { changes } as never });
    return unwrap(r).results as unknown as Record<string, unknown>[];
  },
  async hasBlob(sha256) {
    const res = await tokens.fetch(new Request(`${API_BASE}/blobs/${sha256}`, { method: 'HEAD' }));
    if (res.status === 404) return false;
    if (!res.ok) throw await toError(res);
    return true;
  },
  async putBlob(sha256, data) {
    const res = await tokens.fetch(new Request(`${API_BASE}/blobs/${sha256}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/octet-stream' },
      body: data,
    }));
    if (!res.ok) throw await toError(res);
  },
  async changes(cursor, notebookId, countRemaining) {
    const r = await api.GET('/sync/changes', { params: { query: { cursor, limit: 500, notebookId, countRemaining, noteSharing: true } } });
    return unwrap(r) as unknown as Awaited<ReturnType<SyncApi['changes']>>;
  },
};
