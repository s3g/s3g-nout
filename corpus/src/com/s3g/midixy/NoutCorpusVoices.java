package com.s3g.midixy;

import java.util.concurrent.atomic.AtomicReferenceArray;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Fixed voice pool. Fragment selection and handoffs happen at render boundaries in the audio worker. */
final class NoutCorpusVoices {
    private static final int[] MOTIF = {0, 2, 4, 1, 5, 3, 6, 2};
    private static final int[] BURST_ON = {1, 2, 3, 4, 1, 2, 3, 4, 8};
    private static final int[] BURST_OFF = {0, 1, 1, 1, 1, 2, 3, 4, 8};
    private static final int[] SCALES = {0xfff, 0xab5, 0x5ad, 0x295, 0x4a9, 0x555};
    private static final int WINDOW_STEPS = 512;
    private static final float[][] WINDOWS = windows();
    static final int PREVIEW = GestureEngine.MIDI_BANKS * GestureEngine.LANES;
    static final int SLOTS = PREVIEW + 1;
    static final class Target {
        final NoutCorpus corpus;
        final int cell, velocity, articulation;
        final float pressure;
        final NoutSamplePatch patch;
        final RoutPercussion.Route route;
        Target(NoutCorpus corpus, int cell, int velocity, int articulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route) {
            this.corpus = corpus;
            this.cell = cell;
            this.velocity = velocity;
            this.articulation = articulation;
            this.pressure = pressure;
            this.patch = patch;
            this.route = route;
        }
    }

    private static final class Reader {
        NoutCorpus corpus;
        int age, duration, attack, release, base, length, fade, fadeLength, window, wrapFade;
        double position, step, pitchScale;
        NoutSamplePatch.Engine engine;
        float level, panL, panR, fadeLevel;
        boolean spectral, wrap;
        float skew;

        void stop(int frames, float incomingGain, boolean release) {
            if (fade > 0 && (!release || fade <= frames)) return;
            fadeLevel = fade > 0 ? fadeLevel * fade / fadeLength : incomingGain;
            fade = fadeLength = frames;
        }
    }

    private static final class Head {
        final Reader[] voices = new Reader[24];
        final float[] sends = new float[4];
        final NoutSpectral spectral = new NoutSpectral();
        final int[] cutSequence = new int[64];
        final RoutMixerEq.Filter eq;
        Target current;
        int random, eventRandom, fragment = -1, prior = -1, clock, cuts, events, active;
        int appliedSeed, anchor, cut, cutCount, fadeIn, fadeInLength;
        double sourcePhase;
        float left, right, filterL, filterR, coefficient = 1;
        boolean running;
        double pitchRatio;

        Head(int index, RoutMixerEq.Table table) {
            random = (index + 1) * 8191;
            for (int i = 0; i < voices.length; i++) voices[i] = new Reader();
            eq = new RoutMixerEq.Filter(table);
        }

        int random(int bound) {
            if (appliedSeed != 0) {
                eventRandom = eventRandom * 1664525 + 1013904223;
                return (eventRandom >>> 8) % bound;
            }
            random = random * 1664525 + 1013904223;
            return (random >>> 8) % bound;
        }

        float bipolar() { return random(2001) * .001f - 1; }

        float incomingGain() { return fadeIn == 0 ? 1 : 1 - (float) fadeIn / fadeInLength; }
    }

    private final int rate;
    private final float mixSlew;
    private final AtomicReferenceArray<Target> targets;
    private final AtomicReferenceArray<RoutSynthBankFx.Settings> settings;
    private final RoutSynthBankFx[] bankEffects = new RoutSynthBankFx[GestureEngine.MIDI_BANKS];
    private final Head[] heads = new Head[SLOTS];

    NoutCorpusVoices(int rate, AtomicReferenceArray<Target> targets,
                     AtomicReferenceArray<RoutSynthBankFx.Settings> settings) {
        this.rate = rate;
        this.targets = targets;
        this.settings = settings;
        mixSlew = 1f / Math.max(1, rate * .006f);
        RoutMixerEq.Table eq = new RoutMixerEq.Table(rate);
        for (int i = 0; i < heads.length; i++) heads[i] = new Head(i, eq);
        for (int i = 0; i < bankEffects.length; i++) bankEffects[i] = new RoutSynthBankFx(rate, RoutPercussionMix.BLOCK);
    }

