package com.s3g.midixy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;

/** Readout for the active bank's recorded clip. The transport remains in GestureActivity. */
final class NoutClipTimeline extends LinearLayout {
    private final RoutSynth material;
    private final Ruler ruler;
    private final ArrayList<Track> tracks = new ArrayList<>();
    private final int labelWidth, valueWidth;
    private int tick = -1, length;
    private final String[] times = new String[5];

    NoutClipTimeline(Context context, RoutSynth material, int[] colors) {
        super(context);
        this.material = material;
        labelWidth = dp(137);
        valueWidth = dp(88);
        setOrientation(VERTICAL);
        if (material.clips.current().lanes.isEmpty()) {
            ruler = null;
            TextView empty = new TextView(context);
            empty.setText("Record a sound or mixer control to add it here.");
            PanelStyle.menuText(empty, true, false);
            empty.setTextColor(PanelStyle.DIM);
            empty.setGravity(Gravity.CENTER_VERTICAL);
            empty.setMinHeight(dp(54));
            empty.setPadding(dp(10), 0, dp(10), 0);
            addView(empty, new LayoutParams(-1, -2));
            return;
        }

        ruler = new Ruler(context);
        addView(ruler, new LayoutParams(-1, dp(30)));
        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout rows = new LinearLayout(context);
        rows.setOrientation(VERTICAL);
        for (Map.Entry<Integer, ? extends SortedMap<Integer, Integer>> lane : material.clips.current().lanes.entrySet()) {
            if (lane.getValue().isEmpty()) continue;
            int key = lane.getKey(), path = NoutParameterClip.pathOf(key);
            Track track = new Track(context, key, lane.getValue(), colors[path]);
            tracks.add(track);
            rows.addView(track, new LayoutParams(-1, dp(44)));
        }
        scroll.addView(rows, new ScrollView.LayoutParams(-1, -2));
        addView(scroll, new LayoutParams(-1, 0, 1));
    }

    boolean advance(long now) {
        if (ruler == null) return false;
        int nextTick = material.clips.playing ? material.clipTick(now) : -1;
        if (length != material.clips.current().length) {
            length = material.clips.current().length;
            for (int i = 0; i < times.length; i++) {
                times[i] = i == 0 ? "0" : String.format(Locale.ROOT, "%.2f", length * i / 4000.0);
            }
            ruler.invalidate();
        }
        if (tick != nextTick) {
            tick = nextTick;
            ruler.invalidate();
            for (Track track : tracks) track.invalidate();
        }
        return nextTick >= 0 && !material.clipPaused();
    }

    private int dp(float value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    private float graphRight(View view) {
        return Math.max(labelWidth + 1, view.getWidth() - valueWidth);
    }

    private float timingX(View view, int position) {
        return labelWidth + (graphRight(view) - labelWidth) * position / NoutParameterClip.TICKS;
    }

    private Paint newInk() {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(PanelStyle.regular(getContext()));
        paint.setTextSize(dp(12));
        return paint;
    }

    private final class Ruler extends View {
        private final Paint paint = newInk();

        Ruler(Context context) {
            super(context);
            setContentDescription("Clip time in seconds");
        }

        @Override protected void onDraw(Canvas canvas) {
            if (length == 0) return;
            float baseline = getHeight() * .68f;
            paint.setColor(PanelStyle.DIM);
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText("PATH / PARAM", dp(10), baseline, paint);
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText("VALUE", getWidth() - dp(10), baseline, paint);
            paint.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < times.length; i++) {
                canvas.drawText(times[i], timingX(this, i * NoutParameterClip.TICKS / 4), baseline, paint);
            }
            if (tick >= 0) {
                float x = timingX(this, tick);
                paint.setColor(PanelStyle.ACCENT);
                canvas.drawRect(x - dp(3), getHeight() - dp(5), x + dp(3), getHeight(), paint);
            }
        }
    }

    private final class Track extends View {
        private final Paint paint = newInk();
        private final Path curve = new Path();
        private final SortedMap<Integer, Integer> points;
        private final int key, path, parameter, color, low, high;
        private final String title;
        private int displayed = Integer.MIN_VALUE;
        private String displayText = "";

        Track(Context context, int key, SortedMap<Integer, Integer> points, int color) {
            super(context);
            this.key = key;
            this.points = points;
            this.color = color;
            path = NoutParameterClip.pathOf(key);
            parameter = NoutParameterClip.controlOf(key);
            NoutSamplePatch patch = material.samplePatch(path);
            title = RoutPercussion.pathName(path) + "  " + (key >= NoutParameterClip.MIX_BASE
                    ? NoutParameterClip.MIX_NAMES[parameter] : GestureActivity.sampleParameterName(patch.engine, parameter));
            int bottom = points.get(points.firstKey()), top = bottom;
            for (int value : points.values()) {
                bottom = Math.min(bottom, value);
                top = Math.max(top, value);
            }
            low = bottom;
            high = top;
            setContentDescription(title + " automation");
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            curve.rewind();
            curve.moveTo(labelWidth, valueY(points.get(points.firstKey())));
            boolean steps = NoutParameterClip.discrete(key);
            int prior = points.get(points.firstKey());
            for (Map.Entry<Integer, Integer> point : points.entrySet()) {
                float x = timingX(this, point.getKey());
                if (steps) curve.lineTo(x, valueY(prior));
                prior = point.getValue();
                curve.lineTo(x, valueY(prior));
            }
            curve.lineTo(graphRight(this), valueY(points.get(points.lastKey())));
        }

        private float valueY(float value) {
            if (low == high) return getHeight() * .5f;
            float padding = dp(8);
            float amount = Math.max(0, Math.min(1, (value - low) / (high - low)));
            return getHeight() - padding - amount * (getHeight() - 2 * padding);
        }

        @Override protected void onDraw(Canvas canvas) {
            float right = graphRight(this), height = getHeight();
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(PanelStyle.PANEL);
            canvas.drawRect(0, 0, getWidth(), height - dp(2), paint);
            paint.setColor(PanelStyle.LINE);
            paint.setStrokeWidth(dp(1));
            for (int i = 0; i <= 4; i++) {
                float x = timingX(this, i * NoutParameterClip.TICKS / 4);
                canvas.drawLine(x, 0, x, height - dp(2), paint);
            }
            paint.setColor(tick >= 0 ? color : PanelStyle.DIM);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1.4f));
            canvas.drawPath(curve, paint);
            paint.setStyle(Paint.Style.FILL);

            float baseline = (height - paint.ascent() - paint.descent()) * .5f;
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(title, dp(10), baseline, paint);
            if (tick < 0) return;

            float current = material.clips.current().target(key, tick, points.get(points.firstKey()));
            if (key < NoutParameterClip.MIX_BASE) current = material.effectiveClipValue(path, parameter, current);
            int value = Math.round(current);
            float x = Math.min(right, timingX(this, tick));
            paint.setColor(PanelStyle.ACCENT);
            canvas.drawLine(x, 0, x, height - dp(2), paint);
            paint.setColor(color);
            canvas.drawCircle(x, valueY(current), dp(3.5f), paint);
            if (displayed != value) {
                displayed = value;
                if (key < NoutParameterClip.MIX_BASE) displayText = GestureActivity.sampleParameterLabel(parameter, value);
                else if (parameter == RoutSynth.Mix.PAN.ordinal()) displayText = GestureActivity.panLabel(100 + value);
                else displayText = value + "%";
            }
            paint.setColor(PanelStyle.TEXT);
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(displayText, getWidth() - dp(10), baseline, paint);
        }
    }
}
