package com.s3g.midixy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import static com.s3g.midixy.NoutSamplePatch.*;

final class NoutEnvelopePlot extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path();
    private final boolean filter;
    private NoutSamplePatch patch;

    NoutEnvelopePlot(Context context, boolean filter, NoutSamplePatch patch) {
        super(context);
        this.filter = filter;
        this.patch = patch;
        paint.setTypeface(PanelStyle.regular(context));
        setContentDescription(filter ? "Filter cutoff envelope" : "Amplitude envelope");
    }

    void update(NoutSamplePatch next) {
        if (patch == next) return;
        patch = next;
        invalidate();
    }

    private float levelY(float level, double base, double depth, float top, float bottom) {
        if (filter) level = (float) ((base + depth * level - Math.log(40)) / Math.log(500));
        return bottom - Math.max(0, Math.min(1, level)) * (bottom - top);
    }

    @Override protected void onDraw(Canvas canvas) {
        float inset = PanelStyle.dp(getContext(), 10);
        float top = inset * 2.4f, bottom = getHeight() - inset * 1.5f, right = getWidth() - inset;
        if (bottom <= top || right <= inset) return;
        canvas.drawColor(PanelStyle.PANEL);
        paint.setStrokeWidth(1);
        paint.setColor(PanelStyle.LINE);
        for (int i = 0; i <= 4; i++) {
            float y = top + i * (bottom - top) / 4;
            canvas.drawLine(inset, y, right, y, paint);
        }
        int first = filter ? FILTER_ATTACK : AMP_ATTACK;
        float attack = patch.value(first), decay = patch.value(first + 1);
        float sustain = patch.value(first + 2) * .01f, release = patch.value(first + 3);
        float gate = attack + decay + 250, end = gate + release;
        float gateX = inset + (right - inset) * (float) Math.sqrt(gate / end);
        canvas.drawLine(gateX, top, gateX, bottom, paint);
        double base = Math.log(patch.value(FILTER_CUTOFF));
        double depth = NoutEnvelope.depth(patch);
        curve.reset();
        curve.moveTo(inset, levelY(0, base, depth, top, bottom));
        for (int stage = 0; stage < 4; stage++) {
            for (int i = 1; i <= 32; i++) {
                float t = i / 32f, ms, level;
                switch (stage) {
                    case 0:
                        ms = attack * t;
                        level = NoutEnvelope.attackShape(t, patch.value(first + 4));
                        break;
                    case 1:
                        ms = attack + decay * t;
                        level = 1 + (sustain - 1) * t;
                        break;
                    case 2:
                        ms = attack + decay + 250 * t;
                        level = sustain;
                        break;
                    default:
                        ms = gate + release * t;
                        level = sustain * (1 - t);
                }
                float x = inset + (right - inset) * (float) Math.sqrt(ms / end);
                curve.lineTo(x, levelY(level, base, depth, top, bottom));
            }
        }
        paint.setColor(PanelStyle.ACCENT);
        paint.setStrokeWidth(PanelStyle.dp(getContext(), 2));
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawPath(curve, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(PanelStyle.DIM);
        paint.setTextSize(PanelStyle.dp(getContext(), 11));
        canvas.drawText(filter ? "FILTER CUTOFF" : "AMPLITUDE", inset, inset * 1.6f, paint);
        String caption = "GATE PREVIEW · " + Math.round(end) + " MS";
        canvas.drawText(caption, right - paint.measureText(caption), inset * 1.6f, paint);
    }
}
