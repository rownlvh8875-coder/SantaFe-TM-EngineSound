package kr.tm.enginesound;

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;

public final class ToneCheck {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        require(new VehicleSignals.Sample(true, 0, false, 0, 0, "").running(), "engine true at valid power");
        require(!new VehicleSignals.Sample(true, 255, false, 0, 0, "").running(), "power off code overrides");
        require(!new VehicleSignals.Sample(true, 0, true, 0, 0, "").running(), "explicit power off overrides");
        require(!new VehicleSignals.Sample(null, 0, false, 30, 0, "").running(), "missing engine signal");
        require(!new VehicleSignals.Sample(false, 0, false, 30, 0, "").running(), "travel is not ignition");
        require(EngineTone.virtualRpm(75, 0.5) > EngineTone.virtualRpm(0, 0), "speed/load response");
        require(EngineTone.virtualRpm(0, 0.7) > EngineTone.virtualRpm(0, 0), "pedal response at idle");
        short[] samples = new short[512];
        require(new EngineTone().render(samples, 0, 0, 0) == 0, "muted volume");
        EngineTone synth = new EngineTone();
        int max = 0;
        int frames = 0;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(args[0]))) {
            while (frames + 256 <= 9 * EngineTone.SAMPLE_RATE) {
                double sec = frames / (double) EngineTone.SAMPLE_RATE;
                double speed = Math.max(0, sec - 2) * 13;
                double pedal = Math.min(1, Math.max(0, (sec - 2) / 5.0));
                double strength = Math.min(1, Math.min(sec * 3, (9 - sec) * 3)) * 0.72;
                int peak = synth.render(samples, speed, pedal, strength);
                int measured = 0;
                for (int i = 0; i < samples.length; i++) {
                    short value = samples[i];
                    require(value == samples[i ^ 1], "stereo pair");
                    measured = Math.max(measured, Math.abs((int) value));
                    out.write(value & 0xff);
                    out.write((value >>> 8) & 0xff);
                }
                require(peak == measured, "accurate PCM peak");
                max = Math.max(max, measured);
                frames += 256;
            }
        }
        require(max >= 1000 && max < Short.MAX_VALUE, "audible PCM with headroom");
        System.out.println("PASS engine/power guards, virtual RPM input response, mute, stereo, measured peak=" + max + ", frames=" + frames);
    }
}
