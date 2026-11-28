package kr.tm.enginesound;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.SystemClock;
import hmgapi.client.HmgApi;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;

/** A single, consented HMG-API service using the standard Android music stream. */
public final class HmgEngineAudio {
    private static final String ID = "santafe-tm-engine-sound";
    private static final int FRAME_SHORTS = 512;
    private static final int AUDIO_RETRY_MS = 2500;

    private final HmgApi api;
    private final PlaybackGate gate = new PlaybackGate();
    private final short[] buffer = new short[FRAME_SHORTS];
    private EngineTone tone = new EngineTone();
    private OriginalEngine original;
    private String activeProfile = "synthetic";
    private File activePack;
    private AudioTrack track;
    private volatile boolean stopping;
    private volatile Inputs inputs = new Inputs("off", "m3", 35, null, Collections.<String, String>emptyMap(), 0);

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
        long nextLog = 0;
        String previousMode = "off";
        try {
            log("0.2.0 시작 · Android MEDIA · 설정의 기본값은 끔");
            while (!stopping) {
                long now = SystemClock.elapsedRealtime();
                Inputs current = inputs;
                if (!previousMode.equals(current.mode) || !activeProfile.equals(current.profile)
                        || (activePack == null ? current.pack != null : !activePack.equals(current.pack))) {
                    gate.resetPreview();
                    closeTrack();
                    retryAfter = 0;
                    previousMode = current.mode;
                    original = null;
                    activeProfile = current.profile;
                    activePack = current.pack;
                    log("설정 변경 · " + current.mode + " profile=" + current.profile);
                }

                boolean fresh = current.readingsAt > 0 && now - current.readingsAt <= 500;
                if (now >= nextLog && !"off".equals(current.mode)) {
                    log("mode=" + current.mode + " profile=" + current.profile + " pack=" + (current.pack != null)
                            + " fresh=" + fresh + " " + current.readings
                            + " volume=" + current.volume + " " + metrics());
                    nextLog = now + 1000;
                }

                boolean sampled = !"synthetic".equals(current.profile);
                if (!fresh || current.volume == 0 || (sampled && current.pack == null)) gate.blockPreview();
                if (!fresh || current.volume == 0 || (sampled && current.pack == null) || "off".equals(current.mode)) {
                    closeTrack();
                    SystemClock.sleep(60);
                    continue;
                }
                if (track == null && now < retryAfter) {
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
                    if (track == null) openTrack();
                    boolean parked = "parked".equals(current.mode);
                    double speed = parked ? 0 : PlaybackGate.speed(current.readings);
                    double pedal = parked ? 0.26 : PlaybackGate.pedal(current.readings);
                    lastPeak = sampled
                            ? original.render(buffer, speed, pedal, current.volume / 100.0, parked,
                                    PlaybackGate.brake(current.readings))
                            : tone.render(buffer, speed, pedal, current.volume / 100.0);
                    peak = Math.max(peak, lastPeak);
                    requested += buffer.length;
                    int offset = 0;
                    while (!stopping && offset < buffer.length) {
                        lastWrite = track.write(buffer, offset, buffer.length - offset);
                        if (lastWrite <= 0) throw new IllegalStateException("AudioTrack.write=" + lastWrite);
                        if (lastWrite < buffer.length - offset) partial++;
                        accepted += lastWrite;
                        offset += lastWrite;
                    }
                } catch (RuntimeException | IOException e) {
                    log("오디오 오류 · " + e + " " + metrics());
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

    private void poll() {
        String mode = "off";
        String profile = "m3";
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
                inputs = new Inputs(mode, profile, volume, pack, readings, now);
                SystemClock.sleep(150);
            } catch (IOException | RuntimeException e) {
                inputs = new Inputs(mode, profile, volume, pack, Collections.<String, String>emptyMap(), 0);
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
        final int volume;
        final File pack;
        final Map<String, String> readings;
        final long readingsAt;

        Inputs(String mode, String profile, int volume, File pack, Map<String, String> readings, long readingsAt) {
            this.mode = mode;
            this.profile = profile;
            this.volume = volume;
            this.pack = pack;
            this.readings = readings;
            this.readingsAt = readingsAt;
        }
    }

    private void openTrack() {
        int channels = AudioFormat.CHANNEL_OUT_STEREO;
        int format = AudioFormat.ENCODING_PCM_16BIT;
        int min = AudioTrack.getMinBufferSize(EngineTone.SAMPLE_RATE, channels, format);
        if (min <= 0) throw new IllegalStateException("AudioTrack buffer=" + min);
        track = new AudioTrack(AudioManager.STREAM_MUSIC, EngineTone.SAMPLE_RATE, channels, format,
                Math.max(min, 4096), AudioTrack.MODE_STREAM);
        if (track.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("AudioTrack 초기화 실패");
        track.play();
        if (track.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) throw new IllegalStateException("AudioTrack 재생 시작 실패");
        requested = accepted = 0;
        peak = lastPeak = partial = lastWrite = 0;
        tone = new EngineTone();
        log("MEDIA 트랙 열림 · 44100 Hz, PCM16 스테레오");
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
        if (track == null) return;
        log("MEDIA 트랙 닫힘 · " + metrics());
        try { track.pause(); } catch (RuntimeException ignored) { }
        try { track.flush(); } catch (RuntimeException ignored) { }
        try { track.release(); } catch (RuntimeException ignored) { }
        track = null;
    }

    private static void log(String message) {
        System.out.println(SystemClock.elapsedRealtime() + " " + message);
    }
}
