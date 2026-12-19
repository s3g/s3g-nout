package com.s3g.midixy;

import java.util.Arrays;

/** TRKR's lightweight drum voices adapted for ROUT's contact size and pad mixer. */
final class RoutDrumSynth {
    private static final double TAU = 2 * Math.PI;
    private static final int SIZE = 256, POLYPHONY = 32, MODES = 8;
    private static final float[] SINE = new float[2048];
    private static final float[][] BODIES = {
        {1, 1.593f, 2.136f, 2.653f, 3.155f, 3.598f, 4.12f, 4.72f},
        {1, 2, 3.01f, 4.05f, 5.1f, 6.2f, 7.35f, 8.5f},
        {1, 1.58f, 2.12f, 2.62f, 3.25f, 3.97f, 4.7f, 5.6f},
        {1, 1.55f, 2.26f, 3.07f, 4.1f, 5.17f, 6.4f, 7.7f},
        {1, 1.4142f, 2.01f, 2.75f, 3.76f, 5.04f, 6.4f, 8.27f},
        {1, 1.46f, 1.91f, 2.43f, 3.02f, 3.72f, 4.54f, 5.48f},
        {1, 1.34f, 1.71f, 2.1f, 3.03f, 4.16f, 6.31f, 9.08f},
        {1, 1.593f, 2.136f, 2.653f, 3.155f, 3.598f, 6.2f, 8.7f}
    };
    private static final float[][] WEIGHTS = {
        {1, .8f, .65f, .5f, .38f, .3f, .22f, .16f}, {1, .18f, .1f, .06f, .04f, .02f, .01f, .005f},
        {1, .8f, .6f, .45f, .3f, .22f, .15f, .1f}, {1, .6f, .4f, .28f, .17f, .12f, .08f, .04f},
        {.8f, 1, .7f, .5f, .4f, .28f, .19f, .12f}, {.18f, .35f, .6f, .8f, 1, .9f, .7f, .5f},
        {.25f, .4f, .6f, .85f, 1, .8f, .6f, .35f}, {1, .8f, .6f, .42f, .3f, .22f, .1f, .05f}
    };
    private static final float[] BODY_NOISE = {.35f, .15f, .95f, .35f, .25f, .7f, .7f, .65f};
    private static final float[][][][] TABLES = tables();
    static {
        for (int i = 0; i < SINE.length; i++) SINE[i] = (float) Math.sin(TAU * i / SINE.length);
    }

    private final int rate, fadeFrames, clapPeriod;
    private final float noiseSmoothing, mixSlew, dcSlew, msPerSample;
    private final RoutPercussionMix effects;
    private final SlabRotary rotary;
    private final SlabTape tape;
    boolean tapeBrake;
    static final int VOICES = POLYPHONY + 1;
    private final Voice[] voices = new Voice[VOICES];
    private static final float VOICE_HEADROOM = .46f;
    private final RoutNativeDrums fullDrums;
    private final RoutSynthVoices synthVoices;
    private NoutCorpusVoices corpusVoices;

    void setCorpusVoices(NoutCorpusVoices voices) { corpusVoices = voices; }
    private final ResonGroup[] resonGroups;
    private final float[] fullStereo = new float[2 * RoutPercussionMix.BLOCK];
    private final RoutPercussion.Channel previewMix = new RoutPercussion.Channel();
    private int strikeSeed = 0x9e3779b9, previewSeed = 0x85ebca6b;
    private float master = 1, currentMaster = 1;
    private float outputTrim = 1, currentOutputTrim = 1;

    RoutDrumSynth(int rate) { this(rate, null); }

    RoutDrumSynth(int rate, RoutNativeDrums fullDrums) { this(rate, fullDrums, null); }

    RoutDrumSynth(int rate, RoutNativeDrums fullDrums, RoutSynthVoices synthVoices) {
        this.fullDrums = fullDrums;
        this.synthVoices = synthVoices;
        this.rate = rate;
        msPerSample = 1000f / rate;
        previewMix.route = RoutPercussion.Route.PREVIEW;
        effects = new RoutPercussionMix(rate);
        rotary = new SlabRotary(rate);
        tape = new SlabTape(rate);
        configureEffects(RoutPercussionMix.Settings.DEFAULT, RoutPercussion.DEFAULT_BPM);
        fadeFrames = Math.max(1, rate / 250);
        clapPeriod = Math.max(1, rate / 126);
        noiseSmoothing = onePole(rate, 1900);
        mixSlew = Math.min(1, 250f / rate);
        dcSlew = onePole(rate, 18);
        resonGroups = new ResonGroup[fullDrums == null ? 0 : voices.length];
        RoutMixerEq.Table eq = new RoutMixerEq.Table(rate);
        for (int i = 0; i < voices.length; i++) {
            voices[i] = new Voice(i, fullDrums != null, eq);
            if (i < resonGroups.length) resonGroups[i] = new ResonGroup(i);
        }
    }

