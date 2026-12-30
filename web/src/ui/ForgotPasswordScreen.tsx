import { useState, type FormEvent } from 'react';
import { requestPasswordReset } from '../api/account';
import { errorMessage } from './LoginScreen';

/** „Nie pamiętam hasła”: link do nowego hasła na adres konta. */
export function ForgotPasswordScreen({ initialEmail, onBack }: { initialEmail: string; onBack: () => void }) {
  const [email, setEmail] = useState(initialEmail);
  const [sentTo, setSentTo] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await requestPasswordReset(email.trim());
      setSentTo(email.trim());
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
        <h1>Nowe hasło</h1>
        {sentTo === null ? (
          <>
            <p className="info">Wyślemy Ci mailem link, z którego ustawisz nowe hasło.</p>
            <label>
              E-mail
              <input type="email" autoComplete="username" required autoFocus value={email} onChange={(e) => setEmail(e.target.value)} />
            </label>
            {error && <p className="error" role="alert">{error}</p>}
            <button type="submit" className="primary" disabled={busy}>{busy ? 'Wysyłam…' : 'Wyślij link'}</button>
          </>
        ) : (
          // Serwer nie mówi, czy takie konto jest — my też nie udajemy, że wiemy
          <p className="info" role="status">
            Jeśli jest konto z adresem <b>{sentTo}</b>, za chwilę przyjdzie wiadomość z linkiem. Link działa przez godzinę.
            Nie ma jej? Zajrzyj do spamu.
          </p>
        )}
        <p className="hint">
          {sentTo !== null && <button type="button" className="text-button" onClick={() => setSentTo(null)}>Wyślij ponownie</button>}
          <button type="button" className="text-button" onClick={onBack}>Wróć do logowania</button>
        </p>
      </form>
    </main>
  );
}
