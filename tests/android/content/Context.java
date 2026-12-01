package android.content;

public class Context {
    public static final String AUDIO_SERVICE = "audio";

    public Context getApplicationContext() { return this; }
    public Object getSystemService(String name) { return null; }
    public String getPackageName() { return "com.easd.app"; }
}