    void setMaster(float gain) { master = gain; }

    void setOutputTrim(float gain, boolean routeChanged) {
        outputTrim = gain;
        if (routeChanged) currentOutputTrim = 1f;
    }

    void configureEffects(RoutPercussionMix.Settings settings, int bpm) {
        effects.configure(settings, bpm);
        rotary.configure(settings);
        tape.configure(settings);
    }


    void strike(RoutPercussion.Hit hit) {
        RoutPercussion.Route route = hit.mix.route;
        RoutPercussion.Route modulated = hit.mix.currentRoute();
        if (route.left == 0 && route.right == 0 && modulated.left == 0 && modulated.right == 0) return;
        strike(hit.patch, hit.velocity, hit.size, hit.mix);
    }

    void strike(RoutDrumPatch patch, float velocity, float size, RoutPercussion.Channel mix) {
        Voice v = voices[0];
        for (int i = 0; i < POLYPHONY; i++) {
            Voice voice = voices[i];
            if (voice.patch == null || voice.priority() < v.priority()) v = voice;
            if (voice.patch == null) break;
        }
        trigger(v, patch, velocity, size, mix, strikeSeed += 0x6d2b79f5);
    }

    void preview(RoutDrumPatch patch) {
        Voice preview = voices[POLYPHONY];
        if (patch != null) {
            trigger(preview, patch, .76f, .55f, previewMix, previewSeed += 0x6d2b79f5);
        } else if (preview.patch != null) {
            fadeVoice(preview);
            preview.patch = null;
        }
    }

    private void fadeVoice(Voice v) {
        if (v.lastL != 0 || v.lastR != 0) {
            System.arraycopy(v.sends, 0, v.tailSends, 0, v.sends.length);
            v.tailBank = v.mix.bank;
            v.tailL += v.lastL;
            v.tailR += v.lastR;
        }
        v.tailFrames = fadeFrames;
        v.lastL = v.lastR = 0;
    }

    private void trigger(Voice v, RoutDrumPatch patch, float velocity, float size,
                         RoutPercussion.Channel mix, int seed) {
        fadeVoice(v);
        v.patch = patch;
        v.mix = mix;
        RoutPercussion.Route route = mix.currentRoute();
        v.left = route.left;
        v.right = route.right;
        v.eq.reset(route.eq);
        route.smoothSends(v.sends, 1);
        v.age = 0;
        v.noise = seed | 1;
        v.bits = (v.noise & 0x7ffff) | 1;
        v.phase = v.noiseLow = v.held = v.band = v.low = v.dust = 0;
        v.filterL = v.filterR = v.filterBandL = v.filterBandR = v.dcL = v.dcR = v.side = 0;
        v.modPhase = ((v.noise >>> 12) & 255) / 256f;
        v.bendEnvelope = v.fmEnvelope = v.noiseEnvelope = 1;
        v.level = VOICE_HEADROOM * velocity * (.64f + .36f * velocity);
        v.gain = 0;
        v.bodyFall = fall(rate, Math.max(1, patch.decay) * (.8f + size * .5f));
        v.attack = 1000f / (rate * patch.attack);
        v.cutoffScale = .82f + .18f * size;
        v.filterDamping = patch.resonance == 0 ? 0 : 2f - .017f * patch.resonance;
        setCutoff(v, patch.filterDepth == 0 ? patch.cutoff : patch.sweptCutoff(0));
        float tune = pitch(patch.tune);
        v.step = patch.frequency() * tune / rate * (.94f + .09f * velocity + .07f * size);
        v.brightness = .58f + .42f * size;
        if (patch.engine.pages != null) {
            if (fullDrums == null) throw new IllegalStateException("FULL engine pool is unavailable");
            fullDrums.strike(v.slot, patch, seed, v.step * rate);
            return;
        }
        switch (patch.engine) {
            case FM:
                v.bend = pitch(patch.tone(0)) - 1;
                v.bendFall = fall(rate, patch.tone(1));
                v.ratio = patch.tone(2) * .01f;
                v.index = (float) (patch.tone(3) * .01 / TAU) * (.72f + .55f * size + .24f * velocity);
                v.indexFall = fall(rate, patch.tone(4));
                v.impact = patch.tone(5) * .01f;
                v.noiseLevel = patch.tone(6) * .01f;
                v.noiseFall = fall(rate, patch.tone(7));
                break;
            case RESON:
                prepareReson(v, patch, size);
                break;
            case NOISE:
                v.color = patch.tone(1) * .01f;
                v.damping = .12f + .015f * patch.tone(2);
                v.density = patch.tone(3) * tune / rate;
                v.edge = patch.tone(4) * .01f;
                v.width = patch.tone(5) * .0022f;
                v.noiseCoefficient = GestureEngine.bounded((float) TAU * (1050 + 800 * v.color) * tune / rate, .002f, .35f);
                v.dust = .55f;
                break;
            case WT:
                v.shape = patch.tone(1) * .01f;
                v.scan = patch.tone(2) * .01f * (.75f + .5f * size);
                v.indexFall = fall(rate, patch.tone(3));
                v.bend = pitch(patch.tone(4)) - 1;
                v.bendFall = fall(rate, patch.tone(5));
                v.impact = patch.tone(6) * .01f;
                v.noiseLevel = patch.tone(7) * .01f;
                v.noiseFall = fall(rate, 180);
                break;
        }
    }

