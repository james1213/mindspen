import { api, tokens, unwrap, type TokenResponse, type User } from '../api/client';
import { CLIENT, isDesktop } from '../platform';

/*
 * Sesja użytkownika. Aplikacja jest local-first: jeśli w tej przeglądarce ktoś jest zalogowany,
 * od razu pokazujemy jego notatki (także offline), a token odświeżamy w tle.
 *
 * Zasada: jedno wczytanie strony = jedna osoba. `owner` ustala się raz, przy starcie, i od niego zależy, którą bazę
 * otwiera container.ts. Zalogowanie, wylogowanie, wygaśnięcie sesji i zmiana osoby w innej karcie wczytują stronę od
 * nowa — w pamięci nie zostaje nic po poprzedniej osobie.
 */

export type SessionState =
  | { status: 'loading' }
  | { status: 'loggedOut'; reason?: 'expired' }
  | { status: 'loggedIn'; user: User };

/** Zalogowana osoba (wspólne dla kart). Brak wpisu = nikt nie jest zalogowany i niczyich danych nie wolno pokazać. */
const USER_KEY = 'mindspen.user';
/** Do kiedy serwer uznaje sesję, jeśli nie będzie odświeżana — żeby po tym czasie notatek nie było widać także offline. */
const UNTIL_KEY = 'mindspen.sessionUntil';
/** Wylogowano bez sieci: ciasteczko z refresh tokenem nadal działa i trzeba je unieważnić przy pierwszej okazji. */
const REVOKE_KEY = 'mindspen.revoke';
/** Powód ekranu logowania po ponownym wczytaniu strony (tylko w tej karcie). */
const EXPIRED_KEY = 'mindspen.expired';
/** Ustawienia, które wskazują na dane konkretnej osoby (wybrany notatnik). */
const PERSONAL_KEYS = ['mindspen.filter'];

type Listener = () => void;

export class Session {
  /** Czyja jest ta strona. */
  private readonly owner = readUser();
  private state: SessionState = { status: 'loading' };
  private listeners = new Set<Listener>();
  /** Strona zaraz wczyta się od nowa — nic już nie pokazujemy ani nie zapisujemy. */
  private leaving = false;
  private revoking: Promise<void> = Promise.resolve();

  /** Zamknięcie danych tej osoby (ustawiane w container.ts); `keepUnsent` — zostają zmiany, których nie ma serwer. */
  closeData: (keepUnsent: boolean) => Promise<void> = async () => {};
  reload: () => void = () => location.reload();

  constructor() {
    tokens.hasSession = () => this.owner !== undefined;
    tokens.onTokens = (t) => this.refreshed(t);
    tokens.onSessionLost = () => void this.expire();
  }

  get current(): SessionState {
    return this.state;
  }

  get user(): User | undefined {
    return this.state.status === 'loggedIn' ? this.state.user : this.owner;
  }

  /** Czy w przeglądarce nadal jest zalogowana osoba, do której należy ta strona. */
  get isCurrent(): boolean {
    return !this.leaving && readUser()?.id === this.owner?.id;
  }

  subscribe = (l: Listener) => {
    this.listeners.add(l);
    return () => this.listeners.delete(l);
  };

  getSnapshot = () => this.state;

  /** Start aplikacji: zapamiętana osoba → od razu jej notatki; potem odświeżenie tokenu. */
  async start(): Promise<void> {
    this.watchOtherTabs();
    if (!this.owner) {
      const expired = sessionStorage.getItem(EXPIRED_KEY) !== null;
      sessionStorage.removeItem(EXPIRED_KEY);
      if (localStorage.getItem(REVOKE_KEY)) this.revoking = this.revokeOld();
      return this.set({ status: 'loggedOut', reason: expired ? 'expired' : undefined });
    }
    // Sesja nieodświeżana dłużej, niż jest ważna: notatki dopiero, gdy serwer ją potwierdzi
    const outdated = Date.now() > Number(localStorage.getItem(UNTIL_KEY) ?? Infinity);
    if (!outdated) this.set({ status: 'loggedIn', user: this.owner });
    try {
      await tokens.refresh();
    } catch {
      if (outdated) await this.expire(); // bez sieci pracujemy dalej tylko z ważną sesją
    }
  }

  async login(email: string, password: string): Promise<void> {
    await this.revoking;
    const r = await api.POST('/auth/login', { body: { email, password, client: CLIENT, deviceName: deviceName() } });
    await this.enter(unwrap(r));
  }

  async register(inviteToken: string, email: string, password: string, displayName: string, emailCode: string | null): Promise<void> {
    await this.revoking;
    const r = await api.POST('/auth/register', {
      body: { inviteToken, email, password, displayName, emailCode, client: CLIENT, deviceName: deviceName() },
    });
    const t = unwrap(r);
    history.replaceState(null, '', '/');
    await this.enter(t);
  }

