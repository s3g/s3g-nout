package com.s3g.midixy;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;

/** Draws and highlights the same pitch cells used by live touch and loop playback. */
final class RoutSynthField {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path[] polygons = new Path[RoutSynth.FIELD_CELLS];
    private final float[] labelX = new float[RoutSynth.FIELD_CELLS], labelY = new float[RoutSynth.FIELD_CELLS];
    private final float[] labelWidth = new float[RoutSynth.FIELD_CELLS];
    private final int[] playing = new int[GestureEngine.LANES];
    private RoutSynthGeometry geometry;
    private int width, height, revision;

    RoutSynthField() {
        for (int i = 0; i < polygons.length; i++) polygons[i] = new Path();
    }

    void draw(Canvas canvas, GestureEngine engine, int width, int height, float density,
              Typeface typeface, int selected) {
        RoutSynth synth = engine.synth;
        synth.geometry.update(synth);
        if (geometry != synth.geometry || width != this.width || height != this.height
                || revision != geometry.revision) rebuild(synth.geometry, width, height);
        for (GestureEngine.Lane lane : engine.lanes) playing[lane.index] = engine.synthNote(lane);
        paint.setTypeface(typeface);
        paint.setTextAlign(Paint.Align.CENTER);
        float labelSize = Math.min(density * 14, .36f * height / synth.rows());
        for (int i = 0; i < geometry.size; i++) {
            int cell = geometry.cells[i];
            if (!geometry.contains(cell)) continue;
            int note = synth.note(cell);
            boolean rest = synth.corpus == null || !synth.corpus.populated(cell);
            boolean active = !rest && isPlaying(note), focused = cell == selected;
            int idle = rest ? 0xff171d20 : synth.corpus.shade(cell, synth.materialSort);
            paint.setColor(focused || active ? 0xff435442 : idle);
            canvas.drawPath(polygons[cell], paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1, density * (focused ? 2 : 1)));
            paint.setColor(focused || active ? PanelStyle.ACCENT : PanelStyle.LINE);
            canvas.drawPath(polygons[cell], paint);
            float dx = synth.drift.x[cell], dy = synth.drift.y[cell];
            if (dx * dx + dy * dy > .0025f) {
                int edge = 0, n = geometry.count[cell];
                float furthest = -Float.MAX_VALUE;
                for (int v = 0; v < n; v++) {
                    int w = (v + 1) % n;
                    float projection = (geometry.x[cell][v] + geometry.x[cell][w]) * synth.aspect * dx
                            + (geometry.y[cell][v] + geometry.y[cell][w]) * dy;
                    if (projection > furthest) { furthest = projection; edge = v; }
                }
                int w = (edge + 1) % n;
                paint.setColor(0xffdfa978);
                paint.setStrokeWidth(2f * density);
                canvas.drawLine(width * geometry.x[cell][edge], height * (1 - geometry.y[cell][edge]),
                        width * geometry.x[cell][w], height * (1 - geometry.y[cell][w]), paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(focused || active ? PanelStyle.ACCENT : rest ? PanelStyle.DIM : PanelStyle.TEXT);
            if (rest && cell < RoutSynth.FIRST_REST && synth.corpus == null) continue;
            String label = synth.cellLabel(cell);
            float size = rest ? labelSize * .82f : labelSize;
            paint.setTextSize(size);
            float available = labelWidth[cell] - 4 * density;
            float measure = paint.measureText(label);
            if (measure > available && available > 0) paint.setTextSize(size * available / measure);
            float px = geometry.siteX[cell] * width, py = (1 - geometry.siteY[cell]) * height;
            if (selected >= 0) canvas.drawCircle(px, py, (focused ? 3 : 2) * density, paint);
            canvas.save();
            canvas.clipPath(polygons[cell]);
            float offset = selected >= 0 ? 8 * density : 0;
            canvas.drawText(label, labelX[cell],
                    labelY[cell] + offset - (paint.ascent() + paint.descent()) / 2, paint);
            canvas.restore();
        }
    }

    private void rebuild(RoutSynthGeometry next, int width, int height) {
        this.geometry = next;
        this.width = width;
        this.height = height;
        this.revision = next.revision;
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

    private boolean isPlaying(int note) {
        for (int pitch : playing) if (pitch == note) return true;
        return false;
    }
}
