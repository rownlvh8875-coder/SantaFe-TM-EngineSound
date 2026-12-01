package com.easd.app.vehicle;

public final class RawEngSpeedTest {
    public static final class Sample {
        int calls; int raw;
        Sample(int raw) { this.raw = raw; }
        public int getEngSpeed() { calls++; return raw; }
    }
    public static final class Fails {
        public int getEngSpeed() { throw new IllegalStateException(); }
    }
    public static final class Wrong {
        public String getEngSpeed() { return "810"; }
    }
    private static void check(Object o, String suffix) {
        String expected = "tmu.getEngSpeed raw = " + suffix;
        String actual = RawEngSpeed.read(o);
        if (!expected.equals(actual)) throw new AssertionError(actual);
    }
    public static void main(String[] args) {
        check(null, "unavailable (TMU)");
        check(new Object(), "unavailable (getter)");
        check(new Fails(), "unavailable (read)");
        check(new Wrong(), "unavailable (type)");
        Sample sample = new Sample(0);
        check(sample, "0");
        sample.raw = 820;
        check(sample, "820");
        sample.raw = -1;
        check(sample, "-1");
        if (sample.calls!=3) throw new AssertionError("calls = " + sample.calls);
        System.out.println("TMU snapshot: no TMU/method, exception, noninteger, zero, idle, negative all passed");
    }
}
