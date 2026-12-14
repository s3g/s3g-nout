package com.s3g.midixy;

import java.util.ArrayList;
import java.util.List;

/** Seeded construction of editable paths. */
final class GestureGenerator {
    private GestureGenerator() { }

    static int duration(int seed) {
        return 1600 + Math.round(4000 * random(seed, 0, 8));
    }

    static ArrayList<GestureEngine.Sample> anchors(int seed, int lane) {
        ArrayList<GestureEngine.Sample> points = new ArrayList<>();
        int count = 3 + (int) (4 * random(seed, 0, 9));
        float centerX = .22f + lane % 3 * .28f + .06f * signed(seed, 0, 10);
        float centerY = .72f - lane / 3 * .44f + .06f * signed(seed, 0, 11);
        double phase = 2 * Math.PI * random(seed, 0, 12);
        for (int i = 0; i < count; i++) {
            double angle = phase + (2 * Math.PI / count) * (i + .48f * signed(seed, i, 13));
            float radius = .09f + .11f * random(seed, i, 14);
            float x = GestureEngine.clamp(centerX + radius * (float) Math.cos(angle));
            float y = GestureEngine.clamp(centerY + radius * (float) Math.sin(angle));
            points.add(new GestureEngine.Sample(0, x, y, .3f + .55f * random(seed, i, 15), 0, 0));
        }
        return points;
    }

    static ArrayList<GestureEngine.Sample> path(List<GestureEngine.Sample> anchors,
                                               float wander, int seed, int duration) {
        int count = anchors.size();
        ArrayList<GestureEngine.Sample> result = new ArrayList<>();
        GestureEngine.Sample previous = null;
        for (int time = 0; ; time = Math.min(time + 16, duration)) {
            float phase = (float) time / duration * count;
            int index = (int) phase;
            float t = phase - index;
            GestureEngine.Sample a = anchors.get((index + count - 1) % count);
            GestureEngine.Sample b = anchors.get(index % count);
            GestureEngine.Sample c = anchors.get((index + 1) % count);
            GestureEngine.Sample d = anchors.get((index + 2) % count);
            float sway = wander * .35f * 16 * t * t * (1 - t) * (1 - t);
            float x = GestureEngine.clamp(spline(a.x, b.x, c.x, d.x, t)
                    + sway * signed(seed, index, 3));
            float y = GestureEngine.clamp(spline(a.y, b.y, c.y, d.y, t)
                    + sway * signed(seed, index, 4));
            float gain = previous == null ? 0 : 1000f / (time - previous.time);
            float vx = previous == null ? 0 : (x - previous.x) * gain;
            float vy = previous == null ? 0 : (y - previous.y) * gain;
            previous = new GestureEngine.Sample(time, x, y, mix(b.z, c.z, t), vx, vy);
            result.add(previous);
            if (time == duration) return result;
        }
    }

    /** Closes straight edges at the supplied vertices. Two vertices make an out-and-back line. */
    static ArrayList<GestureEngine.Sample> polygon(List<GestureEngine.Sample> vertices, int duration, float aspect) {
        int count = vertices.size();
        double[] distances = new double[count];
        double perimeter = 0;
        for (int i = 0; i < count; i++) {
            GestureEngine.Sample a = vertices.get(i), b = vertices.get((i + 1) % count);
            perimeter += Math.hypot((b.x - a.x) * aspect, b.y - a.y);
            distances[i] = perimeter;
        }

        ArrayList<GestureEngine.Sample> result = new ArrayList<>();
        GestureEngine.Sample first = vertices.get(0);
        result.add(new GestureEngine.Sample(0, first.x, first.y, first.z, 0, 0));
        int start = 0;
        for (int i = 0; i < count; i++) {
            GestureEngine.Sample a = vertices.get(i), b = vertices.get((i + 1) % count);
            double fraction = perimeter == 0 ? (i + 1d) / count : distances[i] / perimeter;
            int end = (int) Math.round(duration * fraction);
            end = Math.max(start + 1, Math.min(end, duration - (count - i - 1)));
            float speed = 1000f / (end - start);
            float vx = (b.x - a.x) * speed, vy = (b.y - a.y) * speed;
            for (int time = Math.min(start + 16, end); ; time = Math.min(time + 16, end)) {
                float t = (float) (time - start) / (end - start);
                result.add(new GestureEngine.Sample(time, mix(a.x, b.x, t), mix(a.y, b.y, t),
                        mix(a.z, b.z, t), vx, vy));
                if (time == end) break;
            }
            start = end;
        }
        return result;
    }

    private static float spline(float a, float b, float c, float d, float t) {
        return b + .5f * t * ((c - a) + t * ((2 * a - 5 * b + 4 * c - d)
                + t * (3 * b - a - 3 * c + d)));
    }

    private static float signed(int seed, long step, int stream) {
        return 2 * random(seed, step, stream) - 1;
    }

    private static float random(int seed, long step, int stream) {
        long hash = step * 0x9e3779b97f4a7c15L + seed * 0xd1b54a32d192ed03L + stream;
        hash = (hash ^ (hash >>> 30)) * 0xbf58476d1ce4e5b9L;
        hash = (hash ^ (hash >>> 27)) * 0x94d049bb133111ebL;
        return ((hash ^ (hash >>> 31)) >>> 40) * 0x1.0p-24f;
    }

    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
}
