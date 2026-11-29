package javax.microedition.lcdui;
/** Draws into the phone screen; every primitive is native (C raster). */
public class Graphics {
    public static final int HCENTER = 1, VCENTER = 2, LEFT = 4, RIGHT = 8, TOP = 16, BOTTOM = 32, BASELINE = 64, SOLID = 0, DOTTED = 1;
    private int tx, ty, color, cx, cy, cw, ch;
    private Font font = Font.getDefaultFont();
    Graphics() { cw = Display.width(); ch = Display.height(); }
    public void translate(int x, int y) { tx += x; ty += y; }
    public int getTranslateX() { return tx; }
    public int getTranslateY() { return ty; }
    public void setColor(int rgb) { color = rgb & 0xFFFFFF; }
    public void setColor(int r, int g, int b) { color = ((r & 255) << 16) | ((g & 255) << 8) | (b & 255); }
    public int getColor() { return color; }
    public void setGrayScale(int v) { setColor(v, v, v); }
    public void setFont(Font f) { font = f == null ? Font.getDefaultFont() : f; }
    public Font getFont() { return font; }
    public void setStrokeStyle(int s) {}
    public void setClip(int x, int y, int w, int h) { cx = x + tx; cy = y + ty; cw = w; ch = h; }
    public void clipRect(int x, int y, int w, int h) {
        int x1 = Math.max(cx, x + tx), y1 = Math.max(cy, y + ty);
        int x2 = Math.min(cx + cw, x + tx + w), y2 = Math.min(cy + ch, y + ty + h);
        cx = x1; cy = y1; cw = Math.max(0, x2 - x1); ch = Math.max(0, y2 - y1);
    }
    public int getClipX() { return cx - tx; }
    public int getClipY() { return cy - ty; }
    public int getClipWidth() { return cw; }
    public int getClipHeight() { return ch; }
    public native void fillRect(int x, int y, int w, int h);
    public void drawRect(int x, int y, int w, int h) { fillRect(x, y, w + 1, 1); fillRect(x, y + h, w + 1, 1); fillRect(x, y, 1, h + 1); fillRect(x + w, y, 1, h + 1); }
    public native void drawLine(int x1, int y1, int x2, int y2);
    public native void fillRoundRect(int x, int y, int w, int h, int aw, int ah);
    public void drawRoundRect(int x, int y, int w, int h, int aw, int ah) { drawRect(x, y, w, h); }
    public native void fillArc(int x, int y, int w, int h, int start, int arc);
    public native void drawArc(int x, int y, int w, int h, int start, int arc);
    public native void fillTriangle(int x1, int y1, int x2, int y2, int x3, int y3);
    public native void drawString(String s, int x, int y, int anchor);
    public void drawSubstring(String s, int off, int len, int x, int y, int a) { drawString(s.substring(off, off + len), x, y, a); }
    public void drawChar(char c, int x, int y, int a) { drawString(String.valueOf(c), x, y, a); }
    public void drawChars(char[] c, int off, int len, int x, int y, int a) { drawString(new String(c, off, len), x, y, a); }
    public native void drawImage(Image img, int x, int y, int anchor);
    public native void drawRegion(Image img, int sx, int sy, int w, int h, int transform, int x, int y, int anchor);
    public native void drawRGB(int[] rgb, int off, int scan, int x, int y, int w, int h, boolean alpha);
}
