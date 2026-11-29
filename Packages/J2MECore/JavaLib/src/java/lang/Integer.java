package java.lang;
public final class Integer {
    public static final int MIN_VALUE = 0x80000000, MAX_VALUE = 0x7fffffff;
    private final int v;
    public Integer(int v) { this.v = v; }
    public int intValue() { return v; }
    public int hashCode() { return v; }
    public boolean equals(Object o) { return o instanceof Integer && ((Integer) o).v == v; }
    public String toString() { return toString(v); }
    public static String toString(int i) { return Long.toString(i); }
    public static String toString(int i, int radix) { return Long.toString(i, radix); }
    public static String toHexString(int i) { return Long.toString(i & 0xFFFFFFFFL, 16); }
    public static Integer valueOf(String s) { return new Integer(parseInt(s)); }
    public static int parseInt(String s) { return parseInt(s, 10); }
    public static int parseInt(String s, int radix) { return (int) Long.parseLong(s, radix); }
}
