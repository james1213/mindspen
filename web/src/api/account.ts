import { api, unwrap, type User } from './client';

/* Hasło, konta (administrator) i dane konta — REST poza synchronizacją (api/openapi.yaml). */

/** Czy serwer wysyła pocztę (zaproszenia, „Nie pamiętam hasła”); starszy serwer tego nie mówi, czyli nie. */
export async function serverSendsMail(): Promise<boolean> {
  return unwrap(await api.GET('/health')).mail === true;
}

/** „Nie pamiętam hasła”: link na adres konta. Serwer nie zdradza, czy takie konto istnieje. */
export async function requestPasswordReset(email: string): Promise<void> {
  unwrap(await api.POST('/auth/password-reset/request', { body: { email } }));
}

/** Wysyła kod, który trzeba podać przy zakładaniu konta. */
export async function sendEmailCode(inviteToken: string, email: string): Promise<void> {
  unwrap(await api.POST('/auth/register/code', { body: { inviteToken, email } }));
}

/** Zmiana własnego hasła; kończy wszystkie inne sesje (urządzenia). */
export async function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  unwrap(await api.POST('/me/password', { body: { currentPassword, newPassword } }));
}

/** Wszystkie konta (administrator). */
export async function listUsers(): Promise<User[]> {
  return unwrap(await api.GET('/users'));
}

/** Zakłada konto od ręki, bez zaproszenia i bez wysyłania poczty (administrator). */
export async function createUser(displayName: string, email: string, password: string): Promise<User> {
  return unwrap(await api.POST('/users', { body: { displayName, email, password } }));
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
