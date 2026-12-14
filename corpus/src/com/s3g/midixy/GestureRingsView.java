package com.s3g.midixy;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.Locale;

/** A circular phase control for each existing gesture lane. */
final class GestureRingsView extends View {
    interface Listener {
        void changed(int lane, long time);
    }

    private static final int TRACE_STEPS = 128;
    private static final double TURN = 2 * Math.PI;
    private static final int GRID = 0xff344549;
    private static final int MUTED = 0xffa5b6b6;
    private static final int INK = 0xffeef2e7;
    private static final int FIELD = 0xff171f23;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private GestureEngine engine;
    private final int[] colors;
    private final Listener listener;
    private final Path[] traces = new Path[GestureEngine.LANES];
    private final GestureEngine.Sample[] traceStarts = new GestureEngine.Sample[GestureEngine.LANES];
    private final RingTouch[] touches = new RingTouch[GestureEngine.LANES];
    private final int touchSlop;
    private final float density;
    private float centerX, centerY, outerRadius, spacing;
    private int selected = -1;
    private boolean help = true;

    private static final class RingTouch {
        float x, y, angle;
        long down;
        boolean dragging, angleValid;
    }

    GestureRingsView(Context context, GestureEngine engine, int[] colors, Listener listener) {
        super(context);
        this.engine = engine;
        this.colors = colors;
        this.listener = listener;
        density = getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        setContentDescription("Gesture rings");
        for (int i = 0; i < traces.length; i++) {
            traces[i] = new Path();
            touches[i] = new RingTouch();
        }
    }

    void showBank(GestureEngine bank) {
        engine = bank;
        invalidate();
    }

    void setHelp(boolean enabled) { help = enabled; invalidate(); }

    void select(int lane) {
        selected = lane;
        invalidate();
    }

    @Override protected void onSizeChanged(int width, int height, int previousWidth, int previousHeight) {
        centerX = width * .5f;
        centerY = height * .5f + dp(6);
        outerRadius = Math.max(0, Math.min(width * .5f - dp(18), height * .5f - dp(33)));
        spacing = outerRadius * .145f;
        for (int i = 0; i < traceStarts.length; i++) traceStarts[i] = null;
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(FIELD);
        paint.setColor(GRID);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        canvas.drawRect(dp(.5f), dp(.5f), getWidth() - dp(.5f), getHeight() - dp(.5f), paint);
        if (outerRadius <= 0) return;
        float inner = radius(engine.lanes.length - 1);
        for (int division = 0; division < 8; division++) {
            double a = division * TURN / 8;
            float x = (float) Math.sin(a), y = -(float) Math.cos(a);
            paint.setColor(division == 0 ? MUTED : GRID);
            canvas.drawLine(centerX + x * (inner - dp(5)), centerY + y * (inner - dp(5)),
                    centerX + x * (outerRadius + dp(8)), centerY + y * (outerRadius + dp(8)), paint);
        }

        int focused = selected;
        boolean hasPath = false;
        for (int i = 0; i < engine.lanes.length; i++) {
            GestureEngine.Lane lane = engine.lanes[i];
            if (lane.duration > 0) {
                hasPath = true;
                if (focused < 0) focused = i;
            }
            drawRing(canvas, lane, i);
        }

        paint.setStyle(Paint.Style.FILL);
        paint.setColor(MUTED);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(dp(12));
        if (help) canvas.drawText(hasPath ? "Tap to cue  ·  Grab and drag to scrub" : "Record a path in Field",
                centerX, dp(19), paint);
        if (focused >= 0 && engine.lanes[focused].duration > 0 && inner >= dp(31)) {
            GestureEngine.Lane lane = engine.lanes[focused];
            paint.setColor(colors[focused]);
            paint.setTextSize(dp(16));
            canvas.drawText(RoutPercussion.pathName(focused), centerX, centerY - dp(3), paint);
            paint.setColor(INK);
            paint.setTextSize(dp(12));
            canvas.drawText(String.format(Locale.US, "%.1f / %.1fs",
                            engine.playhead(lane) * lane.duration * .001f, lane.duration * .001f),
                    centerX, centerY + dp(15), paint);
        }
    }

