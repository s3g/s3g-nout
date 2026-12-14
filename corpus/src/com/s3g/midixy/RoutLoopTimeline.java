package com.s3g.midixy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.Locale;

/** Displays a path or automation loop at its own playback position. */
final class RoutLoopTimeline extends View {
    private static final int SEGMENTS = 48;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curve = new Path();
    private final float[] first = new float[SEGMENTS + 1], second = new float[SEGMENTS + 1];
    private final String firstLabel, secondLabel;
    private GestureAutomation.Take take;
    private boolean recording;
    private int duration, position, color;
    private String time = "NO TAKE";

    RoutLoopTimeline(Context context, String description, String firstLabel, String secondLabel) {
        super(context);
        this.firstLabel = firstLabel;
        this.secondLabel = secondLabel;
        setContentDescription(description + " playhead");
        ink.setTypeface(PanelStyle.regular(context));
    }

    void showPath(int length, int phase, int color) {
        show(length, phase, false, color);
    }

    void showAutomation(GestureAutomation track, int color) {
        GestureAutomation.Take next = track == null ? null : track.take;
        if (take != next) {
            take = next;
            if (take != null) sampleCurves(track.angular);
            invalidate();
        }
        int length = take == null ? 0 : take.duration;
        show(length, track == null ? 0 : track.phase, track != null && track.recording(), color);
    }

    private void show(int length, int phase, boolean rec, int accent) {
        phase = Math.max(0, Math.min(length, phase));
        boolean changedTime = duration != length || position / 100 != phase / 100 || recording != rec;
        if (changedTime) {
            if (rec) time = "REC";
            else if (length == 0) time = "NO TAKE";
            else time = String.format(Locale.US, "%.1f / %.1fs", phase * .001f, length * .001f);
        }
        if (!changedTime && position == phase && color == accent) return;
        duration = length;
        position = phase;
        recording = rec;
        color = accent;
        invalidate();
    }

    private void sampleCurves(boolean angular) {
        for (int i = 0; i <= SEGMENTS; ++i) {
            GestureAutomation.Point point = take.at(take.duration * i / SEGMENTS, angular);
            first[i] = point.first;
            second[i] = point.second;
        }
        normalize(first);
        normalize(second);
    }

    private static void normalize(float[] samples) {
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        for (float sample : samples) {
            low = Math.min(low, sample);
            high = Math.max(high, sample);
        }
        float range = high - low;
        for (int i = 0; i < samples.length; ++i)
            samples[i] = range < .0001f ? .5f : (samples[i] - low) / range;
    }

    @Override protected void onDraw(Canvas canvas) {
        float left = dp(8), right = getWidth() - left, baseline = dp(13);
        float top = dp(19), bottom = getHeight() - dp(5);
        canvas.drawColor(PanelStyle.PANEL);
        ink.setColor(PanelStyle.LINE);
        canvas.drawRect(0, 0, getWidth(), dp(1), ink);
        canvas.drawRect(left, bottom - dp(1), right, bottom, ink);
        if (take != null) {
            drawCurve(canvas, second, left, right, top, bottom, PanelStyle.DIM);
            drawCurve(canvas, first, left, right, top, bottom, color);
        }
        if (duration > 0) {
            float x = left + (right - left) * position / duration;
            ink.setColor(PanelStyle.ACCENT);
            canvas.drawRect(x - dp(1), top - dp(2), x + dp(1), bottom, ink);
        }
        ink.setTextSize(dp(10));
        ink.setColor(color);
        canvas.drawText(firstLabel, left, baseline, ink);
        if (!secondLabel.isEmpty()) {
            ink.setColor(PanelStyle.DIM);
            canvas.drawText(secondLabel, left + ink.measureText(firstLabel) + dp(9), baseline, ink);
        }
        ink.setColor(recording ? 0xffffa89b : PanelStyle.TEXT);
        canvas.drawText(time, right - ink.measureText(time), baseline, ink);
    }

    private void drawCurve(Canvas canvas, float[] values, float left, float right, float top, float bottom, int color) {
        float range = bottom - top;
        curve.rewind();
        curve.moveTo(left, bottom - range * values[0]);
        for (int i = 1; i <= SEGMENTS; ++i)
            curve.lineTo(left + (right - left) * i / SEGMENTS, bottom - range * values[i]);
        ink.setColor(color);
        ink.setStrokeWidth(dp(1));
        ink.setStyle(Paint.Style.STROKE);
        canvas.drawPath(curve, ink);
        ink.setStyle(Paint.Style.FILL);
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
