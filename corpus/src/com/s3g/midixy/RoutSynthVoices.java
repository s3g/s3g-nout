package com.s3g.midixy;

import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** One sustained voice per path, mixed before the shared master. */
final class RoutSynthVoices {
    static final int COUNT = GestureEngine.MIDI_BANKS * GestureEngine.LANES;
    static final int PREVIEW = COUNT, SLOTS = COUNT + 1, NATIVE_SLOTS = 2 * SLOTS;
    private static final int CONTACT_MASK = 127, VELOCITY_SHIFT = 7, NOTE_SHIFT = 14;
    private static final int NOTE_MASK = 255, ARTICULATION_SHIFT = 22;
    private static final float HEADROOM = .08f;
    private static final float[] SINE = new float[1024];
    static {
        for (int i = 0; i < SINE.length; i++) {
            SINE[i] = (float) Math.sin(i * (2 * Math.PI / SINE.length));
        }
    }

    private final AtomicIntegerArray targets;
    private final AtomicReferenceArray<RoutPercussion.Route> routes;
    private final VoicePair[] voices;
    private final RoutNativeDrums nativePool;
    private final AtomicReferenceArray<RoutSynthBankFx.Settings> effectSettings;
    private final RoutSynthBankFx[] bankEffects = new RoutSynthBankFx[GestureEngine.MIDI_BANKS];
    private final AtomicReferenceArray<RoutDrumPatch> patches;
    private final float[] nativeSamples = new float[2 * RoutPercussionMix.BLOCK];
    private final int rate, overlapFrames;
    private final float overlapStep;
    private int seed = 0x71e58329;
    private final float release, toneSlew, mixSlew, biteDecay, envelopeEditDecay;
    private final float[] increments = new float[128];

    RoutSynthVoices(int rate, AtomicIntegerArray targets, AtomicReferenceArray<RoutPercussion.Route> routes) {
        this(rate, targets, routes, null, null);
    }

    RoutSynthVoices(int rate, AtomicIntegerArray targets, AtomicReferenceArray<RoutPercussion.Route> routes,
                    AtomicReferenceArray<RoutDrumPatch> patches, RoutNativeDrums nativePool) {
        this(rate, targets, routes, patches, nativePool, null);
    }

    RoutSynthVoices(int rate, AtomicIntegerArray targets, AtomicReferenceArray<RoutPercussion.Route> routes,
                    AtomicReferenceArray<RoutDrumPatch> patches, RoutNativeDrums nativePool,
                    AtomicReferenceArray<RoutSynthBankFx.Settings> effectSettings) {
        this.rate = rate;
        this.effectSettings = effectSettings;
        if (effectSettings != null) {
            for (int i = 0; i < bankEffects.length; i++) {
                bankEffects[i] = new RoutSynthBankFx(rate, RoutPercussionMix.BLOCK);
            }
        }
        this.targets = targets;
        this.routes = routes;
        this.nativePool = nativePool;
        this.patches = patches;
        voices = new VoicePair[targets.length()];
        overlapFrames = Math.max(2, Math.round(rate * .006f));
        overlapStep = 1f / (overlapFrames - 1);
        release = HEADROOM / (rate * .025f);
        toneSlew = 1f / (rate * .012f);
        mixSlew = 200f / rate;
        biteDecay = 1 - 1f / (rate * .035f);
        envelopeEditDecay = (float) Math.exp(-1d / (rate * .008));
        RoutMixerEq.Table eq = new RoutMixerEq.Table(rate);
        for (int i = 0; i < voices.length; i++) {
            RoutSynthBankFx effects = i == PREVIEW ? null : bankEffects[i / GestureEngine.LANES];
            voices[i] = new VoicePair(eq, i, effects);
        }
        for (int note = 0; note < increments.length; note++) {
            increments[note] = (float) (440 * Math.pow(2, (note - 69) / 12d) * SINE.length / rate);
        }
    }

    static int target(int previous, int note, int velocity, float contact) {
        return target(previous, note, velocity, contact, 0);
    }

    static int target(int previous, int note, int velocity, float contact, int articulation) {
        if (note < 0) return 0;
        int index = note + 1;
        if (note(previous) == note && articulation(previous) == articulation) {
            velocity = (previous >>> VELOCITY_SHIFT) & 127;
        }
        return articulation << ARTICULATION_SHIFT | index << NOTE_SHIFT | velocity << VELOCITY_SHIFT
                | Math.round(CONTACT_MASK * GestureEngine.clamp(contact));
    }

