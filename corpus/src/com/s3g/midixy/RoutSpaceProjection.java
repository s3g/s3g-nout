package com.s3g.midixy;

/** Shared camera for PERC and MIDI banks. Field coordinates are X right, Y up, Z height. */
final class RoutSpaceProjection {
    private static final float TOP = (float) (-Math.PI / 2);
    private static final float TOP_ALIGN = (float) Math.toRadians(-62);
    private static final float BOTTOM_LIMIT = (float) Math.toRadians(82);
    private float yaw = (float) Math.toRadians(-38);
    private float pitch = (float) Math.toRadians(-38);
    private float cosYaw, sinYaw, cosPitch, sinPitch;

    void orbit(float yawDelta, float pitchDelta) {
        yaw += yawDelta;
        float nextPitch = GestureEngine.bounded(pitch + pitchDelta, TOP, BOTTOM_LIMIT);
        if (nextPitch == TOP) {
            yaw = 0;
        } else if (nextPitch < TOP_ALIGN && nextPitch < pitch) {
            float remaining = (nextPitch - TOP) / (Math.min(pitch, TOP_ALIGN) - TOP);
            yaw = (float) Math.atan2(Math.sin(yaw), Math.cos(yaw)) * remaining;
        }
        pitch = nextPitch;
    }

    void prepare() {
        cosYaw = (float) Math.cos(yaw);
        sinYaw = (float) Math.sin(yaw);
        cosPitch = (float) Math.cos(pitch);
        sinPitch = (float) Math.sin(pitch);
    }

    void project(float x, float y, float z, float[] point) {
        x -= .5f;
        y -= .5f;
        z -= .5f;
        float side = cosYaw * x + sinYaw * y;
        float towardCamera = sinYaw * x - cosYaw * y;
        float vertical = cosPitch * z + sinPitch * towardCamera;
        float depth = cosPitch * towardCamera - sinPitch * z;
        float perspective = 3f / (3.2f - depth);
        point[0] = side * perspective;
        point[1] = -vertical * perspective;
        point[2] = depth;
    }
}
