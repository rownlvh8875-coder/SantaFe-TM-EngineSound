package kr.tm.enginesound;

import android.content.Context;

import java.lang.reflect.Method;

final class HeadUnitAudio {
    private final String owner;
    private final Object manager;
    private final Class<?> type;
    private final Method current;
    private int ownStream = -1;

    HeadUnitAudio(Context context) {
        owner = context.getPackageName();
        Class<?> managerClass = null;
        Object service = null;
        Method currentGetter = null;
        try {
            managerClass = Class.forName("com.hkmc.media.MicomAudioManager");
            service = managerClass.getConstructor(Context.class).newInstance(context);
            currentGetter = managerClass.getMethod("getCurrentStreamType");
        } catch (Exception | LinkageError ignored) {
            // Android MEDIA remains available without the head unit's vendor framework.
        }
        type = managerClass;
        manager = service;
        current = currentGetter;
    }

    int currentSource() {
        if (current == null) return -1;
        try {
            return (Integer) current.invoke(manager);
        } catch (Exception e) {
            return -1;
        }
    }

    String openGuidance() {
        if (manager == null) return "NAVI: 차량 오디오 서비스에 연결할 수 없습니다";
        if (!close()) return "NAVI: 이전 오디오 채널을 정리하지 못했습니다";
        try {
            int id = (Integer) type.getMethod("createStreamType", String.class, int.class, int.class)
                    .invoke(manager, owner, 4, 1000);
            Method read = type.getMethod("getStreamTypeParameter", int.class);
            Object config = id < 0 ? null : read.invoke(manager, id);
            if (config == null || !owner.equals(config.getClass().getMethod("getName").invoke(config))
                    || !Integer.valueOf(4).equals(config.getClass().getMethod("getChannel").invoke(config))) {
                return "NAVI: 앱 전용 안내음 채널을 확인할 수 없습니다";
            }
            ownStream = id;
            Class<?> configType = config.getClass();
            configType.getMethod("setSoundPosition", int.class).invoke(config, 6);
            configType.getMethod("setSoundPriority", int.class).invoke(config, 3);
            configType.getMethod("setMuteMain", boolean.class).invoke(config, false);
            Object applied = type.getMethod("setStreamTypeParameter", int.class, configType)
                    .invoke(manager, id, config);
            Object group = type.getMethod("setStreamTypeVolumeGroup", int.class, int.class)
                    .invoke(manager, id, 39);
            if (!Boolean.FALSE.equals(applied) && !Boolean.FALSE.equals(group)
                    && Boolean.TRUE.equals(type.getMethod("startAudio", int.class).invoke(manager, id))) {
                return "";
            }
            close();
            return "NAVI: 차량에서 안내음 시작을 거절했습니다";
        } catch (Exception | LinkageError e) {
            close();
            return "NAVI: " + VehicleSignals.code(e);
        }
    }

    boolean close() {
        int id = ownStream;
        if (id < 0) return true;
        try {
            Object config = type.getMethod("getStreamTypeParameter", int.class).invoke(manager, id);
            if (config != null && owner.equals(config.getClass().getMethod("getName").invoke(config))
                    && Integer.valueOf(4).equals(config.getClass().getMethod("getChannel").invoke(config))) {
                Object ended = type.getMethod("endAudio", int.class).invoke(manager, id);
                if (Boolean.FALSE.equals(ended)) {
                    Object active = type.getMethod("hasStreamTypeInAudioStack", int.class).invoke(manager, id);
                    if (!Boolean.FALSE.equals(active)) return false;
                }
            }
            ownStream = -1;
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
