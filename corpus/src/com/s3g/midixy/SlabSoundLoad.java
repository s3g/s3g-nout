package com.s3g.midixy;

import static com.s3g.midixy.NoutSamplePatch.*;

/** Stage all six sounds before saving one undo entry. A null slot is untouched. */
final class SlabSoundLoad {
    final NoutSamplePatch[] targets = new NoutSamplePatch[GestureEngine.LANES];
    int count;

    private SlabSoundLoad() {}

    static SlabSoundLoad single(RoutSynth bank, NoutSamplePatch sound, int path) {
        SlabSoundLoad plan = new SlabSoundLoad();
        if (!bank.soundAssigned(path) || !sound.same(bank.samplePatch(path))) {
            plan.targets[path] = sound;
            plan.count = 1;
        }
        return plan;
    }

    SlabSoundLoad(RoutSynth bank, NoutSamplePatch source, int selected, boolean fill, int range) {
        for (int lane = 0; lane < targets.length; lane++) {
            if (fill && bank.soundAssigned(lane)) continue;
            // Spread the paths to either side of the highlighted preset. The selected path is the reference.
            int rank = (lane - selected + targets.length) % targets.length;
            float offset = (rank % 2 == 0 ? -1f : 1f) * ((rank + 1) / 2) / 3f * range * .01f;
            NoutSamplePatch patch = vary(source, offset);
            if (bank.soundAssigned(lane) && patch.same(bank.samplePatch(lane))) continue;
            targets[lane] = patch;
            count++;
        }
    }

    void apply(RoutSynth bank) {
        for (int lane = 0; lane < targets.length; lane++)
            if (targets[lane] != null) bank.setSamplePatch(lane, targets[lane]);
    }

    private static NoutSamplePatch vary(NoutSamplePatch p, float amount) {
        if (amount == 0) return p;
        switch (p.engine) {
            case SAMPLE:
                return shift(shift(p, POSITION, 20 * amount), FIELD, -30 * amount);
            case GRAINS:
                return shift(scale(p, SIZE, amount), DENSITY, -p.values[DENSITY] * .5f * amount);
            case WEAVE:
                if (p.values[LAYERS] == 0) return scale(scale(p, SIZE, amount), DENSITY, -amount);
                return shift(scale(p, WEAVE_LENGTH, amount), PHASE, 30 * amount);
            case PULSAR:
                int clock = p.values[PULSE_RATE] == 0 ? DENSITY : PULSE_RATE;
                return scale(scale(p, clock, amount), FORM, -amount);
            case MOTION: return scale(shift(p,SCAN_RATE,35*amount),MOTION_SPAN,amount);
            case WAVESETS: return shift(shift(p,CYCLES,6*amount),REPEATS,3*amount);
            case STOCHASTIC: return shift(shift(p,TIME_DEFORM,35*amount),AMP_DEFORM,-25*amount);
            case FORMANT: return shift(shift(p,FORM_SHIFT,8*amount),SCAN_RATE,30*amount);
            case SEAM: return shift(shift(p,TOLERANCE,125*amount),PAIR_PULL,28*amount);
            case SHEAR: return shift(shift(p,REACH,160*amount),FAN_SPREAD,50*amount);
            case DENDRITE: return shift(shift(p,INTERVAL_SCALE,40*amount),GROW_SPACING,25*amount);
            case STIPPLE: return shift(shift(p,CLUMP,5*amount),CONTRAST,30*amount);
            case ETCH: return shift(shift(p,RANK_STEP,3*amount),BEND,7*amount);
            case SPALL: return shift(shift(p,SPACING,20*amount),BAND_WIDTH,40*amount);
            default: return p;
        }
    }

    private static NoutSamplePatch scale(NoutSamplePatch p, int param, float amount) {
        return shift(p, param, p.values[param] * (float)(Math.pow(2, amount * .75) - 1));
    }

    private static NoutSamplePatch shift(NoutSamplePatch p, int id, float delta) {
        Control c = CONTROLS[id];
        // At a range edge, turn the offset inward instead of making half the bank identical.
        float position = p.values[id] + delta;
        if (position < c.min) position = c.min + .5f * (c.min - position);
        else if (position > c.max) position = c.max - .5f * (position - c.max);
        return p.with(id, Math.max(c.min, Math.min(c.max, Math.round(position))));
    }
}
