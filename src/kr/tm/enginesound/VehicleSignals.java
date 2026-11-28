package kr.tm.enginesound;

import android.content.Context;
import android.os.IBinder;
import android.os.SystemClock;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

final class VehicleSignals {
    static final class Sample {
        final Boolean engine;
        final Integer power;
        final Boolean powerOff;
        final double speedKmh;
        final double pedal;
        final String fault;

        Sample(Boolean engine, Integer power, Boolean powerOff, double speedKmh, double pedal, String fault) {
            this.engine = engine;
            this.power = power;
            this.powerOff = powerOff;
            this.speedKmh = speedKmh;
            this.pedal = pedal;
            this.fault = fault;
        }

        boolean running() {
            return Boolean.TRUE.equals(engine) && !Boolean.TRUE.equals(powerOff)
                    && (power == null || (power != 255 && power != 6 && power != 7));
        }

        String describe() {
            return "engine=" + engine + " power=" + power + " powerOff=" + powerOff
                    + " kmh=" + speedKmh + " pedal=" + pedal
                    + (fault.isEmpty() ? "" : " " + fault);
        }
    }

    private final Context app;
    private Getter engine, power, off, speed, fallbackSpeed, pedal;
    private long retryAt;
    private String fault = "";

    VehicleSignals(Context app) {
        this.app = app;
    }

    Sample read() {
        long now = SystemClock.elapsedRealtime();
        if (now >= retryAt && (engine == null || speed == null || power == null || pedal == null)) {
            retryAt = now + 5000;
            connect();
        }
        Boolean running = bool(engine);
        if (running == null) {
            engine = null;
            fault = "BCM 시동 신호 읽기 실패";
        }
        double measured = number(speed);
        double kmh = measured >= 0 && measured < 800 ? measured / 2 : number(fallbackSpeed);
        if (!(kmh >= 0 && kmh < 400)) kmh = Double.NaN;
        double accelerator = number(pedal);
        double normalized = accelerator >= 0 && accelerator <= 100 ? accelerator / 100 : Double.NaN;
        double mode = number(power);
        return new Sample(running, Double.isNaN(mode) ? null : (int) mode, bool(off), kmh, normalized, fault);
    }

    private void connect() {
        fault = "";
        Object bcm = construct("com.hkmc.bcm.BCMManager");
        Object info = instance("com.hkmc.VehicleInfoManager");
        if (bcm == null && info != null) {
            try {
                String name = (String) info.getClass().getField("BCM_SERVICE").get(null);
                bcm = info.getClass().getMethod("getService", String.class).invoke(info, name);
            } catch (Exception e) {
                fault = "BCM: " + code(e);
            }
        }
        if (engine == null) engine = getter(bcm, "getEngineStatusValue");
        if (speed == null) speed = getter(bcm, "getSpeed_KMHUnit");
        if (fallbackSpeed == null) fallbackSpeed = getter(info, "getVehicleSpeed");
        if (off == null || power == null) {
            Object powerManager = construct("com.hkmc.power.MicomPowerManager");
            off = getter(powerManager, "isPowerOff");
            power = getter(powerManager, "getPowerStatus");
        }
        if (pedal == null) {
            try {
                Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
                        .invoke(null, "tm_hscan_service");
                if (binder != null) {
                    Class<?> stub = Class.forName("com.hkmc.telematics.hscan.tm_interface.ITM_HSCANService$Stub");
                    Class<?> api = Class.forName("com.hkmc.telematics.hscan.tm_interface.ITM_HSCANService");
                    Object service = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
                    if (service != null) pedal = new Getter(service, api.getMethod("getAccelPdlVal"));
                }
            } catch (Exception | LinkageError e) {
                if (fault.isEmpty()) fault = "HSCAN: " + code(e);
            }
        }
    }

    private Object construct(String name) {
        try {
            return Class.forName(name).getConstructor(Context.class).newInstance(app);
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    private Object instance(String name) {
        try {
            return Class.forName(name).getMethod("getInstance", Context.class).invoke(null, app);
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    static String code(Throwable failure) {
        if (failure instanceof InvocationTargetException && failure.getCause() != null) failure = failure.getCause();
        return failure.getClass().getSimpleName();
    }

    private static Getter getter(Object receiver, String name) {
        if (receiver == null) return null;
        try {
            return new Getter(receiver, receiver.getClass().getMethod(name));
        } catch (Exception e) {
            return null;
        }
    }

    private static Boolean bool(Getter getter) {
        Object value = getter == null ? null : getter.read();
        return value instanceof Boolean ? (Boolean) value : null;
    }

    private static double number(Getter getter) {
        Object value = getter == null ? null : getter.read();
        return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN;
    }

    private static final class Getter {
        final Object receiver;
        final Method method;

        Getter(Object receiver, Method method) {
            this.receiver = receiver;
            this.method = method;
        }

        Object read() {
            try {
                return method.invoke(receiver);
            } catch (Exception e) {
                return null;
            }
        }
    }
}
