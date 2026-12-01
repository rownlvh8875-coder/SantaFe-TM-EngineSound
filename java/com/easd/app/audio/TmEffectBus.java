package com.easd.app.audio;

import android.content.Context;
import android.media.AudioManager;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Local experimental route for the Santa Fe TM. OEM channel IDs and Android stream IDs differ. */
public final class TmEffectBus {
    static final int BASE = 15, CHANNEL = 4, GROUP = 64;
    private static final int[] PRIORITY_SLOTS = {2, 3, 7, 10, 57, 69, 70};
    private static final String[] VOICES = {"NavigationVoice", "Tts", "Vui", "Ring", "BtVoice",
        "DiPOCall", "DiPORing", "Announce", "BtSiri", "DiPOSiri", "UvoBlueLink", "VoiceRec", "RearTalk"};
    private static volatile int voiceMask;
    private static final Object EVENT_LOCK = new Object();
    private static TmEffectBus bus;
    private static AudioManager androidAudio;
    private static String detail = "";
    private static long retryAt, recheckAt;
    private final Object manager;
    private final String owner;
    private final Method current, stack, create, params, update, begin, end;
    private final Method name, channel, group, muteMain, muteTts, force;
    private final Method setGroup, setMuteMain, setMuteTts, setForce;
    private boolean uncertainAllocation, attempted, confirmed, restricted, ownerLost;
    private int slot = -1;

    TmEffectBus(Object manager, String owner) throws Exception {
        this.manager = manager;
        this.owner = owner;
        Class<?> m = manager.getClass(), i = Integer.TYPE, b = Boolean.TYPE;
        current = m.getMethod("getCurrentStreamType");
        stack = m.getMethod("hasStreamTypeInAudioStack", i);
        create = m.getMethod("createStreamType", String.class, i, i);
        params = m.getMethod("getStreamTypeParameter", i);
        Class<?> p = params.getReturnType();
        update = m.getMethod("setStreamTypeParameter", i, p);
        begin = m.getMethod("startAudio", i);
        end = m.getMethod("endAudio", i);
        name = p.getMethod("getName");
        channel = p.getMethod("getChannel");
        group = p.getMethod("getVolumeGroup");
        muteMain = p.getMethod("isMuteMain");
        muteTts = p.getMethod("isMuteTTS");
        force = p.getMethod("isForcedAVUnmute");
        setGroup = p.getMethod("setVolumeGroup", i);
        setMuteMain = p.getMethod("setMuteMain", b);
        setMuteTts = p.getMethod("setMuteTTS", b);
        setForce = p.getMethod("setForcedAVUnmute", b);
    }

    /** The OEM can call back while an operation is waiting. Do not take the lifecycle lock here. */
    public static void event(String event) {
        if (event == null || !event.startsWith("on")) return;
        if ("onBtVoiceStartSampling".equals(event)) event = "onBtVoiceStart";
        boolean start = event.endsWith("Start");
        if (!start && !event.endsWith("End")) return;
        String voice = event.substring(2, event.length() - (start ? 5 : 3));
        for (int i = 0; i < VOICES.length; i++) {
            if (VOICES[i].equals(voice)) {
                synchronized (EVENT_LOCK) {
                    voiceMask = start ? voiceMask | (1 << i) : voiceMask & ~(1 << i);
                }
                return;
            }
        }
    }

    public static synchronized String open(Context context) {
        long now = System.nanoTime();
        if (bus != null && (bus.restricted || (bus.uncertainAllocation && bus.slot < 0))) return detail;
        if (retryAt != 0 && now - retryAt < 0) return detail;
        try {
            if (bus == null) {
                Context app = context.getApplicationContext();
                androidAudio = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                Object oem = Class.forName("com.hkmc.media.MicomAudioManager")
                    .getConstructor(Context.class).newInstance(app);
                bus = new TmEffectBus(oem, app.getPackageName());
            }
            normalAndroidAudio();
            bus.acquire();
            retryAt = 0;
            recheckAt = 0;
            detail = "BT 15 / CH4 / VG64 / PCM 44.1 kHz stereo / stream 12";
            return "";
        } catch (Exception failure) {
            detail = "BT MIX: " + describe(failure);
            cleanupAfterFailure();
            retryAt = now + 1500000000L;
            return detail;
        } catch (LinkageError unavailable) {
            detail = "BT MIX: " + unavailable.getClass().getSimpleName();
            cleanupAfterFailure();
            retryAt = now + 1500000000L;
            return detail;
        }
    }

    /** Called from the existing service model tick. Events invalidate a good snapshot immediately. */
    public static synchronized boolean healthy() {
        if (bus == null || !bus.confirmed) return false;
        try {
            require(voiceMask == 0, "통화 또는 음성 안내");
            long now = System.nanoTime();
            if (recheckAt == 0 || now - recheckAt >= 0) {
                recheckAt = now + 250000000L;
                normalAndroidAudio();
                bus.checkLive();
            }
            return true;
        } catch (Exception failure) {
            detail = "BT MIX: " + describe(failure);
            retryAt = System.nanoTime() + 1500000000L;
            return false;
        } catch (LinkageError failure) {
            detail = "BT MIX: " + failure.getClass().getSimpleName();
            retryAt = System.nanoTime() + 1500000000L;
            return false;
        }
    }

    public static synchronized String status() { return detail; }

    public static synchronized void pcmError(String message) {
        detail = "BT MIX PCM: " + message;
        retryAt = System.nanoTime() + 3000000000L;
    }

