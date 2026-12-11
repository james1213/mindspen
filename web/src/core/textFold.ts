/**
 * Ujednolicenie tekstu do wyszukiwania: małe litery, bez znaków diakrytycznych.
 * „ł” nie rozkłada się w Unicode na „l” + znak, więc mapujemy je ręcznie („Żółty” → „zolty”).
 * Ta sama reguła co w aplikacji na Androida (TextFold.kt).
 */
const SPECIAL: Record<string, string> = { ł: 'l', ø: 'o', đ: 'd', ß: 'ss', æ: 'ae', œ: 'oe' };

export function fold(text: string): string {
  return text
    .toLowerCase()
    .normalize('NFD')
    .replace(/\p{Mn}/gu, '')
    .replace(/[łøđßæœ]/g, (ch) => SPECIAL[ch]);
}

/** Słowa do indeksu wyszukiwania (po ujednoliceniu, bez powtórzeń). */
export function words(text: string): string[] {
  return [...new Set(fold(text).split(/[^\p{L}\p{N}]+/u).filter((w) => w.length > 0))];
}
