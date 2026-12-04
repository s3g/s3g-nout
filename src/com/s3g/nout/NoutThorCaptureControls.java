package com.s3g.nout;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.KeyEvent;

/** Draws the two control areas of the Thor into a small texture for the recorder. */
final class NoutThorCaptureControls {
    private static final int A = 0, B = 1, X = 2, Y = 3, L1 = 4, L2 = 5, R1 = 6, R2 = 7,
            SELECT = 8, START = 9, L3 = 10, R3 = 11, UP = 12, DOWN = 13, LEFT = 14, RIGHT = 15, CENTER = 16;
    private static final long MIN_PRESS_MS = 180;
    private static final int BODY = 0xff202a30, WELL = 0xff11191d, KEY = 0xff2d3b43, EDGE = 0xff52646c,
            TEXT = 0xffe1eded, LABEL = 0xffb5c5c7, ACTIVE = 0xffb1f4da;

    // Controller events run on the UI thread. The encoder reads a snapshot once per video frame.
    static final class State {
        private final long[] visibleUntil = new long[CENTER + 1];
        private float lx, ly, rx, ry;
        private int keys, hat;

        void key(KeyEvent event) {
            int button = buttonIndex(event.getKeyCode());
            if (button >= 0) setKey(button, event.getAction() == KeyEvent.ACTION_DOWN, event.getEventTime());
        }

        private synchronized void setKey(int button, boolean down, long time) {
            int bit = 1 << button;
            if (down) {
                if ((keys & bit) == 0) visibleUntil[button] = time + MIN_PRESS_MS;
                keys |= bit;
            } else keys &= ~bit;
        }

        synchronized void motion(float lx, float ly, float rx, float ry, int hatX, int hatY, long time) {
            this.lx = visibleAxis(lx);
            this.ly = visibleAxis(ly);
            this.rx = visibleAxis(rx);
            this.ry = visibleAxis(ry);
            int horizontal = hatX < 0 ? 1 << LEFT : hatX > 0 ? 1 << RIGHT : 0;
            int vertical = hatY < 0 ? 1 << UP : hatY > 0 ? 1 << DOWN : 0;
            int next = horizontal | vertical;
            int pressed = next & ~hat;
            for (int button = UP; button <= RIGHT; button++) {
                if ((pressed & (1 << button)) != 0) visibleUntil[button] = time + MIN_PRESS_MS;
            }
            hat = next;
        }

        synchronized void clear() {
            keys = hat = 0;
            lx = ly = rx = ry = 0;
            java.util.Arrays.fill(visibleUntil, 0);
        }

        private synchronized boolean read(Snapshot out, long time) {
            int lit = keys | hat;
            for (int button = 0; button < visibleUntil.length; button++) {
                if (time < visibleUntil[button]) lit |= 1 << button;
            }
            if (out.lit == lit && out.lx == lx && out.ly == ly && out.rx == rx && out.ry == ry) return false;
            out.lit = lit;
            out.lx = lx;
            out.ly = ly;
            out.rx = rx;
            out.ry = ry;
            return true;
        }

        private static float visibleAxis(float value) {
            if (Math.abs(value) < .07f) return 0;
            return Math.max(-1, Math.min(1, value));
        }

        private static int buttonIndex(int key) {
            switch (key) {
                case KeyEvent.KEYCODE_BUTTON_A: return A;
                case KeyEvent.KEYCODE_BUTTON_B: return B;
                case KeyEvent.KEYCODE_BUTTON_X: return X;
                case KeyEvent.KEYCODE_BUTTON_Y: return Y;
                case KeyEvent.KEYCODE_BUTTON_L1: return L1;
                case KeyEvent.KEYCODE_BUTTON_L2: return L2;
                case KeyEvent.KEYCODE_BUTTON_R1: return R1;
                case KeyEvent.KEYCODE_BUTTON_R2: return R2;
                case KeyEvent.KEYCODE_BUTTON_SELECT: return SELECT;
                case KeyEvent.KEYCODE_BUTTON_START: return START;
                case KeyEvent.KEYCODE_BUTTON_THUMBL: return L3;
                case KeyEvent.KEYCODE_BUTTON_THUMBR: return R3;
                case KeyEvent.KEYCODE_DPAD_UP: return UP;
                case KeyEvent.KEYCODE_DPAD_DOWN: return DOWN;
                case KeyEvent.KEYCODE_DPAD_LEFT: return LEFT;
                case KeyEvent.KEYCODE_DPAD_RIGHT: return RIGHT;
                case KeyEvent.KEYCODE_DPAD_CENTER: return CENTER;
                default: return -1;
            }
        }
    }

    private static final class Snapshot {
        int lit = -1;
        float lx, ly, rx, ry;
    }

    final Bitmap bitmap;
    private final State state;
    private final Canvas canvas;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Snapshot snapshot = new Snapshot();
    private final int railWidth, height;

