import { useEffect, useState, type FormEvent } from 'react';
import { api } from '../api/client';
import { session } from '../container';
import { errorMessage } from './LoginScreen';
import { navigate } from './router';

/** Rejestracja z linku zaproszenia: https://…/register?invite=TOKEN */
export function RegisterScreen({ token }: { token: string }) {
  const [check, setCheck] = useState<'checking' | 'valid' | 'invalid' | 'offline'>('checking');
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.GET('/invites/check/{token}', { params: { path: { token } } }).then(
      (r) => {
        if (!r.data?.valid) return setCheck('invalid');
        setCheck('valid');
        if (r.data.email) setEmail(r.data.email);
      },
      () => setCheck('offline'),
    );
  }, [token]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await session.register(token, email.trim(), password, name.trim());
      navigate('/', true);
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
        <h1>Witaj w Mind's Pen</h1>
        {check === 'checking' && <p className="info">Sprawdzam zaproszenie…</p>}
        {check === 'invalid' && (
          <p className="error">To zaproszenie jest nieważne albo zostało już wykorzystane. Poproś o nowe.</p>
        )}
        {check === 'offline' && <p className="error">{errorMessage(null)}</p>}
        {check === 'valid' && (
          <>
            <label>
              Imię
              <input autoComplete="given-name" required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
            </label>
            <label>
              E-mail
              <input type="email" autoComplete="email" required value={email} onChange={(e) => setEmail(e.target.value)} />
            </label>
            <label>
              Hasło (co najmniej 10 znaków)
              <input type="password" autoComplete="new-password" required minLength={10} maxLength={200} value={password}
                onChange={(e) => setPassword(e.target.value)} />
            </label>
            {error && <p className="error" role="alert">{error}</p>}
            <button type="submit" className="primary" disabled={busy}>{busy ? 'Zakładanie konta…' : 'Załóż konto'}</button>
          </>
        )}
        <p className="hint"><a href="/" onClick={(e) => { e.preventDefault(); navigate('/', true); }}>Mam już konto</a></p>
      </form>
    </main>
  );
}
