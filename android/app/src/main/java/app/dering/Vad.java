package app.dering;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;

/**
 * Finds where the user starts and stops talking in the microphone stream (16 kHz 16-bit mono, 20 ms frames),
 * by loudness against a running noise floor. Pure Java, so CI runs its self-check (main) like Seal's.
 */
final class Vad {
    static final int RATE = 16000, FRAME = 320;           // 20 ms
    static final int START = 3, END = 35, PRE = 15;        // 60 ms to start, 700 ms of quiet to end, 300 ms kept before
    static final int MIN = 10, MAX = 15 * 1000 / 20;       // under 200 ms of voice is a click; 15 s at most

    private final ArrayDeque<byte[]> pre = new ArrayDeque<>();
    private final ByteArrayOutputStream utt = new ByteArrayOutputStream();
    private double noise = 150;
    private int loud, quiet, voiced, frames;
    private boolean inSpeech;
    volatile boolean strict;  // Claude is talking: only clearly louder speech counts (its echo must not)

    boolean inSpeech() { return inSpeech; }

    int voicedMs() { return voiced * 20; }

    /** Feed one 20 ms frame (640 bytes). Returns a finished utterance, or null. */
    byte[] feed(byte[] frame) {
        double level = rms(frame);
        boolean isLoud = level > Math.max(noise * (strict ? 4 : 2.5), strict ? 900 : 400);
        if (!inSpeech) {
            pre.add(frame);
            if (pre.size() > PRE) pre.poll();
            if (isLoud) {
                loud++;
            } else {
                loud = 0;
                noise = Math.max(50, noise * 0.95 + level * 0.05);  // learn the room only while nobody talks
            }
            if (loud >= START) {
                inSpeech = true;
                utt.reset();
                for (byte[] f : pre) utt.write(f, 0, f.length);
                voiced = loud;
                frames = pre.size();
                quiet = 0;
            }
            return null;
        }
        utt.write(frame, 0, frame.length);
        frames++;
        if (isLoud) { voiced++; quiet = 0; } else quiet++;
        if (quiet < END && frames < MAX) return null;
        inSpeech = false;
        loud = 0;
        pre.clear();
        return voiced >= MIN ? utt.toByteArray() : null;
    }

    static double rms(byte[] f) {
        long sum = 0;
        for (int i = 0; i + 1 < f.length; i += 2) {
            int s = (short) ((f[i] & 0xff) | (f[i + 1] << 8));
            sum += (long) s * s;
        }
        return Math.sqrt(sum / (double) (f.length / 2));
    }

    // --- self-check, run in CI ---

    private static byte[] tone(double amp, int ms, java.util.Random r) {
        byte[] b = new byte[ms * RATE / 1000 * 2];
        for (int i = 0; i < b.length / 2; i++) {
            int s = (int) (amp * Math.sin(i * 2 * Math.PI * 220 / RATE) + r.nextGaussian() * 60);
            b[2 * i] = (byte) s;
            b[2 * i + 1] = (byte) (s >> 8);
        }
        return b;
    }

    private static int run(Vad v, byte[] audio, java.util.List<byte[]> out) {
        for (int i = 0; i + FRAME * 2 <= audio.length; i += FRAME * 2) {
            byte[] u = v.feed(java.util.Arrays.copyOfRange(audio, i, i + FRAME * 2));
            if (u != null) out.add(u);
        }
        return out.size();
    }

    public static void main(String[] a) {
        java.util.Random r = new java.util.Random(1);
        Vad v = new Vad();
        java.util.List<byte[]> out = new java.util.ArrayList<>();
        run(v, tone(0, 1000, r), out);                       // room noise only
        if (!out.isEmpty()) throw new AssertionError("noise is not speech");
        run(v, tone(3000, 1500, r), out);                    // 1.5 s of talking
        run(v, tone(0, 1000, r), out);                       // then quiet
        if (out.size() != 1) throw new AssertionError("one utterance, got " + out.size());
        int ms = out.get(0).length / 2 * 1000 / RATE;
        if (ms < 1500 || ms > 2600) throw new AssertionError("utterance length " + ms + " ms");
        run(v, tone(3000, 100, r), out);                     // a 100 ms click
        run(v, tone(0, 1000, r), out);
        if (out.size() != 1) throw new AssertionError("a click is not speech");
        v.strict = true;                                     // Claude talking: its quieter echo is ignored
        run(v, tone(700, 1500, r), out);
        run(v, tone(0, 1000, r), out);
        if (out.size() != 1) throw new AssertionError("echo while Claude talks");
        run(v, tone(6000, 20000, r), out);                   // a 20 s monologue is cut at 15 s
        if (out.size() != 2 || out.get(1).length != MAX * FRAME * 2) throw new AssertionError("15 s cap");
        System.out.println("Vad ok");
    }
}
