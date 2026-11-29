package javax.microedition.media;
/** A MIDI tune, played by the VM's synth (native handle). */
final class MidiPlayer implements Player {
    private int handle;
    private int state = REALIZED;
    MidiPlayer(byte[] midi) { handle = load(midi); }
    private static native int load(byte[] midi);
    private static native void play(int h, int loops);
    private static native void halt(int h);
    private static native void free(int h);
    private static native boolean playing(int h);
    private int loops = 1;
    public void realize() {}
    public void prefetch() { if (state < PREFETCHED) state = PREFETCHED; }
    public void start() { if (state == CLOSED) return; play(handle, loops); state = STARTED; }
    public void stop() { if (state == STARTED) { halt(handle); state = PREFETCHED; } }
    public void deallocate() { stop(); }
    public void close() { if (state != CLOSED) { halt(handle); free(handle); state = CLOSED; } }
    public long setMediaTime(long t) { return 0; }
    public long getMediaTime() { return 0; }
    public long getDuration() { return TIME_UNKNOWN; }
    public int getState() { if (state == STARTED && !playing(handle)) state = PREFETCHED; return state; }
    public void setLoopCount(int n) { loops = n; }
    public void addPlayerListener(PlayerListener l) {}
    public void removePlayerListener(PlayerListener l) {}
    public String getContentType() { return "audio/midi"; }
    public Control getControl(String t) { return null; }
    public Control[] getControls() { return new Control[0]; }
}
