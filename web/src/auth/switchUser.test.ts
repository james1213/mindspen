import Dexie from 'dexie';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

/*
 * Nikt nie może zobaczyć cudzych notatek: zmiana osoby w tej samej przeglądarce, z kilkoma kartami i synchronizacją
 * w toku. Każda „karta” to osobny komplet modułów aplikacji ze wspólnymi: bazą, localStorage, ciasteczkiem i serwerem.
 */

type Json = Record<string, unknown>;
type Container = typeof import('../container');

interface Page {
  app: Container;
  reloaded: boolean;
  /** Zdarzenia okna (`storage`, `visibilitychange`), na które ta karta czeka. */
  events: { type: string; run: (e: unknown) => void }[];
}

const id = (n: number) => `01900000-0000-7000-8000-${String(n).padStart(12, '0')}`;
const ANNA = { id: id(1), email: 'anna@x', displayName: 'Anna', role: 'member', inboxNotebookId: id(11) };
const JAN = { id: id(2), email: 'jan@x', displayName: 'Jan', role: 'member', inboxNotebookId: id(12) };
const USERS = [ANNA, JAN];

/** Serwer z dwoma kontami; każde ma Skrzynkę i jedną notatkę „Sekret …”. */
class Server {
  /** Ciasteczko z refresh tokenem — wspólne dla kart. */
  cookie: string | null = null;
  sessions = new Map<string, (typeof USERS)[number]>();
  offline = false;
  pushed: { user: string; change: Json }[] = [];
  /** Wstrzymuje odpowiedź na pobranie zmian (już policzoną dla pytającego). */
  hold: Promise<void> | null = null;
  /** Czy serwer przyjmuje zmiany (inaczej odrzuca: brak dostępu). */
  accept = false;
  waiting = 0;
  /** Kto usunął wszystkie swoje dane. */
  erased = new Set<string>();
  private n = 0;

  records(user: (typeof USERS)[number]): Json[] {
    const base = USERS.indexOf(user) * 100 + 100;
    const common = { version: 1, createdAt: '2026-12-01T10:00:00Z', updatedAt: '2026-12-01T10:00:00Z', createdBy: user.id, updatedBy: user.id, deleted: false };
    const gone = this.erased.has(user.id) ? { deleted: true, version: 2, title: null } : {};
    return [
      { ...common, entity: 'notebook', id: user.inboxNotebookId, seq: base + 1, kind: 'inbox', name: 'Skrzynka', icon: null, ownerId: user.id },
      { ...common, entity: 'notebookMember', id: id(base + 2), seq: base + 2, notebookId: user.inboxNotebookId, userId: user.id, role: 'owner' },
      { ...common, entity: 'note', id: id(base + 3), seq: base + 3, notebookId: user.inboxNotebookId, title: `Sekret ${user.displayName}`, pinned: false, trashedAt: null, editedAt: '2026-12-01T10:00:00Z', ...gone },
    ];
  }

  private issue(user: (typeof USERS)[number]) {
    const session = `s${++this.n}`;
    this.sessions.set(session, user);
    this.cookie = session;
    return this.tokens(session);
  }

  private tokens(session: string) {
    return {
      accessToken: `${session}.${++this.n}`, accessTokenExpiresAt: new Date(Date.now() + 900_000).toISOString(),
      refreshTokenExpiresAt: new Date(Date.now() + 90 * 86_400_000).toISOString(), refreshToken: session, sessionId: session, user: this.sessions.get(session),
    };
  }

