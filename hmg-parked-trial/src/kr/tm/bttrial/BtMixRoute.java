package kr.tm.bttrial;

/** Controls one owned MICOM effect channel while the existing Bluetooth music source stays selected. */
final class BtMixRoute {
    private static final String OWNER = "kr.tm.bttrial.hmg";
    private static final int BT_SOURCE = 15, EFFECT_CHANNEL = 4, EFFECT_GROUP = 64;
    private static final int[] PRIORITY = {2, 3, 5, 6, 7, 9, 10, 18, 20, 21, 25, 31, 34, 35, 36, 57, 63, 69, 70};
    private static final Class<?>[] NONE = {}, SLOT = {int.class};
    private final Remote micom, androidAudio;
    private int slot = -1;
    private boolean attempted, locked;

    interface Remote {
        Object call(String name, Class<?>[] types, Object... values) throws ReflectiveOperationException;
    }

    BtMixRoute(Remote micom, Remote androidAudio) {
        this.micom = micom;
        this.androidAudio = androidAudio;
    }

    static BtMixRoute connect() throws ReflectiveOperationException {
        return new BtMixRoute(bind("com.hkmc.micom.audiosetup", "com.hkmc.media.IMicomAudioService"),
                bind("audio", "android.media.IAudioService"));
    }

    private static Remote bind(String service, String className) throws ReflectiveOperationException {
        Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
                .invoke(null, service);
        require(binder != null, "오디오 서비스 미지원: " + service);
        Class<?> type = Class.forName(className);
        Object remote = Class.forName(className + "$Stub").getMethod("asInterface", Class.forName("android.os.IBinder"))
                .invoke(null, binder);
        require(remote != null, "오디오 인터페이스를 연결할 수 없음");
        return new Remote() {
            @Override public Object call(String method, Class<?>[] signature, Object... values)
                    throws ReflectiveOperationException {
                return type.getMethod(method, signature).invoke(remote, values);
            }
        };
    }

    void open() throws ReflectiveOperationException {
        require(!locked && !attempted, "이전 오디오 경로 상태 미확인 · 모드를 껐다 켜야 합니다");
        available();
        Object base = micom.call("getStreamTypeParameter", SLOT, BT_SOURCE);
        require(base != null && "BTSTREAM".equals(read(base, "getName"))
                && Integer.valueOf(1).equals(read(base, "getChannel"))
                && Integer.valueOf(21).equals(read(base, "getVolumeGroup")), "TM 블루투스 채널 확인 실패");

        if (slot < 0) {
            locked = true;
            Object assigned = micom.call("createStreamType", new Class<?>[]{String.class, int.class, int.class},
                    OWNER, EFFECT_CHANNEL, 1000);
            require(assigned instanceof Integer && (Integer) assigned > 70, "시험 채널 번호 확인 실패");
            slot = (Integer) assigned;
            locked = false;
        }
        Object params = owned();
        if (!Boolean.FALSE.equals(active(slot))) {
            locked = true;
            throw new IllegalStateException("시험 채널을 다른 세션에서 사용 중");
        }
        setFalse(params, "setMuteMain");
        setFalse(params, "setMuteTTS");
        setFalse(params, "setForcedAVUnmute");
        require(!Boolean.FALSE.equals(micom.call("setStreamTypeParameter", new Class<?>[]{int.class, params.getClass()},
                slot, params)), "시험 채널 설정 거부");
        require(!Boolean.FALSE.equals(micom.call("setStreamTypeVolumeGroup", new Class<?>[]{int.class, int.class},
                slot, EFFECT_GROUP)), "효과음 볼륨 그룹 설정 거부");
        checkParameters(owned());
        available();

        attempted = true;
        locked = true;
        require(Boolean.TRUE.equals(micom.call("startAudio", new Class<?>[]{int.class, int.class, int.class},
                slot, 0, 0)), "시험 채널 시작 확인 실패");
        verify();
        locked = false;
    }

    void verify() throws ReflectiveOperationException {
        try {
            available();
            require(Boolean.TRUE.equals(active(slot)), "시험 채널이 재생 목록에서 빠짐");
            checkParameters(owned());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            // Any post-start route change is treated as ambiguous until this service is restarted.
            locked = true;
            throw failure;
        }
    }

    void close() throws ReflectiveOperationException {
        if (!attempted) return;
        boolean wasLocked = locked;
        locked = true;
        owned();
        if (!Boolean.FALSE.equals(active(slot))) {
            micom.call("endAudio", new Class<?>[]{int.class, int.class}, slot, 0);
            owned();
        }
        require(Boolean.FALSE.equals(active(slot)), "시험 채널 종료 미확인");
        attempted = false;
        locked = wasLocked;
    }

    boolean blocked() {
        return locked;
    }

    private void available() throws ReflectiveOperationException {
        require(Integer.valueOf(BT_SOURCE).equals(micom.call("getCurrentStreamType", NONE)),
                "블루투스 음악 소스(15)가 바뀌었거나 확인되지 않음");
        require(Boolean.FALSE.equals(micom.call("getUserMuteState", NONE)), "차량 음소거 상태 확인 실패");
        require(Integer.valueOf(0).equals(androidAudio.call("getMode", NONE)), "통화 또는 Android 오디오 상태 확인 실패");
        for (int id : PRIORITY) {
            require(Boolean.FALSE.equals(active(id)), "순정 안내·통화·알림 채널 확인 실패: " + id);
        }
    }

    private Object active(int id) throws ReflectiveOperationException {
        return micom.call("hasStreamTypeInAudioStack", SLOT, id);
    }

    private Object owned() throws ReflectiveOperationException {
        Object params = micom.call("getStreamTypeParameter", SLOT, slot);
        if (params == null || !OWNER.equals(read(params, "getName"))
                || !Integer.valueOf(EFFECT_CHANNEL).equals(read(params, "getChannel"))) {
            locked = true;
            throw new IllegalStateException("시험 채널 소유권 확인 실패");
        }
        return params;
    }

    private static void checkParameters(Object params) throws ReflectiveOperationException {
        require(Integer.valueOf(EFFECT_GROUP).equals(read(params, "getVolumeGroup"))
                && Boolean.FALSE.equals(read(params, "isMuteMain"))
                && Boolean.FALSE.equals(read(params, "isMuteTTS"))
                && Boolean.FALSE.equals(read(params, "isForcedAVUnmute")), "비음소거 효과음 설정 확인 실패");
    }

    private static Object read(Object params, String getter) throws ReflectiveOperationException {
        return params.getClass().getMethod(getter).invoke(params);
    }

    private static void setFalse(Object params, String setter) throws ReflectiveOperationException {
        params.getClass().getMethod(setter, boolean.class).invoke(params, false);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
