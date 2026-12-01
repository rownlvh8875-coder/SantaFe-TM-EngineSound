package com.easd.app.diagnostic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.media.AudioTrack;
import android.widget.Toast;
import com.easd.app.audio.TmEffectBus;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** A stationary, bounded test of the same auxiliary route used by BT MIX. */
public final class ParkedAudio {
    private static final long MAX_SAMPLE_AGE = TimeUnit.MILLISECONDS.toNanos(300);
    private static final long MIN_PARKED_TIME = TimeUnit.MILLISECONDS.toNanos(200);
    private static volatile Session current;
    private static final int STREAM = 12;
    private ParkedAudio() {}

    public static boolean testing() { return current != null; }

    public static void observe(boolean parked, float speed, boolean engineSoundEnabled) {
        Session session = current;
        if (session == null) return;
        if (engineSoundEnabled) {
            session.cancelReason = "시험 전에 엔진음 사운드를 꺼 주세요";
        } else if (TrialData.parkedSpeed(parked, speed)) {
            long now = System.nanoTime();
            Observation previous = session.observation;
            long since = previous == null || now - previous.time >= MAX_SAMPLE_AGE ? now : previous.since;
            session.observation = new Observation(now, since);
        } else {
            session.observation = null;
            if (session.armed) session.cancelReason = "P단과 정차 신호가 유지되지 않아 종료";
        }
    }

    public static void abort() {
        Session session = current;
        if (session != null) session.cancelReason = "시험 중지";
    }

    public static synchronized void start(Activity screen, File usb) {
        if (usb == null || current != null || DriveTrace.recording()) {
            toast(screen, "USB 연결 후 다른 진단을 끝내 주세요");
            return;
        }
        Session session = new Session(screen, usb);
        current = session;
        new Thread(session, "tm-parked-tone").start();
        toast(screen, "P단 정차 확인 중 · 사운드를 끄고 블루투스 음악을 켜 주세요");
    }

    private static void toast(Activity screen, String message) {
        Toast.makeText(screen, message, Toast.LENGTH_LONG).show();
    }

    private static final class Observation {
        final long time, since;
        Observation(long time, long since) { this.time = time; this.since = since; }
    }

    private static final class Session implements Runnable {
        final Activity screen;
        final File usb, report;
        final StringBuilder notes = new StringBuilder();
        volatile Observation observation;
        volatile String cancelReason = "";
        volatile boolean armed;
        boolean routeOpened;
        AudioTrack track;
        int accepted, requested;
        final int[] acceptedByStage = new int[TrialData.TONE_LEVELS_DBFS.length];
        Session(Activity screen, File usb) {
            this.screen = screen;
            this.usb = usb;
            this.report = new File(new File(usb, "e-ASD-TM-Lab/trials"),
                                   "audio-" + System.currentTimeMillis() + ".txt");
        }

        boolean parked(boolean stable) {
            Observation sample = observation;
            long now = System.nanoTime();
            return sample != null && now - sample.time < MAX_SAMPLE_AGE
                && (!stable || sample.time - sample.since >= MIN_PARKED_TIME);
        }

        @Override public void run() {
            String result;
            try {
                String profile = profile();
                notes.append("profile=").append(profile).append(" CH4 VG64 Android-stream=12\n");
                long started = System.nanoTime();
                while (cancelReason.isEmpty() && !parked(true)
                        && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2)) Thread.sleep(20);
                if (!cancelReason.isEmpty()) throw new IOException(cancelReason);
                if (!parked(true)) throw new IOException("신뢰할 수 있는 P단과 속도 0 신호 필요");
                armed = true;
                result = play(profile);
            } catch (Exception | LinkageError error) {
                result = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            } finally {
                try {
                    if (track != null) track.release();
                } catch (RuntimeException e) {
                    notes.append("track_release=").append(e.getClass().getSimpleName()).append('\n');
                } finally {
                    if (routeOpened) TmEffectBus.close();
                }
            }
            try {
                notes.append("result=").append(result).append(' ').append("pcm_accepted=")
                    .append(accepted).append(" pcm_requested=").append(requested).append('\n');
                for (int i = 0; i < acceptedByStage.length; i++) {
                    notes.append("stage_dbfs=").append(TrialData.TONE_LEVELS_DBFS[i])
                        .append(" pcm_accepted=").append(acceptedByStage[i]).append('\n');
                }
                save(notes.toString() + "hearing_result=unrecorded\n", false);
            } catch (IOException e) {
                result += "\nUSB 결과 저장 실패";
            } finally {
                synchronized (ParkedAudio.class) { current = null; }
            }
            showResult(result);
        }

        private String profile() throws IOException {
            File config = new File(usb, "e-asd_tm_lab_trial.txt");
            if (!config.exists()) return TrialData.STEREO;
            if (config.length() > 4096) throw new IOException("시험 설정이 너무 큽니다");
            try (Reader reader = new InputStreamReader(new FileInputStream(config), StandardCharsets.UTF_8)) {
                return TrialData.readProfile(reader);
            }
        }

