package com.s3g.midixy;

import java.util.concurrent.atomic.AtomicReferenceArray;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Fixed voice pool. Fragment selection and handoffs happen at render boundaries in the audio worker. */
final class NoutCorpusVoices {
    private static final int[] BURST_ON = {1, 2, 3, 4, 1, 2, 3, 4, 8};
    private static final int[] BURST_OFF = {0, 1, 1, 1, 1, 2, 3, 4, 8};
    private static final int WINDOW_STEPS = 512;
    private static final float[][] WINDOWS = windows();
    static final int PREVIEW = GestureEngine.MIDI_BANKS * GestureEngine.LANES;
    static final int SLOTS = PREVIEW + 1;
    static final class Target {
        final NoutCorpus corpus;
        final int cell, velocity, articulation, pathArticulation;
        final float pressure;
        final NoutSamplePatch patch;
        final RoutPercussion.Route route;
        Target(NoutCorpus corpus, int cell, int velocity, int articulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route) {
            this(corpus, cell, velocity, articulation, 0, pressure, patch, route);
        }

        Target(NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route) {
            this.corpus = corpus;
            this.cell = cell;
            this.velocity = velocity;
            this.articulation = articulation;
            this.pathArticulation = pathArticulation;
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

    /** One cell's event clock, fragment sequence and currently sounding windows. */
    private static final class Stream {
        final Reader[] voices = new Reader[24];
        int random, eventRandom, fragment = -1, prior = -1, clock, events, active;
        int appliedSeed, anchor, fadeIn, fadeInLength;
        double sourcePhase, pitchRatio;
        float left, right;

        Stream(int index) {
            random = (index + 1) * 8191;
            for (int i = 0; i < voices.length; i++) voices[i] = new Reader();
        }

        void restart(Target target) {
            clock = events = appliedSeed = 0;
            fragment = prior = -1;
            sourcePhase = target.patch.value(SCAN_RATE) < 0 ? .999f : 0;
        }

        void clear() {
            while (active > 0) voices[--active].corpus = null;
            fadeIn = 0;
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

    private static final class Head {
        final float[] sends = new float[4];
        final NoutSpectral spectral = new NoutSpectral();
        final RoutMixerEq.Filter eq;
        final NoutEnvelope envelope;
        Target current, releaseSource, leadTarget, tailTarget;
        Stream lead, tail;
        int sourceArticulation, remaining, rampFrames;
        float rampStart, left, right, filterL, filterR, coefficient = 1;
        boolean running, queued;

        Head(int index, int rate, RoutMixerEq.Table table) {
            envelope = new NoutEnvelope(rate);
            eq = new RoutMixerEq.Filter(table);
            lead = new Stream(index);
            tail = new Stream(index);
        }

        float tailGain() { return rampStart * remaining / rampFrames; }

        void ramp(float from, int frames) {
            rampStart = from;
            remaining = rampFrames = Math.max(1, frames);
        }

        void finishWithin(int frames) {
            if (tailTarget != null && remaining > frames) ramp(tailGain(), frames);
        }

        void swapStreams() {
            Stream swap = lead;
            lead = tail;
            tail = swap;
        }
    }

    private final int rate;
    private final float mixSlew;
    private final SlabVoiceLevels plateLevels;
    private final AtomicReferenceArray<Target> targets;
    private final AtomicReferenceArray<RoutSynthBankFx.Settings> settings;
    private final RoutSynthBankFx[] bankEffects = new RoutSynthBankFx[GestureEngine.MIDI_BANKS];
    private final Head[] heads = new Head[SLOTS];

    NoutCorpusVoices(int rate, AtomicReferenceArray<Target> targets,
                     AtomicReferenceArray<RoutSynthBankFx.Settings> settings) {
        this(rate, targets, settings, null);
    }

    NoutCorpusVoices(int rate, AtomicReferenceArray<Target> targets,
                     AtomicReferenceArray<RoutSynthBankFx.Settings> settings, SlabVoiceLevels plateLevels) {
        this.plateLevels = plateLevels;
        this.rate = rate;
        this.targets = targets;
        this.settings = settings;
        mixSlew = 1f / Math.max(1, rate * .006f);
        RoutMixerEq.Table eq = new RoutMixerEq.Table(rate);
        for (int i = 0; i < heads.length; i++) heads[i] = new Head(i, rate, eq);
        for (int i = 0; i < bankEffects.length; i++) bankEffects[i] = new RoutSynthBankFx(rate, RoutPercussionMix.BLOCK);
    }

    boolean prepare() {
        boolean wet = false;
        for (int i = 0; i < heads.length; i++) {
            Head head = heads[i];
            Target previous = head.current, next = targets.get(i);
            boolean resumeQueued = head.queued && head.tailTarget == null;
            if (previous != next || resumeQueued) {
                boolean newGate = next != null && (previous == null || next.corpus != previous.corpus
                        || next.articulation != previous.articulation
                        || next.pathArticulation != previous.pathArticulation && NoutEnvelope.shapesPath(next.patch));
                boolean newCell = next != null && (resumeQueued || newGate || next.cell != previous.cell
                        || next.patch.engine != previous.patch.engine
                        || next.patch.engine == Engine.SAMPLE && next.patch.values[PLAY] != previous.patch.values[PLAY]);
                head.current = next;
                if (next == null) {
                    head.envelope.release();
                    head.releaseSource = head.envelope.releasingSource() ? head.leadTarget : null;
                    head.queued = false;
                } else {
                    head.releaseSource = null;
                    head.envelope.prepare(next.patch);
                    if (newGate) {
                        head.sourceArticulation++;
                        head.envelope.start(!head.running);
                    }
                }
                if (head.releaseSource == null && (newCell || next == null)) {
                    Target sounding = head.leadTarget;
                    if (previous != null && streamsCross(sounding, next)) {
                        crossStreams(head, next);
                    } else if (head.queued && next != null && sounding != null && !newGate
                            && next.cell == sounding.cell && next.corpus == sounding.corpus
                            && next.patch.engine == sounding.patch.engine) {
                        head.leadTarget = next;
                        head.queued = false;
                    } else {
                        head.queued = false;
                        head.finishWithin(samples(6));
                        if (newCell) head.lead.restart(next);
                        if (next != null && (previous == null || next.corpus != previous.corpus
                                || next.patch.engine != previous.patch.engine)) head.lead.pitchRatio = next.patch.ratio;
                        changeCell(head.lead, sounding, next);
                        head.leadTarget = next;
                    }
                } else if (next != null && !head.queued) {
                    head.leadTarget = next;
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

    private static boolean streamsCross(Target from, Target to) {
        if (from == null || to == null || from.corpus != to.corpus || from.cell == to.cell
                || from.patch.engine != to.patch.engine || to.patch.value(CELL_FADE) <= 0) return false;
        Engine engine = to.patch.engine;
        return engine.overlap() || engine == Engine.SAMPLE && to.patch.values[PLAY] >= 2
                && from.patch.values[PLAY] == to.patch.values[PLAY];
    }

    private void crossStreams(Head head, Target next) {
        int frames = Math.max(1, samples(next.patch.value(CELL_FADE)));
        if (head.tailTarget != null && (head.tailTarget.cell != next.cell
                || head.tailTarget.corpus != next.corpus || head.tailTarget.patch.engine != next.patch.engine)) {
            // Three cells in quick succession: finish the current handoff smoothly, then serve the latest.
            head.queued = true;
            head.finishWithin(samples(6));
            return;
        }
        boolean reversing = head.tailTarget != null;
        float outgoingGain = reversing ? 1 - head.tailGain() : 1;
        head.swapStreams();
        head.tailTarget = head.leadTarget;
        head.leadTarget = next;
        if (!reversing) {
            head.lead.restart(next);
            head.lead.pitchRatio = next.patch.ratio;
        }
        head.ramp(outgoingGain, Math.round(outgoingGain * frames));
        head.queued = false;
    }

    private void changeCell(Stream head, Target previous, Target next) {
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
        if (plateLevels != null) plateLevels.beginBlock();
        float decay = plateLevels == null ? 0 : (float)Math.exp(-(end - start) / (rate * .080));
        for (int i = 0; i < heads.length; i++) {
            Head head = heads[i];
            boolean measure = plateLevels != null && i != PREVIEW;
            if (!head.running) {
                if (measure) plateLevels.publish(i, -1, 0, decay);
                continue;
            }
            float peak = 0;
            Target live = head.current;
            Target target = head.leadTarget;
            RoutPercussion.Route route = live == null ? null : live.route;
            int bank = i == PREVIEW ? -1 : i / GestureEngine.LANES;
            RoutSynthBankFx bankFx = bank < 0 ? null : bankEffects[bank];
            boolean nativeOutput = head.spectral.render(target, end - start, rate, head.sourceArticulation);
            boolean launchReaders = target != null && !target.patch.engine.resynthesis();
            boolean glide = launchReaders && target.patch.glidePitch;
            double ratioStep = glide ? (target.patch.ratio - head.lead.pitchRatio) / (end - start) : 0;
            if (target != null && !glide) head.lead.pitchRatio = target.patch.ratio;
            for (int frame = start; frame < end; frame++) {
                head.lead.pitchRatio += ratioStep;
                renderStream(head.lead, target, launchReaders && (live != null || head.releaseSource != null),
                        glide, head.lead.voices.length - head.tail.active);
                float l = head.lead.left, r = head.lead.right;
                if (head.tailTarget != null) {
                    int tailLimit = Math.min(head.tail.voices.length / 2, head.tail.voices.length - head.lead.active);
                    renderStream(head.tail, head.tailTarget, live != null || head.releaseSource != null, false, tailLimit);
                    float blend = head.tailGain();
                    l += (head.tail.left - l) * blend;
                    r += (head.tail.right - r) * blend;
                    if (--head.remaining == 0) {
                        head.tail.clear();
                        head.tailTarget = null;
                    }
                }
                if (nativeOutput) {
                    int local = 2 * (frame - start);
                    l += head.spectral.output[local];
                    r += head.spectral.output[local + 1];
                }
                if (head.current == null && head.releaseSource == null && head.lead.active == 0 && head.tailTarget == null && !nativeOutput) {
                    head.running = false;
                    head.filterL = head.filterR = 0;
                    break;
                }
                head.envelope.apply(l, r);
                if (head.releaseSource != null && !head.envelope.releasingSource()) {
                    changeCell(head.lead, head.releaseSource, null);
                    head.finishWithin(samples(6));
                    head.leadTarget = null;
                    head.releaseSource = null;
                }
                head.filterL += head.coefficient * (head.envelope.left - head.filterL);
                head.filterR += head.coefficient * (head.envelope.right - head.filterR);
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
                if (measure) peak = Math.max(peak, Math.max(Math.abs(l), Math.abs(r)));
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
            if (measure) plateLevels.publish(i, target == null ? -1 : target.cell, peak, decay);
        }
        for (int bank = 0; bank < bankEffects.length; bank++) {
            bankEffects[bank].mixDrive(stereo, start, end, fx, meters, bank);
        }
    }

    private void renderStream(Stream head, Target target, boolean schedule, boolean glide, int limit) {
        if (schedule && head.clock != Integer.MAX_VALUE && head.clock-- <= 0) launch(head, target, limit);
        float incoming = head.incomingGain();
        if (head.fadeIn > 0) head.fadeIn--;
        float l = 0;
        float r = 0;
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
        head.left = l;
        head.right = r;
    }

    void mixEnsemble(float[] stereo, int start, int end, RoutDrumSynth.BankPeaks meters) {
        for (int bank = 0; bank < bankEffects.length; bank++) {
            bankEffects[bank].mixEnsemble(stereo, start, end, meters, bank);
        }
    }

    private void launch(Stream head, Target target, int limit) {
        NoutSamplePatch patch = target.patch;
        NoutCorpus corpus = target.corpus;
        Engine engine = patch.engine;
        boolean grain = engine == Engine.GRAINS;
        boolean weave = engine == Engine.WEAVE;
        boolean pulsar = engine == Engine.PULSAR;
        boolean spectral = engine == Engine.SPECTRAL;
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
        boolean chooseFragment = engine != Engine.SAMPLE || play != 3;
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
        if (grain || weave && patch.values[LAYERS] > 0 || pulsar && patch.value(PULSE_RATE) > 0) {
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
        float jitter = patch.value(JITTER) * (pulsar ? .0045f : .009f);
        if (jitter > 0) distance = Math.max(1, Math.round(distance * (1 + head.bipolar() * jitter)));
        int full = Math.max(1, (int) Math.floor((sourceLength - 1) / step) + 1);
        int duration = spectral || loopSource ? count : engine.overlap() ? Math.min(count, full) : full;
        if (engine.overlap()) head.clock = distance - 1;
        else if (play >= 2) head.clock = Math.max(2, duration - Math.min(duration / 3, join)) - 1;
        else head.clock = Integer.MAX_VALUE;
        if (skip || head.active >= limit || duration < 3) return;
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
        chosen.attack = chosen.release = window == 0 ? Math.max(1, duration / 2)
                : Math.max(1, Math.min(edge, duration / (window == 7 ? 2 : 3)));
        chosen.spectral = spectral;
        chosen.wrap = spectral || loopSource;
        chosen.wrapFade = loopSource ? Math.min(sourceLength / 4, Math.max(1, (int) (step * join))) : 0;
        chosen.panL = pan > 0 ? 1 - .75f * pan : 1;
        chosen.panR = pan < 0 ? 1 + .75f * pan : 1;
        int available = loopSource ? sourceLength - 1 : Math.max(0, sourceLength - (int) Math.ceil(duration * step));
        int origin = 0;
        if (spectral) origin = head.random(sourceLength);
        else if (grain || weave || pulsar) {
            if (weave && patch.values[LAYERS] == 0) origin = head.random(available + 1);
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

    private static int pickRank(Stream head, Target target, int choices, int variation, int event) {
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

    private int origin(Stream head, NoutSamplePatch patch, int available, int event, int distance, int sourceLength) {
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


    private int samples(float millis) { return Math.round(rate * millis / 1000); }

    private static int varyCount(Stream head, int count, float variation) {
        return variation == 0 ? count : Math.max(3, Math.round(count * (1 + head.bipolar() * variation)));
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
