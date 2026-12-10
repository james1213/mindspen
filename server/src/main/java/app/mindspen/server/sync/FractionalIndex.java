package app.mindspen.server.sync;

/**
 * Indeksy ułamkowe (base62, z częścią całkowitą) — port api/tools/fractional-index.mjs.
 * Wektory testowe: api/fixtures/fractional-index.json.
 */
public final class FractionalIndex {

    public static final String DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final char ZERO = DIGITS.charAt(0);
    private static final char MAX_DIGIT = DIGITS.charAt(DIGITS.length() - 1);
    private static final String SMALLEST_INTEGER = "A" + String.valueOf(ZERO).repeat(26);

    private FractionalIndex() {
    }

    /** Klucz ściśle pomiędzy a i b; null = brak sąsiada z tej strony. */
    public static String keyBetween(String a, String b) {
        if (a != null) validate(a);
        if (b != null) validate(b);
        if (a != null && b != null && a.compareTo(b) >= 0) throw new IllegalArgumentException(a + " >= " + b);

        if (a == null) {
            if (b == null) return "a" + ZERO;
            String ib = integerPart(b);
            String fb = b.substring(ib.length());
            if (ib.equals(SMALLEST_INTEGER)) return ib + midpoint("", fb);
            if (ib.compareTo(b) < 0) return ib;
            String res = decrementInteger(ib);
            if (res == null) throw new IllegalArgumentException("cannot decrement any more");
            return res;
        }
        if (b == null) {
            String ia = integerPart(a);
            String fa = a.substring(ia.length());
            String i = incrementInteger(ia);
            return i == null ? ia + midpoint(fa, null) : i;
        }
        String ia = integerPart(a);
        String fa = a.substring(ia.length());
        String ib = integerPart(b);
        String fb = b.substring(ib.length());
        if (ia.equals(ib)) return ia + midpoint(fa, fb);
        String i = incrementInteger(ia);
        if (i == null) throw new IllegalArgumentException("cannot increment any more");
        if (i.compareTo(b) < 0) return i;
        return ia + midpoint(fa, null);
    }

    public static void validate(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("empty order key");
        for (int i = 0; i < key.length(); i++) {
            if (DIGITS.indexOf(key.charAt(i)) < 0) throw new IllegalArgumentException("invalid character: " + key);
        }
        if (key.equals(SMALLEST_INTEGER)) throw new IllegalArgumentException("invalid order key: " + key);
        String i = integerPart(key);
        String f = key.substring(i.length());
        if (!f.isEmpty() && f.charAt(f.length() - 1) == ZERO) {
            throw new IllegalArgumentException("invalid order key: " + key);
        }
    }

    public static boolean isValid(String key) {
        try {
            validate(key);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String midpoint(String a, String b) {
        if (b != null && a.compareTo(b) >= 0) throw new IllegalArgumentException(a + " >= " + b);
        if (endsWithZero(a) || (b != null && endsWithZero(b))) throw new IllegalArgumentException("trailing zero");
        if (b != null) {
            int n = 0;
            while (n < b.length() && (n < a.length() ? a.charAt(n) : ZERO) == b.charAt(n)) n++;
            if (n > 0) return b.substring(0, n) + midpoint(a.substring(Math.min(n, a.length())), b.substring(n));
        }
        int digitA = a.isEmpty() ? 0 : DIGITS.indexOf(a.charAt(0));
        int digitB = b != null ? DIGITS.indexOf(b.charAt(0)) : DIGITS.length();
        if (digitB - digitA > 1) {
            return String.valueOf(DIGITS.charAt((int) Math.round(0.5 * (digitA + digitB))));
        }
        if (b != null && b.length() > 1) return b.substring(0, 1);
        return DIGITS.charAt(digitA) + midpoint(a.isEmpty() ? "" : a.substring(1), null);
    }

    private static boolean endsWithZero(String s) {
        return !s.isEmpty() && s.charAt(s.length() - 1) == ZERO;
    }

    private static int integerLength(char head) {
        if (head >= 'a' && head <= 'z') return head - 'a' + 2;
        if (head >= 'A' && head <= 'Z') return 'Z' - head + 2;
        throw new IllegalArgumentException("invalid order key head: " + head);
    }

    private static String integerPart(String key) {
        int len = integerLength(key.charAt(0));
        if (len > key.length()) throw new IllegalArgumentException("invalid order key: " + key);
        return key.substring(0, len);
    }

    private static void validateInteger(String i) {
        if (i.length() != integerLength(i.charAt(0))) throw new IllegalArgumentException("invalid integer part: " + i);
    }

    private static String incrementInteger(String x) {
        validateInteger(x);
        char head = x.charAt(0);
        StringBuilder digs = new StringBuilder(x.substring(1));
        boolean carry = true;
        for (int i = digs.length() - 1; carry && i >= 0; i--) {
            int d = DIGITS.indexOf(digs.charAt(i)) + 1;
            if (d == DIGITS.length()) {
                digs.setCharAt(i, ZERO);
            } else {
                digs.setCharAt(i, DIGITS.charAt(d));
                carry = false;
            }
        }
        if (carry) {
            if (head == 'Z') return "a" + ZERO;
            if (head == 'z') return null;
            char h = (char) (head + 1);
            if (h > 'a') digs.append(ZERO);
            else digs.setLength(digs.length() - 1);
            return h + digs.toString();
        }
        return head + digs.toString();
    }

    private static String decrementInteger(String x) {
        validateInteger(x);
        char head = x.charAt(0);
        StringBuilder digs = new StringBuilder(x.substring(1));
        boolean borrow = true;
        for (int i = digs.length() - 1; borrow && i >= 0; i--) {
            int d = DIGITS.indexOf(digs.charAt(i)) - 1;
            if (d == -1) {
                digs.setCharAt(i, MAX_DIGIT);
            } else {
                digs.setCharAt(i, DIGITS.charAt(d));
                borrow = false;
            }
        }
        if (borrow) {
            if (head == 'a') return "Z" + MAX_DIGIT;
            if (head == 'A') return null;
            char h = (char) (head - 1);
            if (h < 'Z') digs.append(MAX_DIGIT);
            else digs.setLength(digs.length() - 1);
            return h + digs.toString();
        }
        return head + digs.toString();
    }
}
