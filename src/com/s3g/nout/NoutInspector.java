package com.s3g.nout;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.View;

/** Selected-head readout for measured engine state and source analysis. */
final class NoutInspector extends View {
    private final NoutActivity owner;
    private final NoutPanels panels;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path trace = new Path();
    private float left, right, top, bottom;
    private static final int GRID = 0xff496162;

    NoutInspector(NoutActivity owner, NoutPanels panels) {
        super(owner);
        this.owner = owner;
        this.panels = panels;
        setBackgroundColor(0xff101719);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        paint.setTypeface(Typeface.MONOSPACE);
    }

    @Override protected void onDraw(Canvas canvas) {
        int index = owner.selectedHead;
        NoutEngine.Head head = owner.audio.engine.heads[index];
        int ring = Math.round(head.radius);
        NoutWave.Sample sample = owner.sources[ring];
        float phase = head.phaseOf(ring);
        left = owner.dp(9);
        right = getWidth() - left;
        top = owner.dp(32);
        bottom = getHeight() - owner.dp(9);
        if (right <= left || bottom <= top) return;
        paint.setStyle(Paint.Style.FILL);
        switch (panels.engineMode(index)) {
            case GRAINS: grains(canvas, head); break;
            case WAVESETS: wavesets(canvas, head, sample); break;
            case FORMANT: formant(canvas, head, sample, phase); break;
            case PULSAR: pulsar(canvas, head); break;
            case FEEDBACK: activity(canvas, "FEEDBACK", head.visual.feedback, index); break;
            case FISSURE: activity(canvas, panels.fissureMaterialName(index), head.visual.fissure, index); break;
            default: loop(canvas, sample, phase); break;
        }
    }

    private void activity(Canvas canvas, String name, int energy, int head) {
        label(canvas, name);
        float middle = (top + bottom) * .5f, thickness = (bottom - top) * .08f;
        paint.setColor(NoutActivity.MUTED);
        canvas.drawRect(left, middle - thickness, right, middle + thickness, paint);
        paint.setColor(NoutDeck.COLORS[head]);
        canvas.drawRect(left, middle - thickness, left + (right - left) * energy / 255f, middle + thickness, paint);
    }

    private void label(Canvas canvas, String text) {
        paint.setColor(NoutActivity.INK);
        paint.setTextSize(owner.dp(12));
        String visible = text;
        if (paint.measureText(text) > right - left) {
            int count = paint.breakText(text, true, Math.max(0, right - left - paint.measureText("…")), null);
            visible = text.substring(0, count) + "…";
        }
        canvas.drawText(visible, left, owner.dp(19), paint);
        if (!text.contentEquals(getContentDescription() == null ? "" : getContentDescription())) setContentDescription(text);
    }

    private float x(float position) { return left + (right - left) * position; }

