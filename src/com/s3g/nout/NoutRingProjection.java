package com.s3g.nout;

/** Perspective mapping for the tilted deck. Coordinates are centered and measured in deck widths. */
final class NoutRingProjection {
    static final float SIN = .76604444f, COS = .64278761f, DISTANCE = 1.8f;

    private NoutRingProjection() { }

    static float depth(float y, float height) {
        return 1 - (y * SIN - height * COS) / DISTANCE;
    }

    static float screenX(float x, float y, float height) {
        return x / depth(y, height);
    }

    static float screenY(float y, float height) {
        return (y * COS - height * SIN) / depth(y, height);
    }

    static float planeY(float screenY) {
        return planeY(screenY, 0);
    }

    static float planeY(float screenY, float height) {
        return (screenY * (1 + height * COS / DISTANCE) + height * SIN)
                / (COS + screenY * SIN / DISTANCE);
    }

    static float planeX(float screenX, float planeY) {
        return planeX(screenX, planeY, 0);
    }

    static float planeX(float screenX, float planeY, float height) {
        return screenX * depth(planeY, height);
    }
}
