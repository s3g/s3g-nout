package com.s3g.midixy;

/** Clips a convex cell against one Voronoi bisector. */
final class RoutVoronoi {
    private RoutVoronoi() {}

    static int clip(float[] px, float[] py, int length, float ux, float uy, float cx, float cy,
                    float offset, float[] clipX, float[] clipY) {
        int output = 0, previous = length - 1;
        float a = (px[previous] - cx) * ux + (py[previous] - cy) * uy - offset;
        for (int i = 0; i < length; i++) {
            float b = (px[i] - cx) * ux + (py[i] - cy) * uy - offset;
            if ((a > 0) != (b > 0)) {
                float fraction = a / (a - b);
                clipX[output] = px[previous] + fraction * (px[i] - px[previous]);
                clipY[output++] = py[previous] + fraction * (py[i] - py[previous]);
            }
            if (b <= 0) {
                clipX[output] = px[i];
                clipY[output++] = py[i];
            }
            previous = i;
            a = b;
        }
        System.arraycopy(clipX, 0, px, 0, output);
        System.arraycopy(clipY, 0, py, 0, output);
        return output;
    }
}
