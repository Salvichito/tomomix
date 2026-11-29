package java.lang;
/** Minimal String: UTF-16 chars, immutable. */
public final class String implements CharSequence {
    final char[] value;
    public String() { value = new char[0]; }
    public String(char[] v) { value = new char[v.length]; System.arraycopy(v, 0, value, 0, v.length); }
    public String(char[] v, int off, int n) { value = new char[n]; System.arraycopy(v, off, value, 0, n); }
    public String(byte[] b) { this(b, 0, b.length); }
    public String(byte[] b, int off, int n) { value = new char[n]; for (int i = 0; i < n; i++) value[i] = (char) (b[off + i] & 0xFF); }
    public String(byte[] b, String enc) { this(decode(b, 0, b.length, enc)); }
    public String(byte[] b, int off, int n, String enc) { this(decode(b, off, n, enc)); }
    public String(String s) { value = s.value; }
    public String(StringBuffer sb) { value = sb.toCharArray(); }
    private String(char[] v, boolean share) { value = v; }
    static String wrap(char[] v) { return new String(v, true); }

    static char[] decode(byte[] b, int off, int n, String enc) {
        boolean utf8 = enc != null && (enc.equals("UTF-8") || enc.equals("UTF8") || enc.equals("utf-8"));
        if (!utf8) { char[] c = new char[n]; for (int i = 0; i < n; i++) c[i] = (char) (b[off + i] & 0xFF); return c; }
        char[] c = new char[n]; int k = 0; int i = off, end = off + n;
        while (i < end) {
            int x = b[i++] & 0xFF;
            if (x < 0x80) c[k++] = (char) x;
            else if ((x & 0xE0) == 0xC0 && i < end) c[k++] = (char) (((x & 0x1F) << 6) | (b[i++] & 0x3F));
            else if ((x & 0xF0) == 0xE0 && i + 1 < end) { c[k++] = (char) (((x & 0x0F) << 12) | ((b[i] & 0x3F) << 6) | (b[i + 1] & 0x3F)); i += 2; }
            else c[k++] = '?';
        }
        char[] r = new char[k]; System.arraycopy(c, 0, r, 0, k); return r;
    }

    public int length() { return value.length; }
    public char charAt(int i) { if (i < 0 || i >= value.length) throw new StringIndexOutOfBoundsException(); return value[i]; }
    public char[] toCharArray() { char[] c = new char[value.length]; System.arraycopy(value, 0, c, 0, c.length); return c; }
    public void getChars(int s, int e, char[] d, int o) { System.arraycopy(value, s, d, o, e - s); }
    public byte[] getBytes() { byte[] b = new byte[value.length]; for (int i = 0; i < b.length; i++) b[i] = (byte) value[i]; return b; }
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof String)) return false;
        char[] v = ((String) o).value;
        if (v.length != value.length) return false;
        for (int i = 0; i < v.length; i++) if (v[i] != value[i]) return false;
        return true;
    }
    public boolean equalsIgnoreCase(String s) { return s != null && toLowerCase().equals(s.toLowerCase()); }
    public int hashCode() { int h = 0; for (int i = 0; i < value.length; i++) h = 31 * h + value[i]; return h; }
    public int compareTo(String s) {
        int n = Math.min(value.length, s.value.length);
        for (int i = 0; i < n; i++) if (value[i] != s.value[i]) return value[i] - s.value[i];
        return value.length - s.value.length;
    }
    public String concat(String s) {
        if (s.value.length == 0) return this;
        char[] c = new char[value.length + s.value.length];
        System.arraycopy(value, 0, c, 0, value.length);
        System.arraycopy(s.value, 0, c, value.length, s.value.length);
        return wrap(c);
    }
    public int indexOf(int ch) { return indexOf(ch, 0); }
    public int indexOf(int ch, int from) { for (int i = Math.max(0, from); i < value.length; i++) if (value[i] == ch) return i; return -1; }
    public int lastIndexOf(int ch) { for (int i = value.length - 1; i >= 0; i--) if (value[i] == ch) return i; return -1; }
    public int indexOf(String s) { return indexOf(s, 0); }
    public int indexOf(String s, int from) {
        outer:
        for (int i = Math.max(0, from); i <= value.length - s.value.length; i++) {
            for (int j = 0; j < s.value.length; j++) if (value[i + j] != s.value[j]) continue outer;
            return i;
        }
        return -1;
    }
    public boolean startsWith(String p) { return startsWith(p, 0); }
    public boolean startsWith(String p, int off) {
        if (off < 0 || off + p.value.length > value.length) return false;
        for (int i = 0; i < p.value.length; i++) if (value[off + i] != p.value[i]) return false;
        return true;
    }
    public boolean endsWith(String s) { return startsWith(s, value.length - s.value.length); }
    public String substring(int b) { return substring(b, value.length); }
    public String substring(int b, int e) {
        if (b < 0 || e > value.length || b > e) throw new StringIndexOutOfBoundsException();
        if (b == 0 && e == value.length) return this;
        return new String(value, b, e - b);
    }
    public String replace(char a, char b) {
        char[] c = toCharArray(); for (int i = 0; i < c.length; i++) if (c[i] == a) c[i] = b; return wrap(c);
    }
    public String toLowerCase() {
        char[] c = toCharArray();
        for (int i = 0; i < c.length; i++) { char x = c[i]; if ((x >= 'A' && x <= 'Z') || (x >= 0xC0 && x <= 0xDE && x != 0xD7)) c[i] = (char) (x + 32); }
        return wrap(c);
    }
    public String toUpperCase() {
        char[] c = toCharArray();
        for (int i = 0; i < c.length; i++) { char x = c[i]; if ((x >= 'a' && x <= 'z') || (x >= 0xE0 && x <= 0xFE && x != 0xF7)) c[i] = (char) (x - 32); }
        return wrap(c);
    }
    public String trim() {
        int b = 0, e = value.length;
        while (b < e && value[b] <= ' ') b++;
        while (e > b && value[e - 1] <= ' ') e--;
        return substring(b, e);
    }
    public String toString() { return this; }
    public native String intern();
    public static String valueOf(Object o) { return o == null ? "null" : o.toString(); }
    public static String valueOf(int i) { return Integer.toString(i); }
    public static String valueOf(long l) { return Long.toString(l); }
    public static String valueOf(char c) { return wrap(new char[] { c }); }
    public static String valueOf(boolean b) { return b ? "true" : "false"; }
    public static String valueOf(char[] c) { return new String(c); }
}
