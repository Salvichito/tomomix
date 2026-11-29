package java.lang;
public final class System {
    public static native long currentTimeMillis();
    public static native void arraycopy(Object src, int sp, Object dst, int dp, int n);
    public static native int identityHashCode(Object o);
    public static void gc() {}
    public static String getProperty(String k) {
        if (k.equals("microedition.platform")) return "Tomomix";
        if (k.equals("microedition.locale")) return "en";
        if (k.equals("microedition.configuration")) return "CLDC-1.0";
        if (k.equals("microedition.profiles")) return "MIDP-2.0";
        return null;
    }
    public static void exit(int c) {}
}
