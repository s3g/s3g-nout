package com.s3g.nout;

import java.util.Arrays;
import java.util.Locale;

/** Allocation-free engine benchmark runnable on the host or through Android app_process. */
public final class NoutDspStress {
    private static final int WARM_BLOCKS = 2_000;
    private static final int TEST_BLOCKS = 12_000;

    public static void main(String[] arguments) {
        System.out.println("NOUT DSP stress · " + NoutPerformance.THOR.label + " · "
                + NoutEngine.BLOCK + " frames/block");
        joystickGateFixture();
        layerFieldFixture();
        scrubFixture();
        cueSeekFixture();
        engineLevelFixture();
        run("four grains", NoutPlayback.Mode.GRAINS);
        run("four formants", NoutPlayback.Mode.FORMANT);
        run("four pulsars", NoutPlayback.Mode.PULSAR);
    }

    private static void engineLevelFixture() {
        NoutWave.Sample[] samples = NoutWave.demos();
        NoutPlayback.Settings settings = new NoutPlayback.Settings();
        double loop = engineDb(samples, settings);
        settings.mode = NoutPlayback.Mode.GRAINS;
        double grains = engineDb(samples, settings) - loop;
        settings.size = 120;
        settings.density = 240;
        double dense = engineDb(samples, settings) - loop;
        settings.mode = NoutPlayback.Mode.PULSAR;
        double pulsar = engineDb(samples, settings) - loop;
        settings.pulsar.burst = 8;
        settings.pulsar.omit = 60;
        double gaps = engineDb(samples, settings) - loop;
        if (Math.abs(grains) > 2 || dense < -5 || dense > 2
                || Math.abs(pulsar) > 2.5 || gaps > pulsar - 3) {
            throw new AssertionError("Engine makeup or pulse gaps changed: "
                    + grains + ", " + dense + ", " + pulsar + ", " + gaps);
        }
        System.out.printf(Locale.US,
                "Engine levels  Grains %+.1f dB · dense Grains %+.1f dB · Pulsar %+.1f dB vs Loop · pulse gaps retained%n",
                grains, dense, pulsar);
    }

    private static double engineDb(NoutWave.Sample[] samples, NoutPlayback.Settings settings) {
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        for (int head = 0; head < NoutEngine.COUNT; head++) engine.setMixer(head, -12, 0, head != 0, false);
        engine.setOutputDb(-12);
        engine.setLoopSeam(0, 0);
        engine.resetPosition(0, 0, 0, 1);
        engine.setPlayback(0, settings);
        short[] pcm = new short[NoutEngine.BLOCK * 2];
        double energy = 0;
        for (int block = 0; block < 480; block++) {
            engine.render(pcm, true, 0);
            if (block >= 96) for (short sample : pcm) energy += (double) sample * sample;
        }
        return 10 * Math.log10(energy / ((480 - 96) * pcm.length));
    }

