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

/** The Thor field's color, seams, and touch geometry use the same sites as the mixer. */
final class NoutLayerFieldDrawing {
    private static final int TEXTURE = 128;
    static final String[] PALETTE_NAMES = {"Mineral", "Night Ink", "Tinted Paper"};
    private static final int[][] COLORS = {
            {0xff37786e, 0xff9c6445, 0xff665282, 0xff6e803f},
            {0xff235572, 0xff72536e, 0xff49417b, 0xff32716e},
            {0xffacd2c5, 0xffe3b496, 0xffc9b9dd, 0xffced6ab}
    };
    private static final int[][] MARKERS = {
            {0xff8bd6c5, 0xffefb28a, 0xffc9aeea, 0xffc4d782},
            {0xff78cef4, 0xffeeabc9, 0xffb6a6ff, 0xff83ddd2},
            {0xff366f65, 0xff9b5c3f, 0xff745690, 0xff637638}
    };

    static int markerColor(int palette, int site) { return MARKERS[palette][site]; }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Path outline = new Path(), seams = new Path();
    private final float[] point = new float[2], gains = new float[NoutLayerPatch.COUNT];
    private final Matrix shaderMatrix = new Matrix();
    private final float density;
    private final int[] pixels = new int[TEXTURE * TEXTURE];
    private final Bitmap texture = Bitmap.createBitmap(TEXTURE, TEXTURE, Bitmap.Config.ARGB_8888);
    private final BitmapShader gradient = new BitmapShader(texture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
    private NoutLayerField.Layout field = NoutLayerField.DEFAULT;
    private int palette;
    private boolean dirty = true;
    private float size;

    NoutLayerFieldDrawing(float density) {
        this.density = density;
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    void layout(int size) {
        this.size = size;
        outline.rewind();
        if (size <= 0) return;
        for (int index = 0; index < NoutLayerField.OUTLINE_POINTS; index++) {
            NoutLayerField.outlinePoint(index, point);
            if (index == 0) outline.moveTo(point[0] * size, point[1] * size);
            else outline.lineTo(point[0] * size, point[1] * size);
        }
        outline.close();
        dirty = true;
        shaderMatrix.setScale(size / (float) TEXTURE, size / (float) TEXTURE);
        gradient.setLocalMatrix(shaderMatrix);
    }

    private void updateTexture() {
        dirty = false;
        seams.rewind();
        for (int first = 0; first < NoutLayerPatch.COUNT; first++) {
            for (int second = first + 1; second < NoutLayerPatch.COUNT; second++) addSeam(first, second);
        }
        int[] colors = COLORS[palette];
        for (int y = 0; y < TEXTURE; y++) {
            for (int x = 0; x < TEXTURE; x++) {
                float horizontal = (x + .5f) / TEXTURE, vertical = (y + .5f) / TEXTURE;
                field.gainsAt(horizontal, vertical, gains);
                float red = 0, green = 0, blue = 0;
                for (int region = 0; region < colors.length; region++) {
                    float power = gains[region] * gains[region];
                    int r = Color.red(colors[region]), g = Color.green(colors[region]), b = Color.blue(colors[region]);
                    red += power * r * r;
                    green += power * g * g;
                    blue += power * b * b;
                }
                float radius = NoutLayerField.radialPosition(horizontal, vertical);
                float shade = palette == 2 ? 1 - .07f * radius * radius
                        : 1 - (palette == 1 ? .30f : .19f) * radius * radius;
                pixels[y * TEXTURE + x] = Color.rgb(Math.round(shade * (float) Math.sqrt(red)),
                        Math.round(shade * (float) Math.sqrt(green)), Math.round(shade * (float) Math.sqrt(blue)));
            }
        }
        texture.setPixels(pixels, 0, TEXTURE, 0, 0, TEXTURE, TEXTURE);
    }

    /** Clip the weighted bisector to the part where this pair outranks every other site. */
    private void addSeam(int first, int second) {
        float x = field.x(first), y = field.y(first);
        float otherX = field.x(second), otherY = field.y(second);
        float nx = otherX - x, ny = otherY - y;
        float spacing = (float) Math.sqrt(nx * nx + ny * ny);
        float split = .5f + (field.bias(first) - field.bias(second)) / (2 * spacing * spacing);
        float midX = x + nx * split, midY = y + ny * split;
        float dx = -ny / spacing, dy = nx / spacing;
        float start = -2, end = 2;
        float firstTerm = x * x + y * y - field.bias(first);
        for (int site = 0; site < NoutLayerPatch.COUNT; site++) {
            if (site == first || site == second) continue;
            float ax = field.x(site), ay = field.y(site);
            float normalX = ax - x, normalY = ay - y;
            float limit = (ax * ax + ay * ay - field.bias(site) - firstTerm) * .5f;
            float offset = limit - normalX * midX - normalY * midY;
            float projection = normalX * dx + normalY * dy;
            if (Math.abs(projection) < .000001f) {
                if (offset < 0) return;
            } else if (projection > 0) {
                end = Math.min(end, offset / projection);
            } else {
                start = Math.max(start, offset / projection);
            }
        }
        if (end <= start) return;
        seams.moveTo((midX + start * dx) * size, (midY + start * dy) * size);
        seams.lineTo((midX + end * dx) * size, (midY + end * dy) * size);
    }

    boolean touch(float x, float y, float[] out) {
        return size > 0 && NoutLayerField.fromSurface(x / size, y / size, out);
    }

    void position(float x, float y, float[] out) {
        NoutLayerField.toSurface(x, y, out);
        out[0] *= size;
        out[1] *= size;
    }

    void draw(Canvas canvas, NoutLayerField.Layout layout, int colors, String[] labels, float x, float y,
              Path trace, boolean recording, int selected, int activeHead, float[] headPositions) {
        if (size <= 0) return;
        if (field != layout || palette != colors) {
            field = layout;
            palette = colors;
            dirty = true;
        }
        if (dirty) updateTexture();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setShader(gradient);
        canvas.drawPath(outline, paint);
        paint.setShader(null);
        int clip = canvas.save();
        canvas.clipPath(outline);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1, .7f * density));
        paint.setColor(palette == 2 ? 0x524a5152 : 0x607e9499);
        canvas.drawPath(seams, paint);
        if (trace != null) {
            paint.setColor(0x9a192328);
            paint.setStrokeWidth(2.7f * density);
            canvas.drawPath(trace, paint);
            paint.setColor(0x9bdcf5ee);
            paint.setStrokeWidth(1.3f * density);
            canvas.drawPath(trace, paint);
        }

        for (int head = 0; head < NoutEngine.COUNT; head++) {
            if (head == activeHead) continue;
            NoutLayerField.toSurface(headPositions[2 * head], headPositions[2 * head + 1], point);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xe0162023);
            canvas.drawCircle(point[0] * size, point[1] * size, 5 * density, paint);
            paint.setColor(NoutDeck.COLORS[head]);
            canvas.drawCircle(point[0] * size, point[1] * size, 3.4f * density, paint);
        }
        NoutLayerField.toSurface(x, y, point);
        field.gainsAt(point[0], point[1], gains);
        float cursorX = point[0] * size, cursorY = point[1] * size;
        if (selected >= 0) drawCursor(canvas, cursorX, cursorY, recording, activeHead);
        for (int site = 0; site < labels.length; site++) {
            if (site != selected) drawSite(canvas, site, labels[site], false);
        }
        if (selected >= 0) drawSite(canvas, selected, labels[selected], true);
        else drawCursor(canvas, cursorX, cursorY, recording, activeHead);
        canvas.restoreToCount(clip);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(0xff818f90);
        paint.setStrokeWidth(1.05f * density);
        canvas.drawPath(outline, paint);
    }

    private void drawSite(Canvas canvas, int site, String label, boolean selected) {
        if (label == null) return;
        float x = field.x(site) * size, y = field.y(site) * size;
        float level = gains[site] * gains[site];
        float dot = (selected ? 5.25f : 3.4f + level * 1.15f) * density;
        if (selected) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.5f * density);
            paint.setColor(palette == 2 ? 0xff243337 : 0xffdff9ef);
            canvas.drawCircle(x, y, 9 * density, paint);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xc51a2427);
        canvas.drawCircle(x, y, dot + 1.1f * density, paint);
        paint.setColor(markerColor(palette, site));
        canvas.drawCircle(x, y, dot, paint);
        paint.setTextSize(Math.min(size * .054f, 15 * density));
        paint.setTextAlign(Paint.Align.CENTER);
        boolean pale = palette == 2;
        paint.setColor(pale ? 0xff192326 : 0xffeef2f2);
        paint.setShadowLayer(1.25f * density, 0, .5f * density, pale ? 0x80ffffff : 0xf01b2428);
        if (field.y(site) > .64f && NoutLayerField.radialPosition(field.x(site), field.y(site)) > .65f) {
            y -= dot + (selected ? 9 : 5) * density;
        } else {
            y += dot + (selected ? 16 : 12) * density;
        }
        float half = paint.measureText(label) * .5f + 6 * density;
        canvas.drawText(label, Math.max(half, Math.min(size - half, x)), y, paint);
        paint.clearShadowLayer();
    }

    private void drawCursor(Canvas canvas, float x, float y, boolean recording, int head) {
        float ring = 8.2f * density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xe0162023);
        canvas.drawCircle(x, y, ring + .8f * density, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.35f * density);
        paint.setColor(recording ? NoutActivity.RECORD : NoutActivity.INK);
        canvas.drawCircle(x, y, ring, paint);
        paint.setStyle(Paint.Style.FILL);
        if (!recording) paint.setColor(NoutDeck.COLORS[head]);
        canvas.drawCircle(x, y, 2.15f * density, paint);
    }
}
