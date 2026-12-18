package com.s3g.midixy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.Random;
import static com.s3g.midixy.NoutSamplePatch.*;
import java.util.concurrent.atomic.AtomicReferenceArray;

public final class NoutMaterialSmoke {
    private static File fixtures;

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        fixtures = new File(args[1]);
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
        sceneTransport(corpus);
        testTransforms(root,id);
        testGeneration(root);
        testExpanded(root);
        testRegions(root);
        testSimilarityNeighbors(root);
        testClipSlew();
        testClipSlots();
        testSieveScenes();
        testPlateScene();
        testLegacyEngines();
        testMorph(corpus, cell);
        testBankLoad();
        testSoundClipboard();
        testNewReaders(corpus, cell);
        testCellFade(corpus, cell);
        testTimedCellStreams(root);
        testEnvelopes(corpus, cell);
        testZeroSustain(corpus, cell);
        testPulsarControls();
        testBrowserSounds();
        testPlateField(corpus, cell);
        testFieldInput(corpus, false);
        testFieldInput(corpus, true);
        scene(id);
        System.out.println("PASS: WAV cue/folder analysis, material neighbors, 128 populated cells, 120 s inspection, distributed rests, time and spectral engines, release tails, four exclusive Control Clips, mixer automation, scene migration, clip slew, DRAW and polyphonic KEYS capture in both banks, 500 ms cell fades across all seven engines, amp and filter ADSR, Pulsar slider precision, six-path sound assignment and variation, Grain/Weave pairs, Prism Edges and Morph Carve, browser sounds, retired engine migration, Regions and Similarity, held DRAW border blends, audio-driven plate motion, frozen and legacy scenes");
    }

    private static void testTransforms(File root, String id) throws Exception {
        NoutCorpus source=NoutCorpus.read(root,id,4,new NoutAnalysis(12,120,45,600,2,false));
        int cell=0;
        while (!source.populated(cell)) cell++;
        int fragment=source.neighbor(cell,0);
        short[] original=source.pcm.clone();
        for (int mode : new int[]{NoutTransform.PVOC,NoutTransform.SINE}) {
            NoutTransform recipe=new NoutTransform(source,mode,false,200,0,12,100,10,true,null,NoutTransform.Normalize.OFF);
            NoutCorpus result=recipe.build(-1, ignored->{});
            for (int c=0;c<source.cells;c++)
                check(source.neighbor(c,0)==result.neighbor(c,0),"Keep Layout retains every anchor and rest");
            for (int f=0;f<source.count;f++) {
                check(result.length(f)==2*source.length(f),"stretch preserves each plate as one span");
                double input=zeroCrossRate(source,f), output=zeroCrossRate(result,f);
                check(Math.abs(output/input-1)<.09,"PVOC and Sine preserve pitch at double duration");
            }
            audio(result,cell,NoutSamplePatch.Engine.PRISM);
            NoutCorpus preview=recipe.build(cell,ignored->{});
            check(java.util.Arrays.equals(preview.pcm, java.util.Arrays.copyOfRange(result.pcm,
                    2*result.start(fragment),2*(result.start(fragment)+result.length(fragment)))),"audition matches field render");
            RoutSynth synth=new RoutSynth();
            synth.corpus=source; synth.geometry.update(synth);
            int[] notes=new int[41];
            for (int j=0;j<notes.length;j++) notes[j]=synth.noteAt(j/40f,.4f);
            synth.corpus=result;
            for (int j=0;j<notes.length;j++) check(synth.noteAt(j/40f,.4f)==notes[j],"same drawing crosses same plates");
        }
        short[] ir=new short[480*2];
        ir[0]=32767; ir[2*479+1]=32767;
        NoutTransform full=new NoutTransform(source,2,false,100,0,12,100,10,true,ir,NoutTransform.Normalize.OFF);
        NoutCorpus reverbed=full.build(-1,ignored->{});
        testTransformNormalize(root,source,cell);
        NoutCorpus trimmed=new NoutTransform(source,2,false,100,0,12,100,10,false,ir,NoutTransform.Normalize.OFF).build(cell,ignored->{});
        check(trimmed.length(0)==source.length(fragment),"trim ends on source boundary");
        for (int f=0;f<source.count;f++) {
            int length=source.length(f);
            check(reverbed.length(f)==length+479,"full tail stays with its plate");
            for (int j=0;j<length+479;j+=7) {
                int start=source.start(f), dest=2*(reverbed.start(f)+j);
                int left=j<length?original[2*(start+j)]:0;
                int right=j>=479?original[2*(start+j-479)+1]:0;
                check(Math.abs(reverbed.pcm[dest]-left)<4 && Math.abs(reverbed.pcm[dest+1]-right)<4,
                        "stereo impulse delay and overlap-add across block boundaries");
            }
        }
        NoutTransform families=new NoutTransform(source,2,true,100,0,16,90,10,true,ir,NoutTransform.Normalize.OFF);
        NoutCorpus grouped=families.build(-1,ignored->{});
        check(grouped.count==3*source.playableCells() && grouped.cells-grouped.count==2,"three relatives and original rest count");
        for (int f=0;f<grouped.count;f+=3) {
            boolean same=false;
            for (int s=0;s<source.count;s++) if (java.util.Arrays.equals(
                    java.util.Arrays.copyOfRange(source.pcm,2*source.start(s),2*(source.start(s)+source.length(s))),
                    java.util.Arrays.copyOfRange(grouped.pcm,2*grouped.start(f),2*(grouped.start(f)+grouped.length(f))))) same=true;
            check(same,"family dry plate is bit-identical");
            check(grouped.length(f+1)==grouped.length(f)+479 && grouped.length(f+2)==grouped.length(f)+479,"two wet relatives");
        }
        java.io.File from=new File(root,"project-a"), to=new File(root,"project-b");
        NoutCorpus.Source saved=NoutPlateFile.save(new File(from,"material"),"Test family",grouped);
        GestureEngine bank=new GestureEngine(0,new RoutPercussion.Clock()); bank.setSynth(true,0);
        bank.synth.materialId=saved.id;
        GestureScenes.Scene scene=new GestureScenes.Scene(bank.snapshot(),40,bank.snapshotGroupMotions(),bank.snapshotGroupBlends(),null,bank.synth);
        File bundle=new File(root,"roundtrip.noutproject");
        new RoutSceneLibrary(from).exportProject(bundle,scene,new GestureMidiMap(false,GestureMidiMap.defaults()),false,java.util.Collections.emptyList());
        try(java.io.FileInputStream in=new java.io.FileInputStream(bundle)) {
            RoutSceneLibrary.Project imported=new RoutSceneLibrary(to).importProject(in);
            check(imported.working.bank(0).synth.materialId.equals(saved.id),"project restores transformed material ID");
        }
        NoutCorpus restored=NoutCorpus.read(new File(to,"material"),saved.id,2,NoutAnalysis.LEGACY);
        check(restored.transformed && !restored.legacy && java.util.Arrays.equals(grouped.index,restored.index)
                && java.util.Arrays.equals(grouped.pcm,restored.pcm),"transferred cues, audio, rest map and neighbors survive cold reopen");
        full.cancelled=true;
        try { full.build(-1,ignored->{}); throw new AssertionError("cancel ignored"); }
        catch(java.io.InterruptedIOException expected) { }
        check(java.util.Arrays.equals(original,source.pcm),"cancel and build leave source intact");
        System.out.println("PASS: pitch-preserving Resynth, stereo convolution and trim/full tails, dry/wet audition, Keep Layout crossings, families, WAV and project transfer");
    }

    private static NoutTransform generate(NoutCorpus source, int method, boolean families,
                                          int motion, int amount, int seed, int contour, int... examples) {
        return new NoutTransform(source,method,families,180,20,12,100,100,true,null,
                NoutTransform.Normalize.FAMILY,
                new NoutTransform.Generation(motion,amount,seed,contour,examples));
    }

    private static short[] samples(NoutCorpus source, int fragment) {
        int start=source.start(fragment);
        return java.util.Arrays.copyOfRange(source.pcm,2*start,2*(start+source.length(fragment)));
    }

    private static double rms(short[] samples,int from,int to) {
        double sum=0;
        for(int i=from;i<to;i++) sum+=(double)samples[i]*samples[i];
        return Math.sqrt(sum/Math.max(1,to-from));
    }

    private static void testGeneration(File root) throws Exception {
        int frames=24000;
        short[] pcm=new short[4*frames];
        Random random=new Random(887);
        for(int i=0;i<frames;i++) {
            double angle=2*Math.PI*311*i/48000;
            pcm[2*i]=(short)(12000*Math.sin(angle)+2400*Math.sin(angle*2.7));
            pcm[2*i+1]=(short)(7800*Math.sin(angle+.7));
            double env=i<frames/2 ? 0 : 1;
            pcm[2*(frames+i)]=(short)(9000*env*(random.nextDouble()-.5));
            pcm[2*(frames+i)+1]=(short)(6500*env*Math.sin(3.5*angle));
        }
        int[] lengths={frames,frames}, anchors={0,-1,1};
        NoutCorpus source=NoutTransform.assemble(pcm,lengths,anchors,false,false,ignored->{});
        for (int method : new int[]{NoutTransform.BREED,NoutTransform.LEARN}) {
            NoutTransform gen=generate(source,method,true,1,100,42,0,0,1);
            NoutCorpus field=gen.build(-1,ignored->{});
            NoutCorpus preview=gen.build(0,ignored->{});
            short[] wet=samples(preview,preview.neighbor(0,0));
            check(java.util.Arrays.equals(wet,samples(field,2)),"family preview equals full field relative");
            check(java.util.Arrays.equals(samples(source,0),samples(field,0)),"dry family root exact");
            check(!java.util.Arrays.equals(samples(field,1),wet),"close relative differs from full treatment");
            check(!java.util.Arrays.equals(samples(source,0),wet) && rms(wet,0,wet.length)>100,
                    "non-silent generated stereo");
            double difference=0;
            for(int i=0;i<wet.length;i+=2) difference+=Math.abs(wet[i]-wet[i+1]);
            check(difference/frames>30,"stereo detail survives generation");
            NoutCorpus keep=generate(source,method,false,1,0,42,0,0,1).build(-1,ignored->{});
            check(java.util.Arrays.equals(source.pcm,keep.pcm) && keep.neighbor(1,0)==-1,"zero amount exact with rest");
            short[] changed=generate(source,method,false,1,100,43,0,0,1).build(0,ignored->{}).pcm;
            short[] repeat=generate(source,method,false,1,100,43,0,0,1).build(0,ignored->{}).pcm;
            check(java.util.Arrays.equals(repeat,changed) && !java.util.Arrays.equals(repeat,wet),"repeatable seed");
            if (method==NoutTransform.BREED) {
                check(rms(wet,wet.length/8,wet.length/3) < .12*rms(wet,wet.length*2/3,wet.length*7/8),
                        "donor silence and attack control synthesized body");
                check(rms(generate(source,method,false,-1,100,42,0).build(0,ignored->{}).pcm,
                        wet.length/8,wet.length/3)>100,"self motion follows body");
            } else {
                // Compare shape and training at the same gain setting, peak-normalized per result.
                short[] knock=generate(source,method,false,1,100,42,0,0,1).build(0,ignored->{}).pcm;
                short[] sustain=generate(source,method,false,1,100,42,1,0,1).build(0,ignored->{}).pcm;
                short[] rattle=generate(source,method,false,1,100,42,2,0,1).build(0,ignored->{}).pcm;
                check(!java.util.Arrays.equals(sustain,rattle) && !java.util.Arrays.equals(sustain,knock),
                        "activation contours change the sound");
                short[] single=generate(source,method,false,-1,100,42,0,0).build(0,ignored->{}).pcm;
                check(!java.util.Arrays.equals(single,knock),"training set changes generated material");
            }
            NoutCorpus.Source saved=NoutPlateFile.save(root,"Generated field "+method,field);
            NoutCorpus reopened=NoutCorpus.read(root,saved.id,0,NoutAnalysis.DEFAULT);
            check(java.util.Arrays.equals(field.pcm,reopened.pcm) && java.util.Arrays.equals(field.index,reopened.index),
                    "generated field survives WAV and cue reload");
            gen.cancelled=true;
            try { gen.build(0,ignored->{}); throw new AssertionError("cancelled generation"); }
            catch(java.io.InterruptedIOException expected) { }
        }
        int longFrames=96000;
        short[] sparse=new short[2*longFrames];
        for(int j=0;j<250;j++)
            sparse[2*(35000+j)]=sparse[2*(35000+j)+1]=(short)(20000*Math.sin(j*.08));
        NoutCorpus struck=NoutTransform.assemble(sparse,new int[]{longFrames},new int[]{0},false,false,ignored->{});
        short[] held=generate(struck,NoutTransform.LEARN,false,-1,100,6,1,0).build(0,ignored->{}).pcm;
        check(rms(held,held.length/2,held.length*3/4)>200,"learn a brief off-grid strike and sustain it");
        System.out.println("PASS: Breed motion and self, NMF training sets and contours, repeatable stereo renders, preview, family gains, rests, cancellation and generated WAV reload");
    }

    private static int platePeak(NoutCorpus corpus, int fragment) {
        int peak = 0;
        int end = 2 * (corpus.start(fragment) + corpus.length(fragment));
        for (int i = 2 * corpus.start(fragment); i < end; i++)
            peak = Math.max(peak, Math.abs((int)corpus.pcm[i]));
        return peak;
    }

    private static void testTransformNormalize(File root, NoutCorpus tones, int cell) throws Exception {
        final int target = (int)Math.round(32768 * Math.pow(10, -.05));
        for (int method : new int[]{NoutTransform.PVOC, NoutTransform.SINE}) {
            NoutTransform recipe = new NoutTransform(tones, method, false, 180, 40, 6, 100, 1,
                    false, null, NoutTransform.Normalize.PLATE);
            NoutCorpus wet = recipe.build(cell, ignored -> {});
            check(platePeak(wet,0) == target, "Resynth stereo peak reaches -1 dBFS");
        }

        // An impulse at the very end makes the full wet peak land in the convolution tail.
        short[] audio = new short[512];
        audio[510] = 8192; audio[511] = -4096;
        NoutCorpus source = NoutTransform.assemble(audio, new int[]{256}, new int[]{0}, false, false, ignored -> {});
        short[] ir = new short[32];
        ir[30] = 256; ir[31] = 128;
        NoutTransform solo = new NoutTransform(source,2,true,100,0,16,100,1,true,ir,NoutTransform.Normalize.PLATE);
        NoutCorpus byPlate = solo.build(-1, ignored -> {});
        NoutCorpus linked = new NoutTransform(source,2,true,100,0,16,100,1,true,ir,
                NoutTransform.Normalize.FAMILY).build(-1, ignored -> {});
        NoutCorpus raw = new NoutTransform(source,2,true,100,0,16,100,1,true,ir,
                NoutTransform.Normalize.OFF).build(-1, ignored -> {});
        check(platePeak(raw,2) == 64, "quiet convolution stays at render level with Normalize Off");
        check(platePeak(byPlate,1) == target && platePeak(byPlate,2) == target,
                "partial dry/wet mix and full convolution each reach target");
        check(platePeak(linked,1) == target && Math.abs(platePeak(linked,2)
                - target * (platePeak(raw,2)/(double)platePeak(raw,1))) < 1,
                "one family gain measured after mixing preserves relative level");
        check(java.util.Arrays.equals(audio,java.util.Arrays.copyOf(byPlate.pcm,audio.length))
                && java.util.Arrays.equals(audio,java.util.Arrays.copyOf(linked.pcm,audio.length)),
                "dry family reference stays sample-identical at its recorded level");
        int tail = 2*(byPlate.start(2)+byPlate.length(2)-1);
        check(byPlate.pcm[tail] == target && Math.abs(byPlate.pcm[tail+1] + target*.25) < 1,
                "both stereo channels share gain, polarity intact, tail peak included");
        for (NoutTransform.Normalize setting : NoutTransform.Normalize.values()) {
            NoutTransform recipe = new NoutTransform(source,2,true,100,0,16,100,1,true,ir,setting);
            NoutCorpus wet = recipe.build(0, ignored -> {});
            NoutCorpus field = setting==NoutTransform.Normalize.OFF ? raw
                    : setting==NoutTransform.Normalize.FAMILY ? linked : byPlate;
            int f=wet.neighbor(0,0);
            check(java.util.Arrays.equals(java.util.Arrays.copyOfRange(wet.pcm,2*wet.start(f),2*(wet.start(f)+wet.length(f))),
                    java.util.Arrays.copyOfRange(field.pcm,2*field.start(2),2*(field.start(2)+field.length(2)))),
                    "Wet auditions the exact Build Families result at each normalization setting");
        }
        NoutCorpus.Source saved=NoutPlateFile.save(root,"Normalized",byPlate);
        NoutCorpus loaded=NoutCorpus.read(root,saved.id,0,NoutAnalysis.DEFAULT);
        check(java.util.Arrays.equals(loaded.pcm,byPlate.pcm),"normalized output survives WAV save and recall");
        NoutCorpus dry=new NoutTransform(source,2,false,100,0,16,0,1,true,ir,
                NoutTransform.Normalize.PLATE).build(-1,ignored->{});
        check(java.util.Arrays.equals(audio,dry.pcm),"zero wet preserves original gain");
        ir[30]=1; ir[31]=0;
        NoutCorpus residue=new NoutTransform(source,2,false,100,0,16,100,1,true,ir,
                NoutTransform.Normalize.PLATE).build(-1,ignored->{});
        check(platePeak(residue,0)==0,"sub-LSB convolution residue is not amplified");
        System.out.println("PASS: output normalization in PVOC, Sine and Convolve, linked family gain, stereo tails, preview and WAV levels");
    }

    private static double zeroCrossRate(NoutCorpus c,int f) {
        int length=c.length(f), offset=c.start(f), changes=0;
        for (int i=length/4;i<3*length/4;i++)
            if (c.pcm[2*(offset+i)]<=0 && c.pcm[2*(offset+i+1)]>0) changes++;
        return changes/(double)(length/2);
    }

    private static void testFieldInput(NoutCorpus corpus, boolean spectral) {
        GestureEngine bank = new GestureEngine(0);
        bank.setSynth(true, 0);
        RoutSynth material = bank.synth;
        material.spectralMode = spectral;
        material.corpus = corpus;
        material.geometry.update(material);
        float[] x = material.geometry.siteX, y = material.geometry.siteY;
        int first = 0;
        while (!corpus.populated(first)) first++;
        int second = first + 1;
        while (!corpus.populated(second)) second++;
        GestureEngine.Lane drawn = bank.begin(0, true, 100, x[first], y[first], .7f);
        check(!material.keyboard && bank.synthNote(drawn) == material.note(first), "DRAW starts on the touched cell");
        bank.move(drawn, 200, x[second], y[second], .7f);
        check(bank.synthNote(drawn) == material.note(second), "DRAW follows a crossing");
        bank.end(drawn, 300, true);

        material.keyboard = true;
        GestureEngine.Lane a = bank.beginSynthKey(1, 0, true, 500, x[first], y[first], .7f);
        GestureEngine.Lane b = bank.beginSynthKey(1, 1, true, 550, x[second], y[second], .7f);
        check(a != null && b != null && a != b && a != drawn && b != drawn, "KEYS allocates two empty paths");
        bank.move(a, 580, x[second], y[second], .9f);
        check(bank.synthNote(a) == material.note(first) && bank.synthNote(b) == material.note(second),
                "each held key keeps its struck fragment");
        bank.end(a, 600, true);
        check(bank.synthNote(a) == RoutSynth.REST && bank.synthNote(b) == material.note(second),
                "lifting one key releases only its voice");
        bank.end(b, 700, true);
        bank.finishSynthKeys(800, true);
        material.keyboard = false;
        bank.updatePlayback(a, 875);
        bank.updatePlayback(b, 875);
        check(bank.synthNote(a) == material.note(first) && bank.synthNote(b) == material.note(second),
                "captured chord plays after returning to DRAW");
        bank.updatePlayback(a, 950);
        bank.updatePlayback(b, 950);
        check(bank.synthNote(a) == RoutSynth.REST && bank.synthNote(b) == material.note(second)
                && drawn.keys == null && drawn.playing, "key durations and the original drawn loop survive");
    }

    private static void testPulsarControls() {
        for (int parameter : new int[]{NoutSamplePatch.PULSE_RATE, NoutSamplePatch.FORM,
                NoutSamplePatch.DENSITY, NoutSamplePatch.SIZE}) {
            NoutEnginePages.LowRange scale = NoutEnginePages.lowRange(NoutSamplePatch.Engine.PULSAR, parameter);
            NoutSamplePatch.Control control = NoutSamplePatch.CONTROLS[parameter];
            int last = control.min;
            check(scale.valueAt(0) == last && scale.valueAt(NoutEnginePages.LowRange.TRAVEL) == control.max, control.label + " range");
            for (int i = 0; i <= NoutEnginePages.LowRange.TRAVEL; i++) {
                int value = scale.valueAt(i);
                check(value >= last && scale.valueAt(scale.positionOf(value)) == value, control.label + " slider recall");
                last = value;
            }
            check(NoutEnginePages.lowRange(NoutSamplePatch.Engine.GRAINS, parameter) == null, "Pulsar curve scope");
        }
        NoutEnginePages.LowRange rate = NoutEnginePages.lowRange(NoutSamplePatch.Engine.PULSAR, NoutSamplePatch.PULSE_RATE);
        for (int tenthHz = 0; tenthHz <= 100; tenthHz++) {
            check(rate.valueAt(rate.positionOf(tenthHz)) == tenthHz, "Pulsar 0.1 Hz steps through 10 Hz");
        }
        check(rate.positionOf(100) >= 450, "slow pulse rates occupy nearly half the rail");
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
        check(Math.hypot((g.siteX[cell] - homeX) * bank.aspect, g.siteY[cell] - homeY) > .24 * g.spacing[cell],
                "audio drives visible plate travel");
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

    private static void testRegions(File root) throws Exception {
        String id = "f6000000-0000-0000-0000-000000000013";
        File directory = new File(root, id);
        Files.createDirectories(directory.toPath());
        File wav = new File(directory, "00.wav");
        int rate = NoutCorpus.RATE;
        NoutAnalysis regions = new NoutAnalysis(128, 120, 45, 600, 0, false, true);
        wave(wav, 250, 1, 6 * rate, 0);
        NoutCorpus sustained = NoutCorpus.read(root, id, 4, regions);
        check(sustained.count == 1 && sustained.length(0) == 6 * rate, "six-second unmarked tone held as one complete region");
        NoutCorpus hits = NoutCorpus.read(root, id, 0, NoutAnalysis.DEFAULT);
        check(hits.count >= 10 && hits.length(0) < rate, "Hits retains its rhythmic cuts");

        wave(wav, 180, 2, 3 * rate, 0);
        NoutCorpus marked = NoutCorpus.read(root, id, 2, regions);
        check(marked.count == 2 && marked.length(0) == 3 * rate && marked.length(1) == 3 * rate,
                "both marked regions keep their entire source ranges");
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(wav, "rw")) {
            file.seek(36);
            file.writeBytes("JUNK"); // Same audio, so the boundary now has to be detected.
        }
        NoutCorpus change = NoutCorpus.read(root, id, 4, regions);
        check(change.count == 2 && Math.abs(change.length(0) - 3 * rate) < rate / 4, "sustained timbre change detected without cues");
        NoutCorpus cached = NoutCorpus.read(root, id, 4, regions);
        check(java.util.Arrays.equals(change.index, cached.index) && cached.length(1) > 2 * rate, "Regions cache reopens with identical assignments");

        GestureEngine bank = new GestureEngine();
        bank.setSynth(true, 0);
        RoutSynth synth = bank.synth;
        synth.corpus = change;
        synth.analysis = regions;
        synth.materialSort = 4;
        synth.blendCrossings = true;
        synth.geometry.update(synth);
        float ax = synth.geometry.siteX[0], ay = synth.geometry.siteY[0];
        float bx = synth.geometry.siteX[1], by = synth.geometry.siteY[1];
        float mx = (ax + bx) / 2, my = (ay + by) / 2;
        GestureEngine.Lane lane = bank.begin(0, true, 1, mx, my, .8f);
        int contact = bank.drawCrossing(lane, bank.synthNote(lane) - RoutSynth.FIRST_CELL);
        check(RoutSynthGeometry.crossingShare(contact) >= .499f && synth.geometry.crossing(0, ax, ay) == 0,
                "DRAW blends at the border and isolates the cell center");
        int held = bank.synthNote(lane) - RoutSynth.FIRST_CELL;
        synth.blendCrossings = false;
        check(bank.drawCrossing(lane, held) == 0 && bank.drawCrossing(lane, held, true) == contact,
                "Strike measures Morph edge distance without blending the two cells");
        synth.blendCrossings = true;
        synth.drift.x[held] = .55f;
        synth.drift.revision++;
        check(bank.drawCrossing(lane, held) == contact, "Drift keeps a stationary DRAW mixture stable");
        synth.drift.home();
        bank.end(lane, 120, false);
        synth.keyboard = true;
        lane = bank.beginSynthKey(1, 1, false, 130, mx, my, .8f);
        check(lane != null && bank.drawCrossing(lane, bank.synthNote(lane) - RoutSynth.FIRST_CELL) == 0,
                "KEYS at the same border is an individual strike");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        GestureScenes.write(new DataOutputStream(bytes), new GestureScenes.Scene(bank.snapshot(), 40,
                bank.snapshotGroupMotions(), bank.snapshotGroupBlends(), null, synth));
        RoutSynth restored = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))).synth;
        check(bytes.toByteArray()[7] == 45 && restored.analysis.regions && restored.blendCrossings && restored.materialSort == 4,
                "scene recalls analysis, assignment order and physical crossing behavior");
    }

    private static void testSimilarityNeighbors(File root) throws Exception {
        String id = "f6000000-0000-0000-0000-000000000014";
        File directory = new File(root, id);
        Files.createDirectories(directory.toPath());
        int fragments = 16, length = 6000;
        File wav = new File(directory, "00.wav");
        wave(wav, 120, fragments, length, 0);
        try (java.io.RandomAccessFile file = new java.io.RandomAccessFile(wav, "rw")) {
            file.seek(file.length() - fragments * length * 4L);
            for (int f = 0; f < fragments; f++) for (int i = 0; i < length; i++) {
                double hz = f % 2 == 0 ? 160 : 2000;
                short value = Short.reverseBytes((short)(15000 * Math.sin(2 * Math.PI * hz * i / NoutCorpus.RATE)));
                file.writeShort(value);
                file.writeShort(value);
            }
        }
        int source = unlikeNeighbors(NoutCorpus.read(root, id, 3, NoutAnalysis.DEFAULT));
        int similar = unlikeNeighbors(NoutCorpus.read(root, id, 4, NoutAnalysis.DEFAULT));
        check(source > 0 && similar < .65 * source, "similarity reduces shared edges between dissimilar recordings");
    }

    private static int unlikeNeighbors(NoutCorpus corpus) {
        RoutSynth field = new RoutSynth();
        field.corpus = corpus;
        field.geometry.update(field);
        int changes = 0;
        for (int row = 0; row < 60; row++) for (int col = 0; col < 100; col++) {
            float x = (col + .5f) / 101, y = (row + .5f) / 61;
            int cell = field.geometry.cellAt(x, y);
            int horizontal = field.geometry.cellAt(x + 1f / 101, y);
            int vertical = field.geometry.cellAt(x, y + 1f / 61);
            int family = corpus.neighbor(cell, 0) % 2;
            if (corpus.neighbor(horizontal, 0) % 2 != family) changes++;
            if (corpus.neighbor(vertical, 0) % 2 != family) changes++;
        }
        return changes;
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
        NoutParameterClip clip = bank.clips.current();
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

    private static void testClipSlots() throws Exception {
        GestureEngine first = new GestureEngine();
        first.setSynth(true, 1000);
        RoutSynth synth = first.synth;
        synth.setSamplePatch(0, NoutSamplePatch.GRAIN);
        int pitch = NoutSamplePatch.PITCH;
        synth.clips.current().record(pitch, 0, 0, 12, true);
        synth.selectClip(1, 2000);
        check(synth.clipTick(2000) == 0 && synth.playingPatch(0, 2000, false).ratio == 1,
                "selected empty clip restores base sound");
        synth.clips.current().length = 8000;
        synth.clips.current().slewMs = 90;
        int level = NoutParameterClip.mixKey(0, RoutSynth.Mix.LEVEL.ordinal());
        int ensemble = NoutParameterClip.mixKey(0, NoutParameterClip.ENSEMBLE);
        synth.clips.current().record(level, 0, 100, 25, true);
        synth.clips.current().record(ensemble, 0, 0, 72, true);
        RoutModulationMixer mixer = new RoutModulationMixer();
        GestureEngine[] banks = {first};
        mixer.update(banks, java.util.Collections.emptyList(), java.util.Collections.emptyMap(), 2280);
        RoutPercussion.Route route = mixer.synthRoute(0, 0, synth.routes[0]);
        check(Math.abs(route.left - .25 * Math.sqrt(.5)) < .00001 && Math.abs(route.ensemble - .72) < .00001,
                "selected clip drives the stereo route and send");
        synth.pauseClip(2400);
        synth.selectClip(3, 2700);
        check(synth.clipTick(3300) == 0, "selection while paused holds first frame");
        synth.resumeClip(3600);
        check(synth.clipTick(3700) > 0, "resumed selected slot runs");
        mixer.update(banks, java.util.Collections.emptyList(), java.util.Collections.emptyMap(), 3700);
        check(mixer.synthRoute(0, 0, synth.routes[0]) == synth.routes[0], "old mixer curve stops on slot change");
        synth.selectClip(0, 4000);
        check(synth.playingPatch(0, 4000, false).ratio == 2, "first slot retained engine curve");
        synth.clips.playing = false;
        synth.selectClip(1, 4200);
        check(!synth.clips.playing, "changing slot preserves stopped transport");
        synth.clips.slots[2].length = 1200;
        synth.clips.slots[3].record(pitch, 0, 0, -12, true);
        synth.setSamplePatch(5, NoutSamplePatch.defaults(NoutSamplePatch.Engine.PULSAR).with(NoutSamplePatch.CELL_CLOCK, 1));
        int clock = 5 * NoutParameterClip.STRIDE + NoutSamplePatch.CELL_CLOCK;
        synth.clips.slots[3].record(clock, 64, 0, 1, true);
        GestureScenes.Scene authored = new GestureScenes.Scene(first.snapshot(), 40, first.snapshotGroupMotions(),
                first.snapshotGroupBlends(), null, synth);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        GestureScenes.write(new DataOutputStream(bytes), authored);
        check(bytes.toByteArray()[7] == 45, "scene stores all four slots and sound assignments");
        GestureScenes.Scene loaded = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check(authored.sameEdit(loaded) && loaded.synth.clips.selected == 1 && !loaded.synth.clips.playing,
                "all four clips, their timings and selection survive recall");
        check(loaded.synth.samplePatch(5).continueClock() && loaded.synth.clips.slots[3].value(clock, 64, 0) == 1,
                "sixth-path clock assignment and automation survive recall");
        RoutSynth copy = new RoutSynth();
        copy.applySettings(loaded.synth);
        copy.clips.current().clear();
        check(!loaded.synth.clips.current().lanes.isEmpty() && !copy.clips.slots[3].lanes.isEmpty(),
                "clearing a copied bank affects only its selected slot");
        synth.clips.playing = false;
        synth.selectClip(0, 5000);
        for (int i = 1; i < NoutClipBank.SLOTS; i++) synth.clips.slots[i] = new NoutParameterClip();
        GestureScenes.Scene single = new GestureScenes.Scene(first.snapshot(), 40, first.snapshotGroupMotions(),
                first.snapshotGroupBlends(), null, synth);
        bytes.reset();
        GestureScenes.write(new DataOutputStream(bytes), single);
        check(bytes.toByteArray()[7] == 45, "single bank clip stores assignments too");
        for (int version : new int[]{41, 42}) {
            try (DataInputStream in = new DataInputStream(Files.newInputStream(new File(fixtures, "v" + version + ".scene").toPath()))) {
                RoutSynth legacy = GestureScenes.read(in).synth;
                check(legacy.soundAssigned(0) && !legacy.soundAssigned(1), "infer older authored sounds without consuming fresh paths");
                check(legacy.clips.slots[0].lanes.containsKey(pitch), "retain legacy automation");
                if (version == 42) check(legacy.clips.selected == 1 && !legacy.clips.slots[3].lanes.isEmpty(), "retain legacy four clips");
            }
        }
        GestureScenes.Scene migrated = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check(single.sameEdit(migrated) && migrated.synth.clips.selected == 0
                && migrated.synth.clips.slots[1].lanes.isEmpty(), "old bank clip opens in slot one");
    }

    private static void testPlateScene() throws Exception {
        GestureEngine bank=new GestureEngine(); bank.setSynth(true,0);
        RoutSynth s=bank.synth;
        s.screen.response=SlabScreen.Response.MEMORY; s.screen.amount=21; s.screen.shape=79;
        s.setSamplePatch(4,defaults(Engine.FORMANT).with(FORM_SHIFT,11));
        s.spectralMode=true; s.setSamplePatch(2,defaults(Engine.PARTIAL_TRAILS).with(MATCH,8)); s.spectralMode=false;
        int key=4*NoutParameterClip.STRIDE+FORM_SHIFT;
        s.clips.slots[2].record(key,105,11,-5,true);
        GestureScenes.Scene scene=new GestureScenes.Scene(bank.snapshot(),40,bank.snapshotGroupMotions(),
                bank.snapshotGroupBlends(),null,s);
        ByteArrayOutputStream out=new ByteArrayOutputStream(); GestureScenes.write(new DataOutputStream(out),scene);
        check(out.toByteArray()[7]==50,"extended engines use scene v50");
        GestureScenes.Scene recalled=GestureScenes.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        check(scene.sameEdit(recalled) && recalled.synth.clips.slots[2].value(key,105,0)==-5,"engine, sieve, clip and lane recall together");
        s.setSamplePatch(4, s.samplePatch(4).with(EPOCH_SUB, 65));
        int extended = 5*NoutParameterClip.STRIDE + WALK_MEMORY;
        s.clips.slots[3].record(extended, 120, 20, 77, true);
        scene = new GestureScenes.Scene(bank.snapshot(),40,bank.snapshotGroupMotions(),bank.snapshotGroupBlends(),null,s);
        out.reset();
        GestureScenes.write(new DataOutputStream(out),scene);
        check(out.toByteArray()[7] == 51, "new controls select extended stride");
        recalled = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        check(scene.sameEdit(recalled) && recalled.synth.clips.slots[3].value(extended,120,0)==77,
                "new controls and clips recall on the original paths");
    }

    private static void testSieveScenes() throws Exception {
        GestureScenes.Scene[] scenes = new GestureScenes.Scene[GestureEngine.MIDI_BANKS];
        for (int i = 0; i < scenes.length; i++) {
            GestureEngine bank = new GestureEngine();
            bank.setSynth(true, 0);
            if (i == 1 || i == 2) {
                SlabScreen screen = bank.synth.screen;
                screen.enabled = i == 1;
                screen.place(.72f, .23f, -84);
                screen.opening = 27;
            }
            scenes[i] = new GestureScenes.Scene(bank.snapshot(), 40, bank.snapshotGroupMotions(),
                    bank.snapshotGroupBlends(), null, bank.synth);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GestureScenes.Scene saved = GestureScenes.Scene.withBanks(scenes, 2);
        GestureScenes.write(new DataOutputStream(out), saved);
        check(out.toByteArray()[7] == 48, "sieve stored in a later bank selects scene version 48");
        GestureScenes.Scene recovered = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        check(saved.sameEdit(recovered), "all bank settings round-trip");
        for (int i = 0; i < scenes.length; i++)
            check(scenes[i].synth.screen.same(recovered.bank(i).synth.screen), "each bank retains its own sieve");
        out.reset();
        GestureScenes.write(new DataOutputStream(out), scenes[0]);
        check(out.toByteArray()[7] == 45, "default sieve preserves previous scene layout");
        check(GestureScenes.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())))
                .synth.screen.atDefault(), "older scenes start with sieve off");

        // test.20 saved each regular/Voronoi grid using a long mask followed by the cell sizes.
        out.reset();
        DataOutputStream old = new DataOutputStream(out);
        old.writeByte(2); old.writeByte(0); old.writeShort((1 << 3) | (1 << 6) | (1 << 8));
        for (int slot : new int[]{3, 6, 8}) {
            int count = slot == 8 ? 45 : 15;
            old.writeLong(((1L << count) - 1) ^ (1L << 4));
            for (int i = 0; i < count; i++) old.writeByte(i == 4 ? (slot == 3 ? 70 : 135) : 100);
        }
        SlabScreen migrated = new SlabScreen();
        migrated.readLegacyLayout(new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        check(migrated.spacing() == 0 && !migrated.layout().open(4) && migrated.layout().size(4) == 70,
                "active old staggered grid wins at its own spacing");
        migrated.select(2);
        check(!migrated.layout().open(4) && migrated.layout().size(4) == 135, "other old Voronoi edits survive");
        migrated.readLegacyLayout(new DataInputStream(new ByteArrayInputStream(new byte[]{1,1,0,0})));
        check(migrated.layout().open(1), "unedited square grids carry their open cells forward");
        SlabScreen authored = scenes[2].synth.screen;
        authored.select(4);
        authored.resize(118, 150);
        authored.toggle(118);
        authored.select(0);
        authored.resize(6, 30);
        authored.select(1);
        // Preserve the grid edits even if a bank returns to Medium before saving.
        saved = GestureScenes.Scene.withBanks(scenes, 0);
        out.reset();
        GestureScenes.write(new DataOutputStream(out), saved);
        check(out.toByteArray()[7] == 48, "saved edits opt into v48 even at default spacing");
        recovered = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        check(saved.sameEdit(recovered), "v48 independent banks and inactive grids round trip");
        check(recovered.bank(2).synth.screen.response == SlabScreen.Response.AMP, "v48 retains amplitude gating");
        authored.response = SlabScreen.Response.HIGH;
        authored.cutoff = 81;
        saved = GestureScenes.Scene.withBanks(scenes, 0);
        out.reset();
        GestureScenes.write(new DataOutputStream(out), saved);
        check(out.toByteArray()[7] == 49, "a filter in a later disabled bank selects v49");
        recovered = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray())));
        check(saved.sameEdit(recovered) && recovered.bank(2).synth.screen.cutoff == 81
                && recovered.bank(2).synth.screen.response == SlabScreen.Response.HIGH, "saved filter settings round trip");
        SlabScreen recall = recovered.bank(2).synth.screen;
        recall.select(0);
        check(recall.layout().size(6) == 30, "Voronoi coarse remembers hole size");
        recall.select(4);
        check(!recall.layout().open(118) && recall.layout().size(118) == 150, "closed hole retains size");
        SlabScreen duplicate = new SlabScreen();
        duplicate.copyFrom(recall);
        duplicate.toggle(118);
        check(!recall.layout().open(118) && !duplicate.same(recall), "edits to a copied bank are isolated");
        recall.select(1);
        check(recall.layout().size(4) == 100 && recall.layout().open(4), "spacings are independent");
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
        NoutClipBank legacy = new NoutClipBank();
        legacy.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), NoutSamplePatch.EXTENDED_PARAMETERS, true, false, false);
        NoutParameterClip converted = legacy.current();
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

    private static void testBankLoad() throws Exception {
        GestureEngine bank = new GestureEngine();
        bank.setSynth(true, 0);
        GestureEngine.Lane drawn = bank.begin(2, true, 10, .3f, .4f, .7f);
        bank.end(drawn, 140, true);
        check(!bank.synth.soundAssigned(2), "recorded gestures alone keep a path eligible");
        RoutSynth synth = bank.synth;
        NoutSamplePatch defaults = NoutSamplePatch.SAMPLE;
        SlabSoundLoad.single(synth, defaults, 0).apply(synth);
        check(synth.soundAssigned(0), "explicitly loading factory defaults protects a path");
        SlabSoundLoad fill = new SlabSoundLoad(synth, NoutSamplePatch.GRAIN, 1, true, 75);
        check(fill.count == 5 && fill.targets[0] == null && fill.targets[1].same(NoutSamplePatch.GRAIN), "fill eligibility and reference");
        fill.apply(synth);
        check(!synth.samplePatch(5).same(synth.samplePatch(1)), "variation gives paths different timbres");
        check(new SlabSoundLoad(synth, defaults, 0, true, 0).count == 0, "full bank unchanged");
        new SlabSoundLoad(synth, defaults, 0, false, 0).apply(synth);
        for (int lane = 0; lane < GestureEngine.LANES; lane++) check(defaults.same(synth.samplePatch(lane)), "identical bank load");
        synth.spectralMode = true;
        check(!synth.soundAssigned(0), "assignments are per domain");
        synth.setSamplePatch(5, NoutSamplePatch.PRISM);
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        GestureScenes.write(new DataOutputStream(encoded), new GestureScenes.Scene(bank.snapshot(), 40,
                bank.snapshotGroupMotions(), bank.snapshotGroupBlends(), null, synth));
        RoutSynth recalled = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(encoded.toByteArray()))).synth;
        check(recalled.soundAssigned(5) && !recalled.soundAssigned(0), "explicit spectral default survives saving");
        recalled.spectralMode = false;
        check(new SlabSoundLoad(recalled, defaults, 0, true, 0).count == 0, "explicit time defaults survive saving");
    }

    private static void testSoundClipboard() {
        GestureEngine source = new GestureEngine(), destination = new GestureEngine();
        source.setSynth(true, 0);
        destination.setSynth(true, 0);
        GestureEngine.Lane drawing = destination.begin(1, true, 10, .3f, .4f, .8f);
        destination.end(drawing, 400, true);
        long length = drawing.duration;
        RoutPercussion.Route route = destination.synth.routes[1];
        NoutParameterClip clip = destination.synth.clips.current();
        int key = NoutParameterClip.STRIDE + PITCH;
        clip.record(key, 32, 0, 5, true);
        for (Engine[] domain : new Engine[][] {TIME, SPECTRAL}) {
            for (Engine engine : domain) {
                source.synth.spectralMode = destination.synth.spectralMode = engine.spectral();
                NoutSamplePatch original = defaults(engine).with(AMP_RELEASE, 140).with(FILTER_PEAK, 0)
                        .with(ORIGIN, 5).with(CELL_CLOCK, 1).with(PULSE_RATE, 0).with(SEED, 18);
                source.synth.setSamplePatch(0, original);
                RoutClipboard.Sound copy = new RoutClipboard.Sound("A:P1", source, 0);
                source.synth.setSamplePatch(0, original.with(PITCH, -17));
                check(copy.canPaste(destination), "matching clipboard domain");
                check(copy.variation(new Random(1), 0) == original, "exact copy keeps the captured sound");
                copy.paste(destination, 1, copy.sample);
                check(destination.synth.samplePatch(1).same(original) && !copy.changes(destination, 1, original),
                        "exact repeat is a no-op");
                NoutSamplePatch varied = copy.variation(new Random(123), 8);
                check(!varied.same(original) && varied.engine == engine, "variation preserves engine and changes sliders");
                check(!varied.same(copy.variation(new Random(321), 8)), "another paste makes another variation");
                for (int p = 0; p < PARAMETERS; p++) {
                    Control c = CONTROLS[p];
                    if (c.discrete()) check(original.values[p] == varied.values[p], "retained choice: " + c.label);
                    check(varied.values[p] >= c.min && varied.values[p] <= c.max, "legal slider value");
                }
                check(varied.values[CELL_FADE] == 0 && varied.values[FILTER_PEAK] == 0
                        && varied.values[FILTER_CUTOFF] == 20000 && varied.values[PULSE_RATE] == 0
                        && varied.values[FREEZE_POSITION] == -1, "special slider endpoints are retained");
                if (engine != Engine.PARTIAL_TRAILS) check(varied.values[DECAY] == original.values[DECAY], "hidden accumulate decay is retained");
                copy.paste(destination, 1, varied);
                check(destination.synth.samplePatch(1).same(varied) && copy.sample.same(original),
                        "variation can be pasted without modifying the clipboard");
                check(copy.variation(new Random(123), 8).same(varied), "repeat variations start from captured sound");
                check(destination.synth.routes[1] == route && drawing.duration == length && clip.value(key, 32, 0) == 5,
                        "sound paste preserves destination mix, gesture and clip");
                destination.synth.spectralMode = !engine.spectral();
                check(!copy.canPaste(destination), "incompatible destination refused");
            }
        }
        System.out.println("PASS: exact and varied sound clipboard across both engine banks, snapshots, domain and lane isolation");
    }

    private static void testNewReaders(NoutCorpus corpus, int cell) {
        RoutSynth synth = new RoutSynth();
        synth.corpus = corpus;
        NoutSamplePatch paired = NoutSamplePatch.GRAIN.with(NoutSamplePatch.ORIGIN, 4).with(NoutSamplePatch.PARTNER, -1);
        int adjacent = synth.adjacentPartner(cell, paired);
        check(corpus.populated(adjacent) && adjacent != cell, "adjacent skips rests and the current cell");
        for (NoutSamplePatch.Engine engine : new NoutSamplePatch.Engine[]{NoutSamplePatch.Engine.GRAINS, NoutSamplePatch.Engine.WEAVE}) {
            NoutSamplePatch p = NoutSamplePatch.defaults(engine).with(NoutSamplePatch.ORIGIN, 4).with(NoutSamplePatch.PARTNER, adjacent+1)
                    .with(NoutSamplePatch.WEAVE_LENGTH, 250).with(NoutSamplePatch.SEED, 72);
            float[] a = pairAudio(corpus,cell,p.with(NoutSamplePatch.SPREAD,0));
            float[] b = pairAudio(corpus,cell,p.with(NoutSamplePatch.SPREAD,50));
            float[] c = pairAudio(corpus,cell,p.with(NoutSamplePatch.SPREAD,100));
            check(difference(a,b) > .0001 && difference(b,c) > .0001, engine + " partner share changes rendered grains");
        }
        NoutSamplePatch prism = NoutSamplePatch.PRISM;
        check(difference(spectrum(corpus,cell,prism), spectrum(corpus,cell,prism.with(NoutSamplePatch.PRISM_MODE,5))) > .0001,
                "EDGES changes spectrum");
        NoutSamplePatch carve = NoutSamplePatch.defaults(NoutSamplePatch.Engine.MORPH)
                .with(NoutSamplePatch.MORPH_MODE,2).with(NoutSamplePatch.PARTNER,cell+1);
        check(difference(spectrum(corpus,cell,carve.with(NoutSamplePatch.AMPLITUDE,0)),
                spectrum(corpus,cell,carve.with(NoutSamplePatch.AMPLITUDE,100))) > .0001, "CARVE depth changes rendered carrier");
    }

    private static float[] pairAudio(NoutCorpus corpus,int cell,NoutSamplePatch p) {
        AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        NoutCorpusVoices renderer = new NoutCorpusVoices(48000,targets,new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS));
        targets.set(0,new NoutCorpusVoices.Target(corpus,cell,110,0,0,p,RoutPercussion.Route.PREVIEW));
        float[] out = new float[RoutPercussionMix.BLOCK*2];
        float[] capture = new float[170 * out.length];
        for (int i=0; i<170; i++) {
            java.util.Arrays.fill(out,0);
            renderer.prepare();
            renderer.mix(out,0,out.length/2,null,null);
            System.arraycopy(out, 0, capture, i * out.length, out.length);
        }
        return capture;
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

    private static void testTimedCellStreams(File root) throws Exception {
        String id = "f6000000-0000-0000-0000-000000000001";
        File dir = new File(root, id);
        Files.createDirectories(dir.toPath());
        wave(new File(dir, "00.wav"), 270, 4, 6000, 0, 0);
        wave(new File(dir, "01.wav"), 380, 4, 6000, 0, 1);
        NoutCorpus corpus = NoutCorpus.read(root, id, 0, NoutAnalysis.DEFAULT);
        int left = -1, right = -1, third = -1;
        for (int i = 0; i < corpus.cells; i++) {
            if (!corpus.populated(i)) continue;
            int at = 2 * (corpus.start(corpus.neighbor(i, 0)) + 13);
            if (corpus.pcm[at] != 0) {
                if (left < 0) left = i;
                else third = i;
            } else if (corpus.pcm[at + 1] != 0) right = i;
        }
        check(left >= 0 && right >= 0 && third >= 0, "isolated stereo cell fixture");
        for (NoutSamplePatch.Engine engine : new NoutSamplePatch.Engine[]{NoutSamplePatch.Engine.PULSAR,
                NoutSamplePatch.Engine.GRAINS, NoutSamplePatch.Engine.WEAVE, NoutSamplePatch.Engine.SPECTRAL,
                NoutSamplePatch.Engine.SAMPLE, NoutSamplePatch.Engine.PRISM, NoutSamplePatch.Engine.MORPH}) {
            NoutSamplePatch patch = NoutSamplePatch.defaults(engine).with(NoutSamplePatch.SPREAD, 0)
                    .with(NoutSamplePatch.PLAY, 2).with(NoutSamplePatch.CELL_FADE, 500)
                    .with(NoutSamplePatch.PULSE_RATE, 250).with(NoutSamplePatch.FORM, 500)
                    .with(NoutSamplePatch.DENSITY, 25).with(NoutSamplePatch.SIZE, 22)
                    .with(NoutSamplePatch.WEAVE_LENGTH, 250).with(NoutSamplePatch.BLUR, 0)
                    .with(NoutSamplePatch.AMPLITUDE, 0).with(NoutSamplePatch.FREQUENCY, 0);
            measureHeldBorder(corpus, left, right, patch.with(NoutSamplePatch.AMPLITUDE, 0)
                    .with(NoutSamplePatch.FREQUENCY, 0));
            measureTimedFade(corpus, left, right, third, patch, true);
            if (engine == NoutSamplePatch.Engine.SAMPLE) {
                measureTimedFade(corpus, left, right, third, patch.with(NoutSamplePatch.PLAY, 3), true);
                for (int play = 0; play < 2; play++)
                    measureTimedFade(corpus, left, right, third, patch.with(NoutSamplePatch.PLAY, play), false);
            }
        }
    }

    private static void measureHeldBorder(NoutCorpus corpus, int left, int right, NoutSamplePatch patch) {
        int frames = RoutPercussionMix.BLOCK;
        AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        NoutCorpusVoices render = new NoutCorpusVoices(48000, targets, new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS));
        float[] out = new float[frames * 2];
        double[][] power = new double[4][2];
        for (int phase = 0; phase < 4; phase++) {
            int main = phase < 2 ? left : right;
            int other = phase < 2 ? right : left;
            int encoded = phase == 1 || phase == 2 ? ((other + 1) << 10) | 500 : 0;
            targets.set(0, new NoutCorpusVoices.Target(corpus, main, 110, 0, 0, .4f, patch,
                    RoutPercussion.Route.PREVIEW, -1, encoded, -1));
            for (int block = 0; block < 125; block++) {
                java.util.Arrays.fill(out, 0);
                render.prepare();
                render.mix(out, 0, frames, null, null);
                if (block >= 75) for (int i = 0; i < out.length; i++)
                    power[phase][i % 2] += out[i] * out[i];
            }
        }
        check(power[0][0] > .0001 && power[3][1] > .0001, patch.engine + " isolated cells audible");
        for (int phase = 1; phase <= 2; phase++) {
            check(power[phase][0] > power[0][0] * .08 && power[phase][1] > power[3][1] * .08,
                    patch.engine + " both cells sustain on either side of border");
        }
        targets.set(0, null);
        for (int i = 0; i < 150; i++) {
            java.util.Arrays.fill(out, 0);
            render.prepare();
            render.mix(out, 0, frames, null, null);
        }
        for (float value : out) check(value == 0, patch.engine + " both readers release");
    }

    private static void measureTimedFade(NoutCorpus corpus, int left, int right, int third,
                                         NoutSamplePatch patch, boolean sustained) {
        int frames = RoutPercussionMix.BLOCK;
        AtomicReferenceArray<NoutCorpusVoices.Target> targets = new AtomicReferenceArray<>(NoutCorpusVoices.SLOTS);
        NoutCorpusVoices render = new NoutCorpusVoices(48000, targets, new AtomicReferenceArray<>(GestureEngine.MIDI_BANKS));
        NoutCorpusVoices.Target a = new NoutCorpusVoices.Target(corpus, left, 110, 0, 0, patch, RoutPercussion.Route.PREVIEW);
        NoutCorpusVoices.Target b = new NoutCorpusVoices.Target(corpus, right, 110, 0, 0, patch, RoutPercussion.Route.PREVIEW);
        NoutCorpusVoices.Target c = new NoutCorpusVoices.Target(corpus, third, 110, 0, 0, patch, RoutPercussion.Route.PREVIEW);
        float[] out = new float[frames * 2];
        double[][] energy = new double[8][2]; // 100 ms bins after crossing
        targets.set(0, a);
        for (int block = -29; block < 200; block++) {
            if (block == 0) targets.set(0, b); // 116 ms: in a gap between the 25 Hz pulses
            render.prepare();
            java.util.Arrays.fill(out, 0);
            render.mix(out, 0, frames, null, null);
            if (block >= 0) for (int i = 0; i < out.length; i++) energy[block / 25][i % 2] += out[i] * out[i];
        }
        String name = patch.engine + " " + patch.values[NoutSamplePatch.PLAY];
        if (sustained) {
            check(energy[2][0] > .00001 && energy[2][1] > .00001, name + " both cells audible at 200–300 ms");
            check(energy[2][0] > .05 * energy[0][0], name + " outgoing cell retains audible energy at midpoint");
            check(energy[0][0] > 2 * energy[4][0] && energy[4][1] > 2 * energy[0][1], name + " 500 ms fade direction");
            check(energy[7][0] < .01 * energy[2][0] && energy[7][1] > .00001, name + " outgoing cell retires");
        } else check(energy[0][1] > .00001 && energy[2][0] + energy[2][1] == 0,
                name + " one-shots finish at their source boundaries");
        for (int block = 0; block < 230; block++) {
            if (block == 0 || block == 6) targets.set(0, a);
            if (block == 3 || block == 10) targets.set(0, b);
            if (block == 8) targets.set(0, c);
            if (block == 19) targets.set(0, null);
            java.util.Arrays.fill(out, 0);
            render.prepare();
            render.mix(out, 0, frames, null, null);
            for (float sample : out) if (!Float.isFinite(sample)) throw new AssertionError(name + " rapid crossing and release");
        }
        for (float sample : out) check(sample == 0, name + " released handoff is silent");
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
        material.clips.current().slewMs = 143;
        material.clips.current().record(4, 500, 9, 14, true);
        material.clips.current().record(4, 1000, 14, 33, false);
        material.clips.current().record(5 * NoutParameterClip.STRIDE + NoutSamplePatch.AMPLITUDE, 3000, 33, 63, true);
        material.clips.current().record(5 * NoutParameterClip.STRIDE + NoutSamplePatch.CELL_FADE, 3500, 0, 140, true);
        material.clips.current().record(5 * NoutParameterClip.STRIDE + NoutSamplePatch.AMP_ATTACK, 3900, 123, 170, true);
        check(material.clips.current().value(4, 750, 0) == 24, "clip interpolates");
        GestureScenes.Scene scene = new GestureScenes.Scene(bank.snapshot(), 40, bank.snapshotGroupMotions(),
                bank.snapshotGroupBlends(), null, material);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        GestureScenes.write(new DataOutputStream(bytes), scene);
        GestureScenes.Scene loaded = GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check(scene.sameEdit(loaded), "material and clip serialized with scene");
        byte[] v38 = Files.readAllBytes(new File(fixtures, "v38.scene").toPath());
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
        wave(file, hz, cues, sectionFrames, silence, -1);
    }

    private static void wave(File file, int hz, int cues, int sectionFrames, int silence, int channel) throws Exception {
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
                le(out, channel == 1 ? 0 : (int) (18000 * Math.sin(angle)), 2);
                le(out, channel == 0 ? 0 : (int) (14000 * Math.sin(angle + .32)), 2);
            }
        }
    }

    private static void le(DataOutputStream out, int value, int count) throws Exception {
        for (int i = 0; i < count; i++) out.writeByte(value >>> (8 * i));
    }

    private static void sceneTransport(NoutCorpus corpus) throws java.io.IOException {
        GestureEngine[] banks = new GestureEngine[GestureEngine.MIDI_BANKS];
        for (int i=0; i<banks.length; i++) banks[i] = new GestureEngine(i);
        GestureEngine a = banks[0], b = banks[1];
        a.putGeneratedPath(a.lanes[0], GestureGenerator.path(GestureGenerator.anchors(11, 0), .1f, 11, 500), 500, 100, false);
        a.putGeneratedPath(a.lanes[1], GestureGenerator.path(GestureGenerator.anchors(22, 1), .1f, 22, 900), 900, 100, false);
        b.putGeneratedPath(b.lanes[2], GestureGenerator.path(GestureGenerator.anchors(33, 2), .1f, 33, 700), 700, 100, false);
        a.setTransport(a.lanes[1], .5f, GestureEngine.Direction.REVERSE, false, 110);
        a.toggle(a.lanes[1], 120);
        check(GestureEngine.togglePathTransport(banks, false, 150), "global pause");
        check(!GestureEngine.anyPathPlaying(banks) && !a.lanes[0].gate, "global pause silences output");
        GestureScenes.Scene[] bankScenes = new GestureScenes.Scene[GestureEngine.MIDI_BANKS];
        for (int i = 0; i < banks.length; i++) {
            GestureEngine bank = banks[i];
            bankScenes[i] = new GestureScenes.Scene(bank.snapshot(), 40, bank.snapshotGroupMotions(), bank.snapshotGroupBlends());
        }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        GestureScenes.write(new java.io.DataOutputStream(bytes), GestureScenes.Scene.withBanks(bankScenes, 0));
        GestureScenes.Scene scene = GestureScenes.read(new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray())));
        check(scene.bank(0).takes[0].playing && !scene.bank(0).takes[1].playing && scene.bank(1).takes[2].playing,
                "scene file preserves two enabled paths across banks and the individually stopped path");
        check(scene.bank(0).takes[1].speed == .5f && scene.bank(0).takes[1].direction == GestureEngine.Direction.REVERSE,
                "stopped path retains rate and direction");
        RoutSceneChain.Step step = new RoutSceneChain.Step("scene", "Scene", 1).withRepeats(2);
        RoutSceneChain chain = new RoutSceneChain(java.util.Collections.singletonList(step), false);
        double[] phrases = RoutSceneChain.resolvePhrases(chain, java.util.Collections.singletonList(scene), 120);
        check(phrases[0] > 0, "Auto phrase resolves a globally paused save");
        for (int i = 0; i < banks.length; i++) {
            GestureScenes.Scene saved = scene.bank(i);
            banks[i].load(saved.takes, saved.groupMotions, saved.groupBlends, 300);
            banks[i].tick(330);
        }
        check(a.lanes[0].playing && a.lanes[0].gate && !a.lanes[1].playing && !a.lanes[1].gate
                && b.lanes[2].playing && b.lanes[2].gate, "chain recall gates only the enabled paths");
        // Route this recalled path through the same playable-cell test as the audio dispatcher.
        a.setSynth(true, 335);
        a.synth.corpus=corpus;
        a.synth.geometry.update(a.synth);
        boolean rendered=false;
        for (int tick=336;tick<836 && !rendered;tick+=8) {
            a.tick(tick);
            int cell=a.synthNote(a.lanes[0])-RoutSynth.FIRST_CELL;
            if (corpus.populated(cell)) {
                audio(corpus,cell,NoutSamplePatch.Engine.SAMPLE);
                rendered=true;
            }
        }
        check(rendered && a.synthNote(a.lanes[1])==RoutSynth.REST, "recalled paths deliver sound to the SLAB voice");
        GestureEngine.PausedLoops held = a.pauseForChain(850);
        check(!a.lanes[0].gate && a.snapshot()[0].playing, "saving during chain pause keeps enabled state");
        a.resumeForChain(held, 870);
        a.pause(890);
        a.pause(900);
        b.pause(900);
        check(!GestureEngine.togglePathTransport(banks, true, 910) && a.lanes[0].playing && !a.lanes[1].playing
                && b.lanes[2].playing, "chain stop or a repeated lifecycle pause preserves the resume set");
        a.toggle(a.lanes[0], 920);
        check(!a.snapshot()[0].playing && !a.snapshot()[1].playing, "individually stopped scene stays silent");
        a.load(scene.bank(0).takes, 1000);
        a.pause(1010);
        a.clear(a.lanes[0]);
        check(a.snapshot()[0] == null && !a.lanes[0].transportHeld, "deleted path cannot be reactivated");
        System.out.println("PASS: scene transport, paused save/recall, chain gating, Auto phrase and silent paths");
    }

    private static void check(boolean passed, String test) {
        if (!passed) throw new AssertionError(test);
    }
}