    NoutThorCaptureControls(State state, int railWidth, int height) {
        this.state = state;
        this.railWidth = railWidth;
        this.height = height;
        bitmap = Bitmap.createBitmap(railWidth * 2, height, Bitmap.Config.ARGB_8888);
        canvas = new Canvas(bitmap);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    }

    boolean update() {
        if (!state.read(snapshot, SystemClock.uptimeMillis())) return false;
        drawRail(false);
        drawRail(true);
        return true;
    }

    private void drawRail(boolean right) {
        canvas.save();
        canvas.translate(right ? railWidth : 0, 0);
        canvas.clipRect(0, 0, railWidth, height);
        canvas.drawColor(BODY);
        paint.setColor(EDGE);
        float seam = right ? 0 : railWidth - 2;
        canvas.drawRect(seam, 0, seam + 2, height, paint);
        float scale = Math.min(railWidth / 180f, height / 480f);
        canvas.translate((railWidth - 180 * scale) / 2, (height - 480 * scale) / 2);
        canvas.scale(scale, scale);
        label(right ? "CUE 2" : "CUE 1", 90, 23, 13, LABEL);
        pill(right ? R1 : L1, right ? "R1  Mark" : "L1  Mark", 90, 52, 122);
        pill(right ? R2 : L2, right ? "R2  Trigger" : "L2  Trigger", 90, 86, 122);
        if (right) {
            faceButtons(90, 189);
            stick(90, 343, snapshot.rx, snapshot.ry, R3, "FX ZONES");
            pill(START, "PLAY / PAUSE", 90, 447, 126);
        } else {
            stick(90, 189, snapshot.lx, snapshot.ly, L3, "SCRUB");
            dpad(90, 343);
            pill(SELECT, "SELECT", 90, 447, 126);
        }
        canvas.restore();
    }

    private void stick(float x, float y, float dx, float dy, int button, String name) {
        float distance = (float) Math.hypot(dx, dy);
        float travel = 22 / Math.max(1, distance);
        circle(x, y, 48, WELL);
        circle(x, y, 45, pressed(button) || distance > 0 ? ACTIVE : EDGE);
        circle(x, y, 41, WELL);
        float capX = x + dx * travel, capY = y + dy * travel;
        circle(capX, capY, 23, pressed(button) ? ACTIVE : EDGE);
        circle(capX, capY, 20, pressed(button) ? ACTIVE : KEY);
        circle(capX, capY, 3, pressed(button) ? WELL : TEXT);
        label(name, x, y + 65, 13, LABEL);
    }

    private void faceButtons(float x, float y) {
        circle(x, y, 67, WELL);
        face(X, "X", x, y - 39);
        face(Y, "Y", x - 43, y);
        face(A, "A", x + 43, y);
        face(B, "B", x, y + 39);
    }

    private void face(int button, String name, float x, float y) {
        boolean down = pressed(button);
        circle(x, y, 20, down ? ACTIVE : EDGE);
        circle(x, y, 18, down ? ACTIVE : KEY);
        label(name, x, y, 17, down ? WELL : TEXT);
    }

    private void dpad(float x, float y) {
        circle(x, y, 55, WELL);
        paint.setColor(KEY);
        canvas.drawRoundRect(x - 47, y - 15, x + 47, y + 15, 7, 7, paint);
        canvas.drawRoundRect(x - 15, y - 47, x + 15, y + 47, 7, 7, paint);
        dpadKey(UP, "▲", x, y - 30);
        dpadKey(DOWN, "▼", x, y + 30);
        dpadKey(LEFT, "◀", x - 30, y);
        dpadKey(RIGHT, "▶", x + 30, y);
        circle(x, y, 10, pressed(CENTER) ? ACTIVE : WELL);
    }

    private void dpadKey(int button, String arrow, float x, float y) {
        boolean down = pressed(button);
        if (down) circle(x, y, 14, ACTIVE);
        label(arrow, x, y, 13, down ? WELL : TEXT);
    }

    private void pill(int button, String title, float x, float y, float width) {
        boolean down = pressed(button);
        paint.setColor(down ? ACTIVE : EDGE);
        canvas.drawRoundRect(x - width / 2, y - 14, x + width / 2, y + 14, 8, 8, paint);
        paint.setColor(down ? ACTIVE : KEY);
        canvas.drawRoundRect(x - width / 2 + 1.5f, y - 12.5f, x + width / 2 - 1.5f, y + 12.5f, 6.5f, 6.5f, paint);
        label(title, x, y, 14, down ? WELL : TEXT);
    }

    private void circle(float x, float y, float radius, int color) {
        paint.setColor(color);
        canvas.drawCircle(x, y, radius, paint);
    }

    private void label(String text, float x, float y, int size, int color) {
        paint.setColor(color);
        paint.setTextSize(size);
        canvas.drawText(text, x, y - (paint.ascent() + paint.descent()) / 2, paint);
    }

    private boolean pressed(int button) { return (snapshot.lit & (1 << button)) != 0; }
}
