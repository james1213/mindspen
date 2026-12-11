import { API_BASE, type Tokens } from '../api/client';

/**
 * Powiadomienia na żywo — api/README.md, 6.4. Kanał niesie tylko informację „są zmiany”;
 * dane i tak idą przez /sync/changes. Token wysyłamy w pierwszej wiadomości, nie w adresie.
 */
export class SyncSocket {
  private ws: WebSocket | undefined;
  private ping: ReturnType<typeof setInterval> | undefined;
  private reconnect: ReturnType<typeof setTimeout> | undefined;
  private delay = 1_000;
  private active = false;

  constructor(
    private readonly tokens: Tokens,
    private readonly onChanged: (initial: boolean) => void,
  ) {}

  start() {
    if (this.active) return;
    this.active = true;
    void this.connect();
  }

  stop() {
    this.active = false;
    clearTimeout(this.reconnect);
    clearInterval(this.ping);
    this.ws?.close(1000);
    this.ws = undefined;
  }

  private async connect() {
    if (!this.active) return;
    let token: string | null;
    try {
      token = await this.tokens.get();
    } catch {
      return this.scheduleReconnect(); // offline
    }
    if (!token || !this.active) return; // brak sesji
    const url = API_BASE.replace(/^http/, 'ws') + '/sync/ws';
    const ws = new WebSocket(url);
    this.ws = ws;
    ws.onopen = () => ws.send(JSON.stringify({ type: 'auth', accessToken: token }));
    ws.onmessage = (ev) => {
      const msg = JSON.parse(String(ev.data)) as { type: string };
      if (msg.type === 'ready') {
        this.delay = 1_000;
        clearInterval(this.ping);
        this.ping = setInterval(() => ws.readyState === WebSocket.OPEN && ws.send('{"type":"ping"}'), 30_000);
        this.onChanged(true); // zmiany sprzed połączenia pobiera zwykły pull
      } else if (msg.type === 'changed') {
        this.onChanged(false);
      }
    };
    ws.onclose = (ev) => {
      clearInterval(this.ping);
      if (this.ws !== ws || !this.active) return;
      if (ev.code === 4401) this.tokens.clear(); // token nieważny — następne połączenie go odświeży
      this.scheduleReconnect();
    };
  }

  private scheduleReconnect() {
    if (!this.active) return;
    clearTimeout(this.reconnect);
    this.reconnect = setTimeout(() => void this.connect(), this.delay);
    this.delay = Math.min(this.delay * 2, 60_000);
  }
}
