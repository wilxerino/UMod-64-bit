package umod.make;

/** Where syllables begin: the overtones of the sung pitch dip and come back, or grow suddenly. */
final class VoicesHit {
    private VoicesHit() {}

    /** 0..1, how likely a syllable begins in each frame; 0 beside a likelier one. */
    static float[] find(float[] audio, float[] pitch, int frames) {
        int size = 1024, half = size / 2;
        float[] level = new float[frames], hit = new float[frames];
        float[] window = new float[size];
        for (int i = 0; i < size; i++) window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / size));
        for (int f = 0; f < frames; f++) {
            double hz = 440 * Math.pow(2, (pitch[f] - 69) / 12.0), sum = 0;
            int h = 1;
            for (; h <= 12 && h * hz < 5000; h++) {
                double w = 2 * Math.PI * h * hz / Listen.RATE, c = Math.cos(w), s = Math.sin(w), x = 1, y = 0, re = 0, im = 0;
                for (int i = 0, at = f * VoicesTune.STEP - half; i < size; i++, at++) {
                    if (at >= 0 && at < audio.length) { double v = audio[at] * window[i]; re += v * x; im += v * y; }
                    double t = x * c - y * s; y = x * s + y * c; x = t;
                }
                sum += Math.log(1e-3 + Math.sqrt(re * re + im * im) / size * 4 * 10); // every overtone counts alike: vowels change which are loud
            }
            level[f] = (float) (sum / (h - 1));
        }
        for (int f = 2; f + 3 < frames; f++)
            hit[f] = Math.max(0, Math.min(1, (level[f + 1] + level[f + 2] + level[f + 3]) / 3 - Math.min(level[f], Math.min(level[f - 1], level[f - 2]))));
        float[] peak = new float[frames];
        for (int f = 1; f + 1 < frames; f++) if (hit[f] >= hit[f - 1] && hit[f] > hit[f + 1]) peak[f] = hit[f];
        return peak;
    }
}
