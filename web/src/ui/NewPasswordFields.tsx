/** Wymóg serwera (api/openapi.yaml, Password). */
const MIN = 10;

export const usableNewPassword = (value: string, repeat: string) => value.length >= MIN && value === repeat;

/** Hasło wpisywane dwa razy, z podpowiedzią, czego brakuje. `first` — hasło do nowego konta, a nie zmiana starego. */
export function NewPasswordFields({ value, repeat, onChange, onRepeat, first = false }: {
  value: string;
  repeat: string;
  onChange: (v: string) => void;
  onRepeat: (v: string) => void;
  first?: boolean;
}) {
  const problem = value.length > 0 && value.length < MIN ? `Hasło jest za krótkie — potrzeba co najmniej ${MIN} znaków.`
    : repeat.length > 0 && repeat !== value ? 'Hasła się różnią.' : null;
  return (
    <>
      <label className="field">
        {first ? 'Hasło' : 'Nowe hasło'} (co najmniej {MIN} znaków)
        <input type="password" autoComplete="new-password" required maxLength={200} value={value} onChange={(e) => onChange(e.target.value)} />
      </label>
      <label className="field">
        {first ? 'Powtórz hasło' : 'Powtórz nowe hasło'}
        <input type="password" autoComplete="new-password" required maxLength={200} value={repeat} onChange={(e) => onRepeat(e.target.value)} />
      </label>
      {problem && <p className="hint" role="status">{problem}</p>}
    </>
  );
}
