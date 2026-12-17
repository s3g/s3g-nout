package com.s3g.midixy;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.s3g.midixy.RoutModulation.Parameter.LEVEL;

/** Resolves control-rate modulation while keeping the saved mixer and patch values intact. */
final class RoutModulationMixer {
    private final RoutModulation.Frame frame = new RoutModulation.Frame();
    private final float[][] sources = new float[GestureEngine.MIDI_BANKS][RoutModulation.SOURCES];
    private final float[][] motion = new float[GestureEngine.MIDI_BANKS][GestureEngine.LANES * 2];
    private final long[] lastSample = new long[GestureEngine.MIDI_BANKS];
    private final Strip[][] strips = new Strip[GestureEngine.MIDI_BANKS][GestureEngine.LANES];

    RoutModulationMixer() {
        for (Strip[] bank : strips) Arrays.setAll(bank, i -> new Strip());
        for (float[] bank : motion) Arrays.fill(bank, Float.NaN);
    }

    void update(GestureEngine[] banks, List<RoutModulation.Mapping> midi, Map<String, int[]> input, long time) {
        frame.clear();
        for (int i = 0; i < banks.length; i++) {
            GestureEngine bank = banks[i];
            if (bank.noteMode() || bank.modulation.mappings.isEmpty()) {
                lastSample[i] = 0;
                continue;
            }
            if (bank.modulation.output.internal()) {
                float[] signals = sources[i];
                bank.readModulation(signals, time);
                smoothVelocity(i, time, signals);
                for (RoutModulation.Mapping mapping : bank.modulation.mappings) {
                    frame.awaiting(mapping.target, RoutModulation.Status.WAITING);
                    frame.apply(mapping, signals[mapping.source]);
                }
            } else {
                lastSample[i] = 0;
                for (RoutModulation.Mapping mapping : bank.modulation.mappings) {
                    frame.awaiting(mapping.target, RoutModulation.Status.USB_ONLY);
                }
            }
        }
        for (RoutModulation.Mapping mapping : midi) {
            frame.awaiting(mapping.target, RoutModulation.Status.WAITING);
            int[] values = input.get(mapping.port);
            if (values != null && values[mapping.source] >= 0) {
                frame.apply(mapping, values[mapping.source] / 127f);
            }
        }
        for (int bank = 0; bank < banks.length; bank++) {
            GestureEngine engine = banks[bank];
            boolean synth = engine.synthMode();
            NoutParameterClip clip = synth && engine.synth.clips.playing ? engine.synth.clips.current() : null;
            int tick = clip == null || clip.lanes.isEmpty() ? 0 : engine.synth.clipTick(time);
            for (int strip = 0; strip < GestureEngine.LANES; strip++) {
                Strip cache = strips[bank][strip];
                boolean clipMix = clip != null && clip.hasMix(strip);
                int first = RoutModulation.target(bank, synth, strip, LEVEL);
                if (!engine.noteMode() || (!frame.active(first) && !clipMix)) cache.clear();
                else if (synth) applySynth(engine.synth, strip, first, cache, tick, clipMix ? clip : null);
                else applyPercussion(engine.percussion, strip, first, cache);
            }
        }
    }

    float effective(int bank, boolean synth, int strip, RoutModulation.Parameter parameter, float base) {
        int target = RoutModulation.target(bank, synth, strip, parameter);
        return frame.mapped(target) ? frame.value(target, base) : Float.NaN;
    }

    float mixerReadback(int bank, int path, int control) {
        Strip strip = strips[bank][path];
        if (strip.clip == null || !strip.clip.lanes.containsKey(NoutParameterClip.mixKey(path, control)))
            return Float.NaN;
        switch (control) {
            case 0: return strip.level;
            case 1: return (strip.pan + 1) * .5f;
            case 2: return strip.delay;
            case 3: return strip.reverb;
            default: return strip.ensemble;
        }
    }

    RoutModulation.Status cutoffStatus(int bank, int path) {
        return frame.status(RoutModulation.target(bank, true, path, RoutModulation.Parameter.CUTOFF));
    }