    private static void cueSeekFixture() {
        NoutEngine engine = new NoutEngine(NoutWave.demos(), NoutPerformance.THOR);
        NoutEngine.MotionClock clock = new NoutEngine.MotionClock("cue-test", 800);
        NoutEngine.Motion motion = new NoutEngine.Motion(new float[]{1, 2}, new float[]{.25f, .75f}, 800, clock);
        engine.setMotion(0, motion, true);
        engine.setMotion(1, motion, true);
        short[] output = new short[NoutEngine.BLOCK * 2];
        for (int block = 0; block < 12; block++) engine.render(output, true, 0);
        NoutEngine.Head head = engine.heads[0], other = engine.heads[1];
        float cueRadius = 2.25f, cuePhase = .875f, oldRate = head.rate;
        long otherBefore = other.cursor;
        engine.seekHead(0, cueRadius, cuePhase, true);
        if (head.phaseOf(2) != cuePhase || head.manualRadius != cueRadius || head.rate != oldRate
                || head.loop || head.motion != motion || !other.loop || other.cursor != otherBefore
                || head.seekRemaining == 0) {
            throw new AssertionError("Live cue did not seek and crossfade only its assigned head");
        }
        engine.render(output, true, 0);
        if (Math.abs(NoutEngine.angleDelta(head.phaseOf(2) - cuePhase)) > .02f) {
            throw new AssertionError("Live cue snapped back to the old motion position");
        }
        engine.move(0, .5f, .3f, true, true, false);
        engine.seekHead(0, .5f, .125f, false);
        if (head.angularHeld || head.radialHeld || head.radius != .5f || head.phaseOf(1) != .125f) {
            throw new AssertionError("Paused cue did not release the held seek and reach the new position");
        }
        float blend = 1.375f;
        engine.resetPosition(0, blend, .625f, oldRate);
        engine.seekHead(0, head.radius, 0f, true);
        if (head.radius != blend || head.manualRadius != blend || head.phaseOf(1) != 0f
                || head.phaseOf(2) != 0f || head.rate != oldRate || head.seekRemaining == 0) {
            throw new AssertionError("Loop start reset did not preserve the live ring blend and rate");
        }
        System.out.println("Live cue       target ring and angle · retained rate and take · other head untouched");
        System.out.println("Loop reset     both blended rings restarted at 0° · blend and rate retained");
    }

    private static void layerFieldFixture() {
        float[] surface = new float[2], control = new float[2];
        float[] gains = new float[NoutLayerField.COUNT];
        for (int row = 0; row <= 64; row++) {
            for (int column = 0; column <= 64; column++) {
                float x = column / 64f, y = row / 64f;
                NoutLayerField.toSurface(x, y, surface);
                if (!NoutLayerField.fromSurface(surface[0], surface[1], control)
                        || Math.abs(x - control[0]) > .00001f || Math.abs(y - control[1]) > .00001f) {
                    throw new AssertionError("Effect field coordinates did not round-trip");
                }
                NoutLayerField.gainsAt(surface[0], surface[1], gains);
                float power = 0;
                for (float gain : gains) power += gain * gain;
                if (Math.abs(1 - power) > .000002f) throw new AssertionError("Effect field power varied");
            }
        }
        for (int site = 0; site < gains.length; site++) {
            NoutLayerField.gainsAt(NoutLayerField.DEFAULT.x(site), NoutLayerField.DEFAULT.y(site), gains);
            if (gains[site] != 1) throw new AssertionError("Effect field anchor leaked into another region");
            NoutLayerField.toSurface(site & 1, site >> 1, surface);
            NoutLayerField.gainsAt(surface[0], surface[1], gains);
            if (gains[site] != 1) throw new AssertionError("Saved pad corner no longer reaches its assigned effect");
        }
        NoutLayerEffects field = new NoutLayerEffects(NoutPerformance.THOR);
        field.move(.5f, .5f, false);
        field.prepare(48_000, true);
        field.begin(true);
        NoutLayerField.gainsAt(.5f, .5f, gains);
        NoutLayerEffects.NativePlan plan = field.nativePlan();
        if (plan == null) throw new AssertionError("Center of the effect field unexpectedly stayed dry");
        for (int site = 0; site < gains.length; site++) {
            // The default Dry region is written to the dry lane, after all four effect lanes.
            int lane = site == 0 ? NoutLayerPatch.COUNT : site;
            if (Math.abs(gains[site] - plan.envelopes[lane * NoutEngine.BLOCK]) > .000002f) {
                throw new AssertionError("Layers did not use the effect field gains");
            }
        }
        editableLayerFieldFixture(field);
        independentLayerCursorsFixture();
        System.out.println("Layers field   equal power · saved coordinates · cell influence · smooth mixer edits");
    }

