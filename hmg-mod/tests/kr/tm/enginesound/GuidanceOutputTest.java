package kr.tm.enginesound;

import java.util.Arrays;

public final class GuidanceOutputTest {
    public static void main(String[] args) throws Exception {
        testOutputFormats();
        testSourceAndPriorityGuard();
        testOwnedChannelLifecycle();
        testNaviWithAvOff();
        testUnownedChannel();
        testRefusedStartAndCleanup();
        System.out.println("PASS mix conversion, guidance priority, Bluetooth source preservation and owned channel lifecycle");
    }

    private static void testOutputFormats() {
        OutputRoute mix = OutputRoute.fromSetting("mix");
        check(mix.usesGuidance() && mix.stream == 12 && mix.sampleRate == 22050 && mix.mono,
                "mix requests the effect route");
        short[] stereo = {300, 100, 500, 300, Short.MAX_VALUE, Short.MAX_VALUE, Short.MAX_VALUE, Short.MAX_VALUE,
                Short.MIN_VALUE, Short.MIN_VALUE, Short.MIN_VALUE, Short.MIN_VALUE, 1000, -1000, 1000, -1000};
        short[] mono = new short[4];
        mix.renderMono(stereo, mono);
        check(Arrays.equals(mono, new short[] {300, 32767, -32768, 0}), "downmix includes both channels and frames");
        OutputRoute navi = OutputRoute.fromSetting("navi");
        check(navi.usesGuidance() && navi.stream == 5 && navi.sampleRate == 44100 && !navi.mono,
                "NAVI can explicitly restore the stereo guidance track");
        OutputRoute media = OutputRoute.fromSetting("media");
        check(!media.usesGuidance() && media.stream == 3 && !media.mono, "existing MEDIA remains selectable");
    }

    private static void testSourceAndPriorityGuard() {
        long at = 1000;
        RouteDiagnostics.Snapshot playing = new RouteDiagnostics.Snapshot(at, "", 15, "ready");
        check(playing.permitsGuidance(1200, -1), "Bluetooth selected and no priority audio");
        check(playing.permitsGuidance(1200, 15), "Bluetooth remains the selected source");
        check(!playing.permitsGuidance(2000, 15), "stop on stale audio readings");
        check(!new RouteDiagnostics.Snapshot(at, "", 33, "ready").permitsGuidance(1200, 15),
                "stop if the engine path displaced the selected Bluetooth source");
        check(!new RouteDiagnostics.Snapshot(at, "", 15, "priority:7").permitsGuidance(1200, 15),
                "yield to stock guidance");
        check(!new RouteDiagnostics.Snapshot(at, "", 15, "unknown").permitsGuidance(1200, -1),
                "missing audio state must not start a channel");
    }

    private static void testOwnedChannelLifecycle() throws Exception {
        FakeMicom micom = new FakeMicom();
        GuidanceChannel channel = channel(micom);
        channel.start(OutputRoute.MIX, 15);
        check(micom.active && micom.volumeGroup == 64 && micom.params.position == 6
                && !micom.params.muteMain && !micom.params.forceUnmute, "open only the owner channel with main audio kept");
        check(channel.stop() && !micom.active && micom.ends == 1, "stop releases the owner channel");
        channel.start(OutputRoute.MIX, 15);
        check(micom.created == 1, "restart reuses the owned channel ID");
        micom.params.name = "stock-navigation";
        check(channel.stop() && micom.ends == 1, "never end a channel after ownership changes");
    }

    private static void testNaviWithAvOff() throws Exception {
        FakeMicom micom = new FakeMicom();
        micom.source = 33;
        GuidanceChannel channel = channel(micom);
        channel.start(OutputRoute.NAVI, 33);
        check(micom.active && micom.volumeGroup == 39 && micom.params.forceUnmute && !micom.params.muteMain,
                "the explicitly selected NAVI route can open guidance in AVOFF like e-ASD");
        check(channel.stop(), "NAVI fallback releases its owned channel");
        micom.source = 15;
        channel.start(OutputRoute.NAVI, 15);
        check(micom.active && !micom.params.forceUnmute, "NAVI keeps the Bluetooth path without requesting AV unmute");
        check(channel.stop(), "NAVI releases its owned channel when Bluetooth is selected");
    }

    private static void testUnownedChannel() throws Exception {
        FakeMicom micom = new FakeMicom();
        micom.params.name = "stock-navigation";
        GuidanceChannel channel = channel(micom);
        try {
            channel.start(OutputRoute.MIX, 15);
            throw new AssertionError("must reject a non-owned channel");
        } catch (IllegalStateException expected) {
            check(micom.starts == 0 && micom.ends == 0 && micom.volumeGroup == -1, "never modify or stop a stock route");
        }
    }

    private static void testRefusedStartAndCleanup() throws Exception {
        FakeMicom micom = new FakeMicom();
        GuidanceChannel channel = channel(micom);
        micom.refuseStart = true;
        try {
            channel.start(OutputRoute.MIX, 15);
            throw new AssertionError("must surface a refused start");
        } catch (IllegalStateException expected) {
            check(!micom.active, "refusal does not leave a route active");
        }
        micom.refuseStart = false;
        channel.start(OutputRoute.MIX, 15);
        micom.refuseEnd = true;
        check(!channel.stop() && micom.active, "failed close remains pending for retry");
        micom.refuseEnd = false;
        check(channel.stop() && !micom.active, "failed close can be retried");
    }

    private static GuidanceChannel channel(FakeMicom micom) {
        return new GuidanceChannel(new RouteDiagnostics.Binding(FakeMicom.class, micom, "ok"));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static final class FakeMicom {
        final StreamParams params = new StreamParams();
        int created, starts, ends;
        int volumeGroup = -1;
        int source = 15;
        boolean active, refuseStart, refuseEnd;

        public int createStreamType(String owner, int channel, int priority) {
            check("kr.tm.enginesound.hmg".equals(owner) && channel == 4 && priority == 1000, "scoped channel request");
            created++;
            return 79;
        }
        public StreamParams getStreamTypeParameter(int id) { return id == 79 ? params : null; }
        public int getCurrentStreamType() { return source; }
        public boolean setStreamTypeParameter(int id, StreamParams value) { return id == 79 && value == params; }
        public boolean setStreamTypeVolumeGroup(int id, int group) {
            check(id == 79, "volume group is confined to the owned route");
            volumeGroup = group;
            return true;
        }
        public boolean startAudio(int id, int a, int b) {
            check(id == 79 && a == 0 && b == 0, "documented start parameters");
            starts++;
            active = !refuseStart;
            return active;
        }
        public boolean endAudio(int id, int a) {
            check(id == 79 && a == 0, "stop only the owned channel");
            ends++;
            if (refuseEnd) return false;
            active = false;
            return true;
        }
        public boolean hasStreamTypeInAudioStack(int id) { return id == 79 && active; }
    }

    public static final class StreamParams {
        String name = "kr.tm.enginesound.hmg";
        int position;
        boolean muteMain = true;
        boolean forceUnmute = true;

        public String getName() { return name; }
        public int getChannel() { return 4; }
        public boolean isMuteMain() { return muteMain; }
        public boolean isForcedAVUnmute() { return forceUnmute; }
        public void setSoundPosition(int value) { position = value; }
        public void setSoundPriority(int value) { check(value == 3, "guidance priority"); }
        public void setMuteMain(boolean value) { muteMain = value; }
        public void setForcedAVUnmute(boolean value) { forceUnmute = value; }
    }
}