    private static int note(int state) { return ((state >>> NOTE_SHIFT) & NOTE_MASK) - 1; }

    private static int articulation(int state) { return state >>> ARTICULATION_SHIFT;
    }

    boolean prepare() {
        boolean wet = false;
        for (int slot = 0; slot < voices.length; slot++) {
            VoicePair pair = voices[slot];
            Voice voice = pair.current;
            pair.state = targets.get(slot);
            pair.patch = patches == null ? null : patches.get(slot);
            if (pair.state == 0 && voice.level == 0 && pair.overlap == 0) {
                voice.pitch = RoutSynth.REST;
                voice.patch = null;
                continue;
            }
            RoutPercussion.Route route = routes.get(slot);
            if (route == null) route = RoutPercussion.Route.PREVIEW;
            wet |= prepareVoice(voice, route);
            if (pair.overlap > 0) wet |= prepareVoice(pair.outgoing, route);
        }
        return wet;
    }

    private static boolean prepareVoice(Voice voice, RoutPercussion.Route route) {
        voice.route = route;
        if (voice.level == 0) voice.eq.reset(route.eq);
        else voice.eq.prepare(route.eq);
        return route.hasSends() || voice.sends[RoutPercussionMix.DELAY] > .0001f
                || voice.sends[RoutPercussionMix.REVERB] > .0001f;
    }

    private RoutDrumSynth.BankPeaks meters;

    void meter(RoutDrumSynth.BankPeaks peaks) { meters = peaks; }

    void mix(float[] stereo, int start, int end, RoutPercussionMix effects) {
        if (effectSettings != null) {
            for (int bank = 0; bank < bankEffects.length; bank++) {
                RoutSynthBankFx.Settings settings = effectSettings.get(bank);
                bankEffects[bank].begin(settings == null ? RoutSynthBankFx.Settings.DEFAULT : settings, end - start);
            }
        }
        for (VoicePair pair : voices) {
            if (pair.state != 0 || pair.current.level != 0 || pair.overlap > 0) {
                mixPath(pair, stereo, start, end, effects);
            }
        }
        if (effectSettings != null) {
            for (int bank = 0; bank < bankEffects.length; bank++) {
                bankEffects[bank].mixDrive(stereo, start, end, effects, meters, bank);
            }
        }
    }

    private void mixPath(VoicePair pair, float[] stereo, int start, int end, RoutPercussionMix effects) {
        int frame = start;
        while (frame < end) {
            Voice voice = pair.current;
            int desiredPitch = note(pair.state);
            boolean needNote = desiredPitch >= 0 && (desiredPitch != voice.pitch
                    || articulation(pair.state) != voice.articulation || voice.releasing
                    || voice.patch != pair.patch && (voice.patch == null || !voice.patch.sameVoiceSource(pair.patch)));
            if (pair.overlap == 0) {
                if (needNote) {
                    if (voice.level > 0) {
                        tailToOutgoing(pair);
                        voice = pair.current;
                    }
                    startVoice(voice, pair.state, pair.patch);
                } else {
                    adoptShape(voice, pair.state, pair.patch);
                }
            } else if (!needNote && desiredPitch >= 0) {
                adoptShape(voice, pair.state, pair.patch);
            }
            if (pair.overlap == 0) {
                mixLayer(voice, stereo, start, frame, end, 1f, 0f, effects);
                return;
            }
            // Each layer keeps its oscillator and envelope. Their gains sum to one during the handoff.
            int count = Math.min(end - frame, pair.overlap);
            float incoming = (overlapFrames - pair.overlap) * overlapStep;
            mixLayer(pair.outgoing, stereo, start, frame, frame + count, 1f - incoming, -overlapStep, effects);
            mixLayer(voice, stereo, start, frame, frame + count, incoming, overlapStep, effects);
            pair.overlap -= count;
            frame += count;
        }
    }

