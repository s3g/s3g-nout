package com.s3g.nout;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Random;
import java.util.function.IntConsumer;

final class NoutFieldScreen extends LinearLayout {
    private static final int FIELD = 0, FX = 1, SPACE = 2, LEGACY = 3;
    private static final String[] HEADS = {"H1", "H2", "H3", "H4", "H5", "H6"};
    private static final String[] DECK_VIEWS = {"OVERVIEW", "SCROLL ↓", "SCROLL ↑"};
    private static final float Z_HEIGHT = .60f;
    private final NoutActivity owner;
    private final SharedPreferences prefs;
    private final Random random = new Random();
    private final Button[] views = new Button[3];
    private final Button scroll, motion, wet, contours, voronoi;
    private final TextView status;
    private final Surface surface;
    private final LinearLayout controls, cellControls;
    private final Button head, hold, mapping, edit, cell, effect, count, model;
    private final Fader reach, falloff, send, cellX, cellY;
    private final TextView blendReadout;
    private NoutTerrain layout;
    private int view = FX, deckView, selectedCell;
    private boolean wetMap = true, editing;
    private View legacy;
    private final boolean[] mapped = new boolean[NoutEngine.COUNT];
    private final boolean[] held = new boolean[NoutEngine.COUNT];
    private final float[] pendingMix = new float[NoutLayerPatch.COUNT];

    NoutFieldScreen(NoutActivity owner, SharedPreferences prefs) {
        super(owner);
        this.owner = owner;
        this.prefs = prefs;
        layout = NoutTerrain.engineField(prefs.getString(NoutTerrain.ENGINE_KEY, null));
        setOrientation(VERTICAL);
        setBackgroundColor(PanelStyle.BACK);
        LinearLayout toolbar = owner.row();
        setPadding(owner.dp(8), 0, owner.dp(8), 0);
        addView(toolbar, new LayoutParams(-1, owner.dp(38)));
        String[] names = {"FIELD", "ENGINE FIELD", "SPACE"};
        for (int i = 0; i < views.length; i++) {
            final int index = i;
            views[i] = action(toolbar, names[i], () -> {
                changeView(index);
                if (index == FX || index == SPACE && wetMap) owner.openTerrainControls();
            });
        }
        toolbar.addView(new View(owner), new LayoutParams(0, 1, 1));
        scroll = action(toolbar, DECK_VIEWS[0], () -> {
            deckView = (deckView + 1) % DECK_VIEWS.length;
            scrollLabel();
            redraw();
        });
        motion = action(toolbar, "MOTION", () -> { wetMap = false; refreshView(); });
        wet = action(toolbar, "ENGINE MAP", () -> { wetMap = true; refreshView(); owner.openTerrainControls(); });
        contours = action(toolbar, "CONTOURS", () -> changeLayout(layout.withModel(true), true));
        voronoi = action(toolbar, "VORONOI", () -> changeLayout(layout.withModel(false), true));
        surface = new Surface();
        addView(surface, new LayoutParams(-1, 0, 1));
        status = owner.label("", 12, PanelStyle.DIM);
        status.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        status.setSingleLine(true);
        addView(status, new LayoutParams(-1, owner.dp(23)));

        controls = owner.column();
        LinearLayout headRow = owner.row();
        controls.addView(headRow, new LayoutParams(-1, owner.dp(42)));
        head = action(headRow, "H1", () -> choose("HEAD", HEADS, owner::selectHead));
        hold = action(headRow, "HOLD BLEND", () -> {
            int h = owner.selectedHead;
            boolean freeze = held[h] = !held[h];
            owner.audio.command(() -> owner.audio.engine.setFieldHold(h, freeze, owner.audio.playing || owner.audio.auditioning()));
            refreshEditor();
        });
        edit = action(headRow, "EDIT REGION", () -> {
            editing = !editing;
            if (view != FX && (view != SPACE || !wetMap)) changeView(FX);
            refreshEditor();
        });
        model = action(headRow, "CONTOURS", () -> changeLayout(layout.withModel(!layout.contours), true));
        LinearLayout blendRow = owner.row();
        controls.addView(blendRow, new LayoutParams(-1, owner.dp(38)));
        blendReadout = owner.label("", 12, PanelStyle.TEXT);
        blendReadout.setSingleLine(true);
        blendReadout.setGravity(Gravity.CENTER_VERTICAL);
        blendRow.addView(blendReadout, new LayoutParams(0, -1, 3));
        mapping = action(blendRow, "SPATIAL", () -> {
            int h = owner.selectedHead;
            boolean useField = mapped[h] = !mapped[h];
            prefs.edit().putBoolean("engineMapped" + h, useField).apply();
            owner.audio.command(() -> owner.audio.engine.setFieldMapped(h, useField));
            refreshEditor();
        });
        cellControls = owner.column();
        controls.addView(cellControls);
        LinearLayout tools = owner.row();
        cellControls.addView(tools, new LayoutParams(-1, owner.dp(42)));
        count = action(tools, "CELLS 24", this::chooseCount);
        action(tools, "RANDOMIZE", () -> changeLayout(layout.randomize(random), true));
        LinearLayout list = owner.row();
        cellControls.addView(list, new LayoutParams(-1, owner.dp(42)));
        cell = action(list, "REGION 01", this::chooseCell);
        effect = action(list, "TAPE", () -> choose("REGION ENGINE", NoutTerrain.ENGINES, value -> patch(0, value, true)));
        LinearLayout shape = owner.row();
        cellControls.addView(shape);
        reach = new Fader(shape, "REACH", 100, value -> patch(1, value, false));
        falloff = new Fader(shape, "FALLOFF", 100, value -> patch(2, value, false));
        send = new Fader(shape, "WEIGHT", 100, value -> patch(3, value, false));
        LinearLayout position = owner.row();
        cellControls.addView(position);
        cellX = new Fader(position, "REGION X", 100, value -> patch(4, value, false));
        cellY = new Fader(position, "REGION Y", 100, value -> patch(5, value, false));
        for (int i = 0; i < mapped.length; i++) mapped[i] = prefs.getBoolean("engineMapped" + i, true);
        refreshView();
        refreshEditor();
    }

