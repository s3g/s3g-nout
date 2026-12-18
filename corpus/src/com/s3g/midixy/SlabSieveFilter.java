package com.s3g.midixy;

import static com.s3g.midixy.SlabScreen.Response;

/** One stereo response per path. All delay and filter storage is reserved before playback. */
final class SlabSieveFilter {
    private final int rate;
    private final float slew, fastK;
    private final float[] mixes = new float[Response.values().length];
    private final float[] g = new float[3], gGoal = new float[3], low = new float[6], band = new float[6];
    private final float[] history;
    private int cutoff = -1, amount = -1, shape = -1, write, valid, start, length, read, seam;
    private long articulation = Long.MIN_VALUE;
    private Response mode = Response.AMP;
    private float lpL, lpR, coefficient, target, fast, slow, slowK, sense, damping, decay, memoryGain;
    private boolean frozen;
    float left, right;

    SlabSieveFilter(int rate) {
        this.rate = rate;
        slew = 1f / Math.max(1, rate * .005f);
        fastK = (float) -Math.expm1(-1 / (.0015 * rate));
        history = new float[2 * (rate * SlabScreen.memoryMs(100) / 1000 + 2)];
    }

    void clear() {
        lpL = lpR = fast = slow = 0;
        java.util.Arrays.fill(mixes, 0);
        java.util.Arrays.fill(low, 0);
        java.util.Arrays.fill(band, 0);
        valid = write = length = 0;
        frozen = false;
    }

    boolean prepare(SlabScreen.Contact c) {
        Response next = c == null ? Response.AMP : c.response;
        if (c != null && articulation != c.articulation) {
            valid = length = 0;
            frozen = false;
            articulation = c.articulation;
        }
        if (c != null && (c.cutoff != cutoff || c.amount != amount || c.shape != shape || mode != next)) {
            if (next == Response.MEMORY && next != mode) {
                valid = length = 0;
                frozen = false;
            }
            double hz = Math.min(rate * .45, SlabScreen.cutoffHz(c.cutoff));
            double t = Math.tan(Math.PI * hz / rate);
            target = (float) (t / (1 + t));
            if (cutoff < 0)
                coefficient = target;
            cutoff = c.cutoff;
            amount = c.amount;
            shape = c.shape;
            slowK = (float) -Math.expm1(-1000. / (rate * SlabScreen.decayMs(shape)));
            sense = 1 + .12f * amount;
            damping = 1f / (1 + (100 - shape) * .08f);
            double spacing = Math.pow(2, Math.round(3 + .21f * amount) / 12.);
            for (int k = 0; k < 3; k++) {
                double center = k == 0 ? hz / spacing : k == 1 ? hz : hz * spacing;
                gGoal[k] = (float) Math.tan(Math.PI * Math.min(.43, center / rate));
            }
            if (mode != Response.BANDS)
                System.arraycopy(gGoal, 0, g, 0, 3);
            decay = (float) Math.exp(-1000. / (rate * SlabScreen.tailMs(shape)));
        }
        mode = next;
        if (mode != Response.AMP)
            return true;
        for (float mix : mixes)
            if (mix > 0)
                return true;
        return false;
    }

    private float mix(Response r) {
        int i = r.ordinal();
        return mixes[i] = mode == r ? Math.min(1, mixes[i] + slew) : Math.max(0, mixes[i] - slew);
    }

    private float bands(float input, int ch) {
        float sum = 0;
        for (int k = 0; k < 3; k++) {
            int i = 2 * k + ch;
            float hp = (input - low[i] - (damping + g[k]) * band[i]) / (1 + g[k] * (g[k] + damping));
            float bp = band[i] + g[k] * hp;
            low[i] += 2 * g[k] * bp;
            band[i] = bp + g[k] * hp;
            sum += damping * bp;
        }
        return sum * .65f;
    }

    private float history(int offset, int ch) {
        return history[2 * ((start + offset) % (history.length / 2)) + ch];
    }

    void apply(float l, float r, float open) {
        float lo = mix(Response.LOW), hi = mix(Response.HIGH), hit = mix(Response.TRANSIENT),
              body = mix(Response.BODY);
        float bands = mix(Response.BANDS), memory = mix(Response.MEMORY), a = 0, b = 0;
        if (lo + hi > 0) {
            coefficient += slew * (target - coefficient);
            float dl = coefficient * (l - lpL), dr = coefficient * (r - lpR);
            float fl = lpL + dl, fr = lpR + dr;
            lpL = fl + dl;
            lpR = fr + dr;
            a = lo * fl + hi * (l - fl);
            b = lo * fr + hi * (r - fr);
        }
        if (hit + body > 0) {
            float level = Math.max(Math.abs(l), Math.abs(r));
            fast += fastK * (level - fast);
            slow += slowK * (level - slow);
            float attack = Math.max(0, Math.min(1, (fast - slow) * sense / (fast + .00005f)));
            float gain = hit * attack + body * (1 - attack);
            a += l * gain;
            b += r * gain;
        }
        if (bands > 0) {
            for (int k = 0; k < 3; k++) g[k] += slew * (gGoal[k] - g[k]);
            a += bands * bands(l, 0);
            b += bands * bands(r, 1);
        }
        if (memory > 0) {
            int capacity = history.length / 2;
            if (frozen && open > .94f) {
                frozen = false;
                valid = 0;
            }
            if (!frozen && open < .65f && valid >= 8) {
                length = Math.min(valid, rate * SlabScreen.memoryMs(amount) / 1000);
                start = (write + capacity - length) % capacity;
                read = 0;
                seam = Math.min(length / 4, Math.max(1, rate / 250));
                memoryGain = 1;
                frozen = true;
            }
            if (frozen) {
                float x = history(read, 0), y = history(read, 1);
                if (read >= length - seam) {
                    int i = read - length + seam;
                    float t = (i + 1f) / seam;
                    x += t * (history(i, 0) - x);
                    y += t * (history(i, 1) - y);
                }
                a += memory * memoryGain * x;
                b += memory * memoryGain * y;
                memoryGain *= decay;
                if (++read == length)
                    read = seam;
            } else if (open >= .65f) {
                history[2 * write] = l;
                history[2 * write + 1] = r;
                write = (write + 1) % capacity;
                valid = Math.min(capacity, valid + 1);
            }
        }
        left = open * l + (1 - open) * a;
        right = open * r + (1 - open) * b;
    }
}
