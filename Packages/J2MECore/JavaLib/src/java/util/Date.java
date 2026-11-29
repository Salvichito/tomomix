package java.util;
public class Date {
    private long t;
    public Date() { t = System.currentTimeMillis(); }
    public Date(long t) { this.t = t; }
    public long getTime() { return t; }
    public void setTime(long t) { this.t = t; }
}
