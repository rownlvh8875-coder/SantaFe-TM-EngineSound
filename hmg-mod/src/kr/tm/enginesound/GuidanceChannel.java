package kr.tm.enginesound;

/** Owns one dynamic MICOM channel and releases only that channel. */
final class GuidanceChannel {
    private static final String OWNER = "kr.tm.enginesound.hmg";
    private static final int GUIDANCE = 4;
    private static final int VOICE_VOLUME_GROUP = 39;
    private static final int EFFECT_VOLUME_GROUP = 64;
    private static final Class<?>[] STREAM = {int.class};

    private RouteDiagnostics.Binding micom;
    private int stream = -1;
    private boolean started;

    GuidanceChannel(RouteDiagnostics.Binding micom) {
        this.micom = micom;
    }

    void start(OutputRoute output, int source) throws ReflectiveOperationException {
        if (started) throw new IllegalStateException("NAVI: channel still active");
        if (micom == null || micom.remote == null) micom = RouteDiagnostics.openMicom();
        // Only the explicitly selected NAVI route may request output while the AV source is off.
        boolean avOff = output == OutputRoute.NAVI && source == RouteDiagnostics.AV_OFF_SOURCE
                && currentSource() == RouteDiagnostics.AV_OFF_SOURCE;
        Object params = stream < 0 ? null : params(stream);
        if (!owns(params)) {
            Object id = micom.call("createStreamType", new Class<?>[] {String.class, int.class, int.class},
                    OWNER, GUIDANCE, 1000);
            if (!(id instanceof Integer) || (Integer) id < 0) throw new IllegalStateException("NAVI: no channel");
            stream = (Integer) id;
            params = params(stream);
            if (!owns(params)) throw new IllegalStateException("NAVI: channel ownership not confirmed");
        }
        Class<?> type = params.getClass();
        type.getMethod("setSoundPosition", int.class).invoke(params, 6);
        type.getMethod("setSoundPriority", int.class).invoke(params, 3);
        type.getMethod("setMuteMain", boolean.class).invoke(params, false);
        type.getMethod("setForcedAVUnmute", boolean.class).invoke(params, avOff);
        requireAccepted(micom.call("setStreamTypeParameter", new Class<?>[] {int.class, type}, stream, params),
                "channel parameters");
        requireAccepted(micom.call("setStreamTypeVolumeGroup", new Class<?>[] {int.class, int.class},
                stream, output == OutputRoute.MIX ? EFFECT_VOLUME_GROUP : VOICE_VOLUME_GROUP), "volume group");
        Object applied = params(stream);
        if (!owns(applied) || !Boolean.FALSE.equals(type.getMethod("isMuteMain").invoke(applied))
                || !Boolean.valueOf(avOff).equals(type.getMethod("isForcedAVUnmute").invoke(applied))) {
            throw new IllegalStateException("NAVI: non-muting channel setup not confirmed");
        }
        // If the RPC fails after reaching the service, close must still check the owned channel.
        started = true;
        try {
            if (!Boolean.TRUE.equals(micom.call("startAudio", new Class<?>[] {int.class, int.class, int.class},
                    stream, 0, 0))) throw new IllegalStateException("NAVI: startAudio refused");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            stop();
            throw e;
        }
    }

    boolean stop() {
        if (!started) return true;
        try {
            Object params = params(stream);
            if (owns(params)) {
                Object inStack = micom.call("hasStreamTypeInAudioStack", STREAM, stream);
                if (!Boolean.FALSE.equals(inStack)) {
                    Object ended = micom.call("endAudio", new Class<?>[] {int.class, int.class}, stream, 0);
                    if (Boolean.FALSE.equals(ended)
                            && !Boolean.FALSE.equals(micom.call("hasStreamTypeInAudioStack", STREAM, stream))) {
                        return false;
                    }
                }
            } else {
                stream = -1;
            }
            started = false;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    int currentSource() throws ReflectiveOperationException {
        Object source = micom.call("getCurrentStreamType", new Class<?>[0]);
        return source instanceof Integer ? (Integer) source : -1;
    }

    private Object params(int id) throws ReflectiveOperationException {
        return micom.call("getStreamTypeParameter", STREAM, id);
    }

    private static boolean owns(Object params) throws ReflectiveOperationException {
        if (params == null) return false;
        Class<?> type = params.getClass();
        return OWNER.equals(type.getMethod("getName").invoke(params))
                && Integer.valueOf(GUIDANCE).equals(type.getMethod("getChannel").invoke(params));
    }

    private static void requireAccepted(Object response, String operation) {
        if (Boolean.FALSE.equals(response)) throw new IllegalStateException("NAVI: refused " + operation);
    }
}