  /** Wylogowanie kończy sesję na serwerze i usuwa wszystkie dane z tej przeglądarki. */
  async logout(): Promise<void> {
    if (this.leaving) return;
    this.leaving = true;
    // Najpierw wpis o zalogowanej osobie: nawet przerwane wylogowanie (zamknięta karta) nie zostawia widocznych notatek
    this.forgetUser();
    history.replaceState(null, '', '/'); // następna osoba nie zaczyna od adresu cudzej notatki
    this.set({ status: 'loading' });
    await this.closeData(false).catch((e) => console.error('Czyszczenie danych nieudane', e));
    try {
      unwrap(await api.POST('/auth/logout'));
    } catch {
      if (!isDesktop) localStorage.setItem(REVOKE_KEY, '1');
    }
    await tokens.forget().catch((e) => console.warn('Nie udało się usunąć tokenu', e));
    this.reload();
  }

  /** Po usunięciu wszystkich danych: baza tej osoby znika, a strona wczytuje się od nowa — nadal zalogowana. */
  async startOver(): Promise<void> {
    if (this.leaving) return;
    this.leaving = true;
    PERSONAL_KEYS.forEach((k) => localStorage.removeItem(k));
    history.replaceState(null, '', '/');
    this.set({ status: 'loading' });
    await this.closeData(false).catch((e) => console.error('Czyszczenie danych nieudane', e));
    this.reload();
  }

  /** Serwer nie uznaje już sesji (wygasła, zakończona z innego urządzenia). */
  private async expire(): Promise<void> {
    if (this.leaving || !this.owner) return;
    if (!this.isCurrent) return this.leave(); // zmianę zrobiła inna karta — jej wpisu nie ruszamy
    this.leaving = true;
    // Od razu zabezpiecza niewysłane zmiany i zapisuje pisany tekst — przed wpisem o osobie i schowaniem edytora
    const closed = this.closeData(true);
    this.forgetUser();
    this.set({ status: 'loading' });
    await closed.catch((e) => console.error('Czyszczenie danych nieudane', e));
    sessionStorage.setItem(EXPIRED_KEY, '1');
    this.reload();
  }

  /** Zalogowano: zapamiętuje osobę i wczytuje stronę od nowa, już z jej bazą. */
  private async enter(t: TokenResponse): Promise<never> {
    this.leaving = true;
    await tokens.remember(t);
    if (readUser()?.id !== t.user.id) this.forgetUser();
    localStorage.removeItem(REVOKE_KEY);
    this.remember(t);
    this.reload();
    return new Promise<never>(() => {}); // formularz zostaje „w toku” do wczytania strony
  }

  /** Nowe tokeny po odświeżeniu; false — należą do kogoś innego niż ta strona, więc nie wolno ich tu użyć. */
  private refreshed(t: TokenResponse): boolean {
    if (this.leaving) return t.user.id === this.owner?.id; // token do zakończenia własnej sesji
    if (this.isCurrent && t.user.id === this.owner?.id) {
      this.remember(t);
      const s = this.state;
      if (s.status !== 'loggedIn' || JSON.stringify(s.user) !== JSON.stringify(t.user)) this.set({ status: 'loggedIn', user: t.user });
      return true;
    }
    // W innej karcie zalogował się ktoś inny: ciasteczko jest już jego. Gdy tamta karta nie zdążyła go zapisać — zapisujemy
    if (this.isCurrent && this.owner) this.remember(t);
    this.leave();
    return false;
  }

  /** Zmiana osoby w innej karcie — ta chowa notatki i wczytuje się od nowa. */
  checkOwner = () => {
    if (!this.leaving && !this.isCurrent) this.leave();
  };

  /** Chowa notatki i wczytuje stronę od nowa. */
  leave() {
    if (this.leaving) return;
    this.leaving = true;
    this.set({ status: 'loading' });
    this.reload();
  }

  private watchOtherTabs() {
    window.addEventListener('storage', (e) => {
      if (e.key === USER_KEY || e.key === null) this.checkOwner();
    });
    // Uśpiona karta mogła nie dostać powiadomienia
    window.addEventListener('pageshow', this.checkOwner);
    document.addEventListener('visibilitychange', this.checkOwner);
  }

  /** Unieważnia ciasteczko po wylogowaniu bez sieci. */
  private async revokeOld(): Promise<void> {
    try {
      if (!readUser()) await tokens.revoke();
      localStorage.removeItem(REVOKE_KEY);
    } catch {
      // nadal brak sieci — następnym razem
    }
  }

  private remember(t: TokenResponse) {
    localStorage.setItem(UNTIL_KEY, String(Date.parse(t.refreshTokenExpiresAt)));
    localStorage.setItem(USER_KEY, JSON.stringify(t.user));
  }

  private forgetUser() {
    [USER_KEY, UNTIL_KEY, ...PERSONAL_KEYS].forEach((k) => localStorage.removeItem(k));
  }

  private set(s: SessionState) {
    this.state = s;
    this.listeners.forEach((l) => l());
  }
}

/** Zalogowana osoba według przeglądarki — w tej chwili, a nie przy starcie karty. */
export function readUser(): User | undefined {
  try {
    const raw = localStorage.getItem(USER_KEY);
    return raw ? (JSON.parse(raw) as User) : undefined;
  } catch {
    return undefined;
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