    private void prepareReson(Voice v, RoutDrumPatch patch, float size) {
        int body = patch.tone(0);
        float ring = patch.tone(1), damp = patch.tone(2) * .01f, bright = patch.tone(3) * .01f;
        float position = patch.tone(5) * .01f, stretch = patch.tone(7) * .01f;
        v.impact = patch.tone(4) * .01f;
        v.noiseLevel = patch.tone(6) * .01f * (.45f + .55f * BODY_NOISE[body]);
        v.noiseFall = fall(rate, GestureEngine.bounded(ring * .7f, 28, 420));
        float total = 0;
        for (int i = 0; i < MODES; i++) {
            float order = i / (float) (MODES - 1);
            float spot = (float) (.3 + .7 * Math.abs(Math.cos((i + 1) * position * TAU / 4)));
            v.modePhase[i] = 0;
            v.modeStep[i] = v.step * (float) Math.pow(BODIES[body][i], stretch);
            float guard = GestureEngine.clamp((.43f - v.modeStep[i]) / .065f);
            float level = (float) (WEIGHTS[body][i] * spot * Math.pow(.15f + .85f * bright, order * 2.5));
            v.modeLevel[i] = guard * level * (1 - (1 - size) * i / 16f);
            v.modeFall[i] = fall(rate, ring * (1 - .88f * damp * order));
            total += level;
        }
        for (int i = 0; i < MODES; i++) v.modeLevel[i] /= Math.max(1, total);
    }

    private BankPeaks meters;

    void meter(BankPeaks peaks) {
        meters = peaks;
        if (synthVoices != null) synthVoices.meter(peaks);
    }

    /** Sums each bank before measuring its stereo peaks. Shared FX join after this tap. */
    static final class BankPeaks {
        private final float[][] stereo = new float[GestureEngine.MIDI_BANKS][2 * RoutPercussionMix.BLOCK];
        private final float[] peaks = new float[2 * GestureEngine.MIDI_BANKS];
        private final float decay;

        BankPeaks(int sampleRate) {
            decay = (float) Math.exp(-RoutPercussionMix.BLOCK / (.22 * sampleRate));
        }

        void begin() {
            for (float[] bank : stereo) Arrays.fill(bank, 0f);
        }

        void add(int bank, int frame, float left, float right) {
            if (bank < 0) return;
            float[] samples = stereo[bank];
            samples[2 * frame] += left;
            samples[2 * frame + 1] += right;
        }

        float[] measure() {
            for (int bank = 0; bank < stereo.length; bank++) {
                float left = 0, right = 0;
                float[] samples = stereo[bank];
                for (int i = 0; i < samples.length; i += 2) {
                    left = Math.max(left, Math.abs(samples[i]));
                    right = Math.max(right, Math.abs(samples[i + 1]));
                }
                peaks[2 * bank] = Math.max(left, peaks[2 * bank] * decay);
                peaks[2 * bank + 1] = Math.max(right, peaks[2 * bank + 1] * decay);
            }
            return peaks;
        }

