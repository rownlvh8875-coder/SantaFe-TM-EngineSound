package kr.tm.bttrial;

import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;
import hmgapi.client.HmgApi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.reflect.InvocationTargetException;

import static kr.tm.bttrial.TrialTone.Profile;

/** Head-unit service for the opt-in parked Bluetooth playback test. */
public final class ParkedTrialService {
    private static final String ID = "santafe-tm-bt-parked-trial";
    private static final int STREAM = 12;
    private static final long MAX_AGE_MS = 500, PARKED_MS = 200, ROUTE_PERIOD_MS = 200;
    private final HmgApi api;
    private volatile Sample sample;
    private volatile boolean stopping;
    private BtMixRoute route;

    private ParkedTrialService(HmgApi api) {
        this.api = api;
    }

    public static void main(String[] args) throws IOException {
        ParkedTrialService service = new ParkedTrialService(HmgApi.connect().timeout(350));
        if (!ID.equals(service.api.mod())) throw new IOException("HMG-API 모드 소속 확인 실패");
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override public void run() {
                service.stopping = true;
                try { main.join(700); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        }));
        service.run();
    }

    private void run() {
        Thread poller = new Thread(new Runnable() {
            @Override public void run() { poll(); }
        }, "parked-trial-inputs");
        poller.setDaemon(true);
        poller.start();
        TrialTone.Trigger trigger = new TrialTone.Trigger();
        log("정차 동시 출력 시험 0.1.0 대기 · 끔 → 모노/스테레오 선택 시 한 번 재생");
        while (!stopping) {
            Sample current = sample;
            if (current != null && recent(current, SystemClock.elapsedRealtime())
                    && trigger.select(current.profile)) {
                play(current.profile);
            }
            SystemClock.sleep(50);
        }
    }

    private void poll() {
        long parkedSince = -1;
        boolean failed = false;
        while (!stopping) {
            long now = SystemClock.elapsedRealtime();
            try {
                Profile profile = Profile.fromSetting(api.settings().optString("trial", "off"));
                boolean parked = profile != Profile.OFF
                        && TrialTone.parked(api.vehicle("power", "speed", "moving", "gear.park"));
                Sample previous = sample;
                if (!parked) parkedSince = -1;
                else if (parkedSince < 0 || previous == null || previous.profile != profile
                        || !recent(previous, now)) parkedSince = now;
                sample = new Sample(profile, now, parkedSince);
                failed = false;
            } catch (IOException | RuntimeException unavailable) {
                sample = null;
                parkedSince = -1;
                if (!failed) log("설정·차량 신호 읽기 실패 · " + describe(unavailable));
                failed = true;
            }
            SystemClock.sleep(failed ? 400 : 140);
        }
    }

    private void play(Profile profile) {
        long started = System.currentTimeMillis();
        int[] stageSamples = new int[TrialTone.LEVELS.length];
        int accepted = 0, requested = 0, head = 0;
        TrialTone tone = new TrialTone(profile);
        AudioTrack track = null;
        String result;
        boolean attemptedRoute = false;
        try {
            waitForPark(profile);
            if (route == null) route = BtMixRoute.connect();
            int mask = profile.channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int format = AudioFormat.ENCODING_PCM_16BIT;
            int minimum = AudioTrack.getMinBufferSize(profile.rate, mask, format);
            if (minimum <= 0) throw new IllegalStateException("PCM 형식 미지원 " + minimum);
            track = new AudioTrack(STREAM, profile.rate, mask, format, minimum, AudioTrack.MODE_STREAM);
            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                throw new IllegalStateException("AudioTrack 초기화 실패");
            }
            checkPark(profile);
            attemptedRoute = true;
            route.open();
            checkPark(profile);
            track.play();
            if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
                throw new IllegalStateException("AudioTrack 재생 시작 실패");
            }
            log("시험 시작 · " + profile + " " + profile.rate + " Hz · BT 15 / CH4 / VG64 / stream 12");
            long now = SystemClock.elapsedRealtime();
            long deadline = now + 6500, verifyAt = now + ROUTE_PERIOD_MS;
            short[] buffer = new short[(profile.rate / 100) * profile.channels];
            for (int frame = 0; frame < tone.totalFrames();) {
                verifyAt = checkActive(profile, verifyAt, deadline);
                int count = tone.fill(buffer, frame);
                int stage = tone.stage(frame);
                int length = count * profile.channels;
                requested += length;
                int written = track.write(buffer, 0, length);
                if (written > 0) {
                    accepted += written;
                    if (stage >= 0) stageSamples[stage] += written;
                }
                if (written != length) throw new IllegalStateException("PCM 쓰기 불완전 " + written + "/" + length);
                frame += count;
            }

            long drain = Math.min(deadline, SystemClock.elapsedRealtime() + 1000);
            while ((head = track.getPlaybackHeadPosition()) < tone.totalFrames()
                    && SystemClock.elapsedRealtime() < drain) {
                verifyAt = checkActive(profile, verifyAt, deadline);
                SystemClock.sleep(20);
            }
            checkPark(profile);
            route.verify();
            result = head >= tone.totalFrames() ? "Android PCM 재생 완료" : "Android 재생 위치가 끝까지 진행되지 않음";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            result = "중단 · " + describe(failure);
        } finally {
            if (track != null) {
                try { head = track.getPlaybackHeadPosition(); }
                catch (RuntimeException ignored) { }
                try { track.pause(); }
                catch (RuntimeException ignored) { }
                try { track.flush(); }
                catch (RuntimeException ignored) { }
                try { track.release(); }
                catch (RuntimeException ignored) { }
            }
        }
        if (attemptedRoute) {
            try { route.close(); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                result += " · 채널 종료 확인 실패: " + describe(failure);
            }
            if (route.blocked()) result += " · 경로 잠김(모드를 껐다 켜야 다시 시험 가능)";
        }
        StringBuilder report = new StringBuilder().append("result=").append(result)
                .append("\nprofile=").append(profile).append(" rate_hz=").append(profile.rate)
                .append(" channels=").append(profile.channels).append(" tone_gap_ms=500 frames_planned=")
                .append(tone.totalFrames()).append(" head_frames=").append(head)
                .append("\npcm_accepted=").append(accepted).append(" pcm_requested=").append(requested);
        for (int i = 0; i < stageSamples.length; i++) {
            report.append("\nstage_dbfs=").append(TrialTone.LEVELS[i]).append(" samples_accepted=").append(stageSamples[i]);
        }
        report.append("\nhearing_result=운전자 확인 필요\n");
        log(report.toString().trim());
        saveReport(started, report.toString());
    }

    private void waitForPark(Profile profile) {
        long deadline = SystemClock.elapsedRealtime() + 1200;
        while (!stopping && SystemClock.elapsedRealtime() < deadline) {
            Sample current = sample;
            long now = SystemClock.elapsedRealtime();
            if (current != null && recent(current, now)) {
                if (current.profile != profile) throw new IllegalStateException("시험 설정이 바뀜");
                if (current.parkedSince >= 0 && current.at - current.parkedSince >= PARKED_MS) return;
            }
            SystemClock.sleep(40);
        }
        throw new IllegalStateException("P단·정차 신호를 확인하지 못함");
    }

    private long checkActive(Profile profile, long verifyAt, long deadline) throws ReflectiveOperationException {
        checkPark(profile);
        long now = SystemClock.elapsedRealtime();
        if (now >= deadline) throw new IllegalStateException("시험 시간 초과");
        if (now < verifyAt) return verifyAt;
        route.verify();
        return now + ROUTE_PERIOD_MS;
    }

    private void checkPark(Profile profile) {
        Sample current = sample;
        if (stopping || current == null || current.profile != profile
                || current.parkedSince < 0 || !recent(current, SystemClock.elapsedRealtime())) {
            throw new IllegalStateException("시험 설정·P단·정차 신호가 바뀌거나 끊김");
        }
    }

    private void saveReport(long time, String report) {
        if (stopping) return;
        try {
            for (String folder : api.usbFolders()) {
                File dir = new File(folder);
                if (!dir.isDirectory()) continue;
                File file = File.createTempFile("audio-" + time + "-", ".txt", dir);
                try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(file), "UTF-8")) {
                    writer.write(report);
                }
                log("USB 보고서 · " + file.getName());
                return;
            }
            log("USB 보고서 폴더 미검출 · 같은 내용은 모드 Log에 있습니다");
        } catch (IOException | RuntimeException failure) {
            log("USB 저장 실패 · " + describe(failure));
        }
    }

    private static boolean recent(Sample sample, long now) {
        long age = now - sample.at;
        return age >= 0 && age <= MAX_AGE_MS;
    }

    private static final class Sample {
        final Profile profile;
        final long at, parkedSince;

        Sample(Profile profile, long at, long parkedSince) {
            this.profile = profile;
            this.at = at;
            this.parkedSince = parkedSince;
        }
    }

    private static String describe(Throwable failure) {
        if (failure instanceof InvocationTargetException && failure.getCause() != null) failure = failure.getCause();
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    private static void log(String message) {
        System.out.println(SystemClock.elapsedRealtime() + " " + message);
    }
}
