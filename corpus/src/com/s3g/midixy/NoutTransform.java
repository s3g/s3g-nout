package com.s3g.midixy;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.IntConsumer;

/** Offline transforms of fixed plate spans. A finished field is immutable. */
final class NoutTransform {
    static final int PVOC = 0, SINE = 1, CONVOLVE = 2, BREED = 3, LEARN = 4, SELFSIM = 5;
    static final String[] METHODS = {"Resynth · PVOC", "Resynth · Sine", "Convolve", "Generate · Breed", "Generate · Learn", "Selfsim"};
    static final int RATE = NoutCorpus.RATE;
    enum Normalize { OFF, PLATE, FAMILY }
    private static final float PEAK_TARGET = (float)(32768 * Math.pow(10, -1.0 / 20));
    final Normalize normalize;
    final NoutCorpus source;
    final boolean families;
    final int mode, stretch, blur, partials, mix, irFrames;
    final boolean tail;
    final short[] impulse;
    final Generation generation;
    static final class Generation {
        static final int MAX_EXAMPLES = 6;
        static final String[] CONTOURS = {"Knock", "Sustain", "Rattle"};
        final int motion, amount, variation, contour;
        final int[] examples;

        Generation(int motion, int amount, int variation, int contour, int[] examples) {
            this.motion = motion;
            this.amount = amount;
            this.variation = variation;
            this.contour = contour;
            this.examples = examples.clone();
        }
    }

    volatile boolean cancelled;

    NoutTransform(NoutCorpus source, int mode, boolean families, int stretch, int blur, int partials,
                  int mix, int irMillis, boolean tail, short[] impulse, Normalize normalize) {
        this(source, mode, families, stretch, blur, partials, mix, irMillis, tail, impulse, normalize, null);
    }

    NoutTransform(NoutCorpus source, int mode, boolean families, int stretch, int blur, int partials,
                  int mix, int irMillis, boolean tail, short[] impulse, Normalize normalize, Generation generation) {
        this.generation = generation;
        this.source = source;
        this.mode = mode;
        this.families = families;
        this.stretch = stretch;
        this.blur = blur;
        this.partials = partials;
        this.mix = mix;
        this.tail = tail;
        this.impulse = impulse;
        this.normalize = normalize;
        this.irFrames = impulse == null ? 0 : Math.min(impulse.length/2, irMillis * 48);
    }

    private native float[] render(short[] pcm, int start, int length, int mode, int frames, float blur,
                                  int partials, short[] impulse, int irFrames, boolean tail,
                                  int motionStart, int motionLength, int seed, float[] dictionary, int contour) throws IOException;
    private native float[] learn(short[] pcm, int[] spans, int[] landmarks) throws IOException;
    static native short[] loadImpulse(String filename) throws IOException;
    private static native void measure(short[] pcm, int start, int length, float[] features,
                                       short[] spectra, int fragment) throws IOException;

    static short[] cellImpulse(NoutCorpus source, int cell) {
        int f = source.neighbor(cell, 0), start = 2 * source.start(f);
        return Arrays.copyOfRange(source.pcm, start, start + 2 * Math.min(source.length(f), 2*RATE));
    }

    int familyCount() {
        int rests = source.cells - source.playableCells();
        return Math.min(source.playableCells(), (NoutCorpus.ZONES - rests) / 3);
    }

    private int[] familyRoots() {
        int[] order = new int[source.playableCells()];
        boolean[] used = new boolean[source.count];
        int cell = 0;
        while (!source.populated(cell)) cell++;
        for (int i = 0; i < order.length; i++) {
            int anchor = source.neighbor(cell, 0);
            order[i] = anchor;
            used[anchor] = true;
            for (int rank = 1; rank < source.count; rank++) {
                int other = source.neighbor(cell, rank), next = source.anchorCell(other);
                if (next >= 0 && !used[other]) { cell = next; break; }
            }
        }
        int[] roots = new int[familyCount()];
        for (int i = 0; i < roots.length; i++) roots[i] = order[i * order.length / roots.length];
        return roots;
    }

    private int duration(int fragment, int depth) throws IOException {
        int input = source.length(fragment);
        if (input > 32*RATE) throw new IOException("A source plate exceeds 32 seconds");
        int frames = input;
        if (depth != 0) {
            if (mode == CONVOLVE) {
                if (irFrames == 0) throw new IOException("Choose an impulse plate or WAV");
                if (tail && mix > 0) frames += irFrames - 1;
            } else if (mode == PVOC || mode == SINE) frames = Math.max(2, Math.round(input * (1 + (stretch * .01f - 1) * depth/2f)));
        }
        if (frames > 32*RATE) throw new IOException("A result exceeds 32 seconds. Reduce stretch or impulse length");
        return frames;
    }

