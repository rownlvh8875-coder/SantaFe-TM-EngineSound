package kr.tm.enginesound;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

public final class EngineService extends Service implements Runnable {
    static final String ENABLE = "enable", PREVIEW = "preview", SETTINGS = "settings", STOP = "stop";
    static final String DEFAULT_STATUS = "대기 중";
    static volatile String status = DEFAULT_STATUS;
    static volatile boolean armed;
    static volatile boolean controlsActive;
    private static final ArrayDeque<String> EVENTS = new ArrayDeque<>();

    private volatile boolean live;
    private volatile boolean navi;
    private volatile int volume;
    private volatile long previewUntil;
    private Thread worker;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (action == null || STOP.equals(action)) {
            armed = false;
            controlsActive = false;
            live = false;
            previewUntil = 0;
            stopSelf();
            return START_NOT_STICKY;
        }
        navi = intent.getBooleanExtra("navi", false);
        volume = Math.max(0, Math.min(100, intent.getIntExtra("volume", 45)));
        if (ENABLE.equals(action)) {
            armed = true;
            previewUntil = 0;
        } else if (PREVIEW.equals(action)) {
            previewUntil = SystemClock.elapsedRealtime() + 3500;
            new Handler().postDelayed(new Runnable() {
                @Override public void run() {
                    if (!armed && previewUntil <= SystemClock.elapsedRealtime()) stopSelf();
                }
            }, 3700);
        }
        if (worker == null) {
            PendingIntent show = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0);
            Notification notification = new Notification.Builder(this)
                    .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true)
                    .setContentTitle("싼타페 TM 엔진음").setContentText("재생 상태 열기")
                    .setContentIntent(show).build();
            startForeground(19, notification);
            controlsActive = true;
            live = true;
            worker = new Thread(this, "tm-engine-pcm");
            worker.start();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        live = false;
        previewUntil = 0;
        armed = false;
        controlsActive = false;
        stopForeground(true);
        status = DEFAULT_STATUS;
        super.onDestroy();
    }

    private static void note(String message) {
        String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.KOREA).format(new Date());
        synchronized (EVENTS) {
            if (EVENTS.size() >= 160) EVENTS.removeFirst();
            EVENTS.addLast(time + " " + message);
        }
    }

    static String report() {
        StringBuilder report = new StringBuilder("싼타페 TM 엔진음 0.1.0 · V039.001.260902\n");
        report.append(status).append("\n\n");
        synchronized (EVENTS) {
            for (String line : EVENTS) report.append(line).append('\n');
        }
        return report.toString();
    }

    private static String source(int id) {
        if (id == 33) return "33(AVOFF)";
        if (id == 15) return "15(BTSTREAM)";
        return id < 0 ? "확인 불가" : Integer.toString(id);
    }

    @Override public void run() {
        AudioManager audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        VehicleSignals vehicle = new VehicleSignals(this);
        HeadUnitAudio micom = new HeadUnitAudio(this);
        EngineTone tone = new EngineTone();
        short[] buffer = new short[512];
        Track track = null;
        long vehiclePoll = 0, logAt = 0, retryAt = 0;
        VehicleSignals.Sample sample = null;
        String openFailure = "";
        status = "차량 상태 확인 중";
        try {
            while (live) {
                long now = SystemClock.elapsedRealtime();
                if (now >= vehiclePoll || sample == null) {
                    sample = vehicle.read();
                    vehiclePoll = now + 200;
                }
                boolean timed = previewUntil > now;
                if (timed && !(sample.speedKmh >= 0 && sample.speedKmh < 1)) {
                    previewUntil = 0;
                    timed = false;
                    status = "미리듣기에는 차량의 정차 신호가 필요합니다";
                    note("미리듣기 보류: 정차 여부 또는 속도 신호 확인 필요");
                }
                boolean desired = timed || (armed && sample.running());
                boolean safe = audio != null && audio.getMode() == AudioManager.MODE_NORMAL;
                boolean nav = navi;
                if (track != null && (!desired || !safe || track.navi != nav)) {
                    note("종료 " + track.metrics());
                    track.release();
                    track = null;
                    if (!micom.close()) note("차량 안내음 채널 해제 확인 실패");
                    retryAt = 0;
                    tone = new EngineTone();
                }
                if (!desired || !safe) {
                    if (armed || timed) {
                        status = !desired ? (sample.engine == null ? "BCM 시동 신호를 읽지 못했습니다" : "시동 확인 대기")
                                : "통화·음성 모드 종료 대기";
                    }
                    SystemClock.sleep(100);
                    continue;
                }
                if (track == null && now >= retryAt) {
                    try {
                        if (!micom.close()) throw new IllegalStateException("이전 안내음 채널 해제 확인 필요");
                        String naviFailure = nav ? micom.openGuidance() : "";
                        if (!naviFailure.isEmpty()) throw new IllegalStateException(naviFailure);
                        track = new Track(nav);
                        openFailure = "";
                        note("열기 " + track.label() + " 차량 소스=" + source(micom.currentSource()) + " " + sample.describe());
                        logAt = now + 800;
                    } catch (RuntimeException e) {
                        micom.close();
                        openFailure = e.getMessage();
                        note("열기 실패 " + openFailure);
                        retryAt = now + 3000;
                    }
                }
                if (track == null) {
                    status = "출력 준비 지연 · " + openFailure;
                    SystemClock.sleep(100);
                    continue;
                }
                double speed = timed || Double.isNaN(sample.speedKmh) ? 0 : sample.speedKmh;
                double pedal = timed ? Math.min(0.6, Math.max(0, (now - (previewUntil - 3500)) / 5000.0))
                        : Double.isNaN(sample.pedal) ? 0 : sample.pedal;
                int peak = tone.render(buffer, speed, pedal, volume / 100.0);
                try {
                    track.write(buffer, peak);
                    if (now >= logAt) {
                        String summary = track.metrics() + " 차량 소스=" + source(micom.currentSource())
                                + " musicVol=" + audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                                + "/" + audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                + " " + sample.describe();
                        note(summary);
                        status = "PCM 전송 중 · " + track.label() + "\n" + summary;
                        logAt = now + 1000;
                    }
                } catch (RuntimeException e) {
                    note("쓰기 실패 " + track.metrics() + " " + e.getClass().getSimpleName() + " " + e.getMessage());
                    track.release();
                    track = null;
                    micom.close();
                    openFailure = e.getMessage();
                    retryAt = now + 3000;
                }
            }
        } catch (RuntimeException | LinkageError e) {
            status = "오디오 진단 오류 · " + VehicleSignals.code(e);
            note(status);
            stopSelf();
        } finally {
            if (track != null) {
                note("종료 " + track.metrics());
                track.release();
            }
            if (!micom.close()) note("차량 안내음 채널 해제 확인 실패");
        }
    }

    private static final class Track {
        final AudioTrack value;
        final boolean navi;
        final int stream;
        long offered, accepted;
        int peak, lastPeak, lastWrite, shortWrites;

        Track(boolean navi) {
            this.navi = navi;
            stream = navi ? AudioManager.STREAM_NOTIFICATION : AudioManager.STREAM_MUSIC;
            int rate = EngineTone.SAMPLE_RATE, channels = AudioFormat.CHANNEL_OUT_STEREO;
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            int bytes = AudioTrack.getMinBufferSize(rate, channels, encoding);
            if (bytes <= 0) throw new IllegalStateException("44.1 kHz 형식을 열 수 없습니다 (" + bytes + ")");
            value = new AudioTrack(stream, rate, channels, encoding, Math.max(bytes, 4096), AudioTrack.MODE_STREAM);
            try {
                if (value.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException("AudioTrack 초기화 실패");
                value.play();
                if (value.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) throw new IllegalStateException("AudioTrack 재생 시작 실패");
            } catch (RuntimeException e) {
                release();
                throw e;
            }
        }

        void write(short[] samples, int blockPeak) {
            offered += samples.length;
            lastPeak = blockPeak;
            peak = Math.max(peak, blockPeak);
            int offset = 0;
            while (offset < samples.length) {
                lastWrite = value.write(samples, offset, samples.length - offset);
                if (lastWrite < 0) throw new IllegalStateException("AudioTrack " + lastWrite);
                if (lastWrite == 0) throw new IllegalStateException("AudioTrack 0");
                if (lastWrite < samples.length - offset) shortWrites++;
                offset += lastWrite;
                accepted += lastWrite;
            }
        }

        String label() { return navi ? "NAVI" : "MEDIA"; }

        String metrics() {
            long head;
            try {
                head = value.getPlaybackHeadPosition() & 0xffffffffL;
            } catch (RuntimeException e) {
                head = -1;
            }
            return label() + " androidStream=" + stream + " peak=" + peak + " lastPeak=" + lastPeak + " writeShorts=" + accepted
                    + "/" + offered + " partial=" + shortWrites + " lastWrite=" + lastWrite + " headFrames=" + head;
        }

        void release() {
            try { value.pause(); } catch (RuntimeException ignored) { }
            try { value.flush(); } catch (RuntimeException ignored) { }
            try { value.release(); } catch (RuntimeException ignored) { }
        }
    }
}
