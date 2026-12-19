package com.s3g.midixy;

import java.io.*;
import java.util.Arrays;
import java.util.Random;

import static com.s3g.midixy.NoutSamplePatch.*;
import static com.s3g.midixy.SlabEngineTravelTest.check;

/** Direct, deterministic stereo fixtures for the four field engines and their shared render path. */
public final class SlabFieldSpectrumTest {
    static final int RATE=48000, BLOCK=192, LENGTH=RATE, COUNT=4;
    static NoutCorpus material() {
        short[] pcm=new short[2*LENGTH*COUNT];
        int[] idx=new int[2+COUNT*2+COUNT*COUNT];
        idx[0]=idx[1]=COUNT;
        Random rand=new Random(931);
        for (int f=0;f<COUNT;f++) {
            idx[2+2*f]=f*LENGTH; idx[3+2*f]=LENGTH;
            for(int j=0;j<COUNT;j++) idx[2+2*COUNT+f*COUNT+j]=(f+j)%COUNT;
            for(int i=0;i<LENGTH;i++) {
                double time=i/(double)RATE, phase=2*Math.PI*time, noise=rand.nextDouble()*2-1;
                double x;
                switch(f) {
                    case 0: // Voiced fixture: different formants in the two halves and a noisy consonant.
                        x=.14*Math.sin(150*phase)+.18*Math.sin((i<LENGTH/2?600:1350)*phase);
                        if(time<.035) x=.4*noise;
                        break;
                    case 1: // Sustained metal with audible inharmonic upper partials.
                        x=.16*Math.sin(233*phase)+.12*Math.sin(559*phase)+.10*Math.sin(947*phase);
                        break;
                    case 2: // Kick attack and decaying body.
                        x=.6*Math.exp(-9*time)*Math.sin(55*phase+6*(1-Math.exp(-50*time)))
                                +.40*Math.exp(-70*time)*noise;
                        break;
                    default: x=noise*(.17+.10*Math.sin(9*phase)); // Unpitched friction.
                }
                int at=2*(f*LENGTH+i);
                pcm[at]=(short)(32767*x);
                pcm[at+1]=(short)(32767*(f==1?-x:x*.70));
            }
        }
        return new NoutCorpus(new Object[]{pcm,idx,new float[5*COUNT],new short[1024*COUNT]},false,false,false);
    }