    // previewCell is -1 for a whole field. A wet preview uses the same family gain as Build.
    NoutCorpus build(int previewCell, IntConsumer progress) throws IOException {
        check();
        if (previewCell >= 0 && !source.populated(previewCell)) throw new IOException("Choose a playable plate");
        if (mode == CONVOLVE) {
            boolean audible = false;
            for (int i = 0; i < 2*irFrames; i++) if (impulse[i] != 0) { audible = true; break; }
            if (!audible) throw new IOException("Choose an audible impulse or increase IR length");
        }
        int[] roots;
        if (previewCell >= 0) roots = new int[]{source.neighbor(previewCell, 0)};
        else if (families) roots = familyRoots();
        else {
            roots = new int[source.count];
            for (int i = 0; i < roots.length; i++) roots[i] = i;
        }
        if (roots.length == 0) throw new IOException("Leave space for three playable plates per family");
        int group = families ? 3 : 1;
        int count = roots.length * group;
        int[] lengths = new int[count];
        long total = 0;
        for (int i = 0; i < count; i++) {
            int depth = families ? i % group : 2;
            lengths[i] = duration(roots[i/group], depth);
            total += lengths[i];
        }
        if (total > NoutCorpus.ZONES * 2L * RATE) throw new IOException("Field exceeds 256 seconds. Reduce stretch or impulse length");
        boolean generate = mode == BREED || mode == LEARN;
        float[] dictionary = null;
        if (generate) {
            if (generation == null || generation.motion < -1 || generation.motion >= source.count
                    || generation.amount < 0 || generation.amount > 100
                    || generation.contour < 0 || generation.contour >= Generation.CONTOURS.length)
                throw new IOException("Invalid generation settings");
            if (mode == LEARN && generation.amount > 0) {
                int n = generation.examples.length;
                if (n < 1 || n > Generation.MAX_EXAMPLES) throw new IOException("Choose one to six learning plates");
                int[] spans = new int[2*n];
                int marksPerPlate=2*NoutCorpus.MARKERS;
                int[] marks=new int[n*marksPerPlate];
                for (int i=0;i<n;i++) {
                    int f=generation.examples[i];
                    if (f<0 || f>=source.count) throw new IOException("Invalid learning plate");
                    spans[2*i]=source.start(f);
                    spans[2*i+1]=source.length(f);
                    System.arraycopy(source.landmarks,f*marksPerPlate,marks,i*marksPerPlate,marksPerPlate);
                }
                dictionary=learn(source.pcm,spans,marks);
            }
        }
        short[] pcm = new short[(int)total*2];
        int at = 0;
        for (int g = 0; g < roots.length; g++) {
            int fragment = roots[g], input = source.length(fragment), start = source.start(fragment);
            float[][] wet = new float[group][];
            float peak = 1;
            for (int v = 0; v < group; v++) {
                check();
                int depth = families ? v : 2, frames = lengths[g*group+v];
                if (depth == 0 || (mode == CONVOLVE || mode == SELFSIM) && mix == 0) continue;
                if (generate && generation.amount == 0) continue;
                if ((generate || mode == SELFSIM) && families && depth == 2) {
                    wet[v] = wet[v-1].clone();
                    continue;
                }
                int motion = generate && generation.motion >= 0 ? generation.motion : fragment;
                int seed = generate ? 0x71c456a3 ^ (fragment*0x9e3779b9) ^ (generation.variation*0x85ebca6b) : 0;
                int voices = depth == 1 ? (64 + partials)/2 : partials;
                wet[v] = render(source.pcm, start, input, mode, frames, mode == PVOC ? blur * depth * .005f : mode == SELFSIM ? blur * .01f : 0f,
                        voices, impulse, irFrames, tail, source.start(motion), source.length(motion),
                        seed, dictionary, generate ? generation.contour : 0);
                for (float s : wet[v]) peak = Math.max(peak, Math.abs(s));
            }
            // Mix in floating point before measuring. A dry contribution can change the
            // peak through either reinforcement or cancellation with the impulse response.
            float[] platePeaks = new float[group];
            float familyPeak = 0;
            for (int v = 0; v < group; v++) {
                if (wet[v] == null) continue;
                int depth = families ? v : 2;
                float amount = (mode == CONVOLVE || mode == SELFSIM) ? mix * .005f * depth : 1f;
                if (generate) amount = generation.amount * .005f * depth;
                float[] plate = wet[v];
                float mixedPeak = 0;
                for (int i = 0; i < plate.length; i++) {
                    float dry = i < input*2 ? source.pcm[2*start+i] : 0;
                    plate[i] = plate[i] * (mode == SELFSIM ? 32768f : 32768f / peak) * amount + dry * (1 - amount);
                    mixedPeak = Math.max(mixedPeak, Math.abs(plate[i]));
                }
                platePeaks[v] = mixedPeak;
                familyPeak = Math.max(familyPeak, mixedPeak);
            }
            for (int v = 0; v < group; v++) {
                check();
                int samples = 2 * lengths[g*group+v];
                if (wet[v] == null) {
                    System.arraycopy(source.pcm, 2*start, pcm, at, samples);
                } else {
                    float reference = normalize == Normalize.FAMILY ? familyPeak : platePeaks[v];
                    // Leave signals at or below one PCM step alone, including FFT residue.
                    float gain = normalize != Normalize.OFF && reference > 1f ? PEAK_TARGET / reference : 1f;
                    for (int i = 0; i < samples; i++) {
                        int sample = Math.round(wet[v][i] * gain);
                        pcm[at+i] = (short)Math.max(-32768, Math.min(32767, sample));
                    }
                }
                at += samples;
            }
            progress.accept(80*(g+1)/roots.length);
        }

        int[] anchors;
        if (previewCell >= 0) anchors = new int[]{count-1};
        else if (!families) {
            anchors = new int[source.cells];
            for (int c = 0; c < anchors.length; c++) anchors[c] = source.neighbor(c,0);
        } else {
            int cells = count + source.cells - source.playableCells();
            anchors = new int[cells];
            Arrays.fill(anchors,-1);
            int rows = Math.max(1, Math.round((float)Math.sqrt(cells * .55)));
            int f = 0;
            for (int row = 0; row < rows; row++) {
                int begin = row*cells/rows, end = (row+1)*cells/rows;
                for (int j = begin; j < end && f < count; j++)
                    anchors[(row & 1) == 0 ? j : end-1-(j-begin)] = f++;
            }
        }
        return assemble(pcm, lengths, anchors, previewCell < 0 && !families && source.legacy,
                previewCell < 0 && !families && source.fixedEdgeRests,
                value -> { check(); progress.accept(80 + value/5); });
    }

