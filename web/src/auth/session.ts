import { api, tokens, unwrap, type TokenResponse, type User } from '../api/client';
import { CLIENT, isDesktop } from '../platform';

/*
 * Sesja użytkownika. Aplikacja jest local-first: jeśli w tej przeglądarce ktoś był zalogowany,
 * od razu pokazujemy jego notatki (także offline), a token odświeżamy w tle.
 */

export type SessionState =
  | { status: 'loading' }
  | { status: 'loggedOut'; reason?: 'expired' }
  | { status: 'loggedIn'; user: User };

const USER_KEY = 'mindspen.user';

type Listener = () => void;

export class Session {
  private state: SessionState = { status: 'loading' };
  private listeners = new Set<Listener>();
  /** Czyszczenie danych lokalnych (ustawiane przez app.ts). */
  wipeLocalData: () => Promise<void> = async () => {};

  constructor() {
    tokens.onTokens = (t: TokenResponse) => this.signedIn(t.user);
    tokens.onSessionLost = () => {
      if (this.state.status === 'loggedIn') this.set({ status: 'loggedOut', reason: 'expired' });
    };
  }

  get current(): SessionState {
    return this.state;
  }

  get user(): User | undefined {
    return this.state.status === 'loggedIn' ? this.state.user : this.cachedUser();
  }

  subscribe = (l: Listener) => {
    this.listeners.add(l);
    return () => this.listeners.delete(l);
  };

  getSnapshot = () => this.state;

  /** Start aplikacji: zapamiętany użytkownik → od razu notatki; potem odświeżenie tokenu. */
  async start(): Promise<void> {
    const cached = this.cachedUser();
    if (cached) this.set({ status: 'loggedIn', user: cached });
    try {
      const t = await tokens.refresh();
      if (!t && !cached) this.set({ status: 'loggedOut' });
    } catch {
      // Brak sieci: z zapamiętanym użytkownikiem pracujemy offline, bez niego — ekran logowania
      if (!cached) this.set({ status: 'loggedOut' });
    }
  }

  async login(email: string, password: string): Promise<void> {
    const r = await api.POST('/auth/login', { body: { email, password, client: CLIENT, deviceName: deviceName() } });
    const t = unwrap(r);
    await this.switchUserIfNeeded(t.user);
    await tokens.set(t);
  }

  async register(inviteToken: string, email: string, password: string, displayName: string): Promise<void> {
    const r = await api.POST('/auth/register', {
      body: { inviteToken, email, password, displayName, client: CLIENT, deviceName: deviceName() },
    });
    const t = unwrap(r);
    await this.switchUserIfNeeded(t.user);
    await tokens.set(t);
  }

  /** Wylogowanie kończy sesję na serwerze i usuwa wszystkie dane z tej przeglądarki. */
  async logout(): Promise<void> {
    try {
      await api.POST('/auth/logout');
    } catch {
      // offline — sesję można zakończyć później z innego urządzenia
    }
    await tokens.forget().catch((e) => console.warn('Nie udało się usunąć tokenu', e));
    localStorage.removeItem(USER_KEY);
    await this.wipeLocalData();
    this.set({ status: 'loggedOut' });
  }

  private signedIn(user: User) {
    localStorage.setItem(USER_KEY, JSON.stringify(user));
    const s = this.state;
    if (s.status !== 'loggedIn' || JSON.stringify(s.user) !== JSON.stringify(user)) this.set({ status: 'loggedIn', user });
  }

  /** Inna osoba w tej przeglądarce: dane poprzedniej nie mogą się z nią zmieszać. */
  private async switchUserIfNeeded(user: User) {
    const previous = this.cachedUser();
    if (previous && previous.id !== user.id) await this.wipeLocalData();
  }

  private cachedUser(): User | undefined {
    try {
      const raw = localStorage.getItem(USER_KEY);
      return raw ? (JSON.parse(raw) as User) : undefined;
    } catch {
      return undefined;
    }
  }

  private set(s: SessionState) {
    this.state = s;
    this.listeners.forEach((l) => l());
  }
}

/** Nazwa urządzenia widoczna na liście sesji, np. „Chrome na Windows”. */
export function deviceName(): string {
  if (isDesktop) return 'Aplikacja na Windows';
  const ua = navigator.userAgent;
  const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome'
    : /Safari\//.test(ua) ? 'Safari' : 'Przeglądarka';
  const os = /Windows/.test(ua) ? 'Windows' : /Android/.test(ua) ? 'Android' : /iPhone|iPad/.test(ua) ? 'iOS'
    : /Mac OS/.test(ua) ? 'macOS' : /Linux/.test(ua) ? 'Linux' : '';
  return os ? `${browser} na ${os}` : browser;
}
