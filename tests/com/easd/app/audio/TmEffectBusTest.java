package com.easd.app.audio;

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
        System.out.println("TM effect lease tests passed");
    }
}
