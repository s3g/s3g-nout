package com.s3g.nout;

/** Parallel pre-send processing. Each head reads its own rolling stereo history. */
final class NoutLayerEffects {
    static final class NativePlan {
        // Effect id and up to four parameters per corner.
        final int[] slots = new int[NoutLayerPatch.COUNT * 5];
        final float[] envelopes = new float[(NoutLayerPatch.COUNT + 1) * BLOCK * NoutEngine.COUNT
                + NoutEngine.COUNT * 2 + 1];
        int sounding, replaced;
    }

    static final class Settings {
        final NoutLayerPatch.Corner[] corners = new NoutLayerPatch.Corner[NoutLayerPatch.COUNT];

        Settings() {
            for (int i = 0; i < corners.length; i++) corners[i] = new NoutLayerPatch.Corner(NoutLayerPatch.DEFAULTS[i]);
        }

        Settings(Settings from) {
            for (int i = 0; i < corners.length; i++) corners[i] = new NoutLayerPatch.Corner(from.corners[i]);
        }
    }

    private static final class Slot {
        final NoutLayerTone.Parameters tone = new NoutLayerTone.Parameters();
        NoutLayerPatch.Corner corner;
        float gain = 1;
        int window, repeats;
        float gate;

        void configure(NoutLayerPatch.Corner next, int rate, int pitchStride, boolean nativeProcessing) {
            corner = next;
            if (nativeProcessing) return;
            int[] values = next.values;
            if (next.effect == NoutLayerPatch.Effect.STUTTER || next.effect == NoutLayerPatch.Effect.RERUN) {
                boolean stutter = next.effect == NoutLayerPatch.Effect.STUTTER;
                window = rate * values[0] / 1000;
                repeats = stutter ? 8 : values[1];
                gate = stutter ? values[1] * .01f : 1;
            }
            tone.configure(next, rate, pitchStride);
        }
    }

    private static final int BLOCK = NoutEngine.BLOCK;
    private static final class Cursor {
        final float[][] weights = new float[NoutLayerPatch.COUNT][BLOCK];
        final float[] dry = new float[BLOCK], regionGains = new float[NoutLayerPatch.COUNT];
        float x, y, targetX, targetY, nextX, nextY;
        float blendX = Float.NaN, blendY = Float.NaN;
        volatile float shownX, shownY;
        double motionFrame, duration;
        int sounding;
        NoutLayerMotion.Take motion;
        boolean held, looping;

        void move(float horizontal, float vertical, boolean touching) {
            targetX = horizontal;
            targetY = vertical;
            held = touching;
            if (held || !looping) {
                shownX = targetX;
                shownY = targetY;
            }
        }

        void setMotion(NoutLayerMotion.Take take, boolean play) {
            if (take != motion) motionFrame = 0;
            motion = take;
            looping = play && motion != null;
        }
    }

    private final History[] heads = new History[NoutEngine.COUNT];
    private final Cursor[] cursors;
    private final float[] amount = new float[NoutEngine.COUNT], targetAmount = new float[NoutEngine.COUNT];
    private final Slot[] slots = new Slot[NoutLayerPatch.COUNT];
    private final float[] fieldPoint = new float[2];
    private final float[] fieldX = new float[NoutLayerField.COUNT], fieldY = new float[NoutLayerField.COUNT],
            fieldBias = new float[NoutLayerField.COUNT];
    private NoutLayerField.Layout fieldLayout = NoutLayerField.DEFAULT;
    private boolean fieldMoving;
    private int rate;
    private int pitchStride = 2;
    private final boolean thor;
    private Settings settings = new Settings();
    private float smoothing;
    private boolean visible, active, nativeProcessing;
    private NativePlan nativePlan;

    NoutLayerEffects() { this(NoutPerformance.STANDARD); }

