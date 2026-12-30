import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import {
  addMember, addNoteMember, cancelInvite, changeMemberRole, changeNoteMemberRole, createInvite, listInvites, listMembers,
  listNoteMembers, removeMember, removeNoteMember,
  type Invite, type Member, type ShareRole,
} from '../api/family';
import { serverSendsMail } from '../api/account';
import { repo, scheduler, session } from '../container';
import { plural } from '../core/plural';
import { TRASH_DAYS, type NoteAccess, type NotebookItem } from '../data/notesRepo';
import type { NoteRecord } from '../data/records';
import { ApiError } from '../sync/syncEngine';
import { CloseIcon } from './icons';
import { Modal } from './Modal';
import { SendProgress, worthShowingProgress } from './SendProgress';

const ROLE_LABEL: Record<string, string> = { owner: 'właściciel', editor: 'może edytować', viewer: 'tylko czyta' };

function message(e: unknown, notFound = 'Nie znaleziono.'): string {
  if (e instanceof ApiError) {
    if (e.status === 404) return notFound;
    if (e.code === 'member_exists') return 'Ta osoba ma już dostęp.';
    if (e.status === 403) return 'Nie masz do tego uprawnień.';
    if (e.code === 'validation_failed') return 'Sprawdź wpisany adres e-mail.';
    return e.message;
  }
  return 'Brak połączenia z serwerem. Spróbuj ponownie.';
}

/** Nowy notatnik albo zmiana nazwy. */
export function NameDialog({ title, initial = '', onSave, onClose }: {
  title: string;
  initial?: string;
  onSave: (name: string) => Promise<void> | void;
  onClose: () => void;
}) {
  const [name, setName] = useState(initial);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!name.trim()) return;
    await onSave(name.trim());
    onClose();
  };
  return (
    <Modal title={title} onClose={onClose}>
      <form className="modal-body" onSubmit={submit}>
        <input aria-label="Nazwa notatnika" placeholder="np. Zakupy, Dom, Przepisy" maxLength={200} value={name}
          onChange={(e) => setName(e.target.value)} />
        <div className="modal-actions">
          <button type="button" onClick={onClose}>Anuluj</button>
          <button type="submit" className="primary" disabled={!name.trim()}>Zapisz</button>
        </div>
      </form>
    </Modal>
  );
}

/** Co stanie się z notatkami z usuwanych notatników. */
const notesFate = (from: string, count: number, trashNotes: boolean) => (trashNotes
  ? `Notatki z ${from} (${count}) trafią do kosza. Przez ${TRASH_DAYS} dni można je przywrócić. `
  : `Notatki z ${from} (${count}) zostaną przeniesione do Skrzynki. `);

/** Usunięcie notatnika (właściciel) albo opuszczenie cudzego. */
export function DeleteNotebookDialog({ item, onDone, onClose }: { item: NotebookItem; onDone: () => void; onClose: () => void }) {
  const [count, setCount] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [phase, setPhase] = useState<'ask' | 'working' | 'sending'>('ask');
  const [trashNotes, setTrashNotes] = useState(false);
  const owner = item.role === 'owner';
  useEffect(() => void repo.notebookNoteCounts([item.notebook.id]).then((c) => setCount(c.get(item.notebook.id)!)), [item]);
  const confirm = async () => {
    setError(null);
    setPhase('working');
    try {
      if (owner) {
        await repo.deleteNotebook(item.notebook.id, trashNotes);
        if (await worthShowingProgress()) {
          onDone();
          setPhase('sending');
          return;
        }
      } else {
        const me = session.user?.id;
        if (!me) return;
        await removeMember(item.notebook.id, me);
        scheduler.request(0); // serwer odbierze dostęp — synchronizacja usunie notatnik z tego urządzenia
      }
      onDone();
      onClose();
    } catch (e) {
      setPhase('ask');
      setError(message(e));
    }
  };
  if (phase === 'sending') {
    return (
      <Modal title={`Usuwanie notatnika „${item.name}”`} onClose={onClose}>
        <SendProgress label={`Notatki są już w ${trashNotes ? 'koszu' : 'Skrzynce'}. Zapisuję zmiany na serwerze…`} onClose={onClose} />
      </Modal>
    );
  }
  return (
    <Modal title={owner ? `Usunąć notatnik „${item.name}”?` : `Opuścić notatnik „${item.name}”?`} onClose={onClose}>
      <div className="modal-body">
        {owner ? (
          <>
            <p>
              {count === 0 && 'Notatnik jest pusty. '}
              {!!count && notesFate('tego notatnika', count, trashNotes)}
              {item.shared && 'Notatnik zniknie u wszystkich osób, którym go udostępniono.'}
            </p>
            {!!count && (
              <label className="check-row">
                <input type="checkbox" checked={trashNotes} disabled={phase !== 'ask'}
                  onChange={(e) => setTrashNotes(e.target.checked)} />
                Usuń też notatki
              </label>
            )}
          </>
        ) : (
          <p>Przestaniesz widzieć notatki z tego notatnika. Właściciel może udostępnić go ponownie.</p>
        )}
        {error && <p className="error">{error}</p>}
        <div className="modal-actions">
          <button type="button" onClick={onClose}>Anuluj</button>
          <button type="button" className="primary danger" onClick={confirm} disabled={phase !== 'ask'}>
            {phase === 'working' ? 'Usuwam…' : owner ? 'Usuń notatnik' : 'Opuść'}
          </button>
        </div>
      </div>
    </Modal>
  );
}

