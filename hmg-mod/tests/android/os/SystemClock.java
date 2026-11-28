package android.os;
public final class SystemClock {
    public static long time;
    public static long elapsedRealtime() { return time; }
    public static long uptimeMillis() { return time; }
}
