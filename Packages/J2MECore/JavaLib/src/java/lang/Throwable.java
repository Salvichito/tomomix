package java.lang;
public class Throwable {
    private String message;
    public Throwable() {}
    public Throwable(String m) { message = m; }
    public String getMessage() { return message; }
    public String toString() { String n = getClass().getName(); return message == null ? n : n.concat(": ").concat(message); }
    public void printStackTrace() { trace(toString()); }
    private static native void trace(String s);
}
