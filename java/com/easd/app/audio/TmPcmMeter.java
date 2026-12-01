package com.easd.app.audio;

import android.media.AudioTrack;

/** Android-side observations on the one optional Bluetooth trial track. */
public final class TmPcmMeter {
    private static final long SECOND = 1000000000L;
    private static volatile AudioTrack active;
    private static volatile String snapshot = "";
    private static long windowStart, requested, accepted, previousHead;
    private static int peak;

    private TmPcmMeter() { }

    public static void opened(AudioTrack track) {
        openedAt(track, System.nanoTime());
    }

    static synchronized void openedAt(AudioTrack track, long now) {
        windowStart = now;
        requested = 0;
        accepted = 0;
        peak = 0;
        previousHead = readHead(track);
        snapshot = "PCM 대기";
        active = track;
    }

    public static synchronized void closed(AudioTrack track) {
        if (active == track) {
            active = null;
            snapshot = "";
        }
    }

    public static void written(AudioTrack track, short[] data, int count, int result) {
        if (active == track) writeAt(track, data, count, result, System.nanoTime());
    }

    static synchronized void writeAt(AudioTrack track, short[] data, int count, int result, long now) {
        if (active != track) return;
        requested += count;
        if (result > 0) {
            accepted += result;
            // CabinTrack receives interleaved stereo in blocks of 512 shorts.
            int end = Math.min(result, Math.min(data.length, count));
            for (int i = 0; i < end; i++) peak = Math.max(peak, Math.abs((int)data[i]));
        }
        if (now - windowStart < SECOND && result >= 0) return;
        long head = readHead(track);
        String delta = "?";
        if (head >= 0 && previousHead >= 0) {
            long frames = (head - previousHead) & 0xffffffffL;
            delta = frames < 0x80000000L ? "+" + frames : "reset";
        }
        snapshot = "PCM " + accepted + "/" + requested + " peak " + peak + " head " + delta
            + (result < 0 ? " err " + result : "");
        previousHead = head;
        windowStart = now;
        requested = 0;
        accepted = 0;
        peak = 0;
    }

    public static synchronized void failed(AudioTrack track, RuntimeException error) {
        if (active == track) snapshot = "PCM err " + error.getClass().getSimpleName();
    }

    private static long readHead(AudioTrack track) {
        try { return track.getPlaybackHeadPosition() & 0xffffffffL; }
        catch (RuntimeException unavailable) { return -1; }
    }

    public static String withStats(String route) {
        String stats = snapshot;
        return stats.length() == 0 ? route : stats + " | " + route;
    }
}
