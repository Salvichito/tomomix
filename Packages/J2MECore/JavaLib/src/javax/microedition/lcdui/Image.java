package javax.microedition.lcdui;
public class Image {
    private int handle, width, height;  // pixels live in the VM (native handle)
    private Image() {}
    private static native Image decode(byte[] data, int off, int len);
    public static Image createImage(String name) throws java.io.IOException {
        java.io.InputStream in = Image.class.getResourceAsStream(name);
        if (in == null) throw new java.io.IOException(name);
        byte[] b = ((java.io.ByteArrayInputStream) in).remainingBytes();
        Image i = decode(b, 0, b.length);
        if (i == null) throw new java.io.IOException(name);
        return i;
    }
    public static Image createImage(byte[] data, int off, int len) {
        Image i = decode(data, off, len);
        if (i == null) throw new IllegalArgumentException();
        return i;
    }
    public static Image createImage(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        int c; while ((c = in.read()) >= 0) o.write(c);
        byte[] b = o.toByteArray(); return createImage(b, 0, b.length);
    }
    public static native Image createImage(int w, int h);
    public static Image createImage(Image src) { return src; }
    public static native Image createRGBImage(int[] rgb, int w, int h, boolean alpha);
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public boolean isMutable() { return false; }
    public native Graphics getGraphics();
    public native void getRGB(int[] out, int off, int scan, int x, int y, int w, int h);
}