/** Usunięcie kilku własnych notatników naraz: wybór z listy i jedno potwierdzenie. */
export function DeleteNotebooksDialog({ items, onDone, onClose }: {
  items: NotebookItem[];
  onDone: (ids: string[]) => void;
  onClose: () => void;
}) {
  const [all] = useState(items); // lista z chwili otwarcia: usuwane notatniki nie znikają spod kursora
  const [counts, setCounts] = useState<Map<string, number> | null>(null);
  const [chosen, setChosen] = useState<ReadonlySet<string>>(new Set());
  const [trashNotes, setTrashNotes] = useState(false);
  const [phase, setPhase] = useState<'ask' | 'working' | 'sending'>('ask');
  const [error, setError] = useState<string | null>(null);
  useEffect(() => void repo.notebookNoteCounts(all.map((n) => n.notebook.id)).then(setCounts), [all]);

  const picked = all.filter((n) => chosen.has(n.notebook.id));
  const notes = picked.reduce((sum, n) => sum + (counts?.get(n.notebook.id) ?? 0), 0);
  const toggle = (id: string) => {
    const next = new Set(chosen);
    if (!next.delete(id)) next.add(id);
    setChosen(next);
  };
  const confirm = async () => {
    setError(null);
    setPhase('working');
    const ids = picked.map((n) => n.notebook.id);
    try {
      await repo.deleteNotebooks(ids, trashNotes);
      onDone(ids);
      if (await worthShowingProgress()) setPhase('sending');
      else onClose();
    } catch (e) {
      console.error('Usuwanie notatników nieudane', e);
      setPhase('ask');
      setError('Nie udało się usunąć notatników. Spróbuj ponownie.');
    }
  };

  if (phase === 'sending') {
    return (
      <Modal title="Usuwanie notatników" onClose={onClose}>
        <SendProgress label={`Notatki są już w ${trashNotes ? 'koszu' : 'Skrzynce'}. Zapisuję zmiany na serwerze…`} onClose={onClose} />
      </Modal>
    );
  }
  const everything = picked.length === all.length;
  return (
    <Modal title="Usuń kilka notatników" onClose={onClose}>
      <div className="modal-body">
        <div className="pick-head">
          <span className="muted" role="status">Zaznaczono {picked.length} z {all.length}</span>
          <button type="button" className="text-button" disabled={phase !== 'ask'}
            onClick={() => setChosen(new Set(everything ? [] : all.map((n) => n.notebook.id)))}>
            {everything ? 'Odznacz wszystkie' : 'Zaznacz wszystkie'}
          </button>
        </div>
        <ul className="pick-list">
          {all.map((n) => (
            <li key={n.notebook.id}>
              <label className="check-row">
                <input type="checkbox" checked={chosen.has(n.notebook.id)} disabled={phase !== 'ask'}
                  onChange={() => toggle(n.notebook.id)} />
                <span className="menu-label">{n.name}</span>
                <span className="muted">
                  {n.shared && 'udostępniony · '}{counts && plural(counts.get(n.notebook.id) ?? 0, 'notatka', 'notatki', 'notatek')}
                </span>
              </label>
            </li>
          ))}
        </ul>
        <label className="check-row">
          <input type="checkbox" checked={trashNotes} disabled={phase !== 'ask'} onChange={(e) => setTrashNotes(e.target.checked)} />
          Usuń też notatki
        </label>
        {picked.length > 0 && (
          <p>
            {notes > 0 ? notesFate('zaznaczonych notatników', notes, trashNotes) : 'W zaznaczonych notatnikach nie ma notatek. '}
            {picked.some((n) => n.shared) && 'Udostępnione notatniki znikną u wszystkich osób, które mają do nich dostęp.'}
          </p>
        )}
        {error && <p className="error">{error}</p>}
        <div className="modal-actions">
          <button type="button" onClick={onClose}>Anuluj</button>
          <button type="button" className="primary danger" onClick={confirm} disabled={phase !== 'ask' || picked.length === 0}>
            {phase === 'working' ? 'Usuwam…' : picked.length === 0 ? 'Usuń' : `Usuń ${plural(picked.length, 'notatnik', 'notatniki', 'notatników')}`}
          </button>
        </div>
      </div>
    </Modal>
  );
}

