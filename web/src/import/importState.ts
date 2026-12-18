/*
 * Czy trwa import. Lista notatek nie przelicza się wtedy po każdej paczce (przy tysiącach notatek
 * to ona spowalniała import), tylko raz na końcu.
 */

let running = false;
const listeners = new Set<() => void>();

export const importState = {
  get: () => running,
  set(value: boolean) {
    if (running === value) return;
    running = value;
    listeners.forEach((l) => l());
  },
  subscribe(listener: () => void) {
    listeners.add(listener);
    return () => listeners.delete(listener);
  },
};
