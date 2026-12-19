package com.s3g.midixy;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Sixteen bounded local time and level breakpoints, shared by both stereo channels. */
final class SlabMutation {
    static final int POINTS = 16;
    private final float[] time = new float[POINTS], level = new float[POINTS];
    private final float[] timeVelocity = new float[POINTS], levelVelocity = new float[POINTS];
    private final Shape current = new Shape();
    private int seed;
    private double clock;
    private boolean dirty;
    private float lastTime, lastLevel;

    void start(NoutSamplePatch p, int seed) {
        this.seed = seed;
        clock = 0;
        dirty = true;
        for (int i=0; i<POINTS; i++) {
            time[i] = .75f * noise(p.values[WALK_LAW]);
            level[i] = .75f * noise(p.values[WALK_LAW]);
            timeVelocity[i] = levelVelocity[i] = 0;
        }
    }

    private float bipolar() {
        seed = seed * 1664525 + 1013904223;
        return (seed >>> 8) / 8388608f - 1;
    }

    private float noise(int law) {
        float a = bipolar();
        if (law == 1) return .5f * (a + bipolar());
        if (law == 2) return Math.max(-1, Math.min(1, 2*a*a*a));
        return a;
    }

    void advance(NoutSamplePatch p, double seconds, float prominence) {
        float hz = p.value(EVOLVE);
        if (hz <= 0) { clock = 0; return; }
        float freedom = 1 - Math.min(1, prominence * 1.1f) * p.value(LISTEN) * .01f;
        clock += seconds * hz * freedom;
        while (clock >= 1) {
            clock--;
            float inertia = .10f + .88f * p.value(WALK_MEMORY) * .01f;
            float pull = .30f * p.value(WALK_PULL) * .01f;
            for (int i=0; i<POINTS; i++) {
                move(time,timeVelocity,i,inertia,pull,p.values[WALK_LAW],freedom);
                move(level,levelVelocity,i,inertia,pull,p.values[WALK_LAW],freedom);
            }
            dirty = true;
        }
    }

    private void move(float[] point, float[] velocity, int i, float inertia, float pull, int law, float freedom) {
        float v = inertia * velocity[i] + (.42f * noise(law) - pull * point[i]) * freedom;
        v = Math.max(-.65f,Math.min(.65f,v));
        float next = point[i] + freedom * v;
        if (next > 1 || next < -1) {
            next = next > 1 ? 2-next : -2-next;
            v *= -.85f;
        }
        velocity[i] = v;
        point[i] = next;
    }

    void snapshot(Shape destination, NoutSamplePatch p) {
        float t = p.value(TIME_DEFORM) * .01f, a = p.value(AMP_DEFORM) * .01f;
        if (dirty || t != lastTime || a != lastLevel) {
            current.build(time, level, t, a);
            lastTime = t;
            lastLevel = a;
            dirty = false;
        }
        System.arraycopy(current.curve,0,destination.curve,0,current.curve.length);
    }

    static final class Shape {
        private static final int GAIN = POINTS+1, SLOPE = 2*GAIN;
        private final float[] curve = new float[3*(POINTS+1)];

        void build(float[] time, float[] level, float t, float a) {
            float total = 0;
            for (int i=0; i<POINTS; i++) {
                total += (float)Math.pow(2,3*t*time[i]);
                curve[i+1] = total;
                curve[GAIN+i] = 1 + level[i]*a*(level[i]<0 ? 2.2f : .60f);
            }
            curve[GAIN+POINTS] = curve[GAIN];
            for (int i=1; i<=POINTS; i++) curve[i] /= total;
            // Harmonic-mean tangents keep the periodic cubic map monotone.
            for (int i=0; i<POINTS; i++) {
                float before = i==0 ? 1-curve[POINTS-1] : curve[i]-curve[i-1];
                float after = curve[i+1]-curve[i];
                curve[SLOPE+i] = 2*before*after/(before+after);
            }
            curve[SLOPE+POINTS] = curve[SLOPE];
        }

        void read(SlabSampleReader reader, short[] pcm, int base, int cycle, int seam, double pos, double step) {
            double x = pos * (POINTS/(double)cycle);
            int i = Math.min(POINTS-1,(int)x);
            float u = (float)(x-i), ease=u*u*(3-2*u);
            float span=curve[i+1]-curve[i], a=curve[SLOPE+i], b=curve[SLOPE+i+1];
            float bend = a+u*(3*span-2*a-b+u*(a+b-2*span));
            double mapped = Math.max(0, Math.min(Math.nextDown((double)cycle), (curve[i]+u*bend)*cycle));
            double slope = POINTS*(a+u*(2*(3*span-2*a-b)+3*u*(a+b-2*span)));
            double speed = step*Math.max(.0001,slope);
            int length = cycle+seam;
            reader.read(pcm,base,length,Math.min(length-1., mapped+seam),speed,false);
            if (seam > 0 && mapped > cycle-seam) {
                double tail = mapped-(cycle-seam);
                float blend = (float)(tail/seam);
                blend *= blend*(3-2*blend);
                float l=reader.left, r=reader.right;
                reader.read(pcm,base,length,tail,speed,false);
                reader.left=l+(reader.left-l)*blend;
                reader.right=r+(reader.right-r)*blend;
            }
            float gain=curve[GAIN+i]+ease*(curve[GAIN+i+1]-curve[GAIN+i]);
            reader.left*=gain;
            reader.right*=gain;
        }
    }

    /** Last completed block, per bank. The standalone audition has its own reference. */
    static final class Listener {
        private final double[] energy = new double[NoutCorpusVoices.SLOTS];
        private final float[][] paths = new float[NoutCorpusVoices.SLOTS][2*RoutPercussionMix.BLOCK];
        private final boolean[] active = new boolean[NoutCorpusVoices.SLOTS];
        private final float[] share = new float[NoutCorpusVoices.SLOTS];
        float share(int path) { return share[path]; }
        void add(int path, int frame, float left, float right) {
            active[path] = true;
            paths[path][2*frame] += left;
            paths[path][2*frame+1] += right;
        }
        void finish(int frames, int rate) {
            float attack=(float)-Math.expm1(-frames/(.14*rate)), release=(float)-Math.expm1(-frames/(.65*rate));
            for (int bank=0; bank<energy.length; bank+=GestureEngine.LANES) {
                int end=Math.min(energy.length,bank+GestureEngine.LANES);
                double total=frames*1.e-7;
                for (int i=bank; i<end; i++) {
                    double sum=0;
                    if (active[i]) {
                        float[] signal=paths[i];
                        for (int s=0; s<2*frames; s++) sum+=signal[s]*(double)signal[s];
                        java.util.Arrays.fill(signal,0,2*frames,0f);
                        active[i]=false;
                    }
                    energy[i]=sum;
                    total+=sum;
                }
                for (int i=bank; i<end; i++) {
                    float target=(float)(energy[i]/total);
                    share[i]+=(target-share[i])*(target>share[i] ? attack : release);
                }
            }
        }
        void clear() { java.util.Arrays.fill(share,0); }
    }
}
