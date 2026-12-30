import { api, unwrap, type User } from './client';

/* Hasło, konta (administrator) i dane konta — REST poza synchronizacją (api/openapi.yaml). */

/** Zmiana własnego hasła; kończy wszystkie inne sesje (urządzenia). */
export async function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  unwrap(await api.POST('/me/password', { body: { currentPassword, newPassword } }));
}

/** Wszystkie konta (administrator). */
export async function listUsers(): Promise<User[]> {
  return unwrap(await api.GET('/users'));
}

/** Jednorazowy link do ustawienia nowego hasła bez podawania starego (administrator). */
export async function createPasswordReset(userId: string): Promise<{ url: string; expiresAt: string }> {
  return unwrap(await api.POST('/users/{userId}/password-reset', { params: { path: { userId } } }));
}

/** Czy link jest ważny i czyje hasło ustawi. */
export async function checkPasswordReset(token: string): Promise<{ valid: boolean; email?: string | null }> {
  return unwrap(await api.POST('/auth/password-reset/check', { body: { token } }));
}

export async function resetPassword(token: string, newPassword: string): Promise<void> {
  unwrap(await api.POST('/auth/password-reset', { body: { token, newPassword } }));
}

/** Usuwa na serwerze wszystkie własne notatki i notatniki tej osoby (api/README.md, rozdział 3). Bez cofania. */
export async function eraseMyData(password: string): Promise<void> {
  unwrap(await api.POST('/me/erase', { body: { password } }));
}
