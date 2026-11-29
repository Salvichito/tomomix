package java.util;
public class TimeZone {
    private static final TimeZone DEF = new TimeZone();
    public static TimeZone getDefault() { return DEF; }
    public static TimeZone getTimeZone(String id) { return DEF; }
    public String getID() { return "local"; }
}
