package javax.microedition.lcdui;
public final class Font {
    public static final int FACE_SYSTEM = 0, FACE_MONOSPACE = 32, FACE_PROPORTIONAL = 64;
    public static final int STYLE_PLAIN = 0, STYLE_BOLD = 1, STYLE_ITALIC = 2, STYLE_UNDERLINED = 4;
    public static final int SIZE_SMALL = 8, SIZE_MEDIUM = 0, SIZE_LARGE = 16;
    private static final Font[] cache = new Font[64];
    private final int face, style, size;
    private Font(int f, int st, int sz) { face = f; style = st; size = sz; }
    public static Font getDefaultFont() { return getFont(FACE_SYSTEM, STYLE_PLAIN, SIZE_MEDIUM); }
    public static Font getFont(int face, int style, int size) {
        int k = ((face >> 5) & 3) * 16 + (style & 3) * 4 + (size == SIZE_SMALL ? 1 : size == SIZE_LARGE ? 2 : 0);
        if (cache[k] == null) cache[k] = new Font(face, style, size);
        return cache[k];
    }
    public int getFace() { return face; }
    public int getStyle() { return style; }
    public int getSize() { return size; }
    public boolean isBold() { return (style & STYLE_BOLD) != 0; }
    public boolean isPlain() { return style == 0; }
    public native int getHeight();
    public native int getBaselinePosition();
    public native int stringWidth(String s);
    public int charWidth(char c) { return stringWidth(String.valueOf(c)); }
    public int charsWidth(char[] c, int off, int len) { return stringWidth(new String(c, off, len)); }
    public int substringWidth(String s, int off, int len) { return stringWidth(s.substring(off, off + len)); }
}
