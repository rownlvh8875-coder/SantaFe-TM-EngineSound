package kr.tm.enginesound.easd;

/** Default values used by the original audio model, independent of Android app preferences. */
public final class Settings {
    public static final boolean quietIdle = true;
    public static final float idleLevel = .30f;
    public static final int fullAtKmh = 20, muteAfterS = 0, speedVol = 0, reverseMode = 0;
    public static final int shiftStyle = 3, fxLevel = 2;
    public static final boolean fxLink = true;

    public static int getInt(String key, int fallback) { return fallback; }
    public static String getString(String key, String fallback) { return fallback; }
    public static void put(String key, Object value) { }
}