    boolean prepare() {
        boolean wet = false;
        for (int i = 0; i < heads.length; i++) {
            Head head = heads[i];
            Target previous = head.current, next = targets.get(i);
            if (previous != next) {
                boolean newCell = next != null && (previous == null || next.cell != previous.cell
                        || next.corpus != previous.corpus || next.articulation != previous.articulation
                        || next.patch.engine != previous.patch.engine
                        || next.patch.engine == Engine.SAMPLE && next.patch.values[PLAY] != previous.patch.values[PLAY]);
                head.current = next;
                if (newCell || next == null) {
                    if (newCell) {
                        head.clock = head.cuts = head.events = head.cutCount = head.appliedSeed = 0;
                        head.fragment = head.prior = -1;
                        head.sourcePhase = next.patch.value(SCAN_RATE) < 0 ? .999f : 0;
                    }
                    if (next != null && (previous == null || next.corpus != previous.corpus
                            || next.patch.engine != previous.patch.engine)) head.pitchRatio = next.patch.ratio;
                    changeCell(head, previous, next);
                }
                if (next != null) {
                    head.eq.prepare(next.route.eq);
                    float cutoff = next.route.cutoff;
                    head.coefficient = Float.isFinite(cutoff)
                            ? (float) -Math.expm1(-6.2831853 * Math.max(20, cutoff) / rate) : 1;
                    head.running = true;
                }
            }
            wet |= next != null && next.route.hasSends() || head.running && (head.sends[2] + head.sends[3] > .0001f);
        }
        return wet;
    }

    private void changeCell(Head head, Target previous, Target next) {
        float incoming = head.incomingGain();
        if (previous == null || head.active == 0) {
            head.fadeIn = 0;
            return;
        }
        boolean sameEngine = next != null && previous.corpus == next.corpus
                && previous.patch.engine == next.patch.engine;
        boolean crossing = sameEngine && previous.cell != next.cell;
        float manual = crossing ? next.patch.value(CELL_FADE) : 0;
        if (manual > 0) {
            int frames = Math.max(1, samples(manual));
            for (int voice = 0; voice < head.active; voice++) head.voices[voice].stop(frames, incoming, false);
            head.fadeIn = head.fadeInLength = frames;
            return;
        }
        float join = previous.patch.value(JOIN);
        if (!sameEngine || !previous.patch.engine.overlap()) {
            head.fadeIn = 0;
            int frames = Math.max(1, samples(join));
            for (int voice = 0; voice < head.active; voice++) head.voices[voice].stop(frames, incoming, !sameEngine);
        } else if (previous.patch.engine == Engine.WEAVE && previous.patch.values[LAYERS] != 0) {
            int frames = Math.max(1, samples(Math.max(65, join)));
            for (int voice = 0; voice < head.active; voice++) head.voices[voice].stop(frames, incoming, false);
        }
    }

