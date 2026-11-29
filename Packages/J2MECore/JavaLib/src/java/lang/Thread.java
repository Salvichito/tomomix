package java.lang;
/** Green threads, scheduled by the interpreter. */
public class Thread implements Runnable {
    private Runnable target;
    private int handle;  // used by the VM
    public Thread() {}
    public Thread(Runnable r) { target = r; }
    public Thread(Runnable r, String name) { target = r; }
    public void run() { if (target != null) target.run(); }
    public native void start();
    public final native boolean isAlive();
    public static native Thread currentThread();
    public static native void sleep(long ms) throws InterruptedException;
    public static native void yield();
    public final void join() throws InterruptedException { while (isAlive()) sleep(10); }
    public void interrupt() {}
    public final void setPriority(int p) {}
    public final int getPriority() { return 5; }
    public static int activeCount() { return 1; }
}
