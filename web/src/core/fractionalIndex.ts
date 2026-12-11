// Kopia implementacji referencyjnej api/tools/fractional-index.mjs (zgodność pilnuje test na fixtures).
// Implementacja referencyjna indeksów ułamkowych (fractional indexing) z częścią całkowitą,
// alfabet base62. Algorytm za: David Greenspan, "Implementing Fractional Indexing"
// oraz biblioteką rocicorp/fractional-indexing (CC0).
//
// Klucz = część całkowita + część ułamkowa.
// Część całkowita: pierwszy znak ("głowa") określa jej długość:
//   'a'..'z' -> 2..27 znaków (liczby dodatnie rosnąco), 'A'..'Z' -> 27..2 znaków (ujemne).
// Część ułamkowa nie może kończyć się cyfrą '0'.
// Klucze porównuje się bajt po bajcie (kolejność ASCII: 0-9 < A-Z < a-z).

export const DIGITS: string = '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz';
const ZERO = DIGITS[0];
const SMALLEST_INTEGER = 'A' + ZERO.repeat(26);

export class OrderKeyError extends Error {}

function midpoint(a: string, b: string | null): string {
  if (b !== null && a >= b) throw new OrderKeyError(`${a} >= ${b}`);
  if (a.endsWith(ZERO) || (b !== null && b.endsWith(ZERO))) throw new OrderKeyError('trailing zero');
  if (b !== null) {
    // wspólny prefiks (a dopełniane zerami)
    let n = 0;
    while ((a[n] ?? ZERO) === b[n]) n++;
    if (n > 0) return b.slice(0, n) + midpoint(a.slice(n), b.slice(n));
  }
  const digitA = a ? DIGITS.indexOf(a[0]) : 0;
  const digitB = b !== null ? DIGITS.indexOf(b[0]) : DIGITS.length;
  if (digitB - digitA > 1) {
    return DIGITS[Math.round(0.5 * (digitA + digitB))];
  }
  if (b !== null && b.length > 1) return b.slice(0, 1);
  return DIGITS[digitA] + midpoint(a.slice(1), null);
}

function integerLength(head: string): number {
  if (head >= 'a' && head <= 'z') return head.charCodeAt(0) - 'a'.charCodeAt(0) + 2;
  if (head >= 'A' && head <= 'Z') return 'Z'.charCodeAt(0) - head.charCodeAt(0) + 2;
  throw new OrderKeyError(`invalid order key head: ${head}`);
}

function validateInteger(int: string): void {
  if (int.length !== integerLength(int[0])) throw new OrderKeyError(`invalid integer part: ${int}`);
}

function integerPart(key: string): string {
  const len = integerLength(key[0]);
  if (len > key.length) throw new OrderKeyError(`invalid order key: ${key}`);
  return key.slice(0, len);
}

export function validateOrderKey(key: string): void {
  if (typeof key !== 'string' || key.length === 0) throw new OrderKeyError('empty order key');
  for (const ch of key) {
    if (!DIGITS.includes(ch)) throw new OrderKeyError(`invalid character in order key: ${key}`);
  }
  if (key === SMALLEST_INTEGER) throw new OrderKeyError(`invalid order key: ${key}`);
  const i = integerPart(key);
  const f = key.slice(i.length);
  if (f.endsWith(ZERO)) throw new OrderKeyError(`invalid order key: ${key}`);
}

function incrementInteger(x: string): string | null {
  validateInteger(x);
  const head = x[0];
  const digs = x.slice(1).split('');
  let carry = true;
  for (let i = digs.length - 1; carry && i >= 0; i--) {
    const d = DIGITS.indexOf(digs[i]) + 1;
    if (d === DIGITS.length) {
      digs[i] = ZERO;
    } else {
      digs[i] = DIGITS[d];
      carry = false;
    }
  }
  if (carry) {
    if (head === 'Z') return 'a' + ZERO;
    if (head === 'z') return null;
    const h = String.fromCharCode(head.charCodeAt(0) + 1);
    if (h > 'a') digs.push(ZERO);
    else digs.pop();
    return h + digs.join('');
  }
  return head + digs.join('');
}

function decrementInteger(x: string): string | null {
  validateInteger(x);
  const head = x[0];
  const digs = x.slice(1).split('');
  const maxDigit = DIGITS[DIGITS.length - 1];
  let borrow = true;
  for (let i = digs.length - 1; borrow && i >= 0; i--) {
    const d = DIGITS.indexOf(digs[i]) - 1;
    if (d === -1) {
      digs[i] = maxDigit;
    } else {
      digs[i] = DIGITS[d];
      borrow = false;
    }
  }
  if (borrow) {
    if (head === 'a') return 'Z' + maxDigit;
    if (head === 'A') return null;
    const h = String.fromCharCode(head.charCodeAt(0) - 1);
    if (h < 'Z') digs.push(maxDigit);
    else digs.pop();
    return h + digs.join('');
  }
  return head + digs.join('');
}

/**
 * Zwraca klucz ściśle pomiędzy a i b (a < wynik < b).
 * a = null oznacza "przed pierwszym", b = null oznacza "za ostatnim".
 */
export function keyBetween(a: string | null, b: string | null): string {
  if (a !== null) validateOrderKey(a);
  if (b !== null) validateOrderKey(b);
  if (a !== null && b !== null && a >= b) throw new OrderKeyError(`${a} >= ${b}`);

  if (a === null) {
    if (b === null) return 'a' + ZERO;
    const ib = integerPart(b);
    const fb = b.slice(ib.length);
    if (ib === SMALLEST_INTEGER) return ib + midpoint('', fb);
    if (ib < b) return ib;
    const res = decrementInteger(ib);
    if (res === null) throw new OrderKeyError('cannot decrement any more');
    return res;
  }

  if (b === null) {
    const ia = integerPart(a);
    const fa = a.slice(ia.length);
    const i = incrementInteger(ia);
    return i === null ? ia + midpoint(fa, null) : i;
  }

  const ia = integerPart(a);
  const fa = a.slice(ia.length);
  const ib = integerPart(b);
  const fb = b.slice(ib.length);
  if (ia === ib) return ia + midpoint(fa, fb);
  const i = incrementInteger(ia);
  if (i === null) throw new OrderKeyError('cannot increment any more');
  if (i < b) return i;
  return ia + midpoint(fa, null);
}