    void mix(float[] stereo, int start, int end, RoutPercussionMix fx, RoutDrumSynth.BankPeaks meters) {
        for (int bank = 0; bank < bankEffects.length; bank++) {
            RoutSynthBankFx.Settings choice = settings.get(bank);
            bankEffects[bank].begin(choice == null ? RoutSynthBankFx.Settings.DEFAULT : choice, end - start);
        }
        for (int i = 0; i < heads.length; i++) {
            Head head = heads[i];
            if (!head.running) continue;
            Target target = head.current;
            RoutPercussion.Route route = target == null ? null : target.route;
            int bank = i == PREVIEW ? -1 : i / GestureEngine.LANES;
            RoutSynthBankFx bankFx = bank < 0 ? null : bankEffects[bank];
            boolean nativeOutput = head.spectral.render(target, end - start, rate);
            boolean launchReaders = target != null && !target.patch.engine.resynthesis();
            boolean glide = launchReaders && target.patch.glidePitch;
            double ratioStep = glide ? (target.patch.ratio - head.pitchRatio) / (end - start) : 0;
            if (target != null && !glide) head.pitchRatio = target.patch.ratio;
            for (int frame = start; frame < end; frame++) {
                head.pitchRatio += ratioStep;
                if (launchReaders && head.clock != Integer.MAX_VALUE && head.clock-- <= 0) launch(head, target);
                float incoming = head.incomingGain();
                if (head.fadeIn > 0) head.fadeIn--;
                int local = 2 * (frame - start);
                float l = nativeOutput ? head.spectral.output[local] : 0;
                float r = nativeOutput ? head.spectral.output[local + 1] : 0;
                for (int iVoice = 0; iVoice < head.active;) {
                    Reader voice = head.voices[iVoice];
                    NoutCorpus corpus = voice.corpus;
                    int offset = (int) voice.position;
                    int at = (voice.base + offset) * 2;
                    int after = offset + 1 < voice.length ? at + 2 : voice.wrap ? voice.base * 2 : at;
                    short[] pcm = voice.spectral ? corpus.spectra : corpus.pcm;
                    float fraction = (float) (voice.position - offset);
                    float envelope = Math.min(1, Math.min((float) voice.age / voice.attack,
                            (float) (voice.duration - voice.age) / voice.release));
                    float boundary = 1;
                    if (glide && voice.fade == 0 && corpus == target.corpus && voice.engine == target.patch.engine) {
                        voice.step = voice.pitchScale * head.pitchRatio;
                        if (!voice.wrap) {
                            double remaining = voice.step > 0 ? voice.length - voice.position : voice.position + 1;
                            boundary = Math.min(1, (float) (remaining / (voice.release * Math.abs(voice.step))));
                        }
                    }
                    if (voice.window == 0) envelope *= envelope;
                    else if (voice.window > 0 && voice.window != 7) {
                        float phase = (float) voice.age / voice.duration;
                        float shaped = phase < voice.skew ? .5f * phase / voice.skew
                                : .5f + .5f * (phase - voice.skew) / (1 - voice.skew);
                        envelope = WINDOWS[voice.window][Math.min(WINDOW_STEPS, (int) (shaped * WINDOW_STEPS))];
                    }
                    float crossingGain = voice.fade > 0 ? voice.fadeLevel * voice.fade / voice.fadeLength : incoming;
                    float gain = Math.min(envelope, boundary) * voice.level * crossingGain;
                    float a = pcm[at] + fraction * (pcm[after] - pcm[at]);
                    float b = pcm[at + 1] + fraction * (pcm[after + 1] - pcm[at + 1]);
                    int seam = voice.wrapFade;
                    if (seam > 0) {
                        double distance = voice.step > 0 ? voice.length - voice.position : voice.position + 1;
                        if (distance < seam) {
                            float blend = 1 - (float) distance / seam;
                            int next = voice.step > 0 ? (int) (seam - distance)
                                    : voice.length - 1 - (int) (seam - distance);
                            int across = (voice.base + next) * 2;
                            a += (pcm[across] - a) * blend;
                            b += (pcm[across + 1] - b) * blend;
                        }
                    }
                    l += gain * voice.panL * a;
                    r += gain * voice.panR * b;
                    voice.position += voice.step;
                    if (voice.wrap) {
                        if (voice.position >= voice.length) voice.position -= voice.length - seam;
                        if (voice.position < 0) voice.position += voice.length - seam;
                        if (voice.position < 0 || voice.position >= voice.length)
                            voice.position -= Math.floor(voice.position / voice.length) * voice.length;
                    }
                    if (++voice.age >= voice.duration || voice.position < 0 || voice.position >= voice.length
                            || voice.fade > 0 && --voice.fade == 0) {
                        voice.corpus = null;
                        head.voices[iVoice] = head.voices[--head.active];
                        head.voices[head.active] = voice;
                    } else iVoice++;
                }
                if (target == null && head.active == 0 && !nativeOutput) {
                    head.running = false;
                    head.filterL = head.filterR = 0;
                    break;
                }
                head.filterL += head.coefficient * (l - head.filterL);
                head.filterR += head.coefficient * (r - head.filterR);
                l = head.filterL;
                r = head.filterR;
                if (head.eq.active()) {
                    head.eq.stereo(l, r);
                    l = head.eq.left;
                    r = head.eq.right;
                }
                if (route != null) {
                    head.left += mixSlew * (route.left - head.left);
                    head.right += mixSlew * (route.right - head.right);
                    route.smoothSends(head.sends, mixSlew);
                }
                l *= head.left;
                r *= head.right;
                if (bankFx != null) {
                    int offset = 2 * (frame - start);
                    if (route != null) bankFx.feedEnsemble(offset, l, r, route.ensemble);
                    if (bankFx.driving()) {
                        bankFx.feedDrive(offset, l, r, head.sends[2], head.sends[3]);
                        continue;
                    }
                }
                if (meters != null) meters.add(bank, frame, l, r);
                if (fx != null) fx.add(frame - start, l, r, head.sends);
                else {
                    stereo[2 * frame] += l;
                    stereo[2 * frame + 1] += r;
                }
            }
        }
        for (int bank = 0; bank < bankEffects.length; bank++) {
            bankEffects[bank].mixDrive(stereo, start, end, fx, meters, bank);
        }
    }