    NoutLayerEffects(NoutPerformance performance) {
        thor = performance.high;
        cursors = new Cursor[thor ? NoutEngine.COUNT : 1];
        for (int i = 0; i < cursors.length; i++) cursors[i] = new Cursor();
        for (int i = 0; i < heads.length; i++) {
            heads[i] = new History(i);
            amount[i] = targetAmount[i] = 1;
        }
        for (int i = 0; i < slots.length; i++) slots[i] = new Slot();
    }

    void prepare(int sampleRate, boolean nativeProcessing) {
        rate = sampleRate;
        this.nativeProcessing = nativeProcessing;
        if (nativeProcessing && nativePlan == null) nativePlan = new NativePlan();
        smoothing = (float) -Math.expm1(-1.0 / (rate * .009));
        if (!nativeProcessing) for (History head : heads) head.prepare(rate);
        for (int i = 0; i < slots.length; i++) {
            slots[i].configure(settings.corners[i], rate, pitchStride, nativeProcessing);
            slots[i].gain = 1;
        }
        System.arraycopy(targetAmount, 0, amount, 0, amount.length);
        for (Cursor cursor : cursors) {
            cursor.x = cursor.shownX = cursor.targetX;
            cursor.y = cursor.shownY = cursor.targetY;
            cursor.blendX = Float.NaN;
        }
        for (int i = 0; i < fieldX.length; i++) {
            fieldX[i] = fieldLayout.x(i);
            fieldY[i] = fieldLayout.y(i);
            fieldBias[i] = fieldLayout.bias(i);
        }
        fieldMoving = false;
    }

    void show(boolean show) { visible = show; }

    void setAmount(int head, float mix) { targetAmount[head] = mix; }

    void set(Settings values) {
        settings = values;
        int pitchCorners = 0;
        for (NoutLayerPatch.Corner corner : values.corners) {
            if (corner.effect == NoutLayerPatch.Effect.PITCH) pitchCorners++;
        }
        pitchStride = thor ? 2 : pitchCorners >= 3 ? 6 : pitchCorners == 2 ? 4 : 2;
    }

    void move(float horizontal, float vertical, boolean touching) {
        for (Cursor cursor : cursors) cursor.move(horizontal, vertical, touching);
    }

    private Cursor cursor(int head) { return cursors[thor ? head : 0]; }

    void move(int head, float horizontal, float vertical, boolean touching) {
        cursor(head).move(horizontal, vertical, touching);
    }

    void setMotion(int head, NoutLayerMotion.Take take, boolean play) { cursor(head).setMotion(take, play); }

    float shownX(int head) { return cursor(head).shownX; }
    float shownY(int head) { return cursor(head).shownY; }

    void setFieldLayout(NoutLayerField.Layout layout) {
        if (!thor || layout == fieldLayout) return;
        fieldLayout = layout;
        fieldMoving = true;
    }

    int processingWeight() {
        return processingWet() ? 3 : visible || fieldMoving ? 1 : 0;
    }

    boolean processingWet() {
        for (int head = 0; head < targetAmount.length; head++) {
            if (targetAmount[head] <= 0) continue;
            Cursor cursor = cursor(head);
            updateFieldGains(cursor, cursor.targetX, cursor.targetY);
            for (int i = 0; i < slots.length; i++) {
                if (settings.corners[i].effect != NoutLayerPatch.Effect.DRY
                        && (cursor.looping || weight(cursor, i, cursor.targetX, cursor.targetY) > .0001f)) return true;
            }
        }
        return false;
    }

    private void updateFieldGains(Cursor cursor, float x, float y) {
        if (!thor || (cursor.blendX == x && cursor.blendY == y)) return;
        NoutLayerField.toSurface(x, y, fieldPoint);
        NoutLayerField.gainsAt(fieldPoint[0], fieldPoint[1], fieldX, fieldY, fieldBias, cursor.regionGains);
        cursor.blendX = x;
        cursor.blendY = y;
    }

    private float weight(Cursor cursor, int index, float x, float y) {
        if (thor) return cursor.regionGains[index];
        return ((index & 1) == 0 ? 1 - x : x) * (index < 2 ? 1 - y : y);
    }

