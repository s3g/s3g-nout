package com.s3g.midixy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class NoutMaterialSmoke {
    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        String id = "01234567-89ab-cdef-0123-456789abcdef";
        File directory = new File(root, id);
        Files.createDirectories(directory.toPath());
        wave(new File(directory, "00.wav"), 251);
        wave(new File(directory, "01.wav"), 723);
        NoutCorpus corpus = NoutCorpus.read(root, id, 0, NoutAnalysis.DEFAULT);
        check(corpus.count == 8, "two sets of four embedded WAV cues");
        int cell = 0;
        for (; !corpus.populated(cell); cell++) check(cell < NoutCorpus.ZONES - 1, "at least one live cell");
        for (int zone = 0; zone < NoutCorpus.ZONES; zone++) {
            if (!corpus.populated(zone)) continue;
            boolean[] seen = new boolean[corpus.count];
            for (int i = 0; i < corpus.count; i++) {
                int fragment = corpus.neighbor(zone, i);
                check(fragment >= 0 && fragment < corpus.count && !seen[fragment], "valid ranked neighbor");
                check(corpus.length(fragment) == 6000, "WAV cue boundaries preserved");
                seen[fragment] = true;
            }
        }
        for (NoutSamplePatch.Engine type : NoutSamplePatch.Engine.values()) audio(corpus, cell, type);
        check(NoutCorpus.read(root, id, 0, NoutAnalysis.DEFAULT).count == 8, "disk cache reload");
        check(NoutCorpus.read(root, id, 0, NoutAnalysis.LEGACY).cells == 32, "legacy field layout");
        testExpanded(root);
        testClipSlew();
        testLegacyEngines();
        testMorph(corpus, cell);
        testCellFade(corpus, cell);
        testEnvelopes(corpus, cell);
        testZeroSustain(corpus, cell);
        testBrowserSounds();
        testPlateField(corpus, cell);
        scene(id);
        System.out.println("PASS: WAV cue/folder analysis, material neighbors, 128 populated cells, 120 s inspection, distributed rests, time and spectral engines, release tails, clip slew, cell fade, amp and filter ADSR, browser sounds, retired engine migration, audio-driven plate motion, frozen and legacy scenes");
    }

    private static void testPlateField(NoutCorpus corpus, int cell) throws Exception {
        RoutSynth bank = new RoutSynth();
        bank.corpus = corpus;
        RoutSynthGeometry g = bank.geometry;
        SlabDrift drift = bank.drift;
        g.update(bank);
        float homeX = g.siteX[cell], homeY = g.siteY[cell];
        int neighbor = g.neighbor[cell];
        drift.noteAt(0, homeX, homeY, bank);
        SlabVoiceLevels levels = new SlabVoiceLevels();
        AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        NoutCorpusVoices renderer = new NoutCorpusVoices(48000, targets,
                new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS), levels);
        float[] block = new float[2 * RoutPercussionMix.BLOCK];
        renderer.prepare();
        renderer.mix(block, 0, block.length / 2, null, null);
        check(drift.begin(1000), "first drift frame");
        levels.drive(0, 0, drift, bank);
        drift.drive(0, cell, 0f, g);
        drift.advance(1000);
        check(!drift.moving, "silent plate stays home");
        targets.set(0, new NoutCorpusVoices.Target(corpus, cell, 100, 0, .4f,
                NoutSamplePatch.SAMPLE, RoutPercussion.Route.PREVIEW));
        for (int i = 1; i <= 50; i++) {
            renderer.prepare();
            renderer.mix(block, 0, block.length / 2, null, null);
            long now = 1000 + i * 40;
            drift.begin(now);
            levels.drive(0, 0, drift, bank);
            drift.advance(now);
        }
        g.update(bank);
        check(g.siteX[cell] != homeX && g.cellAt(g.siteX[cell], g.siteY[cell]) == cell,
                "drawn site and strike map move together");
        if (neighbor >= 0 && neighbor < RoutSynth.FIRST_REST)
            check(drift.x[neighbor] != 0 || drift.y[neighbor] != 0, "neighbor yields");
        check(drift.noteAt(0, homeX, homeY, bank) == bank.note(cell), "stationary touch holds its fragment");
        drift.frozen = true;
        RoutSynth copy = bank.copy();
        check(copy.drift.same(drift) && !drift.begin(4000), "frozen layout copies and holds");
        drift.frozen = false;
        for (long now = 4040; now <= 16000; now += 40) { drift.begin(now); drift.advance(now); }
        g.update(bank);
        check(!drift.moving && g.siteX[cell] == homeX && g.siteY[cell] == homeY, "plates settle to authored sites");
        copy.drift.home();
        check(copy.drift.x[cell] == 0, "Home works while frozen");

        for (NoutSamplePatch.Engine retired : new NoutSamplePatch.Engine[]{NoutSamplePatch.Engine.CUTUPS, NoutSamplePatch.Engine.TEXTURE}) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeByte(retired.ordinal());
            NoutSamplePatch source = NoutSamplePatch.SAMPLE.with(NoutSamplePatch.PITCH, 7);
            for (int value : source.values) out.writeShort(value);
            NoutSamplePatch patch = NoutSamplePatch.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())),
                    NoutSamplePatch.PARAMETERS);
            check(patch.engine == retired.supported() && patch.values[NoutSamplePatch.PITCH] == 7, "legacy patch migration");
            for (boolean spectral : new boolean[]{false, true})
                for (NoutSamplePatch.Engine choice : NoutBrowserSounds.engines(spectral, retired))
                    check(choice != retired, "retired engine hidden in every bank");
        }
    }

    private static void testExpanded(File root) throws Exception {
        String id = "01234567-89ab-cdef-0123-456789abcdea";
        File directory = new File(root, id);
        Files.createDirectories(directory.toPath());
        for (int i = 0; i < 4; i++)
            wave(new File(directory, "0" + i + ".wav"), 200 + 115 * i, 32, 1000, 0);
        for (int order = 0; order < NoutCorpus.SORT.length; order++) {
            NoutCorpus corpus = NoutCorpus.read(root, id, order, NoutAnalysis.DEFAULT);
            check(corpus.cells == 128 && corpus.playableCells() == 128, "128 material anchors");
            check(corpus.count == 128, "all fragments are retained");
            boolean[] used = new boolean[128];
            RoutSynth material = new RoutSynth();
            material.corpus = corpus;
            material.materialSort = order;
            material.geometry.update(material);
            for (int cell = 0; cell < corpus.cells; cell++) {
                int anchor = corpus.neighbor(cell, 0);
                check(!used[anchor], "unique anchors");
                check(material.geometry.contains(cell), "every anchor has a polygon");
                check(material.geometry.cellAt(material.geometry.siteX[cell], material.geometry.siteY[cell]) == cell,
                        "every site selects its fragment");
                used[anchor] = true;
            }
            NoutMaterialTerrain terrain = new NoutMaterialTerrain();
            terrain.update(material);
            for (float level : terrain.levels) check(level >= 0 && level <= 1, "bounded terrain");
        }
        NoutAnalysis reduced = new NoutAnalysis(11, 120, 45, 600, 0, false);
        check(NoutCorpus.read(root, id, 0, reduced).cells == 11, "respects independent cell limit");
        NoutAnalysis withRests = new NoutAnalysis(64, 120, 45, 600, 12, false);
        NoutCorpus spaced = NoutCorpus.read(root, id, 0, withRests);
        check(spaced.cells == 64 && spaced.playableCells() == 52, "rests count toward the cell limit");
        RoutSynth silentField = new RoutSynth();
        silentField.corpus = spaced;
        silentField.geometry.update(silentField);
        check(silentField.geometry.size == 64, "no extra edge rests");
        int rests = 0, quadrants = 0;
        for (int cell = 0; cell < spaced.cells; cell++) {
            if (spaced.populated(cell)) continue;
            rests++;
            float x = silentField.geometry.siteX[cell], y = silentField.geometry.siteY[cell];
            quadrants |= 1 << ((x > .5f ? 1 : 0) + (y > .5f ? 2 : 0));
            check(silentField.noteAt(x, y) == RoutSynth.REST, "rest site stays silent");
        }
        check(rests == 12 && quadrants == 15, "rests span the field");

        String lateId = "01234567-89ab-cdef-0123-456789abcdeb";
        File late = new File(root, lateId);
        Files.createDirectories(late.toPath());
        wave(new File(late, "00.wav"), 391, 4, 6000, 61 * NoutCorpus.RATE);
        check(NoutCorpus.read(root, lateId, 0, NoutAnalysis.DEFAULT).count > 0, "material after the old 60 s cutoff");
    }

    private static void audio(NoutCorpus corpus, int cell, NoutSamplePatch.Engine type) {
        AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        NoutCorpusVoices renderer = new NoutCorpusVoices(48000, targets,
                new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS));
        NoutSamplePatch patch = NoutSamplePatch.SAMPLE.engine(type);
        targets.set(0, new NoutCorpusVoices.Target(corpus, cell, 100, 0, .35f, patch, RoutPercussion.Route.PREVIEW));
        float[] samples = new float[RoutPercussionMix.BLOCK * 2];
        double energy = 0;
        for (int block = 0; block < 160; block++) {
            java.util.Arrays.fill(samples, 0);
            renderer.prepare();
            renderer.mix(samples, 0, samples.length / 2, null, null);
            renderer.mixEnsemble(samples, 0, samples.length / 2, null);
            for (float value : samples) {
                check(Float.isFinite(value), type + " finite output");
                energy += value * (double) value;
            }
        }
        check(energy > .005, type + " audible output");
        targets.set(0, null);
        for (int block = 0; block < 30; block++) {
            java.util.Arrays.fill(samples, 0);
            renderer.prepare();
            renderer.mix(samples, 0, samples.length / 2, null, null);
        }
        for (float value : samples) check(value == 0, type + " route released");
    }

    private static void testClipSlew() {
        RoutSynth bank = new RoutSynth();
        bank.setSamplePatch(0, NoutSamplePatch.GRAIN);
        NoutParameterClip clip = bank.clip;
        clip.slewMs = 240;
        clip.record(NoutSamplePatch.PITCH, 0, 0, 0, true);
        clip.record(NoutSamplePatch.PITCH, 2047, 0, 0, false);
        clip.record(NoutSamplePatch.PITCH, 2048, 0, 12, false);
        clip.record(NoutSamplePatch.MODE, 0, 0, 0, true);
        clip.record(NoutSamplePatch.MODE, 2047, 0, 0, false);
        clip.record(NoutSamplePatch.MODE, 2048, 0, 2, false);
        check(bank.playingPatch(0, 1990, false).ratio == 1, "pitch before the recorded change");
        clip.length = 8000;
        check(bank.playingPatch(0, 3900, false).ratio == 1, "stretch moves the change later");
        NoutSamplePatch moving = bank.playingPatch(0, 4008, false);
        check(moving.glidePitch && moving.ratio > 1 && moving.ratio < 2, "slew provides fractional pitch");
        check(moving.values[NoutSamplePatch.MODE] == 2, "discrete controls change immediately");
        float next = bank.playingPatch(0, 4300, false).ratio;
        check(next > moving.ratio && next < 2, "slew progresses in real time");
        check(Math.abs(bank.playingPatch(0, 7400, false).ratio - 2) < 1e-4f, "slew settles at the target");
        float wrapped = bank.playingPatch(0, 8000, false).ratio;
        check(wrapped > 1 && wrapped < 2, "slew follows the loop boundary");
        clip.slewMs = 0;
        NoutSamplePatch immediate = bank.playingPatch(0, 8010, false);
        check(!immediate.glidePitch && immediate.ratio == 1, "off bypasses the slew");
    }

    private static void testLegacyEngines() throws Exception {
        NoutSamplePatch[] slices = new NoutSamplePatch[GestureEngine.LANES];
        NoutSamplePatch[] grains = new NoutSamplePatch[GestureEngine.LANES];
        for (int lane = 0; lane < slices.length; lane++) {
            slices[lane] = legacyPatch(lane % 3);
            grains[lane] = legacyPatch(lane == 5 ? 8 : 4);
        }
        RoutSynth mixed = new RoutSynth();
        mixed.migrateSamplePatches(true, slices, grains);
        check(!mixed.spectralMode && mixed.samplePatch(0).engine == NoutSamplePatch.Engine.GRAINS
                && mixed.samplePatch(5).engine == NoutSamplePatch.Engine.SPECTRAL, "legacy mixed bank preserves its active patches");
        RoutSynth direct = new RoutSynth();
        direct.migrateSamplePatches(false, slices, grains);
        for (int mode = 0; mode < 3; mode++) {
            check(direct.samplePatch(mode).engine == NoutSamplePatch.Engine.SAMPLE
                    && direct.samplePatch(mode).values[NoutSamplePatch.PLAY] == mode, "legacy direct playback maps to SAMPLE");
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream oldClip = new DataOutputStream(bytes);
        oldClip.writeShort(4000);
        oldClip.writeBoolean(true);
        oldClip.writeShort(1);
        oldClip.writeByte(5 * NoutSamplePatch.EXTENDED_PARAMETERS + NoutSamplePatch.PITCH);
        oldClip.writeShort(0);
        oldClip.writeShort(11);
        oldClip.writeShort(100);
        NoutParameterClip converted = NoutParameterClip.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())),
                NoutSamplePatch.EXTENDED_PARAMETERS, true, false);
        check(converted.value(5 * NoutParameterClip.STRIDE + NoutSamplePatch.PITCH, 0, 0) == 11,
                "clip track still points to path 6 after the stride expands");
    }

    private static NoutSamplePatch legacyPatch(int type) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(type);
        for (int setting : new int[]{0, 28, 64, 26, 9, 25, 7, 4, 50, 0}) out.writeShort(setting);
        return NoutSamplePatch.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())),
                NoutSamplePatch.EXTENDED_PARAMETERS);
    }

    private static void testMorph(NoutCorpus corpus, int cell) {
        int partner = cell + 1;
        while (!corpus.populated(partner)) partner = (partner + 1) % corpus.cells;
        NoutSamplePatch base = NoutSamplePatch.PRISM.engine(NoutSamplePatch.Engine.MORPH)
                .with(NoutSamplePatch.PARTNER, partner + 1).with(NoutSamplePatch.SCAN_RATE, 0)
                .with(NoutSamplePatch.AMPLITUDE, 0).with(NoutSamplePatch.FREQUENCY, 0);
        float[] carrier = spectrum(corpus, cell, base);
        float[] amplitude = spectrum(corpus, cell, base.with(NoutSamplePatch.AMPLITUDE, 100));
        float[] frequency = spectrum(corpus, cell, base.with(NoutSamplePatch.FREQUENCY, 100));
        check(difference(carrier, amplitude) > .0001, "MORPH amplitude changes the sound with frequency held");
        check(difference(carrier, frequency) > .0001, "MORPH frequency changes the sound with amplitude held");
        check(difference(amplitude, frequency) > .0001, "MORPH amplitude and frequency produce distinct results");
    }

    private static float[] spectrum(NoutCorpus corpus, int cell, NoutSamplePatch patch) {
        NoutSpectral renderer = new NoutSpectral();
        NoutCorpusVoices.Target target = new NoutCorpusVoices.Target(corpus, cell, 100, 0, 0, patch,
                RoutPercussion.Route.PREVIEW);
        for (int block = 0; block < 64; block++) renderer.render(target, RoutPercussionMix.BLOCK, 48000, target.articulation);
        return renderer.output;
    }

    private static double difference(float[] a, float[] b) {
        double total = 0;
        for (int i = 0; i < a.length; i++) total += (a[i] - b[i]) * (a[i] - b[i]);
        return total;
    }

    private static void testCellFade(NoutCorpus corpus, int cell) {
        int second = cell + 1;
        while (!corpus.populated(second)) second = (second + 1) % corpus.cells;
        NoutSamplePatch sample = NoutSamplePatch.SAMPLE.with(NoutSamplePatch.PLAY, 2);
        NoutSamplePatch prism = NoutSamplePatch.PRISM.with(NoutSamplePatch.PRISM_MODE, 1)
                .with(NoutSamplePatch.BLUR, 0);
        for (NoutSamplePatch patch : new NoutSamplePatch[]{sample, prism}) {
            float[] stayed = renderCellCrossing(corpus, cell, cell, patch, 100);
            float[] quick = renderCellCrossing(corpus, cell, second, patch, 2);
            float[] slow = renderCellCrossing(corpus, cell, second, patch, 100);
            check(difference(stayed, slow) < difference(stayed, quick) * .6,
                    patch.engine + " retains more of the first cell during a slower crossing");
        }
    }

    private static float[] renderCellCrossing(NoutCorpus corpus, int from, int into, NoutSamplePatch patch, int fade) {
        AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        NoutCorpusVoices renderer = new NoutCorpusVoices(48000, targets,
                new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS));
        NoutSamplePatch settings = patch.with(NoutSamplePatch.CELL_FADE, fade);
        float[] output = new float[2 * RoutPercussionMix.BLOCK];
        targets.set(0, new NoutCorpusVoices.Target(corpus, from, 100, 0, 0, settings, RoutPercussion.Route.PREVIEW));
        for (int block = 0; block < 12; block++) {
            java.util.Arrays.fill(output, 0);
            renderer.prepare();
            renderer.mix(output, 0, output.length / 2, null, null);
        }
        targets.set(0, new NoutCorpusVoices.Target(corpus, into, 100, 0, 0, settings, RoutPercussion.Route.PREVIEW));
        float[] crossing = new float[output.length * 6];
        for (int block = 0; block < 6; block++) {
            java.util.Arrays.fill(output, 0);
            renderer.prepare();
            renderer.mix(output, 0, output.length / 2, null, null);
            System.arraycopy(output, 0, crossing, block * output.length, output.length);
        }
        targets.set(0, null);
        for (int block = 0; block < 30; block++) {
            java.util.Arrays.fill(output, 0);
            renderer.prepare();
            renderer.mix(output, 0, output.length / 2, null, null);
        }
        for (float value : output) check(value == 0, "release clears the crossing");
        return crossing;
    }

    private static void testEnvelopes(NoutCorpus corpus, int cell) throws Exception {
        NoutSamplePatch sample = NoutSamplePatch.SAMPLE.with(NoutSamplePatch.PLAY, 2);
        NoutSamplePatch prism = NoutSamplePatch.PRISM.with(NoutSamplePatch.PRISM_MODE, 1);
        for (NoutSamplePatch patch : new NoutSamplePatch[]{sample, prism}) {
            double[] dry = envelopeEnergy(corpus, cell, patch);
            double[] amp = envelopeEnergy(corpus, cell, patch.with(NoutSamplePatch.AMP_ATTACK, 180)
                    .with(NoutSamplePatch.AMP_RELEASE, 220));
            double[] low = envelopeEnergy(corpus, cell, patch.with(NoutSamplePatch.FILTER_CUTOFF, 65));
            double[] filterSweep = envelopeEnergy(corpus, cell, patch.with(NoutSamplePatch.FILTER_CUTOFF, 65)
                    .with(NoutSamplePatch.FILTER_PEAK, 8000).with(NoutSamplePatch.FILTER_SUSTAIN, 100));
            String engine = patch.engine.label;
            check(dry[0] > 0 && amp[0] < dry[0] * .21, engine + " amp attack reduces early energy (" + amp[0] + " / " + dry[0] + ")");
            check(amp[1] > dry[1] * .9, engine + " reaches sustain");
            check(dry[2] == 0 && amp[2] > dry[1] * .01, engine + " release keeps the source sounding");
            check(amp[3] == 0, engine + " falls silent after release");
            check(low[1] < dry[1] * .15, engine + " low-pass reduces the source energy");
            check(filterSweep[1] > dry[1] * .8, engine + " filter envelope opens to its peak");
        }

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream oldPatch = new DataOutputStream(bytes);
        oldPatch.writeByte(sample.engine.ordinal());
        for (int i = 0; i < NoutSamplePatch.CELL_FADE_PARAMETERS; i++) oldPatch.writeShort(sample.values[i]);
        NoutSamplePatch migrated = NoutSamplePatch.read(
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), NoutSamplePatch.CELL_FADE_PARAMETERS);
        check(java.util.Arrays.equals(migrated.values, sample.values), "older patches keep neutral envelopes");
    }

    private static void testZeroSustain(NoutCorpus corpus, int cell) {
        for (int ms = 0; ms <= 50; ms++) {
            int position = NoutEnvelope.timePosition(ms, 5000);
            check(ms == NoutEnvelope.timeAtPosition(position, 5000), "short time remains selectable");
        }
        check(NoutEnvelope.timePosition(10, 5000) >= 120, "10 ms has room on the touch slider");
        check(NoutEnvelope.timeAtPosition(1000, 5000) == 5000, "full duration remains selectable");
        NoutSamplePatch sample = NoutSamplePatch.SAMPLE.with(NoutSamplePatch.PLAY, 2);
        NoutSamplePatch prism = NoutSamplePatch.PRISM.with(NoutSamplePatch.PRISM_MODE, 1);
        for (NoutSamplePatch base : new NoutSamplePatch[]{sample, prism}) {
            NoutSamplePatch patch = base.with(NoutSamplePatch.AMP_ATTACK, 4)
                    .with(NoutSamplePatch.AMP_DECAY, 550).with(NoutSamplePatch.AMP_SUSTAIN, 0);
            check(NoutEnvelope.auditionGateMs(patch.with(NoutSamplePatch.AMP_DECAY, 3000)) >= 3004,
                    "audition leaves time for the full decay");
            GestureEngine bank = new GestureEngine(0, new RoutPercussion.Clock());
            bank.setSynth(true, 0);
            GestureEngine.Lane lane = bank.lanes[0];
            bank.putGeneratedPath(lane, java.util.Arrays.asList(
                    new GestureEngine.Sample(0, .5f, .5f, .5f, 0, 0),
                    new GestureEngine.Sample(900, .5f, .5f, .5f, 0, 0)), 900, 0, false);
            bank.setTransport(lane, 1, GestureEngine.Direction.FORWARD, true, 0);
            AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
            NoutCorpusVoices renderer = new NoutCorpusVoices(48000, targets,
                    new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS));
            float[] output = new float[2 * RoutPercussionMix.BLOCK];
            double[] energy = new double[4];
            for (int block = 0; block < 275; block++) {
                bank.updatePlayback(lane, block * 4);
                targets.set(0, new NoutCorpusVoices.Target(corpus, cell, 100,
                        lane.articulation(), lane.pathArticulation, 0, patch, RoutPercussion.Route.PREVIEW));
                java.util.Arrays.fill(output, 0);
                renderer.prepare();
                renderer.mix(output, 0, RoutPercussionMix.BLOCK, null, null);
                if (block >= 25 && block < 35) addEnergy(energy, 0, output);
                if (block >= 100 && block < 110) addEnergy(energy, 1, output);
                if (block >= 180 && block < 190) addEnergy(energy, 2, output);
                if (block >= 250 && block < 260) addEnergy(energy, 3, output);
            }
            check(energy[0] > .005, base.engine + " is audible during decay with sustain at zero");
            check(energy[1] < energy[0] * .4, "sound fades through decay");
            check(energy[2] < 1e-10, "held gate falls silent at zero sustain");
            check(energy[3] > energy[0] * .7, "next path pass sounds again in the same cell");
        }
    }

    private static void testBrowserSounds() {
        NoutSamplePatch current = NoutSamplePatch.SAMPLE.with(NoutSamplePatch.AMP_ATTACK, 9)
                .with(NoutSamplePatch.PITCH, 3).with(NoutSamplePatch.CELL_FADE, 155);
        for (boolean spectral : new boolean[]{false, true}) {
            for (NoutSamplePatch.Engine engine : NoutBrowserSounds.engines(spectral, current.engine)) {
                java.util.List<NoutBrowserSounds.Sound> sounds = NoutBrowserSounds.sounds(current, engine);
                int defaultIndex = engine == current.engine ? 1 : 0;
                if (defaultIndex == 1) check(sounds.get(0).patch == current, "Keep Settings keeps the stored patch");
                check(sounds.get(defaultIndex).name.equals("Default"), "each engine offers a default");
                java.util.Set<String> names = new java.util.HashSet<>();
                for (NoutBrowserSounds.Sound sound : sounds) {
                    check(sound.patch.engine == engine, "each row uses the chosen engine");
                    check(names.add(sound.name), "rows have distinct names");
                    check(sound.patch.values[NoutSamplePatch.AMP_ATTACK] == 9
                            && sound.patch.values[NoutSamplePatch.PITCH] == 3
                            && sound.patch.values[NoutSamplePatch.CELL_FADE] == 155,
                            "browser sounds preserve pitch, cell fade, and envelopes");
                }
            }
        }
        java.util.List<NoutBrowserSounds.Sound> sample = NoutBrowserSounds.sounds(current, current.engine);
        NoutBrowserSounds.Sound loop = sample.stream().filter(sound -> sound.name.equals("LOOP")).findFirst().get();
        check(loop.patch.values[NoutSamplePatch.PLAY] == 2 && current.values[NoutSamplePatch.PLAY] == 0,
                "the audition row carries Loop settings without changing the stored path");
        NoutSamplePatch.Engine[] legacy = NoutBrowserSounds.engines(false, NoutSamplePatch.Engine.PRISM);
        check(legacy[legacy.length - 1] == NoutSamplePatch.Engine.PRISM, "a migrated spectral path can keep its sound");
    }

    private static double[] envelopeEnergy(NoutCorpus corpus, int cell, NoutSamplePatch patch) {
        AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        NoutCorpusVoices renderer = new NoutCorpusVoices(48000, targets,
                new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS));
        targets.set(0, new NoutCorpusVoices.Target(corpus, cell, 100, 0, 0, patch, RoutPercussion.Route.PREVIEW));
        float[] output = new float[2 * RoutPercussionMix.BLOCK];
        double[] energy = new double[4];
        for (int block = 0; block < 150; block++) {
            if (block == 60) targets.set(0, null);
            java.util.Arrays.fill(output, 0);
            renderer.prepare();
            renderer.mix(output, 0, output.length / 2, null, null);
            if (block < 20) addEnergy(energy, 0, output);
            if (block >= 50 && block < 60) addEnergy(energy, 1, output);
            if (block >= 78 && block < 88) addEnergy(energy, 2, output);
            if (block >= 138) addEnergy(energy, 3, output);
        }
        return energy;
    }

    private static void addEnergy(double[] energy, int window, float[] output) {
        for (float value : output) energy[window] += value * value;
    }

    private static void scene(String id) throws Exception {
        GestureEngine bank = new GestureEngine(0, new RoutPercussion.Clock());
        bank.setSynth(true, 0);
        RoutSynth material = bank.synth;
        material.spectralMode = true;
        material.setSamplePatch(0, NoutSamplePatch.PRISM.with(NoutSamplePatch.PRISM_MODE, 4));
        material.materialId = id;
        material.materialName = "Folder";
        material.materialSort = 3;
        material.analysis = new NoutAnalysis(100, 95, 34, 244, 12, false);
        material.resizeCell(2, 27);
        material.resizeCell(104, -31);
        material.resizeCell(RoutSynth.FIRST_REST, 42);
        material.setSamplePatch(5, NoutSamplePatch.PRISM.engine(NoutSamplePatch.Engine.MORPH)
                .with(NoutSamplePatch.PARTNER, 83).with(NoutSamplePatch.AMPLITUDE, 44).with(NoutSamplePatch.CELL_FADE, 180)
                .with(NoutSamplePatch.AMP_ATTACK, 123).with(NoutSamplePatch.FILTER_CUTOFF, 578));
        material.drift.frozen = true;
        material.drift.x[2] = .18f;
        material.drift.settle = 73;
        material.samplePatches[0][5] = NoutSamplePatch.GRAIN.engine(NoutSamplePatch.Engine.TEXTURE).with(NoutSamplePatch.SEED, 9012);
        material.clip.slewMs = 143;
        material.clip.record(4, 500, 9, 14, true);
        material.clip.record(4, 1000, 14, 33, false);
        material.clip.record(5 * NoutParameterClip.STRIDE + NoutSamplePatch.AMPLITUDE, 3000, 33, 63, true);
        material.clip.record(5 * NoutParameterClip.STRIDE + NoutSamplePatch.CELL_FADE, 3500, 0, 140, true);
        material.clip.record(5 * NoutParameterClip.STRIDE + NoutSamplePatch.AMP_ATTACK, 3900, 123, 170, true);
        check(material.clip.value(4, 750, 0) == 24, "clip interpolates");
        GestureScenes.Scene scene = new GestureScenes.Scene(bank.snapshot(), 40, bank.snapshotGroupMotions(),
                bank.snapshotGroupBlends(), null, material);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        GestureScenes.write(new DataOutputStream(bytes), scene);
        GestureScenes.Scene loaded = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check(scene.sameEdit(loaded), "material and clip serialized with scene");
        // Version 38 ended immediately after the final authored site.
        material.drift.frozen = false;
        GestureScenes.Scene plain = new GestureScenes.Scene(bank.snapshot(), 40, bank.snapshotGroupMotions(),
                bank.snapshotGroupBlends(), null, material);
        ByteArrayOutputStream old = new ByteArrayOutputStream();
        GestureScenes.write(new DataOutputStream(old), plain);
        byte[] v38 = java.util.Arrays.copyOf(old.toByteArray(), old.size() - 5);
        v38[7] = 38;
        GestureScenes.Scene migrated = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(v38)));
        check(migrated.synth.drift.amount == 0 && migrated.synth.materialId.equals(material.materialId),
                "existing scene retains material and static field");
        check(loaded.phrase.setting() == 0, "legacy scene uses automatic phrase length");
        for (RoutSceneChain.Phrase duration : new RoutSceneChain.Phrase[]{
                RoutSceneChain.Phrase.fixed(5), RoutSceneChain.Phrase.reference(0, 2)}) {
            bytes.reset();
            GestureScenes.Scene authored = scene.withPhrase(duration);
            GestureScenes.write(new DataOutputStream(bytes), authored);
            GestureScenes.Scene roundTrip = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
            check(roundTrip.phrase.setting() == duration.setting() && authored.sameEdit(roundTrip),
                    "chain phrase and Corpus automation survive together");
        }
    }

    private static void wave(File file, int hz) throws Exception {
        wave(file, hz, 4, 6000, 0);
    }

    private static void wave(File file, int hz, int cues, int sectionFrames, int silence) throws Exception {
        int rate = NoutCorpus.RATE, frames = silence + cues * sectionFrames, dataBytes = frames * 4;
        int cueCount = cues - 1;
        try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(new FileOutputStream(file)))) {
            out.writeBytes("RIFF"); le(out, 4 + 24 + 8 + 4 + cueCount * 24 + 8 + dataBytes, 4);
            out.writeBytes("WAVEfmt "); le(out, 16, 4);
            le(out, 1, 2); le(out, 2, 2); le(out, rate, 4); le(out, rate * 4, 4);
            le(out, 4, 2); le(out, 16, 2);
            out.writeBytes("cue "); le(out, 4 + cueCount * 24, 4); le(out, cueCount, 4);
            for (int i = 1; i < cues; i++) {
                le(out, i, 4); le(out, 0, 4); out.writeBytes("data");
                le(out, 0, 4); le(out, 0, 4); le(out, silence + i * sectionFrames, 4);
            }
            out.writeBytes("data"); le(out, dataBytes, 4);
            for (int i = 0; i < frames; i++) {
                int local = i - silence;
                if (local < 0) { out.writeInt(0); continue; }
                double angle = 2 * Math.PI * (hz + 100 * (local / sectionFrames)) * local / rate;
                le(out, (int) (18000 * Math.sin(angle)), 2);
                le(out, (int) (14000 * Math.sin(angle + .32)), 2);
            }
        }
    }

    private static void le(DataOutputStream out, int value, int count) throws Exception {
        for (int i = 0; i < count; i++) out.writeByte(value >>> (8 * i));
    }

    private static void check(boolean passed, String test) {
        if (!passed) throw new AssertionError(test);
    }
}