    private static void independentLayerCursorsFixture() {
        NoutLayerEffects field = new NoutLayerEffects(NoutPerformance.THOR);
        field.move(0, 0f, 0f, false);
        field.move(1, 1f, 0f, false);
        field.prepare(48_000, true);
        field.begin(true);
        int block = NoutEngine.BLOCK;
        int stride = (NoutLayerPatch.COUNT + 1) * block;
        float[] plan = field.nativePlan().envelopes;
        if (plan[block] != 0 || plan[NoutLayerPatch.COUNT * block] != 1 || plan[stride + block] != 1
                || plan[stride + NoutLayerPatch.COUNT * block] != 0 || field.shownX(0) != 0 || field.shownX(1) != 1) {
            throw new AssertionError("FX zone cursors did not produce independent dry and wet mixes");
        }
        field.setAmount(1, 0);
        field.move(2, 0f, 1f, true);
        field.begin(true);
        if (field.shownX(1) != 1 || field.shownY(2) != 1 || field.nativePlan().envelopes[stride + block] != 1) {
            throw new AssertionError("Changing another cursor or send unexpectedly changed a head's cursor");
        }
    }

    private static void editableLayerFieldFixture(NoutLayerEffects mixer) {
        NoutLayerField.Layout original = NoutLayerField.DEFAULT;
        NoutLayerField.Layout weighted = original.weighted(1, 100);
        float[] gains = new float[NoutLayerField.COUNT], oldGains = new float[gains.length];
        int originalArea = 0, expandedArea = 0;
        for (int row = 0; row <= 64; row++) {
            for (int column = 0; column <= 64; column++) {
                float x = column / 64f, y = row / 64f;
                if (NoutLayerField.radialPosition(x, y) >= 1) continue;
                original.gainsAt(x, y, oldGains);
                weighted.gainsAt(x, y, gains);
                if (dominantFieldSite(oldGains) == 1) originalArea++;
                if (dominantFieldSite(gains) == 1) expandedArea++;
                float power = 0;
                for (float gain : gains) power += gain * gain;
                if (Math.abs(1 - power) > .000002f) throw new AssertionError("Weighted field power varied");
            }
        }
        if (expandedArea < originalArea * 1.2f) throw new AssertionError("Influence did not expand the cell");
        NoutLayerField.Layout edited = weighted.moved(1, .61f, .37f).weighted(0, -100);
        float[] xs = new float[gains.length], ys = new float[gains.length];
        int[] influence = new int[gains.length];
        for (int site = 0; site < gains.length; site++) {
            xs[site] = edited.x(site);
            ys[site] = edited.y(site);
            influence[site] = edited.influence(site);
            edited.gainsAt(xs[site], ys[site], gains);
            if (dominantFieldSite(gains) != site) throw new AssertionError("A moved point lost its cell");
        }
        NoutLayerField.Layout restored = NoutLayerField.restore(xs, ys, influence);
        restored.gainsAt(.5f, .5f, gains);
        edited.gainsAt(.5f, .5f, oldGains);
        if (!Arrays.equals(gains, oldGains)) throw new AssertionError("Restored field did not round-trip");
        float previous = mixer.nativePlan().envelopes[NoutEngine.BLOCK * 2 - 1];
        mixer.setFieldLayout(restored);
        mixer.begin(true);
        float first = mixer.nativePlan().envelopes[NoutEngine.BLOCK];
        if (Math.abs(first - previous) > .005f || Math.abs(first - gains[1]) < .05f) {
            throw new AssertionError("Changing the field layout stepped the audio gain");
        }
        for (int block = 0; block < 30; block++) mixer.begin(true);
        if (Math.abs(mixer.nativePlan().envelopes[NoutEngine.BLOCK] - gains[1]) > .000002f) {
            throw new AssertionError("Mixer did not settle at the edited field gain");
        }
    }

    private static int dominantFieldSite(float[] gains) {
        int nearest = 0;
        for (int site = 1; site < gains.length; site++) {
            if (gains[site] > gains[nearest]) nearest = site;
        }
        return nearest;
    }

