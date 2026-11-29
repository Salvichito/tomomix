package javax.microedition.media;
public final class Manager {
    public static Player createPlayer(java.io.InputStream in, String type) throws java.io.IOException, MediaException {
        byte[] b;
        if (in instanceof java.io.ByteArrayInputStream) b = ((java.io.ByteArrayInputStream) in).remainingBytes();
        else {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            int c; while ((c = in.read()) >= 0) o.write(c);
            b = o.toByteArray();
        }
        return new MidiPlayer(b);
    }
    public static Player createPlayer(String locator) throws java.io.IOException, MediaException { throw new MediaException(); }
    public static void playTone(int note, int ms, int vol) throws MediaException {}
    public static String[] getSupportedContentTypes(String p) { return new String[] { "audio/midi" }; }
}