    static NoutCorpusVoices.Target touch(NoutCorpus c,int cell,NoutSamplePatch p,int gate,int neighbor,
                                          float near,float position,NoutCorpusVoices.Target previous) {
        return new NoutCorpusVoices.Target(c,cell,110,0,gate,.65f,p,RoutPercussion.Route.PREVIEW,
                neighbor,0,-1,near,position);
    }
    static float[] render(NoutCorpusVoices.Target target,int blocks) {
        NoutSpectral v=new NoutSpectral(0);
        float[] out=new float[2*blocks*BLOCK];
        for(int i=0;i<blocks;i++) {
            check(v.render(target,BLOCK,RATE,1),"renderer running");
            System.arraycopy(v.output,0,out,i*2*BLOCK,2*BLOCK);
        }
        return out;
    }
    static double energy(float[] x,int from) {
        double e=0;
        for(int i=from;i<x.length;i++){check(Float.isFinite(x[i]),"finite output");e+=x[i]*x[i];}
        return e/(x.length-from);
    }
    static double difference(float[] x,float[] y,int lo,int hi) {
        double d=0;for(int i=lo;i<hi;i++) d+=Math.abs(x[i]-y[i]);return d/(hi-lo);
    }
    static void selfsim() throws Exception {
        int n=RATE/2;
        short[] pcm=new short[2*n];
        for(int i=0;i<n;i++) {
            boolean loud=i<n/2;
            double t=i*2*Math.PI/RATE;
            pcm[2*i]=(short)((loud?8500:2800)*(Math.sin(440*t)+(loud?.8:.15)*Math.sin(515*t)));
            pcm[2*i+1]=(short)-pcm[2*i];
        }
        NoutCorpus material=NoutTransform.assemble(pcm,new int[]{n},new int[]{0,-1},false,false,p->{});
        NoutTransform full=new NoutTransform(material,NoutTransform.SELFSIM,false,320,40,16,100,500,false,null,NoutTransform.Normalize.OFF);
        NoutCorpus wet=full.build(-1,p->{}), preview=full.build(0,p->{});
        check(wet.length(0)==n && !wet.populated(1) && Arrays.equals(preview.pcm,wet.pcm),"Selfsim preview, length and field layout");
        long diff=0, polarity=0;
        for(int i=n+4096;i<2*n-4096;i+=2) {
            diff+=Math.abs(wet.pcm[i]-pcm[i]); polarity+=Math.abs(wet.pcm[i]+wet.pcm[i+1]);
        }
        check(diff>10000 && polarity<n,"Selfsim changes quiet texture and retains stereo polarity");
        NoutTransform bypass=new NoutTransform(material,NoutTransform.SELFSIM,false,50,90,64,0,1,false,null,NoutTransform.Normalize.PLATE);
        check(Arrays.equals(pcm,bypass.build(0,p->{}).pcm),"Selfsim zero mix bit exact");
        full.cancelled=true;
        try {full.build(0,p->{});throw new AssertionError("Selfsim cancellation");} catch(InterruptedIOException expected) {}
    }
    static void grainControls() throws Exception {
        // A struck inharmonic chord with moving high-frequency energy exercises the
        // mask, peak ranks and flux independently. Enable conditional controls first.
        short[] pcm=new short[2*RATE];
        Random noise=new Random(4401);
        for(int i=0;i<RATE;i++) {
            double t=i/(double)RATE, x=0;
            for(int h=1;h<=12;h++) {
                double env=.18+.82*Math.pow(.5+.5*Math.sin(2*Math.PI*(2*t+h*.13)),3);
                x+=.07*env*Math.sin(2*Math.PI*(97*h+13*h*h)*t+Math.sin(7*t+h));
            }
            x+=.09*noise.nextGaussian()*Math.pow(.5+.5*Math.sin(38*t),3);
            pcm[2*i]=(short)(32767*x);pcm[2*i+1]=(short)(.7*pcm[2*i]);
        }
        short[] paired = Arrays.copyOf(pcm, pcm.length * 2);
        for (int i=0; i<RATE; i++) {
            // A differently balanced, slightly detuned neighbor keeps both common and unmatched peaks.
            double t=i/(double)RATE, y=0;
            for(int h=1;h<=10;h++) y+=.09*Math.sin(2*Math.PI*(97*h+13*h*h)*1.022*t)/(1+.15*h);
            paired[pcm.length+2*i]=(short)(y*32767);
            paired[pcm.length+2*i+1]=(short)(y*24000);
        }
        NoutCorpus plate=NoutTransform.assemble(paired,new int[]{RATE,RATE},new int[]{0,1},false,false,percent->{});
        for(Engine e:SPECTRAL) {
            NoutSamplePatch p=defaults(e).with(DENSITY,18).with(SIZE,26).with(POSITION,20);
            if(e==Engine.ETCH) p=p.with(CHORD,3).with(HARMONIZE,75).with(BEND,5);
            if(e==Engine.SEAM) p=p.with(TOLERANCE,340).with(COMPARE_DEPTH,100);
            int first=SETS+8*(e.ordinal()-Engine.STIPPLE.ordinal());
            for(int id=first;id<first+8;id++) {
                Control ctrl=CONTROLS[id];
                float[] a=render(touch(plate,0,p.with(id,ctrl.min),1,1,1,-1,null),330);
                float[] b=render(touch(plate,0,p.with(id,id==SEAM_PARTNER ? 1 : ctrl.max),1,1,1,-1,null),330);
                check(difference(a,b,0,a.length)>1.e-6,"control affects audio: "+e+"/"+ctrl.label);
            }
        }
        System.out.println("PASS audio response for 48 dedicated grain controls");
    }
    static void windowsAndOverlap(NoutCorpus c) {
        for (Engine e : SPECTRAL) {
            NoutSamplePatch p = defaults(e).with(DENSITY, 10).with(SIZE, 24);
            float[] free = render(touch(c,1,p,1,0,1,.5f,null), 100);
            float[] last = free;
            for (int shape=1; shape<=CONTROLS[POINT_WINDOW].max; shape++) {
                float[] out = render(touch(c,1,p.with(POINT_WINDOW,shape),1,0,1,.5f,null), 100);
                check(energy(out,0)>0 && difference(last,out,0,out.length)>1e-6,"window "+shape+" affects "+e);
                last = out;
            }
            last = free;
            for (int overlap=1; overlap<=CONTROLS[GRAIN_OVERLAP].max; overlap++) {
                NoutSamplePatch locked = p.with(GRAIN_OVERLAP,overlap);
                float[] out = render(touch(c,1,locked,1,0,1,.5f,null),100);
                check(energy(out,0)>0 && difference(last,out,0,out.length)>1e-6,"overlap "+overlap+" affects "+e);
                check(Arrays.equals(out,render(touch(c,1,locked.with(SIZE,180),1,0,1,.5f,null),100)),
                        "timed overlap controls duration for "+e);
                last = out;
            }
        }
        NoutSamplePatch p = defaults(Engine.ETCH).with(CHORD,4).with(DENSITY,10).with(GRAIN_OVERLAP,1);
        float[] half = render(touch(c,1,p,1,0,1,.5f,null),60);
        for (int i=0;i<half.length/2;i++) if (i % (RATE/10) >= RATE/20)
            check(half[2*i]==0 && half[2*i+1]==0,"0.5x leaves the second half of each hop silent");
        // At a 10 Hz figure rate, these short internal intervals leave different rests.
        // If duration followed figure density alone the windows would cover those rests.
        checkFigureRests(c, defaults(Engine.SPALL).with(SPLINTERS,3).with(SPACING,20).with(BODY,100),
                new int[]{0,20,40,100});
        checkFigureRests(c, defaults(Engine.DENDRITE).with(GENERATIONS,2).with(GROW_SPACING,30),
                new int[]{0,30,60,100});
        checkFigureRests(c, defaults(Engine.SHEAR).with(FAN_BANDS,4).with(FAN_SPREAD,90).with(FAN_CURVE,0),
                new int[]{0,30,60,90,120});
        checkFigureRests(c, defaults(Engine.SHEAR).with(FAN_SPREAD,0),new int[]{0,100});
        NoutSpectral edited=new NoutSpectral(0), reference=new NoutSpectral(0);
        NoutCorpusVoices.Target a=touch(c,1,p,1,0,1,.5f,null);
        NoutCorpusVoices.Target b=touch(c,1,p.with(GRAIN_OVERLAP,6).with(POINT_WINDOW,5),1,0,1,.5f,null);
        boolean different=false;
        for (int i=0;i<50;i++) {
            edited.render(i==0?a:b,BLOCK,RATE,1);
            reference.render(a,BLOCK,RATE,1);
            if(i<25) check(Arrays.equals(edited.output,reference.output),"shape and overlap latch at onset");
            else different |= !Arrays.equals(edited.output,reference.output);
        }
        check(different,"next grain takes live edits");
        System.out.println("PASS six grain windows, all overlap factors, rests and live edits");
    }

