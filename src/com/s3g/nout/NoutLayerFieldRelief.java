package com.s3g.nout;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

/** The FX field's planar face, extruded rim, and shared render and touch projection. */
final class NoutLayerFieldRelief {
    static final float FACE = .025f, PIN = .074f;
    private static final float BASE = -.109f, SCALE = .95f;
    private final Path edge = new Path(), wall = new Path(), footing = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] top = new float[NoutLayerField.OUTLINE_POINTS * 2];
    private final float[] bottom = new float[top.length];
    private final float[] point = new float[2];
    private final Matrix projection = new Matrix();
    private final float density;
    private LinearGradient wallLight;
    private float size;

    NoutLayerFieldRelief(float density) {
        this.density = density;
    }

    void layout(float size) {
        this.size = size;
        edge.rewind();
        wall.rewind();
        footing.rewind();
        if (size <= 0) return;
        for (int i = 0; i < top.length; i += 2) {
            NoutLayerField.outlinePoint(i / 2, point);
            float x = point[0], y = point[1];
            project(x, y, FACE, top, i);
            project(x, y, BASE, bottom, i);
            if (i == 0) edge.moveTo(top[i], top[i + 1]);
            else edge.lineTo(top[i], top[i + 1]);
        }
        edge.close();
        for (int i = 0; i < top.length; i += 2) {
            int next = (i + 2) % top.length;
            float dx = top[next] - top[i], dy = top[next + 1] - top[i + 1];
            float dropX = bottom[i] - top[i], dropY = bottom[i + 1] - top[i + 1];
            if (dx * dropY >= dy * dropX) continue;
            wall.moveTo(top[i], top[i + 1]);
            wall.lineTo(top[next], top[next + 1]);
            wall.lineTo(bottom[next], bottom[next + 1]);
            wall.lineTo(bottom[i], bottom[i + 1]);
            wall.close();
            footing.moveTo(bottom[i], bottom[i + 1]);
            footing.lineTo(bottom[next], bottom[next + 1]);
        }
        wallLight = new LinearGradient(0, size * .49f, 0, size * .94f,
                new int[]{0xff55676a, 0xff304045, 0xff1a2429}, null, Shader.TileMode.CLAMP);

        float[] face = {0, 0, size, 0, size, size, 0, size};
        float[] corners = new float[face.length];
        for (int i = 0; i < face.length; i += 2) {
            project(face[i] / size, face[i + 1] / size, FACE, corners, i);
        }
        projection.setPolyToPoly(face, 0, corners, 0, 4);
    }

    void drawBody(Canvas canvas) {
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(wallLight);
        canvas.drawPath(wall, paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.2f * density);
        paint.setColor(0xff425458);
        canvas.drawPath(footing, paint);
    }

    void drawRim(Canvas canvas) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.05f * density);
        paint.setColor(0xff819393);
        canvas.drawPath(edge, paint);
    }

    void projectFace(Canvas canvas) { canvas.concat(projection); }

    void project(float x, float y, float height, float[] out) {
        project(x, y, height, out, 0);
    }

    private void project(float x, float y, float height, float[] out, int offset) {
        float extent = size * SCALE, center = size * .5f;
        out[offset] = center + extent * NoutRingProjection.screenX(x - .5f, y - .5f, height);
        out[offset + 1] = center + extent * NoutRingProjection.screenY(y - .5f, height);
    }

    void unproject(float x, float y, float height, float[] out) {
        float extent = size * SCALE, center = size * .5f;
        float planeY = NoutRingProjection.planeY((y - center) / extent, height);
        out[0] = .5f + NoutRingProjection.planeX((x - center) / extent, planeY, height);
        out[1] = .5f + planeY;
    }
}
