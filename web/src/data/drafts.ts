import { uuidv7 } from '../core/ids';
import type { NotesRepo } from './notesRepo';
import type { Mark } from './records';

/*
 * Zapis przy nagłym wyjściu (zamknięcie karty, wyłączenie przeglądarki). Zapis do IndexedDB jest asynchroniczny
 * i zamykana karta może go nie dokończyć, dlatego niezapisany tekst trafia równocześnie do localStorage (zapis
 * natychmiastowy). Po udanym zapisie do bazy kopia znika; jeśli karta nie zdążyła — tekst wraca przy następnym starcie.
 * Kopia należy do jednej osoby (jej id w kluczu) i nigdy nie trafia do notatek innej.
 */

export type Draft =
  | { noteId: string; blockId: string; text: string; marks: Mark[] }
  | { noteId: string; title: string };

/** Miejsce, w którym się pisze (edytor, pole tytułu). */
export interface DraftSource {
  /** Zmiany, których może jeszcze nie być w bazie. */
  drafts(): Draft[];
  /** Zapisuje je od razu; kończy się, gdy są w bazie. */
  save(): Promise<unknown>;
}

const PREFIX = 'mindspen.unsaved.';
/** Zapisy z chwili wyjścia też przesuwają `editedAt` notatki — tyle różnicy nie oznacza nowszej zmiany. */
const TOLERANCE_MS = 5_000;
/** Osobny wpis dla każdej karty; bez zalogowanej osoby kopie nie powstają. */
let key: string | undefined;
const sources = new Set<DraftSource>();

export function addDraftSource(source: DraftSource): () => void {
  sources.add(source);
  return () => sources.delete(source);
}

/** Zapisuje wszystko, co jeszcze czeka na przerwę w pisaniu. */
export async function saveDrafts(): Promise<void> {
  const mine = key;
  const drafts = [...sources].flatMap((s) => s.drafts());
  if (!mine || drafts.length === 0) return;
  const copy = JSON.stringify({ at: Date.now(), drafts });
  try {
    localStorage.setItem(mine, copy);
  } catch {
    // brak miejsca w localStorage — zostaje zwykły zapis do bazy
  }
  await Promise.all([...sources].map((s) => s.save()));
  if (localStorage.getItem(mine) === copy) localStorage.removeItem(mine);
}

/** Zapis przy schowaniu i zamknięciu karty (`pagehide` — gdy przeglądarka nie zgłosi `visibilitychange`). */
export function saveDraftsOnLeave() {
  const save = () => void saveDrafts().catch((e) => console.error('Zapis nieudany', e));
  document.addEventListener('visibilitychange', () => document.visibilityState === 'hidden' && save());
  window.addEventListener('pagehide', save);
}

const draftKeys = (userId = '') => Object.keys(localStorage).filter((k) => k.startsWith(PREFIX + (userId && `${userId}.`)));

/** Wylogowanie: od tej chwili żadnych kopii. */
export function stopDrafts() {
  key = undefined;
}

/** Usuwa kopie wszystkich poza wymienionymi osobami. */
export function clearDrafts(exceptUsers: string[] = []) {
  const keep = new Set(exceptUsers.flatMap(draftKeys));
  draftKeys().filter((k) => !keep.has(k)).forEach((k) => localStorage.removeItem(k));
}

/** Start aplikacji: dopisuje do bazy tekst tej osoby, którego zamykana karta nie zdążyła zapisać. */
export async function recoverDrafts(repo: NotesRepo, userId: string): Promise<void> {
  key = `${PREFIX}${userId}.${uuidv7()}`;
  for (const k of draftKeys(userId)) {
    try {
      const { at, drafts } = JSON.parse(localStorage.getItem(k)!) as { at: number; drafts: Draft[] };
      const newer = new Set<string>();
      for (const noteId of new Set(drafts.map((d) => d.noteId))) {
        const note = await repo.note(noteId);
        // Notatki już nie ma albo zmieniono ją później (np. w innej karcie) — kopia jest nieaktualna
        if (!note || Date.parse(note.editedAt) > at + TOLERANCE_MS) newer.add(noteId);
      }
      for (const d of drafts) {
        if (newer.has(d.noteId)) continue;
        if ('title' in d) await repo.setTitle(d.noteId, d.title);
        else if (await hasOtherText(repo, d)) await repo.updateText(d.noteId, d.blockId, d.text, d.marks);
      }
    } catch (e) {
      console.warn('Nie udało się odtworzyć niezapisanego tekstu', e);
    }
    localStorage.removeItem(k);
  }
}

async function hasOtherText(repo: NotesRepo, d: Extract<Draft, { blockId: string }>): Promise<boolean> {
  const block = (await repo.blocks(d.noteId)).find((b) => b.id === d.blockId);
  return !!block && (block.text !== d.text || JSON.stringify(block.marks) !== JSON.stringify(d.marks));
}
