package com.easd.app.diagnostic;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class TrialDataTest {
    public static final class Tmu {
        public int getEngSpeed() { return 3176; }
    }
    public static final class Missing {
        public int getRpm() { return 794; }
    }
    private static void check(boolean valid, String why) {
        if (!valid) throw new AssertionError(why);
    }
    private static void verifyDriveTrace() throws Exception {
        Path usb = Files.createTempDirectory("drive-trace-jvm");
        Path folder = usb.resolve("e-ASD-TM-Lab/trials");
        Path csv = null;
        try {
            check(DriveTrace.toggle(null).contains("USB"), "no recording without USB");
            check(DriveTrace.toggle(usb.toFile()).contains("시작"), "trace starts");
            // The worker creates the file before serving queued samples.
            long deadline = System.nanoTime() + 2_000_000_000L;
            while (csv == null && System.nanoTime() < deadline) {
                if (Files.isDirectory(folder)) {
                    try (java.util.stream.Stream<Path> files = Files.list(folder)) {
                        csv = files.findFirst().orElse(null);
                    }
                }
                if (csv == null) Thread.sleep(10);
            }
            check(csv != null, "trace file created");
            DriveTrace.sample(new Tmu(), 28f, 0.25f, 1800f, 3);
            DriveTrace.sample(new Tmu(), 93f, 0.9f, 5000f, 8);
            DriveTrace.toggle(usb.toFile());
            List<String> lines;
            do {
                lines = Files.readAllLines(csv, StandardCharsets.UTF_8);
                if (lines.size() < 2) Thread.sleep(10);
            } while (lines.size() < 2 && System.nanoTime() < deadline);
            check(lines.size() == 2, "only one sample inside the 200 ms interval");
            check(lines.get(0).equals(TrialData.CSV_HEADER), "CSV schema");
            String[] fields = lines.get(1).split(",", -1);
            check(fields.length == 8 && fields[1].equals("28.0") && fields[4].equals("3")
                && fields[5].equals("3176"), "actual worker writes TMU raw and the model snapshot");
            check(new TrialData.RpmReader().read(new Missing()).isEmpty(), "unknown RPM getter is missing");
        } finally {
            DriveTrace.stop();
            if (csv != null) Files.deleteIfExists(csv);
            Files.deleteIfExists(folder);
            Files.deleteIfExists(folder.getParent());
            Files.deleteIfExists(usb);
        }
    }

    public static void main(String[] args) throws Exception {
        check("tm_mono".equals(TrialData.readProfile(new StringReader("# compare\nprofile=tm_mono\n"))), "mono selected");
        check("tm_stereo".equals(TrialData.readProfile(new StringReader("# default\n"))), "stereo default");
        try {
            TrialData.readProfile(new StringReader("profile=tm_stereo\nchannel=1\n"));
            throw new AssertionError("unapproved OEM routing accepted");
        } catch (IOException expected) {
            check(expected.getMessage().contains("profile"), "expected config error");
        }
        check(TrialData.parkedSpeed(true, 0f), "valid P/0 accepted");
        for (float unsafe : new float[]{Float.NaN, Float.POSITIVE_INFINITY, -1f, 0.5f})
            check(!TrialData.parkedSpeed(true, unsafe), "unknown/moving speed rejected");
        check(!TrialData.parkedSpeed(false, 0f), "N at 0 is not Park");
        check("200,29.5,,1400.0,2,3176,9".equals(
            TrialData.csvRow(200L, 29.5f, Float.NaN, 1400f, 2, "3176", 9L)),
            "one tick's values, gaps and getter duration survive CSV export");
        short[] pcm = new short[1024];
        TrialData.fillTone(pcm, 0, 512, 44100, 2);
        check(pcm[0] == 0 && pcm[1] == 0, "starts at zero");
        int peak = 0;
        for (int i = 0; i < pcm.length; i += 2) {
            check(pcm[i] == pcm[i+1], "stereo phase mismatch");
            peak = Math.max(peak, Math.abs((int)pcm[i]));
        }
        check(peak > 600 && peak <= 1300, "quiet tone with bounded amplitude");
        verifyDriveTrace();
        System.out.println("BT trial profiles, parking gate, stereo tone and asynchronous CSV recording passed");
    }
}