/** Udostępnianie notatnika: lista osób, role, dodawanie po adresie e-mail. */
export function ShareDialog({ item, onClose }: { item: NotebookItem; onClose: () => void }) {
  const id = item.notebook.id;
  return (
    <SharePeople title={`Udostępnij „${item.name}”`} owner={item.role === 'owner'} synced={item.synced} onClose={onClose}
      missing="Notatnik nie dotarł jeszcze na serwer — sprawdź połączenie i spróbuj za chwilę."
      list={() => listMembers(id)} add={(email, role) => addMember(id, email, role)}
      change={(userId, role) => changeMemberRole(id, userId, role)} remove={(userId) => removeMember(id, userId)}
      transfer="przekaż notatnik (zostanie właścicielem)">
      {item.role !== 'owner' && <p className="muted">Osoby może dodawać tylko właściciel notatnika.</p>}
    </SharePeople>
  );
}

/** Udostępnianie jednej notatki. Osoba, której ją udostępniono, widzi tu, kto ma dostęp, i może z niej zrezygnować. */
export function ShareNoteDialog({ note, title, access, notebook, onLeft, onClose }: {
  note: NoteRecord;
  title: string;
  access: NoteAccess;
  notebook: NotebookItem | undefined;
  /** Zrezygnowano z notatki — zniknie z tego konta. */
  onLeft: () => void;
  onClose: () => void;
}) {
  const [error, setError] = useState<string | null>(null);
  const leave = async () => {
    const me = session.user?.id;
    if (!me) return;
    try {
      await removeNoteMember(note.id, me);
      scheduler.request(0); // serwer odebrał dostęp — synchronizacja usunie notatkę z tego urządzenia
      onLeft();
    } catch (e) {
      setError(message(e));
    }
  };
  return (
    <SharePeople title={access.share ? `Udostępnij notatkę „${title}”` : `Kto ma dostęp do „${title}”`} owner={access.share}
      synced={note.version > 0} onClose={onClose}
      missing="Nie ma tej notatki na serwerze. Sprawdź połączenie i czy serwer jest zaktualizowany, potem spróbuj ponownie."
      list={() => listNoteMembers(note.id)} add={(email, role) => addNoteMember(note.id, email, role)}
      change={(userId, role) => changeNoteMemberRole(note.id, userId, role as ShareRole)}
      remove={(userId) => removeNoteMember(note.id, userId)}>
      {notebook?.shared && <p className="muted">Notatkę widzą też wszyscy, którym udostępniono notatnik „{notebook.name}”.</p>}
      {access.share && <p className="muted">Osoba, którą dodasz, zobaczy tylko tę notatkę, bez reszty notatnika. Nie może jej przenieść ani usunąć.</p>}
      {!access.share && !access.sharedWithMe && <p className="muted">Udostępniać może tylko właściciel notatnika.</p>}
      {access.sharedWithMe && (
        <button type="button" className="text-button danger" onClick={() => void leave()}>Usuń z moich notatek</button>
      )}
      {error && <p className="error">{error}</p>}
    </SharePeople>
  );
}