    private Button action(LinearLayout row, String label, Runnable run) {
        Button button = owner.button(label, run);
        button.setTextSize(12);
        row.addView(button, new LayoutParams(0, -1, 1));
        return button;
    }

    LinearLayout editor() { return controls; }
    void start() {
        NoutTerrain active = layout;
        owner.audio.command(() -> {
            owner.audio.engine.setEngineField(active);
            owner.audio.engine.setTerrain(null);
            for (int i = 0; i < mapped.length; i++) {
                owner.audio.engine.setFieldHold(i, false, false);
                owner.audio.engine.setFieldMapped(i, mapped[i]);
            }
        });
    }

    void showLegacy(View view) {
        surface.finishGesture(true, SystemClock.uptimeMillis());
        if (legacy != null) removeView(legacy);
        legacy = view;
        if (view.getParent() instanceof LinearLayout) ((LinearLayout) view.getParent()).removeView(view);
        addView(view, 2, new LayoutParams(-1, 0, 1));
        this.view = LEGACY;
        refreshView();
    }

    void returnToTerrain() {
        if (view == LEGACY || view == FIELD || view == SPACE && !wetMap) changeView(FX);
    }

    private void changeView(int next) {
        surface.finishGesture(true, SystemClock.uptimeMillis());
        view = next;
        refreshView();
    }

    private void scrollLabel() { scroll.setText(DECK_VIEWS[deckView]); }

    private void refreshView() {
        for (int i = 0; i < views.length; i++) owner.tab(views[i], i == view, PanelStyle.ACCENT);
        scroll.setVisibility(view == FIELD ? VISIBLE : GONE);
        motion.setVisibility(view == SPACE ? VISIBLE : GONE);
        wet.setVisibility(view == SPACE ? VISIBLE : GONE);
        owner.tab(motion, !wetMap, PanelStyle.ACCENT);
        owner.tab(wet, wetMap, PanelStyle.ACCENT);
        boolean showModel = view == FX;
        contours.setVisibility(showModel ? VISIBLE : GONE);
        voronoi.setVisibility(showModel ? VISIBLE : GONE);
        owner.tab(contours, layout.contours, PanelStyle.ACCENT);
        owner.tab(voronoi, !layout.contours, PanelStyle.ACCENT);
        if (legacy != null) legacy.setVisibility(view == LEGACY ? VISIBLE : GONE);
        surface.setVisibility(view == LEGACY ? GONE : VISIBLE);
        surface.setContentDescription(view == FIELD ? "Six vertical waveform lanes" : view == FX ? "Engine Field with draggable head grips"
                : wetMap ? "Engine mix terrain" : "Three seconds of head motion");
        surface.invalidate();
    }

    void refreshEditor() {
        int h = owner.selectedHead;
        head.setText(HEADS[h]);
        model.setText(layout.contours ? "CONTOURS" : "VORONOI");
        owner.shade(hold, held[h] && mapped[h], PanelStyle.ACCENT);
        hold.setEnabled(mapped[h]);
        mapping.setText(mapped[h] ? "SPATIAL" : "FIXED");
        owner.shade(mapping, mapped[h], PanelStyle.ACCENT);
        refreshBlendReadout();
        owner.shade(edit, editing, PanelStyle.ACCENT);
        cellControls.setVisibility(editing ? VISIBLE : GONE);
        NoutTerrain.Cell current = layout.cell(selectedCell);
        cell.setText(String.format(Locale.US, "REGION %02d", selectedCell + 1));
        effect.setText(NoutTerrain.ENGINES[current.effect]);
        reach.label(layout.contours ? "REACH" : "AREA");
        reach.show(current.reach, true);
        falloff.show(current.falloff, true);
        send.show(current.send, current.effect != 0);
        cellX.show(Math.round(current.x * 100), true);
        cellY.show(Math.round(current.y * 100), true);
        count.setText("CELLS " + layout.count);
        surface.invalidate();
    }

    private void chooseCell() {
        String[] names = new String[layout.count];
        for (int i = 0; i < names.length; i++) names[i] = String.format(Locale.US, "%02d  %s", i + 1,
                NoutTerrain.ENGINES[layout.cell(i).effect]);
        choose("REGION", names, value -> { selectedCell = value; refreshEditor(); });
    }

    private void chooseCount() {
        String[] sizes = new String[NoutTerrain.MAX_CELLS];
        for (int i = 0; i < sizes.length; i++) sizes[i] = Integer.toString(i + 1);
        choose("CELLS", sizes, value -> changeLayout(layout.withEngineCount(value + 1, random), true));
    }

    private void choose(String title, String[] items, IntConsumer select) {
        Dialog dialog = new Dialog(owner);
        LinearLayout panel = owner.column();
        panel.setBackgroundColor(PanelStyle.BACK);
        panel.setPadding(owner.dp(12), owner.dp(8), owner.dp(12), owner.dp(8));
        owner.addSectionHeading(panel, title);
        ScrollView scroll = new ScrollView(owner);
        LinearLayout list = owner.column();
        scroll.addView(list);
        panel.addView(scroll, new LayoutParams(-1, owner.dp(Math.min(264, items.length * 44))));
        for (int i = 0; i < items.length; i++) {
            final int index = i;
            Button option = owner.button(items[i], () -> { dialog.dismiss(); select.accept(index); });
            option.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            option.setPadding(owner.dp(12), 0, owner.dp(12), 0);
            list.addView(option, new LayoutParams(-1, owner.dp(44)));
        }
        panel.addView(owner.button("CLOSE", dialog::dismiss));
        dialog.setContentView(panel);
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(owner.dp(320), -2);
        dialog.setOnKeyListener((window, code, event) -> {
            if (owner.handleThorTransport(event)) return true;
            if (code != android.view.KeyEvent.KEYCODE_BUTTON_SELECT) return false;
            View focus = dialog.getCurrentFocus();
            if (focus != null && event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                focus.performClick();
            }
            return true;
        });
    }

    private void patch(int field, int value, boolean save) {
        NoutTerrain.Cell prior = layout.cell(selectedCell);
        float x = field == 4 ? value * .01f : prior.x, y = field == 5 ? value * .01f : prior.y;
        changeLayout(layout.withCell(selectedCell, new NoutTerrain.Cell(x, y,
                field == 0 ? value : prior.effect, field == 1 ? value : prior.reach,
                field == 2 ? value : prior.falloff, field == 3 ? value : prior.send)), save);
    }

