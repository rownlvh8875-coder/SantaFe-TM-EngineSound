package com.easd.app.vehicle;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** One observation per existing signal scan. No RPM unit or gear is inferred. */
public final class RawEngSpeed {
    private static final String LABEL = "tmu.getEngSpeed raw = ";

    private RawEngSpeed() {}

    public static String read(Object tmu) {
        if (tmu == null) return LABEL + "unavailable (TMU)";
        try {
            Method getter = tmu.getClass().getMethod("getEngSpeed");
            if (Modifier.isStatic(getter.getModifiers()) ||
                    (getter.getReturnType() != Integer.TYPE && getter.getReturnType() != Integer.class)) {
                return LABEL + "unavailable (type)";
            }
            Object value = getter.invoke(tmu);
            return value instanceof Integer ? LABEL + value : LABEL + "unavailable (read)";
        } catch (NoSuchMethodException missing) {
            return LABEL + "unavailable (getter)";
        } catch (Exception failure) {
            return LABEL + "unavailable (read)";
        } catch (LinkageError unavailable) {
            return LABEL + "unavailable (read)";
        }
    }
}
