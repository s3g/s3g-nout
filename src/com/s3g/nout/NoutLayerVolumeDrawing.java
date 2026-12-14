package com.s3g.nout;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.Typeface;

/** Projects the FX volume, with an editable slice through its weighted 3D Voronoi diagram. */
final class NoutLayerVolumeDrawing {
    private static final int RESOLUTION = 56, OUTLINE = NoutLayerField.OUTLINE_POINTS, LEVELS = 13;
    private static final int CAP = LEVELS * OUTLINE, VERTICES = CAP + 1;
    private static final float HEIGHT = .76f, YAW_SINE = .258819f, YAW_COSINE = .965926f;
    private static final int[][] PALETTES = {
        {0xffbbc9c6, 0xff8bd6c5, 0xffefb28a, 0xffc9aeea, 0xffc4d782, 0xff80b9e3, 0xffdb8fba, 0xffe2d478, 0xffed9090},
        {0xffb9c5d1, 0xff78cef4, 0xffeeabc9, 0xffb6a6ff, 0xff83ddd2, 0xff9b9ef0, 0xffd28ded, 0xffa3d989, 0xfff4a580},
        {0xffccd3d0, 0xffacd2c5, 0xffe3b496, 0xffc9b9dd, 0xffced6ab, 0xffa6c7dc, 0xffd8afc7, 0xffdfcc99, 0xffdfa8a2}
    };

    static int color(int palette, int site) { return PALETTES[palette][site]; }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path hull = new Path(), ribs = new Path(), slice = new Path(), seams = new Path(), path = new Path();
    private final Matrix projection = new Matrix(), textureScale = new Matrix();
    private final Bitmap image = Bitmap.createBitmap(RESOLUTION, RESOLUTION, Bitmap.Config.ARGB_8888);
    private final BitmapShader texture = new BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
    private final int[] pixels = new int[RESOLUTION * RESOLUTION];
    private final float[] shellWorld = new float[VERTICES * 3], shellScreen = new float[VERTICES * 2];
    private final short[] shellIndices = new short[OUTLINE * (6 * (LEVELS - 1) + 3)];
    private final int[] shellColors = new int[VERTICES];
    private NoutLayerVolume.Layout coloredShell;
    private int indexCount, shellPalette;
    private final float[] point = new float[2], pin = new float[2], face = new float[8], screen = new float[8];
    private final float[] gains = new float[NoutLayerVolume.COUNT], terms = new float[gains.length];
    private final float density;
    private NoutLayerVolume.Layout cachedLayout;
    private int cachedPalette = -1, cachedDepth = -1;
    private boolean tilted;
    private NoutLayerMotion.Take cachedTake;
    private float cachedTakeDepth;
    private float size;

    NoutLayerVolumeDrawing(float density) {
        this.density = density;
        paint.setTypeface(Typeface.MONOSPACE);
    }

    void layout(float width) {
        size = width;
        regenerateHull();
        cachedDepth = -1;
        if (size > 0) {
            textureScale.setScale(size / RESOLUTION, size / RESOLUTION);
            texture.setLocalMatrix(textureScale);
        }
    }

    void setTilt(boolean value) {
        if (tilted == value) return;
        tilted = value;
        regenerateHull();
    }

    private static float height(float depth) { return (depth - .5f) * HEIGHT; }

    void project(float x, float y, float z, float[] out) {
        x -= .5f;
        y -= .5f;
        if (tilted) {
            float rotatedX = YAW_COSINE * x - YAW_SINE * y, rotatedY = YAW_SINE * x + YAW_COSINE * y;
            float altitude = height(z);
            out[0] = size * (.528f + .79f * NoutRingProjection.screenX(rotatedX, rotatedY, altitude));
            out[1] = size * (.369f + .79f * NoutRingProjection.screenY(rotatedY, altitude));
        } else {
            out[0] = size * (.5f + .91f * x);
            out[1] = size * (.5f + .91f * y);
        }
    }

    private void unproject(float x, float y, float z, float[] out) {
        if (tilted) {
            float altitude = height(z);
            float rotatedY = NoutRingProjection.planeY((y / size - .369f) / .79f, altitude);
            float rotatedX = NoutRingProjection.planeX((x / size - .528f) / .79f, rotatedY, altitude);
            out[0] = .5f + YAW_COSINE * rotatedX + YAW_SINE * rotatedY;
            out[1] = .5f - YAW_SINE * rotatedX + YAW_COSINE * rotatedY;
        } else {
            out[0] = .5f + (x / size - .5f) / .91f;
            out[1] = .5f + (y / size - .5f) / .91f;
        }
    }

