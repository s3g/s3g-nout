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
    private final float[] point = new float[2], gains = new float[NoutLayerField.COUNT];
    private final float[] anchor = new float[2];
    private final NoutLayerFieldRelief relief;
    private boolean tilted;
    private final float[] headX = new float[NoutEngine.COUNT], headY = new float[NoutEngine.COUNT];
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
        relief = new NoutLayerFieldRelief(density);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    void layout(int size) {
        this.size = size;
        relief.layout(size);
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
        for (int first = 0; first < NoutLayerField.COUNT; first++) {
            for (int second = first + 1; second < NoutLayerField.COUNT; second++) addSeam(first, second);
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
        for (int site = 0; site < NoutLayerField.COUNT; site++) {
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

    void setTilt(boolean tilted) { this.tilted = tilted; }

    boolean touch(float x, float y, float[] out) {
        if (size <= 0) return false;
        if (!tilted) return NoutLayerField.fromSurface(x / size, y / size, out);
        relief.unproject(x, y, NoutLayerFieldRelief.FACE, out);
        return NoutLayerField.fromSurface(out[0], out[1], out);
    }

    void sitePosition(NoutLayerField.Layout layout, int site, float[] out) {
        if (tilted) relief.project(layout.x(site), layout.y(site), NoutLayerFieldRelief.PIN, out);
        else {
            out[0] = layout.x(site) * size;
            out[1] = layout.y(site) * size;
        }
    }

    void siteDragPosition(float x, float y, float[] out) {
        if (tilted) relief.unproject(x, y, NoutLayerFieldRelief.PIN, out);
        else {
            out[0] = x / size;
            out[1] = y / size;
        }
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
        int face = canvas.save();
        if (tilted) {
            relief.drawBody(canvas);
            relief.projectFace(canvas);
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.WHITE);
        paint.setShader(gradient);
        canvas.drawPath(outline, paint);
        paint.setShader(null);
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

        canvas.restoreToCount(face);
        int labelsClip = canvas.save();
        if (!tilted) canvas.clipPath(outline);
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            if (head == activeHead) {
                NoutLayerField.toSurface(x, y, point);
                field.gainsAt(point[0], point[1], gains);
            } else {
                NoutLayerField.toSurface(headPositions[2 * head], headPositions[2 * head + 1], point);
            }
            if (tilted) {
                relief.project(point[0], point[1], NoutLayerFieldRelief.FACE, anchor);
                headX[head] = anchor[0];
                headY[head] = anchor[1];
            } else {
                headX[head] = point[0] * size;
                headY[head] = point[1] * size;
            }
        }
        if (selected >= 0) drawHeads(canvas, activeHead, recording);
        for (int site = 0; site < NoutLayerField.COUNT; site++) {
            if (site != selected) drawSite(canvas, site, labels[site], false);
        }
        if (selected >= 0) drawSite(canvas, selected, labels[selected], true);
        canvas.restoreToCount(labelsClip);
        if (tilted) relief.drawRim(canvas);
        else {
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xff818f90);
            paint.setStrokeWidth(1.05f * density);
            canvas.drawPath(outline, paint);
        }
        if (selected < 0) drawHeads(canvas, activeHead, recording);
    }

    private void drawSite(Canvas canvas, int site, String label, boolean selected) {
        if (label == null) return;
        sitePosition(field, site, point);
        float x = point[0], y = point[1];
        if (tilted) {
            relief.project(field.x(site), field.y(site), NoutLayerFieldRelief.FACE, anchor);
            drawStem(canvas, x, y, anchor[0], anchor[1]);
        }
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
        paint.setColor(pale && !tilted ? 0xff192326 : 0xffeef2f2);
        paint.setShadowLayer(1.25f * density, 0, .5f * density, pale && !tilted ? 0x80ffffff : 0xf01b2428);
        if (tilted || field.y(site) > .64f && NoutLayerField.radialPosition(field.x(site), field.y(site)) > .65f) {
            y -= dot + (selected ? 9 : 5) * density;
        } else {
            y += dot + (selected ? 16 : 12) * density;
        }
        float half = paint.measureText(label) * .5f + 6 * density;
        canvas.drawText(label, Math.max(half, Math.min(size - half, x)), y, paint);
        paint.clearShadowLayer();
    }

    private void drawStem(Canvas canvas, float topX, float topY, float baseX, float baseY) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0x94162126);
        canvas.drawOval(baseX - 3.5f * density, baseY - 1.5f * density,
                baseX + 3.5f * density, baseY + 1.5f * density, paint);
        paint.setStrokeWidth(1.35f * density);
        paint.setColor(0xd5bacac8);
        canvas.drawLine(topX, topY, baseX, baseY, paint);
    }

    private void drawHeads(Canvas canvas, int active, boolean recording) {
        float margin = 10 * density;
        float spacing = 16 * density;
        float activeX = fit(headX[active], margin), activeY = fit(headY[active], margin);
        int placed = 0;
        for (int head = 0; head < headX.length; head++) {
            if ((placed & (1 << head)) != 0) continue;
            float x = headX[head], y = headY[head];
            int group = 1 << head;
            for (int other = head + 1; other < headX.length; other++) {
                if ((placed & (1 << other)) == 0 && Math.abs(x - headX[other]) < 1
                        && Math.abs(y - headY[other]) < 1) group |= 1 << other;
            }
            placed |= group;
            int count = Integer.bitCount(group);
            if (count == 1) {
                if (head != active) drawHead(canvas, head, fit(x, margin), fit(y, margin), false, false);
                continue;
            }

            // One leader keeps the true mix position visible when several heads share it.
            float span = (count - 1) * spacing;
            float first = Math.max(margin, Math.min(size - margin - span, x - span / 2));
            float row = fit(y + (y > size / 2 ? -1 : 1) * 16 * density, margin);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.2f * density);
            paint.setColor(NoutActivity.INK);
            canvas.drawLine(x, y, Math.max(first, Math.min(first + span, x)), row, paint);
            for (int other = head; other < headX.length; other++) {
                if ((group & (1 << other)) == 0) continue;
                if (other == active) {
                    activeX = first;
                    activeY = row;
                } else drawHead(canvas, other, first, row, false, false);
                first += spacing;
            }
        }
        drawHead(canvas, active, activeX, activeY, true, recording);
    }

    private float fit(float value, float margin) {
        return Math.max(margin, Math.min(size - margin, value));
    }

    private void drawHead(Canvas canvas, int head, float x, float y, boolean active, boolean recording) {
        float half = (active ? 8 : 6.6f) * density;
        float edge = half + 1.1f * density;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xff172125);
        canvas.drawRect(x - edge, y - edge, x + edge, y + edge, paint);
        paint.setColor(active ? (recording ? NoutActivity.RECORD : NoutActivity.INK) : 0xff9eafb8);
        canvas.drawRect(x - half, y - half, x + half, y + half, paint);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTextSize((active ? 11 : 9.5f) * density);
        paint.setColor(0xff0e191c);
        canvas.drawText(NoutDeck.HEAD_LABELS[head], x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }
}
