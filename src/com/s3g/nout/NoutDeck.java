package com.s3g.nout;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.MotionEvent;
import android.view.View;

final class NoutDeck extends View {
    static final int[] COLORS = {0xff8bd1c7, 0xffe2a875, 0xffbba8ec, 0xffb0c589};
    private static final float INNER = .153f, STEP = .101f;
    private static final String[] HEAD_LABELS = {"1", "2", "3", "4"};
    private static final double TURN = 2 * Math.PI;
    private final NoutActivity panel;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arc = new RectF();
    private final Path[] waves = new Path[NoutEngine.COUNT];
    private final SparseArray<Drag> touches = new SparseArray<>();
    private float half, width, offsetX, offsetY;
    private final float unit;

    private static final class Drag {
        final int head;
        final boolean radial, angular;
        final float radiusOffset, phaseOffset, initialPhase;
        float radius = -1, phase = -1;
        float lastAngle;

        Drag(int head, boolean radial, boolean angular, float radiusOffset, float phaseOffset,
             float lastAngle, float initialPhase) {
            this.head = head;
            this.radial = radial;
            this.angular = angular;
            this.radiusOffset = radiusOffset;
            this.phaseOffset = phaseOffset;
            this.lastAngle = lastAngle;
            this.initialPhase = initialPhase;
        }
    }

    NoutDeck(NoutActivity panel) {
        super(panel);
        this.panel = panel;
        unit = getResources().getDisplayMetrics().density;
        setBackgroundColor(NoutActivity.PANEL);
        setContentDescription("NOUT ring deck");
    }

