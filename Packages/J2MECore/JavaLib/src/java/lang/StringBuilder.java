package java.lang;
/** Only so this library's own string concatenation compiles. */
public final class StringBuilder {
    private final StringBuffer b = new StringBuffer();
    public StringBuilder() {}
    public StringBuilder append(String s) { b.append(s); return this; }
    public StringBuilder append(Object o) { b.append(o); return this; }
    public StringBuilder append(int i) { b.append(i); return this; }
    public StringBuilder append(long l) { b.append(l); return this; }
    public StringBuilder append(char c) { b.append(c); return this; }
    public String toString() { return b.toString(); }
}
