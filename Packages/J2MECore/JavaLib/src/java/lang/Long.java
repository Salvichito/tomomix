package java.lang;
public final class Long {
    private final long v;
    public Long(long v) { this.v = v; }
    public long longValue() { return v; }
    public int hashCode() { return (int) (v ^ (v >>> 32)); }
    public boolean equals(Object o) { return o instanceof Long && ((Long) o).v == v; }
    public String toString() { return toString(v); }
    public static String toString(long i) { return toString(i, 10); }
    public static String toString(long i, int radix) {
        if (i == 0) return "0";
        char[] c = new char[66]; int p = 66; boolean neg = i < 0;
        if (!neg) i = -i;
        while (i != 0) { int d = (int) -(i % radix); c[--p] = (char) (d < 10 ? '0' + d : 'a' + d - 10); i /= radix; }
        if (neg) c[--p] = '-';
        return new String(c, p, 66 - p);
    }
    public static long parseLong(String s) { return parseLong(s, 10); }
    public static long parseLong(String s, int radix) {
        if (s == null || s.length() == 0) throw new NumberFormatException();
        int i = 0; boolean neg = false;
        if (s.charAt(0) == '-') { neg = true; i = 1; } else if (s.charAt(0) == '+') i = 1;
        if (i >= s.length()) throw new NumberFormatException();
        long r = 0;
        for (; i < s.length(); i++) {
            char ch = s.charAt(i); int d;
            if (ch >= '0' && ch <= '9') d = ch - '0'; else if (ch >= 'a' && ch <= 'z') d = ch - 'a' + 10; else if (ch >= 'A' && ch <= 'Z') d = ch - 'A' + 10; else throw new NumberFormatException();
            if (d >= radix) throw new NumberFormatException();
            r = r * radix + d;
        }
        return neg ? -r : r;
    }
}
