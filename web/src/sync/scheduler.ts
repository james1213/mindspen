import { withLock } from '../api/client';
import { ApiError, type SyncEngine, type SyncProgress } from './syncEngine';

export type SyncStatus = 'idle' | 'syncing' | 'offline';

/**
 * Kiedy synchronizować (api/README.md, 6.3 p. 4): ~1 s po zmianie, po odzyskaniu sieci, przy starcie,
 * po powrocie do karty, co 5 minut i po powiadomieniu z WebSocketu. Jedna synchronizacja naraz
 * we wszystkich kartach (Web Locks).
 */
export class SyncScheduler {
  private timer: ReturnType<typeof setTimeout> | undefined;
  private running: Promise<void> | undefined;
  private again = false;
  private retryDelay = 5_000;
  private statusValue: SyncStatus = 'idle';
  private progressValue: SyncProgress | null = null;
  private listeners = new Set<() => void>();
  private stopFns: (() => void)[] = [];

  constructor(
    private readonly engine: SyncEngine,
    private readonly canSync: () => boolean,
    /** Po udanej synchronizacji (np. czyszczenie starego kosza). */
    private readonly afterSync: () => void = () => {},
  ) {
    engine.onProgress = (p) => {
      this.progressValue = p;
      this.notify();
    };
  }

  get status() {
    return this.statusValue;
  }

  subscribe = (l: () => void) => {
    this.listeners.add(l);
    return () => this.listeners.delete(l);
  };

  getSnapshot = () => this.statusValue;

  /** Postęp trwającej synchronizacji; null — nic nie trwa albo jeszcze nie wiadomo, ile tego jest. */
  getProgress = () => this.progressValue;

  start() {
    this.stop();
    const online = () => this.request(0);
    const visible = () => document.visibilityState === 'visible' && this.request(0);
    window.addEventListener('online', online);
    document.addEventListener('visibilitychange', visible);
    const interval = setInterval(() => this.request(0), 5 * 60_000);
    this.stopFns.push(
      () => window.removeEventListener('online', online),
      () => document.removeEventListener('visibilitychange', visible),
      () => clearInterval(interval),
    );
    this.request(0);
  }

  stop() {
    this.stopFns.forEach((f) => f());
    this.stopFns = [];
    clearTimeout(this.timer);
  }

  /** Synchronizacja za `delay` ms (kolejne prośby w tym czasie łączą się w jedną). */
  request(delay = 1_000) {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => void this.run(), delay);
  }

  /** Synchronizuje od razu i czeka na koniec (np. przed wylogowaniem). */
  async now(): Promise<void> {
    clearTimeout(this.timer);
    await this.running; // trwająca mogła zacząć się przed ostatnią zmianą
    await this.run();
  }

  private async run(): Promise<void> {
    if (!this.canSync()) return;
    if (this.running) {
      this.again = true;
      return;
    }
    this.running = this.syncOnce().finally(() => {
      this.running = undefined;
      if (this.again) {
        this.again = false;
        this.request(0);
      }
    });
    await this.running;
  }

  private async syncOnce(): Promise<void> {
    this.setStatus('syncing');
    try {
      await withLock('mindspen-sync', () => this.engine.sync());
      this.retryDelay = 5_000;
      this.setStatus('idle');
      this.afterSync();
    } catch (e) {
      // Sieć albo serwer niedostępne — spróbujemy ponownie (z rosnącym odstępem do 5 min)
      if (!(e instanceof ApiError) || e.status >= 500 || e.status === 429) {
        this.setStatus('offline');
        this.request(this.retryDelay);
        this.retryDelay = Math.min(this.retryDelay * 2, 5 * 60_000);
      } else {
        console.error('Synchronizacja nieudana', e);
        this.setStatus('idle');
      }
    }
  }

  private setStatus(s: SyncStatus) {
    if (s === this.statusValue) return;
    this.statusValue = s;
    this.progressValue = null;
    this.notify();
  }

  private notify() {
    this.listeners.forEach((l) => l());
  }
}
