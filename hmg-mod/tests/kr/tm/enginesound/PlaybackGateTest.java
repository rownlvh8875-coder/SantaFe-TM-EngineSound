package kr.tm.enginesound;

import java.util.HashMap;
import java.util.Map;

public final class PlaybackGateTest {
    public static void main(String[] args) {
        PlaybackGate gate = new PlaybackGate();
        Map<String, String> v = new HashMap<>();
        v.put("power", "logic_on");
        v.put("gear.park", "1");
        v.put("moving", "0");
        v.put("speed", "0");
        check(!gate.shouldPlay("off", v, 10), "off never plays");
        check(gate.shouldPlay("parked", v, 20), "first P preview");
        check(gate.shouldPlay("parked", v, 3019), "preview shorter than three seconds");
        check(!gate.shouldPlay("parked", v, 3020), "preview expiry");
        check(!gate.shouldPlay("parked", v, 4000), "one preview per selection");
        gate.shouldPlay("off", v, 5000);
        v.put("gear.park", "0");
        check(!gate.shouldPlay("parked", v, 5010), "not in Park");
        v.put("gear.park", "1");
        check(gate.shouldPlay("parked", v, 5020), "preview after returning to Park");
        v.put("speed", "3");
        check(!gate.shouldPlay("parked", v, 5030), "preview stops above walking speed");
        v.put("speed", "0");
        check(!gate.shouldPlay("parked", v, 5040), "preview does not restart after interruption");
        gate.shouldPlay("off", v, 6000);
        check(gate.shouldPlay("parked", v, 6020), "preview rearmed");
        gate.blockPreview();
        check(!gate.shouldPlay("parked", v, 6030), "signal loss consumes started preview");
        v.put("speed", "30");
        v.put("moving", "1");
        v.put("gear.park", "0");
        check(!gate.shouldPlay("drive", v, 7000), "accessory power refuses drive playback");
        v.put("power", "on");
        check(gate.shouldPlay("drive", v, 7010), "moving driving mode");
        v.remove("speed");
        check(!gate.shouldPlay("drive", v, 7020), "missing speed refuses drive playback");
        v.put("speed", "Infinity");
        check(!gate.shouldPlay("drive", v, 7030), "untrusted out-of-range speed");
        v.put("pedal.accel", "35");
        check(PlaybackGate.pedal(v) == 0.35, "valid pedal percentage");
        v.put("pedal.accel", "255");
        check(PlaybackGate.pedal(v) == 0, "unknown pedal scale does not raise RPM");
        System.out.println("PASS default off, P and movement gates, preview expiry and rearming, missing signals, pedal bounds");
    }

    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