    @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
        width = Math.min(w, h);
        half = width / 2;
        offsetX = (w - width) * .5f;
        offsetY = (h - width) * .5f;
        rebuild();
    }

    void rebuild() {
        if (width == 0) return;
        for (int index = 0; index < waves.length; index++) {
            Path path = new Path();
            float[] peaks = panel.sources[index].peaks;
            for (int bin = 0; bin < peaks.length; bin++) {
                double angle = TURN * bin / peaks.length - Math.PI / 2;
                float radius = radius(index) + width * (.003f + .027f * peaks[bin]);
                float x = half + (float) Math.cos(angle) * radius;
                float y = half + (float) Math.sin(angle) * radius;
                if (bin == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            path.close();
            waves[index] = path;
        }
        invalidate();
    }

    private float radius(float layer) { return width * (INNER + STEP * layer); }
    private float x(float radius, float phase) {
        return half + (float) Math.sin(phase * TURN) * radius;
    }
    private float y(float radius, float phase) {
        return half - (float) Math.cos(phase * TURN) * radius;
    }

    @Override protected void onDraw(Canvas canvas) {
        int save = canvas.save();
        canvas.translate(offsetX, offsetY);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1, unit));
        paint.setColor(0xff344b4f);
        for (int i = 0; i < 24; i++) {
            float phase = i / 24f;
            float from = width * (i % 6 == 0 ? .455f : .466f);
            float to = width * .478f;
            canvas.drawLine(x(from, phase), y(from, phase), x(to, phase), y(to, phase), paint);
        }
        for (int ring = 0; ring < waves.length; ring++) {
            paint.setColor(COLORS[ring]);
            paint.setAlpha(80);
            canvas.drawCircle(half, half, radius(ring), paint);
            paint.setAlpha(panel.selectedSource == ring ? 255 : 175);
            if (waves[ring] != null) canvas.drawPath(waves[ring], paint);
        }
        for (int head = 0; head < NoutEngine.COUNT; head++) if (head != panel.selectedHead) drawHead(canvas, head);
        drawHead(canvas, panel.selectedHead);
        canvas.restoreToCount(save);
        // A paused scrub is still an active audio gesture. Keep the cursor tied to
        // display vsync instead of falling back to the activity's 125 ms status tick.
        if (panel.audio.playing || panel.audio.auditioning()) {
            if (NoutTake.videoActive()) postInvalidateOnAnimation();
            else postInvalidateDelayed(panel.visualFrameMs());
        }
    }

    private void drawHead(Canvas canvas, int index) {
        NoutEngine.Head head = panel.audio.engine.heads[index];
        Drag touch = touchFor(index);
        float position = touch != null && touch.radius >= 0 ? touch.radius : head.radius;
        int inner = Math.min(3, (int) position), outer = Math.min(3, inner + 1);
        float blend = position - inner;
        float firstAngle = head.phaseOf(inner), secondAngle = head.phaseOf(outer);
        if (touch != null && touch.phase >= 0) firstAngle = secondAngle = touch.phase;
        float firstRadius = radius(inner), secondRadius = radius(outer);
        boolean selected = index == panel.selectedHead;
        float firstX = x(firstRadius, firstAngle), firstY = y(firstRadius, firstAngle);
        float secondX = x(secondRadius, secondAngle), secondY = y(secondRadius, secondAngle);
        if (blend > .01f && blend < .99f) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(selected ? 0xff7bb6a9 : 0xff567c76);
            canvas.drawLine(firstX, firstY, secondX, secondY, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(COLORS[inner]);
            paint.setAlpha(selected ? 255 : 185);
            canvas.drawCircle(firstX, firstY, 3 * unit, paint);
            paint.setColor(COLORS[outer]);
            paint.setAlpha(selected ? 255 : 185);
            canvas.drawCircle(secondX, secondY, 3 * unit, paint);
        }
        // The two read taps stay exact even when loops have different lengths.
        float angle = blendAngles(firstAngle, secondAngle, blend);
        float x = x(radius(position), angle), y = y(radius(position), angle);
        boolean audible = panel.headAudible(index);
        drawEngine(canvas, head, index, position, angle, selected, audible);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(audible ? (selected ? 0xffb1f4da : 0xff93a7aa) : 0xff526467);
        float size = (selected ? 11 : 9) * unit;
        canvas.drawRect(x - size, y - size, x + size, y + size, paint);
        if (touch != null) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xffb1f4da);
            float edge = size + 3.5f * unit;
            canvas.drawRect(x - edge, y - edge, x + edge, y + edge, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(11 * unit);
        paint.setColor(Color.rgb(14, 25, 28));
        canvas.drawText(HEAD_LABELS[index], x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }

    private void drawEngine(Canvas canvas, NoutEngine.Head head, int index, float layer, float angle,
                            boolean selected, boolean audible) {
        float ring = radius(layer);
        int ink = selected ? NoutActivity.ACTIVE : NoutActivity.MUTED;
        int alpha = audible ? (selected ? 235 : 157) : 82;
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(ink);
        paint.setStrokeWidth(unit);
        paint.setAlpha(alpha);
        switch (panel.engineMode(index)) {
            case LOOP:
                float sign = panel.reverseHead(index) ? -1 : 1;
                drawArc(canvas, ring, (angle - sign * .080f) * 360 - (sign < 0 ? 19 : 0), 19);
                if (selected) drawSeam(canvas, ring, Math.round(layer));
                break;
            case GRAINS:
                for (int j = 0; j < 3; j++) {
                    float at = angle - .042f - j * .012f;
                    canvas.drawCircle(x(ring + (j % 2 == 0 ? 4 : -3) * unit, at),
                            y(ring + (j % 2 == 0 ? 4 : -3) * unit, at), (2 + j % 2) * unit, paint);
                }
                if (selected && audible && panel.audio.playing) {
                    for (int i = 0; i < head.visual.grains.length(); i++) {
                        long mark = head.visual.grains.get(i);
                        if (mark == 0) continue;
                        drawGrain(canvas, mark, false);
                        if (NoutHeadVisual.grainBlends(mark)) drawGrain(canvas, mark, true);
                    }
                }
                break;
            case WAVESETS:
                drawArc(canvas, ring - 5 * unit, (angle - .067f) * 360, 18);
                for (int j = 0; j < 4; j++) tick(canvas, ring - 5 * unit, angle - .067f + .016f * j, 3 * unit);
                if (selected && audible && panel.audio.playing) drawWavesets(canvas, head.visual.waves);
                break;
            case PULSAR:
                for (int j = 0; j < 3; j++) {
                    drawArc(canvas, ring, (angle - .065f - .019f * j) * 360, 4);
                }
                if (selected && audible && (panel.audio.playing || panel.audio.auditioning())) {
                    long pulse = head.visual.pulsar;
                    if (NoutHeadVisual.pulsarActive(pulse) > 0) {
                        int source = NoutHeadVisual.pulsarRing(pulse);
                        float from = NoutHeadVisual.pulsarStart(pulse);
                        float span = NoutHeadVisual.pulsarEnd(pulse) - from;
                        paint.setColor(COLORS[source]);
                        paint.setStrokeWidth(2.5f * unit);
                        drawArc(canvas, radius(source) + 5 * unit, from * 360, Math.max(2, span * 360));
                        tick(canvas, radius(source) + 5 * unit, from, 4 * unit);
                    }
                }
                break;
            case FORMANT:
                int data = head.visual.formant;
                boolean fallback = selected && panel.audio.playing && data != 0 && NoutHeadVisual.voiced(data) == 0;
                float spacing = fallback ? .024f : .015f;
                for (int j = 0; j < 4; j++) {
                    float at = angle - .038f - spacing * j;
                    if (fallback) {
                        paint.setStyle(Paint.Style.FILL);
                        canvas.drawCircle(x(ring, at), y(ring, at), 1.3f * unit, paint);
                    } else tick(canvas, ring, at, (j % 2 == 0 ? 5 : 3) * unit);
                }
                break;
        }
    }

    private void drawSeam(Canvas canvas, float ring, int layer) {
        NoutWave.Sample sample = panel.sources[layer];
        float width = Math.min(.25f, sample.rate * panel.loopJoin() * .001f / sample.frames);
        if (width == 0) return;
        paint.setColor(COLORS[layer]);
        paint.setAlpha(225);
        paint.setStrokeWidth(2.6f * unit);
        drawArc(canvas, ring + 5 * unit, 360 - width / (1 - width) * 360, width / (1 - width) * 360);
        tick(canvas, ring + 5 * unit, 0, 3 * unit);
        paint.setStrokeWidth(unit);
    }

    private void drawGrain(Canvas canvas, long mark, boolean outer) {
        int layer = NoutHeadVisual.grainRing(mark, outer);
        float phase = NoutHeadVisual.grainPhase(mark, outer);
        float strength = NoutHeadVisual.grainStrength(mark);
        float r = radius(layer) + NoutHeadVisual.grainPan(mark) * 5 * unit;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(COLORS[layer]);
        paint.setAlpha((int) (64 + 175 * strength));
        canvas.drawCircle(x(r, phase), y(r, phase), (1.3f + 2.9f * strength) * unit, paint);
    }

    private void drawWavesets(Canvas canvas, long visual) {
        if (visual == 0) return;
        int layer = NoutHeadVisual.waveRing(visual), detail = NoutHeadVisual.waveDetail(visual);
        NoutWave.Sample sample = panel.sources[layer];
        NoutWavesets.Map[] maps = sample.wavesets;
        if (maps == null || detail >= maps.length) return;
        NoutWavesets.Map map = maps[detail];
        int count = NoutHeadVisual.waveCount(visual), first = NoutHeadVisual.waveFirst(visual);
        if (count == 0 || count > map.cycles || first >= map.cycles) return;
        paint.setColor(COLORS[layer]);
        paint.setAlpha(220);
        float r = radius(layer) + 4 * unit;
        for (int i = 0; i < count; i++) {
            int cycle = (first + i) % map.cycles;
            float begin = map.crossing[cycle] / sample.frames;
            float end = map.crossing[cycle + 1] / sample.frames;
            paint.setStrokeWidth((cycle == NoutHeadVisual.waveCurrent(visual) ? 3.2f : 1f) * unit);
            drawArc(canvas, r, begin * 360, (end - begin) * 360);
            tick(canvas, r, begin, 2.6f * unit);
        }
        paint.setStrokeWidth(unit);
    }

    private void drawArc(Canvas canvas, float r, float start, float extent) {
        arc.set(half - r, half - r, half + r, half + r);
        canvas.drawArc(arc, start - 90, extent, false, paint);
    }

    private void tick(Canvas canvas, float r, float angle, float size) {
        canvas.drawLine(x(r - size, angle), y(r - size, angle), x(r + size, angle), y(r + size, angle), paint);
    }

    private static float blendAngles(float first, float second, float blend) {
        float difference = second - first;
        if (difference > .5f) difference -= 1;
        if (difference < -.5f) difference += 1;
        float angle = first + difference * blend;
        if (angle < 0f) return angle + 1f;
        return angle >= 1f ? angle - 1f : angle;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked(), pointer = event.getActionIndex();
        long time = event.getEventTime();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            if (panel.micBusy()) return true;
            if (action == MotionEvent.ACTION_DOWN) panel.controllerRingsTouched();
            float x = event.getX(pointer) - offsetX, y = event.getY(pointer) - offsetY;
            int hit = hitHead(x, y);
            int head = hit >= 0 ? hit : freeHead();
            if (head < 0) return true;
            boolean radial = panel.dragMode != NoutActivity.ANGLE;
            boolean angular = panel.dragMode != NoutActivity.RADIUS;
            panel.grab(head, radial, angular, time);
            float distance = (float) Math.hypot(x - half, y - half);
            float rawRadius = (distance / width - INNER) / STEP;
            float angle = angle(x, y);
            NoutEngine.Head target = panel.audio.engine.heads[head];
            float radiusOffset = hit >= 0 ? target.radius - rawRadius : 0;
            float phase = headAngle(target);
            float phaseOffset = hit >= 0 ? phase - angle : 0;
            Drag drag = new Drag(head, radial, angular, radiusOffset, phaseOffset, hit >= 0 ? angle : -1, phase);
            touches.put(event.getPointerId(pointer), drag);
            move(drag, x, y, time);
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < event.getPointerCount(); i++) {
                Drag drag = touches.get(event.getPointerId(i));
                if (drag != null) move(drag, event.getX(i) - offsetX, event.getY(i) - offsetY, time);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            int id = event.getPointerId(pointer);
            Drag drag = touches.get(id);
            if (drag != null) {
                move(drag, event.getX(pointer) - offsetX, event.getY(pointer) - offsetY, time);
                panel.release(drag.head, false, time);
                touches.remove(id);
            }
            if (action == MotionEvent.ACTION_UP) performClick();
        } else if (action == MotionEvent.ACTION_CANCEL) cancel();
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }

    void cancel() {
        long time = SystemClock.uptimeMillis();
        for (int i = 0; i < touches.size(); i++) panel.release(touches.valueAt(i).head, true, time);
        touches.clear();
    }

    void releaseHead(int head, long time) {
        for (int i = 0; i < touches.size(); i++) {
            if (touches.valueAt(i).head != head) continue;
            touches.removeAt(i);
            panel.release(head, false, time);
            return;
        }
    }

    private int hitHead(float x, float y) {
        int nearest = -1;
        double distance = 34 * unit;
        for (int i = 0; i < NoutEngine.COUNT; i++) {
            if (touchFor(i) != null) continue;
            NoutEngine.Head head = panel.audio.engine.heads[i];
            float ring = head.radius;
            float phase = headAngle(head);
            double candidate = Math.hypot(x - x(radius(ring), phase), y - y(radius(ring), phase));
            if (candidate < distance) { nearest = i; distance = candidate; }
        }
        return nearest;
    }

    private static float headAngle(NoutEngine.Head head) {
        return headAngle(head, head.radius);
    }

    static float headAngle(NoutEngine.Head head, float radius) {
        int inner = (int) radius;
        return blendAngles(head.phaseOf(inner), head.phaseOf(Math.min(3, inner + 1)), radius - inner);
    }

    private int freeHead() {
        if (touchFor(panel.selectedHead) == null) return panel.selectedHead;
        for (int head = 0; head < NoutEngine.COUNT; head++) if (touchFor(head) == null) return head;
        return -1;
    }

    private Drag touchFor(int head) {
        for (int i = 0; i < touches.size(); i++) {
            Drag touch = touches.valueAt(i);
            if (touch.head == head) return touch;
        }
        return null;
    }

    private float angle(float x, float y) {
        float phase = (float) (Math.atan2(x - half, half - y) / TURN);
        return phase < 0 ? phase + 1 : phase;
    }

    private void move(Drag drag, float x, float y, long time) {
        float distance = (float) Math.hypot(x - half, y - half);
        float angle = angle(x, y);
        float change = Math.abs(angle - drag.lastAngle);
        boolean seek = drag.angular && distance > width * .075f
                && (drag.lastAngle < 0 || Math.min(change, 1 - change) > .0008f);
        if (seek) {
            drag.lastAngle = angle;
            float phase = angle + drag.phaseOffset;
            drag.phase = (float) (phase - Math.floor(phase));
        }
        if (drag.radial) {
            float ring = (distance / width - INNER) / STEP + drag.radiusOffset;
            drag.radius = Math.max(0, Math.min(3, ring));
        }
        float capturedAngle = drag.phase >= 0 ? drag.phase : drag.initialPhase;
        panel.drag(drag.head, drag.radius, seek ? drag.phase : -1, drag.angular, capturedAngle, time);
        postInvalidateOnAnimation();
    }
}