    private void changeLayout(NoutTerrain next, boolean save) {
        if (next != layout) {
            layout = next;
            selectedCell = Math.min(selectedCell, next.count - 1);
            owner.audio.command(() -> owner.audio.engine.setEngineField(next));
        }
        if (save) saveLayout();
        refreshView();
        refreshEditor();
    }

    private void saveLayout() { prefs.edit().putString(NoutTerrain.ENGINE_KEY, layout.encode()).apply(); }

    private long currentBlend(int h) {
        if (!mapped[h]) return 1023L << (Math.min(NoutEngine.FIELD_ENGINES - 1, owner.soundMode(h)) * 10);
        if (held[h] || owner.audio.playing || owner.audio.auditioning()) return owner.audio.engine.shownEngineMix(h);
        layout.enginePair(headX(h), headY(h), pendingMix);
        long packed = 0;
        for (int i = 0; i < NoutEngine.FIELD_ENGINES; i++) {
            packed |= (long) Math.round(pendingMix[i] * 1023) << (i * 10);
        }
        return packed;
    }

    private void refreshBlendReadout() {
        int h = owner.selectedHead;
        long packed = currentBlend(h);
        StringBuilder label = new StringBuilder();
        for (int i = 0; i < NoutEngine.FIELD_ENGINES; i++) {
            int mix = Math.round(NoutEngine.displayedEngineWeight(packed, i) * 100);
            if (mix == 0) continue;
            if (label.length() > 0) label.append("  /  ");
            label.append(NoutTerrain.ENGINES[i]).append(' ').append(mix).append('%');
        }
        showBlend(label.toString());
    }

    private void showBlend(String label) {
        if (!label.contentEquals(blendReadout.getText())) blendReadout.setText(label);
    }

    void cancelTouch() { surface.finishGesture(true, SystemClock.uptimeMillis()); }

    private float headX(int h) { return (owner.audio.engine.heads[h].radius + .5f) / NoutEngine.COUNT; }
    private float headY(int h) {
        NoutEngine.Head state = owner.audio.engine.heads[h];
        return NoutEngine.fieldPhase(state, state.radius);
    }
    private static float clamp(float v) { return Math.max(0, Math.min(1, v)); }

