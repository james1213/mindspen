import type { NoteSharing } from '../data/notesRepo';
import { UsersIcon } from './icons';

/** Ikona udostępnienia: ta sama przy notatnikach i notatkach; po najechaniu — komu albo przez kogo. */
export function SharedBadge({ label }: { label: string }) {
  return <span className="shared-badge" title={label} role="img" aria-label={label}><UsersIcon size={15} /></span>;
}

export const describeSharing = (s: NoteSharing) => (s.mine ? `Udostępnia: ${s.ownerName}` : `Udostępniona: ${s.people.join(', ')}`);
