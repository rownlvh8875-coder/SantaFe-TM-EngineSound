package kr.tm.enginesound;

import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;
import hmgapi.client.HmgApi;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.Collections;
import java.util.Map;

/** Renders one engine track using the output selected for this HMG-API mod. */
public final class HmgEngineAudio {
    private static final String ID = "santafe-tm-engine-sound";
    private static final int FRAME_SHORTS = 512;
    private static final int AUDIO_RETRY_MS = 2500;

    private final HmgApi api;
    private final PlaybackGate gate = new PlaybackGate();
    private final GuidanceChannel guidance = new GuidanceChannel(null);
    private final short[] buffer = new short[FRAME_SHORTS];
    private final short[] mixedBuffer = new short[FRAME_SHORTS / 4];
    private EngineTone tone = new EngineTone();
    private OriginalEngine original;
    private String activeProfile = "synthetic";
    private File activePack;
    private AudioTrack track;
    private int preservedSource = -1;
    private boolean cleanupPending;
    private volatile boolean stopping;
    private volatile RouteDiagnostics.Snapshot route;
    private volatile Inputs inputs = new Inputs("off", "m3", OutputRoute.MIX, 35, null,
            Collections.<String, String>emptyMap(), 0);

    private long retryAfter;
    private long requested, accepted;
    private int peak, lastPeak, partial, lastWrite;

    private HmgEngineAudio(HmgApi api) {
        this.api = api;
    }