    void mixEnsemble(float[] stereo, int start, int end, RoutDrumSynth.BankPeaks meters) {
        for (int bank = 0; bank < bankEffects.length; bank++) {
            bankEffects[bank].mixEnsemble(stereo, start, end, meters, bank);
        }
    }

    private void launch(Head head, Target target) {
        NoutSamplePatch patch = target.patch;
        NoutCorpus corpus = target.corpus;
        Engine engine = patch.engine;
        boolean grain = engine == Engine.GRAINS;
        boolean weave = engine == Engine.WEAVE;
        boolean pulsar = engine == Engine.PULSAR;
        boolean texture = engine == Engine.TEXTURE;
        boolean spectral = engine == Engine.SPECTRAL;
        boolean cutups = engine == Engine.CUTUPS;
        int play = patch.values[PLAY];
        int process = grain ? patch.values[PROCESS] : 0;
        float strength = patch.value(STRENGTH) * .01f;
        int event = head.events++;
        int seed = patch.values[SEED];
        if (seed != head.appliedSeed) {
            head.appliedSeed = seed;
            head.eventRandom = seed * 8191 + corpus.neighbor(target.cell, 0) * 65537;
        }
        int choices = neighborhood(target, patch);
        int group = patch.values[GROUP];
        int textureMode = patch.values[MODE];
        boolean chooseFragment = cutups ? head.cuts == 0 : engine != Engine.SAMPLE || play != 3;
        boolean keepAnchor = process == 1 && strength > 0 && event % Math.max(2, Math.round(16 * strength)) != 0;
        if (chooseFragment && !keepAnchor || head.fragment < 0) {
            int variation = engine == Engine.SAMPLE ? patch.values[VARIATION] : 3;
            int rank = pickRank(head, target, choices, variation, event);
            int next = process == 4 && strength > 0 && head.random(100) < strength * 100
                    ? corpus.energyOrdered(event) : corpus.neighbor(target.cell, rank);
            head.prior = head.fragment;
            head.fragment = next;
        }
        int source = corpus.start(head.fragment);
        int sourceLength = corpus.length(head.fragment);
        if (!spectral) {
            int skipFrames = Math.min(Math.max(0, sourceLength - 2),
                    Math.round((sourceLength - 1) * patch.value(POSITION) * .01f));
            source += skipFrames;
            sourceLength -= skipFrames;
            sourceLength = Math.min(sourceLength, Math.max(2, Math.round(sourceLength * patch.value(FIELD) * .01f)));
        }
        double step = head.pitchRatio * NoutCorpus.RATE / rate;
        int join = Math.max(1, samples(patch.value(JOIN)));
        int count = samples(patch.value(SIZE));
        int distance = (int) Math.round(rate / (double) patch.value(DENSITY));
        int window = engine.overlap() ? 0 : -1;
        int quality = head.voices.length;
        float pan = 0, level = 1;
        boolean backwards = engine == Engine.SAMPLE && (play == 1 || play == 3 && event % 2 == 1);
        boolean loopSource = false, skip = false;
        if (texture) {
            int part = event % group;
            int range = patch.values[RANGE];
            int semitones;
            if (textureMode == 2) semitones = Math.round(range * MOTIF[part] / 6f);
            else if (textureMode == 3) semitones = part == 0 ? 0 : (part % 2 == 1 ? range : -range) / 2;
            else semitones = head.random(2 * range + 1) - range;
            step *= Math.pow(2, quantize(semitones, patch.values[SCALE]) / 12d);
            if (patch.value(TEXTURE_RATE) != 0) distance = Math.round(rate * 100f / patch.value(TEXTURE_RATE));
            if (textureMode == 1) distance = part == group - 1 ? 2 * distance : distance * 2 / 3;
            if (textureMode == 3 && part > 0) { count = count * 2 / 5; distance = distance / 2; }
            distance = Math.max(32, Math.round(distance * (1 + head.bipolar() * patch.value(SCATTER) * .006f)));
            pan = head.bipolar() * patch.value(WIDTH) * .01f;
            loopSource = patch.values[WRAP] == 1;
            if (patch.values[TEXTURE_SOURCE] == 1) {
                int regions = Math.min(patch.values[REGIONS], Math.max(1, sourceLength / 3));
                int region = textureMode == 2 || textureMode == 3
                        ? Math.min(regions - 1, part * regions / group) : head.random(regions);
                int first = sourceLength * region / regions;
                sourceLength = sourceLength * (region + 1) / regions - first;
                source += first;
            }
        }
        if (grain || weave && patch.values[LAYERS] > 0 || pulsar && patch.value(PULSE_RATE) > 0 || cutups) {
            if (patch.value(PITCH_SPRAY) > 0) step *= Math.pow(2, head.bipolar() * patch.value(PITCH_SPRAY) / 12d);
            if (patch.value(REVERSE_CHANCE) > 0) backwards = head.random(100) < patch.value(REVERSE_CHANCE);
            if (patch.value(LEVEL_VAR) > 0) level -= head.random(101) * patch.value(LEVEL_VAR) * .0001f;
            pan = head.bipolar() * patch.value(PAN) * .01f;
        }
        if (grain) {
            window = patch.values[WINDOW];
            quality = newQuality(patch.values[QUALITY]);
            count = varyCount(head, count, patch.value(SIZE_VAR) * .009f);
            if (process == 2) count = Math.max(3, Math.round(count * (1 - strength * .85f * (event % 8) / 7)));
            if (process == 3 && strength > 0)
                distance = Math.max(3, Math.round(distance * (event % 2 == 0 ? 1 - .9f * strength : 1 + .9f * strength)));
        }
        if (weave) {
            int layers = patch.values[LAYERS];
            if (layers == 0) count *= 2;
            else {
                quality = layers;
                count = samples(patch.value(WEAVE_LENGTH));
                int room = Math.round(count * patch.value(SIZE_VAR) * .0075f);
                distance = Math.max(1, (count + room + layers - 1) / layers);
                count = varyCount(head, count, patch.value(SIZE_VAR) * .0075f);
                window = weaveWindow(patch.values[SHAPE]);
                loopSource = true;
            }
        }
        if (pulsar) {
            if (patch.value(PULSE_RATE) > 0) {
                distance = Math.max(1, Math.round(rate * 10f / patch.value(PULSE_RATE)));
                int duration = Math.max(3, Math.round(rate / patch.value(FORM)));
                double span = Math.min(sourceLength - 1, patch.value(SIZE) * .001 * NoutCorpus.RATE);
                step *= Math.max(1. / duration, span / duration);
                count = duration;
                window = pulseWindow(patch.values[PULSE_WINDOW]);
                int burst = patch.values[BURST];
                skip = event % (BURST_ON[burst] + BURST_OFF[burst]) >= BURST_ON[burst]
                        || patch.value(OMIT) > 0 && head.random(100) < patch.value(OMIT);
            } else count = Math.min(count, distance / 2);
        }
        if (spectral) {
            source = head.fragment * NoutCorpus.SPECTRAL_FRAMES;
            sourceLength = NoutCorpus.SPECTRAL_FRAMES;
            distance = Math.max(distance, count / 3);
        }
        if (cutups) {
            int order = patch.values[CUT_ORDER];
            if (order == 0) {
                int trimmed = sourceLength;
                sourceLength = Math.min(trimmed, Math.max(2, (int) (count * step)));
                source += Math.min(trimmed - sourceLength, head.cuts * sourceLength / 3);
                head.cuts = (head.cuts + 1) % 4;
            } else {
                int regions = Math.min(patch.values[REGIONS], Math.max(1, sourceLength / 3));
                int repeats = patch.values[REPEATS];
                if (event == 0 || event % repeats == 0 || regions != head.cutCount)
                    head.cut = cutIndex(head, order, regions, event / repeats);
                int first = sourceLength * head.cut / regions;
                sourceLength = sourceLength * (head.cut + 1) / regions - first;
                source += first;
                head.cuts = (event + 1) % (regions * repeats);
            }
            if (patch.value(CUT_RATE) > 0) distance = Math.round(rate * 10 / patch.value(CUT_RATE));
        }

        float jitter = patch.value(JITTER) * (pulsar ? .0045f : .009f);
        if (jitter > 0) distance = Math.max(1, Math.round(distance * (1 + head.bipolar() * jitter)));
        int full = Math.max(1, (int) Math.floor((sourceLength - 1) / step) + 1);
        int duration = spectral || loopSource ? count : engine.overlap() ? Math.min(count, full) : full;
        if (cutups) {
            if (patch.value(CUT_RATE) == 0) distance = Math.max(2, full - Math.min(full / 3, join));
            duration = Math.min(full, Math.max(3, Math.round((distance + join) * patch.value(GATE) * .01f)));
        }
        if (engine.overlap() || cutups) head.clock = distance - 1;
        else if (play >= 2) head.clock = Math.max(2, duration - Math.min(duration / 3, join)) - 1;
        else head.clock = Integer.MAX_VALUE;
        if (skip || head.active == head.voices.length || duration < 3) return;
        if (head.active >= quality) {
            int sounding = 0;
            for (int voice = 0; voice < head.active; voice++) {
                if (head.voices[voice].fade == 0) sounding++;
            }
            if (sounding >= quality) return;
        }
        if (engine == Engine.SAMPLE && play < 2 && head.fadeIn == head.fadeInLength && head.fadeIn > 0) {
            head.fadeIn = head.fadeInLength = Math.min(head.fadeIn, Math.max(1, duration / 2));
        }
        Reader chosen = head.voices[head.active++];
        chosen.age = chosen.fade = 0;
        chosen.base = source;
        chosen.length = sourceLength;
        chosen.duration = duration;
        int edge = window == 7 && weave ? samples(patch.value(EDGE)) : join;
        chosen.attack = chosen.release = window == 0 && !texture ? Math.max(1, duration / 2)
                : Math.max(1, Math.min(edge, duration / (window == 7 ? 2 : 3)));
        chosen.spectral = spectral;
        chosen.wrap = spectral || loopSource;
        chosen.wrapFade = loopSource ? Math.min(sourceLength / 4, Math.max(1, (int) (step * join))) : 0;
        chosen.panL = pan > 0 ? 1 - .75f * pan : 1;
        chosen.panR = pan < 0 ? 1 + .75f * pan : 1;
        int available = loopSource ? sourceLength - 1 : Math.max(0, sourceLength - (int) Math.ceil(duration * step));
        int origin = 0;
        if (spectral) origin = head.random(sourceLength);
        else if (texture || grain || weave || pulsar) {
            if (texture || weave && patch.values[LAYERS] == 0) origin = head.random(available + 1);
            else if (keepAnchor) origin = Math.min(available, head.anchor);
            else {
                origin = origin(head, patch, available, event, distance, sourceLength);
                head.anchor = origin;
            }
        }
        chosen.position = backwards ? sourceLength - 1 - origin : origin;
        chosen.step = backwards ? -step : step;
        chosen.pitchScale = chosen.step / head.pitchRatio;
        chosen.engine = engine;
        chosen.window = window;
        chosen.skew = patch.value(SKEW) * .01f;
        float overlap = engine.overlap() ? Math.max(1f, duration / (2f * distance)) : 1;
        chosen.level = level * (Math.max(1, target.velocity) / 127f * .68f + .22f) / (32768 * overlap);
        chosen.corpus = corpus;
    }

