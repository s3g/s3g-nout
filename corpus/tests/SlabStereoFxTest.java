package com.s3g.midixy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.util.Arrays;

import static com.s3g.midixy.RoutPercussionMix.Bus.ROTARY;
import static com.s3g.midixy.RoutPercussionMix.Bus.TAPE;

public final class SlabStereoFxTest {
    private static final RoutPercussionMix.Settings DEFAULT = RoutPercussionMix.Settings.DEFAULT;
    private static final int BLOCK = 192;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static float[] tone(int rate, int frames) {
        float[] out = new float[2 * frames];
        for (int i = 0; i < frames; i++) {
            out[2*i] = .25f * (float) Math.sin(2 * Math.PI * 220 * i / rate);
            out[2*i + 1] = .15f * (float) Math.sin(2 * Math.PI * 660 * i / rate);
        }
        return out;
    }

    private static void tapeBlocks(SlabTape tape, float[] audio, boolean brake) {
        for (int i = 0; i < audio.length / 2; i += BLOCK)
            tape.process(audio, i, Math.min(audio.length / 2, i + BLOCK), brake);
    }

    private static void signalTests(int rate) {
        SlabRotary rotor = new SlabRotary(rate);
        SlabTape tape = new SlabTape(rate);
        rotor.configure(DEFAULT);
        tape.configure(DEFAULT);
        float[] original = tone(rate, rate), out = original.clone();
        rotor.process(out, 0, rate);
        tapeBlocks(tape, out, false);
        check(Arrays.equals(original, out), "factory bypass changes dry audio");
        for (int pan : new int[]{0, 100}) {
            rotor.configure(DEFAULT.edit(ROTARY, 0, pan));
            out = original.clone();
            for (int i = 0; i < rate; i += BLOCK) rotor.process(out, i, Math.min(rate, i + BLOCK));
            for (int i = rate / 2; i < rate; i++) {
                int p = 2 * i;
                float mono = (original[p] + original[p + 1]) * .5f;
                check(Math.abs(out[p] - (pan == 0 ? mono : original[p+1])) < 1e-5f &&
                        Math.abs(out[p+1] - (pan == 0 ? mono : original[p])) < 1e-5f, "rotary cross-pan");
            }
        }
        RoutPercussionMix.Settings clean = DEFAULT.edit(TAPE, 1, 0).edit(TAPE, 4, 0)
                .edit(TAPE, 5, 1).edit(TAPE, 6, -84).edit(TAPE, 7, 100);
        tape.configure(clean);
        out = new float[2 * rate];
        tapeBlocks(tape, out, false);
        for (float sample : out) check(sample == 0, "hiss off produces noise");
        out = new float[128];
        out[6] = .5f;
        tape.process(out, 3, 50, false);
        check(out[6] == 0 && out[8] == 0 && out[10] > .4f && out[11] == 0, "tape reference stereo alignment");
        out = original.clone();
        tapeBlocks(tape, out, true);
        for (int i = out.length - 512; i < out.length; i++) check(out[i] == 0, "brake did not stop wet tape");
        out = original.clone();
        tapeBlocks(tape, out, false);
        float peak = 0;
        for (int i = rate; i < out.length; i++) peak = Math.max(peak, Math.abs(out[i]));
        check(peak > .2f, "tape did not restart");

        rotor.configure(DEFAULT.edit(ROTARY, 7, 100));
        out = original.clone();
        for (int i = 0; i < rate; i += BLOCK) rotor.process(out, i, Math.min(rate, i + BLOCK));
        double delta = 0;
        for (int i = rate; i < out.length; i++) delta += Math.abs(out[i] - original[i]);
        check(delta / rate > .02, "rotary cabinet produced no motion");
        tape.configure(clean.edit(TAPE, 0, 4).edit(TAPE, 1, 100).edit(TAPE, 2, 100)
                .edit(TAPE, 3, 100).edit(TAPE, 4, 100).edit(TAPE, 6, -54));
        for (int i = 0; i < 4; i++) {
            out = original.clone();
            tapeBlocks(tape, out, false);
            for (float x : out) check(Math.abs(x) < 1, "tape output unstable");
        }
        out = new float[2 * rate];
        tapeBlocks(tape, out, false);
        double noise = 0;
        for (int i = rate; i < out.length; i += 2) noise += Math.abs(out[i] - out[i+1]);
        check(noise > .01, "stereo tape hiss absent");
    }

    private static void recording() {
        RoutDrumSynth dry = new RoutDrumSynth(48000), wet = new RoutDrumSynth(48000);
        wet.configureEffects(DEFAULT.edit(ROTARY, 7, 90).edit(TAPE, 1, 90).edit(TAPE, 7, 100), 120);
        dry.preview(RoutDrumPatch.preset(0));
        wet.preview(RoutDrumPatch.preset(0));
        float[] reference = new float[16384], output = reference.clone(), recording = reference.clone();
        dry.render(reference, 0, reference.length / 2);
        wet.render(output, 0, output.length / 2, recording);
        check(Arrays.equals(output, recording), "recording missed the stereo insert chain");
        double difference = 0;
        for (int i = 0; i < output.length; i++) difference += Math.abs(reference[i]-recording[i]);
        check(difference > 1, "inserts did not process the mix");
    }

    private static void recall(String fixture) throws Exception {
        GestureScenes.Scene old;
        try (DataInputStream in = new DataInputStream(new FileInputStream(fixture))) { old = GestureScenes.read(in); }
        check(!old.effects.usesStereoInserts(), "legacy scene acquired insert settings");
        RoutPercussionMix.Settings edited = old.effects.edit(ROTARY, 1, 230).edit(TAPE, 0, 3);
        GestureScenes.Scene authored = GestureScenes.Scene.withBanks(new GestureScenes.Scene[]{old.bank(0)},
                old.activeBank, old.bpm, old.master, edited).withPhrase(old.phrase);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        GestureScenes.write(new DataOutputStream(bytes), authored);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            GestureScenes.Scene read = GestureScenes.read(in);
            check(read.effects.same(edited) && authored.sameEdit(read) && in.read() == -1, "inactive insert settings or scene lost");
        }
    }

    public static void main(String[] args) throws Exception {
        signalTests(44100);
        signalTests(48000);
        recording();
        recall(args[0]);
        System.out.println("SLAB stereo FX: bypass, cross-pan, rotary, tape alignment, brake, capture and scene recall passed.");
    }
}