    public static synchronized void close() {
        cleanupAfterFailure();
        recheckAt = 0;
    }

    private static void cleanupAfterFailure() {
        if (bus == null) return;
        try { bus.release(); }
        catch (Exception failure) { bus.restricted = true; detail = "BT MIX 종료: " + describe(failure); }
        catch (LinkageError failure) { bus.restricted = true; detail = "BT MIX 종료: " + failure.getClass().getSimpleName(); }
    }

    private static void normalAndroidAudio() {
        require(androidAudio != null && androidAudio.getMode() == AudioManager.MODE_NORMAL, "통화 상태 확인 대기");
    }

    private void available() throws Exception {
        int selected = selectedSource();
        require(voiceMask == 0, "통화 또는 음성 안내");
        require(selected == BASE, "블루투스 음악 소스 15 대기");
        for (int id : PRIORITY_SLOTS)
            require(Boolean.FALSE.equals(stack.invoke(manager, id)), "순정 안내/통화 채널 " + id);
    }

    private Object owned() throws Exception {
        require(!ownerLost, "채널 소유권 미확인");
        Object p = params.invoke(manager, slot);
        if (p == null || !owner.equals(name.invoke(p)) || !Integer.valueOf(CHANNEL).equals(channel.invoke(p))) {
            restricted = true;
            ownerLost = true;
            throw new IllegalStateException("채널 소유자/번호 불일치");
        }
        return p;
    }

    private void verifyParams(Object p) throws Exception {
        require(Integer.valueOf(GROUP).equals(group.invoke(p))
            && Boolean.FALSE.equals(muteMain.invoke(p)) && Boolean.FALSE.equals(muteTts.invoke(p))
            && Boolean.FALSE.equals(force.invoke(p)), "보조 채널 설정 읽기 실패");
    }

    void acquire() throws Exception {
        require(!restricted, "보조 채널 상태 불확실");
        if (confirmed) { checkLive(); return; }
        if (attempted) release();
        available();
        Object base = params.invoke(manager, BASE);
        require(base != null && "BTSTREAM".equals(name.invoke(base))
            && Integer.valueOf(1).equals(channel.invoke(base))
            && Integer.valueOf(21).equals(group.invoke(base)), "싼타페 TM 음악 채널 확인 실패");
        if (slot < 0) {
            require(!uncertainAllocation, "채널 할당 결과 미확인");
            uncertainAllocation = true;
            int id = (Integer) create.invoke(manager, owner, CHANNEL, 1000);
            if (id < 0) {
                uncertainAllocation = false;
                throw new IllegalStateException("보조 채널 할당 거부");
            }
            // The TM logs place the manufacturer's known stream IDs through SYSTEM_ALARM (70).
            require(id > 70, "순정 또는 미확인 채널 " + id);
            slot = id;
        }
        Object p = owned();
        if (!Boolean.FALSE.equals(stack.invoke(manager, slot))) {
            restricted = true;
            throw new IllegalStateException("다른 세션에서 사용 중");
        }
        set(setGroup, p, GROUP);
        set(setMuteMain, p, false);
        set(setMuteTts, p, false);
        if (!Boolean.FALSE.equals(force.invoke(p))) set(setForce, p, false);
        set(update, manager, slot, p);
        verifyParams(owned());
        available();
        attempted = true;
        Object result;
        try {
            result = begin.invoke(manager, slot);
        } catch (Exception unknownStart) {
            restricted = true;
            throw unknownStart;
        }
        if (!Boolean.TRUE.equals(result)) {
            if (!Boolean.FALSE.equals(result)) restricted = true;
            selectedSource(); // A negative reply can still have taken over the main source.
            throw new IllegalStateException("보조 채널 시작 거부");
        }
        // A navigation/call event may have arrived inside startAudio. Yield and allow the next
        // ordinary retry after cleanup; an actual takeover is independently quarantined below.
        checkLive();
        confirmed = true;
    }

    private int selectedSource() throws Exception {
        int selected;
        try {
            selected = (Integer) current.invoke(manager);
            require(selected >= 0, "현재 오디오 소스 미확인");
        } catch (Exception uncertainSource) {
            if (attempted) restricted = true;
            throw uncertainSource;
        }
        if (slot >= 0 && selected == slot) {
            restricted = true;
            throw new IllegalStateException("보조 채널이 음악 소스를 점유함");
        }
        return selected;
    }

    void checkLive() throws Exception {
        available();
        require(Boolean.TRUE.equals(stack.invoke(manager, slot)), "보조 채널이 재생 목록에 없음");
        verifyParams(owned());
    }

    void release() throws Exception {
        confirmed = false;
        if (!attempted) return;
        owned();
        if (Boolean.TRUE.equals(stack.invoke(manager, slot))) {
            // endAudio can report false or throw after successfully removing the app stream.
            try { end.invoke(manager, slot); } catch (InvocationTargetException uncertain) { }
            owned();
        }
        require(Boolean.FALSE.equals(stack.invoke(manager, slot)), "종료 확인 대기");
        attempted = false;
    }

    private static void set(Method m, Object o, Object... values) throws Exception {
        Object result = m.invoke(o, values);
        require(m.getReturnType() == Void.TYPE || Boolean.TRUE.equals(result), "설정 거부 " + m.getName());
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private static String describe(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) t = t.getCause();
        String message = t.getMessage();
        return message == null ? t.getClass().getSimpleName() : message;
    }
}