    private static void joystickGateFixture() {
        NoutJoystickGate gate = new NoutJoystickGate();
        if (gate.update(true, true, false, 1_000) != NoutJoystickGate.Decision.MOVING
                || gate.update(false, true, false, 1_100) != NoutJoystickGate.Decision.ENTERED_NEUTRAL
                || gate.update(false, true, false, 1_250) != NoutJoystickGate.Decision.WAITING
                || gate.update(true, true, false, 1_260) != NoutJoystickGate.Decision.MOVING) {
            throw new AssertionError("Joystick reversal did not survive its neutral crossing");
        }
        if (gate.update(false, true, false, 1_300) != NoutJoystickGate.Decision.ENTERED_NEUTRAL
                || gate.update(false, true, false, 1_519) != NoutJoystickGate.Decision.WAITING
                || gate.update(false, true, false, 1_520) != NoutJoystickGate.Decision.RELEASE) {
            throw new AssertionError("Joystick gesture neutral timeout changed");
        }

        gate.reset();
        gate.update(true, true, true, 2_000);
        gate.update(false, true, true, 2_100);
        if (gate.update(false, true, true, 3_000) == NoutJoystickGate.Decision.RELEASE) {
            throw new AssertionError("Trigger-held joystick recording ended at neutral");
        }

        NoutMotionTake take = new NoutMotionTake(0, false);
        take.grab(0, true, true, 0);
        take.write(0, .5f, .20f, 0);
        take.write(0, .5f, .35f, 160);
        take.write(0, .5f, .25f, 240);
        if (!take.release(0)) throw new AssertionError("Joystick take did not close");
        NoutEngine.Motion[] result = take.finish(400, null);
        if (result == null || result[0] == null
                || NoutEngine.angleDelta(result[0].angles[10] - result[0].angles[0]) <= 0
                || NoutEngine.angleDelta(result[0].angles[15] - result[0].angles[10]) >= 0) {
            throw new AssertionError("Joystick take lost its direction reversal");
        }
        NoutMotionTake toggled = new NoutMotionTake(4_000, false);
        toggled.grab(0, true, true, 4_000);
        toggled.write(0, .7f, .42f, 4_000);
        toggled.write(0, .7f, .55f, 4_240);
        NoutEngine.Motion[] toggledResult = toggled.finish(4_320, null);
        if (toggledResult == null || toggledResult[0] == null
                || Math.abs(toggledResult[0].angles[0] - .42f) > .0001f
                || Math.abs(toggledResult[0].angles[15] - .55f) > .0001f) {
            throw new AssertionError("Immediate toggle recording lost its initial anchor");
        }
        System.out.println("joystick gate  220 ms gesture neutral · reversal retained · immediate anchor retained");
    }

    private static void scrubFixture() {
        int rate = 48_000, sourceFrames = rate * 2;
        short[] pcm = new short[sourceFrames * 2];
        for (int frame = 0; frame < sourceFrames; frame++) {
            double phase = frame * 220.0 * Math.PI * 2 / rate;
            pcm[frame * 2] = (short) Math.round(Math.sin(phase) * 15_000);
            pcm[frame * 2 + 1] = (short) Math.round(Math.sin(phase + .13) * 14_000);
        }
        NoutWave.Sample sample = new NoutWave.Sample(pcm, rate, 2);
        NoutWave.Sample[] samples = {sample, sample, sample, sample};
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            engine.setMixer(head, head == 0 ? -15 : -48, 0, head != 0, false);
        }
        engine.resetPosition(0, .35f, .95f, 1f);
        short[] output = new short[NoutEngine.BLOCK * 2];
        long checksum = 0;
        int maximumStep = 0, peak = 0, previous = 0;
        boolean havePrevious = false;
        for (int block = 0; block < 20; block++) {
            engine.render(output, true, 0);
        }

