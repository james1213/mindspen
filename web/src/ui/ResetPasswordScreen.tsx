import { useEffect, useState, type FormEvent } from 'react';
import { checkPasswordReset, resetPassword } from '../api/account';
import { ApiError } from '../sync/syncEngine';
import { errorMessage } from './LoginScreen';
import { NewPasswordFields, usableNewPassword } from './NewPasswordFields';
import { navigate } from './router';

/**
 * Konto, którego hasło właśnie ustawiono (tylko w tej karcie). Jeśli było zalogowane w tej przeglądarce, jego sesja
 * się kończy i strona wczytuje się od nowa — ma dalej pokazać potwierdzenie, a nie „link jest nieważny”.
 */
const DONE_KEY = 'mindspen.resetDone';
const INVALID = 'Ten link jest nieważny albo został już wykorzystany. Poproś o nowy na ekranie logowania („Nie pamiętam hasła”) albo u administratora.';

/**
 * Nowe hasło z linku (z wiadomości albo od administratora): https://…/reset#TOKEN. Token jest po „#”, więc przeglądarka nie wysyła go
 * w adresie strony. Działa też, gdy w tej przeglądarce jest zalogowany ktoś inny — jego sesji nie rusza.
 */
export function ResetPasswordScreen() {
  const [token] = useState(() => location.hash.slice(1));
  const [doneBefore] = useState(() => (token ? null : sessionStorage.getItem(DONE_KEY)));
  const [check, setCheck] = useState<'checking' | 'valid' | 'invalid' | 'offline' | 'done'>(doneBefore ? 'done' : 'checking');
  const [email, setEmail] = useState(doneBefore ?? '');
  const [password, setPassword] = useState('');
  const [repeat, setRepeat] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    // Nowszy link wklejony w tej samej karcie zmienia tylko część po „#” — strona sama by się nie wczytała
    const reload = () => location.reload();
    window.addEventListener('hashchange', reload);
    return () => window.removeEventListener('hashchange', reload);
  }, []);
  useEffect(() => {
    if (doneBefore) return;
    checkPasswordReset(token).then(
      (r) => {
        setEmail(r.email ?? '');
        setCheck(r.valid ? 'valid' : 'invalid');
      },
      (e) => setCheck(e instanceof ApiError && e.code === 'validation_failed' ? 'invalid' : 'offline'),
    );
  }, [token, doneBefore]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await resetPassword(token, password);
      sessionStorage.setItem(DONE_KEY, email);
      history.replaceState(null, '', '/reset'); // zużyty token nie zostaje w adresie
      setCheck('done');
    } catch (err) {
      if (err instanceof ApiError && err.code === 'reset_invalid') setCheck('invalid');
      else setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };
  const open = () => {
    sessionStorage.removeItem(DONE_KEY);
    navigate('/', true);
  };

  return (
    <main className="auth">
      <form className="auth-card" onSubmit={submit}>
        <img src="/icon.svg" alt="" width={56} height={56} />
        <h1>{check === 'done' ? 'Hasło zmienione' : 'Nowe hasło'}</h1>
        {check === 'checking' && <p className="info">Sprawdzam link…</p>}
        {check === 'invalid' && <p className="error">{INVALID}</p>}
        {check === 'offline' && <p className="error">{errorMessage(null)}</p>}
        {check === 'valid' && (
          <>
            <p className="info">Konto: <b>{email}</b></p>
            <input type="email" autoComplete="username" value={email} readOnly hidden />
            <NewPasswordFields value={password} repeat={repeat} onChange={setPassword} onRepeat={setRepeat} />
            <p className="hint">Wszystkie urządzenia zalogowane na to konto zostaną wylogowane.</p>
            {error && <p className="error" role="alert">{error}</p>}
            <button type="submit" className="primary" disabled={busy || !usableNewPassword(password, repeat)}>
              {busy ? 'Zapisuję…' : 'Ustaw hasło'}
            </button>
          </>
        )}
        {check === 'done' && (
          <>
            <p className="info">Zaloguj się nowym hasłem na konto <b>{email}</b> — tutaj i na pozostałych urządzeniach.</p>
            <button type="button" className="primary" onClick={open}>Przejdź do aplikacji</button>
          </>
        )}
        {(check === 'invalid' || check === 'offline') && (
          <p className="hint"><a href="/" onClick={(e) => { e.preventDefault(); open(); }}>Przejdź do aplikacji</a></p>
        )}
      </form>
    </main>
  );
}
