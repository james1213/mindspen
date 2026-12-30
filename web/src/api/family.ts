import { api, unwrap } from './client';
import type { components } from './schema';

/* Udostępnianie notatników i zaproszenia — REST poza synchronizacją (api/openapi.yaml). */

export type Member = components['schemas']['Member'];
export type Invite = components['schemas']['Invite'];
export type ShareRole = 'editor' | 'viewer';

export async function listMembers(notebookId: string): Promise<Member[]> {
  return unwrap(await api.GET('/notebooks/{notebookId}/members', { params: { path: { notebookId } } }));
}

export async function addMember(notebookId: string, email: string, role: ShareRole): Promise<Member> {
  return unwrap(await api.POST('/notebooks/{notebookId}/members', {
    params: { path: { notebookId } }, body: { email: email.trim(), role },
  }));
}

export async function changeMemberRole(notebookId: string, userId: string, role: ShareRole | 'owner'): Promise<Member> {
  return unwrap(await api.PATCH('/notebooks/{notebookId}/members/{userId}', {
    params: { path: { notebookId, userId } }, body: { role },
  }));
}

/** Usunięcie członka (właściciel) albo opuszczenie notatnika (sam członek). */
export async function removeMember(notebookId: string, userId: string): Promise<void> {
  unwrap(await api.DELETE('/notebooks/{notebookId}/members/{userId}', { params: { path: { notebookId, userId } } }));
}

export async function listInvites(): Promise<Invite[]> {
  return unwrap(await api.GET('/invites'));
}

/** `sendMail` — serwer wysyła zaproszenie na `email`; jeśli się nie uda, `invite.mailedAt` jest puste i zostaje link. */
export async function createInvite(email: string | null, sendMail = false): Promise<{ invite: Invite; url: string }> {
  const r = unwrap(await api.POST('/invites', { body: { email: email?.trim() || null, expiresInDays: 14, sendMail } }));
  return { invite: r.invite, url: r.url };
}

export async function cancelInvite(inviteId: string): Promise<void> {
  unwrap(await api.DELETE('/invites/{inviteId}', { params: { path: { inviteId } } }));
}

/* Pojedyncza notatka: te same operacje co dla notatnika, ale bez przekazywania własności. */

export async function listNoteMembers(noteId: string): Promise<Member[]> {
  return unwrap(await api.GET('/notes/{noteId}/members', { params: { path: { noteId } } }));
}

export async function addNoteMember(noteId: string, email: string, role: ShareRole): Promise<Member> {
  return unwrap(await api.POST('/notes/{noteId}/members', { params: { path: { noteId } }, body: { email: email.trim(), role } }));
}

export async function changeNoteMemberRole(noteId: string, userId: string, role: ShareRole): Promise<Member> {
  return unwrap(await api.PATCH('/notes/{noteId}/members/{userId}', { params: { path: { noteId, userId } }, body: { role } }));
}

/** Odebranie dostępu (właściciel) albo rezygnacja z notatki (sama ta osoba). */
export async function removeNoteMember(noteId: string, userId: string): Promise<void> {
  unwrap(await api.DELETE('/notes/{noteId}/members/{userId}', { params: { path: { noteId, userId } } }));
}