        void clear() { Arrays.fill(peaks, 0f); }
    }

    void render(float[] stereo, int start, int end) {
        render(stereo, start, end, null);
    }

    void render(float[] stereo, int start, int end, float[] recording) {
        for (int offset = start; offset < end; offset += RoutPercussionMix.BLOCK) {
            renderBlock(stereo, offset, Math.min(end, offset + RoutPercussionMix.BLOCK), recording);
        }
    }

    private void renderBlock(float[] stereo, int start, int end, float[] recording) {
        boolean wet = effects.ringing();
        if (synthVoices != null) wet |= synthVoices.prepare();
        if (corpusVoices != null) wet |= corpusVoices.prepare();
        for (Voice v : voices) {
            if (v.patch != null) {
                v.route = v.mix.currentRoute();
                wet |= v.route.hasSends() || hasSends(v.sends);
            }
            wet |= v.tailFrames > 0 && hasSends(v.tailSends);
        }
        prepareResonGroups(end - start);
        if (wet) effects.begin(end - start);
        else Arrays.fill(stereo, 2 * start, 2 * end, 0);
        for (Voice v : voices) {
            if (v.patch != null) {
                RoutPercussion.Route route = v.route;
                v.eq.prepare(route.eq);
                boolean equalize = v.eq.active();
                float targetLeft = route.left, targetRight = route.right;
                boolean full = v.patch.engine.pages != null;
                ResonGroup group = v.patch.engine == RoutDrumPatch.Engine.RESON_FULL ? resonGroup(v.mix) : null;
                v.resonGroup = group;
                v.resonFrames = 0;
                if (full) fullDrums.render(v.slot, fullStereo, end - start);
                for (int frame = start; frame < end && v.patch != null; frame++) {
                    RoutDrumPatch patch = v.patch;
                    float ms = v.age * msPerSample;
                    v.gain = v.level * (patch.ampAdsr ? patch.amp.level(ms) : patch.amp.attackLevel(v.age * v.attack));
                    if (patch.filterDepth != 0 && (v.age & 15) == 0) setCutoff(v, patch.sweptCutoff(ms));
                    float inputL, inputR;
                    if (full) {
                        int offset = 2 * (frame - start);
                        inputL = fullStereo[offset];
                        inputR = fullStereo[offset + 1];
                        v.age++;
                    } else {
                        float mono = tick(v);
                        inputL = mono + v.side;
                        inputR = mono - v.side;
                    }
                    v.dcL += dcSlew * (inputL - v.dcL);
                    v.dcR += dcSlew * (inputR - v.dcR);
                    inputL -= v.dcL;
                    inputR -= v.dcR;
                    float filteredL, filteredR;
                    if (v.filterDamping == 0) {
                        v.filterL += v.cutoff * (inputL - v.filterL);
                        v.filterR += v.cutoff * (inputR - v.filterR);
                        filteredL = v.filterL;
                        filteredR = v.filterR;
                    } else {
                        // TPT state-variable low-pass, one integrator pair per channel.
                        float bandL = v.a1 * v.filterBandL + v.a2 * (inputL - v.filterL);
                        float bandR = v.a1 * v.filterBandR + v.a2 * (inputR - v.filterR);
                        filteredL = v.filterL + v.a2 * v.filterBandL + v.a3 * (inputL - v.filterL);
                        filteredR = v.filterR + v.a2 * v.filterBandR + v.a3 * (inputR - v.filterR);
                        v.filterBandL = 2 * bandL - v.filterBandL;
                        v.filterBandR = 2 * bandR - v.filterBandR;
                        v.filterL = 2 * filteredL - v.filterL;
                        v.filterR = 2 * filteredR - v.filterR;
                    }
                    v.left += mixSlew * (targetLeft - v.left);
                    v.right += mixSlew * (targetRight - v.right);
                    if (group != null) {
                        int offset = 2 * v.resonFrames;
                        group.input[offset] += filteredL * (v.gain / VOICE_HEADROOM);
                        group.input[offset + 1] += filteredR * (v.gain / VOICE_HEADROOM);
                    }
                    filteredL *= v.gain;
                    filteredR *= v.gain;
                    if (equalize) {
                        v.eq.stereo(filteredL, filteredR);
                        filteredL = v.eq.left;
                        filteredR = v.eq.right;
                    }
                    v.lastL = filteredL * v.left;
                    v.lastR = filteredR * v.right;
                    if (group != null) {
                        int offset = 2 * v.resonFrames++;
                        v.resonStereo[offset] = v.lastL;
                        v.resonStereo[offset + 1] = v.lastR;
                    } else {
                        addOutput(stereo, start, frame, v.lastL, v.lastR, route, v.sends, wet, v.mix.bank);
                    }
                    if (!patch.ampAdsr) v.level *= v.bodyFall;
                    if (patch.ampAdsr ? ms >= patch.amp.end()
                            || v.gain == 0 && ms >= Math.min(patch.gate, patch.attack + patch.decay)
                            : v.level < .00013f) {
                        v.patch = null;
                        v.lastL = v.lastR = v.gain = 0;
                    }
                }
            }
            for (int frame = start; frame < end && v.tailFrames > 0; frame++) {
                float fade = (float) v.tailFrames-- / fadeFrames;
                if (meters != null) meters.add(v.tailBank, frame, v.tailL * fade, v.tailR * fade);
                if (wet) effects.add(frame - start, v.tailL * fade, v.tailR * fade, v.tailSends);
                else {
                    stereo[2 * frame] += v.tailL * fade;
                    stereo[2 * frame + 1] += v.tailR * fade;
                }
                if (v.tailFrames == 0) v.tailL = v.tailR = 0;
            }
        }
        renderResonGroups(stereo, start, end, wet);
        if (synthVoices != null) synthVoices.mix(stereo, start, end, wet ? effects : null);
        if (corpusVoices != null) corpusVoices.mix(stereo, start, end, wet ? effects : null, meters);
        if (wet) effects.render(stereo, start, end - start);
        if (synthVoices != null) synthVoices.mixEnsemble(stereo, start, end);
        if (corpusVoices != null) corpusVoices.mixEnsemble(stereo, start, end, meters);
        rotary.process(stereo, start, end);
        tape.process(stereo, start, end, tapeBrake);
        for (int frame = start; frame < end; frame++) {
            currentMaster += mixSlew * (master - currentMaster);
            currentOutputTrim += mixSlew * (outputTrim - currentOutputTrim);
            int sample = 2 * frame;
            float left = stereo[sample] * currentMaster;
            float right = stereo[sample + 1] * currentMaster;
            stereo[sample] = limit(left * currentOutputTrim);
            stereo[sample + 1] = limit(right * currentOutputTrim);
            if (recording != null) {
                recording[sample] = limit(left);
                recording[sample + 1] = limit(right);
            }
        }
    }