    RoutPercussion.Route synthRoute(int bank, int path, RoutPercussion.Route base) {
        Strip strip = strips[bank][path];
        return strip.base == base && strip.channel == null ? strip.route : base;
    }

    float source(int bank, int source) {
        return lastSample[bank] == 0 ? Float.NaN : sources[bank][source];
    }

    private void smoothVelocity(int bank, long now, float[] signals) {
        long previous = lastSample[bank];
        long elapsed = Math.max(0, now - previous);
        float blend = previous == 0 ? 1f : (float) -Math.expm1(-elapsed / 24f);
        lastSample[bank] = Math.max(previous, now);
        float[] smooth = motion[bank];
        for (int path = 0; path < GestureEngine.LANES; path++) {
            int first = path * RoutModulation.PATH_SIZE + 3;
            for (int axis = 0; axis < 2; axis++) {
                int index = 2 * path + axis;
                float value = signals[first + axis];
                if (previous == 0 || Float.isNaN(value) || Float.isNaN(smooth[index])) smooth[index] = value;
                else smooth[index] += blend * (value - smooth[index]);
                signals[first + axis] = smooth[index];
            }
        }
    }

    private void applySynth(RoutSynth synth, int path, int first, Strip cache, int tick, NoutParameterClip clip) {
        float level = frame.value(first, synth.clipMix(path, 0, tick) * .01f);
        float pan = 2f * frame.value(first + 1, .5f + .005f * synth.clipMix(path, 1, tick)) - 1f;
        float delay = frame.value(first + 2, synth.clipMix(path, 2, tick) * .01f);
        float reverb = frame.value(first + 3, synth.clipMix(path, 3, tick) * .01f);
        float ensemble = synth.clipMix(path, NoutParameterClip.ENSEMBLE, tick) * .01f;
        float cutoff = frame.mapped(first + 4)
                ? frame.value(first + 4, RoutModulation.cutoffPosition(synth.baseCutoff(path))) : Float.NaN;
        if (cache.same(synth.routes[path], level, pan, delay, reverb, cutoff) && cache.ensemble == ensemble) {
            cache.clip = clip;
            return;
        }
        cache.clear();
        cache.store(synth.routes[path], synth.mixRoute(path, level, pan, delay, reverb, cutoff, ensemble),
                level, pan, delay, reverb, cutoff);
        cache.clip = clip;
        cache.ensemble = ensemble;
    }

    private void applyPercussion(RoutPercussion kit, int node, int first, Strip cache) {
        RoutPercussion.Channel channel = kit.mix[node];
        float level = frame.value(first, kit.levels[node] * .01f);
        float pan = 2f * frame.value(first + 1, .5f + .005f * kit.pans[node]) - 1f;
        float delay = frame.value(first + 2, kit.sends[node][RoutPercussionMix.DELAY] * .01f);
        float reverb = frame.value(first + 3, kit.sends[node][RoutPercussionMix.REVERB] * .01f);
        if (cache.same(channel.route, level, pan, delay, reverb, Float.NaN)) return;
        if (cache.channel != channel) cache.clear();
        cache.channel = channel;
        cache.store(channel.route, kit.mixRoute(node, level, pan, delay, reverb),
                level, pan, delay, reverb, Float.NaN);
        channel.modulation = cache.route;
    }

    private static final class Strip {
        RoutPercussion.Channel channel;
        RoutPercussion.Route base, route;
        NoutParameterClip clip;
        float level, pan, delay, reverb, cutoff, ensemble;

        boolean same(RoutPercussion.Route base, float level, float pan, float delay, float reverb, float cutoff) {
            return this.base == base && this.level == level && this.pan == pan
                    && this.delay == delay && this.reverb == reverb && Float.compare(this.cutoff, cutoff) == 0;
        }

        void store(RoutPercussion.Route base, RoutPercussion.Route route, float level, float pan,
                   float delay, float reverb, float cutoff) {
            this.base = base;
            this.route = route;
            this.level = level;
            this.pan = pan;
            this.delay = delay;
            this.reverb = reverb;
            this.cutoff = cutoff;
        }

        void clear() {
            if (channel != null) channel.modulation = null;
            channel = null;
            base = route = null;
            clip = null;
        }
    }
}
