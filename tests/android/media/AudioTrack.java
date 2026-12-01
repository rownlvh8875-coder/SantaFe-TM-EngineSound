package android.media;

public class AudioTrack {
    public int head;
    public boolean unavailable;
    public int getPlaybackHeadPosition() {
        if (unavailable) throw new IllegalStateException();
        return head;
    }
}