    boolean active() { return active; }

    void begin(boolean transport) {
        boolean needed = visible || fieldMoving || processingWet();
        if (!needed && active) {
            for (Cursor cursor : cursors) {
                updateFieldGains(cursor, cursor.x, cursor.y);
                for (int i = 0; i < slots.length; i++) {
                    needed |= slots[i].corner.effect != NoutLayerPatch.Effect.DRY
                            && weight(cursor, i, cursor.x, cursor.y) > .0001f;
                }
            }
        }
        if (!needed) {
            if (active && !nativeProcessing) for (History head : heads) head.reset();
            active = false;
            return;
        }
        active = true;
        if (nativeProcessing) nativePlan.replaced = 0;
        for (int i = 0; i < slots.length; i++) {
            Slot slot = slots[i];
            NoutLayerPatch.Corner next = settings.corners[i];
            if (slot.corner != next || !nativeProcessing && slot.corner.effect == NoutLayerPatch.Effect.PITCH
                    && slot.tone.pitch.stride != pitchStride) {
                boolean replacing = slot.corner.effect != next.effect;
                if (!replacing || slot.gain == 0 || slot.corner.effect == NoutLayerPatch.Effect.DRY) {
                    slot.configure(next, rate, pitchStride, nativeProcessing);
                    if (replacing) {
                        slot.gain = 0;
                        if (nativeProcessing) nativePlan.replaced |= 1 << i;
                        else for (History head : heads) head.voices[i].reset();
                    }
                }
            }
        }
        for (Cursor cursor : cursors) {
            cursor.sounding = 0;
            cursor.duration = cursor.looping ? cursor.motion.milliseconds * (rate / 1000.0) : 0;
            cursor.nextX = cursor.targetX;
            cursor.nextY = cursor.targetY;
        }
        for (int frame = 0; frame < BLOCK; frame++) {
            if (fieldMoving) smoothFieldLayout();
            for (int region = 0; region < slots.length; region++) {
                Slot slot = slots[region];
                if (slot.corner.effect != NoutLayerPatch.Effect.DRY) {
                    slot.gain = approach(slot.gain, slot.corner.effect == settings.corners[region].effect ? 1 : 0);
                }
            }
            for (Cursor cursor : cursors) updateCursor(cursor, frame, transport);
        }
        for (Cursor cursor : cursors) {
            if (!cursor.held) {
                cursor.shownX = cursor.x;
                cursor.shownY = cursor.y;
            }
        }
    }

    private void updateCursor(Cursor cursor, int frame, boolean transport) {
        if (cursor.looping && !cursor.held) {
            // Evaluate recorded motion at 3 kHz at 48 kHz, and smooth position at audio rate.
            if ((frame & 15) == 0) {
                double phase = cursor.motionFrame / cursor.duration;
                cursor.nextX = cursor.motion.at(cursor.motion.x, phase);
                cursor.nextY = cursor.motion.at(cursor.motion.y, phase);
            }
            if (transport && ++cursor.motionFrame >= cursor.duration) cursor.motionFrame -= cursor.duration;
        }
        cursor.x = approach(cursor.x, cursor.nextX);
        cursor.y = approach(cursor.y, cursor.nextY);
        updateFieldGains(cursor, cursor.x, cursor.y);
        float wet = 0;
        for (int region = 0; region < slots.length; region++) {
            Slot slot = slots[region];
            float level = slot.corner.effect == NoutLayerPatch.Effect.DRY ? 0
                    : weight(cursor, region, cursor.x, cursor.y) * slot.gain;
            cursor.weights[region][frame] = level;
            if (level >= .0001f) cursor.sounding |= 1 << region;
            wet += thor ? level * level : level;
        }
        float dryWeight = Math.max(0, 1 - wet);
        cursor.dry[frame] = thor ? (float) Math.sqrt(dryWeight) : dryWeight;
    }

