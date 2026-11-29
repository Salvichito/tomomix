package java.io;
public class DataInputStream extends InputStream {
    protected InputStream in;
    public DataInputStream(InputStream in) { this.in = in; }
    public int read() throws IOException { return in.read(); }
    public int read(byte[] b, int off, int len) throws IOException { return in.read(b, off, len); }
    public int available() throws IOException { return in.available(); }
    public long skip(long n) throws IOException { return in.skip(n); }
    public void close() throws IOException { in.close(); }
    private int r() throws IOException { int c = in.read(); if (c < 0) throw new EOFException(); return c; }
    public void readFully(byte[] b) throws IOException { readFully(b, 0, b.length); }
    public void readFully(byte[] b, int off, int len) throws IOException { for (int i = 0; i < len; i++) b[off + i] = (byte) r(); }
    public int skipBytes(int n) throws IOException { return (int) skip(n); }
    public boolean readBoolean() throws IOException { return r() != 0; }
    public byte readByte() throws IOException { return (byte) r(); }
    public int readUnsignedByte() throws IOException { return r(); }
    public short readShort() throws IOException { return (short) ((r() << 8) | r()); }
    public int readUnsignedShort() throws IOException { return (r() << 8) | r(); }
    public char readChar() throws IOException { return (char) ((r() << 8) | r()); }
    public int readInt() throws IOException { return (r() << 24) | (r() << 16) | (r() << 8) | r(); }
    public long readLong() throws IOException { return ((long) readInt() << 32) | (readInt() & 0xFFFFFFFFL); }
    public String readUTF() throws IOException {
        int n = readUnsignedShort(); byte[] b = new byte[n]; readFully(b); return new String(b, "UTF-8");
    }
}
