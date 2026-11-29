package java.io;
public class DataOutputStream extends OutputStream {
    protected OutputStream out; protected int written;
    public DataOutputStream(OutputStream o) { out = o; }
    public void write(int b) throws IOException { out.write(b); written++; }
    public void write(byte[] b, int off, int len) throws IOException { out.write(b, off, len); written += len; }
    public void flush() throws IOException { out.flush(); }
    public void close() throws IOException { out.close(); }
    public void writeBoolean(boolean v) throws IOException { write(v ? 1 : 0); }
    public void writeByte(int v) throws IOException { write(v); }
    public void writeShort(int v) throws IOException { write(v >> 8); write(v); }
    public void writeChar(int v) throws IOException { write(v >> 8); write(v); }
    public void writeInt(int v) throws IOException { write(v >>> 24); write(v >>> 16); write(v >>> 8); write(v); }
    public void writeLong(long v) throws IOException { writeInt((int) (v >>> 32)); writeInt((int) v); }
    public void writeUTF(String s) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 1 && c < 0x80) b.write(c);
            else if (c < 0x800) { b.write(0xC0 | (c >> 6)); b.write(0x80 | (c & 0x3F)); }
            else { b.write(0xE0 | (c >> 12)); b.write(0x80 | ((c >> 6) & 0x3F)); b.write(0x80 | (c & 0x3F)); }
        }
        writeShort(b.size()); write(b.toByteArray());
    }
    public final int size() { return written; }
}
