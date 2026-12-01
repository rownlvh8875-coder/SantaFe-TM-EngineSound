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
            check(fields.length == 9 && fields[1].equals("28.0") && fields[4].equals("3")
                && fields[5].equals("3176"), "actual worker writes TMU raw and the model snapshot");
            check(lines.get(0).endsWith(",wall_ms"), "app CSV exports wall_ms in the header");
            String fileName = csv.getFileName().toString();
            long epoch = Long.parseLong(fileName.substring(6, fileName.length() - 4));
            check(Long.parseLong(fields[8]) == epoch + Long.parseLong(fields[0]),
                "wall clock and elapsed describe the same sample and use the filename epoch");
            check(new TrialData.RpmReader().read(new Missing()).isEmpty(), "unknown RPM getter is missing");
        } finally {
            DriveTrace.stop();
            if (csv != null) Files.deleteIfExists(csv);
            Files.deleteIfExists(folder);
            Files.deleteIfExists(folder.getParent());
            Files.deleteIfExists(usb);
        }
    }

    private static void verifyTone(int rate, int channels) {
        int gapFrames = rate / 2;
        int stageSpan = rate + gapFrames;
        short[] pcm = new short[rate * 4 * channels];
        TrialData.fillTone(pcm, 0, rate * 4, rate, channels);
        check(TrialData.toneFrameCount(rate) == rate * 4, "4-second trial without a trailing gap");
        int[] framesByStage = new int[3];
        int silentFrames = 0;
        int blockLimit = rate / 100;
        short[] block = new short[blockLimit * channels];
        for (int frame = 0; frame < rate * 4;) {
            int count = TrialData.toneBlockFrames(frame, rate, blockLimit);
            int stage = TrialData.toneStageAt(frame, rate);
            int position = frame % stageSpan;
            int boundary = position < rate ? rate : stageSpan;
            int expectedStage = position < rate ? frame / stageSpan : -1;
            check(stage == expectedStage && count == Math.min(blockLimit, boundary - position),
                "each write belongs to a single tone stage or silence");
            if (stage < 0) silentFrames += count;
            else framesByStage[stage] += count;
            TrialData.fillTone(block, frame, count, rate, channels);
            for (int i = 0; i < count * channels; i++) {
                check(block[i] == pcm[frame * channels + i], "streamed PCM matches the full trial");
            }
            frame += count;
        }
        check(silentFrames == 2 * gapFrames, "two half-second gaps in total");
        for (int toneFrames : framesByStage) check(toneFrames == rate, "one second per stage");
        double[] target = {-24, -18, -12};
        for (int stage = 0; stage < target.length; stage++) {
            int start = stage * stageSpan * channels;
            int end = start + rate * channels;
            check(pcm[start] == 0 && pcm[end - 1] == 0, "each tone level has its own fade");
            int peak = 0;
            for (int i = start; i < end; i += channels) {
                if (channels == 2) check(pcm[i] == pcm[i + 1], "stereo phase mismatch");
                peak = Math.max(peak, Math.abs((int) pcm[i]));
            }
            double level = 20 * Math.log10(peak / 32767.0);
            check(Math.abs(level - target[stage]) < 0.1, "dBFS level for stage " + stage + ": " + level);
            if (stage < target.length - 1) {
                for (int i = end; i < end + gapFrames * channels; i++) {
                    check(pcm[i] == 0, "every sample in the half-second gap is silent");
                }
            }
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
        verifyTone(44100, 2);
        verifyTone(22050, 1);
        verifyDriveTrace();
        System.out.println("BT trial profiles, parking gate, three PCM levels with silent gaps in mono/stereo, and timestamped CSV passed");
    }
}
