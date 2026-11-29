package java.lang;
public class Runtime {
    private static final Runtime R = new Runtime();
    private Runtime() {}
    public static Runtime getRuntime() { return R; }
    public long freeMemory() { return 1024 * 1024; }
    public long totalMemory() { return 2 * 1024 * 1024; }
    public void gc() {}
}
