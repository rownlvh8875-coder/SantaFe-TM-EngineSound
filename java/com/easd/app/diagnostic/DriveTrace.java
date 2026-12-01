package com.easd.app.diagnostic;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Records a bounded, opt-in USB trace. The service tick only offers a snapshot. */
public final class DriveTrace {
    private static final long PERIOD = TimeUnit.MILLISECONDS.toNanos(200);
    private static final long DURATION = TimeUnit.SECONDS.toNanos(180);
    private static volatile Session current;

    private DriveTrace() {}

    public static boolean recording() {
        Session session = current;
        return session != null && !session.stopping;
    }

    public static void stop() {
        Session session = current;
        if (session != null) session.stopping = true;
    }

    public static synchronized String toggle(File usb) {
        if (current != null) {
            stop();
            return "주행 로그 저장 중";
        }
        if (usb == null) return "USB를 먼저 연결해 주세요";
        Session session = new Session(usb);
        current = session;
        new Thread(session, "tm-drive-trace").start();
        return "주행 로그 시작 · 최대 3분 · " + session.file.getName();
    }

    public static void sample(Object tmu, float speed, float pedal, float rpm, int gear) {
        Session session = current;
        if (session == null || session.stopping) return;
        long now = System.nanoTime();
        if (now - session.started >= DURATION) {
            session.stopping = true;
            return;
        }
        if (!session.queue.isEmpty() || now - session.last < PERIOD) return;
        session.last = now;
        session.queue.offer(new Sample(now, tmu, speed, pedal, rpm, gear));
    }

    private static final class Sample {
        final long now;
        final Object tmu;
        final float speed, pedal, rpm;
        final int gear;

        Sample(long now, Object tmu, float speed, float pedal, float rpm, int gear) {
            this.now = now;
            this.tmu = tmu;
            this.speed = speed;
            this.pedal = pedal;
            this.rpm = rpm;
            this.gear = gear;
        }
    }

    private static final class Session implements Runnable {
        final File file;
        final long started = System.nanoTime();
        final long startWallMs = System.currentTimeMillis();
        final ArrayBlockingQueue<Sample> queue = new ArrayBlockingQueue<>(1);
        long last = started - PERIOD;
        volatile boolean stopping;

        Session(File usb) {
            file = new File(new File(usb, "e-ASD-TM-Lab/trials"), "drive-" + startWallMs + ".csv");
        }

        @Override public void run() {
            TrialData.RpmReader rpmReader = new TrialData.RpmReader();
            try {
                File folder = file.getParentFile();
                if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("USB 쓰기 실패");
                try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                        new FileOutputStream(file), StandardCharsets.UTF_8))) {
                    writer.write(TrialData.CSV_HEADER);
                    writer.newLine();
                    writer.flush();
                    int rows = 0;
                    while (!stopping || !queue.isEmpty()) {
                        Sample row = queue.poll(200, TimeUnit.MILLISECONDS);
                        if (System.nanoTime() - started >= DURATION) stopping = true;
                        if (row == null) continue;
                        long readAt = System.nanoTime();
                        long delay = readAt - row.now;
                        String raw = delay < PERIOD ? rpmReader.read(row.tmu) : "";
                        long duration = System.nanoTime() - readAt;
                        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(row.now - started);
                        writer.write(TrialData.csvRow(elapsedMs, row.speed, row.pedal, row.rpm, row.gear,
                            raw, TimeUnit.NANOSECONDS.toMillis(duration)));
                        // Both clocks describe the captured sample, even if the USB write was delayed.
                        writer.write("," + TimeUnit.NANOSECONDS.toMillis(delay) + "," + (startWallMs + elapsedMs));
                        writer.newLine();
                        if (++rows % 5 == 0) writer.flush();
                    }
                }
            } catch (IOException e) {
                // A disconnected USB may leave a partial but readable CSV.
                error = "주행 로그 저장 실패 · USB를 확인해 주세요";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (DriveTrace.class) {
                    current = null;
                }
            }
        }
    }

    private static volatile String error = "";

    public static String takeError() {
        String failure = error;
        error = "";
        return failure;
    }
}