  fetch = async (input: Request | string, init?: RequestInit): Promise<Response> => {
    const req = input instanceof Request ? input : new Request(input, init);
    if (this.offline) throw new TypeError('Failed to fetch');
    const url = new URL(req.url);
    const path = url.pathname.replace('/api/v1', '');
    const json = (status: number, body: unknown) =>
      new Response(status === 204 ? null : JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
    if (path === '/auth/login') {
      const { email } = (await req.json()) as { email: string };
      return json(200, this.issue(USERS.find((u) => u.email === email)!));
    }
    if (path === '/auth/refresh') {
      const { refreshToken } = (await req.json().catch(() => ({}))) as { refreshToken?: string };
      const token = refreshToken ?? this.cookie;
      if (!token || !this.sessions.has(token)) return json(401, { code: 'session_revoked' });
      return json(200, this.tokens(token));
    }
    const session = req.headers.get('Authorization')?.replace('Bearer ', '').split('.')[0] ?? '';
    const user = this.sessions.get(session);
    if (!user) return json(401, { code: 'session_revoked' });
    if (path === '/auth/logout') {
      this.sessions.delete(session);
      this.cookie = null;
      return json(204, null);
    }
    if (path === '/me/erase') {
      const { password } = (await req.json()) as { password: string };
      if (password !== 'haslo') return json(400, { code: 'validation_failed' });
      this.erased.add(user.id);
      return json(204, null);
    }
    if (path.startsWith('/blobs/')) return req.method === 'PUT' ? json(204, null) : json(404, {});
    if (path === '/sync/push') {
      const { changes } = (await req.json()) as { changes: Json[] };
      this.pushed.push(...changes.map((change) => ({ user: user.displayName, change })));
      const time = '2026-12-02T10:00:00Z';
      return json(200, { results: changes.map((c) => (this.accept
        ? { opId: c.opId, status: 'applied', record: { ...(c.patch as Json), entity: c.entity, id: c.id, version: 1, seq: 1, createdAt: time, updatedAt: time, createdBy: user.id, updatedBy: user.id, deleted: false } }
        : { opId: c.opId, status: 'rejected', reason: 'forbidden' })) });
    }
    if (path === '/sync/changes') {
      const cursor = Number(url.searchParams.get('cursor'));
      const records = this.records(user).filter((r) => Number(r.seq) > cursor);
      const body = { records, revoked: [], cursor: Math.max(cursor, ...records.map((r) => Number(r.seq))), hasMore: false };
      if (this.hold) {
        this.waiting++;
        await this.hold;
      }
      return json(200, body);
    }
    return json(404, {});
  };
}

function storage(): Storage {
  return Object.create({
    getItem(this: Record<string, string>, k: string) { return Object.hasOwn(this, k) ? this[k] : null; },
    setItem(this: Record<string, string>, k: string, v: string) { this[k] = String(v); },
    removeItem(this: Record<string, string>, k: string) { delete this[k]; },
  }) as Storage;
}

let server: Server;
let pages: Page[];
let opening: Page;

/** Otwiera kartę jak main.tsx. */
async function openPage(): Promise<Page> {
  vi.resetModules();
  const page = { reloaded: false, events: [] } as unknown as Page;
  opening = page;
  page.app = await import('../container');
  const session = page.app.session as unknown as { reload?: () => void; start(): Promise<void> };
  if ('reload' in session) session.reload = () => { page.reloaded = true; };
  pages.push(page);
  const start = (page.app as unknown as { startApp?: () => Promise<void> }).startApp;
  await (start ? start() : session.start());
  return page;
}

/** Karta po tym, co właśnie zrobiła aplikacja: jeśli się przeładowała — wczytana od nowa. */
const current = async (page: Page) => (page.reloaded ? openPage() : page);

async function login(page: Page, email: string): Promise<Page> {
  void page.app.session.login(email, 'haslo');
  await vi.waitFor(() => expect(page.reloaded || page.app.session.current.status === 'loggedIn').toBe(true));
  const p = await current(page);
  await p.app.scheduler.now();
  return p;
}

/** Tytuły notatek, które widzi osoba przed ekranem (nic — gdy karta pokazuje logowanie albo się przeładowuje). */
async function sees(page: Page): Promise<string[]> {
  if (page.reloaded || page.app.session.current.status !== 'loggedIn') return [];
  return (await page.app.repo.list('')).map((n) => n.title);
}

/** Przeglądarka zawiadamia pozostałe karty o zmianie w localStorage. */
const notifyTab = (page: Page) =>
  page.events.filter((e) => e.type === 'storage').forEach((e) => e.run({ key: 'mindspen.user' }));

/** Bazy w przeglądarce. */
const databases = () => Dexie.getDatabaseNames();

const settle = () => new Promise((r) => setTimeout(r, 50));

beforeEach(async () => {
  for (const name of await databases()) await Dexie.delete(name);
  server = new Server();
  pages = [];
  const listen = (type: string, run: (e: unknown) => void) => { opening.events.push({ type, run }); };
  vi.stubGlobal('localStorage', storage());
  vi.stubGlobal('sessionStorage', storage());
  vi.stubGlobal('window', { addEventListener: listen, removeEventListener: () => {} });
  vi.stubGlobal('document', { addEventListener: listen, removeEventListener: () => {}, visibilityState: 'visible' });
  vi.stubGlobal('location', { origin: 'http://localhost', reload: () => {} });
  vi.stubGlobal('history', { replaceState: () => {} });
  vi.stubGlobal('navigator', { userAgent: 'Chrome/1 Windows' });
  vi.stubGlobal('WebSocket', class { close() {} });
  vi.stubGlobal('fetch', (i: Request | string, o?: RequestInit) => server.fetch(i, o));
  vi.spyOn(console, 'warn').mockImplementation(() => {});
  vi.spyOn(console, 'error').mockImplementation(() => {});
});
afterEach(() => {
  pages.forEach((p) => p.app.scheduler.stop());
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

describe('zmiana osoby w tej samej przeglądarce', () => {
  it('zwykłe wylogowanie i zalogowanie innej osoby', async () => {
    let page = await login(await openPage(), 'anna@x');
    expect(await sees(page)).toEqual(['Sekret Anna']);
    await page.app.session.logout();
    page = await login(await current(page), 'jan@x');
    expect(await sees(page)).toEqual(['Sekret Jan']);
  });

  it('wylogowanie w trakcie synchronizacji: spóźniona odpowiedź serwera nie trafia do następnej osoby', async () => {
    let page = await login(await openPage(), 'anna@x');
    // Trwa pobieranie wszystkich notatek Anny (np. pierwsza synchronizacja)
    await page.app.db.meta.clear();
    let release = () => {};
    server.hold = new Promise((r) => (release = r));
    page.app.scheduler.request(0);
    await vi.waitFor(() => expect(server.waiting).toBe(1));
    await page.app.session.logout();
    server.hold = null;
    release();
    await settle();
    page = await login(await current(page), 'jan@x');
    expect(await sees(page)).toEqual(['Sekret Jan']);
  });

  it('druga karta otwarta na starym koncie nie dopisuje jego notatek nowej osobie', async () => {
    const first = await login(await openPage(), 'anna@x');
    const second = await openPage();
    await second.app.scheduler.now();
    await first.app.session.logout();
    const jan = await login(await current(first), 'jan@x');
    await second.app.scheduler.now(); // druga karta synchronizuje się dalej, zanim się dowie
    await settle();
    expect(await sees(jan)).toEqual(['Sekret Jan']);
    expect((await sees(second)).filter((t) => t !== 'Sekret Anna')).toEqual([]);
    notifyTab(second);
    expect(await sees(await current(second))).toEqual(['Sekret Jan']);
  });

  it('wylogowanie bez sieci: następne otwarcie nie loguje z powrotem', async () => {
    const page = await login(await openPage(), 'anna@x');
    server.offline = true;
    await page.app.session.logout();
    server.offline = false;
    const next = await openPage();
    await settle();
    expect(next.app.session.current.status).toBe('loggedOut');
    expect(await sees(next)).toEqual([]);
  });

  it('wygasła sesja: po ponownym otwarciu bez sieci notatek nie widać', async () => {
    const page = await login(await openPage(), 'anna@x');
    server.sessions.clear();
    await page.app.scheduler.now();
    await settle();
    server.offline = true;
    expect(await sees(await openPage())).toEqual([]);
  });

  it('wylogowanie bez sieci: ciasteczko zostaje unieważnione przy następnej okazji', async () => {
    const page = await login(await openPage(), 'anna@x');
    server.offline = true;
    await page.app.session.logout();
    expect(server.sessions.size).toBe(1);
    server.offline = false;
    await openPage();
    await vi.waitFor(() => expect(server.sessions.size).toBe(0));
  });

  it('ciasteczko innej osoby: karta nie używa jej tokenu, tylko przełącza się na nią', async () => {
    const page = await login(await openPage(), 'anna@x');
    await page.app.repo.createNote('Notatka Anny');
    const jan = await openPage();
    await server.fetch('http://localhost/api/v1/auth/login', { method: 'POST', body: JSON.stringify({ email: 'jan@x' }) });
    (await import('../api/client')).tokens.clear();
    await jan.app.scheduler.now();
    expect(server.pushed).toEqual([]); // zmiany Anny nie poszły na konto Jana
    expect(jan.reloaded).toBe(true);
    const next = await openPage();
    await next.app.scheduler.now();
    expect(await sees(next)).toEqual(['Sekret Jan']);
    expect(server.pushed).toEqual([]);
  });

  it('po wylogowaniu w przeglądarce nie zostaje nic poza ustawieniami', async () => {
    const page = await login(await openPage(), 'anna@x');
    localStorage.setItem('mindspen.theme', 'dark');
    localStorage.setItem('mindspen.filter', '{"kind":"notebook","id":"x"}');
    await page.app.session.logout();
    await openPage();
    await settle();
    expect(await databases()).toEqual([]);
    expect(Object.keys(localStorage)).toEqual(['mindspen.theme']);
  });
});

describe('wygaśnięcie sesji', () => {
  /** Anna pisze bez sieci, potem serwer kończy jej sesję. */
  async function expireWithUnsent() {
    const page = await login(await openPage(), 'anna@x');
    server.offline = true;
    const noteId = await page.app.repo.createNote('Napisane w pociągu');
    const file = { isImage: false, sha256: 'nowy', mimeType: 'text/plain', fileName: 'a.txt', size: 1, width: null, height: null, thumbnailSha256: null };
    await page.app.db.files.bulkPut(['nowy', 'pobrany'].map((sha256) => ({ sha256, data: new Blob(['x']), addedAt: 1 })));
    await page.app.db.uploads.put({ sha256: 'nowy', addedAt: 1 });
    await page.app.repo.addAttachment(noteId, null, file);
    await page.app.scheduler.now();
    server.offline = false;
    server.sessions.clear();
    await page.app.scheduler.now();
    await vi.waitFor(() => expect(page.reloaded).toBe(true));
    return openPage();
  }

  it('zostają tylko niewysłane zmiany, a ta sama osoba je odzyskuje', async () => {
    const page = await expireWithUnsent();
    expect(page.app.session.current).toEqual({ status: 'loggedOut', reason: 'expired' });
    expect(await sees(page)).toEqual([]);
    const { AppDb } = await import('../data/db');
    const left = new AppDb(`mindspen-${ANNA.id}`);
    expect((await left.notes.toArray()).map((n) => n.title)).toEqual([null]); // bez „Sekret Anna”
    expect(await left.outbox.count()).toBe(4); // notatka, linia, załącznik i jego linia
    expect(await left.files.toCollection().primaryKeys()).toEqual(['nowy']);
    expect(await left.uploads.count()).toBe(1);
    expect(await left.search.count()).toBe(1);
    left.close();
    server.accept = true;
    const anna = await login(page, 'anna@x');
    expect(server.pushed.map((p) => p.user)).toEqual(['Anna', 'Anna', 'Anna', 'Anna']);
    expect((await sees(anna)).sort()).toEqual(['Napisane w pociągu', 'Sekret Anna']);
  });

  it('gdy zaloguje się ktoś inny, niewysłane zmiany znikają i nie idą na jego konto', async () => {
    const jan = await login(await expireWithUnsent(), 'jan@x');
    await settle();
    expect(await sees(jan)).toEqual(['Sekret Jan']);
    expect(server.pushed).toEqual([]);
    expect(await databases()).toEqual([`mindspen-${JAN.id}`]);
  });

  it('druga karta, która wczytuje się w tej samej chwili, nie kasuje niewysłanych zmian', async () => {
    const page = await login(await openPage(), 'anna@x');
    server.offline = true;
    await page.app.repo.createNote('Napisane w pociągu');
    await page.app.scheduler.now();
    server.offline = false;
    server.sessions.clear();
    // Zniknięcie wpisu o zalogowanej osobie od razu przeładowuje drugą kartę
    let second: Promise<Page> | undefined;
    const remove = localStorage.removeItem.bind(localStorage);
    Object.getPrototypeOf(localStorage).removeItem = (k: string) => {
      remove(k);
      if (k === 'mindspen.user') second ??= openPage();
    };
    await page.app.scheduler.now();
    await vi.waitFor(() => expect(page.reloaded).toBe(true));
    await second;
    await settle();
    server.accept = true;
    const anna = await login(await openPage(), 'anna@x');
    expect((await sees(anna)).sort()).toEqual(['Napisane w pociągu', 'Sekret Anna']);
  });

  it('przerwane sprzątanie po wygaśnięciu kończy się przy następnym starcie', async () => {
    const page = await login(await openPage(), 'anna@x');
    page.app.scheduler.stop();
    page.app.db.close();
    // Karta zamknięta zaraz po rozpoczęciu: dane są jeszcze w całości
    localStorage.removeItem('mindspen.user');
    localStorage.setItem('mindspen.unsent', JSON.stringify({ id: ANNA.id, count: 0 }));
    expect(await databases()).toEqual([`mindspen-${ANNA.id}`]);
    await openPage();
    await settle();
    expect(await databases()).toEqual([]);
    expect(localStorage.getItem('mindspen.unsent')).toBeNull();
  });

  it('sesja przeterminowana offline: notatek nie widać, zanim serwer jej nie potwierdzi', async () => {
    await login(await openPage(), 'anna@x');
    localStorage.setItem('mindspen.sessionUntil', String(Date.now() - 1));
    const confirmed = await openPage(); // sieć jest i serwer nadal uznaje sesję
    expect(await sees(confirmed)).toEqual(['Sekret Anna']);
    localStorage.setItem('mindspen.sessionUntil', String(Date.now() - 1));
    server.offline = true;
    const page = await openPage();
    expect(await sees(page)).toEqual([]);
    expect(page.reloaded).toBe(true);
  });
});

describe('usunięcie wszystkich danych', () => {
  it('czyści serwer i przeglądarkę razem z niewysłanymi zmianami; osoba zostaje zalogowana, druga karta wczytuje się od nowa', async () => {
    const page = await login(await openPage(), 'anna@x');
    const second = await openPage();
    await second.app.scheduler.now();
    page.app.scheduler.stop();
    await page.app.repo.createNote('Jeszcze niewysłane');
    localStorage.setItem('mindspen.filter', '{"kind":"notebook","id":"x"}');
    await page.app.eraseEverything('haslo');
    expect([page.reloaded, second.reloaded]).toEqual([true, true]);

    const next = await openPage();
    await next.app.scheduler.now();
    expect(next.app.session.current.status).toBe('loggedIn');
    expect(await sees(next)).toEqual([]);
    expect((await next.app.repo.notebooks()).map((n) => [n.name, n.role])).toEqual([['Skrzynka', 'owner']]);
    expect(server.pushed).toEqual([]);
    expect(localStorage.getItem('mindspen.filter')).toBeNull();
  });

  it('złe hasło albo brak sieci: wszystko zostaje i synchronizacja działa dalej', async () => {
    const page = await login(await openPage(), 'anna@x');
    await expect(page.app.eraseEverything('zle')).rejects.toMatchObject({ code: 'validation_failed' });
    server.offline = true;
    await expect(page.app.eraseEverything('haslo')).rejects.toThrow();
    server.offline = false;
    expect(page.reloaded).toBe(false);
    expect(await sees(page)).toEqual(['Sekret Anna']);
    await page.app.repo.createNote('Nowa');
    await page.app.scheduler.now();
    expect(server.pushed.length).toBeGreaterThan(0);
  });
});

describe('aplikacja Windows (token w Menedżerze poświadczeń)', () => {
  let saved: string | null;

  beforeEach(() => {
    saved = null;
    vi.doMock('../platform', async (original) => ({
      ...(await original<typeof import('../platform')>()),
      isDesktop: true,
      CLIENT: 'desktop',
      serverUrl: () => 'http://localhost',
      refreshTokenStore: {
        load: async () => saved,
        save: async (t: string) => { saved = t; },
        clear: async () => { saved = null; },
      },
    }));
  });
  afterEach(() => vi.doUnmock('../platform'));

  it('zalogowanie przeżywa ponowne wczytanie, a po wylogowaniu następna osoba widzi tylko swoje', async () => {
    let page = await login(await openPage(), 'anna@x');
    expect(await sees(page)).toEqual(['Sekret Anna']);
    server.cookie = null; // aplikacja Windows nie korzysta z ciasteczka
    page = await openPage();
    await page.app.scheduler.now();
    expect(page.app.session.current.status).toBe('loggedIn');
    await page.app.session.logout();
    expect(saved).toBeNull();
    expect(server.sessions.size).toBe(0);
    expect(await databases()).toEqual([]);
    page = await login(await current(page), 'jan@x');
    expect(await sees(page)).toEqual(['Sekret Jan']);
  });
});

describe('stara, wspólna baza (sprzed 0.9.10)', () => {
  it('wymieszane notatki znikają, własne niewysłane zostają', async () => {
    const { AppDb } = await import('../data/db');
    const { LocalStore } = await import('../data/localStore');
    const { NotesRepo } = await import('../data/notesRepo');
    const old = new AppDb('mindspen');
    const store = new LocalStore(old, () => JAN.id);
    await store.putMany([...server.records(ANNA), ...server.records(JAN)]);
    await old.meta.put({ key: 'cursor', value: '9999' });
    await new NotesRepo(store, () => JAN.inboxNotebookId, () => {}, () => JAN.id).createNote('Jeszcze niewysłane');
    old.close();
    localStorage.setItem('mindspen.user', JSON.stringify(JAN));
    server.offline = true;
    const offline = await openPage();
    expect(await sees(offline)).toEqual(['Jeszcze niewysłane']);
    expect((await offline.app.repo.notebooks()).map((n) => n.role)).toEqual(['owner']);
    offline.app.scheduler.stop();

    server.offline = false;
    server.accept = true;
    // Serwer nie zna już tej sesji: strona pokazuje logowanie, a niewysłana notatka czeka na Jana
    await openPage();
    await vi.waitFor(() => expect(localStorage.getItem('mindspen.user')).toBeNull());
    await settle();
    const page = await login(await openPage(), 'jan@x');
    expect((await sees(page)).sort()).toEqual(['Jeszcze niewysłane', 'Sekret Jan']);
    expect(await databases()).toEqual([`mindspen-${JAN.id}`]);
  });
});