    void sitePosition(NoutLayerVolume.Layout layout, int site, float[] out) {
        float depth = layout.z(site);
        project(layout.x(site), layout.y(site), depth, out);
        if (!tilted) out[1] -= siteOffset(depth);
    }

    void siteDragPosition(float x, float y, float z, float[] out) {
        unproject(x, tilted ? y : y + siteOffset(z), z, out);
    }

    private float siteOffset(float z) { return (z - .5f) * 70 * density; }

    boolean touch(float x, float y, float z, float[] out) {
        if (size <= 0) return false;
        unproject(x, y, z, out);
        return NoutLayerVolume.touch(out[0], out[1], z, out);
    }

    private void regenerateHull() {
        cachedTake = null;
        hull.rewind();
        ribs.rewind();
        indexCount = 0;
        coloredShell = null;
        if (size <= 0 || !tilted) return;
        for (int level = 0; level < LEVELS; level++) {
            float z = level / (float) (LEVELS - 1);
            for (int i = 0; i < OUTLINE; i++) {
                NoutLayerVolume.outlinePoint(i, z, point);
                project(point[0], point[1], z, pin);
                int vertex = level * OUTLINE + i;
                shellWorld[vertex * 3] = point[0];
                shellWorld[vertex * 3 + 1] = point[1];
                shellWorld[vertex * 3 + 2] = z;
                shellScreen[vertex * 2] = pin[0];
                shellScreen[vertex * 2 + 1] = pin[1];
            }
        }
        shellWorld[CAP * 3] = shellWorld[CAP * 3 + 1] = .5f;
        shellWorld[CAP * 3 + 2] = 1;
        project(.5f, .5f, 1, point);
        shellScreen[CAP * 2] = point[0];
        shellScreen[CAP * 2 + 1] = point[1];
        for (int i = 0; i < OUTLINE; i++) {
            int j = (i + 1) % OUTLINE;
            for (int level = 0; level < LEVELS - 1; level++) {
                int low = level * OUTLINE, high = low + OUTLINE;
                frontFace(low + i, low + j, high + i);
                frontFace(high + i, low + j, high + j);
            }
            int top = (LEVELS - 1) * OUTLINE;
            frontFace(CAP, top + i, top + j);
        }
        for (int angle = 0; angle < OUTLINE; angle++) {
            double radians = 2 * Math.PI * angle / OUTLINE;
            float ax = (float) Math.cos(radians), ay = (float) Math.sin(radians);
            int edge = 0;
            float limit = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < CAP; i++) {
                float distance = ax * shellScreen[i * 2] + ay * shellScreen[i * 2 + 1];
                if (distance > limit) { edge = i; limit = distance; }
            }
            if (angle == 0) hull.moveTo(shellScreen[edge * 2], shellScreen[edge * 2 + 1]);
            else hull.lineTo(shellScreen[edge * 2], shellScreen[edge * 2 + 1]);
        }
        hull.close();
        for (int level = 0; level < LEVELS; level += 3) {
            int index = level * OUTLINE * 2;
            ribs.moveTo(shellScreen[index], shellScreen[index + 1]);
            for (int i = 1; i < OUTLINE; i++) ribs.lineTo(shellScreen[index + 2 * i], shellScreen[index + 2 * i + 1]);
            ribs.close();
        }
        for (int i = 0; i < OUTLINE; i += OUTLINE / 8) {
            ribs.moveTo(shellScreen[i * 2], shellScreen[i * 2 + 1]);
            for (int level = 1; level < LEVELS; level++) {
                int index = 2 * (level * OUTLINE + i);
                ribs.lineTo(shellScreen[index], shellScreen[index + 1]);
            }
        }
    }

    private void frontFace(int a, int b, int c) {
        float ax = shellScreen[a * 2], ay = shellScreen[a * 2 + 1];
        float bx = shellScreen[b * 2] - ax, by = shellScreen[b * 2 + 1] - ay;
        float cx = shellScreen[c * 2] - ax, cy = shellScreen[c * 2 + 1] - ay;
        if (bx * cy <= by * cx) return;
        shellIndices[indexCount++] = (short) a;
        shellIndices[indexCount++] = (short) b;
        shellIndices[indexCount++] = (short) c;
    }

    private int blendedColor(NoutLayerVolume.Layout layout, int palette, float x, float y, float z, float shade) {
        NoutLayerVolume.gainsAt(layout, x, y, z, gains);
        float red = 0, green = 0, blue = 0;
        for (int site = 0; site < gains.length; site++) {
            int color = color(palette, site);
            float power = gains[site] * gains[site];
            int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
            red += power * r * r;
            green += power * g * g;
            blue += power * b * b;
        }
        return Color.rgb((int) (shade * Math.sqrt(red)), (int) (shade * Math.sqrt(green)), (int) (shade * Math.sqrt(blue)));
    }

    private void colorShell(NoutLayerVolume.Layout layout, int palette) {
        if (!tilted || (layout == coloredShell && palette == shellPalette)) return;
        coloredShell = layout;
        shellPalette = palette;
        for (int i = 0; i < VERTICES; i++) {
            float x = shellWorld[3 * i], y = shellWorld[3 * i + 1], z = shellWorld[3 * i + 2];
            float shade = .22f + .22f * z + .11f * (1 - y) + .05f * (1 - x);
            shellColors[i] = blendedColor(layout, palette, x, y, z, shade);
        }
    }

    private void updateSlice(NoutLayerVolume.Layout layout, int palette, int depth) {
        cachedLayout = layout;
        cachedPalette = palette;
        cachedDepth = depth;
        float z = depth / 40f;
        slice.rewind();
        for (int i = 0; i < OUTLINE; i++) {
            NoutLayerVolume.outlinePoint(i, z, point);
            float x = size * point[0], y = size * point[1];
            if (i == 0) slice.moveTo(x, y);
            else slice.lineTo(x, y);
        }
        slice.close();
        seams.rewind();
        for (int i = 0; i < gains.length; i++) {
            terms[i] = layout.x(i) * layout.x(i) + layout.y(i) * layout.y(i)
                    + NoutLayerVolume.depthDistance(z, layout.z(i)) - layout.bias(i);
        }
        for (int first = 0; first < gains.length; first++) {
            for (int second = first + 1; second < gains.length; second++) addSeam(layout, first, second);
        }
        for (int row = 0; row < RESOLUTION; row++) {
            for (int column = 0; column < RESOLUTION; column++) {
                float shade = palette == 2 ? .81f : .69f;
                pixels[row * RESOLUTION + column] = blendedColor(layout, palette,
                        (column + .5f) / RESOLUTION, (row + .5f) / RESOLUTION, z, shade);
            }
        }
        image.setPixels(pixels, 0, RESOLUTION, 0, 0, RESOLUTION, RESOLUTION);
    }

    /** Intersect the pair's bisector with every other site's half-plane in the current Z slice. */
    private void addSeam(NoutLayerVolume.Layout layout, int first, int second) {
        float x = layout.x(first), y = layout.y(first);
        float nx = layout.x(second) - x, ny = layout.y(second) - y;
        float norm = nx * nx + ny * ny;
        if (norm < .000001f) return;
        float line = (terms[second] - terms[first]) * .5f;
        float mx = nx * line / norm, my = ny * line / norm;
        float length = (float) Math.sqrt(norm);
        float dx = -ny / length, dy = nx / length, start = -2, end = 2;
        for (int site = 0; site < gains.length; site++) {
            if (site == first || site == second) continue;
            float ax = layout.x(site) - x, ay = layout.y(site) - y;
            float offset = (terms[site] - terms[first]) * .5f - ax * mx - ay * my;
            float slope = ax * dx + ay * dy;
            if (Math.abs(slope) < .000001f) {
                if (offset < 0) return;
            } else if (slope > 0) end = Math.min(end, offset / slope);
            else start = Math.max(start, offset / slope);
        }
        if (end <= start) return;
        seams.moveTo((mx + start * dx) * size, (my + start * dy) * size);
        seams.lineTo((mx + end * dx) * size, (my + end * dy) * size);
    }

    void draw(Canvas canvas, NoutLayerVolume.Layout layout, int palette, String[] labels,
              float depth, float[] heads, int activeHead, int selectedSite, boolean recording, NoutLayerMotion.Take take) {
        if (size <= 0) return;
        int depthStep = Math.round(depth * 40);
        if (layout != cachedLayout || palette != cachedPalette || depthStep != cachedDepth) {
            updateSlice(layout, palette, depthStep);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff203238);
        canvas.drawPath(hull, paint);
        if (indexCount > 0) {
            colorShell(layout, palette);
            paint.setColor(Color.WHITE);
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, shellScreen.length, shellScreen, 0,
                    null, 0, shellColors, 0, shellIndices, 0, indexCount, paint);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.7f * density);
        paint.setColor(0xff435f65);
        canvas.drawPath(ribs, paint);
        paint.setStrokeWidth(1.05f * density);
        paint.setColor(0xff6c868a);
        canvas.drawPath(hull, paint);

        int saved = canvas.save();
        for (int i = 0; i < face.length; i += 2) {
            float x = i == 2 || i == 4 ? 1 : 0, y = i >= 4 ? 1 : 0;
            face[i] = x * size;
            face[i + 1] = y * size;
            project(x, y, depth, point);
            screen[i] = point[0];
            screen[i + 1] = point[1];
        }
        projection.setPolyToPoly(face, 0, screen, 0, 4);
        canvas.concat(projection);
        paint.setColor(Color.WHITE);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(texture);
        if (tilted) paint.setAlpha(174);
        canvas.drawPath(slice, paint);
        paint.setShader(null);
        canvas.clipPath(slice);
        paint.setColor(0x9fc3d6d0);
        paint.setStrokeWidth(density);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawPath(seams, paint);
        canvas.restoreToCount(saved);
        if (take != null && (take != cachedTake || take.z == null && depth != cachedTakeDepth)) {
            cachedTake = take;
            cachedTakeDepth = depth;
            path.rewind();
            for (int i = 0; i < take.x.length; i++) {
                float z = take.z == null ? depth : take.z[i];
                NoutLayerVolume.position(take.x[i], take.y[i], z, point);
                project(point[0], point[1], z, pin);
                if (i == 0) path.moveTo(pin[0], pin[1]);
                else path.lineTo(pin[0], pin[1]);
            }
        }
        if (take != null) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0x9bdcf5ee);
            paint.setStrokeWidth(1.6f * density);
            canvas.drawPath(path, paint);
        }
        if (selectedSite < 0) drawSites(canvas, layout, palette, depth, selectedSite);
        float labelX = 0, labelY = 0;
        int dominant = 0;
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            int index = 3 * head;
            float z = heads[index + 2];
            NoutLayerVolume.position(heads[index], heads[index + 1], z, point);
            project(point[0], point[1], z, pin);
            if (head != activeHead) {
                if (Math.abs(heads[index] - heads[activeHead * 3]) < .001f
                        && Math.abs(heads[index + 1] - heads[activeHead * 3 + 1]) < .001f
                        && Math.abs(z - heads[activeHead * 3 + 2]) < .001f) {
                    pin[0] += (head - activeHead) * 13 * density;
                    pin[1] += 13 * density;
                }
            } else {
                NoutLayerVolume.gainsAt(layout, point[0], point[1], z, gains);
                for (int site = 1; site < gains.length; site++) if (gains[site] > gains[dominant]) dominant = site;
                labelX = pin[0];
                labelY = pin[1] - 22 * density;
            }
            float half = (head == activeHead ? 7 : 5.6f) * density;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(head == activeHead ? recording ? NoutActivity.RECORD : NoutActivity.INK : 0xff9eafb8);
            canvas.drawRect(pin[0] - half, pin[1] - half, pin[0] + half, pin[1] + half, paint);
            drawLabel(canvas, NoutDeck.HEAD_LABELS[head], pin[0], pin[1], 9.5f, 0xff152124);
        }
        if (selectedSite >= 0) drawSites(canvas, layout, palette, depth, selectedSite);
        else if (labels[dominant] != null) {
            paint.setShadowLayer(2 * density, 0, density, 0xff182327);
            drawLabel(canvas, labels[dominant], labelX, labelY, 11f, NoutActivity.INK);
            paint.clearShadowLayer();
        }
    }

    private void drawSites(Canvas canvas, NoutLayerVolume.Layout layout, int palette, float depth, int selectedSite) {
        for (int site = 0; site < gains.length; site++) {
            float z = layout.z(site);
            sitePosition(layout, site, pin);
            if (!tilted) {
                paint.setColor(0x9da4bdbd);
                paint.setStrokeWidth(density);
                canvas.drawLine(pin[0], pin[1], pin[0], pin[1] + siteOffset(z), paint);
            }
            float r = 5.6f * density;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff182327);
            canvas.drawCircle(pin[0], pin[1], r + density, paint);
            paint.setColor(color(palette, site));
            if (tilted && Math.abs(z - depth) > .19f && selectedSite != site) paint.setAlpha(185);
            canvas.drawCircle(pin[0], pin[1], r, paint);
            if (selectedSite == site) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(NoutActivity.INK);
                canvas.drawCircle(pin[0], pin[1], r + 3 * density, paint);
            }
            drawLabel(canvas, NoutActivity.slotName(site), pin[0], pin[1], 8.5f, 0xff152124);
        }
    }

    private void drawLabel(Canvas canvas, String label, float x, float y, float sizeDp, int color) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize(sizeDp * density);
        float margin = paint.measureText(label) * .5f + 3 * density;
        canvas.drawText(label, Math.max(margin, Math.min(size - margin, x)), y - (paint.ascent() + paint.descent()) * .5f, paint);
    }
}
