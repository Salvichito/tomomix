package java.lang;
public final class Boolean {
    private final boolean v;
    public Boolean(boolean v) { this.v = v; }
    public boolean booleanValue() { return v; }
    public String toString() { return v ? "true" : "false"; }
}
