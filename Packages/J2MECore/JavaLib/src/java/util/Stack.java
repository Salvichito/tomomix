package java.util;
public class Stack extends Vector {
    public Object push(Object o) { addElement(o); return o; }
    public Object pop() { Object o = lastElement(); removeElementAt(elementCount - 1); return o; }
    public Object peek() { return lastElement(); }
    public boolean empty() { return elementCount == 0; }
}
