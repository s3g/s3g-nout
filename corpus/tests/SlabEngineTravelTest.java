package com.s3g.midixy;

import static com.s3g.midixy.NoutSamplePatch.*;

import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class SlabEngineTravelTest {
    static final int RATE = 48000, BLOCK = RoutPercussionMix.BLOCK;
    static void check(boolean yes, String msg) {
        if (!yes)
            throw new AssertionError(msg);
    }
    static NoutCorpus field() {
        int length = 2 * RATE, count = 3;
        short[] pcm = new short[2 * count * length];
        for (int f = 0; f < count; f++)
            for (int i = 0; i < length; i++) {
                double hz = f == 2 ? (i < length / 2 ? 375 : 1500) : 375;
                double tone = 11000 * Math.sin(i * 2 * Math.PI * hz / RATE);
                if (f == 2 && i >= 61920 && i < 63840)
                    tone += 9000 * Math.sin(i * 2 * Math.PI * 9000 / RATE);
                int at = 2 * (f * length + i);
                pcm[at] = (short) (f == 1 ? 0 : tone);
                pcm[at + 1] = (short) (f == 0 ? 0 : f == 2 ? -tone : tone);
            }
        int[] index = {3, 3, 0, length, length, length, 2 * length, length, 0, 1, 2, 1, 2, 0, 2, 0, 1};
        return new NoutCorpus(
                new Object[] {pcm, index, new float[15], new short[3 * 512 * 2]}, false, false, false);
    }

    static class Mixer {
        final AtomicReferenceArray<NoutCorpusVoices.Target> targets =
                new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        final AtomicReferenceArray<SlabScreen.Contact> screens = new AtomicReferenceArray<>(NoutCorpusVoices.PREVIEW);
        final NoutCorpusVoices voices =
                new NoutCorpusVoices(RATE, targets, new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS), null, screens);
        final float[] block = new float[2 * BLOCK];
        final NoutCorpus corpus;
        Mixer(NoutCorpus c) {
            corpus = c;
        }
        void set(int lane, int cell, NoutSamplePatch p, int contact, float depth) {
            targets.set(lane,
                    new NoutCorpusVoices.Target(corpus, cell, 127, 0, 0, .5f, p,
                            RoutPercussion.Route.PREVIEW, (cell + 1) % 3, contact, cell, depth));
        }
        void render() {
            Arrays.fill(block, 0);
            voices.prepare();
            voices.mix(block, 0, BLOCK, null, null);
        }
    }

    static void pulse(NoutCorpus c, int fade, boolean blend, boolean retrigger) {
        NoutSamplePatch patch = defaults(Engine.PULSAR)
                                        .with(CELL_CLOCK, retrigger ? 0 : 1)
                                        .with(SPREAD, 0)
                                        .with(PULSE_RATE, 40)
                                        .with(FORM, 100)
                                        .with(SIZE, 10)
                                        .with(BURST, 1)
                                        .with(CELL_FADE, fade);
        Mixer m = new Mixer(c);
        int[] onsets = new int[12];
        int n = 0, last = -2000;
        for (int block = 0; block < 250; block++) {
            if (block == 0)
                m.set(0, 0, patch, 0, 0);
            if (blend && block == 30)
                m.set(0, 0, patch, (2 << 10) | 350, 0);
            if (block == 39)
                m.set(0, 1, patch, blend ? (1 << 10) | 400 : 0, 0);
            if (block == 50 && blend)
                m.set(0, 1, patch, 0, 0);
            if (block == 95)
                m.set(0, 2, patch, 0, 0);
            m.render();
            for (int i = 0; i < BLOCK; i++) {
                int now = block * BLOCK + i;
                if (Math.abs(m.block[2 * i]) + Math.abs(m.block[2 * i + 1]) < .0005)
                    continue;
                if (now - last > 1200) {
                    check(n < onsets.length, "extra pulses");
                    onsets[n++] = now;
                }
                last = now;
            }
        }
        if (retrigger) {
            check(n >= 3 && Math.abs(onsets[1] - 39 * BLOCK) < 200, "Retrigger restarts on crossing");
            return;
        }
        int[] expected = {0, 12000, 36000};
        check(n == expected.length, "pulse count " + n + " " + Arrays.toString(onsets));
        for (int i = 0; i < n; i++)
            check(Math.abs(onsets[i] - expected[i]) < 240,
                    "4 Hz 2:1 burst lost phase " + Arrays.toString(onsets));
    }

    static void weave(NoutCorpus c) {
        Mixer m = new Mixer(c);
        NoutSamplePatch p = defaults(Engine.WEAVE)
                                    .with(LAYERS, 1)
                                    .with(WEAVE_LENGTH, 1500)
                                    .with(CELL_CLOCK, 1)
                                    .with(CELL_FADE, 80)
                                    .with(SPREAD, 0)
                                    .with(PAN, 0);
        double right = 0, left = 0;
        for (int b = 0; b < 165; b++) {
            if (b == 0 || b == 100)
                m.set(0, b == 0 ? 0 : 1, p, 0, 0);
            m.render();
            if (b > 125)
                for (int i = 0; i < BLOCK; i++) {
                    left += Math.abs(m.block[2 * i]);
                    right += Math.abs(m.block[2 * i + 1]);
                }
        }
        check(right > 8 && right > 100 * left,
                "held Weave window continues on the new plate before its next scheduled launch");
    }

    static void pitch() {
        SlabSampleReader reader = new SlabSampleReader();
        short[] data = new short[8192];
        for (int f : new int[] {1000, 18000}) {
            for (int i = 0; i < data.length / 2; i++) {
                data[2 * i] = (short) (15000 * Math.sin(2 * Math.PI * i * f / RATE));
                data[2 * i + 1] = (short) -data[2 * i];
            }
            double energy = 0;
            for (int n = 0; n < 900; n++) {
                reader.read(data, 0, 4096, 12.375 + 4 * n, 4, false);
                check(Math.abs(reader.left + reader.right) < .01, "linked stereo reader");
                energy += reader.left * reader.left;
            }
            double rms = Math.sqrt(energy / 900);
            check(f == 1000 ? rms > 9700 : rms < 500, "+24 st gain for " + f + " Hz = " + rms);
        }
        short[] small = {0, 0, 1234, -1234, 1234, -1234, 31000, 31000};
        for (double sign : new double[] {1, -1})
            for (boolean wrap : new boolean[] {true, false}) {
                reader.read(small, 1, 2, .25, sign * 2.5, wrap);
                check(Math.abs(reader.left - 1234) < .01 && Math.abs(reader.right + 1234) < .01,
                        "taps stay inside selected field");
            }
    }

    static void analysis(NoutCorpus c) {
        int[] marks = c.landmarks;
        int first = 2 * 2 * NoutCorpus.MARKERS;
        boolean attack = false, body = false;
        for (int i = 0; i < NoutCorpus.MARKERS; i++) {
            attack |= Math.abs(marks[first + i] - 61920) < 700;
            int at = marks[first + NoutCorpus.MARKERS + i];
            body |= at >= 0 && (at < 61000 || at > 64900);
        }
        check(attack && body, "attack and stable body landmarks on opposite-polarity stereo");
        int at = c.landmarkOrigin(2, false, c.start(2) + 60920, 4000, 3000, 0, false);
        check(Math.abs(at - 1000) < 700, "Attack respects the POSITION/FIELD window");
        java.nio.ByteBuffer frames = c.frames.duplicate().order(ByteOrder.nativeOrder());
        int base = 2 * frames.capacity() / 3;
        float prior = -1, nearest = 1;
        for (int i = 0; i < 24; i++) {
            float time = frames.getFloat(base + 4 * i);
            check(time > prior, "ordered spectral timestamps");
            prior = time;
            nearest = Math.min(nearest, Math.abs(time - 61920f / 96000));
        }
        check(nearest < .008 && prior == 1, "short event kept within fixed spectrum budget");
        // The short attack falls between the previous evenly spaced frames.
        double[] pitch = new double[2];
        for (int s = 0; s < 2; s++) {
            int off = 2 * 512 * (2 * NoutCorpus.FREEZES + s * (NoutCorpus.FREEZES - 1)), positive = 0;
            for (int i = 1; i < 512; i++) {
                if (c.freezes[off + 2 * i] > 0 && c.freezes[off + 2 * i - 2] <= 0)
                    positive++;
            }
            pitch[s] = positive;
        }
        check(pitch[1] > 2 * pitch[0], "freeze positions follow changing source pitch");
    }

    static double[] morph(NoutCorpus c, boolean edge, float depth, int amount) {
        NoutSamplePatch p = defaults(Engine.MORPH)
                                    .with(MORPH_MODE, 2)
                                    .with(BLUR, 0)
                                    .with(PARTNER, -1)
                                    .with(AMPLITUDE, amount)
                                    .with(AMP_SOURCE, edge ? 1 : 0);
        Mixer m = new Mixer(c);
        m.set(0, 2, p, 0, depth);
        double[] out = new double[8192];
        int n = 0;
        for (int b = 0; n < out.length; b++) {
            m.render();
            if (b > 12)
                for (float sample : m.block) {
                    if (n < out.length)
                        out[n++] = sample;
                }
        }
        return out;
    }
    static void edge(NoutCorpus c) {
        double[] dry = morph(c, false, 0, 0), wet = morph(c, false, 0, 100);
        check(Arrays.equals(dry, morph(c, true, 0, 100)), "edge center equals unmodulated carrier");
        check(Arrays.equals(wet, morph(c, true, 1, 100)), "edge border reaches full depth");
        check(Arrays.equals(morph(c, false, 0, 50), morph(c, true, .5f, 100)),
                "halfway edge follows amplitude");
        double delta = 0;
        for (int i = 0; i < dry.length; i++) delta += Math.abs(dry[i] - wet[i]);
        check(delta > 1, "edge modulation is audible");
    }

    static void sieveGeometry() {
        SlabScreen s = new SlabScreen();
        check(s.contact(null, .5f, .5f, 1.6f, 0) == null, "older scenes bypass the sieve");
        s.enabled = true;
        s.place(.63f, .4f, 90);
        SlabSieveLayout map = s.layout();
        for (int i = 0; i < map.mesh.count; i++) {
            SlabScreen.Contact at = s.contact(null, s.centerX - map.mesh.y[i] / 1.6f, s.centerY + map.mesh.x[i], 1.6f, 3);
            check(map.transmission(at.x, at.y, at.radius) == (map.open(i) ? 1 : 0), "rotated Voronoi center");
        }
        int cell = 8;
        float radius = s.radius(), x = map.mesh.x[cell], y = map.mesh.y[cell], dy = .87f * map.mesh.pitch;
        SlabScreen.Contact above = new SlabScreen.Contact(x, y + dy, radius, 1, map);
        SlabScreen.Contact below = new SlabScreen.Contact(x, y - dy, radius, 1, map);
        SlabScreen.Gate gate = new SlabScreen.Gate(RATE);
        for (int b = 0; b < 8; b++) check(gate.render(above, BLOCK)[0] == 0, "covered start");
        float peak = 0, last = 0;
        for (int b = 0; b < 10; b++) {
            float[] curve = gate.render(below, BLOCK);
            for (int i = 0; i < BLOCK; i++) {
                float v = curve == null ? 1 : curve[i];
                check(Math.abs(v - last) <= 1f / 48 + .00001f, "smooth aperture edge");
                peak = Math.max(v, peak);
                last = v;
            }
        }
        check(peak > .99f && last == 0, "fast crossing exposes the hole between two covered UI samples");
        float[] jump = gate.render(new SlabScreen.Contact(x, y + dy, radius, 2, map), BLOCK);
        for (int i = 0; i < BLOCK; i++) check(jump[i] == 0, "new strike does not travel between keys");
    }

    static void sieveLayouts() {
        java.util.Random points = new java.util.Random(72);
        for (int slot = 0; slot < SlabSieveLayout.SPACINGS; slot++) {
            SlabSieveLayout initial = SlabSieveLayout.initial(slot);
            SlabSieveLayout.Mesh mesh = initial.mesh;
            SlabScreen screen = new SlabScreen();
            screen.enabled = true;
            screen.select(slot);
            for (int i = 0; i < mesh.count; i++) {
                float x = mesh.x[i], y = mesh.y[i];
                check(mesh.cellAt(x, y) == i, "tap selects its exact cell");
                int cursor = 0;
                for (int r = 0; r < i / mesh.cols; r++) cursor = mesh.adjacentCell(cursor, 0, 1);
                for (int c = 0; c < i % mesh.cols; c++) cursor = mesh.adjacentCell(cursor, 1, 0);
                check(cursor == i, "controller reaches every cell including closed holes");
                check(mesh.adjacentCell(mesh.adjacentCell(i, 1, 0), -1, 0) == i
                        && mesh.adjacentCell(mesh.adjacentCell(i, 0, -1), 0, 1) == i, "reversible tile navigation");
                boolean open = screen.layout().open(i);
                check(screen.layout().transmission(x, y, screen.radius()) == (open ? 1 : 0), "open / closed default");
                if (!open) screen.toggle(i);
                float ux = .5f * (mesh.px[i][0] + mesh.px[i][1]) - x;
                float uy = .5f * (mesh.py[i][0] + mesh.py[i][1]) - y;
                for (int local : new int[]{25, 100, 150}) {
                    screen.resize(i, local);
                    for (int master : new int[]{0, 45, 100}) {
                        screen.opening = master;
                        float scale = screen.layout().scale(i, screen.radius());
                        float inside = screen.layout().transmission(x + .6f*scale*ux, y + .6f*scale*uy, screen.radius());
                        float edge = screen.layout().transmission(x + scale*ux, y + scale*uy, screen.radius());
                        check(inside == 1 && edge < .001f, "drawn boundary equals acoustic boundary, slot " + slot);
                    }
                }
                screen.resize(i, 100);
                if (!open) screen.toggle(i);
            }
            check(screen.layout() == initial, "undoing per-cell changes restores original map");

            for (int n = 0; n < 1200; n++) {
                float x = (2*points.nextFloat()-1)*mesh.halfW, y = (2*points.nextFloat()-1)*mesh.halfH;
                int closest = 0;
                float best = Float.POSITIVE_INFINITY;
                for (int i = 0; i < mesh.count; i++) {
                    for (int a = -1; a <= 1; a++) for (int b = -1; b <= 1; b++) {
                        float dx = x - mesh.x[i] - 2*a*mesh.halfW, dy = y - mesh.y[i] - 2*b*mesh.halfH;
                        if (dx*dx + dy*dy < best) { closest = i; best = dx*dx + dy*dy; }
                    }
                }
                float u = x + 4*mesh.halfW, v = y - 6*mesh.halfH;
                check(closest == mesh.cellAt(u,v), "repeated cell agrees with full nearest-site search");
                check(Math.abs(initial.transmission(x,y,screen.radius()) - initial.transmission(u,v,screen.radius())) < .0005,
                        "edits and acoustic edges repeat beyond the viewport");
            }
        }
    }

    // Change a cell under a held note and confirm the gate ramps without restarting either stereo head.
    static void editHeldSieve(NoutCorpus c) {
        for (int spacing = 0; spacing < SlabSieveLayout.SPACINGS; spacing++) {
            SlabScreen s = new SlabScreen();
            s.enabled = true;
            s.select(spacing);
            s.place(.55f, .46f, 90);
            int cell = 8;
            if (s.layout().open(cell)) s.toggle(cell);
            float x = s.centerX - s.layout().mesh.y[cell] / 1.7f, y = s.centerY + s.layout().mesh.x[cell];
            Mixer ref = new Mixer(c), wet = new Mixer(c);
            NoutSamplePatch p = defaults(Engine.SAMPLE).with(PLAY, 2);
            ref.set(0, 0, p, (2 << 10) | 350, 0);
            wet.set(0, 0, p, (2 << 10) | 350, 0);
            double energy = 0;
            for (int b = 0; b < 24; b++) {
                if (b == 8 || b == 16) s.toggle(cell);
                wet.screens.set(0, s.contact(wet.screens.get(0), x, y, 1.7f, 1));
                ref.render();
                wet.render();
                if (b == 8 || b == 16) continue;
                for (int i = 0; i < wet.block.length; i++) {
                    if (b < 8 || b > 16) check(wet.block[i] == 0, "edited closed cell mutes both heads");
                    else {
                        check(Math.abs(ref.block[i] - wet.block[i]) < .000001, "editing reopens a continuous note");
                        energy += Math.abs(wet.block[i]);
                    }
                }
            }
            check(energy > 1, "opening under held note is audible");
        }
    }

    static void filterSieve(NoutCorpus c) {
        SlabScreen screen = new SlabScreen();
        screen.enabled = true;
        SlabSieveLayout.Mesh mesh = screen.layout().mesh;
        for (SlabScreen.Response mode : new SlabScreen.Response[]{SlabScreen.Response.LOW, SlabScreen.Response.HIGH}) {
            screen.response = mode;
            SlabSieveFilter filter = new SlabSieveFilter(RATE);
            SlabScreen.Contact covered = screen.contact(null, .5f+mesh.x[1], .5f+mesh.y[1], 1, 0);
            check(filter.prepare(covered), "filter engaged");
            double left = 0, right = 0;
            for (int i = 0; i < RATE/8; i++) {
                float l = (float)Math.sin(i*2*Math.PI*100/RATE), r = (float)Math.sin(i*2*Math.PI*8000/RATE);
                filter.apply(l,r,0);
                if (i > RATE/16) {
                    left += filter.left*filter.left;
                    right += filter.right*filter.right;
                }
            }
            check(mode == SlabScreen.Response.LOW ? left > right*40 : right > left*40, "covered spectral response");
            filter.apply(.4f,-.3f,1);
            check(filter.left == .4f && filter.right == -.3f, "open hole passes both channels exactly");

            Mixer wet = new Mixer(c), dry = new Mixer(c);
            NoutSamplePatch patch = defaults(Engine.SAMPLE).with(PLAY,2);
            wet.set(0,0,patch,(2 << 10) | 350,0);
            dry.set(0,0,patch,(2 << 10) | 350,0);
            double signal = 0, difference = 0;
            for (int block = 0; block < 28; block++) {
                int cell = block < 12 ? 1 : 0;
                wet.screens.set(0, screen.contact(wet.screens.get(0), .5f+mesh.x[cell], .5f+mesh.y[cell],1,0));
                wet.render();
                dry.render();
                for (int i = 0; i < wet.block.length; i++) {
                    if (block >= 2 && block < 12) {
                        signal += Math.abs(wet.block[i]);
                        difference += Math.abs(wet.block[i] - dry.block[i]);
                    }
                    if (block > 23) check(wet.block[i] == dry.block[i], "a fully open aperture passes the original mix");
                }
            }
            check(signal > 1 && difference > 1, "covered audio reaches the bank through the selected filter");
        }
    }

    static void sieveAudio(NoutCorpus c) {
        Engine[] engines = {Engine.SAMPLE, Engine.GRAINS, Engine.WEAVE, Engine.PULSAR,
                Engine.SPECTRAL, Engine.PRISM, Engine.MORPH};
        for (Engine e : engines) {
            Mixer dry = new Mixer(c), sieved = new Mixer(c);
            NoutSamplePatch p = defaults(e).with(PLAY, 2).with(FREEZE_POSITION, 50).with(SPREAD, 0);
            int border = (2 << 10) | 350;
            dry.set(0, 0, p, border, 0);
            sieved.set(0, 0, p, border, 0);
            SlabScreen screen = new SlabScreen();
            screen.enabled = true;
            SlabSieveLayout.Mesh mesh = screen.layout().mesh;
            float x = .5f + mesh.x[1] / 1.6f, y = .5f + mesh.y[1];
            double coveredReference = 0, revealedOutput = 0;
            for (int b = 0; b < 170; b++) {
                if (b == 80) screen.place(x - mesh.x[0] / 1.6f, y - mesh.y[0], 0);
                if (b == 130) screen.enabled = false;
                sieved.screens.set(0, screen.contact(sieved.screens.get(0), x, y, 1.6f, 1));
                dry.render();
                sieved.render();
                for (int i = 0; i < dry.block.length; i++) {
                    if (b < 80) {
                        check(sieved.block[i] == 0, "covered stereo output " + e);
                        coveredReference += Math.abs(dry.block[i]);
                    } else if (b >= 90) {
                        check(Math.abs(sieved.block[i] - dry.block[i]) < .00001,
                                "reopened sustained engine and border retain phase " + e);
                        revealedOutput += Math.abs(sieved.block[i]);
                    }
                }
            }
            check(coveredReference > .01 && revealedOutput > .01, "audible before/after comparison " + e);
        }
        Mixer m = new Mixer(c);
        SlabSieveLayout map = SlabSieveLayout.initial(1);
        m.screens.set(0, new SlabScreen.Contact(map.mesh.x[1], map.mesh.y[1], .06f, 1, map));
        NoutSamplePatch patch = defaults(Engine.SAMPLE).with(PLAY, 2);
        m.set(0, 0, patch, 0, 0);
        m.set(GestureEngine.LANES, 1, patch, 0, 0);
        double right = 0;
        for (int b = 0; b < 32; b++) {
            m.render();
            for (int i = 0; i < BLOCK; i++) {
                check(m.block[2*i] == 0, "bank A stays covered");
                right += Math.abs(m.block[2*i+1]);
            }
        }
        check(right > 1, "bank B stays audible");
    }

    static void newSieveResponses() {
        SlabSieveLayout layout = SlabSieveLayout.initial(SlabSieveLayout.MEDIUM);
        for (SlabScreen.Response response : new SlabScreen.Response[] {SlabScreen.Response.MEMORY,
                     SlabScreen.Response.BANDS, SlabScreen.Response.TRANSIENT, SlabScreen.Response.BODY}) {
            SlabSieveFilter s = new SlabSieveFilter(RATE);
            check(s.prepare(new SlabScreen.Contact(0, 0, .1f, 1, layout, response, 53, 50, 50)),
                    "prepare " + response);
            double early = 0, late = 0;
            for (int i = 0; i < RATE; i++) {
                float x = (float) (.4 * Math.sin(2 * Math.PI * 1000 * i / RATE));
                boolean memory = response == SlabScreen.Response.MEMORY;
                float open = memory && i < 4800 ? 1 : 0;
                if (memory && open == 0)
                    x = 0;
                s.apply(x, -x, open);
                check(Float.isFinite(s.left) && Math.abs(s.left + s.right) < 1e-5,
                        "linked stereo " + response);
                if (open == 1)
                    check(s.left == x, "clear hole passes dry audio");
                if (i >= 4800 && i < 7200)
                    early += s.left * s.left;
                if (i >= RATE - 2400)
                    late += s.left * s.left;
            }
            if (response == SlabScreen.Response.MEMORY)
                check(early > 10 && late < early * .5, "covered path recalls and decays");
            if (response == SlabScreen.Response.BANDS)
                check(late > 2, "covered passbands are audible");
            if (response == SlabScreen.Response.BODY)
                check(late > 100, "steady body retained");
            if (response == SlabScreen.Response.TRANSIENT)
                check(late < early * .3, "steady tone loses its attack");
            s.clear();
            s.prepare(new SlabScreen.Contact(0, 0, .1f, 2, layout, response, 53));
            s.apply(0, 0, 0);
            check(s.left == 0 && s.right == 0, "no stored tail after clear");
        }
    }

    static double waveformDifference(NoutCorpus c, NoutSamplePatch a, NoutSamplePatch b, int cell) {
        Mixer first = new Mixer(c), second = new Mixer(c);
        first.set(0, cell, a, 0, 0);
        second.set(0, cell, b, 0, 0);
        double e = 0, delta = 0;
        for (int block = 0; block < 120; block++) {
            first.render();
            second.render();
            for (int i = 0; i < first.block.length; i++) {
                double x = first.block[i], d = x - second.block[i];
                e += x * x;
                delta += d * d;
            }
        }
        check(e > 1e-4, "non-silent " + a.engine.label);
        return delta / e;
    }

    static double trailsAfterCrossing(NoutCorpus c, int decay) {
        Mixer m = new Mixer(c);
        NoutSamplePatch p = defaults(Engine.PARTIAL_TRAILS).with(BLUR, 8).with(DECAY, decay);
        m.set(0, 0, p, 0, 0);
        for (int b = 0; b < 100; b++) m.render();
        m.set(0, 1, p, 0, 0);
        double old = 0, incoming = 0;
        for (int b = 0; b < 90; b++) {
            m.render();
            if (b < 60)
                continue;
            for (int i = 0; i < m.block.length; i += 2) {
                old += m.block[i] * m.block[i];
                incoming += m.block[i + 1] * m.block[i + 1];
            }
        }
        check(incoming > 1, "trails pick up the new plate");
        return old;
    }

    static void splices(NoutCorpus c) {
        int[] marks = c.landmarks.clone();
        try {
            for (Engine engine : new Engine[] {Engine.GRAINS, Engine.WEAVE})
                for (int mode = 1; mode <= 2; mode++) {
                    Arrays.fill(c.landmarks, -1);
                    c.landmarks[(mode - 1) * NoutCorpus.MARKERS] = RATE / 10;
                    NoutSamplePatch p = defaults(engine)
                                                .with(SPREAD, 0)
                                                .with(ORIGIN, 0)
                                                .with(SIZE, 500)
                                                .with(DENSITY, 1)
                                                .with(SPLICE, mode)
                                                .with(SPLICE_WAIT, 32)
                                                .with(CELL_FADE, 8);
                    Mixer m = new Mixer(c);
                    m.set(0, 0, p, 0, 0);
                    for (int i = 0; i < 10; i++) m.render();
                    m.set(0, 1, p, 0, 0);
                    for (int i = 0; i < 6; i++) {
                        m.render();
                        for (int f = 1; f < m.block.length; f += 2)
                            check(m.block[f] == 0, "waits before splice " + engine);
                    }
                    double next = 0;
                    for (int i = 0; i < 24; i++) {
                        m.render();
                        for (int f = 1; f < m.block.length; f += 2) next += Math.abs(m.block[f]);
                    }
                    check(next > .001, "bounded splice hands off " + engine);
                }
        } finally {
            System.arraycopy(marks, 0, c.landmarks, 0, marks.length);
        }
    }

    static void platePlayback(NoutCorpus c) {
        SlabPeriodMap map = c.periods[0];
        check(Math.abs(map.period(RATE) - 128) < 3, "375 Hz voiced-period estimate");
        check(map.crossings.length > 500, "rising crossing index");
        Mixer mixer = new Mixer(c);
        Engine[] engines = {Engine.PARTIAL_TRAILS, Engine.MOTION, Engine.WAVESETS, Engine.FORMANT,
                Engine.STOCHASTIC, Engine.GRAINS};
        for (int lane = 0; lane < engines.length; lane++)
            mixer.set(lane, lane % 3, defaults(engines[lane]).with(CELL_FADE, 35).with(SPLICE, 1), 0, 0);
        double energy = 0;
        for (int b = 0; b < 400; b++) {
            if (b % 17 == 0) {
                int lane = (b / 17) % engines.length;
                mixer.set(lane, (b / 17) % 3, mixer.targets.get(lane).patch, 0, 0);
            }
            mixer.render();
            for (float x : mixer.block) {
                check(Float.isFinite(x), "six mixed engines remain finite");
                energy += x * x;
            }
        }
        check(energy > 20, "six mixed engines audible");
        for (int lane = 0; lane < engines.length; lane++) mixer.targets.set(lane, null);
        for (int b = 0; b < 120; b++) mixer.render();
        for (float x : mixer.block) check(x == 0, "all six release");
    }

    static void spectralHeadroom(NoutCorpus c) {
        SlabSpectralPeaks peaks = new SlabSpectralPeaks(RATE);
        for (short value : c.freezes)
            check(Math.abs((int)value) <= Math.round(32767 * .94f), "positional freeze has PCM headroom");
        peaks.begin(BLOCK);
        for (int f = 0; f < BLOCK; f++) peaks.observe(f, .3f, -.15f);
        peaks.finish(BLOCK);
        for (float g : peaks.gain) check(g == 1, "quiet spectral material retains unity gain");
        peaks.begin(BLOCK);
        for (int voice = 0; voice < 6; voice++) peaks.observe(BLOCK/2, .75f, -.5f);
        peaks.finish(BLOCK);
        float lowest = peaks.gain[BLOCK/2];
        check(lowest * 4.5f <= .84001f && peaks.gain[BLOCK/2-2] < 1, "anticipate a shared bus peak");
        check(peaks.gain[BLOCK-1] > lowest && peaks.gain[BLOCK-1] < lowest + .04f, "smooth release");
        for (int b = 0; b < 200; b++) {
            peaks.begin(BLOCK);
            peaks.finish(BLOCK);
        }
        check(peaks.gain[BLOCK-1] > .999f, "gain recovers");
        Mixer single = new Mixer(c), several = new Mixer(c);
        NoutSamplePatch p = defaults(Engine.PRISM).with(TILT, -85);
        single.set(0, 0, p, 0, 0);
        for (int lane = 0; lane < 6; lane++) several.set(lane, 0, p, 0, 0);
        double independent = 0, limited = 0;
        for (int b = 0; b < 120; b++) {
            single.render();
            several.render();
            for (int f = 0; f < single.block.length; f++) {
                independent = Math.max(independent, 6 * Math.abs(single.block[f]));
                limited = Math.max(limited, Math.abs(several.block[f]));
            }
        }
        check(independent > .9 && limited <= .841 && limited > .65, "six coherent Prism paths share headroom");
    }

    static void detailedTime(NoutCorpus c) {
        NoutSamplePatch motion = defaults(Engine.MOTION).with(PACKET,1).with(MOTOR_RATE,12);
        check(waveformDifference(c,motion,motion.with(MOTOR_DEPTH,85).with(OUTER_RATE,23),2)>.03,
                "outer motor modulates open packets");
        check(waveformDifference(c,motion,motion.with(PACKET_DUTY,15),2)>.04, "duty changes packet length");
        NoutSamplePatch form = defaults(Engine.FORMANT);
        for (int id : new int[]{EPOCH_TUNE,EPOCH_ROUGH,EPOCH_SUB})
            check(waveformDifference(c,form,form.with(id,90),0)>.005, "audible epoch control " + id);
        NoutSamplePatch walk = defaults(Engine.STOCHASTIC).with(SEED,22).with(MOTION_SPAN,15);
        for (int id : new int[]{WALK_LAW,WALK_MEMORY,WALK_PULL})
            check(waveformDifference(c,walk,walk.with(id,id==WALK_LAW?2:80),2)>.02, "audible walk control " + id);

        // Unequal lengths and levels make order and stride distinguishable even within one cycle group.
        short[] pcm = new short[48000 * 2];
        int frame = 0, n = 0;
        while (frame < pcm.length / 2) {
            int period = 29 + (n * 37) % 121;
            for (int k = 0; k < period && frame < pcm.length / 2; k++,frame++) {
                short value = (short)((6000 + n % 7 * 2800) * Math.sin((k + .3)*2*Math.PI/period));
                pcm[2*frame] = value;
                pcm[2*frame+1] = (short)(value/2);
            }
            n++;
        }
        NoutCorpus waveSource = new NoutCorpus(new Object[]{pcm,new int[]{1,1,0,48000,0},new float[5],
                new short[1024]},false,false,false);
        NoutSamplePatch waves = defaults(Engine.WAVESETS).with(CYCLES,5).with(REPEATS,3);
        for (int id : new int[]{WAVE_ORDER,WAVE_ADVANCE,WAVE_PROCESS,WAVE_STRIDE})
            check(waveformDifference(waveSource,waves,waves.with(id,id==WAVE_STRIDE?4:1),0)>.03,
                    "audible cycle group control " + id);
    }

    static void profile(NoutCorpus c, boolean movingScreen) {
        Mixer m = new Mixer(c);
        Engine[] engines = {
                Engine.GRAINS, Engine.WEAVE, Engine.PULSAR, Engine.SAMPLE, Engine.PRISM, Engine.MORPH};
        for (int i = 0; i < engines.length; i++)
            m.set(i, i % 3,
                    defaults(engines[i])
                            .with(PITCH, i % 2 == 0 ? 24 : -12)
                            .with(PLAY, 2)
                            .with(DENSITY, 32)
                            .with(CELL_CLOCK, 1)
                            .with(CELL_FADE, 120)
                            .with(ORIGIN, 5),
                    0, 0);
        SlabSieveLayout fine = SlabSieveLayout.initial(SlabSieveLayout.SPACINGS - 1);
        long[] timings = new long[1600];
        for (int i = -2000; i < timings.length; i++) {
            if (i % 83 == 0) {
                int lane = Math.floorMod(i / 83, engines.length);
                NoutSamplePatch p = m.targets.get(lane).patch;
                m.set(lane, (m.targets.get(lane).cell + 1) % 3, p, 0, 0);
            }
            if (movingScreen && i % 4 == 0) {
                for (int lane = 0; lane < engines.length; lane++) {
                    float t = i * .01f + lane;
                    m.screens.set(lane, new SlabScreen.Contact((float)Math.sin(t) * .45f,
                            (float)Math.cos(t * 1.7f) * .3f, .06f, 0, fine, SlabScreen.Response.LOW, 53));
                }
            }
            long start = System.nanoTime();
            m.render();
            if (i >= 0)
                timings[i] = System.nanoTime() - start;
        }
        Arrays.sort(timings);
        System.out.printf(java.util.Locale.ROOT,
                "Six active paths, sieve %s, %d frames: median %.0f us, p95 %.0f us, p99 %.0f us, max %.0f us%n",
                movingScreen ? "moving low-pass Voronoi (120 cells)" : "off", BLOCK, timings[800] / 1e3, timings[1520] / 1e3, timings[1584] / 1e3, timings[1599] / 1e3);
    }
    public static void main(String[] args) {
        NoutCorpus c = field();
        pitch();
        analysis(c);
        edge(c);
        weave(c);
        pulse(c, 0, false, false);
        pulse(c, 150, false, false);
        pulse(c, 0, true, false);
        pulse(c, 0, false, true);
        sieveGeometry();
        sieveLayouts();
        editHeldSieve(c);
        sieveAudio(c);
        filterSieve(c);
        newSieveResponses();
        splices(c);
        check(trailsAfterCrossing(c,2400)>trailsAfterCrossing(c,50)*4,"partial decay survives plate crossing");
        NoutSamplePatch waves=defaults(Engine.WAVESETS).with(POSITION,45);
        check(waveformDifference(c,waves.with(REPEATS,1),waves.with(REPEATS,6),2)>.15,
                "repeated wavesets stretch the transition within a plate");
        NoutSamplePatch motion=defaults(Engine.MOTION);
        Mixer carry=new Mixer(c);
        NoutSamplePatch held=motion.with(CELL_CLOCK,1).with(MOTION_SPAN,400).with(CELL_FADE,12);
        carry.set(0,0,held,0,0);
        for (int b=0;b<12;b++) carry.render();
        carry.set(0,1,held,0,0);
        for (int b=0;b<8;b++) carry.render();
        double carried=0;
        for (int i=1;i<carry.block.length;i+=2) carried+=Math.abs(carry.block[i]);
        check(carried>.1,"Motion Continue carries an open window before the next packet");
        check(waveformDifference(c,motion,motion.with(PACKET,1),0)>.05,"Motion motor gates the read windows");
        NoutSamplePatch stochastic=defaults(Engine.STOCHASTIC).with(SEED,72);
        check(waveformDifference(c,stochastic,stochastic,0)<1e-10,"seeded deformation repeats");
        check(waveformDifference(c,stochastic,stochastic.with(TIME_DEFORM,0),0)>.05,"time deformation audible");
        NoutSamplePatch form=defaults(Engine.FORMANT);
        check(waveformDifference(c,form,form.with(FORM_SHIFT,7),0)>.05,"formant shift changes held vowel");
        check(waveformDifference(c,form,form.with(PITCH,7),0)>.05,"epoch pitch changes held vowel");
        spectralHeadroom(c);
        detailedTime(c);
        platePlayback(c);
        profile(c, false);
        profile(c, true);
        System.out.println(
                "PASS: clock and window handoffs, pitch filtering, adaptive frames, landmarks, freezes, edge modulation, all five Voronoi spacings, live hole editing, transient/body, bands and memory, bounded splices, six-path spectral peak limiting, TIME controls and mixed-path release");
    }
}
