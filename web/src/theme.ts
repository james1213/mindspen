/* Motyw kolorystyczny — zapamiętany w tej przeglądarce (każde urządzenie może mieć inny). */

export type Theme = 'system' | 'light' | 'dark' | 'graphite' | 'sepia' | 'black';

export const THEMES: { id: Theme; name: string; hint: string; colors: [string, string, string] }[] = [
  { id: 'system', name: 'Zgodny z systemem', hint: 'Jasny albo ciemny — tak jak w ustawieniach komputera/telefonu', colors: ['#f7faf9', '#131a18', '#2e6b5e'] },
  { id: 'light', name: 'Jasny', hint: 'Zawsze jasny', colors: ['#ffffff', '#f7faf9', '#2e6b5e'] },
  { id: 'dark', name: 'Ciemny', hint: 'Zawsze ciemny', colors: ['#1a2320', '#131a18', '#7cc4b1'] },
  { id: 'graphite', name: 'Grafitowy', hint: 'Ciemny, neutralne szarości z fioletowym akcentem', colors: ['#262626', '#141414', '#8390ff'] },
  { id: 'sepia', name: 'Sepia', hint: 'Ciepły papier, łagodny dla oczu wieczorem', colors: ['#fbf6ea', '#f4ecd8', '#8a5a2b'] },
  { id: 'black', name: 'Czarny', hint: 'Prawdziwa czerń — oszczędza baterię na ekranach OLED', colors: ['#0b0f0e', '#000000', '#7cc4b1'] },
];

const KEY = 'mindspen.theme';
const listeners = new Set<() => void>();

export function getTheme(): Theme {
  const t = localStorage.getItem(KEY) as Theme | null;
  return THEMES.some((x) => x.id === t) ? t! : 'system';
}

/** Ustawia atrybut data-theme na <html> i kolor paska przeglądarki / aplikacji zainstalowanej. */
export function applyTheme(theme: Theme = getTheme()) {
  const root = document.documentElement;
  if (theme === 'system') delete root.dataset.theme;
  else root.dataset.theme = theme;
  const bg = getComputedStyle(root).getPropertyValue('--panel').trim();
  document.querySelector('meta[name="theme-color"]')?.setAttribute('content', bg || '#2e6b5e');
}

export function setTheme(theme: Theme) {
  localStorage.setItem(KEY, theme);
  applyTheme(theme);
  listeners.forEach((l) => l());
}

export function subscribeTheme(l: () => void) {
  listeners.add(l);
  return () => listeners.delete(l);
}

/** Start: motyw od razu, zmiana systemu (dla „zgodny z systemem”) i zmiana w innej karcie. */
export function initTheme() {
  applyTheme();
  matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => applyTheme());
  window.addEventListener('storage', (e) => {
    if (e.key === KEY) {
      applyTheme();
      listeners.forEach((l) => l());
    }
  });
}
