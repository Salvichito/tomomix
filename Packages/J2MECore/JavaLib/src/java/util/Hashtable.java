package java.util;
public class Hashtable {
    private Object[] keys, vals; private int count;
    public Hashtable() { this(16); }
    public Hashtable(int n) { keys = new Object[Math.max(4, n)]; vals = new Object[keys.length]; }
    private int find(Object k) { for (int i = 0; i < count; i++) if (keys[i].equals(k)) return i; return -1; }
    public Object get(Object k) { int i = find(k); return i < 0 ? null : vals[i]; }
    public Object put(Object k, Object v) {
        if (k == null || v == null) throw new NullPointerException();
        int i = find(k);
        if (i >= 0) { Object o = vals[i]; vals[i] = v; return o; }
        if (count == keys.length) { Object[] a = new Object[count * 2], b = new Object[count * 2]; System.arraycopy(keys, 0, a, 0, count); System.arraycopy(vals, 0, b, 0, count); keys = a; vals = b; }
        keys[count] = k; vals[count++] = v; return null;
    }
    public Object remove(Object k) {
        int i = find(k); if (i < 0) return null; Object o = vals[i];
        System.arraycopy(keys, i + 1, keys, i, count - i - 1); System.arraycopy(vals, i + 1, vals, i, count - i - 1);
        count--; keys[count] = null; vals[count] = null; return o;
    }
    public boolean containsKey(Object k) { return find(k) >= 0; }
    public int size() { return count; }
    public boolean isEmpty() { return count == 0; }
    public void clear() { for (int i = 0; i < count; i++) { keys[i] = null; vals[i] = null; } count = 0; }
    public Enumeration keys() { return en(keys); }
    public Enumeration elements() { return en(vals); }
    private Enumeration en(final Object[] a) {
        return new Enumeration() { int i; public boolean hasMoreElements() { return i < count; } public Object nextElement() { return a[i++]; } };
    }
}
