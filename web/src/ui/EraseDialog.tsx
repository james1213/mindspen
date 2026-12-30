import { useEffect, useState, type FormEvent } from 'react';
import { eraseEverything, repo, session } from '../container';
import { plural } from '../core/plural';
import type { NotebookItem } from '../data/notesRepo';
import { ApiError } from '../sync/syncEngine';
import { Modal } from './Modal';

function message(e: unknown): string {
  if (!(e instanceof ApiError)) return 'Brak połączenia z serwerem. Spróbuj ponownie.';
  if (e.code === 'validation_failed') return 'Nieprawidłowe hasło.';
  if (e.code === 'rate_limited') return 'Za dużo prób. Spróbuj ponownie za kilka minut.';
  if (e.status === 404) return 'Serwer jest w starszej wersji i jeszcze tego nie potrafi. Zaktualizuj go i spróbuj ponownie.';
  return e.message;
}

/** Usunięcie na zawsze wszystkich własnych notatek i notatników; potwierdzenie hasłem, bo nie da się tego cofnąć. */
export function EraseDialog({ notebooks, onExport, onClose }: {
  notebooks: NotebookItem[];
  onExport: () => void;
  onClose: () => void;
}) {
  const [own] = useState(() => notebooks.filter((n) => n.role === 'owner'));
  const [notes, setNotes] = useState<number | null>(null);
  const [password, setPassword] = useState('');
  const [working, setWorking] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useEffect(() => {
    void repo.notebookNoteCounts(own.map((n) => n.notebook.id)).then((c) => setNotes([...c.values()].reduce((a, b) => a + b, 0)));
  }, [own]);

  const regular = own.filter((n) => n.notebook.kind !== 'inbox').length;
  const shared = own.filter((n) => n.shared).map((n) => `„${n.name}”`);
  const foreign = notebooks.some((n) => n.role !== 'owner');
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setWorking(true);
    setError(null);
    try {
      await eraseEverything(password); // po powodzeniu strona wczytuje się od nowa
    } catch (err) {
      setWorking(false);
      setError(message(err));
    }
  };

  return (
    <Modal title="Usunąć wszystkie notatki i notatniki?" onClose={working ? () => {} : onClose}>
      <form className="modal-body" onSubmit={submit}>
        <p>
          Usuniesz na zawsze {notes === null ? 'wszystkie notatki' : <b>{plural(notes, 'notatkę', 'notatki', 'notatek')}</b>}
          {regular > 0 && <> i <b>{plural(regular, 'notatnik', 'notatniki', 'notatników')}</b></>}, razem z koszem, zdjęciami
          i plikami — z serwera i ze wszystkich urządzeń. <b>Tego nie da się cofnąć.</b>
        </p>
        {shared.length > 0 && <p>Udostępnione notatniki znikną też u innych osób: {shared.join(', ')}.</p>}
        <p className="muted">Zostanie konto z pustą Skrzynką{foreign && ' i notatniki, które udostępnili Ci inni'}.</p>
        <p>
          <button type="button" className="text-button" onClick={onExport} disabled={working}>Najpierw zrób kopię (eksport)…</button>
        </p>
        <label className="field">
          Hasło do konta, żeby potwierdzić
          <input type="password" autoComplete="current-password" value={password} disabled={working}
            onChange={(e) => setPassword(e.target.value)} />
        </label>
        {/* Menedżer haseł przeglądarki rozpoznaje konto po adresie */}
        <input type="email" autoComplete="username" value={session.user?.email ?? ''} readOnly hidden />
        {error && <p className="error" role="alert">{error}</p>}
        <div className="modal-actions">
          <button type="button" onClick={onClose} disabled={working}>Anuluj</button>
          <button type="submit" className="primary danger" disabled={working || password.length === 0}>
            {working ? 'Usuwam…' : 'Usuń wszystko na zawsze'}
          </button>
        </div>
      </form>
    </Modal>
  );
}
