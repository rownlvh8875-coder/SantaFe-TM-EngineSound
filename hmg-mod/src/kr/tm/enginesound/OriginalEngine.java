package kr.tm.enginesound;

import kr.tm.enginesound.easd.audio.LoopBank;
import kr.tm.enginesound.easd.audio.OutputStage;
import kr.tm.enginesound.easd.audio.Shaper;
import kr.tm.enginesound.easd.audio.Tone;
import kr.tm.enginesound.easd.model.FuelCut;
import kr.tm.enginesound.easd.model.Gearbox;
import kr.tm.enginesound.easd.model.Inputs;
import kr.tm.enginesound.easd.model.ModeLink;
import kr.tm.enginesound.easd.model.ShiftMap;
import kr.tm.enginesound.easd.synth.EngineVoice;
import kr.tm.enginesound.easd.synth.VoiceMix;
import kr.tm.enginesound.easd.vehicle.BrakeSignal;

import java.io.File;
import java.io.IOException;

final class OriginalEngine {
    private final EngineVoice voice;
    private final Gearbox gearbox = new Gearbox();
    private final Inputs inputs = new Inputs();
    private final OutputFade fade = new OutputFade();
    private float modelTime;

    OriginalEngine(File pack, String profile) throws IOException {
        String base = profile;
        for (int i = 0; i < ModeLink.ALT_ID.length; i++) {
            if (ModeLink.ALT_ID[i].equals(profile)) {
                base = ModeLink.ALT_CAR[i];
                break;
            }
        }
        ShiftMap.setCar(base);
        Tone.car(base);
        FuelCut.on = true;
        ShiftMap.startFlare = true;
        ShiftMap.pedalGain = 1.1f;
        ShiftMap.brakeDownshift = true;
        ShiftMap.applyStyle(ModeLink.driveMode());
        try (EasdAssets assets = new EasdAssets(pack)) {
            voice = LoopBank.open(assets, profile);
        }
        if (voice == null || !profile.equals(voice.id())) {
            throw new IOException("e-ASD 엔진 프로필을 열 수 없습니다: " + profile);
        }
    }

    int render(short[] pcm, double kmh, double pedal, double volume, boolean parked, double brake) {
        int frames = pcm.length / 2;
        inputs.running = true;
        inputs.kmh = (float) kmh;
        inputs.pedal = (float) pedal;
        inputs.shifter = parked ? 0 : 5;
        inputs.brake = brake > 0;
        BrakeSignal.pressed = inputs.brake;
        BrakeSignal.amount = (float) Math.min(1, Math.max(0, brake));
        modelTime += frames / (float) EngineTone.SAMPLE_RATE;
        if (modelTime >= .020f || gearbox.rpm < 80) {
            gearbox.update(modelTime, inputs);
            Shaper.update(inputs);
            ModeLink.step();
            modelTime = 0;
        }
        VoiceMix.render(voice, pcm, frames, gearbox.rpm, gearbox.throttle, (float) volume, gearbox.limiter);
        OutputStage.process(pcm, frames, (float) volume);
        return fade.peak(pcm);
    }

    private static final class OutputFade {
        private float gain;

        int peak(short[] pcm) {
            int peak = 0;
            for (int i = 0; i < pcm.length; i += 2) {
                gain = Math.min(1, gain + .00025f);
                pcm[i] = (short) (pcm[i] * gain);
                pcm[i + 1] = (short) (pcm[i + 1] * gain);
                peak = Math.max(peak, Math.max(Math.abs((int) pcm[i]), Math.abs((int) pcm[i + 1])));
            }
            return peak;
        }
    }
}
