package com.s3g.midixy;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;

/** Draws the moving plate boundaries and the points of contact inside them. */
final class RoutSynthField {
    private static final int LINE = 0xff626262, NEUTRAL = 0xffa6a6a6;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint light = new Paint(Paint.DITHER_FLAG);
    private final Path boundaries = new Path(), rests = new Path(), triangle = new Path();
    private final Path[] polygons = new Path[RoutSynth.FIELD_CELLS];
    private final float[] labelX = new float[RoutSynth.FIELD_CELLS], labelY = new float[RoutSynth.FIELD_CELLS];
    private final float[] labelWidth = new float[RoutSynth.FIELD_CELLS];
    private final Matrix transform = new Matrix();
    private final float[] affine = {1,0,0, 0,1,0, 0,0,1};
    private final LinearGradient[] ramps = new LinearGradient[GestureEngine.LANES + 1];
    private final int[] hues = new int[ramps.length];
    private static final float[] STOPS = {0, .24f, .62f, .92f, 1};
    // Android pointer IDs and lane IDs are independent. KEYS keeps its strike while the finger moves.
    private final int[] pointers = new int[32];
    private final float[] touchX = new float[pointers.length], touchY = new float[pointers.length];
    private int fingers;
    private GestureEngine touchOwner;
    private RoutSynthGeometry geometry;
    private int width, height, revision;

    RoutSynthField() {
        for (int i = 0; i < polygons.length; i++) polygons[i] = new Path();
        triangle.moveTo(0, 0);
        triangle.lineTo(1, 0);
        triangle.lineTo(1, 1);
        triangle.close();
        light.setColor(Color.WHITE);
    }

    void clearTouches() {
        fingers = 0;
        touchOwner = null;
    }

