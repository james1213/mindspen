import { useState, type FormEvent } from 'react';
import { session } from '../container';
import { ApiError } from '../sync/syncEngine';
import { APP_VERSION } from '../version';

export function errorMessage(e: unknown): string {
  if (e instanceof ApiError) {
    switch (e.code) {
      case 'invalid_credentials': return 'Nieprawidłowy e-mail lub hasło.';
      case 'rate_limited': return 'Za dużo prób. Spróbuj ponownie za kilka minut.';
      case 'invite_invalid': return 'To zaproszenie jest nieważne albo zostało już wykorzystane.';
      case 'email_taken': return 'Konto z tym adresem e-mail już istnieje — zaloguj się.';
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

  return (
    <main className="auth">
      <form className="auth-card" onSubmit={submit}>
        <img src="/icon.svg" alt="" width={56} height={56} />
        <h1>Mind's Pen</h1>
        {expired && <p className="info">Sesja wygasła — zaloguj się ponownie. Notatki z tej przeglądarki są bezpieczne.</p>}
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
        <p className="hint">Konto zakłada się z linku z zaproszeniem od administratora.</p>
        <p className="hint version">Wersja {APP_VERSION}</p>
      </form>
    </main>
  );
}