    private static int neighborhood(Target target, NoutSamplePatch patch) {
        float spread = patch.value(SPREAD);
        return 1 + Math.round((target.corpus.count - 1)
                * Math.min(.98f, (spread / 100) * (spread / 100) + target.pressure * spread / 230));
    }

    private static int pickRank(Head head, Target target, int choices, int variation, int event) {
        if (variation == 0 || choices == 1) return 0;
        if (variation == 1) return event % choices;
        if (variation == 4) return Math.min(choices - 1, target.velocity * choices / 128);
        if (variation == 2) return head.random(choices);
        if (head.fragment < 0) return 0;
        int start = head.random(choices);
        for (int i = 0; i < choices; i++) {
            int rank = (start + i) % choices;
            int candidate = target.corpus.neighbor(target.cell, rank);
            if (candidate != head.fragment && (choices < 3 || candidate != head.prior)) return rank;
        }
        return 0;
    }

    private int origin(Head head, NoutSamplePatch patch, int available, int event, int distance, int sourceLength) {
        int mode = patch.values[ORIGIN];
        double phase = head.sourcePhase;
        if (patch.engine == Engine.WEAVE) {
            phase += patch.value(PHASE) * .01 * (event % Math.max(1, patch.values[LAYERS])) / Math.max(1, patch.values[LAYERS]);
            phase -= Math.floor(phase);
        }
        int position;
        if (mode == 0) position = (int) (available * phase);
        else if (mode == 1) position = available / 2;
        else if (mode == 2) position = head.random(available + 1);
        else {
            int regions = patch.values[REGIONS];
            position = (int) (available * ((int) (phase * regions) + .5) / regions);
        }
        if (patch.value(SPRAY) > 0) {
            double amount = head.bipolar();
            if (patch.values[BIAS] == 0) amount = -Math.abs(amount);
            if (patch.values[BIAS] == 2) amount = Math.abs(amount);
            position += (int) (amount * available * patch.value(SPRAY) * .005);
        }
        head.sourcePhase += patch.value(SCAN_RATE) * .01 * (patch.values[ADVANCE] == 1
                ? 1d / patch.values[REGIONS] : distance * ((double) NoutCorpus.RATE / rate) / sourceLength);
        head.sourcePhase -= Math.floor(head.sourcePhase);
        return Math.min(available, Math.max(0, position));
    }

