package java.io;
public class InputStreamReader extends Reader {
    private final InputStream in; private final boolean utf8;
    public InputStreamReader(InputStream in) { this.in = in; utf8 = false; }
    public InputStreamReader(InputStream in, String enc) throws UnsupportedEncodingException {
        this.in = in; utf8 = enc != null && (enc.equals("UTF-8") || enc.equals("UTF8") || enc.equals("utf-8"));
    }
    public int read() throws IOException {
        int x = in.read();
        if (x < 0 || !utf8 || x < 0x80) return x;
        if ((x & 0xE0) == 0xC0) return ((x & 0x1F) << 6) | (in.read() & 0x3F);
        if ((x & 0xF0) == 0xE0) { int b = in.read(), c = in.read(); return ((x & 0x0F) << 12) | ((b & 0x3F) << 6) | (c & 0x3F); }
        return '?';
    }
    public int read(char[] c, int off, int len) throws IOException {
        int n = 0;
        while (n < len) { int x = read(); if (x < 0) return n == 0 ? -1 : n; c[off + n++] = (char) x; }
        return n;
    }
    public void close() throws IOException { in.close(); }
}