    private void tailToOutgoing(VoicePair pair) {
        Voice current = pair.current;
        Voice spare = pair.outgoing;
        spare.route = current.route;
        spare.eq.reset(current.route.eq);
        spare.left = current.left;
        spare.right = current.right;
        spare.ensemble = current.ensemble;
        System.arraycopy(current.sends, 0, spare.sends, 0, spare.sends.length);
        pair.current = spare;
        pair.outgoing = current;
        pair.overlap = overlapFrames;
    }

    private void adoptShape(Voice voice, int state, RoutDrumPatch patch) {
        voice.state = state;
        if (voice.patch != null && voice.patch != patch && voice.patch.sameVoiceSource(patch)) {
            retargetShape(voice, patch);
        }
    }

    private void mixLayer(Voice voice, float[] stereo, int start, int first, int end,
                          float fade, float fadeStep, RoutPercussionMix effects) {
        voice.fade = fade;
        voice.fadeStep = fadeStep;
        int pitch = note(voice.state);
        if (voice.patch == null) mixBasic(voice, stereo, start, first, end, pitch, effects);
        else mixPatched(voice, stereo, start, first, end, pitch, effects);
    }

    void mixEnsemble(float[] stereo, int start, int end) {
        if (effectSettings != null) {
            for (int bank = 0; bank < bankEffects.length; bank++) {
                bankEffects[bank].mixEnsemble(stereo, start, end, meters, bank);
            }
        }
    }

    private void mixBasic(Voice voice, float[] stereo, int start, int first, int end, int pitch,
                          RoutPercussionMix effects) {
        float size = contact(voice.state);
        float level = strike(voice.state) * HEADROOM;
        if (pitch < 0) voice.pitch = pitch;
        float tone = pitch < 0 ? voice.tone : .06f + .66f * size;
        for (int frame = first; frame < end; frame++) {
            voice.level = Math.max(voice.level - release, Math.min(level, voice.level + voice.attack));
            if (voice.level == 0) break;
            voice.tone += toneSlew * (tone - voice.tone);
            voice.bite *= biteDecay;
            float sample = basic(voice);
            if (!Float.isNaN(voice.route.cutoff) || voice.cutoffPosition < .999f) {
                if ((voice.filterTick++ & 15) == 0) tuneFilter(voice, RoutModulation.MAX_CUTOFF, 0, 1f);
                sample = voice.lowPass.tick(sample);
            }
            add(voice, stereo, start, frame, sample * voice.level, effects);
        }
    }

    private float basic(Voice voice) {
        float sample = (sine(voice.phase) + (voice.tone + voice.bite) * sine(2 * voice.phase)) / 1.30f;
        voice.phase += voice.increment;
        if (voice.phase >= SINE.length) voice.phase -= SINE.length;
        return sample;
    }

    private void mixPatched(Voice voice, float[] stereo, int start, int frame, int end, int pitch,
                            RoutPercussionMix effects) {
        float size = contact(voice.state);
        if (pitch < 0 && !voice.releasing) {
            voice.releasing = true;
            voice.ampReleasePhase = voice.filterReleasePhase = 0;
            voice.releaseLevel = voice.level;
            voice.filterRelease = voice.filterEnvelope;
            voice.ampOffset = voice.filterOffset = 0;
        }
        if (voice.level == 0 && voice.releasing) {
            voice.patch = null;
            voice.pitch = RoutSynth.REST;
            return;
        }
        int nativeStart = frame;
        nativePool.render(voice.nativeSlot, nativeSamples, end - frame);
        RoutDrumPatch patch = voice.patch;
        double ampReleaseStep = 1d / Math.max(rate * .005, patch.amp.release * rate * .001);
        double filterReleaseStep = 1d / Math.max(1, patch.filter.release * rate * .001);
        float millis = 1000f / rate;
        for (; frame < end; frame++) {
            if (voice.releasing) {
                voice.level = voice.releaseLevel * (float) Math.max(0, 1 - voice.ampReleasePhase);
                voice.filterEnvelope = voice.filterRelease * (float) Math.max(0, 1 - voice.filterReleasePhase);
                voice.ampReleasePhase += ampReleaseStep;
                voice.filterReleasePhase += filterReleaseStep;
            } else {
                float age = voice.age * millis;
                float amplitude = voice.levelScale * patch.amp.held(age * voice.attackScale);
                voice.level = GestureEngine.bounded(amplitude + voice.ampOffset, 0f, voice.levelScale);
                voice.filterEnvelope = GestureEngine.clamp(patch.filter.held(age) + voice.filterOffset);
                voice.ampOffset = decayEdit(voice.ampOffset);
                voice.filterOffset = decayEdit(voice.filterOffset);
            }
            voice.contact += (size - voice.contact) * toneSlew;
            if ((voice.filterTick++ & 15) == 0) {
                float follow = Math.min(1f, 16f * toneSlew);
                voice.filterDepth += follow * (patch.filterDepth - voice.filterDepth);
                voice.resonance += follow * (patch.resonance - voice.resonance);
                float sweep = (float) Math.exp(voice.filterDepth * voice.filterEnvelope);
                tuneFilter(voice, patch.cutoff, voice.resonance, sweep * (.64f + 1.12f * voice.contact));
            }
            float signal = voice.lowPass.tick(nativeSample(frame - nativeStart));
            add(voice, stereo, start, frame, signal * voice.level, effects);
            if (voice.age < 8 * rate) voice.age++;
            if (voice.releasing && voice.level == 0) {
                voice.patch = null;
                voice.pitch = RoutSynth.REST;
                break;
            }
        }
    }

