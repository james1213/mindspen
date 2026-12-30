import { useEffect, useState, type FormEvent } from 'react';
import { changePassword, createPasswordReset, createUser, listUsers } from '../api/account';
import type { User } from '../api/client';
import { session } from '../container';
import { ApiError } from '../sync/syncEngine';
import { PlusIcon } from './icons';
import { Modal } from './Modal';
import { NewPasswordFields, usableNewPassword } from './NewPasswordFields';

function message(e: unknown): string {
  if (!(e instanceof ApiError)) return 'Brak połączenia z serwerem. Spróbuj ponownie.';
  if (e.status === 403) return 'Nie masz do tego uprawnień.';
  if (e.status === 404 || e.status === 405) return 'Serwer jest w starszej wersji i jeszcze tego nie potrafi. Zaktualizuj go i spróbuj ponownie.';
  return e.message;
}

/** Zmiana własnego hasła. */
export function ChangePasswordDialog({ onClose }: { onClose: () => void }) {
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [repeat, setRepeat] = useState('');
  const [phase, setPhase] = useState<'ask' | 'working' | 'done'>('ask');
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setPhase('working');
    setError(null);
    try {
      await changePassword(current, next);
      setPhase('done');
    } catch (err) {
      setPhase('ask');
      setError(err instanceof ApiError && err.code === 'validation_failed' ? 'Obecne hasło jest nieprawidłowe.' : message(err));
    }
  };

  if (phase === 'done') {
    return (
      <Modal title="Hasło zmienione" onClose={onClose}>
        <div className="modal-body">
          <p>Na tym urządzeniu nic się nie zmienia. Na pozostałych trzeba będzie zalogować się nowym hasłem.</p>
          <div className="modal-actions"><button type="button" className="primary" onClick={onClose}>Gotowe</button></div>
        </div>
      </Modal>
    );
  }
  return (
    <Modal title="Zmień hasło" onClose={onClose}>
      <form className="modal-body" onSubmit={submit}>
        <label className="field">
          Obecne hasło
          <input type="password" autoComplete="current-password" value={current} onChange={(e) => setCurrent(e.target.value)} />
        </label>
        <NewPasswordFields value={next} repeat={repeat} onChange={setNext} onRepeat={setRepeat} />
        {/* Menedżer haseł przeglądarki rozpoznaje konto po adresie */}
        <input type="email" autoComplete="username" value={session.user?.email ?? ''} readOnly hidden />
        <p className="muted">Pozostałe urządzenia zostaną wylogowane.</p>
        {error && <p className="error" role="alert">{error}</p>}
        <div className="modal-actions">
          <button type="button" onClick={onClose}>Anuluj</button>
          <button type="submit" className="primary" disabled={phase === 'working' || !current || !usableNewPassword(next, repeat)}>
            {phase === 'working' ? 'Zmieniam…' : 'Zmień hasło'}
          </button>
        </div>
      </form>
    </Modal>
  );
}

/** Nowe konto od ręki (administrator): bez zaproszenia, serwer nic nie wysyła. */
function AddUserForm({ onAdded, onCancel }: { onAdded: (u: User) => void; onCancel: () => void }) {
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [repeat, setRepeat] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onAdded(await createUser(name.trim(), email.trim(), password));
    } catch (err) {
      setError(err instanceof ApiError && err.code === 'email_taken' ? 'Konto z tym adresem e-mail już istnieje.'
        : err instanceof ApiError && err.code === 'validation_failed' ? 'Sprawdź nazwę i adres e-mail.' : message(err));
      setBusy(false);
    }
  };
  return (
    <form className="add-user" onSubmit={submit}>
      <label className="field">
        Nazwa użytkownika
        <input required autoFocus maxLength={100} autoComplete="off" value={name} onChange={(e) => setName(e.target.value)} />
      </label>
      <label className="field">
        E-mail (do logowania)
        <input type="email" required maxLength={254} autoComplete="off" value={email} onChange={(e) => setEmail(e.target.value)} />
      </label>
      <NewPasswordFields first value={password} repeat={repeat} onChange={setPassword} onRepeat={setRepeat} />
      {error && <p className="error" role="alert">{error}</p>}
      <div className="modal-actions">
        <button type="button" onClick={onCancel}>Anuluj</button>
        <button type="submit" className="primary" disabled={busy || !name.trim() || !email.trim() || !usableNewPassword(password, repeat)}>
          {busy ? 'Dodaję…' : 'Dodaj użytkownika'}
        </button>
      </div>
    </form>
  );
}

/** Konta (administrator): dodanie nowego i link do ustawienia nowego hasła dla osoby, która zapomniała starego. */
export function UsersDialog({ onClose }: { onClose: () => void }) {
  const [users, setUsers] = useState<User[] | null>(null);
  const [link, setLink] = useState<{ userId: string; url: string; expiresAt: string } | null>(null);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const [added, setAdded] = useState<User | null>(null);
  const load = () => listUsers().then(setUsers, (e) => setError(message(e)));
  useEffect(() => void load(), []);

  const create = async (userId: string) => {
    setError(null);
    setCopied(false);
    try {
      setLink({ userId, ...(await createPasswordReset(userId)) });
    } catch (e) {
      setError(message(e));
    }
  };
  const copy = async (url: string) => {
    await navigator.clipboard.writeText(url);
    setCopied(true);
  };

  return (
    <Modal title="Użytkownicy" onClose={onClose} wide>
      <div className="modal-body">
        {adding ? (
          <AddUserForm onCancel={() => setAdding(false)} onAdded={(u) => { setAdding(false); setAdded(u); void load(); }} />
        ) : (
          <button type="button" className="primary add-user-button" onClick={() => { setAdding(true); setAdded(null); }}>
            <PlusIcon size={16} /> Dodaj użytkownika
          </button>
        )}
        {added && (
          <p role="status">
            Konto <b>{added.displayName}</b> jest gotowe. Loguje się adresem <b>{added.email}</b> i hasłem, które trzeba tej osobie przekazać.
          </p>
        )}
        <p className="muted">
          Gdy ktoś zapomni hasła, utwórz dla niego link i wyślij go, np. SMS-em albo w komunikatorze. Z linku ustawi nowe hasło
          bez podawania starego. Wysyłaj go tylko tej osobie: kto ma link, ten przejmie konto.
        </p>
        {error && <p className="error" role="alert">{error}</p>}
        {!users && !error && <p className="muted">Wczytuję…</p>}
        <ul className="member-list">
          {users?.map((u) => (
            <li key={u.id} className="user-row">
              <span className="member-name">
                {u.displayName}
                <span className="muted"> · {u.email}{u.role === 'admin' && ' · administrator'}</span>
              </span>
              <button type="button" className="text-button" onClick={() => void create(u.id)}>
                {link?.userId === u.id ? 'Nowy link' : 'Link do zmiany hasła'}
              </button>
              {link?.userId === u.id && (
                <div className="user-link">
                  <div className="invite-link">
                    <code>{link.url}</code>
                    <button type="button" className="primary" onClick={() => void copy(link.url)}>{copied ? 'Skopiowano' : 'Kopiuj'}</button>
                  </div>
                  <p className="muted">
                    Działa raz, do {new Date(link.expiresAt).toLocaleString('pl-PL', { dateStyle: 'medium', timeStyle: 'short' })}.
                    Wcześniejszy link przestał działać. Po ustawieniu hasła wszystkie urządzenia tej osoby zostaną wylogowane.
                  </p>
                </div>
              )}
            </li>
          ))}
        </ul>
      </div>
    </Modal>
  );
}