    private void addOutput(float[] stereo, int start, int frame, float left, float right,
                           RoutPercussion.Route route, float[] sends, boolean wet, int bank) {
        if (meters != null) meters.add(bank, frame, left, right);
        if (wet) {
            route.smoothSends(sends, mixSlew);
            effects.add(frame - start, left, right, sends);
        } else {
            stereo[2 * frame] += left;
            stereo[2 * frame + 1] += right;
        }
    }

    // TRKR's linked density detector follows the sum of the resonators on this node.
    // Voices keep their own pan/send slews when their compressed samples are mixed.
    private void prepareResonGroups(int frames) {
        for (ResonGroup group : resonGroups) {
            if (group.owner == null) continue;
            group.amount = 0;
            for (Voice voice : voices) {
                if (voice.mix == group.owner) group.amount = Math.max(group.amount, voice.density());
            }
            if (group.amount == 0) group.owner = null;
        }
        for (Voice voice : voices) {
            int amount = voice.density();
            if (amount == 0 || resonGroup(voice.mix) != null) continue;
            for (ResonGroup group : resonGroups) {
                if (group.owner == null) {
                    group.owner = voice.mix;
                    group.amount = amount;
                    group.restart = true;
                    break;
                }
            }
        }
        for (Voice voice : voices) {
            if (voice.density() == 0) continue;
            ResonGroup group = resonGroup(voice.mix);
            group.amount = Math.max(group.amount, voice.density());
        }
        for (ResonGroup group : resonGroups) {
            if (group.owner != null) Arrays.fill(group.input, 0, 2 * frames, 0);
        }
    }

    private ResonGroup resonGroup(RoutPercussion.Channel channel) {
        for (ResonGroup group : resonGroups) if (group.owner == channel) return group;
        return null;
    }