/** Lista osób z dostępem i formularz dodawania — wspólne dla notatnika i notatki. */
function SharePeople({ title, owner, synced, missing, list, add: addPerson, change, remove, transfer, children, onClose }: {
  title: string;
  /** Czy wolno mi zarządzać dostępem. */
  owner: boolean;
  synced: boolean;
  /** Komunikat, gdy serwer tego nie zna. */
  missing: string;
  list: () => Promise<Member[]>;
  add: (email: string, role: ShareRole) => Promise<Member>;
  change: (userId: string, role: ShareRole | 'owner') => Promise<Member>;
  remove: (userId: string) => Promise<void>;
  /** Opis przekazania własności; brak — nie da się przekazać. */
  transfer?: string;
  children?: ReactNode;
  onClose: () => void;
}) {
  const [members, setMembers] = useState<Member[] | null>(null);
  const [email, setEmail] = useState('');
  const [role, setRole] = useState<ShareRole>('editor');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const admin = session.user?.role === 'admin';

  const load = async () => {
    try {
      // Nowy notatnik albo notatka musi najpierw trafić na serwer
      if (!synced) await scheduler.now();
      setMembers(await list());
    } catch (e) {
      setError(message(e, missing));
    }
  };
  useEffect(() => void load(), []); // eslint-disable-line react-hooks/exhaustive-deps

  const add = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await addPerson(email, role);
      setEmail('');
      await load();
      scheduler.request(0);
    } catch (err) {
      setError(message(err, admin
        ? 'Nie ma konta z tym adresem. Najpierw wyślij tej osobie zaproszenie (menu konta → Zaproszenia).'
        : 'Nie ma konta z tym adresem. Poproś administratora o zaproszenie dla tej osoby.'));
    } finally {
      setBusy(false);
    }
  };
  const update = async (m: Member, value: string) => {
    setError(null);
    try {
      if (value === 'remove') await remove(m.userId);
      else await change(m.userId, value as ShareRole | 'owner');
      await load();
      scheduler.request(0);
    } catch (err) {
      setError(message(err));
    }
  };

  return (
    <Modal title={title} onClose={onClose} wide>
      <div className="modal-body">
        <ul className="member-list">
          {members === null && !error && <li className="muted">Wczytywanie…</li>}
          {members?.map((m) => (
            <li key={m.userId}>
              <span className="member-name">{m.displayName}<span className="muted"> · {m.email}</span></span>
              {owner && m.role !== 'owner' ? (
                <select aria-label={`Uprawnienia: ${m.displayName}`} value={m.role} onChange={(e) => void update(m, e.target.value)}>
                  <option value="editor">może edytować</option>
                  <option value="viewer">tylko czyta</option>
                  {transfer && <option value="owner">{transfer}</option>}
                  <option value="remove">usuń dostęp</option>
                </select>
              ) : (
                <span className="muted">{ROLE_LABEL[m.role]}</span>
              )}
            </li>
          ))}
        </ul>
        {owner && (
          <form className="share-form" onSubmit={add}>
            <input type="email" required placeholder="Adres e-mail osoby z kontem w Mind's Pen" aria-label="Adres e-mail"
              value={email} onChange={(e) => setEmail(e.target.value)} />
            <select aria-label="Uprawnienia" value={role} onChange={(e) => setRole(e.target.value as ShareRole)}>
              <option value="editor">może edytować</option>
              <option value="viewer">tylko czyta</option>
            </select>
            <button type="submit" className="primary" disabled={busy}>Dodaj</button>
          </form>
        )}
        {children}
        {error && <p className="error">{error}</p>}
      </div>
    </Modal>
  );
}

