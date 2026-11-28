package android.util;
public final class Log {
    public static int w(String tag, String message) { System.err.println(tag + ": " + message); return 0; }
    public static int w(String tag, String message, Throwable error) { error.printStackTrace(); return w(tag, message); }
    public static int e(String tag, String message) { return w(tag, message); }
    public static int e(String tag, String message, Throwable error) { return w(tag, message, error); }
    public static int i(String tag, String message) { return 0; }
    public static int d(String tag, String message) { return 0; }
}
