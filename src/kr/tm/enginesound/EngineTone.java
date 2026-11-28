package kr.tm.enginesound;

/** Procedural four-cylinder-style sound with a virtual, speed-dependent RPM. */
final class EngineTone {
    static final int SAMPLE_RATE = 44100;
    private static final int WAVE_SIZE = 2048;
    private static final double[] WAVE = new double[WAVE_SIZE];

    static {
        for (int i = 0; i < WAVE.length; i++) {
            double angle = i * (2 * Math.PI / WAVE.length);
            WAVE[i] = 0.44 * Math.sin(angle) + 0.25 * Math.sin(2 * angle + 0.4)
                    + 0.13 * Math.sin(3 * angle + 1.0) + 0.08 * Math.sin(5 * angle + 0.8)
                    + 0.055 * Math.sin(8 * angle + 1.3);
        }
    }

    private double phase;
    private double rpm = 780;
    private double level;

    static double virtualRpm(double speedKmh, double pedal) {
        return 780 + Math.min(2520, Math.max(0, speedKmh) * 17)
                + 420 * Math.max(0, Math.min(1, pedal));
    }

    int render(short[] stereoPcm, double speedKmh, double pedal, double strength) {
        double targetRpm = virtualRpm(speedKmh, pedal);
        double targetLevel = Math.max(0, Math.min(1, strength)) * (0.20 + 0.20 * pedal);
        int peak = 0;
        for (int i = 0; i + 1 < stereoPcm.length; i += 2) {
            rpm += (targetRpm - rpm) * 0.00016;
            level += (targetLevel - level) * 0.0007;
            int sample = (int) (WAVE[(int) phase] * level * Short.MAX_VALUE);
            stereoPcm[i] = (short) sample;
            stereoPcm[i + 1] = (short) sample;
            peak = Math.max(peak, Math.abs(sample));
            phase += WAVE_SIZE * (rpm / 30.0) / SAMPLE_RATE;
            if (phase >= WAVE_SIZE) phase -= WAVE_SIZE;
        }
        return peak;
    }
}
