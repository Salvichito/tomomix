package javax.microedition.lcdui;
public abstract class Displayable {
    boolean shown, full;
    public int getWidth() { return Display.width(); }
    /** Like a phone: the soft-key bar takes room until full-screen mode. */
    public int getHeight() { return full ? Display.height() : Display.height() - 24; }
    public boolean isShown() { return shown; }
    public void addCommand(Command c) {}
    public void removeCommand(Command c) {}
    public void setCommandListener(CommandListener l) {}
    public void setTitle(String s) {}
    public String getTitle() { return null; }
    protected void sizeChanged(int w, int h) {}
}
