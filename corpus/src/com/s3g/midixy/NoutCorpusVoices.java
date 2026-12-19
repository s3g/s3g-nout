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
        final int cell, velocity, articulation, pathArticulation, partnerCell, partnerFragment;
        final float pressure, edgeDepth, gesture;
        final int crossing;
        final Target edge;
        final NoutSamplePatch patch;
        final RoutPercussion.Route route;
        Target(NoutCorpus corpus, int cell, int velocity, int articulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route) {
            this(corpus, cell, velocity, articulation, 0, pressure, patch, route);
        }

        Target(NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route) {
            this(corpus, cell, velocity, articulation, pathArticulation, pressure, patch, route, -1);
        }

        Target(NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route, int adjacent) {
            this(corpus, cell, velocity, articulation, pathArticulation, pressure, patch, route, adjacent, 0, -1);
        }

        Target(NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route, int adjacent, int crossing, int edgePartner) {
            this(corpus, cell, velocity, articulation, pathArticulation, pressure, patch, route, adjacent, crossing,
                    edgePartner, 2 * RoutSynthGeometry.crossingShare(crossing));
        }

        Target(NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route, int adjacent, int crossing, int edgePartner, float edgeDepth) {
            this(corpus,cell,velocity,articulation,pathArticulation,pressure,patch,route,adjacent,crossing,edgePartner,edgeDepth,patch.engine.points() ? -1f : .5f);
        }
        Target(NoutCorpus corpus, int cell, int velocity, int articulation, int pathArticulation, float pressure,
               NoutSamplePatch patch, RoutPercussion.Route route, int adjacent, int crossing, int edgePartner, float edgeDepth, float gesture) {
            this.gesture = gesture;
            this.edgeDepth = edgeDepth;
            this.crossing = crossing;
            this.edge = crossing == 0 ? null : new Target(corpus, RoutSynthGeometry.crossingCell(crossing), velocity, articulation,
                    pathArticulation, pressure, patch, route, edgePartner, 0, -1, edgeDepth, gesture);
            int partner = patch.partnerChoice() < 0 ? adjacent : patch.partnerChoice() - 1;
            partnerFragment = corpus.populated(partner) ? corpus.neighbor(partner, 0)
                    : corpus.neighbor(cell, Math.min(1, corpus.count - 1));
            partnerCell = corpus.populated(partner) ? partner : corpus.anchorCell(partnerFragment);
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
        boolean wrap, carried;
        float skew, timeDepth, ampDepth;
        boolean mutating;
        int mutationSeam;
        final SlabMutation.Shape mutationShape = new SlabMutation.Shape();
        int knot, knotLength, deformSeed, walkLaw;
        float memory, pull, timeWalk, ampWalk, timeVelocity, ampVelocity;
        float deviation() {
            float d = bipolar();
            if (walkLaw == 1) return .5f * (d + bipolar());
            return walkLaw == 2 ? Math.max(-1, Math.min(1, 2*d*d*d)) : d;
        }

        void nextKnot() {
            float timeNoise = deviation(), ampNoise = deviation();
            timeVelocity = walkVelocity(timeVelocity, timeWalk, timeNoise);
            ampVelocity = walkVelocity(ampVelocity, ampWalk, ampNoise);
            timeWalk = walkPosition(timeWalk, timeVelocity, timeNoise);
            ampWalk = walkPosition(ampWalk, ampVelocity, ampNoise);
            rateDelta = (1 + timeWalk * timeDepth - deformRate) / knotLength;
            ampDelta = (1 + ampWalk * ampDepth - deformAmp) / knotLength;
        }

        private float walkVelocity(float velocity, float at, float noise) {
            return Math.max(-.5f, Math.min(.5f, (.1f + .88f * memory) * velocity + .22f * noise - .3f * pull * at));
        }

        private float walkPosition(float at, float velocity, float noise) {
            float next = at + velocity;
            if (next > 1) next = 2 - next;
            if (next < -1) next = -2 - next;
            float fresh = noise * (1 - .8f * pull);
            return fresh + (next - fresh) * memory;
        }
        double deformRate, rateDelta, deformAmp, ampDelta;
        float bipolar() {
            deformSeed = deformSeed * 1664525 + 1013904223;
            return (deformSeed >>> 8) / 8388608f - 1;
        }
        // The crossing indices belong to the immutable map of this reader's own fragment.
        int compoundCount, compoundFirst, compoundSpan, compoundNext;
        float compoundMix;
        int fragmentId;
        final SlabSampleReader pcmReader = new SlabSampleReader();

        void read(double pos) {
            if (mutating) {
                mutationShape.read(pcmReader,corpus.pcm,base,length,mutationSeam,pos,step);
                return;
            }
            double increment = engine == Engine.STOCHASTIC ? step * deformRate : step;
            if (engine != Engine.WAVESETS || compoundCount == 0) {
                pcmReader.read(corpus.pcm, base, length, pos, increment, wrap);
                return;
            }
            int[] marks = corpus.periods[fragmentId].crossings;
            double phase = pos / length;
            float left = 0, right = 0;
            for (int i = 0; i < compoundCount; i++) {
                int cycle = compoundFirst;
                float gain;
                if (compoundNext >= 0) {
                    if (i == 1) cycle = compoundNext;
                    gain = i == 0 ? 1 - compoundMix : compoundMix;
                } else {
                    if (compoundCount > 1) cycle += i * (compoundSpan - 1) / (compoundCount - 1);
                    gain = 1f / compoundCount;
                }
                int size = marks[cycle+1] - marks[cycle];
                pcmReader.read(corpus.pcm, marks[cycle], size, Math.min(Math.nextDown((double)size), phase * size),
                        increment * size / length, true);
                left += gain * pcmReader.left;
                right += gain * pcmReader.right;
            }
            pcmReader.left = left;
            pcmReader.right = right;
        }

        void carryWindow(Reader from, Target to, int fragment) {
            corpus = to.corpus;
            base = fieldStart(corpus, fragment, to.patch);
            length = fieldLength(corpus, fragment, to.patch, base);
            position = Math.min(length-1, from.position/from.length*length);
            step = from.step;
            pitchScale = from.pitchScale;
            engine = from.engine;
            carried = true;
            mutating = false;
            compoundCount = 0;
            wrap = from.wrap;
            wrapFade = Math.min(length/4, from.wrapFade);
            window = from.window;
            skew = from.skew;
            age = from.age;
            duration = from.duration;
            attack = from.attack;
            release = from.release;
            level = from.level;
            panL = from.panL;
            panR = from.panR;
            fade = fadeLength = 0;
        }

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
        int appliedSeed, anchor, fadeIn, fadeInLength, waveIndex, repeatsLeft;
        int cycleInGroup, groupPass, lastWaveCount, lastWaveProcess;
        final int[] cycleOrder = new int[32];
        final SlabMutation mutation = new SlabMutation();
        Reader mutationLead;
        double waveFraction, motorPhase, formPeriod, subPhase;
        boolean spliceEntry;
        double sourcePhase, pitchRatio;
        float left, right;

        Stream(int index) {
            random = (index + 1) * 8191;
            for (int i = 0; i < voices.length; i++) voices[i] = new Reader();
        }

        float pairPhase, motorGain = 1;

        void restart(Target target) {
            pairPhase = 0;
            mutationLead = null;
            clock = events = appliedSeed = 0;
            fragment = prior = -1;
            waveIndex = -1; lastWaveCount = 0; repeatsLeft = cycleInGroup = groupPass = 0;
            waveFraction = motorPhase = formPeriod = subPhase = 0;
            motorGain = 1;
            spliceEntry = false;
            sourcePhase = target.patch.value(SCAN_RATE) < 0 ? .999f : 0;
        }

        void continueFrom(Stream other, Target old, Target next) {
            clear();
            clock = other.clock;
            events = other.events;
            sourcePhase = other.sourcePhase;
            pairPhase = other.pairPhase;
            motorPhase = other.motorPhase;
            motorGain = other.motorGain;
            random = other.random;
            eventRandom = other.eventRandom;
            appliedSeed = other.appliedSeed;
            pitchRatio = other.pitchRatio;
            fragment = prior = -1;
            anchor = 0;
            int anchorFragment = next.corpus.neighbor(next.cell,0);
            for (int i=0; i<other.active && active<voices.length-other.active; ++i) {
                Reader from = other.voices[i];
                if (from.fade>0 || from.engine!=next.patch.engine) continue;
                int f = next.patch.pairedGrains() && from.fragmentId == old.partnerFragment
                        ? next.partnerFragment : anchorFragment;
                Reader into=voices[active++];
                into.carryWindow(from,next,f);
                into.fragmentId=f;
            }
        }

        void clear() {
            while (active > 0) voices[--active].corpus = null;
            mutationLead = null;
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
        final float[] spectralMix = new float[2 * RoutPercussionMix.BLOCK];
        int spectralFrames;
        final NoutSpectral spectral;
        final RoutMixerEq.Filter eq;
        final NoutEnvelope envelope;
        Target current, releaseSource, leadTarget, tailTarget;
        int spliceCell=-1, spliceRemaining;
        Stream lead, tail;
        int sourceArticulation, remaining, rampFrames;
        float rampStart, left, right, filterL, filterR, coefficient = 1;
        float gain = 1, goal = 1;
        boolean running, queued;

        Head(int index, int rate, RoutMixerEq.Table table) {
            spectral = new NoutSpectral(index);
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
    private final SlabMutation.Listener listener = new SlabMutation.Listener();
    private boolean listening;
    private final SlabVoiceLevels plateLevels;
    private final SlabSpectralPeaks spectralPeaks;
    private final int[] spectralHeads = new int[SLOTS + PREVIEW];
    private final AtomicReferenceArray<SlabScreen.Contact> screenContacts;
    private final SlabScreen.Gate[] screenGates = new SlabScreen.Gate[PREVIEW];
    private final SlabSieveFilter[] response = new SlabSieveFilter[PREVIEW];
    private final float[][] pathInput = new float[PREVIEW][];
    private final boolean[] processingScreen = new boolean[PREVIEW];
    private final float[][] screenGain = new float[PREVIEW][];
    private final AtomicReferenceArray<Target> targets;
    private final AtomicReferenceArray<RoutSynthBankFx.Settings> settings;
    private final RoutSynthBankFx[] bankEffects = new RoutSynthBankFx[GestureEngine.MIDI_BANKS];
    private final Head[] heads = new Head[SLOTS + PREVIEW];

    NoutCorpusVoices(int rate, AtomicReferenceArray<Target> targets,
                     AtomicReferenceArray<RoutSynthBankFx.Settings> settings) {
        this(rate, targets, settings, null);
    }

    NoutCorpusVoices(int rate, AtomicReferenceArray<Target> targets,
                     AtomicReferenceArray<RoutSynthBankFx.Settings> settings, SlabVoiceLevels plateLevels) {
        this(rate, targets, settings, plateLevels, null);
    }

    NoutCorpusVoices(int rate, AtomicReferenceArray<Target> targets,
                     AtomicReferenceArray<RoutSynthBankFx.Settings> settings, SlabVoiceLevels plateLevels,
                     AtomicReferenceArray<SlabScreen.Contact> screenContacts) {
        this.screenContacts = screenContacts;
        if (screenContacts != null) {
            for (int i = 0; i < PREVIEW; i++) {
                screenGates[i] = new SlabScreen.Gate(rate);
                response[i] = new SlabSieveFilter(rate);
                pathInput[i] = new float[2*RoutPercussionMix.BLOCK];
            }
        }
        this.plateLevels = plateLevels;
        spectralPeaks = new SlabSpectralPeaks(rate);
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
        for (int slot = 0; slot < SLOTS; slot++) {
            Target next = targets.get(slot);
            Head main = heads[slot];
            if (slot == PREVIEW) {
                wet |= prepareHead(main, next, null);
                continue;
            }
            Head side = heads[SLOTS + slot];
            // A single analyser trajectory lets outgoing peaks decay into the next cell.
            boolean oneStream = landmarkSplice(next) || next != null && next.patch.engine.points();
            Target edge = next == null || oneStream ? null : next.edge;
            if (edge == null && !side.running && side.current == null && main.goal == 1) {
                wet |= prepareHead(main, next, null);
                continue;
            }
            // Keep the same running reader on its cell when crossing back and forth.
            if (sameCell(side.current, next) || (sameCell(main.current, edge) && !sameCell(main.current, next))) {
                heads[slot] = side;
                heads[SLOTS + slot] = main;
                main = heads[slot];
                side = heads[SLOTS + slot];
            }
            if (next != null) {
                float share = edge == null ? 0 : RoutSynthGeometry.crossingShare(next.crossing);
                if (!main.running) main.gain = 1 - share;
                if (!side.running) side.gain = 0;
                main.goal = 1 - share;
                side.goal = share;
            }
            boolean continued = sameCell(side.current, edge) && side.current.articulation == next.articulation
                    && side.current.pathArticulation == next.pathArticulation;
            wet |= prepareHead(main, next, continued ? side : null);
            wet |= prepareHead(side, edge, edge == null ? null : main);
        }
        return wet;
    }

    private static boolean landmarkSplice(Target t) {
        return t != null && (t.patch.engine == Engine.GRAINS || t.patch.engine == Engine.WEAVE)
                && t.patch.values[SPLICE] != 0;
    }

    private static boolean sameCell(Target a, Target b) {
        return a != null && b != null && a.cell == b.cell && a.corpus == b.corpus && a.patch.engine == b.patch.engine;
    }

    private boolean prepareHead(Head head, Target next, Head follow) {
        Target playing=head.current;
        if (landmarkSplice(next) && playing != null && playing.patch.engine == next.patch.engine
                && playing.corpus == next.corpus && playing.cell != next.cell && playing.articulation == next.articulation) {
            if (next.cell != head.spliceCell) {
                head.spliceCell=next.cell;
                head.spliceRemaining=spliceWait(head.lead,next);
            }
            if (head.spliceRemaining>0) next=playing;
        } else { head.spliceCell=-1; head.spliceRemaining=0; }
        if (next == null && head.running && head.goal == 0 && head.gain == 0) {
            // A departed edge is already inaudible. Retire it even if the patch has a long release.
            head.lead.clear();
            head.tail.clear();
            head.spectral.silence();
            head.current = head.leadTarget = head.tailTarget = head.releaseSource = null;
            head.running = head.queued = false;
            head.filterL = head.filterR = 0;
            return false;
        }
        Target previous = head.current;
        boolean resumeQueued = head.queued && head.tailTarget == null;
        if (previous != next || resumeQueued) {
            boolean newGate = next != null && (previous == null || next.corpus != previous.corpus
                    || next.articulation != previous.articulation
                    || next.pathArticulation != previous.pathArticulation && NoutEnvelope.shapesPath(next.patch));
            boolean newCell = next != null && (resumeQueued || newGate || next.cell != previous.cell
                    || next.patch.engine != previous.patch.engine
                    || next.patch.engine == Engine.STOCHASTIC && (next.patch.mutates() != previous.patch.mutates()
                    || next.patch.values[SEED] != previous.patch.values[SEED]
                    || !next.patch.mutates() && (next.patch.values[POSITION] != previous.patch.values[POSITION]
                    || next.patch.values[FIELD] != previous.patch.values[FIELD]))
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
                    if (follow != null) head.envelope.followGate(follow.envelope);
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
                    boolean followClock = newCell && follow != null && continues(follow.leadTarget,next);
                    if (followClock) head.lead.continueFrom(follow.lead,follow.leadTarget,next);
                    else if (newCell) head.lead.restart(next);
                    if (next != null && (previous == null || next.corpus != previous.corpus
                            || next.patch.engine != previous.patch.engine)) head.lead.pitchRatio = next.patch.ratio;
                    if (!followClock) changeCell(head.lead, sounding, next);
                    head.leadTarget = next;
                }
            } else if (next != null && !head.queued) {
                head.leadTarget = next;
            }
            if (next != null && newCell && previous != null && next.cell != previous.cell && head.leadTarget == next)
                head.lead.spliceEntry = next.patch.values[SPLICE] != 0;
            if (next != null) {
                head.eq.prepare(next.route.eq);
                float cutoff = next.route.cutoff;
                head.coefficient = Float.isFinite(cutoff)
                        ? (float) -Math.expm1(-6.2831853 * Math.max(20, cutoff) / rate) : 1;
                head.running = true;
            }
        }
        return next != null && next.route.hasSends() || head.running && (head.sends[2] + head.sends[3] > .0001f);
    }

    private int spliceWait(Stream stream, Target next) {
        if (stream.active == 0)
            return 0;
        Reader reader = stream.voices[stream.active - 1];
        if (reader.corpus != next.corpus || reader.step == 0)
            return 0;
        int f = reader.fragmentId,
            base = (f * 2 + (next.patch.values[SPLICE] == 2 ? 1 : 0)) * NoutCorpus.MARKERS;
        double closest = Double.POSITIVE_INFINITY;
        for (int i = 0; i < NoutCorpus.MARKERS; i++) {
            int local = next.corpus.landmarks[base + i];
            if (local < 0)
                break;
            int mark = next.corpus.start(f) + local - reader.base;
            if (mark < 0 || mark >= reader.length)
                continue;
            double until = (mark - reader.position) / reader.step;
            if (until > 0 && until < reader.duration - reader.age)
                closest = Math.min(closest, until);
        }
        // With no usable landmark ahead the next cell is immediately available.
        return Double.isFinite(closest) ? Math.min(samples(next.patch.value(SPLICE_WAIT)), (int) closest) : 0;
    }

    private static boolean continues(Target from, Target to) {
        return from != null && to != null && from.corpus == to.corpus && from.patch.engine == to.patch.engine
                && to.patch.continueClock() && from.articulation == to.articulation
                && from.pathArticulation == to.pathArticulation && from.cell != to.cell;
    }

    private static boolean streamsCross(Target from, Target to) {
        if (from == null || to == null || from.corpus != to.corpus || from.cell == to.cell
                || from.patch.engine != to.patch.engine || (to.patch.value(CELL_FADE) <= 0 && !continues(from,to) && !landmarkSplice(to))) return false;
        Engine engine = to.patch.engine;
        return engine.overlap() || engine == Engine.SAMPLE && to.patch.values[PLAY] >= 2
                && from.patch.values[PLAY] == to.patch.values[PLAY];
    }

    private void crossStreams(Head head, Target next) {
        float fadeMs = next.patch.value(CELL_FADE);
        int frames = Math.max(1, samples(fadeMs > 0 ? fadeMs : next.patch.value(JOIN)));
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
            if (continues(head.tailTarget,next)) head.lead.continueFrom(head.tail,head.tailTarget,next);
            else head.lead.restart(next);
            head.lead.spliceEntry=landmarkSplice(next);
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
        if (!sameEngine || !previous.patch.engine.overlap() || previous.patch.engine.timePlate()) {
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
        boolean observe = false;
        for (Head h : heads) {
            if (h.running && (listens(h.leadTarget) || listens(h.tailTarget))) {
                observe = true;
                break;
            }
        }
        if (!observe && listening) listener.clear();
        listening = observe;
        int spectralCount = 0;
        float decay = plateLevels == null ? 0 : (float)Math.exp(-(end - start) / (rate * .080));
        for (int i = 0; i < heads.length; i++) {
            Head head = heads[i];
            if (screenContacts != null && i < PREVIEW) {
                if (head.running || heads[SLOTS + i].running) {
                    SlabScreen.Contact contact=screenContacts.get(i);
                    screenGain[i] = screenGates[i].render(contact, end - start);
                    processingScreen[i] = response[i].prepare(contact);
                    if (processingScreen[i]) java.util.Arrays.fill(pathInput[i],0,2*(end-start),0);
                } else {
                    if (processingScreen[i]) response[i].clear();
                    processingScreen[i]=false;
                    screenGates[i].idle();
                    screenGain[i] = null;
                }
            }
            boolean measure = plateLevels != null && i < PREVIEW;
            if (!head.running) {
                if (measure) plateLevels.publish(i, -1, 0, decay);
                continue;
            }
            float[] mask = i == PREVIEW ? null : screenGain[i % SLOTS];
            float[] filteredPath = i != PREVIEW && processingScreen[i % SLOTS] ? pathInput[i % SLOTS] : null;
            head.spliceRemaining=Math.max(0,head.spliceRemaining-(end-start));
            float peak = 0;
            Target live = head.current;
            Target target = head.leadTarget;
            RoutPercussion.Route route = live == null ? null : live.route;
            int bank = i == PREVIEW ? -1 : (i % SLOTS) / GestureEngine.LANES;
            RoutSynthBankFx bankFx = bank < 0 ? null : bankEffects[bank];
            boolean nativeOutput = head.spectral.render(target, end - start, rate, head.sourceArticulation);
            boolean spectral = nativeOutput || target != null && target.patch.engine.points()
                    || head.tailTarget != null && head.tailTarget.patch.engine.points();
            if (spectral) {
                if (spectralCount == 0) spectralPeaks.begin(end - start);
                spectralHeads[spectralCount++] = i;
                head.spectralFrames = 0;
            }
            boolean launchReaders = target != null && !target.patch.engine.points();
            boolean glide = launchReaders && target.patch.glidePitch;
            double ratioStep = glide ? (target.patch.ratio - head.lead.pitchRatio) / (end - start) : 0;
            if (target != null && !glide) head.lead.pitchRatio = target.patch.ratio;
            int path = i % SLOTS;
            float prominence = observe ? listener.share(path) : 0;
            double seconds = (end-start)/(double)rate;
            updateDeformation(head.lead,target,seconds,prominence);
            if (head.tailTarget!=null) updateDeformation(head.tail,head.tailTarget,seconds,prominence);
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
                }
                if (head.gain != head.goal) {
                    float delta = head.goal - head.gain;
                    head.gain += Math.max(-mixSlew, Math.min(mixSlew, delta));
                }
                l *= head.left * head.gain;
                r *= head.right * head.gain;
                if (measure) peak = Math.max(peak, Math.max(Math.abs(l), Math.abs(r)));
                if (spectral) {
                    int pos = frame - start;
                    head.spectralMix[2 * pos] = l;
                    head.spectralMix[2 * pos + 1] = r;
                    head.spectralFrames++;
                    float transmission = mask == null || filteredPath != null ? 1 : mask[pos];
                    spectralPeaks.observe(pos, l * transmission, r * transmission);
                } else {
                    routeFrame(head, route, path, bank, bankFx, mask, filteredPath, stereo, start, frame, l, r, fx, meters);
                }
            }
            if (measure) plateLevels.publish(i, target == null ? -1 : target.cell, peak, decay);
        }
        if (spectralCount > 0) {
            spectralPeaks.finish(end - start);
            for (int n = 0; n < spectralCount; n++) {
                int i = spectralHeads[n], path = i % SLOTS;
                Head h = heads[i];
                int bank = i == PREVIEW ? -1 : path / GestureEngine.LANES;
                RoutPercussion.Route route = h.current == null ? null : h.current.route;
                float[] mask = i == PREVIEW ? null : screenGain[path];
                float[] filtered = i != PREVIEW && processingScreen[path] ? pathInput[path] : null;
                for (int f = 0; f < h.spectralFrames; f++) {
                    float g = spectralPeaks.gain[f];
                    routeFrame(h, route, path, bank, bank < 0 ? null : bankEffects[bank], mask, filtered,
                            stereo, start, start + f, h.spectralMix[2*f] * g, h.spectralMix[2*f+1] * g, fx, meters);
                }
            }
        } else spectralPeaks.idle();
        if (screenContacts != null) mixScreenResponses(stereo,start,end,fx,meters);
        if (observe) listener.finish(end-start,rate);
        for (int bank = 0; bank < bankEffects.length; bank++) {
            bankEffects[bank].mixDrive(stereo, start, end, fx, meters, bank);
        }
    }

    private void routeFrame(Head head, RoutPercussion.Route route, int path, int bank, RoutSynthBankFx bankFx,
                            float[] mask, float[] filteredPath, float[] stereo, int start, int frame,
                            float l, float r, RoutPercussionMix fx, RoutDrumSynth.BankPeaks meters) {
        if (route != null) route.smoothSends(head.sends, mixSlew);
        if (filteredPath != null) {
            int offset=2*(frame-start);
            filteredPath[offset]+=l;
            filteredPath[offset+1]+=r;
            return;
        }
        if (mask != null) {
            float transmission = mask[frame - start];
            l *= transmission;
            r *= transmission;
        }
        if (listening) listener.add(path,frame-start,l,r);
        if (bankFx != null) {
            int offset = 2 * (frame - start);
            if (route != null) bankFx.feedEnsemble(offset, l, r, route.ensemble);
            if (bankFx.driving()) {
                bankFx.feedDrive(offset, l, r, head.sends[2], head.sends[3]);
                return;
            }
        }
        if (meters != null) meters.add(bank, frame, l, r);
        if (fx != null) fx.add(frame - start, l, r, head.sends);
        else {
            stereo[2 * frame] += l;
            stereo[2 * frame + 1] += r;
        }
    }

    // Both sides of a blended border feed the same path detector and memory before its effects sends.
    private void mixScreenResponses(
            float[] stereo, int start, int end, RoutPercussionMix fx, RoutDrumSynth.BankPeaks meters) {
        for (int path = 0; path < PREVIEW; path++) {
            if (!processingScreen[path])
                continue;
            int bank = path / GestureEngine.LANES;
            Head h = heads[path];
            if (!h.running && heads[path + SLOTS].running)
                h = heads[path + SLOTS];
            RoutSynthBankFx bankFx = bankEffects[bank];
            SlabSieveFilter screen = response[path];
            for (int frame = start; frame < end; frame++) {
                int local = frame - start, at = 2 * local;
                screen.apply(pathInput[path][at], pathInput[path][at + 1],
                        screenGain[path] == null ? 1 : screenGain[path][local]);
                float l = screen.left, r = screen.right;
                if (listening) listener.add(path,local,l,r);
                if (h.current != null)
                    bankFx.feedEnsemble(at, l, r, h.current.route.ensemble);
                if (bankFx.driving()) {
                    bankFx.feedDrive(at, l, r, h.sends[2], h.sends[3]);
                    continue;
                }
                if (meters != null)
                    meters.add(bank, frame, l, r);
                if (fx != null)
                    fx.add(local, l, r, h.sends);
                else {
                    stereo[2 * frame] += l;
                    stereo[2 * frame + 1] += r;
                }
            }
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
            float envelope = Math.min(1, Math.min((float) voice.age / voice.attack,
                    (float) (voice.duration - voice.age) / voice.release));
            float boundary = 1;
            if (glide && voice.engine != Engine.FORMANT && voice.fade == 0 && corpus == target.corpus && voice.engine == target.patch.engine) {
                voice.step = voice.pitchScale * head.pitchRatio;
            }
            if (!voice.wrap && (voice.carried || glide)) {
                double remaining = voice.step > 0 ? voice.length - voice.position : voice.position + 1;
                boundary = Math.min(1, (float) (remaining / (voice.release * Math.abs(voice.step))));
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
            voice.read(voice.position);
            float a = voice.pcmReader.left, b = voice.pcmReader.right;
            int seam = voice.wrapFade;
            if (seam > 0) {
                double distance = voice.step > 0 ? voice.length - voice.position : voice.position + 1;
                if (distance < seam) {
                    float blend = 1 - (float) distance / seam;
                    double across = voice.step > 0 ? seam - distance : voice.length - 1 - (seam - distance);
                    voice.read(across);
                    a += (voice.pcmReader.left - a) * blend;
                    b += (voice.pcmReader.right - b) * blend;
                }
            }
            if (voice.engine == Engine.STOCHASTIC && !voice.mutating) {
                gain *= voice.deformAmp;
            }
            l += gain * voice.panL * a;
            r += gain * voice.panR * b;
            if (voice.engine == Engine.STOCHASTIC && !voice.mutating) {
                if (voice.knot-- <= 0) {
                    voice.knot = voice.knotLength-1;
                    voice.nextKnot();
                }
                voice.deformRate+=voice.rateDelta;
                voice.deformAmp+=voice.ampDelta;
                voice.position+=voice.step*voice.deformRate;
            } else voice.position += voice.step;
            if (voice.wrap) {
                if (voice.position >= voice.length) voice.position -= voice.length - seam;
                if (voice.position < 0) voice.position += voice.length - seam;
                if (voice.position < 0 || voice.position >= voice.length)
                    voice.position -= Math.floor(voice.position / voice.length) * voice.length;
            }
            if (voice.engine == Engine.STOCHASTIC && voice.age > rate*10) voice.age=voice.attack+1;
            if (++voice.age >= voice.duration || voice.position < 0 || voice.position >= voice.length
                    || voice.fade > 0 && --voice.fade == 0) {
                voice.corpus = null;
                head.voices[iVoice] = head.voices[--head.active];
                head.voices[head.active] = voice;
            } else iVoice++;
        }
        if (target != null && target.patch.engine == Engine.MOTION) {
            NoutSamplePatch p = target.patch;
            float desired = 1;
            if (p.values[PACKET] == 1) {
                double split = p.value(SYMMETRY) * .01;
                double ramp = head.motorPhase < split ? head.motorPhase / split : (1 - head.motorPhase) / (1 - split);
                desired -= (1 - ramp) * p.value(MOTOR_DEPTH) * .01f;
                head.motorPhase += p.value(OUTER_RATE) * .1 / rate;
                if (head.motorPhase >= 1) head.motorPhase -= 1;
            }
            head.motorGain += mixSlew * (desired - head.motorGain);
            l *= head.motorGain;
            r *= head.motorGain;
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
        if (engine.timePlate()) { launchPlate(head,target,limit); return; }
        boolean grain = engine == Engine.GRAINS;
        boolean weave = engine == Engine.WEAVE;
        boolean pulsar = engine == Engine.PULSAR;
        int play = patch.values[PLAY];
        int process = grain ? patch.values[PROCESS] : 0;
        float strength = patch.value(STRENGTH) * .01f;
        int event = head.events++;
        int seed = patch.values[SEED];
        if (seed != head.appliedSeed) {
            head.appliedSeed = seed;
            head.eventRandom = seed * 8191 + corpus.neighbor(target.cell, 0) * 65537;
        }
        boolean chooseFragment = engine != Engine.SAMPLE || play != 3;
        boolean keepAnchor = process == 1 && strength > 0 && event % Math.max(2, Math.round(16 * strength)) != 0;
        if (patch.pairedGrains()) {
            // Sorting groups successive grains from each member of the pair. Stutter also holds its read position.
            int group = process == 4 ? 1 + Math.round(7 * strength) : 1;
            if (head.fragment < 0 || (!keepAnchor && event % group == 0)) {
                head.pairPhase += patch.value(SPREAD) * .01f;
                boolean partner = head.pairPhase >= .999999f;
                if (partner) head.pairPhase = Math.max(0, head.pairPhase - 1);
                head.fragment = partner ? target.partnerFragment : corpus.neighbor(target.cell, 0);
            }
        } else if ((chooseFragment && !keepAnchor) || head.fragment < 0) {
            int choices = neighborhood(target, patch);
            int variation = engine == Engine.SAMPLE ? patch.values[VARIATION] : 3;
            int rank = pickRank(head, target, choices, variation, event);
            int next = process == 4 && strength > 0 && head.random(100) < strength * 100
                    ? corpus.energyOrdered(event) : corpus.neighbor(target.cell, rank);
            head.prior = head.fragment;
            head.fragment = next;
        }
        if (head.spliceEntry && (grain || weave)) head.fragment=corpus.neighbor(target.cell,0);
        int source = fieldStart(corpus, head.fragment, patch);
        int sourceLength = fieldLength(corpus, head.fragment, patch, source);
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
        float overlapFactor = grain ? patch.grainOverlap() : 0;
        float jitter = patch.value(JITTER) * (pulsar ? .0045f : .009f);
        if (grain) {
            window = patch.values[WINDOW];
            quality = newQuality(patch.values[QUALITY]);
            if (process == 3 && strength > 0)
                distance = Math.max(3, Math.round(distance * (event % 2 == 0 ? 1 - .9f * strength : 1 + .9f * strength)));
            if (overlapFactor > 0) {
                distance = scatterHop(head, distance, jitter);
                count = Math.round(distance * overlapFactor);
            }
            count = varyCount(head, count, patch.value(SIZE_VAR) * .009f);
            if (process == 2) count = Math.max(3, Math.round(count * (1 - strength * .85f * (event % 8) / 7)));
        }
        if (weave) {
            float layers = patch.weaveOverlap();
            if (layers == 0) count *= 2;
            else {
                quality = (int) Math.ceil(layers);
                count = samples(patch.value(WEAVE_LENGTH));
                int room = Math.round(count * patch.value(SIZE_VAR) * .0075f);
                distance = Math.max(1, (int) Math.ceil((count + room) / (double) layers));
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
        if (overlapFactor == 0) distance = scatterHop(head, distance, jitter);
        int full = Math.max(1, (int) Math.floor((sourceLength - 1) / step) + 1);
        int duration = loopSource ? count : engine.overlap() ? Math.min(count, full) : full;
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
        chosen.mutating = false;
        chosen.age = chosen.fade = 0;
        chosen.base = source;
        chosen.length = sourceLength;
        chosen.duration = duration;
        int edge = window == 7 && weave ? samples(patch.value(EDGE)) : join;
        chosen.attack = chosen.release = window == 0 ? Math.max(1, duration / 2)
                : Math.max(1, Math.min(edge, duration / (window == 7 ? 2 : 3)));
        chosen.carried = false;
        chosen.fragmentId = head.fragment;
        chosen.wrap = loopSource;
        chosen.wrapFade = loopSource ? Math.min(sourceLength / 4, Math.max(1, (int) (step * join))) : 0;
        chosen.panL = pan > 0 ? 1 - .75f * pan : 1;
        chosen.panR = pan < 0 ? 1 + .75f * pan : 1;
        int available = loopSource ? sourceLength - 1 : Math.max(0, sourceLength - (int) Math.ceil(duration * step));
        int origin = 0;
        if (grain || weave || pulsar) {
            if (weave && patch.values[LAYERS] == 0 && !patch.continueClock()
                    && !patch.pairedGrains() && patch.values[ORIGIN] < 5) origin = head.random(available + 1);
            else if (keepAnchor) origin = Math.min(available, head.anchor);
            else {
                origin = origin(head, target, available, event, distance, sourceLength, source, backwards);
                head.anchor = origin;
            }
        }
        if (head.spliceEntry && (grain || weave)) {
            origin=corpus.landmarkOrigin(head.fragment,patch.values[SPLICE]==2,source,sourceLength,available,0,backwards);
            head.anchor=origin;
            head.spliceEntry=false;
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

    private static boolean listens(Target t) {
        return t != null && t.patch.mutates() && t.patch.value(LISTEN) > 0;
    }

    private void updateDeformation(Stream stream, Target target, double seconds, float prominence) {
        if (target == null || target.patch.engine != Engine.STOCHASTIC)
            return;
        if (target.patch.mutates()) {
            if (stream.mutationLead != null) stream.mutation.advance(target.patch,seconds,prominence);
            return;
        }
        for (int i = 0; i < stream.active; i++) {
            Reader v = stream.voices[i];
            if (v.mutating || v.engine != Engine.STOCHASTIC || v.fade > 0)
                continue;
            setWalkControls(v, target.patch);
            v.knotLength = Math.max(4, samples(target.patch.value(MOTION_SPAN)));
            if (!target.patch.glidePitch)
                v.step = target.patch.ratio * NoutCorpus.RATE / rate;
        }
    }

    private static void setWalkControls(Reader v, NoutSamplePatch p) {
        v.timeDepth = .97f * p.value(TIME_DEFORM) * .01f;
        v.ampDepth = .8f * p.value(AMP_DEFORM) * .01f;
        v.walkLaw = p.values[WALK_LAW];
        v.memory = p.value(WALK_MEMORY) * .01f;
        v.pull = p.value(WALK_PULL) * .01f;
    }

    // Choosing the lead deterministically lets the last interpolated cycle aim at
    // the actual first cycle of the following shuffled group.
    private static int shuffleLead(int first, int pass, int count) {
        int mix = first * 0x45d9f3b + pass * 0x9e3779b9;
        return ((mix ^ (mix >>> 16)) & Integer.MAX_VALUE) % count;
    }

    /** Schedule the next bounded stereo window in the selected plate. */
    private void launchPlate(Stream s, Target t, int limit) {
        NoutSamplePatch p = t.patch;
        NoutCorpus corpus = t.corpus;
        int fragment = corpus.neighbor(t.cell, 0);
        int base = fieldStart(corpus, fragment, p), length = fieldLength(corpus, fragment, p, base);
        s.clock = Math.max(1, rate / 500);
        if (length < 2 || s.active >= limit)
            return;
        SlabPeriodMap map = corpus.periods[fragment];
        double sourceRate = (double) NoutCorpus.RATE / rate;
        double step = s.pitchRatio * sourceRate;
        int duration, hop, window = 3, edge = 1;
        double pos = 0;
        int mutationSeam = 0, compoundCount = 0, compoundFirst = 0, compoundNext = -1, compoundSpan = 0;
        float compoundMix = 0;
        double phase = s.sourcePhase;
        boolean wrap = true;
        float level = 1;
        if (p.engine == Engine.WAVESETS) {
            int lo = map.lower(base), available = map.lower(base + length) - lo - 1;
            if (available > 0) {
                int cycles = Math.min(available, p.values[CYCLES]);
                int groups = (available + cycles - 1) / cycles;
                if (s.waveIndex < 0 || s.waveIndex >= groups) s.waveIndex = 0;
                int first = lo + s.waveIndex * cycles;
                int count = Math.min(cycles, available - s.waveIndex * cycles);
                int process = p.values[WAVE_PROCESS];
                if (count != s.lastWaveCount || process != s.lastWaveProcess) {
                    s.cycleInGroup = s.repeatsLeft = 0;
                    s.lastWaveCount = count;
                    s.lastWaveProcess = process;
                }
                if (s.cycleInGroup == 0 && (process != 3 || s.repeatsLeft == 0)) {
                    int order = p.values[WAVE_ORDER];
                    boolean reverse = order == 1 || order == 2 && (s.groupPass & 1) != 0;
                    for (int i = 0; i < count; i++) s.cycleOrder[i] = reverse ? count - 1 - i : i;
                    if (order == 3) for (int i = count - 1; i > 0; i--) {
                        int other = s.random(i + 1), tmp = s.cycleOrder[i];
                        s.cycleOrder[i] = s.cycleOrder[other];
                        s.cycleOrder[other] = tmp;
                    }
                    if (order == 3 && process == 3) {
                        int lead = shuffleLead(first, s.groupPass, count);
                        for (int i = 0; i < count; i++) if (s.cycleOrder[i] == lead) {
                            s.cycleOrder[i] = s.cycleOrder[0];
                            s.cycleOrder[0] = lead;
                            break;
                        }
                    }
                }
                int cycle = first + s.cycleOrder[s.cycleInGroup];
                base = map.crossings[cycle];
                length = map.crossings[cycle + 1] - base;
                int repetitions = p.values[REPEATS];
                int advance = p.values[WAVE_ADVANCE];
                int stride = p.values[WAVE_STRIDE] * (advance == 1 ? repetitions : 1);
                int nextGroup = advance == 2 ? s.waveIndex : (s.waveIndex + stride) % groups;
                if (process == 3 && repetitions > 1) {
                    int next;
                    if (s.cycleInGroup + 1 < count) next = first + s.cycleOrder[s.cycleInGroup + 1];
                    else {
                        int nextFirst = lo + nextGroup * cycles;
                        int nextCount = Math.min(cycles, available - nextGroup * cycles);
                        boolean backward = p.values[WAVE_ORDER] == 1 || p.values[WAVE_ORDER] == 2 && ((s.groupPass+1)&1) != 0;
                        next = nextFirst + (p.values[WAVE_ORDER] == 3 ? shuffleLead(nextFirst,s.groupPass+1,nextCount)
                                : backward ? nextCount - 1 : 0);
                    }
                    compoundMix = Math.min(s.repeatsLeft, repetitions-1) / (float)repetitions;
                    if (compoundMix > 0 && cycle != next) {
                        compoundFirst = cycle;
                        compoundCount = 2;
                        compoundNext = next;
                        int nextLength = map.crossings[next+1] - map.crossings[next];
                        length += Math.round((nextLength - length) * compoundMix);
                    }
                } else if (process == 4) {
                    // At most four phase-aligned readers even at CYCLES 32. Use the full group's longest period.
                    compoundFirst = first;
                    compoundSpan = count;
                    compoundCount = Math.min(count, 4);
                    base = map.crossings[first];
                    for (int j = first; j < first+count; j++)
                        length = Math.max(length, map.crossings[j+1] - map.crossings[j]);
                }
                if (process == 1 || process == 2 && (s.groupPass & 1) != 0) {
                    step = -step;
                    pos = length - 1;
                }
                if (process == 3) {
                    if (++s.repeatsLeft >= repetitions) {
                        s.repeatsLeft = 0;
                        if (++s.cycleInGroup >= count) {
                            s.cycleInGroup = 0;
                            s.groupPass++;
                            s.waveIndex = nextGroup;
                        }
                    }
                } else if (process == 4 || ++s.cycleInGroup == count) {
                    s.cycleInGroup = 0;
                    s.groupPass++;
                    if (++s.repeatsLeft >= repetitions) {
                        s.waveIndex = nextGroup;
                        s.repeatsLeft = 0;
                    }
                }
            }
            double exact = length / Math.abs(step) + s.waveFraction;
            hop = Math.max(1, (int) Math.round(exact));
            s.waveFraction = Math.max(-.5, Math.min(.5, exact - hop));
            edge = Math.max(1, Math.min(samples(2), hop / 4));
            duration = hop + edge;
            window = -1;
        } else if (p.mutates()) {
            int span = Math.min(length, Math.max(2,Math.round(NoutCorpus.RATE*.001f*p.value(MOTION_SPAN))));
            boolean body = p.values[MUTATE_ORIGIN] == 1;
            int anchor = base + corpus.landmarkOrigin(fragment,body,base,length,length-span,0,false);
            mutationSeam = Math.min(span/4, NoutCorpus.RATE/500);
            int cycle = span-mutationSeam;
            if (body) {
                float period = map.period(anchor);
                if (period>=2 && period<=cycle) {
                    cycle = Math.max(2,Math.min(cycle,Math.round((int)(cycle/period)*period)));
                }
            }
            base = anchor;
            length = cycle;
            hop = Math.max(4, samples(12));
            duration = hop*2;
            Reader prior = s.mutationLead;
            if (prior == null) {
                int seed = (p.values[SEED]+1)*65537 + fragment*8191;
                s.mutation.start(p,p.values[SEED]==0 ? seed+s.random(65536) : seed);
            } else if (prior.corpus==corpus && prior.mutating && prior.fade==0) {
                pos = Math.min(Math.nextDown((double)length), prior.position / prior.length * length);
            }
        } else if (p.engine == Engine.STOCHASTIC) {
            // One continuous reader. Deform its local slope and amplitude between random knots.
            duration = Integer.MAX_VALUE;
            hop = Integer.MAX_VALUE;
            edge = samples(4);
            window = -1;
        } else if (p.engine == Engine.FORMANT) {
            int center = base + (int) (phase * (length - 1));
            float period = map.period(center);
            boolean voiced = period > 0 && length >= period;
            if (!voiced)
                period = Math.min(480, length);
            double smooth = p.value(PERIOD_SMOOTH) * .001 * NoutCorpus.RATE;
            if (s.formPeriod <= 0 || smooth == 0 || !voiced) s.formPeriod = period;
            else s.formPeriod += (period - s.formPeriod) * -Math.expm1(-s.formPeriod / smooth);
            double nativeHz = NoutCorpus.RATE / s.formPeriod;
            double lock = voiced ? p.value(EPOCH_TUNE) * .01 : 0;
            double hz = nativeHz * Math.pow(261.625565 / nativeHz, lock) * s.pitchRatio;
            double interval = rate / hz;
            double rough = p.value(EPOCH_ROUGH) * .0015;
            hop = Math.max(4, (int) Math.round(interval * (rough == 0 ? 1 : 1 + rough * s.bipolar())));
            float overlap = p.formantOverlap();
            duration = Math.max(8, (int) Math.round(overlap * interval));
            level = 1 - (float) ((.5 - .5 * Math.cos(2 * Math.PI * s.subPhase)) * p.value(EPOCH_SUB) * .01);
            s.subPhase = (s.subPhase + .5 * hop / interval) % 1;
            step = sourceRate * Math.pow(2, p.value(FORM_SHIFT) / 12.);
            int mark = voiced ? map.mark(center, period) : center;
            // Preserve the original rough-pulse alignment at 2×. Other lengths
            // center their Hann window on the same source epoch.
            double centerOffset = overlap == 2 ? hop : .5 * (duration - 1);
            pos = Math.floorMod((int) Math.round(mark - base - centerOffset * step), length);
            if (overlap > 2) level *= 2 / overlap;
            s.sourcePhase += hop * sourceRate * p.value(SCAN_RATE) * .01 / length;
        } else {
            duration = Math.max(8, samples(p.value(MOTION_SPAN)));
            boolean packet = p.values[PACKET] != 0;
            float overlap = p.grainOverlap();
            if (packet) {
                hop = Math.max(2, rate / p.values[MOTOR_RATE]);
                if (p.values[JITTER] > 0)
                    hop = Math.max(4, (int) Math.round(hop * (1 + .0075 * p.value(JITTER) * s.bipolar())));
                duration = overlap > 0 ? Math.max(4, Math.round(hop * overlap))
                        : Math.min(duration, Math.max(4, Math.round(hop * p.value(PACKET_DUTY) * .01f)));
            } else {
                hop = overlap > 0 ? Math.max(1, Math.round(duration / overlap)) : duration / 2;
            }
            if (overlap > 2) level *= 2 / overlap;
            if (p.values[MOTION_DRIVE] != 0)
                phase = t.gesture;
            switch (p.values[MOTION_PATH]) {
                case 0:
                    phase = p.values[MOTION_DRIVE] == 0 ? .5 : .25 + .5 * phase;
                    break;
                case 2:
                    phase = 1 - Math.abs(2 * phase - 1);
                    break;
                case 4:
                    phase = 1 - phase;
                    step = -step;
                    break;
                case 5:
                    if (phase >= .5) step = -step;
                    phase = 1 - Math.abs(2 * phase - 1);
                    break;
                case 3:
                    if (p.values[MOTION_DRIVE] == 0) {
                        double distance = hop * sourceRate * Math.abs(p.value(SCAN_RATE)) * .01 / length;
                        s.sourcePhase += s.bipolar() * distance * 4;
                    } else
                        phase += .06 * s.bipolar();
                    break;
                default:
                    break;
            }
            if (p.values[MOTION_DRIVE] == 0 && p.values[MOTION_PATH] != 3)
                s.sourcePhase += hop * sourceRate * p.value(SCAN_RATE) * .01 / length;
            pos = (int) (Math.max(0, Math.min(1, phase)) * (length - 1));
        }
        s.sourcePhase -= Math.floor(s.sourcePhase);
        s.clock = hop == Integer.MAX_VALUE ? hop : hop - 1;
        Reader v = s.voices[s.active++];
        v.engine = p.engine;
        v.corpus = corpus;
        v.fragmentId = fragment;
        v.mutating = p.mutates();
        if (v.mutating) {
            s.mutation.snapshot(v.mutationShape,p);
            s.mutationLead=v;
            v.mutationSeam=mutationSeam;
        }
        v.compoundCount = compoundCount;
        v.compoundSpan = compoundSpan;
        v.compoundFirst = compoundFirst;
        v.compoundNext = compoundNext;
        v.compoundMix = compoundMix;
        v.carried = false;
        v.wrap = wrap;
        v.window = window;
        v.skew = .5f;
        v.fade = v.age = 0;
        v.duration = duration;
        v.attack = v.release = Math.max(1, edge);
        v.base = base;
        v.length = length;
        v.position = pos;
        v.step = step;
        v.pitchScale = step / s.pitchRatio;
        v.panL = v.panR = 1;
        v.level = level * (.22f + .68f * t.velocity / 127f) / 32768;
        v.wrapFade = p.engine == Engine.WAVESETS || v.mutating ? 0 : Math.min(length / 5, Math.max(1, (int) (Math.abs(step) * samples(2))));
        if (p.engine == Engine.STOCHASTIC && !v.mutating) {
            v.deformSeed = (p.values[SEED] + 1) * 65537 + fragment * 8191 + s.random(8191);
            if (p.values[SEED] != 0)
                v.deformSeed = (p.values[SEED] + 1) * 65537 + fragment * 8191;
            v.timeWalk = v.ampWalk = v.timeVelocity = v.ampVelocity = 0;
            setWalkControls(v, p);
            v.knot = 0;
            v.knotLength = Math.max(4, samples(p.value(MOTION_SPAN)));
            v.deformRate = v.deformAmp = 1;
            v.rateDelta = v.ampDelta = 0;
        }
    }

    private static int fieldStart(NoutCorpus corpus, int fragment, NoutSamplePatch patch) {
        int length=corpus.length(fragment);
        return corpus.start(fragment)+Math.min(Math.max(0,length-2), Math.round((length-1)*patch.value(POSITION)*.01f));
    }

    private static int fieldLength(NoutCorpus corpus, int fragment, NoutSamplePatch patch, int start) {
        int length=corpus.start(fragment)+corpus.length(fragment)-start;
        return Math.min(length, Math.max(2, Math.round(length*patch.value(FIELD)*.01f)));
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

    private int origin(Stream head, Target target, int available, int event, int distance, int sourceLength,
                       int source, boolean backwards) {
        NoutSamplePatch patch = target.patch;
        int mode = patch.values[ORIGIN];
        double phase = head.sourcePhase;
        if (patch.engine == Engine.WEAVE) {
            int lanes = Math.max(1, (int) Math.ceil(patch.weaveOverlap()));
            phase += patch.value(PHASE) * .01 * (event % lanes) / lanes;
            phase -= Math.floor(phase);
        }
        int position;
        if (mode == 0 || mode == 4) position = (int) (available * phase);
        else if (mode == 5 || mode == 6) {
            position = target.corpus.landmarkOrigin(head.fragment, mode == 6, source, sourceLength, available, phase, backwards);
        }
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

    private static int scatterHop(Stream head, int distance, float jitter) {
        return jitter > 0 ? Math.max(1, Math.round(distance * (1 + head.bipolar() * jitter))) : distance;
    }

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
