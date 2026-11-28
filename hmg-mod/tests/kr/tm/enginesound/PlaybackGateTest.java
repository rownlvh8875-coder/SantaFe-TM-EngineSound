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
        gate.resetPreview();
        v.put("power", "-");
        check(gate.shouldPlay("parked", v, 6100), "TM screenshot snapshot: unknown power, speed zero, stopped in P");
        check(!gate.shouldPlay("parked", v, 9100), "unknown power still stops after three seconds");
        gate.resetPreview();
        v.put("power", "preparing_off");
        check(!gate.shouldPlay("parked", v, 9200), "shutdown state blocks preview");
        v.put("power", "off");
        check(!gate.shouldPlay("parked", v, 9210), "confirmed power off blocks preview");
        v.remove("power");
        v.remove("moving");
        check(!gate.shouldPlay("parked", v, 9220), "missing movement flag blocks preview");
        v.put("moving", "0");
        v.remove("gear.park");
        check(!gate.shouldPlay("parked", v, 9225), "missing park flag blocks preview");
        v.put("gear.park", "1");
        v.remove("speed");
        check(!gate.shouldPlay("parked", v, 9230), "missing speed blocks preview");
        v.put("speed", "0");
        check(gate.shouldPlay("parked", v, 9240), "omitted power accepted with all three parked signals");
        v.put("speed", "30");
        v.put("moving", "1");
        v.put("gear.park", "0");
        check(gate.shouldPlay("drive", v, 9300), "confirmed movement allows drive playback with omitted power");
        v.put("power", "-");
        check(gate.shouldPlay("drive", v, 9310), "confirmed movement allows drive playback with unavailable power");
        v.put("gear.park", "1");
        check(!gate.shouldPlay("drive", v, 9320), "park blocks drive even when power is unknown");
        v.remove("gear.park");
        check(!gate.shouldPlay("drive", v, 9330), "unknown gear blocks drive fallback");
        v.put("gear.park", "0");
        v.put("moving", "0");
        check(!gate.shouldPlay("drive", v, 9340), "stopped blocks drive fallback");
        v.remove("moving");
        check(!gate.shouldPlay("drive", v, 9350), "unknown movement blocks drive fallback");
        v.put("moving", "1");
        v.put("speed", "1.9");
        check(!gate.shouldPlay("drive", v, 9360), "low speed blocks drive fallback");
        v.put("speed", "30");
        v.put("power", "off");
        check(!gate.shouldPlay("drive", v, 9370), "confirmed power off blocks drive");
        v.put("power", "preparing_off");
        check(!gate.shouldPlay("drive", v, 9380), "confirmed shutdown blocks drive");
        v.put("power", "logic_on");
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
