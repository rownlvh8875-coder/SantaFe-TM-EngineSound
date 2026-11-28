package hmgapi.engine;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;

public final class InspectMod {
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        Map<String, Object> config = Json.object(Engine.read(new File(dir, "mod.json")));
        for (String field : Arrays.asList("apps", "hooks", "patches", "projection", "network", "car_events")) {
            if (config.containsKey(field)) throw new AssertionError("Unexpected declaration: " + field);
        }
        ModRuntime.Decl d = ModRuntime.of((String) config.get("id"), config, dir);
        if (!d.errors.isEmpty()) throw new AssertionError(d.errors);
        if (d.services.size() != 1 || !d.apps.isEmpty() || !d.commands.isEmpty()) {
            throw new AssertionError("Expected exactly one Java service and read-only signals");
        }
        ModRuntime.Service service = d.services.get(0);
        if (!"system".equals(service.user) || !"android".equals(service.start) || service.restart
                || !"jar".equals(service.kind) || !"kr.tm.enginesound.HmgEngineAudio".equals(service.cls)) {
            throw new AssertionError("Wrong service runtime profile");
        }
        if (!new HashSet<>(d.readings).equals(new HashSet<>(
                Arrays.asList("power", "speed", "moving", "gear.park", "pedal.accel", "brake.pressure")))) {
            throw new AssertionError("Wrong vehicle readings: " + d.readings);
        }
        Object system = config.get("system");
        requireMatch(system, "TMFL.KOR.0000.V039.001.260902", "260902", true);
        requireMatch(system, "TM_FL.KOR.S5W_M.V039.001.260902", "260902", true);
        requireMatch(system, "TMFL.KOR.0000.V039.001.260507", "260507", false);
        requireMatch(system, "TMFL.USA.0000.V039.001.260902", "260902", false);
        requireMatch(system, "CVEV.KOR.0000.V039.001.260902", "260902", false);
        if (!Version.meetsHmgapi("1.1.0-rc.10", (String) config.get("hmgapi"))
                || Version.meetsHmgapi("1.0.2", (String) config.get("hmgapi"))) {
            throw new AssertionError("Unexpected HMG-API version floor");
        }
        System.out.println("PASS upstream manifest parser, one service, six read-only signals, Korean TM 260902 and HMG-API 1.1 floor");
    }

    private static void requireMatch(Object system, String product, String firmware, boolean expected) {
        SystemCheck.Facts facts = new SystemCheck.Facts("/nonexistent", null);
        facts.f.put("product", product);
        facts.f.put("firmware", firmware);
        String refusal = SystemCheck.check(system, facts);
        if ((refusal == null) != expected) throw new AssertionError(product + " allowed=" + (refusal == null) + ": " + refusal);
    }
}
