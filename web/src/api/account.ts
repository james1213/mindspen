import { api, unwrap } from './client';

/** Usuwa na serwerze wszystkie własne notatki i notatniki tej osoby (api/README.md, rozdział 3). Bez cofania. */
export async function eraseMyData(password: string): Promise<void> {
  unwrap(await api.POST('/me/erase', { body: { password } }));
}