    private void renderResonGroups(float[] stereo, int start, int end, boolean wet) {
        for (ResonGroup group : resonGroups) {
            if (group.owner == null) continue;
            fullDrums.density(group.slot, group.input, group.gain, end - start, group.amount, group.restart);
            group.restart = false;
        }
        for (Voice voice : voices) {
            ResonGroup group = voice.resonGroup;
            if (group == null) continue;
            for (int frame = 0; frame < voice.resonFrames; frame++) {
                float gain = group.gain[frame];
                addOutput(stereo, start, start + frame, voice.resonStereo[2 * frame] * gain,
                        voice.resonStereo[2 * frame + 1] * gain, voice.route, voice.sends, wet, voice.mix.bank);
            }
            if (voice.resonFrames > 0) {
                float gain = group.gain[voice.resonFrames - 1];
                voice.lastL *= gain;
                voice.lastR *= gain;
            }
            voice.resonGroup = null;
        }
    }

    private void setCutoff(Voice voice, float hz) {
        // Preserve the original contact-size scaling for patches without a cutoff sweep.
        hz = Math.min(.43f * rate, hz);
        if (voice.patch.filterDepth == 0) hz *= voice.cutoffScale;
        if (voice.filterDamping == 0) {
            voice.cutoff = onePole(rate, hz);
            return;
        }
        float g = (float) Math.tan(Math.PI * hz / rate);
        voice.a1 = 1f / (1f + g * (g + voice.filterDamping));
        voice.a2 = g * voice.a1;
        voice.a3 = g * voice.a2;
    }

    private static boolean hasSends(float[] sends) {
        return sends[0] + sends[1] + sends[2] + sends[3] > .0001f;
    }

    private float tick(Voice v) {
        int age = v.age++;
        v.noise ^= v.noise << 13;
        v.noise ^= v.noise >>> 17;
        v.noise ^= v.noise << 5;
        float white = (v.noise >>> 8) * (2f / 16777216f) - 1;
        if (v.patch.engine == RoutDrumPatch.Engine.NOISE) return noise(v, white);
        v.noiseLow += noiseSmoothing * (white - v.noiseLow);
        float bright = (white - v.noiseLow) * v.brightness;
        float impact = v.impact * Math.max(0f, 1f - 150f * age / rate);
        float noise = v.noiseLevel * v.noiseEnvelope;
        v.noiseEnvelope *= v.noiseFall;
        if (v.patch.engine == RoutDrumPatch.Engine.RESON) {
            float body = 0;
            for (int i = 0; i < MODES; i++) {
                if (v.modeLevel[i] < 1e-8f) continue;
                body += sine(v.modePhase[i]) * v.modeLevel[i];
                v.modePhase[i] = wrap(v.modePhase[i] + v.modeStep[i]);
                v.modeLevel[i] *= v.modeFall[i];
            }
            return .9f * body + impact * bright + noise * (bright + .52f * v.noiseLow);
        }
        float step = Math.min(.44f, v.step * (1 + v.bend * v.bendEnvelope));
        v.bendEnvelope *= v.bendFall;
        if (v.patch.engine == RoutDrumPatch.Engine.WT) {
            if ((age & 7) == 0) {
                float harmonicLimit = .21f / step;
                float detail = Math.max(0, Math.min(4, (float) (Math.log(16 / harmonicLimit) / Math.log(2))));
                v.wtLevel = Math.min(3, (int) detail);
                v.wtBlend = detail - v.wtLevel;
            }
            float tone = table(v.patch.tone(0), v.phase, v.shape + v.scan * v.fmEnvelope, v.wtLevel, v.wtBlend);
            v.phase = wrap(v.phase + step);
            v.fmEnvelope *= v.indexFall;
            return .78f * tone + impact * bright + noise * (white - .55f * v.noiseLow);
        }
        float modStep = Math.min(.44f, step * v.ratio);
        float guard = GestureEngine.clamp((.47f - step - modStep) / (.01f + modStep));
        float mod = sine(v.modPhase);
        float tone = sine(v.phase + mod * v.index * v.fmEnvelope * guard);
        v.phase = wrap(v.phase + step);
        v.modPhase = wrap(v.modPhase + modStep);
        v.fmEnvelope *= v.indexFall;
        switch (RoutPercussion.SOUNDS[v.patch.sound]) {
            case KICK: return .86f * tone * (1.23f - .23f * tone * tone) + impact * bright + noise * v.noiseLow;
            case SNARE: return .45f * tone * (.45f + .55f * v.fmEnvelope) + noise * (bright + .44f * v.noiseLow) + impact * bright;
            case CLOSED_HAT:
            case OPEN_HAT: return .25f * tone * (.66f + .34f * mod * guard) + (impact + noise) * bright;
            case TOM: return .78f * tone + .12f * mod * v.fmEnvelope * guard + impact * bright + noise * v.noiseLow;
            case METAL: return .62f * tone * (.55f + .45f * mod * guard) + (impact + noise) * bright;
            default:
                float rise = age < 3 * clapPeriod ? Math.max(0f, 1f - 1.4f * (age % clapPeriod) / clapPeriod) : 0;
                float cluster = .33f + .67f * rise * rise;
                return noise * cluster * (bright + .6f * v.noiseLow) + impact * bright + .15f * tone * v.fmEnvelope;
        }
    }

