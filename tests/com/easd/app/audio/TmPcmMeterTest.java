package com.easd.app.audio;
import android.media.AudioTrack;

public final class TmPcmMeterTest {
    private static void contains(String value, String expected) {
        if (!value.contains(expected)) throw new AssertionError(value + " misses " + expected);
    }
    public static void main(String[] args) {
        AudioTrack a = new AudioTrack(), b = new AudioTrack();
        short[] samples = {0, Short.MIN_VALUE, 0, 100};
        a.head = -2;
        TmPcmMeter.openedAt(a, 0);
        TmPcmMeter.writeAt(a, samples, 4, 2, 100);
        a.head = 2;
        TmPcmMeter.writeAt(a, samples, 4, 1, 1000000000L);
        String first = TmPcmMeter.withStats("BT");
        contains(first, "PCM 3/8"); contains(first, "peak 32768"); contains(first, "head +4");
        a.head = 1;
        TmPcmMeter.writeAt(a, samples, 4, 0, 2000000000L);
        String gap = TmPcmMeter.withStats("BT");
        contains(gap, "PCM 0/4"); contains(gap, "peak 0"); contains(gap, "head reset");
        TmPcmMeter.writeAt(a, samples, 4, -3, 2000000010L);
        contains(TmPcmMeter.withStats("BT"), "err -3");
        b.unavailable = true;
        TmPcmMeter.openedAt(b, 3000000000L);
        TmPcmMeter.closed(a);
        TmPcmMeter.writeAt(a, samples, 4, 4, 5000000000L);
        TmPcmMeter.writeAt(b, samples, 4, 1, 4000000000L);
        String second = TmPcmMeter.withStats("BT");
        contains(second, "PCM 1/4"); contains(second, "peak 0"); contains(second, "head ?");
        TmPcmMeter.failed(b, new IllegalStateException());
        contains(TmPcmMeter.withStats("BT"), "IllegalStateException");
        TmPcmMeter.closed(b);
        if (!"A".equals(TmPcmMeter.withStats("A"))) throw new AssertionError("stale session");
        System.out.println("PASS PCM partial/silent/error, unsigned head wrap/reset/unavailable, and stale-track isolation");
    }
}
