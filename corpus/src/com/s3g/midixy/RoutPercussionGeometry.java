package com.s3g.midixy;

/** Shared Field and Space Voronoi geometry in normalized XY coordinates. */
final class RoutPercussionGeometry {
    static final int CIRCLE_STEPS = 32;
    final float[][] x = new float[RoutPercussion.PADS][12], y = new float[RoutPercussion.PADS][12];
    final int[] count = new int[RoutPercussion.PADS];
    private final float[] lastX = new float[RoutPercussion.PADS], lastY = new float[RoutPercussion.PADS];
    private final float[] clipX = new float[12], clipY = new float[12];
    private float aspect;
    int revision;

    void update(RoutPercussion kit) {
        if (aspect == kit.aspect && java.util.Arrays.equals(lastX, kit.x) && java.util.Arrays.equals(lastY, kit.y)) return;
        aspect = kit.aspect;
        System.arraycopy(kit.x, 0, lastX, 0, lastX.length);
        System.arraycopy(kit.y, 0, lastY, 0, lastY.length);
        revision++;
        for (int pad = 0; pad < count.length; pad++) {
            float[] px = x[pad], py = y[pad];
            px[0] = px[3] = 0;
            px[1] = px[2] = 1;
            py[0] = py[1] = 0;
            py[2] = py[3] = 1;
            int length = 4;
            for (int other = 0; other < count.length && length > 0; other++) {
                if (other == pad) continue;
                float ux = (lastX[other] - lastX[pad]) * aspect * aspect;
                float uy = lastY[other] - lastY[pad];
                if (ux == 0 && uy == 0) {
                    if (pad > other) length = 0;
                    continue;
                }
                float cx = (lastX[other] + lastX[pad]) * .5f;
                float cy = (lastY[other] + lastY[pad]) * .5f;
                length = RoutVoronoi.clip(px, py, length, ux, uy, cx, cy, 0, clipX, clipY);
            }
            count[pad] = length;
        }
    }

    /** Clip a ray from a strike center to the cell boundary, including the outer field. */
    float strikeFraction(int pad, float dx, float dy) {
        float cx = lastX[pad], cy = lastY[pad], fraction = 1;
        if (dx > 0) fraction = Math.min(fraction, (1 - cx) / dx);
        if (dx < 0) fraction = Math.min(fraction, -cx / dx);
        if (dy > 0) fraction = Math.min(fraction, (1 - cy) / dy);
        if (dy < 0) fraction = Math.min(fraction, -cy / dy);
        for (int other = 0; other < count.length; other++) {
            if (other == pad) continue;
            float ux = (lastX[other] - cx) * aspect, uy = lastY[other] - cy;
            float dot = ux * dx * aspect + uy * dy;
            if (dot > 0) fraction = Math.min(fraction, (ux * ux + uy * uy) / (2 * dot));
        }
        return fraction;
    }
}
