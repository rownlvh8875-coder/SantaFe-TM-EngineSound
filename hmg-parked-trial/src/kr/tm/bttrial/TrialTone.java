package kr.tm.bttrial;

import java.util.Map;

/** Three one-second test tones with two half-second silent gaps. */
final class TrialTone {
    static final int[] LEVELS = {-24, -18, -12};
    private static final int[] PEAKS = new int[LEVELS.length];

    static {
        for (int i = 0; i < LEVELS.length; i++) {
            PEAKS[i] = (int) Math.round(Short.MAX_VALUE * Math.pow(10, LEVELS[i] / 20.0));
        }
    }

    enum Profile {
        OFF(0, 0), MONO(22050, 1), STEREO(44100, 2);

        final int rate, channels;

        Profile(int rate, int channels) {
            this.rate = rate;
            this.channels = channels;
        }

        static Profile fromSetting(String setting) {
            if ("mono".equals(setting)) return MONO;
            if ("stereo".equals(setting)) return STEREO;
            return OFF;
        }
    }

    /** An already selected profile at boot never starts a trial. */
    static final class Trigger {
        private boolean armed;

        boolean select(Profile profile) {
            if (profile == Profile.OFF) {
                armed = true;
                return false;
            }
            boolean start = armed;
            armed = false;
            return start;
        }
    }

    static boolean parked(Map<String, String> readings) {
        if (!"1".equals(readings.get("gear.park")) || !"0".equals(readings.get("moving"))) return false;
        String power = readings.get("power");
        if (power != null && !"-".equals(power) && !"on".equals(power) && !"logic_on".equals(power)) return false;
        String speed = readings.get("speed");
        if (speed == null) return false;
        try {
            double value = Double.parseDouble(speed);
            return value >= 0 && value < 0.5;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    private final Profile profile;
    private final int span, fade;

    TrialTone(Profile profile) {
        this.profile = profile;
        span = profile.rate + profile.rate / 2;
        fade = profile.rate / 50;
    }

    int totalFrames() {
        return 4 * profile.rate;
    }

    int stage(int frame) {
        return frame % span < profile.rate ? frame / span : -1;
    }

    int fill(short[] buffer, int firstFrame) {
        int start = firstFrame % span;
        int stage = stage(firstFrame);
        int boundary = stage < 0 ? span : profile.rate;
        int count = Math.min(buffer.length / profile.channels, boundary - start);
        for (int i = 0; i < count; i++) {
            int at = start + i;
            short sample = 0;
            if (stage >= 0) {
                double envelope = (double) Math.min(fade, Math.min(at, profile.rate - 1 - at)) / fade;
                sample = (short) (PEAKS[stage] * envelope * Math.sin(2 * Math.PI * 1000 * at / profile.rate));
            }
            for (int c = 0; c < profile.channels; c++) buffer[i * profile.channels + c] = sample;
        }
        return count;
    }
}
