package javax.microedition.lcdui;
import javax.microedition.midlet.MIDlet;
public class Display {
    private static Display only;
    private Displayable current;
    private Display() {}
    public static Display getDisplay(MIDlet m) { if (only == null) only = new Display(); return only; }
    public Displayable getCurrent() { return current; }
    public void setCurrent(Displayable d) {
        if (d == current) return;
        if (current != null) { current.shown = false; if (current instanceof Canvas) ((Canvas) current).hideNotify(); }
        current = d;
        setCurrentNative(d);
        if (d != null) { d.shown = true; if (d instanceof Canvas) { ((Canvas) d).showNotify(); ((Canvas) d).repaint(); } }
    }
    private static native void setCurrentNative(Displayable d);
    public void callSerially(Runnable r) { r.run(); }
    public native boolean vibrate(int ms);
    public boolean flashBacklight(int ms) { return false; }
    public int numColors() { return 65536; }
    public boolean isColor() { return true; }
    static native int width();
    static native int height();
}
