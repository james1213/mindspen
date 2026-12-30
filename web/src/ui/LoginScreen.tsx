import { useEffect, useState, type FormEvent } from 'react';
import { serverSendsMail } from '../api/account';
import { session } from '../container';
import { waitingUnsent } from '../data/userData';
import { changeServer, isDesktop, normalizeServerUrl, serverUrl } from '../platform';
import { ApiError } from '../sync/syncEngine';
import { APP_VERSION } from '../version';
import { ForgotPasswordScreen } from './ForgotPasswordScreen';
import { navigate } from './router';

export function errorMessage(e: unknown): string {
  if (e instanceof ApiError) {
    switch (e.code) {
      case 'invalid_credentials': return 'Nieprawidłowy e-mail lub hasło.';
      case 'rate_limited': return 'Za dużo prób. Spróbuj ponownie za kilka minut.';
      case 'invite_invalid': return 'To zaproszenie jest nieważne albo zostało już wykorzystane.';
      case 'email_taken': return 'Konto z tym adresem e-mail już istnieje — zaloguj się.';
      case 'email_code_invalid': return 'Kod jest nieprawidłowy albo wygasł. Sprawdź najnowszą wiadomość albo wyślij kod ponownie.';
      case 'mail_failed': return 'Nie udało się wysłać wiadomości na ten adres. Sprawdź go i spróbuj ponownie.';
      case 'mail_disabled': return 'Ten serwer nie wysyła poczty. Poproś administratora o link.';
      case 'validation_failed': return 'Sprawdź wpisane dane (hasło musi mieć co najmniej 10 znaków).';
    }
    return e.status >= 500 ? 'Serwer jest chwilowo niedostępny. Spróbuj za chwilę.' : e.message;
  }
  return 'Brak połączenia z serwerem. Sprawdź internet i spróbuj ponownie.';
}

export function LoginScreen({ expired }: { expired: boolean }) {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [unsent] = useState(waitingUnsent);
  const [forgot, setForgot] = useState(false);
  const [mail, setMail] = useState<boolean | null>(null);
  useEffect(() => void serverSendsMail().then(setMail, () => setMail(null)), []);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await session.login(email.trim(), password);
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  if (forgot) return <ForgotPasswordScreen initialEmail={email} onBack={() => setForgot(false)} />;
  return (
    <main className="auth">
      <form className="auth-card" onSubmit={submit}>
        <img src="/icon.svg" alt="" width={56} height={56} />
        <h1>Mind's Pen</h1>
        {expired && <p className="info">Sesja wygasła — zaloguj się ponownie. Notatki są na serwerze i wrócą po zalogowaniu.</p>}
        {unsent !== null && unsent.count > 0 && (
          <p className="info">
            Na tym urządzeniu czekają zmiany, których nie udało się wysłać ({unsent.count}). Wyślą się po zalogowaniu
            na to samo konto; jeśli zaloguje się ktoś inny, zostaną usunięte.
          </p>
        )}
        <label>
          E-mail
          <input type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} />
        </label>
        <label>
          Hasło
          <input type="password" autoComplete="current-password" required value={password}
            onChange={(e) => setPassword(e.target.value)} />
        </label>
        {error && <p className="error" role="alert">{error}</p>}
        <button type="submit" className="primary" disabled={busy}>{busy ? 'Logowanie…' : 'Zaloguj się'}</button>
        {mail && <p className="hint"><button type="button" className="text-button" onClick={() => setForgot(true)}>Nie pamiętam hasła</button></p>}
        {isDesktop ? <DesktopOptions /> : <p className="hint">Konto zakłada się z linku z zaproszeniem od administratora.</p>}
        {mail === false && <p className="hint">Nie pamiętasz hasła? Poproś administratora o link do jego zmiany.</p>}
        <p className="hint version">Wersja {APP_VERSION}</p>
      </form>
    </main>
  );
}

/** Aplikacja Windows: adres serwera i zaproszenie wpisuje się tutaj (w przeglądarce wynikają z adresu strony). */
function DesktopOptions() {
  const [open, setOpen] = useState<'server' | 'invite' | null>(null);
  const [value, setValue] = useState('');
  const [error, setError] = useState<string | null>(null);
  const show = (what: 'server' | 'invite') => {
    setOpen(what);
    setValue(what === 'server' ? serverUrl() : '');
    setError(null);
  };
  const save = () => {
    if (open === 'invite') {
      // Cały link z zaproszenia albo sam kod
      const token = /[?&]invite=([^&\s]+)/.exec(value)?.[1] ?? value.trim();
      if (token) navigate(`/register?invite=${token}`);
      return;
    }
    const url = normalizeServerUrl(value);
    if (url) changeServer(url);
    else setError('To nie wygląda na adres serwera, np. mindspen.com.');
  };
  if (!open) {
    return (
      <p className="hint">
        <button type="button" className="text-button" onClick={() => show('invite')}>Mam zaproszenie</button>
        <button type="button" className="text-button" onClick={() => show('server')} title="Zmień adres serwera">
          Serwer: {new URL(serverUrl()).host}
        </button>
      </p>
    );
  }
  return (
    <>
      <label>
        {open === 'server' ? 'Adres serwera' : 'Link lub kod zaproszenia'}
        <input autoFocus value={value} onChange={(e) => setValue(e.target.value)} spellCheck={false}
          onKeyDown={(e) => {
            if (e.key !== 'Enter') return;
            e.preventDefault();
            save();
          }} />
      </label>
      {error && <p className="error" role="alert">{error}</p>}
      <p className="hint">
        <button type="button" className="text-button" onClick={() => setOpen(null)}>Anuluj</button>
        <button type="button" className="text-button" onClick={save}>{open === 'server' ? 'Zapisz' : 'Dalej'}</button>
      </p>
    </>
  );
}
