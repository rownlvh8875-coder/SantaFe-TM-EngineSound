package kr.tm.enginesound;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Reads audio routing status through the services that already own it. */
final class RouteDiagnostics {
    static final int BLUETOOTH_SOURCE = 15;
    static final int AV_OFF_SOURCE = 33;
    private static final int MUSIC = 3;
    private static final Class<?>[] NO_TYPES = new Class<?>[0];
    private static final Class<?>[] STREAM_TYPE = {int.class};
    // Factory voice, phone, alert, and navigation sources. BTSTREAM (15) is music.
    private static final int[] PRIORITY_STREAMS = {2, 3, 5, 6, 7, 9, 10, 18, 20, 21, 25, 31, 34, 35, 36, 57, 63, 69, 70};

    Snapshot capture(long now, boolean checkGuidance) {
        Binding android = Binding.open("audio", "android.media.IAudioService");
        Binding micom = openMicom();
        Object source = micom.read("getCurrentStreamType", NO_TYPES);
        Object mute = micom.read("getUserMuteState", NO_TYPES);
        Object androidMode = android.read("getMode", NO_TYPES);
        int sourceId = source instanceof Integer ? (Integer) source : -1;
        String guidance = checkGuidance ? guidanceState(micom, sourceId, mute, androidMode) : "unused";
        String sourceStatus = show(source);
        if (sourceId == BLUETOOTH_SOURCE) sourceStatus += "(BTSTREAM)";
        if (sourceId == AV_OFF_SOURCE) sourceStatus += "(AVOFF)";
        Object devices = outputDevices();
        String deviceMask = devices instanceof Integer && (Integer) devices >= 0
                ? "0x" + Integer.toHexString((Integer) devices) : "?";
        return new Snapshot(now,
                "source=" + sourceStatus + " micomMode=" + show(micom.read("getAudioMode", NO_TYPES))
                + " micomMute=" + show(mute)
                + " musicVol=" + show(android.read("getStreamVolume", STREAM_TYPE, MUSIC))
                + "/" + show(android.read("getStreamMaxVolume", STREAM_TYPE, MUSIC))
                + " musicMute=" + show(android.read("isStreamMute", STREAM_TYPE, MUSIC))
                + " androidMode=" + show(androidMode)
                + " musicDevices=" + deviceMask
                + " micomApi=" + micom.status + " androidApi=" + android.status, sourceId, guidance);
    }

    static Binding openMicom() {
        return Binding.open("com.hkmc.micom.audiosetup", "com.hkmc.media.IMicomAudioService");
    }

    private static String guidanceState(Binding micom, int source, Object mute, Object androidMode) {
        if (source < 0 || mute == null || androidMode == null) return "unknown";
        if (!Boolean.FALSE.equals(mute)) return "muted";
        if (!Integer.valueOf(0).equals(androidMode)) return "phone:" + androidMode;
        for (int stream : PRIORITY_STREAMS) {
            if (source == stream) return "priority:" + stream;
            Object busy = micom.read("hasStreamTypeInAudioStack", STREAM_TYPE, stream);
            if (Boolean.TRUE.equals(busy)) return "priority:" + stream;
            if (!Boolean.FALSE.equals(busy)) return "unknown";
        }
        return "ready";
    }

    private static Object outputDevices() {
        try {
            return Class.forName("android.media.AudioSystem")
                    .getMethod("getDevicesForStream", int.class).invoke(null, MUSIC);
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    private static String show(Object value) {
        return value == null ? "?" : value.toString();
    }

    static final class Snapshot {
        private final long at;
        private final String fields;
        final int source;
        private final String guidance;

        Snapshot(long at, String fields, int source, String guidance) {
            this.at = at;
            this.fields = fields;
            this.source = source;
            this.guidance = guidance;
        }

        boolean permitsGuidance(long now, int preservedSource) {
            long age = now - at;
            return age >= 0 && age <= 500 && "ready".equals(guidance)
                    && (preservedSource < 0 || preservedSource == source);
        }

        String describe(long now) {
            long age = now - at;
            return age >= 0 && age <= 1700 ? " audioAgeMs=" + age + " " + fields + " guidance=" + guidance
                    : " audioStatus=stale";
        }
    }

    static final class Binding {
        final Class<?> type;
        final Object remote;
        final String status;

        Binding(Class<?> type, Object remote, String status) {
            this.type = type;
            this.remote = remote;
            this.status = status;
        }

        static Binding open(String name, String interfaceName) {
            try {
                Class<?> binderType = Class.forName("android.os.IBinder");
                Method getService = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
                Object binder = getService.invoke(null, name);
                if (binder == null) return new Binding(null, null, "not-found");
                Class<?> iface = Class.forName(interfaceName);
                Object remote = Class.forName(interfaceName + "$Stub")
                        .getMethod("asInterface", binderType).invoke(null, binder);
                return remote == null ? new Binding(null, null, "no-interface") : new Binding(iface, remote, "ok");
            } catch (Exception | LinkageError e) {
                Throwable cause = e instanceof InvocationTargetException ? e.getCause() : e;
                return new Binding(null, null, (cause == null ? e : cause).getClass().getSimpleName());
            }
        }

        Object read(String name, Class<?>[] types, Object... args) {
            try {
                return call(name, types, args);
            } catch (Exception | LinkageError e) {
                return null;
            }
        }

        Object call(String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
            if (type == null || remote == null) throw new IllegalStateException("audio service: " + status);
            return type.getMethod(name, types).invoke(remote, args);
        }
    }
}
