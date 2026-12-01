package com.easd.app.audio;

import android.content.Context;
import android.media.AudioManager;
import java.lang.reflect.Field;

public final class TmEffectBusTest {
    public static final class Params {
        String owner = "com.easd.app";
        int channel = 4, group = -1;
        boolean main = true, tts = true, forced = true;
        public String getName() { return owner; }
        public int getChannel() { return channel; }
        public int getVolumeGroup() { return group; }
        public boolean isMuteMain() { return main; }
        public boolean isMuteTTS() { return tts; }
        public boolean isForcedAVUnmute() { return forced; }
        public void setVolumeGroup(int value) { group = value; }
        public void setMuteMain(boolean value) { main = value; }
        public void setMuteTTS(boolean value) { tts = value; }
        public void setForcedAVUnmute(boolean value) { forced = value; }
    }
    public static final class Manager {
        final Params p = new Params(), base = new Params();
        public Manager() { base.owner = "BTSTREAM"; base.channel = 1; base.group = 21; }
        int current = 15, dynamic = 80, priority = -1, starts, ends, creates;
        boolean active, takeOver, ambiguousEnd, throwOnEnd, omitGroup, rejectStart, voiceAtStart, unknownStart;
        public int getCurrentStreamType() { return current; }
        public boolean hasStreamTypeInAudioStack(int id) { return id == dynamic && active || id == priority; }
        public int createStreamType(String owner, int channel, int unusedPriority) {
            check(owner.equals("com.easd.app") && channel == 4, "own request");
            creates++; return dynamic;
        }
        public Params getStreamTypeParameter(int id) { if (id == 15) return base; check(id == dynamic, "read wrong slot"); return p; }
        public boolean setStreamTypeParameter(int id, Params param) {
            check(id == dynamic, "write wrong slot"); if (omitGroup) param.group = -1; return true;
        }
        public boolean startAudio(int id) {
            check(id == dynamic, "start wrong slot"); starts++; active = true;
            if (takeOver) current = dynamic;
            if (voiceAtStart) TmEffectBus.event("onTtsStart");
            if (unknownStart) throw new IllegalStateException("lost reply");
            return !rejectStart;
        }
        public boolean endAudio(int id) {
            check(id == dynamic, "end wrong slot"); ends++; active = false;
            if (throwOnEnd) throw new IllegalStateException("late end failure"); return !ambiguousEnd;
        }
    }
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
    private static void rejected(TmEffectBus bus) throws Exception {
        try { bus.acquire(); } catch (IllegalStateException expected) { return; }
        throw new AssertionError("expected reject");
    }
    private static Field field(String name) throws Exception {
        Field field = TmEffectBus.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void install(TmEffectBus adapter) throws Exception {
        field("bus").set(null, adapter);
        field("androidAudio").set(null, new AudioManager());
        field("retryAt").setLong(null, 0L);
    }

    private static String retry() throws Exception {
        return TmEffectBus.requestRetry();
    }

    private static void verifyManualRecovery() throws Exception {
        Manager manager = new Manager();
        TmEffectBus adapter = new TmEffectBus(manager, "com.easd.app");
        install(adapter);
        manager.unknownStart = true;
        check(TmEffectBus.open(null).contains("재시작"), "quarantine explains process restart after a lost reply");
        check(manager.ends == 1 && !manager.active, "failed start left no active channel");
        manager.unknownStart = false;
        manager.active = true;
        retry();
        TmEffectBus.open(null);
        check(manager.starts == 1 && manager.ends == 1, "retry does not touch a channel still in the stack");
        manager.active = false;
        manager.priority = 3;
        retry();
        TmEffectBus.open(null);
        check(manager.starts == 1, "retry while navigation owns priority keeps quarantine");
        manager.priority = -1;
        retry();
        check(TmEffectBus.open(null).isEmpty() && manager.starts == 2 && manager.creates == 1,
              "verified manual retry reuses the same inactive channel");
        TmEffectBus.close();

        manager = new Manager();
        adapter = new TmEffectBus(manager, "com.easd.app");
        install(adapter);
        manager.dynamic = 69;
        TmEffectBus.open(null);
        retry();
        TmEffectBus.open(null);
        check(manager.creates == 1 && manager.starts == 0, "unknown allocation never retries");

        manager = new Manager();
        adapter = new TmEffectBus(manager, "com.easd.app");
        install(adapter);
        manager.p.owner = "foreign";
        TmEffectBus.open(null);
        retry();
        TmEffectBus.open(null);
        check(manager.creates == 1 && manager.starts == 0 && manager.ends == 0, "foreign owner is never touched");

        String report = TmEffectBus.report();
        check(report.contains("test-display") && report.contains("test-incremental")
                && report.contains("V039.001.260902") && report.contains("BTSTREAM")
                && report.contains("foreign") && report.contains("CH=4"),
              "diagnostic gives build IDs plus observed base and mismatched aux owner");
    }

    private static void verifyTakeoverCannotBeRearmed(boolean late, boolean rejected, boolean lostReply)
            throws Exception {
        Manager manager = new Manager();
        install(new TmEffectBus(manager, "com.easd.app"));
        manager.takeOver = !late;
        manager.rejectStart = rejected;
        manager.unknownStart = lostReply;

        String stopped = TmEffectBus.open(null);
        if (late) {
            check(stopped.isEmpty(), "late takeover starts with healthy Bluetooth audio");
            manager.current = manager.dynamic;
            check(!TmEffectBus.healthy(), "health check sees late takeover");
            TmEffectBus.close();
        } else {
            check(!stopped.isEmpty(), "opening detects takeover");
        }
        check(manager.starts == 1 && manager.ends == 1 && !manager.active, "takeover is cleaned up once");

        // As on the head unit, the user can restore BT manually before trying the button.
        manager.current = 15;
        String retryMessage = retry();
        String parkedTrialMessage = TmEffectBus.open(null);
        retry();
        TmEffectBus.open(null);
        check(manager.starts == 1 && manager.creates == 1 && manager.current == 15 && manager.ends == 1,
              "manual retry and parked test must not seize Bluetooth a second time");
        check(retryMessage.contains("음악 소스") && !retryMessage.contains("재시도 준비")
                && parkedTrialMessage.contains("음악 소스"), "stop reason survives cleanup and retry");
    }

    private static void verifyMissingOemIsCached() throws Exception {
        install(null);
        final int[] lookups = {0};
        Context context = new Context() {
            @Override public Object getSystemService(String name) { lookups[0]++; return new AudioManager(); }
        };
        String unavailable = TmEffectBus.open(context);
        field("retryAt").setLong(null, 0L); // simulate a tick after the transient backoff
        check(unavailable.equals(TmEffectBus.open(context)) && lookups[0] == 1,
              "missing vendor APIs should be detected only once");
    }

    public static void main(String[] args) throws Exception {
        Manager m = new Manager();
        TmEffectBus bus = new TmEffectBus(m, "com.easd.app");
        bus.acquire(); bus.acquire(); bus.checkLive();
        check(m.starts == 1 && m.creates == 1 && m.p.group == 64 && !m.p.main && !m.p.tts && !m.p.forced, "setup");
        m.ambiguousEnd = true;
        bus.release(); bus.release();
        check(m.ends == 1 && m.current == 15, "idempotent cleanup");
        bus.acquire(); m.throwOnEnd = true; bus.release();
        check(m.ends == 2 && m.creates == 1, "reuse plus end readback");
        TmEffectBus.event("onTtsStart"); TmEffectBus.event("onRingStart");
        TmEffectBus.event("onTtsEnd"); rejected(bus);
        TmEffectBus.event("onRingEnd");
        m.current = 33; rejected(bus);
        m.current = 15; m.base.group = 5; rejected(bus); m.base.group = 21; m.priority = 3; rejected(bus);
        m.priority = -1; m.omitGroup = true; rejected(bus);
        check(m.starts == 2 && m.ends == 2, "no writes to base/priority and no start without readback");
        m.omitGroup = false; bus.acquire();
        m.p.owner = "recycled"; try { bus.release(); throw new AssertionError("owner changed"); }
        catch (IllegalStateException expected) { }
        m.p.owner = "com.easd.app"; try { bus.release(); throw new AssertionError("owner restored"); }
        catch (IllegalStateException expected) { }
        check(m.ends == 2, "foreign slot quarantine");
        m = new Manager(); m.takeOver = true;
        bus = new TmEffectBus(m, "com.easd.app");
        rejected(bus); bus.release(); m.current = 15; rejected(bus);
        check(m.starts == 1 && m.ends == 1 && m.creates == 1, "main-source takeover not repeated");
        m = new Manager(); m.rejectStart = true;
        bus = new TmEffectBus(m, "com.easd.app"); rejected(bus); bus.release();
        m.rejectStart = false; bus.acquire(); bus.release();
        check(m.starts == 2 && m.ends == 2 && m.creates == 1, "explicit false is retryable after cleanup");
        m = new Manager(); m.voiceAtStart = true;
        bus = new TmEffectBus(m, "com.easd.app"); rejected(bus); bus.release(); rejected(bus);
        m.voiceAtStart = false; TmEffectBus.event("onTtsEnd"); bus.acquire(); bus.release();
        check(m.starts == 2 && m.ends == 2, "announcement interleaved with start recovers");
        m = new Manager(); m.unknownStart = true;
        bus = new TmEffectBus(m, "com.easd.app");
        try { bus.acquire(); throw new AssertionError("reply missing"); }
        catch (java.lang.reflect.InvocationTargetException expected) { }
        bus.release(); m.unknownStart = false; rejected(bus);
        check(m.starts == 1 && m.ends == 1, "unknown start quarantined");
        m = new Manager(); m.dynamic = 69;
        bus = new TmEffectBus(m, "com.easd.app"); rejected(bus); rejected(bus);
        check(m.starts == 0 && m.ends == 0 && m.creates == 1, "OEM reserved slot");
        m = new Manager(); m.active = true;
        bus = new TmEffectBus(m, "com.easd.app"); rejected(bus); bus.release();
        check(m.starts == 0 && m.ends == 0, "foreign active slot");
        TmEffectBus.event("onBtVoiceStartSampling"); m.active = false;
        bus = new TmEffectBus(m, "com.easd.app"); rejected(bus);
        TmEffectBus.event("onBtVoiceEnd"); bus.acquire(); bus.release();
        verifyManualRecovery();
        verifyTakeoverCannotBeRearmed(false, false, false);
        verifyTakeoverCannotBeRearmed(false, true, false);
        verifyTakeoverCannotBeRearmed(false, false, true);
        verifyTakeoverCannotBeRearmed(true, false, false);
        verifyMissingOemIsCached();
        System.out.println("TM effect lease, manual recovery and absent OEM diagnostics passed");
    }
}
