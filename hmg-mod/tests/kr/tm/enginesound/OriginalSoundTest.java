package kr.tm.enginesound;

import android.os.SystemClock;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public final class OriginalSoundTest {
    private static final String[] PROFILES = {
        "nignition", "avanten", "m3", "amggt", "supra", "gt3rs", "m340i",
        "avanten2", "m3eco", "m340ieco", "supra2", "gt3rs2"
    };

    public static void main(String[] args) throws Exception {
        for (String profile : PROFILES) {
            OriginalEngine voice = new OriginalEngine(new File(args[0]), profile);
            short[] samples = new short[512];
            int peak = 0;
            long audibleFrames = 0;
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(new File(args[1], profile + ".pcm")))) {
                for (int i = 0; i < 1378; i++) {
                    double t = i * 256 / 44100.0;
                    SystemClock.time += 6;
                    boolean parked = t < 1.4;
                    double speed = Math.max(0, Math.min(95, (t - 1.4) * 16));
                    double pedal = t < 1.0 ? 0 : t < 5.8 ? .82 : t < 6.4 ? 0 : .2;
                    int level = voice.render(samples, speed, pedal, .60, parked, t > 6 && t < 7 ? .3 : 0);
                    peak = Math.max(peak, level);
                    if (level > 100) audibleFrames += 256;
                    for (short sample : samples) {
                        out.write(sample & 0xff);
                        out.write((sample >>> 8) & 0xff);
                    }
                }
            }
            if (peak < 250 || audibleFrames < 44100) {
                throw new AssertionError(profile + " peak=" + peak + " frames=" + audibleFrames);
            }
            System.out.println("PASS original e-ASD profile " + profile + " peak=" + peak + " audibleFrames=" + audibleFrames);
        }
    }
}
