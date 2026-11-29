package java.util;
/** Local-time fields, worked out by the host (its time zone). */
public class Calendar {
    public static final int YEAR = 1, MONTH = 2, DATE = 5, DAY_OF_MONTH = 5, DAY_OF_WEEK = 7, AM_PM = 9, HOUR = 10,
        HOUR_OF_DAY = 11, MINUTE = 12, SECOND = 13, MILLISECOND = 14;
    public static final int JANUARY = 0, SUNDAY = 1, AM = 0, PM = 1;
    private long t; private final int[] f = new int[17];
    protected Calendar() { setTimeInMillis(System.currentTimeMillis()); }
    public static Calendar getInstance() { return new Calendar(); }
    public static Calendar getInstance(TimeZone z) { return new Calendar(); }
    private static native void fields(long t, int[] out);
    public final void setTime(Date d) { setTimeInMillis(d.getTime()); }
    public final Date getTime() { return new Date(t); }
    protected void setTimeInMillis(long ms) { t = ms; fields(ms, f); }
    protected long getTimeInMillis() { return t; }
    public final int get(int field) { return f[field]; }
    public final void set(int field, int v) { f[field] = v; }
}
