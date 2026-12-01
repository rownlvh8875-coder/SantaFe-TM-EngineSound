package hmgapi.engine;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class InspectTrial {
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        Map<String, Object> config = Json.object(Engine.read(new File(dir, "mod.json")));
        for (String key : Arrays.asList("apps", "hooks", "patches", "projection", "network", "car_events")) {
            require(!config.containsKey(key), key);
        }
        ModRuntime.Decl decl = ModRuntime.of((String) config.get("id"), config, dir);
        require(decl.errors.isEmpty(), decl.errors);
        require(decl.services.size() == 1 && decl.apps.isEmpty() && decl.commands.isEmpty(), "service-only mod");
        ModRuntime.Service svc = decl.services.get(0);
        require("jar".equals(svc.kind) && "android".equals(svc.start) && "system".equals(svc.user)
                && !svc.restart && "kr.tm.bttrial.ParkedTrialService".equals(svc.cls), "service profile");
        require(decl.usb.equals(Arrays.asList("SantaFeBtTrial")), "report folder");
        require(decl.readings.equals(Arrays.asList("power", "speed", "moving", "gear.park")), "read-only signals");

        Object system = config.get("system");
        checkSystem(system, "TM_FL.KOR.S5W_M.V039.001.260902", "260902", true);
        checkSystem(system, "TMFL.KOR.S5W_M.V039.001.260902", "260902", true);
        checkSystem(system, "TM_FL.KOR.S5W_M.V039.001.260507", "260507", false);
        checkSystem(system, "TM_FL.USA.S5W_M.V039.001.260902", "260902", false);
        checkSystem(system, "CVEV.KOR.S5W_M.V039.001.260902", "260902", false);
        require(Version.meetsHmgapi("1.1.0-rc.10", (String) config.get("hmgapi")), "rc.10 compatibility");

        Map<String, Object> settings = Json.object(Engine.read(new File(dir, "settings.json")));
        Object entry = ((List<?>) settings.get("settings")).get(0);
        require(entry instanceof Map && "off".equals(((Map<?, ?>) entry).get("default")), "off by default");
        System.out.println("PASS signed package declarations, Settings default off, HMG-API rc.10, Korean TM 260902");
    }

    private static void checkSystem(Object system, String product, String firmware, boolean matches) {
        SystemCheck.Facts facts = new SystemCheck.Facts("/nonexistent", null);
        facts.f.put("product", product);
        facts.f.put("firmware", firmware);
        require((SystemCheck.check(system, facts) == null) == matches, product);
    }

    private static void require(boolean condition, Object label) {
        if (!condition) throw new AssertionError(label);
    }
}