    private static float noise(Voice v, float w) {
        v.low += v.noiseCoefficient * v.band;
        float high = w - v.low - v.damping * v.band;
        v.band += v.noiseCoefficient * high;
        float bright = GestureEngine.bounded(high, -1.5f, 1.5f);
        float filtered = GestureEngine.bounded(v.band, -1.5f, 1.5f);
        float tint = v.color < 0 ? GestureEngine.bounded(v.low, -1.5f, 1.5f) : bright;
        float band = .75f * (filtered + Math.abs(v.color) * (tint - filtered));
        v.phase += v.density;
        boolean pulse = v.phase >= 1f;
        if (pulse) {
            v.phase -= 1;
            v.held = w;
            int tap = (v.bits ^ (v.bits >> 1) ^ (v.bits >> 5) ^ (v.bits >> 18)) & 1;
            v.bits = (v.bits >> 1) | (tap << 18);
        }
        float mono;
        switch (v.patch.tone(0)) {
            case 1:
                if (pulse || (v.noise & 0xffff) < v.density * 32768) v.dust = w;
                mono = v.dust * (.6f + .4f * band);
                v.dust *= .90f + .095f * (1 - v.edge);
                break;
            case 2:
                if (pulse) v.dust = .65f + .35f * Math.abs(w);
                mono = (.12f + .88f * v.dust) * (band + v.edge * .35f * bright);
                v.dust *= .94f + .059f * (1 - v.edge);
                break;
            case 3:
                mono = band * (.35f + .65f * Math.abs(v.held)) + v.edge * .3f * Math.copySign(1, w);
                break;
            case 4:
                if (pulse) v.dust = Math.copySign(1, w);
                mono = v.dust * (.55f + .45f * bright);
                v.dust *= .87f + .126f * (1 - v.edge);
                break;
            case 5:
                mono = ((v.bits & 1) != 0 ? .65f : -.65f) * (.68f + .32f * band) + v.edge * .25f * v.held;
                break;
            default:
                mono = band + v.edge * .18f * bright;
                break;
        }
        v.side = v.width * (bright - band) * Math.abs(mono);
        return mono;
    }

    private static float table(int bank, float phase, float morph, int level, float blend) {
        float position = GestureEngine.clamp(morph) * 7;
        int frame = Math.min(6, (int) position);
        float[][][] frames = TABLES[bank];
        float a = mix(read(frames[frame][level], phase), read(frames[frame][level + 1], phase), blend);
        float b = mix(read(frames[frame + 1][level], phase), read(frames[frame + 1][level + 1], phase), blend);
        return mix(a, b, position - frame);
    }

