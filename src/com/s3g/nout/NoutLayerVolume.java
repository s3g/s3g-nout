package com.s3g.nout;

/** Weighted 3D Voronoi sites and the equal-power blend around their boundaries. */
final class NoutLayerVolume {
    static final int COUNT = 9;
    static final float CENTER = .5f;
    static final Layout DEFAULT = defaults();
    private static final float RADIUS = .455f, BLEND = .117f;

    static final class Layout {
        private final float[][] axes;
        private final int[] influence;
        private final float[] bias = new float[COUNT];

        Layout(float[][] axes, int[] influence) {
            this.axes = axes;
            this.influence = influence;
            for (int i = 0; i < COUNT; i++) {
                float nearest = Float.POSITIVE_INFINITY;
                for (int j = 0; j < COUNT; j++) {
                    if (i != j) nearest = Math.min(nearest, distance(x(i) - x(j), y(i) - y(j), z(i) - z(j)));
                }
                bias[i] = nearest * .44f * influence[i] / NoutLayerField.INFLUENCE_LIMIT;
            }
        }

        float x(int i) { return axes[0][i]; }
        float y(int i) { return axes[1][i]; }
        float z(int i) { return axes[2][i]; }
        float bias(int i) { return bias[i]; }
        int influence(int i) { return influence[i]; }

        Layout moved(int site, float x, float y, float z) {
            z = unit(z);
            float[] point = new float[2];
            constrain(x, y, z, point);
            x = point[0];
            y = point[1];
            if (Math.abs(x - x(site)) < .00001f && Math.abs(y - y(site)) < .00001f && z == z(site)) return this;
            for (int i = 0; i < COUNT; i++) {
                if (i != site && distance(x - x(i), y - y(i), z - z(i)) < .10f * .10f) return this;
            }
            float[][] next = {axes[0].clone(), axes[1].clone(), axes[2].clone()};
            next[0][site] = x;
            next[1][site] = y;
            next[2][site] = z;
            return new Layout(next, influence);
        }

        Layout weighted(int site, int value) {
            value = Math.max(-NoutLayerField.INFLUENCE_LIMIT, Math.min(NoutLayerField.INFLUENCE_LIMIT, value));
            if (value == influence[site]) return this;
            int[] next = influence.clone();
            next[site] = value;
            return new Layout(axes, next);
        }
    }

    static Layout restore(float[][] axes, int[] influence) {
        float[] point = new float[2];
        for (int site = 0; site < COUNT; site++) {
            float z = axes[2][site] = unit(axes[2][site]);
            constrain(axes[0][site], axes[1][site], z, point);
            axes[0][site] = point[0];
            axes[1][site] = point[1];
            influence[site] = Math.max(-NoutLayerField.INFLUENCE_LIMIT, Math.min(NoutLayerField.INFLUENCE_LIMIT, influence[site]));
            for (int other = 0; other < site; other++) {
                if (distance(point[0] - axes[0][other], point[1] - axes[1][other], z - axes[2][other]) < .01f) {
                    return DEFAULT;
                }
            }
        }
        return new Layout(axes, influence);
    }

    private static void constrain(float x, float y, float z, float[] point) {
        float extent = section(z) * .90f;
        float dx = unit(x) - .5f, dy = unit(y) - .5f;
        float radial = roundedRadius(dx, dy);
        float clamped = radial > RADIUS * extent ? RADIUS * extent / radial : 1;
        point[0] = .5f + dx * clamped;
        point[1] = .5f + dy * clamped;
    }

    private static Layout defaults() {
        float[][] axes = new float[3][COUNT];
        axes[0][0] = axes[1][0] = axes[2][0] = CENTER;
        for (int i = 1; i < COUNT; i++) {
            int corner = i - 1;
            axes[0][i] = (corner & 1) == 0 ? .26f : .74f;
            axes[1][i] = (corner & 2) == 0 ? .26f : .74f;
            axes[2][i] = (corner & 4) == 0 ? .74f : .26f;
        }
        return new Layout(axes, new int[COUNT]);
    }

    static float unit(float value) {
        return Float.isFinite(value) ? Math.max(0, Math.min(1, value)) : .5f;
    }

    static float section(float z) {
        float altitude = 2 * z - 1, squared = altitude * altitude;
        return (float) Math.sqrt(Math.sqrt(1 - .92f * squared * squared));
    }

    static float depthDistance(float a, float b) {
        float delta = a - b;
        return delta * delta;
    }

    private static float distance(float x, float y, float z) {
        return x * x + y * y + depthDistance(z, 0);
    }

    private static float roundedRadius(float x, float y) {
        float xx = x * x, yy = y * y;
        return (float) Math.sqrt(Math.sqrt(xx * xx + yy * yy));
    }

    static void outlinePoint(int index, float z, float[] out) {
        double angle = index * (2 * Math.PI / NoutLayerField.OUTLINE_POINTS);
        float x = (float) Math.cos(angle), y = (float) Math.sin(angle);
        float scale = RADIUS * section(z) / roundedRadius(x, y);
        out[0] = .5f + x * scale;
        out[1] = .5f + y * scale;
    }

    static void position(float x, float y, float z, float[] out) {
        float dx = 2 * x - 1, dy = 2 * y - 1;
        float extent = Math.max(Math.abs(dx), Math.abs(dy));
        float scale = extent == 0 ? 0 : Math.min(extent, section(z)) * RADIUS / roundedRadius(dx, dy);
        out[0] = .5f + dx * scale;
        out[1] = .5f + dy * scale;
    }

    static boolean touch(float x, float y, float z, float[] out) {
        float dx = x - .5f, dy = y - .5f;
        float extent = Math.max(Math.abs(dx), Math.abs(dy));
        float radius = section(z);
        float radial = roundedRadius(dx, dy) / RADIUS;
        float scale = extent == 0 ? 0 : .5f * Math.min(radius, radial) / extent;
        out[0] = .5f + dx * scale;
        out[1] = .5f + dy * scale;
        return radial <= radius + .001f;
    }

    static void gainsAt(Layout layout, float x, float y, float z, float[] gains) {
        float near = Float.POSITIVE_INFINITY;
        for (int i = 0; i < COUNT; i++) {
            gains[i] = distance(layout.x(i) - x, layout.y(i) - y, layout.z(i) - z) - layout.bias(i);
            near = Math.min(near, gains[i]);
        }
        float power = 0;
        for (int i = 0; i < COUNT; i++) {
            float t = Math.max(0, 1 - (gains[i] - near) / BLEND);
            float weight = t * t * (3 - 2 * t);
            gains[i] = weight;
            power += weight * weight;
        }
        if (power > 1) {
            float scale = 1 / (float) Math.sqrt(power);
            for (int i = 0; i < COUNT; i++) gains[i] *= scale;
        }
    }

    private NoutLayerVolume() { }
}