    private void drawRing(Canvas canvas, GestureEngine.Lane lane, int index) {
        float radius = radius(index);
        int color = colors[index];
        boolean held = lane.scrubPointer >= 0;
        boolean empty = lane.duration == 0;
        boolean muted = !lane.gate;
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(empty ? GRID : alpha(color, held || index == selected ? 130 : 64));
        paint.setStrokeWidth(dp(held ? 2 : 1));
        canvas.drawCircle(centerX, centerY, radius, paint);
        if (!empty) {
            rebuildTrace(lane, index, radius);
            paint.setColor(alpha(color, held || index == selected ? 210 : 125));
            paint.setStrokeWidth(dp(held ? 2 : 1.4f));
            canvas.drawPath(traces[index], paint);
            if (engine.percussionMode()) {
                if (lane.direction != GestureEngine.Direction.REVERSE) drawStrikes(canvas, lane, radius, false);
                if (lane.direction != GestureEngine.Direction.FORWARD) drawStrikes(canvas, lane, radius, true);
            }
            double angle = engine.playhead(lane) * TURN;
            float x = centerX + radius * (float) Math.sin(angle);
            float y = centerY - radius * (float) Math.cos(angle);
            if (held) {
                paint.setColor(alpha(color, 65));
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(x, y, dp(9), paint);
            }
            paint.setColor(muted ? alpha(color, 200) : color);
            paint.setStyle(muted ? Paint.Style.STROKE : Paint.Style.FILL);
            canvas.drawCircle(x, y, dp(held ? 5 : 3.5f), paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(empty ? MUTED : color);
        paint.setTextAlign(Paint.Align.LEFT);
        paint.setTextSize(dp(10));
        canvas.drawText(RoutPercussion.pathName(index), centerX + dp(5), centerY - radius + dp(12), paint);
    }

    /** Strike marks are entrances in the current field geometry, in each travel direction. */
    private void drawStrikes(Canvas canvas, GestureEngine.Lane lane, float radius, boolean reverse) {
        RoutPercussion kit = engine.percussion;
        int inside = -1;
        int count = Math.min(256, Math.max(TRACE_STEPS, lane.duration / 8));
        boolean labels = lane.index == selected && !reverse;
        for (int i = 0; i <= count; i++) {
            float phase = (reverse ? count - i : i) / (float) count;
            GestureEngine.Sample point = engine.loopSample(lane, lane.duration * phase, 0);
            int pad = kit.nearest(point.x, point.y);
            float distance = kit.distanceSquared(pad, point.x, point.y);
            float limit = RoutPercussion.RADIUS * RoutPercussion.RADIUS;
            if (pad == inside && distance <= limit * 1.28f) continue;
            inside = distance <= limit ? pad : -1;
            if (inside < 0) continue;
            double angle = phase * TURN;
            float x = (float) Math.sin(angle), y = -(float) Math.cos(angle);
            float inner = radius - dp(reverse ? 7 : 2.5f);
            float outer = inner + dp(6);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xffe6eceb);
            paint.setStrokeWidth(dp(1.65f));
            canvas.drawLine(centerX + x * inner, centerY + y * inner,
                    centerX + x * outer, centerY + y * outer, paint);
            if (labels) {
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setStyle(Paint.Style.FILL);
                paint.setTextSize(dp(8));
                float at = outer + dp(6);
                canvas.drawText(RoutPercussion.nodeName(pad), centerX + x * at, centerY + y * at, paint);
            }
        }
    }

    private void rebuildTrace(GestureEngine.Lane lane, int index, float radius) {
        GestureEngine.Sample start = lane.path.get(0);
        if (traceStarts[index] == start) return;
        traceStarts[index] = start;
        Path trace = traces[index];
        trace.reset();
        int next = 0;
        for (int step = 0; step <= TRACE_STEPS; step++) {
            float phase = step / (float) TRACE_STEPS;
            float time = phase * lane.duration;
            while (next + 1 < lane.path.size() && lane.path.get(next + 1).time <= time) next++;
            GestureEngine.Sample a = lane.path.get(next);
            GestureEngine.Sample b = lane.path.get(Math.min(next + 1, lane.path.size() - 1));
            float strength = a == b ? a.z : a.z + (b.z - a.z) * (time - a.time) / (b.time - a.time);
            float r = radius + strength * spacing * .24f;
            double angle = phase * TURN;
            float x = centerX + r * (float) Math.sin(angle);
            float y = centerY - r * (float) Math.cos(angle);
            if (step == 0) trace.moveTo(x, y);
            else trace.lineTo(x, y);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int index = event.getActionIndex();
        long time = event.getEventTime();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                grab(event, index, time);
                break;
            case MotionEvent.ACTION_MOVE:
                if (move(event, time)) notifyChanged(-1, time);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
                letGo(event, index, time);
                break;
            case MotionEvent.ACTION_CANCEL:
                releaseAll(time);
                notifyChanged(-1, time);
                break;
            default:
                return false;
        }
        return true;
    }

    private void grab(MotionEvent event, int index, long time) {
        float x = event.getX(index), y = event.getY(index);
        int ring = hitRing(x, y);
        if (ring < 0 || !engine.beginScrub(engine.lanes[ring], event.getPointerId(index), time)) return;
        RingTouch touch = touches[ring];
        touch.x = x;
        touch.y = y;
        touch.angle = phaseAt(x, y);
        touch.down = time;
        touch.dragging = false;
        touch.angleValid = true;
        notifyChanged(ring, time);
    }

    private boolean move(MotionEvent event, long time) {
        boolean changed = false;
        for (int i = 0; i < engine.lanes.length; i++) {
            GestureEngine.Lane lane = engine.lanes[i];
            if (lane.scrubPointer < 0) continue;
            int pointer = event.findPointerIndex(lane.scrubPointer);
            if (pointer < 0) continue;
            RingTouch touch = touches[i];
            float x = event.getX(pointer), y = event.getY(pointer);
            if (!touch.dragging && Math.hypot(x - touch.x, y - touch.y) < touchSlop) continue;
            touch.dragging = true;
            if (Math.hypot(x - centerX, y - centerY) < radius(engine.lanes.length - 1) * .55f) {
                touch.angleValid = false;
                continue;
            }
            float angle = phaseAt(x, y);
            if (touch.angleValid) {
                float difference = angle - touch.angle;
                difference -= Math.round(difference);
                if (difference != 0) {
                    engine.scrubTo(lane, engine.playhead(lane) + difference, time, true);
                    changed = true;
                }
            }
            touch.angle = angle;
            touch.angleValid = true;
        }
        return changed;
    }

    private void letGo(MotionEvent event, int index, long time) {
        int pointer = event.getPointerId(index);
        for (int i = 0; i < engine.lanes.length; i++) {
            GestureEngine.Lane lane = engine.lanes[i];
            if (lane.scrubPointer != pointer) continue;
            RingTouch touch = touches[i];
            if (!touch.dragging && time - touch.down < ViewConfiguration.getLongPressTimeout()) {
                engine.scrubTo(lane, phaseAt(event.getX(index), event.getY(index)), time, false);
                performClick();
            } else if (touch.dragging) {
                move(event, time);
            }
            engine.endScrub(lane, time);
            notifyChanged(-1, time);
            return;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    void releaseAll(long time) {
        for (GestureEngine.Lane lane : engine.lanes) engine.endScrub(lane, time);
    }

    private int hitRing(float x, float y) {
        if (spacing <= 0) return -1;
        float distance = (float) Math.hypot(x - centerX, y - centerY);
        int ring = Math.round((outerRadius - distance) / spacing);
        return ring >= 0 && ring < engine.lanes.length ? ring : -1;
    }

    private float phaseAt(float x, float y) {
        float angle = (float) (Math.atan2(x - centerX, centerY - y) / TURN);
        return angle < 0 ? 1 + angle : angle;
    }

    private float radius(int lane) { return outerRadius - spacing * lane; }
    private float dp(float value) { return value * density; }
    private static int alpha(int color, int opacity) { return (color & 0x00ffffff) | (opacity << 24); }

    private void notifyChanged(int lane, long time) {
        listener.changed(lane, time);
        invalidate();
    }
}