    void touches(GestureEngine owner, MotionEvent event, int w, int h) {
        clearTouches();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP || w <= 0 || h <= 0) return;
        touchOwner = owner;
        for (int i = 0; i < event.getPointerCount() && fingers < pointers.length; i++) {
            if (action == MotionEvent.ACTION_POINTER_UP && i == event.getActionIndex()) continue;
            pointers[fingers] = event.getPointerId(i);
            touchX[fingers] = GestureEngine.clamp(event.getX(i) / w);
            touchY[fingers] = GestureEngine.clamp(1 - event.getY(i) / h);
            fingers++;
        }
    }

    void draw(Canvas canvas, GestureEngine engine, int width, int height, float density,
              Typeface typeface, int selected, RoutPercussionAudio audio, int bank, int[] colors) {
        if (width <= 0 || height <= 0) return;
        RoutSynth synth = engine.synth;
        synth.geometry.update(synth);
        if (geometry != synth.geometry || width != this.width || height != this.height
                || revision != geometry.revision) rebuild(synth, width, height);
        canvas.drawColor(Color.BLACK);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff252525);
        canvas.drawPath(rests, paint);
        for (GestureEngine.Lane lane : engine.lanes) {
            if (!lane.gate) continue;
            float x = lane.current.x, y = lane.current.y;
            if (lane.pointer >= 0 && touchOwner == engine) {
                for (int f = 0; f < fingers; f++) {
                    if (pointers[f] != lane.pointer) continue;
                    x = touchX[f];
                    y = touchY[f];
                    break;
                }
            }
            int cell = geometry.cellAt(x, y);
            if (!geometry.contains(cell)) continue;
            boolean playable = synth.corpus != null && synth.corpus.populated(cell);
            float strength = .65f + .35f * GestureEngine.clamp(lane.current.z);
            if (synth.screen.enabled)
                strength *= .22f + .78f * synth.screen.at(lane.current.x, lane.current.y, synth.aspect);
            NoutCorpusVoices.Target target = audio == null ? null : audio.materialTarget(bank * GestureEngine.LANES + lane.index);
            if (target != null && target.corpus == synth.corpus) {
                if (target.edge != null && target.edge.cell != cell && geometry.contains(target.edge.cell)) {
                    float share = RoutSynthGeometry.crossingShare(target.crossing);
                    siteLight(canvas, target.edge.cell, lane.index, colors[lane.index], strength * share);
                    strength *= 1 - share;
                }
                if (target.cell != cell && geometry.contains(target.cell))
                    siteLight(canvas, target.cell, lane.index, colors[lane.index], strength * .30f);
                if (target.partnerCell != target.cell && target.partnerCell != cell
                        && geometry.contains(target.partnerCell)) {
                    float share = partnerLight(target);
                    if (share > 0) siteLight(canvas, target.partnerCell, lane.index, colors[lane.index], strength * share);
                }
            }
            illuminate(canvas, cell, x, y, playable ? lane.index : GestureEngine.LANES,
                    playable ? colors[lane.index] : NEUTRAL, playable ? strength : strength * .42f);
        }
        if (touchOwner == engine) {
            for (int f = 0; f < fingers; f++) {
                if (engine.laneForPointer(pointers[f]) != null) continue;
                int cell = geometry.cellAt(touchX[f], touchY[f]);
                if (geometry.contains(cell))
                    illuminate(canvas, cell, touchX[f], touchY[f], GestureEngine.LANES, NEUTRAL, .28f);
            }
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1.15f, density * .70f));
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setColor(LINE);
        canvas.drawPath(boundaries, paint);
        if (selected >= 0) drawEditor(canvas, synth, typeface, density, selected);
    }

    private static float partnerLight(NoutCorpusVoices.Target target) {
        NoutSamplePatch p = target.patch;
        if (p.engine == NoutSamplePatch.Engine.SEAM)
            return .35f * (target.gesture < 0 ? 1f : target.edgeDepth) * p.value(NoutSamplePatch.COMPARE_DEPTH) * .01f;
        return p.pairedGrains() && p.value(NoutSamplePatch.SPREAD) > 0 ? .22f : 0;
    }

    private void siteLight(Canvas c, int cell, int lane, int color, float gain) {
        illuminate(c, cell, labelX[cell] / width, 1 - labelY[cell] / height, lane, color, gain);
    }

    private void illuminate(Canvas canvas, int cell, float x, float y, int slot, int hue, float gain) {
        if (ramps[slot] == null || hues[slot] != hue) {
            int rgb = hue & 0x00ffffff;
            ramps[slot] = new LinearGradient(0, 0, 1, 0,
                    new int[]{rgb | 0xff000000, rgb | 0xb9000000, rgb | 0x3d000000, rgb, rgb},
                    STOPS, Shader.TileMode.CLAMP);
            hues[slot] = hue;
        }
        light.setShader(ramps[slot]);
        light.setAlpha(Math.round(255 * gain));
        // Each triangle maps x=0 to the contact and x=1 to a whole polygon edge.
        // Adjacent triangles agree along their common ray, even for an off-center touch.
        float cx = x * width, cy = (1 - y) * height;
        affine[2] = cx;
        affine[5] = cy;
        int count = geometry.count[cell];
        for (int i = 0, prev = count - 1; i < count; prev = i++) {
            float ax = geometry.x[cell][prev] * width, ay = (1 - geometry.y[cell][prev]) * height;
            float bx = geometry.x[cell][i] * width, by = (1 - geometry.y[cell][i]) * height;
            affine[0] = ax - cx;
            affine[3] = ay - cy;
            affine[1] = bx - ax;
            affine[4] = by - ay;
            transform.setValues(affine);
            canvas.save();
            canvas.concat(transform);
            canvas.drawPath(triangle, light);
            canvas.restore();
        }
    }

    private void drawEditor(Canvas canvas, RoutSynth synth, Typeface typeface, float density, int selected) {
        paint.setTypeface(typeface);
        paint.setTextAlign(Paint.Align.CENTER);
        if (geometry.contains(selected)) {
            paint.setColor(0xffdddddd);
            paint.setStrokeWidth(Math.max(1, density * .85f));
            canvas.drawPath(polygons[selected], paint);
        }
        paint.setStyle(Paint.Style.FILL);
        float labelSize = Math.min(density * 14, .36f * height / synth.rows());
        for (int i = 0; i < geometry.size; i++) {
            int cell = geometry.cells[i];
            if (!geometry.contains(cell)) continue;
            boolean rest = synth.corpus == null || !synth.corpus.populated(cell);
            if (rest && cell < RoutSynth.FIRST_REST && synth.corpus == null) continue;
            paint.setColor(cell == selected ? 0xffeeeeee : rest ? 0xff818181 : 0xffaaaaaa);
            String label = synth.cellLabel(cell);
            float size = rest ? labelSize * .82f : labelSize;
            paint.setTextSize(size);
            float available = labelWidth[cell] - 4 * density;
            float measure = paint.measureText(label);
            if (measure > available && available > 0) paint.setTextSize(size * available / measure);
            canvas.save();
            canvas.clipPath(polygons[cell]);
            canvas.drawCircle(geometry.siteX[cell] * width, (1 - geometry.siteY[cell]) * height,
                    (cell == selected ? 2.5f : 1.5f) * density, paint);
            canvas.drawText(label, labelX[cell], labelY[cell] + 8 * density - (paint.ascent() + paint.descent()) / 2, paint);
            canvas.restore();
        }
    }

    private void rebuild(RoutSynth synth, int width, int height) {
        RoutSynthGeometry next = synth.geometry;
        geometry = next;
        this.width = width;
        this.height = height;
        revision = next.revision;
        boundaries.rewind();
        rests.rewind();
        for (int i = 0; i < next.size; i++) {
            int cell = next.cells[i];
            Path path = polygons[cell];
            path.rewind();
            if (!next.contains(cell)) continue;
            path.moveTo(next.x[cell][0] * width, (1 - next.y[cell][0]) * height);
            float sumX = next.x[cell][0], sumY = next.y[cell][0];
            for (int v = 1; v < next.count[cell]; v++) {
                path.lineTo(next.x[cell][v] * width, (1 - next.y[cell][v]) * height);
                sumX += next.x[cell][v];
                sumY += next.y[cell][v];
            }
            path.close();
            if (synth.note(cell) == RoutSynth.REST) rests.addPath(path);
            // Shared edges run in opposite directions in adjacent polygons. Stroke them once.
            for (int v = 0, prior = next.count[cell] - 1; v < next.count[cell]; prior = v++) {
                float ax = next.x[cell][prior], ay = next.y[cell][prior];
                float bx = next.x[cell][v], by = next.y[cell][v];
                boolean frame = (ax == bx && (ax == 0 || ax == 1)) || (ay == by && (ay == 0 || ay == 1));
                if (!frame && (Math.abs(by - ay) > .00001f ? by < ay : bx <= ax)) continue;
                boundaries.moveTo(ax * width, (1 - ay) * height);
                boundaries.lineTo(bx * width, (1 - by) * height);
            }
            labelX[cell] = width * sumX / next.count[cell];
            float cy = sumY / next.count[cell], cx = sumX / next.count[cell];
            labelY[cell] = height * (1 - cy);
            float left = 0, right = 1;
            for (int v = 0, prior = next.count[cell] - 1; v < next.count[cell]; prior = v++) {
                float y0 = next.y[cell][prior], y1 = next.y[cell][v];
                if ((y0 >= cy) == (y1 >= cy)) continue;
                float x0 = next.x[cell][prior];
                float edge = x0 + (cy - y0) / (y1 - y0) * (next.x[cell][v] - x0);
                if (edge < cx) left = Math.max(left, edge);
                else right = Math.min(right, edge);
            }
            labelWidth[cell] = 2 * width * Math.min(cx - left, right - cx);
        }
    }
}