        private String play(String profile) throws IOException {
            checkParking();
            String failure = TmEffectBus.open(screen.getApplicationContext());
            notes.append("lease=").append(failure.isEmpty() ? "ok (allocated/started)" : failure).append('\n');
            if (!failure.isEmpty()) {
                notes.append(TmEffectBus.report());
                throw new IOException(failure);
            }
            routeOpened = true;
            notes.append(TmEffectBus.status()).append('\n');
            boolean mono = TrialData.MONO.equals(profile);
            int rate = mono ? 22050 : 44100, channels = mono ? 1 : 2;
            int mask = mono ? 4 : 12;
            int minimum = AudioTrack.getMinBufferSize(rate, mask, 2);
            if (minimum <= 0) throw new IOException("Android PCM 형식 미지원 (" + minimum + ")");
            checkRoute();
            track = new AudioTrack(STREAM, rate, mask, 2, minimum, 1);
            if (track.getState() != 1) throw new IOException("AudioTrack 초기화 실패");
            track.play();
            int blockLength = rate / 100;
            short[] buffer = new short[blockLength * channels];
            int totalFrames = TrialData.toneFrameCount(rate);
            notes.append("tone_gap_ms=").append(TrialData.TONE_GAP_MS)
                .append(" tone_duration_frames=").append(totalFrames).append('\n');
            for (int frame = 0; frame < totalFrames;) {
                checkRoute();
                int stage = TrialData.toneStageAt(frame, rate);
                int count = TrialData.toneBlockFrames(frame, rate, blockLength);
                TrialData.fillTone(buffer, frame, count, rate, channels);
                int length = count * channels;
                requested += length;
                int written = track.write(buffer, 0, length);
                if (written > 0) {
                    accepted += written;
                    if (stage >= 0) acceptedByStage[stage] += written;
                }
                if (written != length) throw new IOException("PCM 부분 쓰기 또는 오류 " + written + "/" + length);
                frame += count;
            }
            long drain = System.nanoTime();
            while (track.getPlaybackHeadPosition() < totalFrames
                    && System.nanoTime() - drain < TimeUnit.MILLISECONDS.toNanos(500)) {
                checkRoute();
                try { Thread.sleep(20); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("시험 중단", e);
                }
            }
            int frames = track.getPlaybackHeadPosition();
            checkRoute();
            notes.append("playback_frames=").append(frames).append(" source_check=15\n");
            return frames >= totalFrames ? "Android PCM 재생 완료" : "Android PCM 재생 위치가 끝까지 진행되지 않음";
        }

        private void checkParking() throws IOException {
            if (!cancelReason.isEmpty()) throw new IOException(cancelReason);
            if (!parked(false)) throw new IOException("P단 또는 정차 신호 갱신이 끊겨 종료");
        }

        private void checkRoute() throws IOException {
            checkParking();
            if (!TmEffectBus.healthy()) throw new IOException(TmEffectBus.status());
        }

        private void save(String line, boolean append) throws IOException {
            File folder = report.getParentFile();
            if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("USB 쓰기 실패");
            try (Writer file = new OutputStreamWriter(new FileOutputStream(report, append), StandardCharsets.UTF_8)) {
                file.write(line);
            }
        }

        private void showResult(final String result) {
            screen.runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (screen.isFinishing() || screen.isDestroyed()) return;
                    int last = TrialData.TONE_LEVELS_DBFS.length + 1;
                    String[] labels = new String[last + 1];
                    labels[0] = "시험 중 블루투스 음악이 들렸음";
                    for (int i = 0; i < TrialData.TONE_LEVELS_DBFS.length; i++) {
                        labels[i + 1] = TrialData.TONE_LEVELS_DBFS[i] + " dBFS 시험음이 들렸음";
                    }
                    labels[last] = "음악과 시험음이 같은 순간에 겹쳐 들렸음";
                    final boolean[] heard = new boolean[labels.length];
                    new AlertDialog.Builder(screen).setTitle("동시 출력 시험 · " + result)
                        .setMultiChoiceItems(labels, heard, new DialogInterface.OnMultiChoiceClickListener() {
                            @Override public void onClick(DialogInterface popup, int index, boolean checked) {
                                heard[index] = checked;
                            }
                        }).setNegativeButton("닫기", null)
                        .setPositiveButton("결과 저장", new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface popup, int selected) {
                                StringBuilder resultLine = new StringBuilder("hearing_result=recorded heard_music=")
                                    .append(heard[0]);
                                for (int i = 0; i < TrialData.TONE_LEVELS_DBFS.length; i++) {
                                    resultLine.append(" heard_").append(TrialData.TONE_LEVELS_DBFS[i])
                                        .append("_dbfs=").append(heard[i + 1]);
                                }
                                final String line = resultLine.append(" heard_together=")
                                    .append(heard[heard.length - 1]).append('\n').toString();
                                new Thread(new Runnable() {
                                    @Override public void run() {
                                        String message = report.getName();
                                        try { save(line, true); }
                                        catch (IOException e) { message = "USB 결과 저장 실패"; }
                                        final String shown = message;
                                        screen.runOnUiThread(new Runnable() {
                                            @Override public void run() { toast(screen, shown); }
                                        });
                                    }
                                }, "tm-hearing-result").start();
                            }
                        }).show();
                }
            });
        }
    }
}
