import { useEffect, useState, type FormEvent } from 'react';
import { sendEmailCode } from '../api/account';
import { api } from '../api/client';
import { session } from '../container';
import { errorMessage } from './LoginScreen';
import { NewPasswordFields, usableNewPassword } from './NewPasswordFields';
import { navigate } from './router';

/**
 * Rejestracja z linku zaproszenia: https://…/register?invite=TOKEN. Jeśli link nie przyszedł mailem, adres trzeba
 * potwierdzić kodem z wiadomości — konto powstaje dopiero wtedy.
 */
export function RegisterScreen({ token }: { token: string }) {
  const [check, setCheck] = useState<'checking' | 'valid' | 'invalid' | 'offline'>('checking');
  /** Zaproszenie na konkretny adres — innego serwer nie przyjmie. */
  const [fixedEmail, setFixedEmail] = useState(false);
  const [confirmEmail, setConfirmEmail] = useState(false);
  /** Drugi krok: adres, na który poszedł kod. */
  const [codeSentTo, setCodeSentTo] = useState<string | null>(null);
  const [code, setCode] = useState('');
  const [info, setInfo] = useState<string | null>(null);
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [repeat, setRepeat] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    api.GET('/invites/check/{token}', { params: { path: { token } } }).then(
      (r) => {
        if (!r.data?.valid) return setCheck('invalid');
        setCheck('valid');
        setConfirmEmail(r.data.confirmEmail === true);
        if (r.data.email) {
          setEmail(r.data.email);
          setFixedEmail(true);
        }
      },
      () => setCheck('offline'),
    );
  }, [token]);

  const run = async (work: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    setInfo(null);
    try {
      await work();
    } catch (err) {
      setError(errorMessage(err));
    } finally {
      setBusy(false);
    }
  };
  const sendCode = async () => {
    await sendEmailCode(token, email.trim());
    setCodeSentTo(email.trim());
    setCode('');
  };
  const submit = (e: FormEvent) => {
    e.preventDefault();
    void run(() => (confirmEmail && codeSentTo === null ? sendCode()
      : session.register(token, email.trim(), password, name.trim(), confirmEmail ? code : null)));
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
        {check === 'valid' && codeSentTo !== null && (
          <>
            <p className="info">Wysłaliśmy kod na adres <b>{codeSentTo}</b>. Wpisz go, żeby założyć konto. Nie ma wiadomości? Zajrzyj do spamu.</p>
            <label>
              Kod z wiadomości (6 cyfr)
              <input className="code-input" inputMode="numeric" autoComplete="one-time-code" required autoFocus pattern="[0-9]{6}" value={code}
                onChange={(e) => setCode(e.target.value.replace(/\D/g, '').slice(0, 6))} />
            </label>
            {info && <p className="info" role="status">{info}</p>}
            {error && <p className="error" role="alert">{error}</p>}
            <button type="submit" className="primary" disabled={busy || code.length < 6}>{busy ? 'Chwileczkę…' : 'Załóż konto'}</button>
            <p className="hint">
              <button type="button" className="text-button" disabled={busy}
                onClick={() => void run(async () => { await sendCode(); setInfo('Wysłaliśmy nowy kod. Poprzedni już nie działa.'); })}>
                Wyślij kod ponownie
              </button>
              <button type="button" className="text-button" onClick={() => { setCodeSentTo(null); setError(null); }}>Zmień dane</button>
            </p>
          </>
        )}
        {check === 'valid' && codeSentTo === null && (
          <>
            <label>
              Imię
              <input autoComplete="given-name" required maxLength={100} value={name} onChange={(e) => setName(e.target.value)} />
            </label>
            <label>
              E-mail
              <input type="email" autoComplete="email" required readOnly={fixedEmail} value={email} onChange={(e) => setEmail(e.target.value)} />
            </label>
            <NewPasswordFields first value={password} repeat={repeat} onChange={setPassword} onRepeat={setRepeat} />
            {error && <p className="error" role="alert">{error}</p>}
            <button type="submit" className="primary" disabled={busy || !usableNewPassword(password, repeat)}>{busy ? 'Chwileczkę…' : confirmEmail ? 'Dalej' : 'Załóż konto'}</button>
          </>
        )}
        <p className="hint"><a href="/" onClick={(e) => { e.preventDefault(); navigate('/', true); }}>Mam już konto</a></p>
      </form>
    </main>
  );
}
