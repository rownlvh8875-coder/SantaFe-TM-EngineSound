package kr.tm.enginesound;

enum OutputRoute {
    MIX(12, 22050, true),
    NAVI(5, 44100, false),
    MEDIA(3, 44100, false);

    final int stream;
    final int sampleRate;
    final boolean mono;

    OutputRoute(int stream, int sampleRate, boolean mono) {
        this.stream = stream;
        this.sampleRate = sampleRate;
        this.mono = mono;
    }

    static OutputRoute fromSetting(String setting) {
        if ("navi".equals(setting)) return NAVI;
        if ("media".equals(setting)) return MEDIA;
        return MIX;
    }

    boolean usesGuidance() {
        return this != MEDIA;
    }

    void renderMono(short[] stereo, short[] output) {
        // Average both channels and each pair of 44.1 kHz frames before decimation.
        for (int i = 0; i < output.length; i++) {
            int at = i * 4;
            output[i] = (short) ((stereo[at] + stereo[at + 1] + stereo[at + 2] + stereo[at + 3]) / 4);
        }
    }
}