    public static void main(String[] args) {
        final HmgEngineAudio service = new HmgEngineAudio(HmgApi.connect().timeout(500));
        final Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread() {
            @Override public void run() {
                service.stopping = true;
                try { main.join(700); }
                catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }
        });
        service.run();
    }

    private void run() {
        try {
            if (!ID.equals(api.mod())) {
                log("서비스 소속을 확인하지 못했습니다");
                return;
            }
        } catch (IOException e) {
            log("HMG-API 서비스 연결 실패 · " + e.getMessage());
            return;
        }
        Thread poller = new Thread(new Runnable() {
            @Override public void run() { poll(); }
        }, "tm-vehicle-inputs");
        poller.setDaemon(true);
        poller.start();
        Thread routes = new Thread(new Runnable() {
            @Override public void run() { pollRoutes(); }
        }, "tm-audio-route");
        routes.setDaemon(true);
        routes.start();
        long nextLog = 0;
        String previousMode = "off";
        OutputRoute output = OutputRoute.MIX;
        try {
            log("0.2.4 시작 · MIX/NAVI/MEDIA · 설정의 기본값은 끔");
            while (!stopping) {
                long now = SystemClock.elapsedRealtime();
                Inputs current = inputs;
                if (!previousMode.equals(current.mode) || output != current.output || !activeProfile.equals(current.profile)
                        || (activePack == null ? current.pack != null : !activePack.equals(current.pack))) {
                    gate.resetPreview();
                    closeTrack();
                    retryAfter = 0;
                    previousMode = current.mode;
                    output = current.output;
                    original = null;
                    activeProfile = current.profile;
                    activePack = current.pack;
                    log("설정 변경 · " + current.mode + " output=" + output + " profile=" + current.profile);
                }

                boolean fresh = current.readingsAt > 0 && now - current.readingsAt <= 500;
                if (now >= nextLog && !"off".equals(current.mode)) {
                    log("mode=" + current.mode + " output=" + output + " profile=" + current.profile + " pack=" + (current.pack != null)
                            + " fresh=" + fresh + " " + current.readings
                            + " volume=" + current.volume + " " + metrics() + routeAt(now));
                    nextLog = now + 1000;
                }

                boolean sampled = !"synthetic".equals(current.profile);
                if (!fresh || current.volume == 0 || (sampled && current.pack == null)) gate.blockPreview();
                if (cleanupPending) {
                    if (now >= retryAfter) closeTrack();
                    SystemClock.sleep(60);
                    continue;
                }
                if (!fresh || current.volume == 0 || (sampled && current.pack == null) || "off".equals(current.mode)) {
                    closeTrack();
                    SystemClock.sleep(60);
                    continue;
                }
                if (track == null && now < retryAfter) {
                    SystemClock.sleep(60);
                    continue;
                }

                RouteDiagnostics.Snapshot snapshot = route;
                if (output.usesGuidance() && (snapshot == null || !snapshot.permitsGuidance(now, preservedSource))) {
                    gate.blockPreview();
                    if (track != null) {
                        closeTrack();
                        retryAfter = now + 650;
                    }
                    SystemClock.sleep(60);
                    continue;
                }

                try {
                    if (sampled && original == null) {
                        original = new OriginalEngine(current.pack, current.profile);
                        log("e-ASD 원본 음원 로드 · " + current.profile);
                        continue; // Recheck input freshness after reading the asset pack.
                    }
                    if (!gate.shouldPlay(current.mode, current.readings, now)) {
                        closeTrack();
                        SystemClock.sleep(60);
                        continue;
                    }
                    if (track == null) openTrack(output, snapshot);
                    boolean parked = "parked".equals(current.mode);
                    double speed = parked ? 0 : PlaybackGate.speed(current.readings);
                    double pedal = parked ? 0.26 : PlaybackGate.pedal(current.readings);
                    lastPeak = sampled
                            ? original.render(buffer, speed, pedal, current.volume / 100.0, parked,
                                    PlaybackGate.brake(current.readings))
                            : tone.render(buffer, speed, pedal, current.volume / 100.0);
                    short[] samples = buffer;
                    if (output.mono) {
                        output.renderMono(buffer, mixedBuffer);
                        samples = mixedBuffer;
                        lastPeak = 0;
                        for (short value : samples) lastPeak = Math.max(lastPeak, Math.abs((int) value));
                    }
                    peak = Math.max(peak, lastPeak);
                    requested += samples.length;
                    int offset = 0;
                    while (!stopping && offset < samples.length) {
                        lastWrite = track.write(samples, offset, samples.length - offset);
                        if (lastWrite <= 0) throw new IllegalStateException("AudioTrack.write=" + lastWrite);
                        if (lastWrite < samples.length - offset) partial++;
                        accepted += lastWrite;
                        offset += lastWrite;
                    }
                } catch (RuntimeException | IOException | ReflectiveOperationException | LinkageError e) {
                    Throwable cause = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
                    log("오디오 오류 · " + output + " " + cause + " " + metrics());
                    closeTrack();
                    retryAfter = now + AUDIO_RETRY_MS;
                }
            }
        } catch (RuntimeException e) {
            log("서비스 종료 · " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            stopping = true;
            closeTrack();
        }
    }

    private void pollRoutes() {
        RouteDiagnostics diagnostics = new RouteDiagnostics();
        while (!stopping) {
            Inputs current = inputs;
            route = "off".equals(current.mode) ? null : diagnostics.capture(SystemClock.elapsedRealtime(), current.output.usesGuidance());
            SystemClock.sleep(current.output.usesGuidance() ? 150 : 550);
        }
    }

    private String routeAt(long now) {
        RouteDiagnostics.Snapshot snapshot = route;
        return snapshot == null ? " audioStatus=pending" : snapshot.describe(now);
    }

    private void poll() {
        String mode = "off";
        String profile = "m3";
        OutputRoute output = OutputRoute.MIX;
        int volume = 35;
        File pack = null;
        long nextSettings = 0;
        while (!stopping) {
            try {
                long now = SystemClock.elapsedRealtime();
                if (now >= nextSettings) {
                    JSONObject values = api.settings();
                    mode = values.optString("mode", "off");
                    if (!"parked".equals(mode) && !"drive".equals(mode)) mode = "off";
                    profile = values.optString("profile", "m3");
                    output = OutputRoute.fromSetting(values.optString("output", "mix"));
                    if (!profile.matches("synthetic|nignition|avanten2?|m3(?:eco)?|amggt|supra2?|gt3rs2?|m340i(?:eco)?")) {
                        profile = "m3";
                    }
                    volume = Math.max(0, Math.min(100, values.optInt("volume", 35)));
                    pack = "off".equals(mode) || "synthetic".equals(profile) ? null : findPack();
                    nextSettings = now + 600;
                }
                Map<String, String> readings = "off".equals(mode) || volume == 0
                        ? Collections.<String, String>emptyMap()
                        : api.vehicle("power", "speed", "moving", "gear.park", "pedal.accel", "brake.pressure");
                inputs = new Inputs(mode, profile, output, volume, pack, readings, now);
                SystemClock.sleep(150);
            } catch (IOException | RuntimeException e) {
                inputs = new Inputs(mode, profile, output, volume, pack, Collections.<String, String>emptyMap(), 0);
                nextSettings = 0;
                log("차량 신호 또는 설정 확인 실패 · " + e.getClass().getSimpleName());
                SystemClock.sleep(1000);
            }
        }
    }

    private File findPack() throws IOException {
        for (String folder : api.usbFolders()) {
            File pack = new File(folder, "e-ASD-1.24.0-sounds.zip");
            if (pack.isFile() && pack.canRead()) return pack;
        }
        return null;
    }

    private static final class Inputs {
        final String mode;
        final String profile;
        final OutputRoute output;
        final int volume;
        final File pack;
        final Map<String, String> readings;
        final long readingsAt;

        Inputs(String mode, String profile, OutputRoute output, int volume, File pack, Map<String, String> readings, long readingsAt) {
            this.mode = mode;
            this.profile = profile;
            this.output = output;
            this.volume = volume;
            this.pack = pack;
            this.readings = readings;
            this.readingsAt = readingsAt;
        }
    }

    private void openTrack(OutputRoute output, RouteDiagnostics.Snapshot snapshot) throws ReflectiveOperationException {
        int channels = output.mono ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
        int format = AudioFormat.ENCODING_PCM_16BIT;
        int min = AudioTrack.getMinBufferSize(output.sampleRate, channels, format);
        if (min <= 0) throw new IllegalStateException("AudioTrack buffer=" + min);
        track = new AudioTrack(output.stream, output.sampleRate, channels, format,
                Math.max(min, 4096), AudioTrack.MODE_STREAM);
        if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("AudioTrack 초기화 실패");
        if (output.usesGuidance()) {
            preservedSource = output == OutputRoute.MIX || snapshot.source == RouteDiagnostics.BLUETOOTH_SOURCE
                    ? snapshot.source : -1;
            guidance.start(output, snapshot.source);
            if (preservedSource >= 0 && preservedSource != guidance.currentSource()) {
                throw new IllegalStateException("차량 오디오 소스가 바뀌어 엔진음을 중지했습니다");
            }
        }
        track.play();
        if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) throw new IllegalStateException("AudioTrack 재생 시작 실패");
        requested = accepted = 0;
        peak = lastPeak = partial = lastWrite = 0;
        tone = new EngineTone();
        log(output + " 트랙 열림 · " + output.sampleRate + " Hz, PCM16 " + (output.mono ? "모노" : "스테레오")
                + routeAt(SystemClock.elapsedRealtime()));
    }

    private String metrics() {
        long head = -1;
        if (track != null) {
            try { head = track.getPlaybackHeadPosition() & 0xffffffffL; }
            catch (RuntimeException ignored) { }
        }
        return "peak=" + peak + " lastPeak=" + lastPeak + " shorts=" + accepted + "/" + requested
                + " partial=" + partial + " lastWrite=" + lastWrite + " headFrames=" + head;
    }

    private void closeTrack() {
        if (track != null) {
            log("트랙 닫힘 · " + metrics() + routeAt(SystemClock.elapsedRealtime()));
            try { track.pause(); } catch (RuntimeException ignored) { }
            try { track.flush(); } catch (RuntimeException ignored) { }
            try { track.release(); } catch (RuntimeException ignored) { }
            track = null;
        }
        preservedSource = -1;
        cleanupPending = !guidance.stop();
        if (cleanupPending) {
            log("안내 채널 종료 대기");
            retryAfter = SystemClock.elapsedRealtime() + AUDIO_RETRY_MS;
        }
    }

    private static void log(String message) {
        System.out.println(SystemClock.elapsedRealtime() + " " + message);
    }
}
