package com.easd.app.diagnostic;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Shared validation and formatting for the optional tests. */
public final class TrialData {
    public static final String STEREO = "tm_stereo";
    public static final String MONO = "tm_mono";
    static final String CSV_HEADER = "elapsed_ms,speed_kmh,pedal_input,virtual_rpm,virtual_gear,eng_speed_raw,"
        + "rpm_call_ms,rpm_read_delay_ms,wall_ms";
    static final int[] TONE_LEVELS_DBFS = {-24, -18, -12};
    static final int TONE_GAP_MS = 500;
    private static final int[] TONE_PEAKS = new int[TONE_LEVELS_DBFS.length];

    static {
        for (int i = 0; i < TONE_LEVELS_DBFS.length; i++) {
            TONE_PEAKS[i] = (int) Math.round(Short.MAX_VALUE * Math.pow(10, TONE_LEVELS_DBFS[i] / 20.0));
        }
    }

    private TrialData() {}

    static String readProfile(Reader reader) throws IOException {
        BufferedReader lines = new BufferedReader(reader);
        String profile = null;
        String line;
        while ((line = lines.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (profile != null || !line.startsWith("profile=")) {
                throw new IOException("profile=tm_stereo 또는 profile=tm_mono만 사용할 수 있습니다");
            }
            profile = line.substring("profile=".length()).trim();
            if (!STEREO.equals(profile) && !MONO.equals(profile)) {
                throw new IOException("지원하지 않는 출력 프로필");
            }
        }
        return profile == null ? STEREO : profile;
    }

    static boolean parkedSpeed(boolean inPark, float speed) {
        return inPark && speed >= 0f && speed < 0.5f;
    }

    static String csvRow(long ms, float speed, float pedal, float rpm, int gear,
                         String rawRpm, long callMs) {
        return ms + "," + decimal(speed) + "," + decimal(pedal) + "," + decimal(rpm)
            + "," + gear + "," + rawRpm + "," + callMs;
    }

    private static String decimal(float value) {
        return Float.isNaN(value) || Float.isInfinite(value) ? "" : Float.toString(value);
    }

    private static int toneStageSpan(int rate) {
        return rate + rate * TONE_GAP_MS / 1000;
    }

    static int toneFrameCount(int rate) {
        return (TONE_LEVELS_DBFS.length - 1) * toneStageSpan(rate) + rate;
    }

    static int toneStageAt(int frame, int rate) {
        int span = toneStageSpan(rate);
        return frame % span < rate ? frame / span : -1;
    }

    static int toneBlockFrames(int frame, int rate, int limit) {
        int span = toneStageSpan(rate);
        int position = frame % span;
        int end = position < rate ? rate : span;
        return Math.min(limit, end - position);
    }

    static void fillTone(short[] pcm, int firstFrame, int frames, int rate, int channels) {
        int span = toneStageSpan(rate);
        int fade = rate * 20 / 1000;
        for (int i = 0; i < frames; i++) {
            int frame = firstFrame + i;
            int stageFrame = frame % span;
            short sample = 0;
            if (stageFrame < rate) {
                int stage = frame / span;
                double envelope = (double) Math.min(fade, Math.min(stageFrame, rate - 1 - stageFrame)) / fade;
                sample = (short) (TONE_PEAKS[stage] * envelope * Math.sin(2 * Math.PI * 1000 * stageFrame / rate));
            }
            for (int c = 0; c < channels; c++) pcm[i * channels + c] = sample;
        }
    }

    static final class RpmReader {
        private Object service;
        private Method getter;

        String read(Object tmu) {
            if (tmu == null) return "";
            try {
                if (service != tmu) {
                    service = tmu;
                    getter = null;
                    Method method = tmu.getClass().getMethod("getEngSpeed");
                    if (!Modifier.isStatic(method.getModifiers())
                            && (method.getReturnType() == Integer.TYPE || method.getReturnType() == Integer.class)) {
                        getter = method;
                    }
                }
                Object value = getter == null ? null : getter.invoke(tmu);
                return value instanceof Integer ? value.toString() : "";
            } catch (Exception | LinkageError unavailable) {
                return "";
            }
        }
    }
}