    private static float[][][][] tables() {
        float[][][][] tables = new float[8][8][5][SIZE + 1];
        for (int bank = 0; bank < 8; bank++) {
            for (int frame = 0; frame < 8; frame++) {
                double morph = frame / 7d;
                double[] amp = new double[16], offset = new double[16];
                double total = 0;
                for (int h = 1; h <= amp.length; h++) {
                    double aperture = Math.exp(-(h - 1) / (1.5 + morph * 26));
                    double amount;
                    switch (bank) {
                        case 0: amount = h == 1 ? 1 : morph * morph * aperture / (h * h); break;
                        case 1: amount = h == 1 ? 1 : aperture * (.22 + .6 * morph) / Math.pow(h, 1.2); break;
                        case 2: amount = aperture / Math.pow(h, .65 + (1 - morph) * .65); break;
                        case 3:
                            amount = (h & 1) != 0 ? aperture / Math.pow(h, .6 + 1.4 * (1 - morph)) : .12 * morph * aperture / h;
                            offset[h - 1] = h % 4 == 3 ? Math.PI : 0;
                            break;
                        case 4:
                            amount = h == 1 ? .7 : aperture * (.15 + .85 * Math.abs(Math.sin(h * 2.39996))) / Math.sqrt(h);
                            offset[h - 1] = h * .61 * morph;
                            break;
                        case 5: amount = h == 1 ? 1 : aperture * Math.abs(Math.sin(h * (1.2 + morph * 1.8))) / h; break;
                        case 6: amount = (h & 1) != 0 ? aperture / Math.pow(h, .9) : .04 * aperture / h; break;
                        default:
                            amount = h == 1 ? .8 : aperture * Math.pow(Math.abs(Math.cos(h * (1.618 + morph))), 3) / Math.sqrt(h);
                            offset[h - 1] = h * .33;
                            break;
                    }
                    amp[h - 1] = amount;
                    total += amount;
                }
                double gain = 1 / Math.max(1, total * .72);
                for (int i = 0; i < SIZE; i++) {
                    double sum = 0;
                    int level = 4, boundary = 1;
                    for (int h = 1; h <= amp.length; h++) {
                        sum += amp[h - 1] * Math.sin(TAU * h * i / SIZE + offset[h - 1]);
                        if (h == boundary) {
                            tables[bank][frame][level--][i] = (float) (sum * gain);
                            boundary *= 2;
                        }
                    }
                }
                for (float[] wave : tables[bank][frame]) wave[SIZE] = wave[0];
            }
        }
        return tables;
    }

    private static float read(float[] table, float phase) {
        float position = phase * SIZE;
        int i = Math.min(SIZE - 1, (int) position);
        return mix(table[i], table[i + 1], position - i);
    }

    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
    private static float limit(float value) { return value / (1 + Math.abs(value)); }
    private static float wrap(float phase) { return phase >= 1 ? phase - 1 : phase; }
    private static float pitch(int semitones) { return (float) Math.pow(2, semitones / 12f); }
    private static float onePole(int rate, float hz) { return (float) -Math.expm1(-TAU * hz / rate); }
    private static float fall(int rate, float ms) { return (float) Math.exp(-4605.17f / (rate * ms)); }

    private static float sine(float phase) {
        float position = (phase + 2) * SINE.length;
        int index = (int) position;
        return mix(SINE[index & (SINE.length - 1)], SINE[(index + 1) & (SINE.length - 1)], position - index);
    }

    private static final class ResonGroup {
        final int slot;
        final float[] input = new float[2 * RoutPercussionMix.BLOCK], gain = new float[RoutPercussionMix.BLOCK];
        RoutPercussion.Channel owner;
        int amount;
        boolean restart;

        ResonGroup(int slot) { this.slot = slot; }
    }

    private static final class Voice {
        final int slot;
        final float[] resonStereo;
        final RoutMixerEq.Filter eq;
        ResonGroup resonGroup;
        int resonFrames;
        RoutDrumPatch patch;
        RoutPercussion.Channel mix;
        RoutPercussion.Route route;
        final float[] sends = new float[4], tailSends = new float[4];
        final float[] modePhase = new float[MODES], modeStep = new float[MODES];
        final float[] modeLevel = new float[MODES], modeFall = new float[MODES];
        int age, noise, bits, tailFrames, wtLevel, tailBank = -1;
        float noiseLow, phase, modPhase, step, index, brightness, level, bodyFall, attack, cutoff, gain;
        float filterDamping, cutoffScale, a1, a2, a3, filterBandL, filterBandR;
        float bend, bendFall, ratio, indexFall, impact, noiseLevel, noiseFall, shape, scan, wtBlend;
        float left, right, lastL, lastR, tailL, tailR, dcL, dcR, filterL, filterR;
        float bendEnvelope, fmEnvelope, noiseEnvelope, side;
        float color, damping, density, edge, width, noiseCoefficient, band, low, held, dust;

        Voice(int slot, boolean full, RoutMixerEq.Table table) {
            this.slot = slot;
            eq = new RoutMixerEq.Filter(table);
            resonStereo = full ? new float[2 * RoutPercussionMix.BLOCK] : null;
        }

        int density() {
            return patch != null && patch.engine == RoutDrumPatch.Engine.RESON_FULL
                    ? patch.tone(FullResonPatch.DENSITY - FullResonPatch.FIRST) : 0;
        }

        float priority() { return patch != null && patch.ampAdsr ? gain : level; }
    }
}