        long time = 1_000;
        float position = .95f;
        engine.move(0, .35f, position, true, true, true, time, Float.NaN);
        for (int event = 0; event < 100; event++) {
            if (event < 30) position = (float) NoutEngine.wrap(position + .003);
            else if (event < 60) position = (float) NoutEngine.wrap(position - .005);
            else if (event == 80) position = .98f;
            else if (event > 80) position = (float) NoutEngine.wrap(position + .004);
            time += 16;
            engine.move(0, .35f, position, true, true, true, time, Float.NaN);
            for (int block = 0; block < 3; block++) {
                engine.render(output, true, 0);
                for (short value : output) {
                    peak = Math.max(peak, Math.abs((int) value));
                    if (havePrevious) maximumStep = Math.max(maximumStep, Math.abs(value - previous));
                    previous = value;
                    havePrevious = true;
                    checksum = checksum * 31 + value;
                }
            }
            if (event == 79 && Math.abs(engine.heads[0].scrubVelocity) > .04f) {
                throw new AssertionError("Stationary tape did not settle");
            }
        }
        NoutEngine.Head head = engine.heads[0];
        if (head.touchMix < .95f) throw new AssertionError("Tape scrub did not engage");
        for (NoutPlayback.Voice voice : head.audition.voices) {
            if (voice.active()) throw new AssertionError("Thor tape scrub retriggered an audition grain");
        }

        engine.move(0, -1, -1, false, false, true, time + 1, 0);
        for (int block = 0; block < 10; block++) engine.render(output, true, 0);
        if (head.touchMix > .01f) throw new AssertionError("Tape scrub did not release cleanly");

        position = head.phaseOf(0);
        engine.move(0, .35f, position, true, true, true, time += 16, .35f);
        for (int event = 0; event < 30; event++) {
            position = (float) NoutEngine.wrap(position + .35f * .016f);
            engine.move(0, .35f, position, true, true, true, time += 16, .35f);
            for (int block = 0; block < 3; block++) engine.render(output, true, 0);
        }
        if (Math.abs(head.scrubVelocity - .35f) > .06f) {
            throw new AssertionError("Joystick tape velocity did not track");
        }
        engine.move(0, -1, -1, false, false, true, time + 1, 0);
        for (int block = 0; block < 10; block++) engine.render(output, true, 0);

        float[] motionAngles = new float[64];
        for (int index = 0; index < motionAngles.length; index++) {
            motionAngles[index] = (float) NoutEngine.wrap(.2 + index / 128.0);
        }
        engine.setMotion(0, new NoutEngine.Motion(null, motionAngles, 1024, null), true);
        for (int block = 0; block < 30; block++) engine.render(output, true, 0);
        if (head.touchMix < .5f) throw new AssertionError("Recorded motion did not use tape scrub");

        NoutEngine paused = new NoutEngine(samples, NoutPerformance.THOR);
        for (int index = 0; index < NoutEngine.COUNT; index++) {
            paused.setMixer(index, index == 0 ? -15 : -48, 0, index != 0, false);
        }
        paused.resetPosition(0, .35f, .25f, 1f);
        paused.move(0, .35f, .75f, true, true, false, 3_000, .2f);
        paused.prepare(rate); // Match a paused grab that wakes and opens the output route.
        float pausedStart = paused.heads[0].phaseOf(0);
        paused.render(output, false, 1);
        float firstMove = Math.abs(NoutEngine.angleDelta(paused.heads[0].phaseOf(0) - pausedStart));
        if (firstMove > .01f) throw new AssertionError("Paused joystick snapped to its UI target");
        for (int block = 0; block < 20; block++) paused.render(output, false, 1);
        float movingAt = paused.heads[0].phaseOf(0);
        if (Math.abs(NoutEngine.angleDelta(movingAt - pausedStart)) < .005f) {
            throw new AssertionError("Paused joystick did not turn the platter");
        }
        paused.move(0, .35f, .9f, true, true, false, 3_100, 0);
        for (int block = 0; block < 25; block++) paused.render(output, false, 1);
        float stoppedAt = paused.heads[0].phaseOf(0);
        for (int block = 0; block < 8; block++) paused.render(output, false, 1);
        float stoppedAfter = paused.heads[0].phaseOf(0);
        if (Math.abs(NoutEngine.angleDelta(stoppedAfter - stoppedAt)) > .001f) {
            throw new AssertionError("Paused platter motor remained engaged");
        }

