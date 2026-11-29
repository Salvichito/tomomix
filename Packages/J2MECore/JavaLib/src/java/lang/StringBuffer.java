package java.lang;
public final class StringBuffer {
    private char[] buf;
    private int len;
    public StringBuffer() { buf = new char[16]; }
    public StringBuffer(int n) { buf = new char[Math.max(1, n)]; }
    public StringBuffer(String s) { buf = new char[s.length() + 16]; append(s); }
    private void grow(int need) {
        if (need <= buf.length) return;
        char[] n = new char[Math.max(need, buf.length * 2 + 2)];
        System.arraycopy(buf, 0, n, 0, len); buf = n;
    }
    public int length() { return len; }
    public char charAt(int i) { if (i < 0 || i >= len) throw new StringIndexOutOfBoundsException(); return buf[i]; }
    public void setCharAt(int i, char c) { if (i < 0 || i >= len) throw new StringIndexOutOfBoundsException(); buf[i] = c; }
    public void setLength(int n) { grow(n); for (int i = len; i < n; i++) buf[i] = 0; len = n; }
    public StringBuffer append(String s) { if (s == null) s = "null"; int n = s.length(); grow(len + n); s.getChars(0, n, buf, len); len += n; return this; }
    public StringBuffer append(Object o) { return append(String.valueOf(o)); }
    public StringBuffer append(char c) { grow(len + 1); buf[len++] = c; return this; }
    public StringBuffer append(int i) { return append(Integer.toString(i)); }
    public StringBuffer append(long l) { return append(Long.toString(l)); }
    public StringBuffer append(boolean b) { return append(b ? "true" : "false"); }
    public StringBuffer append(char[] c) { grow(len + c.length); System.arraycopy(c, 0, buf, len, c.length); len += c.length; return this; }
    public StringBuffer insert(int at, String s) {
        int n = s.length(); grow(len + n);
        System.arraycopy(buf, at, buf, at + n, len - at); s.getChars(0, n, buf, at); len += n; return this;
    }
    public StringBuffer insert(int at, char c) { return insert(at, String.valueOf(c)); }
    public StringBuffer deleteCharAt(int i) { System.arraycopy(buf, i + 1, buf, i, len - i - 1); len--; return this; }
    public StringBuffer delete(int b, int e) { if (e > len) e = len; System.arraycopy(buf, e, buf, b, len - e); len -= e - b; return this; }
    public StringBuffer reverse() { for (int i = 0, j = len - 1; i < j; i++, j--) { char t = buf[i]; buf[i] = buf[j]; buf[j] = t; } return this; }
    char[] toCharArray() { char[] c = new char[len]; System.arraycopy(buf, 0, c, 0, len); return c; }
    public String toString() { return String.wrap(toCharArray()); }
}
