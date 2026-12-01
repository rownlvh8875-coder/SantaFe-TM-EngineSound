package kr.tm.bttrial;

import java.util.HashMap;
import java.util.Map;

public final class TrialToneTest {
    public static void main(String[] args) {
        verifyPcm(TrialTone.Profile.MONO);
        verifyPcm(TrialTone.Profile.STEREO);
        TrialTone.Trigger trigger = new TrialTone.Trigger();
        check(!trigger.select(TrialTone.Profile.MONO), "a saved profile must not play at startup");
        check(!trigger.select(TrialTone.Profile.OFF), "off arms the next trial");
        check(trigger.select(TrialTone.Profile.MONO), "one trial after opting in");
        check(!trigger.select(TrialTone.Profile.STEREO), "must select off between trials");
        trigger.select(TrialTone.Profile.OFF);
        check(trigger.select(TrialTone.Profile.STEREO), "off rearms");
        Map<String, String> values = new HashMap<>();
        values.put("gear.park", "1");
        values.put("moving", "0");
        values.put("speed", "0");
        check(TrialTone.parked(values), "complete park readings accepted even with unavailable power");
        values.put("moving", "1");
        check(!TrialTone.parked(values), "movement cancels");
        values.put("moving", "0");
        values.put("speed", "0.5");
        check(!TrialTone.parked(values), "nonzero speed cancels at the threshold");
        values.put("speed", "NaN");
        check(!TrialTone.parked(values), "invalid speed cancels");
        values.put("speed", "0");
        values.remove("gear.park");
        check(!TrialTone.parked(values), "unavailable parking signal cancels");
        System.out.println("PASS two 4-second PCM formats, boundaries, opt-in and parking gate");
    }

    private static void verifyPcm(TrialTone.Profile profile) {
        int rate = profile.rate;
        TrialTone tone = new TrialTone(profile);
        short[] buffer = new short[(rate / 100) * profile.channels];
        int[] frames = new int[4], peaks = new int[3];
        for (int at = 0; at < tone.totalFrames();) {
            int count = tone.fill(buffer, at);
            check(count > 0, "positive write size");
            int stage = tone.stage(at);
            for (int i = 0; i < count; i++) {
                int expectedStage = (at + i) % (rate * 3 / 2) >= rate
                    ? -1 : (at + i) / (rate * 3 / 2);
                check(stage == expectedStage, "a write must stay within one stage");
                short sample = buffer[i * profile.channels];
                if (profile.channels == 2) check(sample == buffer[i * 2 + 1], "equal stereo channels");
                if (stage < 0) check(sample == 0, "gap must be silent");
                else peaks[stage] = Math.max(peaks[stage], Math.abs((int) sample));
                frames[stage + 1]++;
            }
            at += count;
        }
        check(tone.totalFrames() == 4 * rate, "4 seconds");
        for (int count : frames) check(count == rate, "one second per tone and one second of gaps");
        for (int i = 0; i < peaks.length; i++) {
            double decibels = 20 * Math.log10(peaks[i] / 32767.0);
            check(Math.abs(decibels - TrialTone.LEVELS[i]) < 0.1, "expected peak level");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