/** Zaproszenia (administrator): wysłanie mailem albo link do przekazania, lista, anulowanie. */
export function InvitesDialog({ onClose }: { onClose: () => void }) {
  const [invites, setInvites] = useState<Invite[] | null>(null);
  const [email, setEmail] = useState('');
  /** Serwer wysyła pocztę — wtedy zwykle wystarczy wpisać adres; link do skopiowania zostaje jako drugi sposób. */
  const [mail, setMail] = useState(false);
  const [busy, setBusy] = useState(false);
  const [sentTo, setSentTo] = useState<string | null>(null);
  const [link, setLink] = useState<string | null>(null);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = () => listInvites().then(setInvites, (e) => setError(message(e)));
  useEffect(() => {
    void load();
    void serverSendsMail().then(setMail, () => {});
  }, []);

  const create = async (send: boolean) => {
    setBusy(true);
    setError(null);
    setCopied(false);
    setLink(null);
    setSentTo(null);
    try {
      const { invite, url } = await createInvite(email || null, send);
      if (invite.mailedAt) setSentTo(invite.email ?? null);
      else setLink(url);
      if (send && !invite.mailedAt) setError('Nie udało się wysłać wiadomości. Skopiuj link i przekaż go samodzielnie.');
      setEmail('');
      await load();
    } catch (err) {
      setError(message(err));
    } finally {
      setBusy(false);
    }
  };
  const copy = async () => {
    if (!link) return;
    await navigator.clipboard.writeText(link);
    setCopied(true);
  };
  const status = (i: Invite) =>
    i.usedAt ? 'wykorzystane' : new Date(i.expiresAt) < new Date() ? 'wygasło'
      : `${i.mailedAt ? 'wysłane, ' : ''}ważne do ${new Date(i.expiresAt).toLocaleDateString('pl-PL')}`;

  return (
    <Modal title="Zaproszenia" onClose={onClose} wide>
      <div className="modal-body">
        <p className="muted">
          {mail ? 'Zaproszona osoba dostanie mailem link do założenia konta.'
            : 'Link z zaproszeniem pozwala założyć konto. Wyślij go, np. SMS-em albo w komunikatorze.'}
        </p>
        <form className="share-form" onSubmit={(e) => { e.preventDefault(); void create(mail); }}>
          <input type="email" placeholder={mail ? 'E-mail osoby' : 'E-mail osoby (opcjonalnie — wtedy tylko na ten adres)'} aria-label="E-mail"
            required={mail} value={email} onChange={(e) => setEmail(e.target.value)} />
          <button type="submit" className="primary" disabled={busy}>{mail ? 'Wyślij zaproszenie' : 'Utwórz link'}</button>
        </form>
        {mail && (
          <p className="hint invite-by-link">
            Wolisz przekazać je w komunikatorze?
            <button type="button" className="text-button" disabled={busy} onClick={() => void create(false)}>Utwórz link</button>
          </p>
        )}
        {sentTo && <p role="status">Zaproszenie wysłane na <b>{sentTo}</b>.</p>}
        {link && (
          <div className="invite-link">
            <code>{link}</code>
            <button type="button" className="primary" onClick={copy}>{copied ? 'Skopiowano' : 'Kopiuj'}</button>
          </div>
        )}
        {error && <p className="error">{error}</p>}
        <ul className="member-list">
          {invites?.map((i) => (
            <li key={i.id}>
              <span className="member-name">{i.email ?? 'dowolny adres'}<span className="muted"> · {status(i)}</span></span>
              {!i.usedAt && new Date(i.expiresAt) > new Date() && (
                <button type="button" className="icon-button" title="Anuluj zaproszenie" aria-label="Anuluj zaproszenie"
                  onClick={() => void cancelInvite(i.id).then(load, (e) => setError(message(e)))}>
                  <CloseIcon size={16} />
                </button>
              )}
            </li>
          ))}
          {invites?.length === 0 && <li className="muted">Nie ma jeszcze zaproszeń.</li>}
        </ul>
      </div>
    </Modal>
  );
}
