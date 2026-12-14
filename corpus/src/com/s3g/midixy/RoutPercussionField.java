package com.s3g.midixy;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.Locale;

/** Voronoi cells with neutral strike hills so the colored path cursors stay distinct. */
final class RoutPercussionField {
    private static final int[] CELL = {0xff252b2c, 0xff303435, 0xff272c2d, 0xff2e3233, 0xff222829, 0xff333637};
    private static final float[] STOPS = {0, .2f, .4f, .6f, .8f, 1};
    private static final int[] HILL = new int[STOPS.length];
    static {
        for (int i = 0; i < HILL.length; i++) {
            double radius = STOPS[i] / .34;
            int alpha = i == HILL.length - 1 ? 0 : (int) (255 * Math.exp(-.5 * radius * radius));
            HILL[i] = alpha << 24 | 0xe6eceb;
        }
    }

    private final Path[] cells = new Path[RoutPercussion.PADS];
    private final RadialGradient[] gradients = new RadialGradient[RoutPercussion.PADS];
    private final float[] x = new float[RoutPercussion.PADS], y = new float[RoutPercussion.PADS];
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RoutPercussion kit;
    private int width, height, revision;

    RoutPercussionField() {
        for (int i = 0; i < cells.length; i++) cells[i] = new Path();
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setTextAlign(Paint.Align.CENTER);
    }

    void draw(Canvas canvas, RoutPercussion current, int width, int height,
              float density, int selected, long now) {
        if (width == 0 || height == 0) return;
        current.geometry.update(current);
        if (kit != current || this.width != width || this.height != height
                || revision != current.geometry.revision) rebuild(current, width, height);
        float radius = RoutPercussion.RADIUS * height;
        for (int i = 0; i < cells.length; i++) {
            canvas.save();
            canvas.clipPath(cells[i]);
            canvas.drawColor(CELL[i]);
            paint.setColor(0xffffffff);
            paint.setShader(gradients[i]);
            canvas.drawCircle(x[i], y[i], radius * 1.24f, paint);
            paint.setShader(null);
            double age = now - kit.flash[i];
            if (kit.flash[i] > 0 && age >= 0 && age < 230) {
                paint.setColor(((int) (115 * (1 - age / 230)) << 24) | 0xfaffff);
                canvas.drawCircle(x[i], y[i], radius, paint);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(density * (selected == i ? 2 : 1));
            paint.setColor(selected == i ? 0xfff0f6f5 : 0x65ecf1f0);
            canvas.drawCircle(x[i], y[i], radius, paint);
            paint.setStyle(Paint.Style.FILL);
            canvas.restore();
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xff596162);
        paint.setStrokeWidth(density);
        for (Path path : cells) canvas.drawPath(path, paint);
        paint.setStyle(Paint.Style.FILL);
        for (int i = 0; i < cells.length; i++) {
            float textSize = Math.min(radius / 2.6f, density * 14);
            paint.setTextSize(textSize);
            paint.setColor(0xff202525);
            canvas.drawText(RoutPercussion.nodeName(i), x[i], y[i] + textSize * .34f, paint);
            paint.setTextSize(Math.min(radius * .34f, density * 11));
            paint.setColor(0xffebf0ef);
            canvas.save();
            canvas.clipPath(cells[i]);
            float labelY = y[i] + radius + density * 13;
            if (labelY >= height - density * 3) labelY = y[i] - radius - density * 5;
            canvas.drawText(RoutPercussion.SOUNDS[kit.patches[i].sound].label.toUpperCase(Locale.US),
                    x[i], labelY, paint);
            canvas.restore();
        }
    }

    private void rebuild(RoutPercussion next, int width, int height) {
        boolean resized = kit != next || this.width != width || this.height != height;
        kit = next;
        this.width = width;
        this.height = height;
        RoutPercussionGeometry geometry = kit.geometry;
        revision = geometry.revision;
        for (int i = 0; i < cells.length; i++) {
            float px = kit.x[i] * width, py = (1 - kit.y[i]) * height;
            if (resized || px != x[i] || py != y[i]) {
                gradients[i] = new RadialGradient(px, py, height * RoutPercussion.RADIUS * 1.24f,
                        HILL, STOPS, Shader.TileMode.CLAMP);
                x[i] = px;
                y[i] = py;
            }
            Path path = cells[i];
            path.rewind();
            if (geometry.count[i] == 0) continue;
            path.moveTo(geometry.x[i][0] * width, (1 - geometry.y[i][0]) * height);
            for (int j = 1; j < geometry.count[i]; j++) {
                path.lineTo(geometry.x[i][j] * width, (1 - geometry.y[i][j]) * height);
            }
            path.close();
        }
    }
}