    private static int cutIndex(Head head, int order, int count, int step) {
        int position = step % count;
        int previous = head.cutCount == count ? head.cut : 0;
        boolean changed = head.cutCount != count;
        head.cutCount = count;
        switch (order) {
            case 2: return count - 1 - position;
            case 3:
                int period = 2 * Math.max(1, count - 1);
                int at = step % period;
                return Math.min(count - 1, Math.min(at, period - at));
            case 4: return head.random(count);
            case 5: return Math.max(0, Math.min(count - 1, previous + head.random(3) - 1));
            case 6:
                if (changed || position == 0) {
                    for (int i = 0; i < count; i++) head.cutSequence[i] = i;
                    for (int i = count - 1; i > 0; i--) {
                        int j = head.random(i + 1), value = head.cutSequence[i];
                        head.cutSequence[i] = head.cutSequence[j];
                        head.cutSequence[j] = value;
                    }
                }
                return head.cutSequence[position];
            default: return position;
        }
    }

    private int samples(float millis) { return Math.round(rate * millis / 1000); }

    private static int varyCount(Head head, int count, float variation) {
        return variation == 0 ? count : Math.max(3, Math.round(count * (1 + head.bipolar() * variation)));
    }

    private static int quantize(int semitones, int scale) {
        int mask = SCALES[scale];
        for (int offset = 0; offset < 6; offset++) {
            if ((mask & 1 << Math.floorMod(semitones - offset, 12)) != 0) return semitones - offset;
            if ((mask & 1 << Math.floorMod(semitones + offset, 12)) != 0) return semitones + offset;
        }
        return semitones;
    }

