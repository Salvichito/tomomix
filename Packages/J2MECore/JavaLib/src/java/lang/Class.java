package java.lang;
public final class Class {
    private Class() {}
    public native String getName();
    private static native byte[] resourceBytes(String name);
    public java.io.InputStream getResourceAsStream(String name) {
        byte[] b = resourceBytes(name);
        return b == null ? null : new java.io.ByteArrayInputStream(b);
    }
    public String toString() { return getName(); }
}