        NoutEngine legacy = new NoutEngine(samples, NoutPerformance.STANDARD);
        legacy.move(0, .35f, .3f, true, true, true, 2_000, Float.NaN);
        boolean legacyVoice = false;
        for (NoutPlayback.Voice voice : legacy.heads[0].audition.voices) legacyVoice |= voice.active();
        if (!legacyVoice) throw new AssertionError("Legacy scrub compatibility changed");
        if (peak == 0 || maximumStep >= 20_000) throw new AssertionError("Tape fixture discontinuity");
        System.out.printf(Locale.US,
                "tape scrub     max step %d · peak %d · velocity %.3f · sum %016x%n",
                maximumStep, peak, head.scrubVelocity, checksum);
    }

    private static void run(String name, NoutPlayback.Mode mode) {
        NoutWave.Sample[] samples = NoutWave.demos();
        if (mode == NoutPlayback.Mode.FORMANT) {
            for (NoutWave.Sample sample : samples) sample.prepareFormants();
        }
        NoutEngine engine = new NoutEngine(samples, NoutPerformance.THOR);
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            NoutPlayback.Settings settings = new NoutPlayback.Settings();
            settings.mode = mode;
            settings.size = 120;
            settings.density = NoutPerformance.THOR.maxGrainDensity;
            settings.spray = 20;
            settings.pitch = head * 5 - 7;
            settings.spread = 100;
            settings.scatter = 100;
            settings.reverse = 50;
            settings.formantPitch = head * 3 - 5;
            settings.formantShift = 12 - head * 4;
            settings.formantTune = 70;
            settings.formantRough = 45;
            settings.formantSub = 30;
            settings.pulsar.rate = NoutPulsar.SLIDER_STEPS;
            settings.pulsar.form = 0;
            settings.pulsar.size = NoutPulsar.SLIDER_STEPS / 2;
            settings.pulsar.spray = 80;
            settings.pulsar.jitter = 60;
            engine.setPlayback(head, settings);
            engine.setMixer(head, -18, head * 50 - 75, false, false);
            engine.resetPosition(head, head + .45f < NoutEngine.COUNT ? head + .45f : 2.55f,
                    .11f + head * .21f, 1f);
        }
        NoutEffects.Settings effects = new NoutEffects.Settings();
        effects.delayField = true;
        effects.delaySpread = 100;
        effects.delayMotion = 100;
        effects.feedback = 75;
        effects.algorithm = NoutEffects.PLATE;
        effects.decay = 80;
        effects.damping = 9_000;
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            effects.delay[head] = 80;
            effects.reverb[head] = 80;
        }
        engine.setEffects(effects);
        engine.layers().move(.72f, .68f, false);

        short[] output = new short[NoutEngine.BLOCK * 2];
        for (int i = 0; i < WARM_BLOCKS; i++) engine.render(output, true, 0);
        long[] elapsed = new long[TEST_BLOCKS];
        long checksum = 0;
        for (int block = 0; block < TEST_BLOCKS; block++) {
            long before = System.nanoTime();
            engine.render(output, true, 0);
            elapsed[block] = System.nanoTime() - before;
            checksum = checksum * 31 + output[(block * 37) % output.length];
        }
        Arrays.sort(elapsed);
        double deadline = NoutEngine.BLOCK * 1_000_000_000.0 / 48_000;
        int effectiveDensity = mode == NoutPlayback.Mode.GRAINS ? engine.heads[0].grainDensity : 0;
        System.out.printf(Locale.US,
                "%-14s p50 %.3f ms · p95 %.3f · p99 %.3f · max %.3f · p99 %.1f%% deadline%s · sum %016x%n",
                name, ms(elapsed, .50), ms(elapsed, .95), ms(elapsed, .99), elapsed[elapsed.length - 1] / 1e6,
                elapsed[(int) (elapsed.length * .99)] * 100 / deadline,
                effectiveDensity == 0 ? "" : " · density " + effectiveDensity + "/s", checksum);
    }

    private static double ms(long[] values, double fraction) {
        return values[Math.min(values.length - 1, (int) (values.length * fraction))] / 1e6;
    }

    private NoutDspStress() { }
}