    private void retargetShape(Voice voice, RoutDrumPatch next) {
        RoutDrumPatch previous = voice.patch;
        // Keep the running oscillator and the envelope's age. Slew any change in its current value.
        if (!voice.releasing) {
            float age = voice.age * (1000f / rate);
            if (!previous.amp.sameHeldShape(next.amp)) {
                voice.ampOffset = voice.level - voice.levelScale * next.amp.held(age * voice.attackScale);
            }
            if (!previous.filter.sameHeldShape(next.filter)) {
                voice.filterOffset = voice.filterEnvelope - next.filter.held(age);
            }
        }
        if (previous.cutoff != next.cutoff) voice.cutoffMoving = true;
        voice.patch = next;
    }

    private float decayEdit(float offset) {
        return Math.abs(offset) < .000001f ? 0f : offset * envelopeEditDecay;
    }

    private void tuneFilter(Voice voice, float base, float resonance, float scale) {
        float cutoff = voice.route.cutoff;
        if (Float.isNaN(cutoff) && !voice.cutoffMoving) {
            voice.lowPass.tune(base * scale, resonance, rate);
            return;
        }
        float target = Float.isNaN(cutoff) ? RoutModulation.cutoffPosition(base) : cutoff;
        voice.cutoffPosition += Math.min(1f, 16f * toneSlew) * (target - voice.cutoffPosition);
        voice.cutoffMoving = !Float.isNaN(cutoff) || Math.abs(target - voice.cutoffPosition) > .0001f;
        voice.lowPass.tune(RoutModulation.cutoffHz(voice.cutoffPosition) * scale, resonance, rate);
    }

    private void startVoice(Voice voice, int state, RoutDrumPatch patch) {
        int pitch = note(state);
        float strike = strike(state);
        float size = contact(state);
        voice.state = state;
        voice.patch = patch;
        voice.pitch = pitch;
        voice.articulation = articulation(voice.state);
        voice.age = voice.filterTick = 0;
        voice.releasing = false;
        voice.level = 0;
        voice.filterEnvelope = voice.ampOffset = voice.filterOffset = 0;
        voice.filterDepth = voice.patch == null ? 0 : voice.patch.filterDepth;
        voice.resonance = voice.patch == null ? 0 : voice.patch.resonance;
        voice.contact = size;
        voice.levelScale = .23f * strike;
        voice.attackScale = .76f + .48f * strike;
        voice.lowPass.reset();
        float base = voice.patch == null ? RoutModulation.MAX_CUTOFF : voice.patch.cutoff;
        voice.cutoffMoving = !Float.isNaN(voice.route.cutoff);
        voice.cutoffPosition = voice.cutoffMoving ? voice.route.cutoff : RoutModulation.cutoffPosition(base);
        if (voice.patch == null) {
            voice.phase = 0;
            voice.tone = .06f + .66f * size;
            voice.increment = increments[pitch];
            voice.attack = strike * HEADROOM / (rate * (.015f - .010f * strike));
            voice.bite = .45f * strike * strike;
            return;
        }
        int tuned = pitch + voice.patch.tune;
        float frequency = (float) Math.min(rate * .42, 440 * Math.pow(2, (tuned - 69) / 12d));
        nativePool.strike(voice.nativeSlot, voice.patch, seed += 0x9e3779b9, frequency);
    }