    private void color(int value, int alpha) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(value);
        paint.setAlpha(alpha);
        paint.setStrokeWidth(owner.dp(1));
    }

    private void cursor(Canvas canvas, float position) {
        color(NoutActivity.ACTIVE, 192);
        canvas.drawLine(x(position), top, x(position), bottom, paint);
    }

    private void guide(Canvas canvas, float y) {
        color(GRID, 155);
        canvas.drawLine(left, y, right, y, paint);
    }

    private void drawTrace(Canvas canvas, int ink) {
        color(ink, 220);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawPath(trace, paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private void loop(Canvas canvas, NoutWave.Sample sample, float phase) {
        int join = panels.loopJoin(), duck = panels.seamDuck();
        label(canvas, join == 0 ? "Loop join off" : "Join " + join + " ms · Duck " + duck + "%");
        float mid = (top + bottom) * .5f;
        guide(canvas, mid);
        float overlap = Math.min(.25f, sample.rate * join * .001f / sample.frames);
        float joinStart = 1f - overlap / (1 - overlap);
        if (overlap > 0) {
            color(NoutActivity.ACTIVE, 38);
            canvas.drawRect(x(joinStart), top, right, bottom, paint);
        }
        trace.reset();
        for (int i = 0; i <= 120; i++) {
            float t = i / 120f;
            float samplePosition = overlap + t * (1 - overlap);
            float amp = pcm(sample, samplePosition * (sample.frames - 1));
            if (overlap > 0 && t >= joinStart) {
                float fade = (t - joinStart) / (1 - joinStart);
                fade = Math.max(0, Math.min(1, fade));
                float head = pcm(sample, fade * overlap * (sample.frames - 1));
                amp += (head - amp) * fade * fade * (3 - 2 * fade);
                amp *= 1 - duck * .01f * (4 * fade * (1 - fade));
            }
            float y = mid - amp * (bottom - top) * .47f;
            if (i == 0) trace.moveTo(x(t), y);
            else trace.lineTo(x(t), y);
        }
        drawTrace(canvas, NoutActivity.MUTED);
        cursor(canvas, phase);
    }

    private void pulsar(Canvas canvas, NoutEngine.Head head) {
        NoutPulsar.Controls settings = panels.pulsarPreview();
        long state = owner.audio.playing || owner.audio.auditioning() ? head.visual.pulsar : 0;
        int rate = owner.audio.outputRate > 0 ? owner.audio.outputRate : NoutWave.LIBRARY_RATE;
        double duration = state == 0 ? NoutPulsar.estimatedMs(settings, rate) : NoutHeadVisual.pulsarDuration(state);
        boolean limited = state == 0 ? Math.abs(duration - 1000 / NoutPulsar.form(settings.form)) > .01
                : NoutHeadVisual.pulsarLimited(state);
        label(canvas, "Pulse " + (state == 0 ? "~" : "") + NoutPanels.pulseValue(duration, "ms")
                + (state == 0 ? "" : " · " + NoutHeadVisual.pulsarActive(state) + " active")
                + (limited ? " · Limit" : ""));
        guide(canvas, bottom);
        trace.reset();
        float peak = .1f + .008f * settings.skew;
        for (int i = 0; i <= 72; i++) {
            float t = i / 72f;
            float level = NoutPulsar.envelope(t, settings.window, peak);
            float height = bottom - level * (bottom - top);
            if (i == 0) trace.moveTo(x(t), height);
            else trace.lineTo(x(t), height);
        }
        drawTrace(canvas, NoutActivity.ACTIVE);
    }

    private void grains(Canvas canvas, NoutEngine.Head head) {
        if (owner.thorBuild()) {
            int shape = panels.grainWindow();
            label(canvas, NoutPulsar.WINDOWS[shape] + " window · " + panels.grainSize() + " ms");
            guide(canvas, bottom);
            trace.reset();
            for (int i = 0; i <= 96; i++) {
                float t = i / 96f;
                float y = bottom - NoutPlayback.windowAt(t, shape) * (bottom - top);
                if (i == 0) trace.moveTo(x(t), y);
                else trace.lineTo(x(t), y);
            }
            drawTrace(canvas, NoutActivity.ACTIVE);
            return;
        }
        int count = 0;
        float mid = (top + bottom) * .5f;
        guide(canvas, mid);
        color(NoutActivity.MUTED, 220);
        paint.setTextSize(owner.dp(10));
        canvas.drawText("L", left, top + owner.dp(9), paint);
        canvas.drawText("R", left, bottom, paint);
        if (owner.audio.playing) {
            for (int i = 0; i < head.visual.grains.length(); i++) {
                long grain = head.visual.grains.get(i);
                if (grain == 0) continue;
                count++;
                grainPoint(canvas, grain, false, mid);
                if (NoutHeadVisual.grainBlends(grain)) grainPoint(canvas, grain, true, mid);
            }
        }
        String density = owner.audio.playing && head.grainDensity > 0 ? " · " + head.grainDensity + "/s" : "";
        label(canvas, "Active grains " + count + density);
    }

    private void grainPoint(Canvas canvas, long data, boolean outer, float mid) {
        float strength = NoutHeadVisual.grainStrength(data);
        int ring = NoutHeadVisual.grainRing(data, outer);
        color(NoutDeck.COLORS[ring], (int) (84 + strength * 171));
        float xx = x(.033f + NoutHeadVisual.grainPhase(data, outer) * .94f);
        float yy = mid + NoutHeadVisual.grainPan(data) * (bottom - top) * .40f;
        canvas.drawCircle(xx, yy, owner.dp(2) + strength * owner.dp(4), paint);
    }

    private void wavesets(Canvas canvas, NoutEngine.Head head, NoutWave.Sample source) {
        long wave = owner.audio.playing ? head.visual.waves : 0;
        int detail = NoutHeadVisual.waveDetail(wave);
        if (detail >= NoutWavesets.DETAIL.length) wave = 0;
        NoutWave.Sample sample = wave == 0 ? source : owner.sources[NoutHeadVisual.waveRing(wave)];
        NoutWavesets.Map[] maps = sample.wavesets;
        NoutWavesets.Map map = maps == null || wave == 0 ? null : maps[detail];
        int first = NoutHeadVisual.waveFirst(wave);
        int count = NoutHeadVisual.waveCount(wave);
        if (map == null || first >= map.cycles || count > map.cycles || count == 0) {
            label(canvas, owner.audio.playing ? "Wavesets · No measured cycles" : "Play to see cycle groups");
            guide(canvas, (top + bottom) * .5f);
            return;
        }
        int current = NoutHeadVisual.waveCurrent(wave);
        float phase = head.phaseOf(NoutHeadVisual.waveRing(wave));
        label(canvas, count + " cycles · Repeat " + NoutHeadVisual.waveRepeat(wave) + " / " + NoutHeadVisual.waveRepeats(wave));
        float middle = (top + bottom) * .5f;
        int points = Math.max(4, 120 / count);
        float peak = .008f;
        for (int i = 0; i < count; i++) {
            int cycle = (first + i) % map.cycles;
            float start = map.crossing[cycle], end = map.crossing[cycle + 1];
            for (int j = 0; j <= points; j++) {
                peak = Math.max(peak, Math.abs(pcm(sample, start + (end - start) * j / points)));
            }
        }
        float scale = (bottom - top) * .43f / peak;
        for (int i = 0; i < count; i++) {
            int cycle = (first + i) % map.cycles;
            if (cycle == current) {
                color(NoutActivity.ACTIVE, 38);
                canvas.drawRect(x(i / (float) count), top, x((i + 1f) / count), bottom, paint);
                float start = map.crossing[cycle], end = map.crossing[cycle + 1];
                float clock = (phase * sample.frames - start) / (end - start);
                if (clock >= 0 && clock < 1) cursor(canvas, (i + clock) / count);
            }
            color(GRID, 128);
            canvas.drawLine(x(i / (float) count), top, x(i / (float) count), bottom, paint);
            trace.reset();
            float start = map.crossing[cycle], end = map.crossing[cycle + 1];
            for (int j = 0; j <= points; j++) {
                float t = j / (float) points;
                float y = middle - pcm(sample, start + (end - start) * t) * scale;
                float xx = x((i + t) / count);
                if (j == 0) trace.moveTo(xx, y);
                else trace.lineTo(xx, y);
            }
            drawTrace(canvas, cycle == current ? NoutActivity.ACTIVE : NoutActivity.MUTED);
        }
    }

    private void formant(Canvas canvas, NoutEngine.Head head, NoutWave.Sample sample, float phase) {
        int formant = owner.audio.playing ? head.visual.formant : 0;
        NoutFormant.Bank bank = sample.formants;
        if (formant != 0) {
            float voice = NoutHeadVisual.voiced(formant);
            label(canvas, voice == 0 ? "Granular fallback" : (voice >= .95f ? "Voiced " : "Mixed ")
                    + NoutHeadVisual.detected(formant) + " Hz · Pulse " + NoutHeadVisual.pulse(formant) + " Hz");
        } else label(canvas, bank == null ? "Formant · Preparing pitch analysis" : "Formant · Source pitch");
        guide(canvas, bottom - (bottom - top) * pitchY(220));
        if (bank != null) {
            trace.reset();
            boolean open = false;
            for (int i = 0; i <= 120; i++) {
                float progress = i / 120f;
                float position = progress * (sample.frames - 1);
                if (bank.confidence(position) < .6f) { open = false; continue; }
                float pitch = sample.rate / bank.period(position);
                float y = bottom - (bottom - top) * pitchY(pitch);
                if (open) trace.lineTo(x(progress), y);
                else trace.moveTo(x(progress), y);
                open = true;
            }
            drawTrace(canvas, NoutActivity.ACTIVE);
        }
        cursor(canvas, phase);
    }

    private static float pitchY(float hz) {
        return (float) Math.max(0, Math.min(1, Math.log(hz / 55f) * .34));
    }

    private static float pcm(NoutWave.Sample sample, float position) {
        int frame = Math.min(sample.frames - 1, (int) position);
        return sample.pcm[frame * sample.channels] / 32768f;
    }
}
