package java.io;
public class ByteArrayOutputStream extends OutputStream {
    protected byte[] buf; protected int count;
    public ByteArrayOutputStream() { buf = new byte[32]; }
    public ByteArrayOutputStream(int n) { buf = new byte[Math.max(1, n)]; }
    public void write(int b) { if (count == buf.length) grow(count + 1); buf[count++] = (byte) b; }
    public void write(byte[] b, int off, int len) { grow(count + len); System.arraycopy(b, off, buf, count, len); count += len; }
    private void grow(int n) { if (n <= buf.length) return; byte[] x = new byte[Math.max(n, buf.length * 2)]; System.arraycopy(buf, 0, x, 0, count); buf = x; }
    public byte[] toByteArray() { byte[] r = new byte[count]; System.arraycopy(buf, 0, r, 0, count); return r; }
    public int size() { return count; }
    public void reset() { count = 0; }
    public String toString() { return new String(buf, 0, count); }
}