    private static float strike(int state) { return ((state >>> VELOCITY_SHIFT) & 127) / 127f; }
    private static float contact(int state) { return (state & CONTACT_MASK) / (float) CONTACT_MASK; }

    private float nativeSample(int frame) {
        return (nativeSamples[frame * 2] + nativeSamples[frame * 2 + 1]) * .5f;
    }

    private void add(Voice voice, float[] stereo, int start, int frame, float sample, RoutPercussionMix effects) {
        voice.left += mixSlew * (voice.route.left - voice.left);
        voice.right += mixSlew * (voice.route.right - voice.right);
        float shaped = voice.eq.mono(sample) * voice.fade;
        voice.fade += voice.fadeStep;
        float left = shaped * voice.left, right = shaped * voice.right;
        RoutSynthBankFx bank = voice.effects;
        if (bank != null) {
            voice.ensemble += mixSlew * (voice.route.ensemble - voice.ensemble);
            bank.feedEnsemble(2 * (frame - start), left, right, voice.ensemble);
            if (bank.driving()) {
                voice.route.smoothSends(voice.sends, mixSlew);
                bank.feedDrive(2 * (frame - start), left, right,
                        voice.sends[RoutPercussionMix.DELAY], voice.sends[RoutPercussionMix.REVERB]);
                return;
            }
        }
        if (meters != null) meters.add(voice.bank, frame, left, right);
        if (effects == null) {
            stereo[2 * frame] += left;
            stereo[2 * frame + 1] += right;
        } else {
            voice.route.smoothSends(voice.sends, mixSlew);
            effects.add(frame - start, left, right, voice.sends);
        }
    }

    private static float sine(float phase) {
        int step = (int) phase;
        int index = step & (SINE.length - 1);
        float a = SINE[index], b = SINE[(index + 1) & (SINE.length - 1)];
        return a + (b - a) * (phase - step);
    }

    private static final class VoicePair {
        Voice current, outgoing;
        int state, overlap;
        RoutDrumPatch patch;

        VoicePair(RoutMixerEq.Table table, int path, RoutSynthBankFx effects) {
            current = new Voice(table, RoutDrumSynth.VOICES + path, effects, path);
            outgoing = new Voice(table, RoutDrumSynth.VOICES + SLOTS + path, effects, path);
        }
    }

    private static final class Voice {
        final int nativeSlot;
        int pitch = RoutSynth.REST, articulation, state, age, filterTick;
        boolean releasing;
        double ampReleasePhase, filterReleasePhase;
        float level, phase, increment, tone, bite, attack, left, right, fade, fadeStep;
        float contact, filterEnvelope, releaseLevel, filterRelease, levelScale, attackScale;
        float ampOffset, filterOffset, filterDepth, resonance;
        float cutoffPosition = 1f;
        boolean cutoffMoving;
        RoutDrumPatch patch;
        final LowPass lowPass = new LowPass();
        final RoutMixerEq.Filter eq;
        RoutPercussion.Route route;
        final RoutSynthBankFx effects;
        float ensemble;
        final float[] sends = new float[RoutPercussionMix.BUSES.length];

        final int bank;

        Voice(RoutMixerEq.Table table, int nativeSlot, RoutSynthBankFx effects, int path) {
            bank = path == PREVIEW ? -1 : path / GestureEngine.LANES;
            this.nativeSlot = nativeSlot;
            this.effects = effects;
            eq = new RoutMixerEq.Filter(table);
        }
    }

    private static final class LowPass {
        private float a1, a2, a3, band, low;

        void reset() { band = low = 0; }

        void tune(float cutoff, float resonance, int rate) {
            float g = (float) Math.tan(Math.PI * Math.max(40, Math.min(rate * .43f, cutoff)) / rate);
            float damping = 1.42f - resonance * .0122f;
            a1 = 1 / (1 + g * (g + damping));
            a2 = g * a1;
            a3 = g * a2;
        }

        float tick(float value) {
            float v = value - low;
            float nextBand = a1 * band + a2 * v;
            float nextLow = low + a2 * band + a3 * v;
            band = 2 * nextBand - band;
            low = 2 * nextLow - low;
            return nextLow;
        }
    }

}