    static void checkFigureRests(NoutCorpus c, NoutSamplePatch patch, int[] onsetsMs) {
        NoutSamplePatch p=patch.with(GRAIN_OVERLAP,1).with(DENSITY,10);
        // Audition uses full pressure so a fan spans its programmed interval.
        float[] out=render(touch(c,1,p,1,0,1,-1,null),40);
        check(energy(out,0)>0,"audible figure "+p.engine);
        for(int i=1;i<onsetsMs.length;i++) {
            // Allow one millisecond for integer sample rounding in the scheduler.
            int from=(onsetsMs[i]+onsetsMs[i-1])*RATE/2000+RATE/1000;
            int to=(onsetsMs[i]-1)*RATE/1000;
            for(int frame=from;frame<to;frame++)
                check(out[2*frame]==0 && out[2*frame+1]==0,"distinct onset spacing for "+p.engine);
        }
    }

    static void gestures(NoutCorpus c) {
        NoutSamplePatch p=defaults(Engine.SEAM).with(TOLERANCE,550).with(COMPARE_DEPTH,100)
                .with(SIZE,80).with(DENSITY,8);
        float[] center=render(touch(c,1,p,1,0,0,.5f,null),100);
        float[] other=render(touch(c,1,p,1,2,0,.5f,null),100);
        check(Arrays.equals(center,other),"SEAM center ignores partner");
        float[] edge=render(touch(c,1,p,1,0,1,.5f,null),100);
        check(difference(center,edge,0,edge.length)>.0001,"SEAM responds to edge distance");
        NoutSpectral changed=new NoutSpectral(2), steady=new NoutSpectral(2);
        NoutCorpusVoices.Target a=touch(c,1,p,1,0,1,.5f,null), b=touch(c,1,p,1,2,1,.5f,null);
        boolean laterDiff=false;
        for(int i=0;i<64;i++) {
            steady.render(a,BLOCK,RATE,1);
            changed.render(i>=2?b:a,BLOCK,RATE,1);
            if(i<30) check(Arrays.equals(steady.output,changed.output),"existing SEAM grain keeps its partner");
            else laterDiff |= !Arrays.equals(steady.output,changed.output);
        }
        check(laterDiff,"new SEAM grain picks up new partner");
        NoutSamplePatch fan=defaults(Engine.SHEAR).with(FAN_SPREAD,175);
        NoutCorpusVoices.Target light=new NoutCorpusVoices.Target(c,2,110,0,1,0,fan,RoutPercussion.Route.PREVIEW,-1,0,-1,0,.5f);
        NoutCorpusVoices.Target firm=new NoutCorpusVoices.Target(c,2,110,0,1,1,fan,RoutPercussion.Route.PREVIEW,-1,0,-1,0,.5f);
        float[] simultaneous=render(light,100), open=render(firm,100);
        check(difference(simultaneous,open,0,open.length)>1e-5,"SHEAR pressure opens the fan");
    }