    private void smoothFieldLayout() {
        fieldMoving = false;
        for (int i = 0; i < fieldX.length; i++) {
            fieldX[i] = approach(fieldX[i], fieldLayout.x(i));
            fieldY[i] = approach(fieldY[i], fieldLayout.y(i));
            fieldBias[i] = approach(fieldBias[i], fieldLayout.bias(i));
            fieldMoving |= fieldX[i] != fieldLayout.x(i) || fieldY[i] != fieldLayout.y(i)
                    || fieldBias[i] != fieldLayout.bias(i);
        }
        for (Cursor cursor : cursors) cursor.blendX = Float.NaN;
    }

    private float approach(float current, float target) {
        return Math.abs(current - target) < .0001f ? target : current + (target - current) * smoothing;
    }

    NativePlan nativePlan() {
        if (!active) return null;
        int offset = 0;
        nativePlan.sounding = 0;
        for (int i = 0; i < slots.length; i++) {
            NoutLayerPatch.Corner corner = slots[i].corner;
            nativePlan.slots[5 * i] = corner.effect.ordinal();
            System.arraycopy(corner.values, 0, nativePlan.slots, 5 * i + 1, corner.values.length);
            for (int field = corner.values.length + 1; field < 5; field++) nativePlan.slots[5 * i + field] = 0;
        }
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            Cursor cursor = cursor(head);
            for (float[] weights : cursor.weights) {
                System.arraycopy(weights, 0, nativePlan.envelopes, offset, BLOCK);
                offset += BLOCK;
            }
            System.arraycopy(cursor.dry, 0, nativePlan.envelopes, offset, BLOCK);
            offset += BLOCK;
            nativePlan.sounding |= cursor.sounding << (head * NoutLayerPatch.COUNT);
        }
        System.arraycopy(amount, 0, nativePlan.envelopes, offset, amount.length);
        offset += amount.length;
        System.arraycopy(targetAmount, 0, nativePlan.envelopes, offset, targetAmount.length);
        nativePlan.envelopes[offset + targetAmount.length] = smoothing;
        return nativePlan;
    }

    void restoreAmounts(float[] values, int offset) {
        System.arraycopy(values, offset, amount, 0, amount.length);
    }

    void process(int index, float[] source, boolean audible) {
        History head = heads[index];
        Cursor cursor = cursor(index);
        head.pitchStride = pitchStride;
        if (!audible) {
            head.reset();
            return;
        }
        float mix = amount[index], target = targetAmount[index];
        if (mix == 0 && target == 0) {
            head.reset();
            return;
        }
        for (int frame = 0, i = 0; frame < BLOCK; frame++, i += 2) {
            mix = approach(mix, target);
            head.capture(source[i], source[i + 1], 1 - mix * (1 - cursor.dry[frame]));
            for (int corner = 0; corner < slots.length; corner++) {
                if ((cursor.sounding & (1 << corner)) != 0) {
                    head.voices[corner].mix(head, slots[corner], cursor.weights[corner][frame] * mix, rate);
                }
            }
            source[i] = head.left;
            source[i + 1] = head.right;
            head.advance();
        }
        for (int i = 0; i < slots.length; i++) {
            if ((cursor.sounding & (1 << i)) == 0) head.voices[i].sleep();
        }
        amount[index] = mix;
    }

    static final class History {
        private float[] pcm = new float[2];
        private int frames, write, valid, lead, fadeFrames;
        private final Voice[] voices = new Voice[NoutLayerPatch.COUNT];
        private final NoutLayerBlur.Decimator blurInput = new NoutLayerBlur.Decimator();
        final NoutLayerPitch.Input pitchInput = new NoutLayerPitch.Input();
        private int blurAt = -1;
        private int pitchAt = -1;
        private int pitchStride;
        private float blurMid;
        float left, right, liveLeft, liveRight;

        History(int head) {
            for (int i = 0; i < voices.length; i++) voices[i] = new Voice(head * voices.length + i);
        }

        void prepare(int rate) {
            frames = rate * 2 + 2;
            if (pcm.length != frames * 2) pcm = new float[frames * 2];
            lead = rate * 120 / 1000;
            fadeFrames = Math.max(1, rate * 6 / 1000);
            for (Voice voice : voices) voice.tone.prepare(rate);
            reset();
        }

        void reset() {
            if (valid == 0) return;
            write = valid = 0;
            blurAt = -1;
            blurInput.reset();
            pitchAt = -1;
            pitchInput.reset();
            for (Voice voice : voices) voice.reset();
        }

        void capture(float inL, float inR, float dry) {
            liveLeft = inL;
            liveRight = inR;
            pcm[write * 2] = inL;
            pcm[write * 2 + 1] = inR;
            valid = Math.min(frames, valid + 1);
            left = inL * dry;
            right = inR * dry;
        }

        void advance() { if (++write == frames) write = 0; }

        float blurSample() {
            if (blurAt != write) {
                int previous = write == 0 ? frames - 1 : write - 1;
                if (blurAt != previous) blurInput.reset();
                blurMid = blurInput.tick((liveLeft + liveRight) * .5f);
                blurAt = write;
            }
            return blurMid;
        }

        void preparePitchInput() {
            if (pitchAt == write) return;
            int previous = write == 0 ? frames - 1 : write - 1;
            if (pitchAt != previous) pitchInput.reset();
            pitchInput.tick(liveLeft, liveRight, pitchStride);
            pitchAt = write;
        }

        boolean has(float lag) { return valid > lag + 2; }

        float read(float lag, int channel) {
            // Wrap the integer index before interpolating. A float just below zero
            // can round up to frames when the full history length is added.
            int whole = (int) lag;
            int recent = write - whole;
            if (recent < 0) recent += frames;
            int earlier = recent == 0 ? frames - 1 : recent - 1;
            float value = pcm[recent * 2 + channel];
            return value + (pcm[earlier * 2 + channel] - value) * (lag - whole);
        }

        private void live(float gain) {
            left += liveLeft * gain;
            right += liveRight * gain;
        }

        private void add(double position, float weight) {
            int first = (int) position;
            int next = first + 1 == frames ? 0 : first + 1;
            float u = (float) (position - first);
            int a = first * 2, b = next * 2;
            left += (pcm[a] + (pcm[b] - pcm[a]) * u) * weight;
            right += (pcm[a + 1] + (pcm[b + 1] - pcm[a + 1]) * u) * weight;
        }

        private void addFrame(int position, float weight) {
            int index = (position >= frames ? position - frames : position) * 2;
            left += pcm[index] * weight;
            right += pcm[index + 1] * weight;
        }

        private double wrap(double at) {
            return at < 0 ? at + frames : at >= frames ? at - frames : at;
        }
    }

    private static final class Voice {
        private final Repeat repeat = new Repeat();
        private final NoutLayerTone.Voice tone;
        private final NoutLayerBlur blur;
        private int brakeAge, brakeFrames, recoveryFrames;
        private float brakeReverse, brakeStep, recoveryStep;
        private double brakePosition;
        private boolean awake;

        Voice(int seed) {
            tone = new NoutLayerTone.Voice(seed);
            blur = new NoutLayerBlur(seed);
        }

        void sleep() { if (awake) reset(); }

        void reset() {
            repeat.reset();
            tone.reset();
            blur.reset();
            brakeAge = 0;
            awake = false;
        }

        void mix(History in, Slot slot, float weight, int rate) {
            if (weight < .0001f) {
                in.live(weight);
                sleep();
                return;
            }
            awake = true;
            switch (slot.corner.effect) {
                case STUTTER:
                case RERUN:
                    repeat.mix(in, slot.window, slot.repeats, slot.corner.effect == NoutLayerPatch.Effect.STUTTER,
                            slot.gate, weight);
                    break;
                case SPOOL:
                    brake(in, slot.corner.values, weight, rate);
                    break;
                case FILTER:
                    tone.filter(in, slot.tone, weight);
                    break;
                case ROTARY:
                    tone.rotary(in, slot.tone, weight);
                    break;
                case PITCH:
                    tone.pitch(in, slot.tone, weight);
                    break;
                case BLUR:
                    blur.mix(in, slot.tone, weight);
                    break;
                case DRY:
                    in.live(weight);
                    break;
            }
        }

        private void brake(History in, int[] values, float weight, int rate) {
            if (in.valid <= in.lead) {
                brakeAge = 0;
                in.live(weight);
                return;
            }
            if (brakeAge == 0) {
                brakePosition = in.wrap(in.write - in.lead);
                brakeFrames = rate * values[0] / 1000;
                brakeReverse = values[1] * .01f;
                recoveryFrames = rate * values[2] / 1000;
                brakeStep = 1f / brakeFrames;
                recoveryStep = 1f / recoveryFrames;
            }
            int pass = brakeFrames + recoveryFrames;
            float phase = brakeAge < brakeFrames ? brakeAge * brakeStep : (pass - brakeAge) * recoveryStep;
            float speed = 1 - (1 + brakeReverse) * smooth(phase);
            float engaged = smooth(Math.min(brakeAge, pass - brakeAge) / (in.fadeFrames * 3f));
            float level = smooth(Math.abs(speed) * 10f);
            in.add(brakePosition, weight * engaged * level);
            in.live(weight * (1 - engaged));
            brakePosition = in.wrap(brakePosition + speed);
            if (++brakeAge >= pass) brakeAge = 0;
        }
    }

    private static final class Repeat {
        private int age, cycle, start, outgoing, length;
        private float open, edge, edgeStep, seamStep;
        private boolean captured, rejoining;

        void reset() {
            captured = rejoining = false;
            cycle = age = 0;
        }

        void mix(History history, int desired, int repeats, boolean gated, float width, float weight) {
            if (weight < .0001f || history.valid <= desired) {
                reset();
                history.live(weight);
                return;
            }
            if (!captured) {
                captured = true;
                length = desired;
                start = (int) history.wrap(history.write - length);
            }
            if (age == 0) {
                if (cycle >= repeats || length != desired) {
                    outgoing = start;
                    length = desired;
                    start = (int) history.wrap(history.write - length);
                    cycle = 0;
                    rejoining = true;
                }
                open = width * (length - history.fadeFrames);
                edge = Math.min(history.fadeFrames, open * .35f);
                edgeStep = 1 / edge;
                seamStep = 1f / history.fadeFrames;
            }
            int seam = history.fadeFrames;
            int span = length - seam;
            if (gated && age >= open) {
                advance(span);
                return;
            }
            float gain = weight;
            if (cycle == 0 && age < seam && !rejoining) {
                float in = smooth(age * seamStep);
                history.live(gain * (1 - in));
                gain *= in;
            }
            if (gated) {
                if (age < edge) gain *= smooth(age * edgeStep);
                if (age > open - edge) gain *= smooth((open - age) * edgeStep);
            }
            if (rejoining && age < seam) {
                float cross = smooth(age * seamStep);
                history.addFrame(outgoing + seam + age, gain * (1 - cross));
                gain *= cross;
            } else if (age >= seam) rejoining = false;
            if (age > span - seam) {
                float blend = smooth((age - span + seam) * seamStep);
                history.addFrame(start + seam + age, gain * (1 - blend));
                history.addFrame(start + age - span + seam, gain * blend);
            } else history.addFrame(start + seam + age, gain);
            advance(span);
        }

        private void advance(int span) {
            if (++age >= span) {
                age = 0;
                cycle++;
            }
        }
    }

    private static float smooth(float x) {
        float u = Math.min(1, Math.max(0, x));
        return u * u * (3 - 2 * u);
    }
}
