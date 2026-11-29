package java.util;
public class Vector {
    protected Object[] elementData; protected int elementCount;
    public Vector() { this(10); }
    public Vector(int n) { elementData = new Object[Math.max(1, n)]; }
    public Vector(int n, int inc) { this(n); }
    private void grow(int n) { if (n <= elementData.length) return; Object[] x = new Object[Math.max(n, elementData.length * 2)]; System.arraycopy(elementData, 0, x, 0, elementCount); elementData = x; }
    public int size() { return elementCount; }
    public boolean isEmpty() { return elementCount == 0; }
    public Object elementAt(int i) { if (i < 0 || i >= elementCount) throw new ArrayIndexOutOfBoundsException(); return elementData[i]; }
    public Object firstElement() { return elementAt(0); }
    public Object lastElement() { return elementAt(elementCount - 1); }
    public void setElementAt(Object o, int i) { if (i < 0 || i >= elementCount) throw new ArrayIndexOutOfBoundsException(); elementData[i] = o; }
    public void addElement(Object o) { grow(elementCount + 1); elementData[elementCount++] = o; }
    public void insertElementAt(Object o, int i) {
        if (i < 0 || i > elementCount) throw new ArrayIndexOutOfBoundsException();
        grow(elementCount + 1); System.arraycopy(elementData, i, elementData, i + 1, elementCount - i); elementData[i] = o; elementCount++;
    }
    public void removeElementAt(int i) {
        if (i < 0 || i >= elementCount) throw new ArrayIndexOutOfBoundsException();
        System.arraycopy(elementData, i + 1, elementData, i, elementCount - i - 1); elementData[--elementCount] = null;
    }
    public boolean removeElement(Object o) { int i = indexOf(o); if (i < 0) return false; removeElementAt(i); return true; }
    public void removeAllElements() { for (int i = 0; i < elementCount; i++) elementData[i] = null; elementCount = 0; }
    public int indexOf(Object o) { for (int i = 0; i < elementCount; i++) if (o == null ? elementData[i] == null : o.equals(elementData[i])) return i; return -1; }
    public boolean contains(Object o) { return indexOf(o) >= 0; }
    public void copyInto(Object[] a) { System.arraycopy(elementData, 0, a, 0, elementCount); }
    public void setSize(int n) { grow(n); for (int i = n; i < elementCount; i++) elementData[i] = null; elementCount = n; }
    public Enumeration elements() {
        return new Enumeration() {
            int i;
            public boolean hasMoreElements() { return i < elementCount; }
            public Object nextElement() { return elementData[i++]; }
        };
    }
}
