package kr.tm.bttrial;

final class BtMixRouteTest {
    public static void main(String[] args) throws Exception {
        Fake micom = new Fake();
        BtMixRoute route = new BtMixRoute(micom, (name, types, input) -> 0);
        route.open();
        check(micom.starts == 1 && micom.active, "normal route started");
        route.verify();
        route.close();
        check(micom.ends == 1 && !route.blocked(), "only owned stream was stopped");
        micom.priority = true;
        expectFailure(route::open);
        check(micom.starts == 1, "priority audio prevented start");
        micom.priority = false;
        micom.takeover = true;
        expectFailure(route::open);
        route.close();
        check(route.blocked() && micom.ends == 2, "takeover was stopped and locked");
        expectFailure(route::open);
        check(micom.starts == 2, "no new channel activation after takeover");

        micom = new Fake();
        route = new BtMixRoute(micom, (name, types, input) -> 0);
        route.open();
        micom.aux.name = "another-app";
        expectFailure(route::verify);
        expectFailure(route::close);
        check(micom.ends == 0 && route.blocked(), "a different owner's stream is never stopped");

        micom = new Fake();
        micom.source = 33;
        route = new BtMixRoute(micom, (name, types, input) -> 0);
        expectFailure(route::open);
        check(micom.starts == 0, "the Bluetooth music source is required");
        System.out.println("PASS Bluetooth source, priority, takeover lock and channel ownership");
    }

    private static void expectFailure(Step step) throws Exception {
        try { step.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("expected refusal");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    interface Step { void run() throws Exception; }

    public static final class Params {
        String name;
        int channel, volumeGroup;
        boolean muteMain, muteTts, forced;

        Params(String name, int channel, int volumeGroup) {
            this.name = name;
            this.channel = channel;
            this.volumeGroup = volumeGroup;
        }

        public String getName() { return name; }
        public int getChannel() { return channel; }
        public int getVolumeGroup() { return volumeGroup; }
        public boolean isMuteMain() { return muteMain; }
        public boolean isMuteTTS() { return muteTts; }
        public boolean isForcedAVUnmute() { return forced; }
        public void setMuteMain(boolean value) { muteMain = value; }
        public void setMuteTTS(boolean value) { muteTts = value; }
        public void setForcedAVUnmute(boolean value) { forced = value; }
    }

    private static final class Fake implements BtMixRoute.Remote {
        final Params base = new Params("BTSTREAM", 1, 21);
        Params aux;
        int source = 15, starts, ends;
        boolean active, priority, takeover;

        public Object call(String name, Class<?>[] types, Object... inputs) {
            switch (name) {
                case "getCurrentStreamType": return source;
                case "getUserMuteState": return false;
                case "hasStreamTypeInAudioStack":
                    int stream = (Integer) inputs[0];
                    return stream == 80 ? active : stream == 2 && priority;
                case "getStreamTypeParameter": return (Integer) inputs[0] == 15 ? base : aux;
                case "createStreamType":
                    aux = new Params((String) inputs[0], (Integer) inputs[1], 0);
                    return 80;
                case "setStreamTypeParameter": return true;
                case "setStreamTypeVolumeGroup":
                    aux.volumeGroup = (Integer) inputs[1];
                    return true;
                case "startAudio":
                    starts++;
                    active = true;
                    if (takeover) source = 80;
                    return true;
                case "endAudio":
                    check((Integer) inputs[0] == 80, "never end a stock stream");
                    ends++;
                    source = 15;
                    active = false;
                    return true;
                default: throw new AssertionError("unexpected OEM operation " + name);
            }
        }
    }
}
