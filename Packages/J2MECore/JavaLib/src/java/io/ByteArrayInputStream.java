package java.io;
public class ByteArrayInputStream extends InputStream {
    protected byte[] buf; protected int pos, count, mark;
    public ByteArrayInputStream(byte[] b) { buf = b; count = b.length; }
    public ByteArrayInputStream(byte[] b, int off, int len) { buf = b; pos = off; count = Math.min(off + len, b.length); mark = off; }
    public int read() { return pos < count ? buf[pos++] & 0xFF : -1; }
    public int read(byte[] b, int off, int len) {
        if (pos >= count) return -1;
        int n = Math.min(len, count - pos); System.arraycopy(buf, pos, b, off, n); pos += n; return n;
    }
    public long skip(long n) { long k = Math.min(n, count - pos); pos += (int) k; return k; }
    public int available() { return count - pos; }
    public boolean markSupported() { return true; }
    public void mark(int l) { mark = pos; }
    public void reset() { pos = mark; }
    /** VM helper: the bytes this stream still holds (media players, images). */
    public byte[] remainingBytes() { byte[] r = new byte[count - pos]; System.arraycopy(buf, pos, r, 0, r.length); return r; }
}
