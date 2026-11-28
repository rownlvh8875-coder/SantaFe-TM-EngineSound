package kr.tm.enginesound;

import java.util.Map;

final class PlaybackGate {
    private static final long PREVIEW_MS = 3000;
    private boolean previewUsed;
    private long previewStarted = -1;

    boolean shouldPlay(String mode, Map<String, String> readings, long now) {
        double speed = speed(readings);
        String power = readings.get("power");
        // A missing HMG-API reading is distinct from a confirmed power state.
        boolean powerUnavailable = power == null || "-".equals(power);
        if (!"parked".equals(mode)) resetPreview();
        if ("drive".equals(mode)) {
            return (powerUnavailable || "on".equals(power)) && "1".equals(readings.get("moving"))
                    && "0".equals(readings.get("gear.park")) && speed >= 2;
        }
        if (!"parked".equals(mode)) return false;
        boolean previewPower = powerUnavailable || "on".equals(power) || "logic_on".equals(power);
        boolean parked = previewPower
                && "1".equals(readings.get("gear.park")) && "0".equals(readings.get("moving"))
                && speed >= 0 && speed < 1;
        if (!parked) {
            if (previewStarted >= 0) previewUsed = true;
            previewStarted = -1;
            return false;
        }
        if (previewUsed) return false;
        if (previewStarted < 0) previewStarted = now;
        if (now - previewStarted < PREVIEW_MS) return true;
        previewStarted = -1;
        previewUsed = true;
        return false;
    }

    void blockPreview() {
        if (previewStarted >= 0) previewUsed = true;
        previewStarted = -1;
    }

    void resetPreview() {
        previewStarted = -1;
        previewUsed = false;
    }

    static double speed(Map<String, String> readings) {
        return bounded(readings.get("speed"), 0, 399, -1);
    }

    static double pedal(Map<String, String> readings) {
        // The Car API returns the vehicle's raw sample. This first build assumes 0–100,
        // matching e-ASD's percent interpretation, and uses zero when outside this range.
        return bounded(readings.get("pedal.accel"), 0, 100, 0) / 100;
    }

    static double brake(Map<String, String> readings) {
        return Math.min(1, bounded(readings.get("brake.pressure"), 0, 10000, 0) / 50);
    }

    private static double bounded(String raw, double min, double max, double fallback) {
        if (raw == null) return fallback;
        try {
            double value = Double.parseDouble(raw);
            return value >= min && value <= max ? value : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