    private static int newQuality(int choice) { return choice == 0 ? 4 : choice == 1 ? 12 : 24; }

    private static int weaveWindow(int shape) {
        switch (shape) {
            case 0: return 6;
            case 1: return 3;
            case 2: return 4;
            default: return 7;
        }
    }

    private static int pulseWindow(int shape) {
        switch (shape) {
            case 1: return 3;
            case 2: return 6;
            case 3: return 8;
            case 4: return 9;
            case 5: return 10;
            default: return 0;
        }
    }

    private static float[][] windows() {
        float[][] result = new float[11][WINDOW_STEPS + 1];
        for (int i = 0; i <= WINDOW_STEPS; i++) {
            double phase = i / (double) WINDOW_STEPS;
            double x = Math.abs(2 * phase - 1);
            double sine = Math.sin(Math.PI * phase);
            result[1][i] = (float) (x < .5 ? 1 - 6 * x * x * (1 - x) : 2 * Math.pow(1 - x, 3));
            result[2][i] = (float) sine;
            result[3][i] = (float) (sine * sine);
            result[4][i] = (float) (1 - x);
            result[5][i] = (float) ((Math.exp(-4.5 * x * x) - Math.exp(-4.5)) / (1 - Math.exp(-4.5)));
            result[6][i] = (float) (sine * sine * sine);
            result[8][i] = (float) Math.min(1, (1 - x) * 4);
            result[9][i] = (float) (Math.min(phase * 20, 1) * (1 - phase) * (1 - phase));
            result[10][WINDOW_STEPS - i] = result[9][i];
        }
        return result;
    }
}