    private final class Fader {
        final NoutSlider slider;
        final TextView caption;
        private String title;
        private int progress;
        Fader(LinearLayout row, String title, int range, IntConsumer change) {
            this.title = title;
            LinearLayout box = owner.column();
            LayoutParams params = new LayoutParams(0, -2, 1);
            params.rightMargin = owner.dp(6);
            row.addView(box, params);
            caption = owner.label(title, 11, PanelStyle.DIM);
            box.addView(caption, new LayoutParams(-1, owner.dp(20)));
            slider = new NoutSlider(owner);
            slider.setContentDescription(title);
            slider.setMax(range);
            box.addView(slider, new LayoutParams(-1, owner.dp(30)));
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int v, boolean fromUser) {
                    if (fromUser) { show(v, true); change.accept(v); }
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { saveLayout(); }
            });
            slider.setOnKeyListener((view, code, event) -> {
                if (event.getAction() == android.view.KeyEvent.ACTION_UP) saveLayout();
                return false;
            });
        }
        void label(String value) { title = value; slider.setContentDescription(value); }
        void show(int value, boolean enabled) {
            progress = value;
            slider.setEnabled(enabled);
            if (slider.getProgress() != progress) slider.setProgress(progress);
            caption.setText(title + "  " + (enabled ? progress + "%" : "TAPE"));
        }
    }

    private static final class Camera {
        final float sin, cos, tilt, rise, scale, width, height;
        Camera(float yaw, float pitch, float width, float height) {
            this.width = width; this.height = height;
            sin = (float) Math.sin(yaw); cos = (float) Math.cos(yaw);
            tilt = (float) Math.cos(pitch); rise = (float) Math.sin(pitch);
            float sx = Math.abs(cos) + .72f * Math.abs(sin);
            float sy = (Math.abs(sin) + .72f * Math.abs(cos)) * tilt;
            scale = Math.min(width * .86f / sx, height * .83f / (sy + Z_HEIGHT * rise));
        }
        float x(float x, float y) { return width * .5f + scale * (cos * (x - .5f) - sin * (y - .5f) * .72f); }
        float depth(float x, float y) { return sin * (x - .5f) + cos * (y - .5f) * .72f; }
        float y(float x, float y, float z) { return height * .50f + scale * (depth(x, y) * tilt + (Z_HEIGHT * .5f - z) * rise); }
    }

    private static final class Tile {
        final float x, y, a, b, c, d;
        final int color;
        Tile(float x, float y, float a, float b, float c, float d, int color) {
            this.x = x; this.y = y; this.a = a; this.b = b; this.c = c; this.d = d; this.color = color;
        }
    }

    private final class Surface extends View {
        private static final int COLS = 38, ROWS = 26, TRAIL = 121;
        private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint heatInk = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Bitmap heat = Bitmap.createBitmap(COLS+1, ROWS+1, Bitmap.Config.ARGB_8888);
        private final Path path = new Path();
        private final RectF box = new RectF();
        private final float[] gripX = new float[NoutEngine.COUNT], gripY = new float[NoutEngine.COUNT];
        private final float[] readX = new float[NoutEngine.COUNT], readY = new float[NoutEngine.COUNT];
        private final boolean[] gripVisible = new boolean[NoutEngine.COUNT];
        private final float[] gains = new float[NoutLayerPatch.COUNT];
        private final float[][] pastX = new float[NoutEngine.COUNT][TRAIL], pastY = new float[NoutEngine.COUNT][TRAIL];
        private final long[] times = new long[TRAIL];
        private Tile[] tiles = new Tile[0];
        private float[][][] outlines;
        private float sortedYaw = Float.NaN;
        private NoutTerrain drawn;
        private Camera camera;
        private float yaw = -.48f, pitch = .68f, downX, downY, initialYaw, initialPitch;
        private float initialHeadX, initialHeadY, dragX, dragY, grabbedX, grabbedY, touchX, touchY;
        private long lastPoint;
        private int next, used, pointer = -1, dragCell = -1, dragHead = -1;
        private NoutTerrain.Cell origin;
        private boolean hasMotion;

        Surface() {
            super(owner);
            setLayerType(View.LAYER_TYPE_HARDWARE, null);
            ink.setTypeface(PanelStyle.regular(owner));
            setClickable(true);
        }

        private float left() { return owner.dp(24); }
        private float top() { return owner.dp(22); }
        private float flatX(float x) { return left() + x * (getWidth() - 2f * left()); }
        private float flatY(float y) { return top() + y * (getHeight() - top() - owner.dp(36)); }
        private float fx(float x) { return clamp((x - left()) / Math.max(1, getWidth() - 2 * left())); }
        private float fy(float y) { return clamp((y - top()) / Math.max(1, getHeight() - top() - owner.dp(36))); }
        private float scopeY(float phase) {
            return deckView == 0 || view == FX ? phase : .5f + NoutEngine.angleDelta(phase - headY(owner.selectedHead))
                    * (deckView == 1 ? -1f : 1f) / .54f;
        }
        private float scopePhase(float displayY) {
            return deckView == 0 || view == FX ? displayY : (float) NoutEngine.wrap(
                    headY(owner.selectedHead) + (displayY - .5f) * .54f * (deckView == 1 ? -1f : 1f));
        }

        @Override protected void onDraw(Canvas canvas) {
            if (getWidth() < 1 || getHeight() < 1) return;
            canvas.drawColor(0xff101613);
            camera = new Camera(yaw, pitch, getWidth(), getHeight());
            long now = SystemClock.uptimeMillis();
            sample(now);
            if (view == SPACE) {
                if (wetMap) drawWet(canvas);
                else drawMotion(canvas, now);
            } else drawFlat(canvas);
            if (owner.audio.playing || owner.audio.auditioning()) {
                postInvalidateDelayed(owner.visualFrameMs());
            }
        }

        private void sample(long now) {
            if (now - lastPoint < 26) return;
            if (used > 0 && !owner.audio.playing && dragHead < 0 && !owner.audio.auditioning()
                    && !hasMotion) return;
            boolean moving = owner.audio.playing || dragHead >= 0 || owner.audio.auditioning();
            if (moving) hasMotion = true;
            else if (used > 0 && now - times[(next + TRAIL - 1) % TRAIL] > 3000) hasMotion = false;
            if (moving || used == 0) {
                times[next] = now;
                for (int h = 0; h < NoutEngine.COUNT; h++) { pastX[h][next] = headX(h); pastY[h][next] = headY(h); }
                next = (next + 1) % TRAIL;
                used = Math.min(TRAIL, used + 1);
            }
            lastPoint = now;
        }

        private void drawFlat(Canvas c) {
            fill(c, 0xff18221c, flatX(0), flatY(0), flatX(1), flatY(1));
            if (view == FX) {
                updateMesh();
                box.set(flatX(0), flatY(0), flatX(1), flatY(1));
                c.drawBitmap(heat, null, box, heatInk);
            }
            for (int i = 0; i < NoutEngine.COUNT; i++) {
                float x = (i + .5f) / NoutEngine.COUNT;
                line(c, flatX(i / (float) NoutEngine.COUNT), flatY(0), flatX(i / (float) NoutEngine.COUNT), flatY(1), 0x365f7c70);
                label(c, NoutActivity.slotName(i), flatX(x), top() - owner.dp(5), PanelStyle.TEXT);
                float[] peaks = owner.sources[i].peaks;
                path.rewind();
                int points = 128;
                for (int j = 0; j <= points; j++) {
                    float y = j / (float) points;
                    int p = Math.min(peaks.length - 1, (int) (peaks.length * scopePhase(y)));
                    float xx = flatX(x) - peaks[p] * getWidth() * .066f;
                    if (j == 0) path.moveTo(xx, flatY(y)); else path.lineTo(xx, flatY(y));
                }
                for (int j = points; j >= 0; j--) {
                    float y = j / (float) points;
                    int p = Math.min(peaks.length - 1, (int) (peaks.length * scopePhase(y)));
                    path.lineTo(flatX(x) + peaks[p] * getWidth() * .066f, flatY(y));
                }
                path.close();
                paintPath(c, view == FX ? 0x61b9d5c7 : 0x8aa7c2b5, false);
            }
            if (view == FX) {
                for (int i = 0; i < layout.count; i++) drawOutline(c, i, false);
                for (int i = 0; i < layout.count; i++) drawPin(c, i, false);
            }
            drawHeads(c, false, false);
            int h = owner.selectedHead;
            float x = h == dragHead ? dragX : headX(h);
            float y = h == dragHead ? dragY : headY(h);
            float lane = Math.max(0, Math.min(NoutEngine.COUNT-1, x*NoutEngine.COUNT-.5f));
            int inner = (int) lane;
            int blend = Math.round((lane-inner)*100);
            String source = blend == 0 || inner == NoutEngine.COUNT-1 ? NoutActivity.slotName(inner)
                    : NoutActivity.slotName(inner) + "/" + NoutActivity.slotName(inner+1) + " " + blend + "%";
            showStatus(HEADS[h] + "  ·  " + source + "  ·  " + Math.round(y*100) + "% POSITION");
        }

        private void drawHeads(Canvas c, boolean projected, boolean motionView) {
            for (int h = 0; h < NoutEngine.COUNT; h++) {
                float x = h == dragHead ? dragX : headX(h);
                float y = h == dragHead ? dragY : headY(h);
                float yOnScreen = projected ? y : scopeY(y);
                gripVisible[h] = (yOnScreen >= 0 && yOnScreen <= 1) && (!editing || view == FIELD || h == owner.selectedHead);
                if (!gripVisible[h]) continue;
                long mix = currentBlend(h);
                float z = motionView ? Z_HEIGHT : Z_HEIGHT * (1 - NoutEngine.displayedEngineWeight(mix, 0));
                readX[h] = projected ? camera.x(x,y) : flatX(x);
                readY[h] = projected ? camera.y(x,y,z) : flatY(yOnScreen);
                float cx = readX[h], cy = readY[h] + owner.dp(25);
                if (projected && dragHead == h) {
                    cx = grabbedX + touchX - downX;
                    cy = grabbedY + touchY - downY;
                }
                gripX[h] = Math.max(owner.dp(22), Math.min(getWidth() - owner.dp(22), cx));
                gripY[h] = Math.max(owner.dp(12), Math.min(getHeight() - owner.dp(14), cy));
                if (!motionView && (!editing || view == FIELD) && (!projected || h == owner.selectedHead)) {
                    drawProcess(c, h, readX[h], readY[h], mix, projected);
                }
            }
            int active = owner.selectedHead;
            for (int h = 0; h < NoutEngine.COUNT; h++) if (h != active && gripVisible[h]) drawGrip(c, h);
            if (gripVisible[active]) drawGrip(c, active);
        }

        private void drawGrip(Canvas c, int h) {
            int color = NoutDeck.COLORS[h];
            boolean selected = h == owner.selectedHead;
            float x = readX[h], y = readY[h], gx = gripX[h], gy = gripY[h];
            line(c, x-owner.dp(6), y, x+owner.dp(6), y, color);
            line(c, x, y+owner.dp(2), gx, gy-owner.dp(11), color);
            box.set(gx-owner.dp(17), gy-owner.dp(11), gx+owner.dp(17), gy+owner.dp(11));
            ink.setColor(selected ? color : 0xff18201a);
            ink.setStyle(Paint.Style.FILL);
            c.drawRoundRect(box, owner.dp(4), owner.dp(4), ink);
            ink.setColor(color);
            ink.setStrokeWidth(owner.dp(1));
            ink.setStyle(Paint.Style.STROKE);
            c.drawRoundRect(box, owner.dp(4), owner.dp(4), ink);
            int text = selected ? 0xff152019 : color;
            label(c, HEADS[h], gx-owner.dp(3), gy+owner.dp(4), text);
            float xx = gx + owner.dp(9), d = owner.dp(3);
            if (held[h] && mapped[h]) {
                line(c, xx-d, gy-d/2, xx+d, gy-d/2, text);
                line(c, xx-d, gy+d/2, xx+d, gy+d/2, text);
            } else {
                line(c, xx, gy-d, xx, gy+d, text);
                line(c, xx+d, gy-d, xx+d, gy+d, text);
            }
        }

        private void drawProcess(Canvas c, int head, float x, float y, long mix, boolean projected) {
            float width = Math.min(owner.dp(34), (getWidth() - 2 * left()) / 14);
            int scale = head == owner.selectedHead ? 236 : 150;
            for (int mode = 0; mode < NoutEngine.FIELD_ENGINES; mode++) {
                float weight = NoutEngine.displayedEngineWeight(mix, mode);
                if (weight < .018f) continue;
                int alpha = Math.round(scale * (float) Math.sqrt(weight));
                int color = (NoutTerrain.ENGINE_COLORS[mode] & 0x00ffffff) | (alpha << 24);
                NoutHeadVisual visual = owner.audio.engine.fieldVisual(head, mode);
                switch (mode) {
                    case 0:
                        for (int side = -1; side <= 1; side += 2) {
                            float edge = x + side*width, h = owner.dp(7);
                            line(c, edge, y-h, edge, y+h, color);
                            line(c, edge, y-h, edge-side*owner.dp(4), y-h, color);
                            line(c, edge, y+h, edge-side*owner.dp(4), y+h, color);
                        }
                        break;
                    case 1:
                        drawGrains(c, visual, x, y, width, color, projected);
                        break;
                    case 2:
                        long wave = visual.waves;
                        int count = Math.max(3, Math.min(6, NoutHeadVisual.waveCount(wave)));
                        int active = Math.min(count-1, Math.max(0, NoutHeadVisual.waveCurrent(wave) - NoutHeadVisual.waveFirst(wave)));
                        for (int i = 0; i < count; i++) {
                            float start = x-width + (2*width*i)/count;
                            float middle = y-owner.dp(i == active ? 15 : 11);
                            path.rewind();
                            path.moveTo(start,middle);
                            for (int step = 1; step <= 8; step++) {
                                path.lineTo(start + step*width/(count*5),
                                        middle + (float) Math.sin(step * (Math.PI/4)) * owner.dp(i == active ? 4 : 2));
                            }
                            paintPath(c, color, true);
                        }
                        break;
                    case 3:
                        int formant = visual.formant;
                        float spread = formant == 0 ? 1 : .65f + Math.min(.8f, NoutHeadVisual.detected(formant) / 440f);
                        for (int band = 1; band <= 3; band++) {
                            float span = width*(.38f + band*.17f);
                            path.rewind();
                            path.moveTo(x-span,y-owner.dp(3));
                            path.quadTo(x,y-owner.dp(7+band*7)*spread,x+span,y-owner.dp(3));
                            paintPath(c, color, true);
                        }
                        break;
                    case 4:
                        long pulse = visual.pulsar;
                        int bursts = pulse == 0 ? 3 : Math.max(1, Math.min(5, NoutHeadVisual.pulsarActive(pulse)));
                        float pulseWidth = pulse == 0 ? width : width*(.65f + .35f*Math.min(1, NoutHeadVisual.pulsarDuration(pulse)/140f));
                        for (int i = 0; i < bursts; i++) {
                            float yy = y + owner.dp(6*(i-bursts+1)-3);
                            float left = x-pulseWidth, right = x+pulseWidth;
                            line(c, left, yy+owner.dp(3), left, yy, color);
                            line(c, left, yy, right, yy, color);
                            line(c, right, yy, right, yy+owner.dp(3), color);
                        }
                        break;
                    default: break;
                }
            }
        }

        private void drawGrains(Canvas c, NoutHeadVisual visual, float x, float y, float width, int color, boolean projected) {
            int shown = 0;
            if (!projected) {
                for (int i = 0; i < visual.grains.length(); i++) {
                    long grain = visual.grains.get(i);
                    if (grain == 0) continue;
                    int ring = NoutHeadVisual.grainRing(grain, false);
                    float px = flatX((ring+.5f)/NoutEngine.COUNT) + NoutHeadVisual.grainPan(grain)*width*.48f;
                    float py = flatY(scopeY(NoutHeadVisual.grainPhase(grain,false)));
                    if (Math.abs(px-x) > owner.dp(72) || Math.abs(py-y) > owner.dp(66)) continue;
                    float radius = owner.dp(2) + NoutHeadVisual.grainStrength(grain)*owner.dp(3);
                    fill(c,color,px-radius,py,px+radius,py+owner.dp(2));
                    shown++;
                }
            }
            if (shown > 0) return;
            for (int i = 0; i < 8; i++) {
                float px = x + (float) Math.sin(i*2.41+1) * width*.88f;
                float py = y-owner.dp(6) + owner.dp(14) * (float) Math.cos(i*1.72+.35);
                float span = owner.dp(2+i%3);
                fill(c,color,px-span,py,px+span,py+owner.dp(2));
            }
        }

        private void drawMotion(Canvas c, long now) {
            plane(c, 0, 0xff31463b);
            for (int i = 1; i <= 3; i++) plane(c, Z_HEIGHT * i / 3, 0x455f7c70);
            for (int i = 0; i < NoutEngine.COUNT; i++) {
                float x = (i + .5f) / NoutEngine.COUNT;
                line(c, camera.x(x, 0), camera.y(x, 0, 0), camera.x(x, 1), camera.y(x, 1, 0), 0x80728e80);
                label(c, NoutActivity.slotName(i), camera.x(x, 1), camera.y(x, 1, 0) + owner.dp(13), PanelStyle.DIM);
            }
            long end = owner.audio.playing || dragHead >= 0 || owner.audio.auditioning() || used == 0 ? now : times[(next + TRAIL - 1) % TRAIL];
            for (int h = 0; h < NoutEngine.COUNT; h++) {
                path.rewind();
                float previous = -2;
                for (int j = used; j >= 1; j--) {
                    int i = (next + TRAIL - j) % TRAIL;
                    float z = (times[i] - end + 3000) / 3000f * Z_HEIGHT;
                    if (z < 0) continue;
                    float x = pastX[h][i], y = pastY[h][i];
                    if (Math.abs(previous - y) > .48f) path.moveTo(camera.x(x, y), camera.y(x, y, z));
                    else path.lineTo(camera.x(x, y), camera.y(x, y, z));
                    previous = y;
                }
                paintPath(c, NoutDeck.COLORS[h], true);
            }
            drawHeads(c, true, true);
            axis(c, "−3 s", "NOW");
            showStatus("HEIGHT  ·  LAST 3 S");
        }

        private void updateMesh() {
            if (drawn == layout) return;
            drawn = layout;
            sortedYaw = Float.NaN;
            outlines = new float[layout.count][][];
            int pitch = COLS + 1;
            float[] heights = new float[pitch * (ROWS + 1)];
            int[] colors = new int[heights.length];
            for (int r = 0; r <= ROWS; r++) for (int col = 0; col <= COLS; col++) {
                layout.gains(col / (float) COLS, r / (float) ROWS, gains);
                float wet = 0, red = 0, green = 0, blue = 0;
                for (int fx = 1; fx < NoutTerrain.ENGINES.length; fx++) {
                    wet += gains[fx];
                    int color = NoutTerrain.ENGINE_COLORS[fx];
                    red += Color.red(color) * gains[fx];
                    green += Color.green(color) * gains[fx];
                    blue += Color.blue(color) * gains[fx];
                }
                heights[r * pitch + col] = wet;
                colors[r * pitch + col] = Color.rgb(21 + (int) (.43f * red),
                        30 + (int) (.43f * green), 25 + (int) (.43f * blue));
            }
            heat.setPixels(colors, 0, pitch, 0, 0, pitch, ROWS+1);
            tiles = new Tile[COLS * ROWS];
            for (int r = 0; r < ROWS; r++) for (int col = 0; col < COLS; col++) {
                int at = r * pitch + col;
                tiles[r * COLS + col] = new Tile(col / (float) COLS, r / (float) ROWS,
                        heights[at], heights[at + 1], heights[at + pitch + 1], heights[at + pitch], colors[at]);
            }
        }

        private void drawWet(Canvas c) {
            updateMesh();
            plane(c, 0, 0xff34473b);
            float ceiling = ceiling();
            if (yaw != sortedYaw) {
                Arrays.sort(tiles, Comparator.comparingDouble(tile -> camera.depth(tile.x, tile.y)));
                sortedYaw = yaw;
            }
            for (Tile tile : tiles) {
                float x = tile.x, y = tile.y, b = x + 1f / COLS, d = y + 1f / ROWS;
                path.rewind();
                point(x, y, tile.a * ceiling, true);
                point(b, y, tile.b * ceiling, false);
                point(b, d, tile.c * ceiling, false);
                point(x, d, tile.d * ceiling, false);
                path.close();
                float slope = Math.max(-.30f, Math.min(.30f, ((tile.b + tile.c - tile.a - tile.d) * 4f
                        + (tile.d + tile.c - tile.a - tile.b) * 2f) * ceiling));
                int color = Color.rgb((int) (Color.red(tile.color) * (1 + slope)),
                        (int) (Color.green(tile.color) * (1 + slope)), (int) (Color.blue(tile.color) * (1 + slope)));
                paintPath(c, color, false);
                paintPath(c, color, true);
                for (int step = 1; step <= 4; step++) {
                    float z = Z_HEIGHT * .2f * step;
                    if (z >= ceiling) break;
                    path.rewind();
                    edgeStarted = false;
                    levelEdge(x, y, tile.a * ceiling, b, y, tile.b * ceiling, z);
                    levelEdge(b, y, tile.b * ceiling, b, d, tile.c * ceiling, z);
                    levelEdge(b, d, tile.c * ceiling, x, d, tile.d * ceiling, z);
                    levelEdge(x, d, tile.d * ceiling, x, y, tile.a * ceiling, z);
                    paintPath(c, 0x65d2ead8, true);
                }
            }
            if (editing) drawOutline(c, selectedCell, true);
            for (int i = 0; i < layout.count; i++) if (!editing || i != selectedCell) drawPin(c, i, true);
            if (editing) drawPin(c, selectedCell, true);
            drawHeads(c, true, false);
            axis(c, "0%", "100%");
            showStatus("HEIGHT  ·  NON-TAPE MIX");
        }

        private boolean edgeStarted;
        private void levelEdge(float x, float y, float za, float bx, float by, float zb, float z) {
            if ((za < z) == (zb < z)) return;
            float mix = (z - za) / (zb - za);
            point(x + (bx - x) * mix, y + (by - y) * mix, z, !edgeStarted);
            edgeStarted = !edgeStarted;
        }

        private float ceiling() { return Z_HEIGHT; }

        private float wetAt(float x, float y) {
            layout.gains(x, y, gains);
            float total = 0;
            for (int i = 1; i < gains.length; i++) total += gains[i];
            return clamp(total);
        }

        private void drawPin(Canvas c, int index, boolean projected) {
            NoutTerrain.Cell site = layout.cell(index);
            boolean active = editing && selectedCell == index;
            float px = projected ? camera.x(site.x, site.y) : flatX(site.x);
            float py = projected ? camera.y(site.x, site.y, wetAt(site.x, site.y) * ceiling()) : flatY(site.y);
            int color = active ? PanelStyle.ACCENT : NoutTerrain.ENGINE_COLORS[site.effect];
            marker(c, px, py, color, active ? 6 : 3, true);
            if (active || (!projected && layout.count <= 16)) {
                String name = NoutTerrain.ENGINES[site.effect];
                label(c, active ? (index + 1) + " " + name : name, px, py - owner.dp(8), color);
            }
        }

        private float[][] buildOutline(int index) {
            NoutTerrain.Cell site = layout.cell(index);
            ArrayList<float[]> points = new ArrayList<>();
            if (layout.contours) {
                float reach = site.radius() * (site.core() + 1) / 2;
                for (int i = 0; i < 36; i++) {
                    double angle = i * (Math.PI / 18);
                    points.add(new float[]{clamp(site.x + (float) Math.cos(angle) * reach / 1.61245f),
                            clamp(site.y + (float) Math.sin(angle) * reach)});
                }
            } else {
                points.add(new float[]{0, 0}); points.add(new float[]{1, 0});
                points.add(new float[]{1, 1}); points.add(new float[]{0, 1});
                for (int i = 0; i < layout.count && !points.isEmpty(); i++) {
                    if (i == index) continue;
                    NoutTerrain.Cell other = layout.cell(i);
                    float nx = 5.2f * (other.x - site.x), ny = 2f * (other.y - site.y);
                    float edge = 2.6f * (other.x * other.x - site.x * site.x) + other.y * other.y - site.y * site.y
                            + (site.reach - other.reach) * .00024f;
                    ArrayList<float[]> cut = new ArrayList<>();
                    for (int k = 0; k < points.size(); k++) {
                        float[] a = points.get(k), b = points.get((k + 1) % points.size());
                        float da = nx * a[0] + ny * a[1] - edge, db = nx * b[0] + ny * b[1] - edge;
                        if (da <= 0) cut.add(a);
                        if ((da <= 0) != (db <= 0)) {
                            float t = da / (da - db);
                            cut.add(new float[]{a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])});
                        }
                    }
                    points = cut;
                }
            }
            return points.toArray(new float[0][]);
        }

        private void drawOutline(Canvas c, int index, boolean projected) {
            float[][] points = outlines[index];
            if (points == null) outlines[index] = points = buildOutline(index);
            if (points.length == 0) return;
            path.rewind();
            for (int i = 0; i < points.length; i++) {
                float[] p = points[i];
                if (projected) point(p[0], p[1], wetAt(p[0], p[1]) * ceiling(), i == 0);
                else if (i == 0) path.moveTo(flatX(p[0]), flatY(p[1]));
                else path.lineTo(flatX(p[0]), flatY(p[1]));
            }
            path.close();
            paintPath(c, editing && selectedCell == index ? PanelStyle.ACCENT : 0x739fb4a7, true);
        }

        private void plane(Canvas c, float z, int color) {
            path.rewind();
            point(0, 0, z, true); point(1, 0, z, false); point(1, 1, z, false); point(0, 1, z, false);
            path.close();
            paintPath(c, color, true);
        }

        private void axis(Canvas c, String lower, String upper) {
            float x = camera.sin < 0 ? 0 : 1, px = camera.x(0, x);
            float bottom = camera.y(0, x, 0), top = camera.y(0, x, Z_HEIGHT);
            line(c, px, bottom, px, top, PanelStyle.DIM);
            label(c, lower, Math.max(owner.dp(20), px - owner.dp(23)), bottom, PanelStyle.DIM);
            label(c, upper, Math.max(owner.dp(20), px - owner.dp(23)), top, PanelStyle.DIM);
        }

        private void point(float x, float y, float z, boolean first) {
            if (first) path.moveTo(camera.x(x, y), camera.y(x, y, z));
            else path.lineTo(camera.x(x, y), camera.y(x, y, z));
        }

        private void line(Canvas c, float x, float y, float xx, float yy, int color) {
            ink.setColor(color); ink.setStyle(Paint.Style.STROKE); ink.setStrokeWidth(owner.dp(1)); c.drawLine(x, y, xx, yy, ink);
        }
        private void paintPath(Canvas c, int color, boolean stroke) {
            ink.setColor(color); ink.setStyle(stroke ? Paint.Style.STROKE : Paint.Style.FILL);
            ink.setStrokeWidth(owner.dp(1)); c.drawPath(path, ink);
        }
        private void fill(Canvas c, int color, float x, float y, float right, float bottom) {
            ink.setColor(color); ink.setStyle(Paint.Style.FILL); c.drawRect(x, y, right, bottom, ink);
        }
        private void label(Canvas c, String text, float x, float y, int color) {
            ink.setStyle(Paint.Style.FILL); ink.setColor(color); ink.setTextAlign(Paint.Align.CENTER);
            ink.setTextSize(owner.dp(11)); c.drawText(text, x, y, ink);
        }
        private void marker(Canvas c, float px, float py, int color, int size, boolean diamond) {
            float r = owner.dp(size);
            if (diamond) {
                path.rewind(); path.moveTo(px, py - r); path.lineTo(px + r, py);
                path.lineTo(px, py + r); path.lineTo(px - r, py); path.close();
                paintPath(c, 0xff101613, false); paintPath(c, color, true);
            } else {
                ink.setColor(0xff101613); ink.setStyle(Paint.Style.FILL); c.drawCircle(px, py, r, ink);
                ink.setColor(color); ink.setStyle(Paint.Style.STROKE); ink.setStrokeWidth(owner.dp(2)); c.drawCircle(px, py, r, ink);
            }
        }

        private int nearCell(float x, float y, boolean projected) {
            int found = -1;
            double best = owner.dp(22);
            for (int i = 0; i < layout.count; i++) {
                NoutTerrain.Cell item = layout.cell(i);
                float px = projected ? camera.x(item.x, item.y) : flatX(item.x);
                float py = projected ? camera.y(item.x, item.y, wetAt(item.x, item.y) * ceiling()) : flatY(item.y);
                double distance = Math.hypot(px - x, py - y);
                if (distance < best) { best = distance; found = i; }
            }
            return found;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (camera == null) return false;
                pointer = event.getPointerId(0);
                downX = event.getX(); downY = event.getY();
                initialYaw = yaw; initialPitch = pitch;
                if (editing && (view == FX || view == SPACE && wetMap)) {
                    dragCell = nearCell(downX, downY, view == SPACE);
                    if (dragCell >= 0) {
                        selectedCell = dragCell;
                        origin = layout.cell(dragCell);
                        refreshEditor();
                    }
                } else {
                    int grip = nearGrip(downX, downY);
                    if (grip >= 0 || view != SPACE) beginHead(grip, event.getEventTime());
                }
                return true;
            }
            int p = pointer < 0 ? -1 : event.findPointerIndex(pointer);
            if (action == MotionEvent.ACTION_MOVE && p >= 0) moveTouch(event.getX(p), event.getY(p), event.getEventTime());
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                    || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == pointer) {
                finishGesture(action == MotionEvent.ACTION_CANCEL, event.getEventTime());
            }
            return true;
        }

        private int nearGrip(float x, float y) {
            int index = -1;
            float best = Float.POSITIVE_INFINITY, half = owner.dp(22);
            for (int i = 0; i < gripX.length; i++) {
                if (!gripVisible[i]) continue;
                float dx = x-gripX[i], dy = y-gripY[i];
                if (Math.abs(dx) > half || Math.abs(dy) > half) continue;
                float score = dx*dx + dy*dy;
                if (score < best || score == best && i == owner.selectedHead) { index = i; best = score; }
            }
            return index;
        }

        private void beginHead(int grip, long time) {
            dragHead = grip < 0 ? owner.selectedHead : grip;
            initialHeadX = headX(dragHead);
            initialHeadY = headY(dragHead);
            touchX = downX;
            touchY = downY;
            if (grip < 0) {
                if (owner.dragMode != NoutActivity.ANGLE) initialHeadX = fx(downX);
                if (owner.dragMode != NoutActivity.RADIUS) initialHeadY = scopePhase(fy(downY));
            } else {
                grabbedX = gripX[dragHead];
                grabbedY = gripY[dragHead];
            }
            dragX = initialHeadX;
            dragY = initialHeadY;
            owner.grab(dragHead, owner.dragMode != NoutActivity.ANGLE, owner.dragMode != NoutActivity.RADIUS, time);
            if (grip < 0) moveTouch(downX, downY, time);
            else invalidate();
        }

        private void moveTouch(float x, float y, long time) {
            if (dragHead >= 0) {
                touchX = x;
                touchY = y;
                float dx = (x-downX) / Math.max(1, getWidth()-2*left());
                float dy = (y-downY) / Math.max(1, getHeight()-top()-owner.dp(36));
                if (view == SPACE) {
                    float projectedX = (x-downX)/camera.scale, projectedY = (y-downY)/(camera.scale*camera.tilt);
                    dx = camera.cos*projectedX + camera.sin*projectedY;
                    dy = (-camera.sin*projectedX + camera.cos*projectedY) / .72f;
                } else if (view == FIELD && deckView != 0) dy *= deckView == 1 ? .54f : -.54f;
                if (owner.dragMode != NoutActivity.ANGLE) {
                    dragX = Math.max(.5f/NoutEngine.COUNT, Math.min(1-.5f/NoutEngine.COUNT, initialHeadX+dx));
                }
                if (owner.dragMode != NoutActivity.RADIUS) {
                    dragY = view == FIELD && deckView != 0 ? (float) NoutEngine.wrap(initialHeadY + dy)
                            : Math.min(Math.nextDown(1f),clamp(initialHeadY+dy));
                }
                float radius = owner.dragMode == NoutActivity.ANGLE ? -1 : dragX*NoutEngine.COUNT-.5f;
                boolean angular = owner.dragMode != NoutActivity.RADIUS;
                owner.drag(dragHead, radius, angular ? dragY : -1, angular, dragY, time);
            } else if (dragCell >= 0 && origin != null) {
                float xx = fx(x) - fx(downX), yy = fy(y) - fy(downY);
                if (view == SPACE) {
                    float across = (x - downX) / camera.scale, depth = (y - downY) / (camera.scale * camera.tilt);
                    xx = camera.cos * across + camera.sin * depth;
                    yy = (-camera.sin * across + camera.cos * depth) / .72f;
                }
                changeLayout(layout.withCell(dragCell, origin.move(origin.x + xx, origin.y + yy)), false);
            } else if (view == SPACE) {
                yaw = initialYaw + (x - downX) * .006f;
                pitch = Math.max(.32f, Math.min(1.32f, initialPitch + (y - downY) * .006f));
            }
            invalidate();
        }

        void finishGesture(boolean cancel, long time) {
            if (pointer < 0) return;
            if (dragHead >= 0) owner.release(dragHead, cancel, time);
            if (dragCell >= 0) saveLayout();
            pointer = dragCell = dragHead = -1;
            origin = null;
            invalidate();
        }
    }

    private void showStatus(String text) {
        if (!text.contentEquals(status.getText())) status.setText(text);
    }

    void redraw() { surface.invalidate(); refreshBlendReadout(); }
}
