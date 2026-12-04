package com.s3g.nout;

/** Geometry and gain law shared by the Thor effect field and the Layers mixer. */
final class NoutLayerField {
    static final int OUTLINE_POINTS = 96;
    static final int COUNT = 4, INFLUENCE_LIMIT = 100;
    static final Layout DEFAULT = new Layout(
            new float[] {.326f, .686f, .310f, .771f},
            new float[] {.355f, .212f, .755f, .593f}, new int[COUNT]);
    private static final float BLEND_BAND = .127f;

    static final class Layout {
        private final float[] xs, ys, bias = new float[COUNT];
        private final int[] influence;

        private Layout(float[] xs, float[] ys, int[] influence) {
            this.xs = xs;
            this.ys = ys;
            this.influence = influence;
            for (int site = 0; site < COUNT; site++) {
                float nearest = Float.POSITIVE_INFINITY;
                for (int other = 0; other < COUNT; other++) {
                    if (site != other) nearest = Math.min(nearest, distanceSquared(
                            xs[site] - xs[other], ys[site] - ys[other]));
                }
                // Both sites keep a region of their own, even with opposite influence settings.
                bias[site] = nearest * .44f * influence[site] / INFLUENCE_LIMIT;
            }
        }

        float x(int site) { return xs[site]; }
        float y(int site) { return ys[site]; }
        float bias(int site) { return bias[site]; }
        int influence(int site) { return influence[site]; }

        Layout moved(int site, float x, float y) {
            float[] clamped = new float[2];
            if (!constrainPoint(x, y, clamped) || (clamped[0] == xs[site] && clamped[1] == ys[site])) return this;
            for (int other = 0; other < COUNT; other++) {
                if (site != other && tooClose(clamped[0], clamped[1], xs[other], ys[other])) return this;
            }
            float[] nextX = xs.clone(), nextY = ys.clone();
            nextX[site] = clamped[0];
            nextY[site] = clamped[1];
            return new Layout(nextX, nextY, influence);
        }

        Layout weighted(int site, int value) {
            value = clampInfluence(value);
            if (value == influence[site]) return this;
            int[] next = influence.clone();
            next[site] = value;
            return new Layout(xs, ys, next);
        }

        void gainsAt(float x, float y, float[] gain) {
            NoutLayerField.gainsAt(x, y, xs, ys, bias, gain);
        }
    }

    static Layout restore(float[] xs, float[] ys, int[] influence) {
        float[] x = new float[COUNT], y = new float[COUNT], point = new float[2];
        int[] values = new int[COUNT];
        for (int site = 0; site < COUNT; site++) {
            if (!constrainPoint(xs[site], ys[site], point)) return DEFAULT;
            x[site] = point[0];
            y[site] = point[1];
            values[site] = clampInfluence(influence[site]);
            for (int other = 0; other < site; other++) {
                if (tooClose(x[site], y[site], x[other], y[other])) return DEFAULT;
            }
        }
        return new Layout(x, y, values);
    }

    private static int clampInfluence(int value) {
        return Math.max(-INFLUENCE_LIMIT, Math.min(INFLUENCE_LIMIT, value));
    }

    private static float distanceSquared(float x, float y) { return x * x + y * y; }

    private static boolean tooClose(float x, float y, float otherX, float otherY) {
        return distanceSquared(x - otherX, y - otherY) < .135f * .135f;
    }

    private static boolean constrainPoint(float x, float y, float[] point) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) return false;
        float dx = x - .5f, dy = y - .5f;
        float distance = (float) Math.hypot(dx, dy);
        float max = distance == 0 ? 0 : .88f * perimeter(dx / distance, dy / distance);
        float scale = distance > max ? max / distance : 1;
        point[0] = scale == 1 ? x : .5f + dx * scale;
        point[1] = scale == 1 ? y : .5f + dy * scale;
        return true;
    }

    private static float perimeter(float x, float y) {
        float twofold = x * x - y * y;
        float threefold = y * (3 * x * x - y * y);
        return .455f + .012f * twofold - .018f * threefold + .006f * x + .009f * y;
    }

    static void outlinePoint(int index, float[] point) {
        double angle = 2 * Math.PI * index / OUTLINE_POINTS;
        float x = (float) Math.cos(angle), y = (float) Math.sin(angle);
        float radius = perimeter(x, y);
        point[0] = .5f + radius * x;
        point[1] = .5f + radius * y;
    }

    static float radialPosition(float x, float y) {
        float dx = x - .5f, dy = y - .5f;
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        return distance == 0 ? 0 : Math.min(1, distance / perimeter(dx / distance, dy / distance));
    }

    // Project positions and recorded gestures still use their existing 0–1 coordinates.
    static void toSurface(float x, float y, float[] point) {
        float dx = 2 * x - 1, dy = 2 * y - 1;
        float extent = Math.max(Math.abs(dx), Math.abs(dy));
        if (extent == 0) {
            point[0] = point[1] = .5f;
            return;
        }
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        dx /= distance;
        dy /= distance;
        float radius = extent * perimeter(dx, dy);
        point[0] = .5f + radius * dx;
        point[1] = .5f + radius * dy;
    }

    /** Dragging outside the field projects the gesture to its outer edge. */
    static boolean fromSurface(float x, float y, float[] point) {
        float dx = x - .5f, dy = y - .5f;
        float extent = Math.max(Math.abs(dx), Math.abs(dy));
        if (extent == 0) {
            point[0] = point[1] = .5f;
            return true;
        }
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        float radial = distance / perimeter(dx / distance, dy / distance);
        float scale = Math.min(1, radial) * .5f / extent;
        point[0] = .5f + dx * scale;
        point[1] = .5f + dy * scale;
        return radial <= 1.001f;
    }

    static void gainsAt(float x, float y, float[] gain) {
        DEFAULT.gainsAt(x, y, gain);
    }

    static void gainsAt(float x, float y, float[] xs, float[] ys, float[] bias, float[] gain) {
        float nearest = Float.POSITIVE_INFINITY;
        for (int site = 0; site < COUNT; site++) {
            gain[site] = distanceSquared(x - xs[site], y - ys[site]) - bias[site];
            nearest = Math.min(nearest, gain[site]);
        }
        float power = 0;
        for (int site = 0; site < COUNT; site++) {
            float t = Math.max(0, 1 - (gain[site] - nearest) / BLEND_BAND);
            float weight = t * t * (3 - 2 * t);
            gain[site] = weight;
            power += weight * weight;
        }
        if (power == 1) return;
        float scale = 1 / (float) Math.sqrt(power);
        for (int site = 0; site < COUNT; site++) gain[site] *= scale;
    }

    private NoutLayerField() { }
}
