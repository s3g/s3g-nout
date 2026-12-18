package com.s3g.midixy;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;

/** All contours and hit tests use the same screen-local coordinates as the audio gate. */
final class SlabScreenOverlay {
    private final Path apertures = new Path(), cells = new Path(), selection = new Path();
    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path veil = new Path(), grid = new Path(), focused = new Path();
    private final Paint haze = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int west = 1, east, south, north;
    private int size = -1, picked = -1;
    private SlabSieveLayout map;

    SlabScreenOverlay() {
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeJoin(Paint.Join.ROUND);
        haze.setColor(0x66989898);
    }

    private static void polygon(Path path, SlabSieveLayout.Mesh mesh, int cell, float scale) {
        float[] vx = mesh.px[cell], vy = mesh.py[cell];
        float x = mesh.x[cell], y = mesh.y[cell];
        path.moveTo(x + scale * (vx[0] - x), y + scale * (vy[0] - y));
        for (int i = 1; i < vx.length; i++)
            path.lineTo(x + scale * (vx[i] - x), y + scale * (vy[i] - y));
        path.close();
    }

    private void update(SlabScreen screen, int selected) {
        SlabSieveLayout next = screen.layout();
        if (map != next || size != screen.opening) {
            if (map == null || map.mesh != next.mesh) {
                cells.rewind();
                for (int i = 0; i < next.mesh.count; i++) polygon(cells, next.mesh, i, 1);
                picked = -1;
                selection.rewind();
            }
            west = Integer.MAX_VALUE;
            map = next;
            size = screen.opening;
            float radius = screen.radius();
            apertures.rewind();
            for (int i = 0; i < map.mesh.count; i++) {
                if (map.open(i)) polygon(apertures, map.mesh, i, map.scale(i, radius));
            }
        }
        if (picked != selected) {
            west = Integer.MAX_VALUE;
            picked = selected;
            selection.rewind();
            if (picked >= 0 && picked < map.mesh.count) polygon(selection, map.mesh, picked, 1);
        }
    }

    private void tile(float minX, float maxX, float minY, float maxY) {
        SlabSieveLayout.Mesh mesh = map.mesh;
        float w = 2 * mesh.halfW, h = 2 * mesh.halfH;
        int left = (int)Math.floor((minX + mesh.halfW - mesh.pitch) / w);
        int right = (int)Math.floor((maxX + mesh.halfW + mesh.pitch) / w);
        int bottom = (int)Math.floor((minY + mesh.halfH - mesh.pitch) / h);
        int top = (int)Math.floor((maxY + mesh.halfH + mesh.pitch) / h);
        if (left == west && right == east && bottom == south && top == north) return;
        west = left;
        east = right;
        south = bottom;
        north = top;
        veil.rewind();
        veil.setFillType(Path.FillType.INVERSE_WINDING);
        grid.rewind();
        focused.rewind();
        for (int row = bottom; row <= top; row++) {
            for (int col = left; col <= right; col++) {
                veil.addPath(apertures, col * w, row * h);
                if (picked >= 0) {
                    grid.addPath(cells, col * w, row * h);
                    focused.addPath(selection, col * w, row * h);
                }
            }
        }
    }

    void draw(Canvas canvas, SlabScreen screen, int width, int height, float density,
              boolean editing, int selected) {
        if ((!screen.enabled && !editing) || width <= 0 || height <= 0) return;
        update(screen, selected);
        float aspect = (float)width / height;
        float x = screen.localX(.5f, .5f, aspect), y = screen.localY(.5f, .5f, aspect);
        float dx = Math.abs(screen.localX(1, .5f, aspect) - x) + Math.abs(screen.localX(.5f, 1, aspect) - x);
        float dy = Math.abs(screen.localY(1, .5f, aspect) - y) + Math.abs(screen.localY(.5f, 1, aspect) - y);
        tile(x - dx, x + dx, y - dy, y + dy);
        canvas.save();
        canvas.translate(screen.centerX * width, (1 - screen.centerY) * height);
        canvas.scale(height, -height);
        canvas.rotate(screen.angle);
        drawMask(canvas, density / height, screen.enabled);
        canvas.restore();
    }

    static float editorScale(SlabSieveLayout.Mesh mesh, int width, int height) {
        return Math.min(width / (2 * mesh.halfW), height / (2 * mesh.halfH));
    }

    void editor(Canvas canvas, SlabScreen screen, int width, int height, float density, int selected) {
        if (width <= 0 || height <= 0) return;
        update(screen, selected);
        SlabSieveLayout.Mesh mesh = map.mesh;
        float scale = editorScale(mesh, width, height);
        tile(-mesh.halfW, mesh.halfW, -mesh.halfH, mesh.halfH);
        canvas.save();
        canvas.translate(width * .5f, height * .5f);
        canvas.scale(scale, -scale);
        canvas.clipRect(-mesh.halfW, -mesh.halfH, mesh.halfW, mesh.halfH);
        canvas.drawColor(0xff101010);
        drawMask(canvas, density / scale, true);
        canvas.restore();
    }

    private void drawMask(Canvas canvas, float unit, boolean enabled) {
        haze.setAlpha(enabled ? 102 : 42);
        canvas.drawPath(veil, haze);
        if (picked < 0) return;
        outline.setColor(0xff797979);
        outline.setStrokeWidth(.72f * unit);
        canvas.drawPath(grid, outline);
        outline.setColor(0xffeeeeee);
        outline.setStrokeWidth(1.6f * unit);
        canvas.drawPath(focused, outline);
    }
}