    static void points(NoutCorpus c) throws Exception {
        check(Arrays.equals(SPECTRAL,new Engine[]{Engine.STIPPLE,Engine.ETCH,Engine.SPALL,Engine.SEAM,Engine.SHEAR,Engine.DENDRITE}),"fresh SPECTR chooser");
        check(Arrays.equals(NoutBrowserSounds.engines(true,Engine.FREEZE), SPECTRAL),"a retired assignment cannot reopen a retired engine");
        float[][] sounds=new float[SPECTRAL.length][];
        int n=0;
        for(Engine engine:SPECTRAL) {
            NoutSamplePatch p=defaults(engine);
            NoutEnginePages.Page[] pages=NoutEnginePages.forEngine(engine);
            java.util.HashSet<Integer> ids=new java.util.HashSet<>();
            for(NoutEnginePages.Page page:pages) for(int id:page.controls)
                if(id>=CONTACT_PARAMETERS && id<FIGURE_PARAMETERS && NoutEnginePages.visible(p,id)) ids.add(id);
            check(Arrays.equals(pages[2].controls,new int[]{POSITION,PITCH,DENSITY,SIZE,POINT_WINDOW,GRAIN_OVERLAP}),
                    "shared grain controls for "+engine);
            check(ids.size()==8,"eight distinct editable controls for "+engine);
            sounds[n]=render(touch(c,1,p,1,0,0,-1,null),300);
            check(energy(sounds[n],0)>.000005,"audible point engine "+engine);
            int quiet=0; double side=0;
            for(int i=0;i<sounds[n].length;i+=2) {
                if(Math.abs(sounds[n][i])+Math.abs(sounds[n][i+1])<.000001f) quiet++;
                side+=Math.abs(sounds[n][i]+sounds[n][i+1]);
            }
            check(quiet>sounds[n].length*.05,"separate attacks with air between them "+engine);
            check(side/sounds[n].length<.0001,"recorded stereo polarity "+engine);
            check(Arrays.equals(sounds[n],render(touch(c,1,p,1,0,0,-1,null),300)),"repeatable gesture "+engine);
            float[] moved=render(touch(c,0,p,1,1,0,.85f,null),300);
            check(difference(moved,sounds[n],0,moved.length)>.001,"source and gesture influence "+engine);
            n++;
        }
        for(int i=0;i<n;i++) for(int k=0;k<i;k++)
            check(difference(sounds[i],sounds[k],0,sounds[i].length)>.001,"distinct engines "+i+"/"+k);
        GestureEngine b=new GestureEngine();b.setSynth(true,0);b.synth.spectralMode=true;
        for(int i=0;i<SPECTRAL.length;i++) b.synth.setSamplePatch(i,defaults(SPECTRAL[i]));
        int key=2*NoutParameterClip.STRIDE+SPACING;
        b.synth.clips.slots[2].record(key,100,5,34,true);
        int growthKey=5*NoutParameterClip.STRIDE+GROW_SPACING;
        b.synth.clips.slots[3].record(growthKey,120,38,65,true);
        GestureScenes.Scene s=new GestureScenes.Scene(b.snapshot(),40,b.snapshotGroupMotions(),b.snapshotGroupBlends(),null,b.synth);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();GestureScenes.write(new DataOutputStream(bytes),s);
        GestureScenes.Scene r=GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        check(bytes.toByteArray()[7]==56 && r.synth.clips.slots[3].value(growthKey,120,0)==65 && s.sameEdit(r) && r.synth.clips.slots[2].value(key,100,0)==34,"spectral grain automation recall");
        System.out.println("PASS six spectral engines: separated grains, stereo, gesture, patches and automation");
    }
    static void sceneCompatibility() throws Exception {
        GestureEngine b=new GestureEngine();
        b.setSynth(true,0);
        b.synth.spectralMode=true;
        int oldKey=5*NoutParameterClip.STRIDE+EROSION;
        b.synth.setSamplePatch(5,defaults(Engine.SPALL).with(EROSION,57));
        b.synth.clips.slots[0].record(oldKey,231,30,57,true);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        for(int mode=0;mode<10;mode++) {
            if (mode==1) b.synth.clips.slots[1].record(3*NoutParameterClip.STRIDE+WAVE_PROCESS,0,0,4,true);
            if (mode==2) {
                b.synth.clips.slots[1].clear();
                b.synth.clips.slots[1].record(2*NoutParameterClip.STRIDE+FALLOFF,0,10,50,true);
            }
            if (mode==3) {
                b.synth.clips.slots[2].record(5*NoutParameterClip.STRIDE+POINT_WINDOW,17,0,5,true);
                b.synth.clips.slots[2].record(3*NoutParameterClip.STRIDE+GRAIN_OVERLAP,21,0,6,true);
            }
            if (mode==4) {
                b.synth.clips.slots[2].clear();
                b.synth.setSamplePatch(0,defaults(Engine.SHEAR).with(POINT_WINDOW,4).with(GRAIN_OVERLAP,2));
                b.synth.clips.slots[1].record(2*NoutParameterClip.STRIDE+WAVE_PROCESS,0,0,4,true);
            }
            if (mode==5) b.synth.clips.slots[3].record(4*NoutParameterClip.STRIDE+LAYERS,0,0,6,true);
            if (mode==6) {
                b.synth.clips.slots[3].clear();
                b.synth.setSamplePatch(1,defaults(Engine.WEAVE).with(LAYERS,5));
            }
            if (mode==7) {
                b.synth.setSamplePatch(1,defaults(Engine.FORMANT).with(FORMANT_OVERLAP,1));
                b.synth.clips.slots[2].record(3*NoutParameterClip.STRIDE+FORMANT_OVERLAP,0,2,4,true);
            }
            if (mode==8) b.synth.clips.slots[2].record(5*NoutParameterClip.STRIDE+LISTEN,0,0,90,true);
            if (mode==9) {
                b.synth.clips.slots[2].clear();
                b.synth.setSamplePatch(2,defaults(Engine.STOCHASTIC).with(STOCH_MODE,1).with(EVOLVE,0)
                        .with(MUTATE_ORIGIN,0).with(LISTEN,70));
            }
            GestureScenes.Scene scene=new GestureScenes.Scene(b.snapshot(),40,b.snapshotGroupMotions(),b.snapshotGroupBlends(),null,b.synth);
            bytes.reset();
            GestureScenes.write(new DataOutputStream(bytes),scene);
            check(bytes.toByteArray()[7]==(mode==0?55:mode<3?56:mode<5?57:mode<8?58:59),"scene stride follows saved controls");
            GestureScenes.Scene opened=GestureScenes.read(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
            check(scene.sameEdit(opened) && opened.synth.clips.slots[0].value(oldKey,231,0)==57,
                    "last path's existing automation keeps its identity");
        }
    }
    static void sixPaths(NoutCorpus c,Engine[] bank, int overlap) {
        SlabEngineTravelTest.Mixer m=new SlabEngineTravelTest.Mixer(c);
        RoutDrumSynth bus=new RoutDrumSynth(RATE);
        bus.setCorpusVoices(m.voices);
        bus.configureEffects(RoutPercussionMix.Settings.DEFAULT.edit(RoutPercussionMix.Bus.ROTARY,7,65)
                .edit(RoutPercussionMix.Bus.TAPE,7,80),120);
        SlabSieveLayout fine=SlabSieveLayout.initial(SlabSieveLayout.SPACINGS-1);
        long[] timings=new long[1200];double sum=0;
        for(int i=-700;i<timings.length;i++) {
            for(int lane=0;lane<6;lane++) {
                if(i==-700 || Math.floorMod(i+lane*11,67)==0) {
                    int cell=Math.floorMod(i/67+lane,4);
                    NoutSamplePatch p=defaults(bank[lane%bank.length]).with(FIELD_MOTION,75).with(GRAIN_OVERLAP,overlap);
                    m.targets.set(lane,touch(c,cell,p,1,(cell+1)%4,.4f,.3f,m.targets.get(lane)));
                }
                if(i%4==0) m.screens.set(lane,new SlabScreen.Contact((float)Math.sin(i*.01+lane)*.4f,.2f,
                        .07f,0,fine,SlabScreen.Response.LOW,45));
            }
            long start=System.nanoTime();bus.render(m.block,0,BLOCK);
            if(i>=0) timings[i]=System.nanoTime()-start;
            sum+=energy(m.block,0);
        }
        Arrays.sort(timings);check(sum>.1,"six-path mix");
        System.out.printf(java.util.Locale.ROOT,"Six SPECTR paths + moving sieve + Rotary/Tape, 192 frames (overlap %s): median %.0f us, p95 %.0f us, p99 %.0f us, max %.0f us%n",
                CONTROLS[GRAIN_OVERLAP].display(overlap), timings[600]/1e3,timings[1140]/1e3,timings[1188]/1e3,timings[1199]/1e3);
    }
    public static void main(String[] args) throws Exception {
        NoutCorpus c=material();selfsim();gestures(c);points(c);sceneCompatibility();grainControls();windowsAndOverlap(c);sixPaths(c,SPECTRAL,0);sixPaths(c,SPECTRAL,6);
        System.out.println("PASS six spectral engines, Selfsim, dedicated parameters, six paths and scene automation");
    }
}