    private void check() throws java.io.InterruptedIOException {
        if (cancelled) throw new java.io.InterruptedIOException("Render cancelled");
    }

    interface Progress { void update(int percent) throws IOException; }

    static NoutCorpus assemble(short[] pcm, int[] lengths, int[] anchors, boolean legacy,
                               boolean edgeRests, Progress progress) throws IOException {
        int count = lengths.length, cells = anchors.length;
        int[] index = new int[2+(2+cells)*count];
        index[0] = count;
        index[1] = cells;
        short[] spectra = new short[2*count*NoutCorpus.SPECTRAL_FRAMES];
        float[] features = new float[15*count], traits = new float[5*count];
        int offset = 0;
        for (int f = 0; f < count; f++) {
            progress.update(f*100/count);
            index[2+2*f] = offset;
            index[3+2*f] = lengths[f];
            measure(pcm, offset, lengths[f], features, spectra, f);
            traits[5*f] = (float)Math.log1p(Math.max(0, features[15*f+12]));
            traits[5*f+1] = features[15*f+13];
            traits[5*f+2] = features[15*f+14];
            traits[5*f+3] = lengths[f];
            traits[5*f+4] = f;
            offset += lengths[f];
        }
        for (int d = 0; d < 5; d++) {
            float lo = Float.MAX_VALUE, hi = -Float.MAX_VALUE;
            for (int i=d; i<traits.length; i+=5) { lo=Math.min(lo,traits[i]); hi=Math.max(hi,traits[i]); }
            for (int i=d; i<traits.length; i+=5) traits[i] = hi == lo ? .5f : (traits[i]-lo)/(hi-lo);
        }
        double[] scale = new double[15];
        for (int d=0; d<15; d++) {
            double mean=0, variance=0;
            for (int i=d; i<features.length; i+=15) mean += features[i]/(double)count;
            for (int i=d; i<features.length; i+=15) variance += Math.pow(features[i]-mean,2)/count;
            scale[d]=(d<12 ? .55 : d==14 ? .25 : 1)/Math.max(1e-8,variance);
        }
        for (int c=0; c<cells; c++) {
            int anchor=anchors[c], base=2+(2+c)*count;
            if (anchor < 0) { Arrays.fill(index,base,base+count,-1); continue; }
            double[] distance = new double[count];
            Integer[] order = new Integer[count];
            for (int f=0; f<count; f++) {
                order[f]=f;
                for (int d=0; d<15; d++) {
                    double delta=features[15*f+d]-features[15*anchor+d];
                    distance[f]+=scale[d]*delta*delta;
                }
            }
            distance[anchor]=-1;
            Arrays.sort(order, java.util.Comparator.comparingDouble(f -> distance[f]));
            for (int f=0; f<count; f++) index[base+f]=order[f];
        }
        progress.update(100);
        return new NoutCorpus(new Object[]{pcm,index,traits,spectra},legacy,edgeRests,true);
    }
}
