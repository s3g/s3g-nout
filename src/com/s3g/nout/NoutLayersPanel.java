package com.s3g.nout;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;

/** Layers effect control and its project-scoped motion take. */
final class NoutLayersPanel extends LinearLayout {
    static final String FX_ZONES = "FX Zones";
    private static final String X = "layersX", Y = "layersY", TRACK_X = "layersTrackX", TRACK_Y = "layersTrackY";
    private static final String DURATION = "layersDuration", PLAY = "layersPlay";
    private static final String FIELD_X = "layersFieldX", FIELD_Y = "layersFieldY",
            FIELD_INFLUENCE = "layersFieldInfluence", FIELD_PALETTE = "layersFieldPalette";
    private static final String VOLUME = "fxVolume", Z = "layersZ", TRACK_Z = "layersTrackZ";
    private static final String SITE_X = "volumeSiteX", SITE_Y = "volumeSiteY", SITE_Z = "volumeSiteZ",
            SITE_INFLUENCE = "volumeSiteInfluence";
    private enum RecordInput { WAITING, TOUCH, STICK, DEPTH }
    private static final class Mix {
        final float x, y, z;
        final NoutLayerMotion.Take take;
        final boolean playing;

        Mix(float x, float y, float z, NoutLayerMotion.Take take, boolean playing) {
            this.z = z;
            this.x = x;
            this.y = y;
            this.take = take;
            this.playing = playing;
        }
    }
    private final NoutActivity owner;
    private final SharedPreferences prefs;
    private final NoutLayerEffects effects;
    private final Button record, loop, clear;
    private final Button[] headButtons;
    private final Mix[] mixes;
    private Button editField, fieldMode;
    private LinearLayout depthControls;
    private NoutSlider depth;
    private TextView depthLabel, xyLabel;
    private final float[] volumePoint = new float[2];
    private final Runnable volumeChanged;
    private boolean volume, depthTracking;
    private NoutLayerVolume.Layout volumeLayout = NoutLayerVolume.DEFAULT;
    private LinearLayout fieldTools;
    private NoutSlider influence;
    private TextView influenceLabel;
    private NoutDropdown palettePicker;
    private final Pad pad;
    private final List<Pad> pads = new ArrayList<>();
    private final String[] cornerNames = new String[NoutLayerField.COUNT];
    private final String[] fieldLabels = new String[NoutLayerPatch.COUNT];
    private final float[] controllerPoint = new float[2];
    private float x, y, z = .5f;
    private int mixHead;
    private boolean controllerMoving;
    private float controllerBeforeX, controllerBeforeY, controllerBeforeZ;
    private boolean armed, playing, visible;
    private NoutLayerMotion recorder;
    private RecordInput recordInput;
    private NoutLayerMotion.Take take;
    private NoutLayerField.Layout fieldLayout = NoutLayerField.DEFAULT;
    private int fieldPalette, selectedSite;
    private boolean fieldEditing, fieldDragging, influenceTracking;

    NoutLayersPanel(NoutActivity owner, SharedPreferences prefs, LinearLayout sends, Runnable edit, Runnable volumeChanged) {
        super(owner);
        this.owner = owner;
        this.prefs = prefs;
        this.volumeChanged = volumeChanged;
        volume = owner.thorBuild() && prefs.getBoolean(VOLUME, false);
        effects = owner.audio.engine.layers();
        boolean thor = owner.thorBuild();
        mixes = new Mix[thor ? NoutEngine.COUNT : 1];
        headButtons = new Button[thor ? NoutEngine.COUNT : 0];
        setOrientation(VERTICAL);
        if (sends != null) {
            owner.addSectionHeading(this, "SENDS");
            addView(sends);
        }
        if (thor) {
            LinearLayout heads = owner.row();
            for (int head = 0; head < headButtons.length; head++) {
                final int target = head;
                headButtons[head] = owner.selectionButton("H" + (head + 1), () -> owner.selectHead(target));
                owner.distribute(heads, headButtons[head]);
            }
            addView(heads);
        }
        owner.addSectionHeading(this, thor ? "ZONE MOTION" : "LAYER MOTION");
        LinearLayout controls = owner.row();
        record = owner.button("Rec", () -> {
            if (owner.thorBuild()) {
                long time = SystemClock.uptimeMillis();
                if (recorder == null) startRecording(time);
                else finishRecording(time, true);
            } else {
                if (recorder == null) armed = !armed;
                refresh();
            }
        });
        loop = owner.button("Loop off", () -> {
            if (take == null || recorder != null) return;
            if (playing) holdCurrentPosition();
            playing = !playing;
            saveAndPublish();
        });
        clear = owner.button("Clear", () -> {
            if (recorder != null) return;
            if (playing) holdCurrentPosition();
            playing = armed = false;
            take = null;
            saveAndPublish();
        });
        owner.distribute(controls, record);
        owner.distribute(controls, loop);
        owner.distribute(controls, clear);
        owner.distribute(controls, owner.button("Edit FX", edit));
        if (owner.thorBuild()) {
            editField = owner.button("Edit Field", () -> setFieldEditing(!fieldEditing));
            owner.distribute(controls, editField);
        }
        addView(controls);
        if (owner.thorBuild()) {
            buildVolumeControls();
            buildFieldTools();
        }
        int margin = owner.dp(8);
        int topMargin = owner.dp(15);
        FrameLayout region = new FrameLayout(owner);
        region.setPadding(margin, topMargin, margin, margin);
        region.setMinimumHeight(owner.dp(132) + topMargin + margin);
        pad = new Pad(owner, false);
        if (!owner.thorBuild()) {
            region.addView(pad, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            addView(region, new LayoutParams(-1, 0, 1));
        }
        readSaved();
        for (int head = 0; head < mixes.length; head++) publishMix(head);
        loadMix(thor ? owner.selectedHead : 0);
    }

    void updateCorners(NoutLayerPatch.Corner[] corners) {
        for (int i = 0; i < corners.length; i++) {
            String name = corners[i].effect.label;
            if (i < cornerNames.length) cornerNames[i] = name;
            fieldLabels[i] = NoutActivity.slotName(i) + " · " + name;
        }
        if (influence != null) refreshInfluence();
        pad.describe();
        for (Pad candidate : pads) candidate.describe();
        invalidatePads();
    }

    int fieldMarkerColor(int site) {
        return volume ? NoutLayerVolumeDrawing.color(fieldPalette, site) : NoutLayerFieldDrawing.markerColor(fieldPalette, site);
    }

    boolean volume() { return volume; }

    private void buildVolumeControls() {
        LinearLayout row = owner.row();
        row.setPadding(0, owner.dp(5), 0, 0);
        fieldMode = owner.button("Plane", this::changeVolume);
        row.addView(fieldMode, new LayoutParams(owner.dp(106), owner.dp(40)));
        depthControls = owner.row();
        LayoutParams width = new LayoutParams(0, owner.dp(40), 1);
        width.leftMargin = owner.dp(8);
        row.addView(depthControls, width);
        depthLabel = owner.label("Depth", 12, NoutActivity.MUTED);
        depthControls.addView(depthLabel, new LayoutParams(owner.dp(93), -1));
        depth = new NoutSlider(owner);
        depth.setContentDescription("FX depth");
        depth.setMax(100);
        depth.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                if (fieldEditing) {
                    if (fieldDragging) return;
                    assignVolumeLayout(volumeLayout.moved(selectedSite, volumeLayout.x(selectedSite),
                            volumeLayout.y(selectedSite), value / 100f));
                    if (!depthTracking) saveFieldLayout();
                } else {
                    if (playing) {
                        holdCurrentPosition();
                        playing = false;
                    }
                    z = value / 100f;
                    long time = SystemClock.uptimeMillis();
                    if (recorder != null) {
                        if (recordInput == RecordInput.WAITING) recordInput = RecordInput.DEPTH;
                        recorder.write(time, x, y, z);
                    }
                    if (depthTracking) publishPosition();
                    else saveAndPublish();
                }
                updateDepth();
                invalidatePads();
            }

            @Override public void onStartTrackingTouch(SeekBar bar) { depthTracking = true; }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                depthTracking = false;
                if (fieldEditing) saveFieldLayout();
                else saveAndPublish();
            }
        });
        depthControls.addView(depth, new LayoutParams(0, -1, 1));
        xyLabel = owner.label("", 12, NoutActivity.MUTED);
        xyLabel.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        depthControls.addView(xyLabel, new LayoutParams(owner.dp(104), -1));
        addView(row);
    }

    private void changeVolume() {
        if (recorder != null) return;
        for (Pad candidate : pads) {
            candidate.finish(SystemClock.uptimeMillis(), true);
            candidate.finishFieldDrag(true);
        }
        if (fieldEditing) setFieldEditing(false);
        selectedSite = 0;
        volume = !volume;
        prefs.edit().putBoolean(VOLUME, volume).apply();
        readSaved();
        for (int head = 0; head < mixes.length; head++) publishMix(head);
        loadMix(mixHead);
        volumeChanged.run();
    }

    private void updateDepth() {
        if (depth == null) return;
        depthControls.setVisibility(volume ? VISIBLE : GONE);
        fieldMode.setText(volume ? "Volume" : "Plane");
        fieldMode.setContentDescription(volume ? "FX field Volume" : "FX field Plane");
        fieldMode.setEnabled(recorder == null);
        if (!volume) return;
        float shown = fieldEditing ? volumeLayout.z(selectedSite) : playing ? effects.shownZ(mixHead) : z;
        int percent = Math.round(shown * 100);
        depthLabel.setText("DEPTH " + percent);
        if (fieldEditing) {
            volumePoint[0] = volumeLayout.x(selectedSite);
            volumePoint[1] = volumeLayout.y(selectedSite);
        } else {
            NoutLayerVolume.position(playing ? effects.shownX(mixHead) : x,
                    playing ? effects.shownY(mixHead) : y, shown, volumePoint);
        }
        xyLabel.setText("X " + Math.round(volumePoint[0] * 100) + "  Y " + Math.round(volumePoint[1] * 100));
        if (!depthTracking) depth.setProgress(percent);
    }

    View thorPad(Context context, boolean tilted) {
        Pad companion = new Pad(context, true);
        companion.setTilt(tilted);
        companion.describe();
        return companion;
    }

    void setTilt(boolean tilted) {
        for (Pad candidate : pads) candidate.setTilt(tilted);
    }

    void selectHead(int head) {
        if (mixes.length == 1 || head == mixHead) return;
        long now = SystemClock.uptimeMillis();
        for (Pad candidate : pads) candidate.finish(now, true);
        if (recorder != null) finishRecording(now, true);
        else if (controllerMoving) controllerCommit();
        controllerMoving = false;
        loadMix(head);
    }

    void controllerMove(float dx, float dy, long time) {
        controllerMoving = true;
        if (owner.thorBuild()) {
            NoutLayerField.toSurface(x, y, controllerPoint);
            NoutLayerField.fromSurface(controllerPoint[0] + dx * .9f, controllerPoint[1] + dy * .9f,
                    controllerPoint);
            x = unit(controllerPoint[0]);
            y = unit(controllerPoint[1]);
        } else {
            x = unit(x + dx);
            y = unit(y + dy);
        }
        if (recorder != null) {
            if (recordInput == RecordInput.WAITING) recordInput = RecordInput.STICK;
            recorder.write(time, x, y, z);
        }
        publishPosition();
        invalidatePads();
    }

    void controllerBeginMove() {
        if (!playing) return;
        holdCurrentPosition();
        playing = false;
        saveAndPublish();
    }

    void controllerCommit() {
        controllerMoving = false;
        saveAndPublish();
    }

    private void startRecording(long time) {
        if (playing) {
            holdCurrentPosition();
            playing = false;
            saveAndPublish();
        }
        controllerBeforeX = x;
        controllerBeforeY = y;
        controllerBeforeZ = z;
        armed = false;
        recorder = new NoutLayerMotion(time);
        recordInput = RecordInput.WAITING;
        recorder.write(time, x, y, z);
        refresh();
    }

    private void finishRecording(long time, boolean keep) {
        if (recorder == null) return;
        NoutLayerMotion.Take captured = keep ? recorder.finish(time) : null;
        if (captured != null) {
            take = captured;
            playing = true;
        } else if (!keep) {
            x = controllerBeforeX;
            y = controllerBeforeY;
            z = controllerBeforeZ;
        }
        armed = false;
        recorder = null;
        recordInput = null;
        saveAndPublish();
    }

    void cancelControllerRecording(long time) {
        if (recorder != null && recordInput != RecordInput.TOUCH) finishRecording(time, false);
    }

    boolean controllerCenter() {
        if (recorder != null) return false;
        playing = false;
        x = y = z = .5f;
        saveAndPublish();
        return true;
    }

    void show(boolean shown) {
        visible = shown;
        owner.audio.command(() -> effects.show(shown));
        if (!shown && fieldEditing) setFieldEditing(false);
        if (shown) invalidatePads();
    }

    void refreshPosition() { if (playing) { updateDepth(); invalidatePads(); } }

    private void readSaved() {
        Mix fallback = readMix(volume ? "Volume" : "");
        for (int head = 0; head < mixes.length; head++) {
            String key = mixKey(head);
            mixes[head] = mixes.length > 1 && prefs.contains(X + key) ? readMix(key) : fallback;
        }
        if (owner.thorBuild()) {
            float[] xs = new float[NoutLayerField.COUNT], ys = new float[NoutLayerField.COUNT];
            int[] values = new int[NoutLayerField.COUNT];
            for (int site = 0; site < xs.length; site++) {
                xs[site] = prefs.getFloat(FIELD_X + site, NoutLayerField.DEFAULT.x(site));
                ys[site] = prefs.getFloat(FIELD_Y + site, NoutLayerField.DEFAULT.y(site));
                values[site] = prefs.getInt(FIELD_INFLUENCE + site, 0);
            }
            assignFieldLayout(NoutLayerField.restore(xs, ys, values));
            float[][] axes = new float[3][NoutLayerVolume.COUNT];
            int[] influence = new int[NoutLayerVolume.COUNT];
            for (int site = 0; site < NoutLayerVolume.COUNT; site++) {
                axes[0][site] = prefs.getFloat(SITE_X + site, NoutLayerVolume.DEFAULT.x(site));
                axes[1][site] = prefs.getFloat(SITE_Y + site, NoutLayerVolume.DEFAULT.y(site));
                axes[2][site] = prefs.getFloat(SITE_Z + site, NoutLayerVolume.DEFAULT.z(site));
                influence[site] = prefs.getInt(SITE_INFLUENCE + site, 0);
            }
            volumeLayout = NoutLayerVolume.restore(axes, influence);
            NoutLayerVolume.Layout active = volume ? volumeLayout : null;
            owner.audio.command(() -> effects.setVolumeLayout(active));
        }
    }

    private Mix readMix(String suffix) {
        float home = volume ? .5f : 0;
        float storedX = unit(prefs.getFloat(X + suffix, home)), storedY = unit(prefs.getFloat(Y + suffix, home));
        float storedZ = unit(prefs.getFloat(Z + suffix, .5f));
        int duration = prefs.getInt(DURATION + suffix, 0);
        if (duration < NoutMotionTake.MIN_MS || duration > NoutMotionTake.MAX_MS) {
            return new Mix(storedX, storedY, storedZ, null, false);
        }
        try {
            float[] tx = owner.readMotionTrack(TRACK_X + suffix, 1), ty = owner.readMotionTrack(TRACK_Y + suffix, 1);
            if (tx != null && ty != null && tx.length == ty.length) {
                float[] tz = volume ? owner.readMotionTrack(TRACK_Z + suffix, 1) : null;
                if (tz != null && tz.length != tx.length) tz = null;
                return new Mix(storedX, storedY, storedZ, new NoutLayerMotion.Take(duration, tx, ty, tz),
                        prefs.getBoolean(PLAY + suffix, true));
            }
        } catch (JSONException invalid) { /* An incomplete take leaves the static position active. */ }
        return new Mix(storedX, storedY, storedZ, null, false);
    }

    private void loadMix(int head) {
        mixHead = head;
        Mix mix = mixes[head];
        x = mix.x;
        y = mix.y;
        z = mix.z;
        take = mix.take;
        playing = mix.playing;
        updateTraces();
        refresh();
    }

    private void buildFieldTools() {
        fieldTools = owner.column();
        fieldTools.setPadding(0, owner.dp(5), 0, 0);
        influenceLabel = owner.label("", 12, NoutActivity.INK);
        fieldTools.addView(influenceLabel);
        LinearLayout options = owner.row();
        fieldTools.addView(options);
        influence = new NoutSlider(owner);
        influence.setMax(2 * NoutLayerField.INFLUENCE_LIMIT);
        influence.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                if (volume) assignVolumeLayout(volumeLayout.weighted(selectedSite, value - NoutLayerField.INFLUENCE_LIMIT));
                else assignFieldLayout(fieldLayout.weighted(selectedSite, value - NoutLayerField.INFLUENCE_LIMIT));
                refreshInfluence();
                if (!influenceTracking) saveFieldLayout();
            }

            @Override public void onStartTrackingTouch(SeekBar bar) { influenceTracking = true; }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                influenceTracking = false;
                saveFieldLayout();
            }
        });
        options.addView(influence, new LayoutParams(0, owner.dp(40), 1));
        fieldPalette = Math.max(0, Math.min(NoutLayerFieldDrawing.PALETTE_NAMES.length - 1,
                prefs.getInt(FIELD_PALETTE, 0)));
        palettePicker = new NoutDropdown(owner, FX_ZONES + " palette", NoutLayerFieldDrawing.PALETTE_NAMES,
                index -> {
                    fieldPalette = index;
                    prefs.edit().putInt(FIELD_PALETTE, index).apply();
                    palettePicker.set(index);
                    invalidatePads();
                });
        palettePicker.set(fieldPalette);
        options.addView(palettePicker.button, new LayoutParams(owner.dp(114), owner.dp(40)));
        Button reset = owner.button("Reset", () -> {
            finishFieldDrags(false);
            if (volume) assignVolumeLayout(NoutLayerVolume.DEFAULT);
            else assignFieldLayout(NoutLayerField.DEFAULT);
            saveFieldLayout();
            refreshInfluence();
        });
        reset.setContentDescription("Reset all zone points and influence");
        LayoutParams resetPosition = new LayoutParams(owner.dp(51), owner.dp(40));
        resetPosition.leftMargin = owner.dp(5);
        options.addView(reset, resetPosition);
        addView(fieldTools);
        fieldTools.setVisibility(GONE);
    }

    private void setFieldEditing(boolean editing) {
        if (!editing) {
            finishFieldDrags(true);
            if (influenceTracking || depthTracking) saveFieldLayout();
            influenceTracking = depthTracking = false;
        }
        fieldEditing = editing;
        fieldTools.setVisibility(editing ? VISIBLE : GONE);
        editField.setText(editing ? "Done" : "Edit Field");
        owner.shade(editField, editing, NoutActivity.ACTIVE);
        if (editing) refreshInfluence();
        updateDepth();
        for (Pad candidate : pads) candidate.describe();
        invalidatePads();
    }

    private void finishFieldDrags(boolean keep) {
        for (Pad candidate : pads) candidate.finishFieldDrag(keep);
    }

    private void refreshInfluence() {
        int value = volume ? volumeLayout.influence(selectedSite) : fieldLayout.influence(selectedSite);
        String label = fieldLabels[selectedSite];
        if (label == null) label = "Zone " + NoutActivity.slotName(selectedSite);
        String text = label + " · Influence " + (value > 0 ? "+" : "") + value + "%";
        influenceLabel.setText(text);
        influence.setContentDescription(text);
        influence.setProgress(value + NoutLayerField.INFLUENCE_LIMIT);
    }

    private void assignFieldLayout(NoutLayerField.Layout layout) {
        if (fieldLayout == layout) return;
        fieldLayout = layout;
        owner.audio.command(() -> effects.setFieldLayout(layout));
        invalidatePads();
    }

    private void assignVolumeLayout(NoutLayerVolume.Layout layout) {
        if (volumeLayout == layout) return;
        volumeLayout = layout;
        owner.audio.command(() -> effects.setVolumeLayout(layout));
        invalidatePads();
    }

    private void saveFieldLayout() {
        SharedPreferences.Editor editor = prefs.edit();
        if (volume) {
            for (int site = 0; site < NoutLayerVolume.COUNT; site++) {
                editor.putFloat(SITE_X + site, volumeLayout.x(site)).putFloat(SITE_Y + site, volumeLayout.y(site))
                        .putFloat(SITE_Z + site, volumeLayout.z(site)).putInt(SITE_INFLUENCE + site, volumeLayout.influence(site));
            }
            editor.apply();
            return;
        }
        for (int site = 0; site < NoutLayerField.COUNT; site++) {
            editor.putFloat(FIELD_X + site, fieldLayout.x(site))
                    .putFloat(FIELD_Y + site, fieldLayout.y(site))
                    .putInt(FIELD_INFLUENCE + site, fieldLayout.influence(site));
        }
        editor.apply();
    }

    private void holdCurrentPosition() {
        x = effects.shownX(mixHead);
        y = effects.shownY(mixHead);
        z = effects.shownZ(mixHead);
    }

    private String mixKey(int head) {
        return (volume ? "Volume" : "") + (mixes.length == 1 ? "" : Integer.toString(head));
    }

    private void saveAndPublish() {
        String suffix = mixKey(mixHead);
        SharedPreferences.Editor editor = prefs.edit().putFloat(X + suffix, x).putFloat(Y + suffix, y)
                .putBoolean(PLAY + suffix, playing);
        if (volume) editor.putFloat(Z + suffix, z);
        try {
            if (take == null) editor.remove(DURATION + suffix);
            else editor.putInt(DURATION + suffix, take.milliseconds);
            NoutActivity.writeMotionTrack(editor, TRACK_X + suffix, take == null ? null : take.x);
            NoutActivity.writeMotionTrack(editor, TRACK_Y + suffix, take == null ? null : take.y);
            if (volume) NoutActivity.writeMotionTrack(editor, TRACK_Z + suffix, take == null ? null : take.z);
        } catch (JSONException invalid) { return; }
        editor.apply();
        publish();
    }

    private void publish() {
        mixes[mixHead] = new Mix(x, y, z, take, playing);
        publishMix(mixHead);
        updateTraces();
        refresh();
    }

    private void publishMix(int head) {
        Mix mix = mixes[head];
        owner.audio.command(() -> {
            effects.setMotion(head, mix.take, mix.playing);
            effects.move(head, mix.x, mix.y, mix.z, false);
        });
    }

    private void publishPosition() {
        int head = mixHead;
        float px = x, py = y, pz = z;
        owner.audio.command(() -> effects.move(head, px, py, pz, true));
    }

    private void refresh() {
        updateDepth();
        for (int head = 0; head < headButtons.length; head++) {
            owner.tab(headButtons[head], head == mixHead, NoutDeck.COLORS[head]);
        }
        String motion = owner.thorBuild() ? "zone motion" : "layer motion";
        record.setEnabled(recorder == null || owner.thorBuild());
        record.setText(recorder != null ? owner.thorBuild() ? "Stop rec" : "Recording" : armed ? "Armed" : "Rec");
        record.setContentDescription(recorder != null ? "Stop " + motion + " recording"
                : armed ? "Disarm " + motion + " recording" : "Record " + motion);
        loop.setEnabled(take != null && recorder == null);
        loop.setText(playing ? "Loop on" : "Loop off");
        loop.setContentDescription((playing ? "Pause " : "Play ") + motion);
        clear.setEnabled(take != null && recorder == null);
        clear.setContentDescription("Clear " + motion);
        owner.shade(record, armed || recorder != null && owner.thorBuild(), NoutActivity.RECORD);
        owner.shade(loop, playing, NoutActivity.ACTIVE);
        owner.shade(clear, false, NoutActivity.ACTIVE);
        invalidatePads();
    }

    private void invalidatePads() {
        for (Pad candidate : new ArrayList<>(pads)) candidate.invalidate();
    }

    private void updateTraces() {
        for (Pad candidate : new ArrayList<>(pads)) candidate.updateTrace();
    }

    private static float unit(float value) {
        return Float.isFinite(value) ? Math.max(0, Math.min(1, value)) : 0;
    }

    private final class Pad extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path trace = new Path();
        private final int inset;
        private final boolean companion;
        private final NoutLayerFieldDrawing field;
        private final NoutLayerVolumeDrawing volumeField;
        private final float[] volumeHeads = new float[NoutEngine.COUNT * 3];
        private final float[] point = new float[2];
        private final float[] headPositions = new float[NoutEngine.COUNT * 2];
        private int pointer = -1;
        private float beforeX, beforeY;
        private int fieldPointer = -1, dragSite;
        private float dragStartX, dragStartY;
        private NoutLayerField.Layout beforeDrag;
        private NoutLayerVolume.Layout volumeBeforeDrag;

        Pad(Context context, boolean companion) {
            super(context);
            this.companion = companion;
            inset = owner.dp(12);
            float density = getResources().getDisplayMetrics().density;
            field = companion ? new NoutLayerFieldDrawing(density) : null;
            volumeField = companion ? new NoutLayerVolumeDrawing(density) : null;
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(owner.dp(13));
            setClickable(true);
            if (companion) {
                setFocusable(false);
                setDefaultFocusHighlightEnabled(false);
                setSoundEffectsEnabled(false);
            }
        }

        void setTilt(boolean tilted) {
            if (field == null) return;
            finishFieldDrag(true);
            finish(SystemClock.uptimeMillis(), true);
            field.setTilt(tilted);
            volumeField.setTilt(tilted);
            invalidate();
        }

        void describe() {
            if (companion) {
                setContentDescription(fieldEditing ? "Edit FX Zones. Drag a zone point to reposition it."
                        : FX_ZONES + " field");
                return;
            }
            setContentDescription("Layers XY pad. Top left " + cornerNames[0] + ", top right " + cornerNames[1]
                    + ", bottom left " + cornerNames[2] + ", bottom right " + cornerNames[3] + ".");
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (!pads.contains(this)) pads.add(this);
            updateTrace();
        }

        @Override protected void onDetachedFromWindow() {
            if (fieldPointer >= 0) {
                fieldDragging = false;
                influence.setEnabled(true);
                depth.setEnabled(true);
                fieldPointer = -1;
                beforeDrag = null;
                volumeBeforeDrag = null;
            }
            pads.remove(this);
            super.onDetachedFromWindow();
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED
                    ? owner.dp(132) : MeasureSpec.getSize(heightSpec);
            int edge = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? height : Math.min(width, height);
            setMeasuredDimension(edge, edge);
        }

        @Override protected void onDraw(Canvas canvas) {
            int edge = getWidth();
            if (edge <= inset * 2) return;
            float displayX = playing && pointer < 0 ? effects.shownX(mixHead) : x;
            float displayY = playing && pointer < 0 ? effects.shownY(mixHead) : y;
            if (field != null && volume) {
                float depth = displayDepth();
                for (int head = 0; head < mixes.length; head++) {
                    Mix mix = mixes[head];
                    volumeHeads[head * 3] = head == mixHead ? displayX : mix.playing ? effects.shownX(head) : mix.x;
                    volumeHeads[head * 3 + 1] = head == mixHead ? displayY : mix.playing ? effects.shownY(head) : mix.y;
                    volumeHeads[head * 3 + 2] = head == mixHead ? depth : mix.playing ? effects.shownZ(head) : mix.z;
                }
                volumeField.draw(canvas, volumeLayout, fieldPalette, fieldLabels,
                        fieldEditing ? volumeLayout.z(selectedSite) : depth, volumeHeads, mixHead,
                        fieldEditing ? selectedSite : -1, recorder != null, take);
                animateMotion();
                return;
            }
            if (field != null) {
                for (int head = 0; head < mixes.length; head++) {
                    headPositions[head * 2] = effects.shownX(head);
                    headPositions[head * 2 + 1] = effects.shownY(head);
                }
                field.draw(canvas, fieldLayout, fieldPalette, fieldLabels, displayX, displayY,
                        take == null ? null : trace, recorder != null, fieldEditing ? selectedSite : -1,
                        mixHead, headPositions);
                animateMotion();
                return;
            }
            paint.setColor(0xff101719);
            canvas.drawRect(0, 0, edge, edge, paint);
            paint.setColor(0xff3b5056);
            paint.setStrokeWidth(owner.dp(1));
            canvas.drawLine(edge * .5f, 1, edge * .5f, edge - 1, paint);
            canvas.drawLine(1, edge * .5f, edge - 1, edge * .5f, paint);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawRect(1, 1, edge - 1, edge - 1, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(NoutActivity.INK);
            float size = owner.dp(13);
            paint.setTextSize(size);
            float maximum = 0;
            for (String corner : cornerNames) maximum = Math.max(maximum, paint.measureText(corner));
            if (maximum > edge * .5f - inset * 1.5f) paint.setTextSize(size * (edge * .5f - inset * 1.5f) / maximum);
            paint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText(cornerNames[0], inset, inset * 2f, paint);
            canvas.drawText(cornerNames[2], inset, edge - inset, paint);
            paint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText(cornerNames[1], edge - inset, inset * 2f, paint);
            canvas.drawText(cornerNames[3], edge - inset, edge - inset, paint);
            if (take != null) {
                paint.setColor(0x65b1f4da);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawPath(trace, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            float px = position(displayX);
            float py = position(displayY);
            int radius = owner.dp(4);
            paint.setColor(recorder == null ? NoutActivity.ACTIVE : NoutActivity.RECORD);
            canvas.drawRect(px - radius, py - radius, px + radius, py + radius, paint);
            animateMotion();
        }

        private void animateMotion() {
            boolean moving = playing;
            if (companion) for (Mix mix : mixes) moving |= mix.playing;
            if ((visible || companion) && moving && owner.audio.playing) {
                postInvalidateDelayed(owner.visualFrameMs());
            }
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            if (field != null) {
                field.layout(width);
                volumeField.layout(width);
            }
            updateTrace();
        }

        void updateTrace() {
            trace.rewind();
            if (take == null) return;
            for (int i = 0; i < take.x.length; i++) {
                if (field != null) field.position(take.x[i], take.y[i], point);
                else {
                    point[0] = position(take.x[i]);
                    point[1] = position(take.y[i]);
                }
                if (i == 0) trace.moveTo(point[0], point[1]);
                else trace.lineTo(point[0], point[1]);
            }
        }

        private float position(float axis) { return inset + axis * (getWidth() - 2 * inset); }

        private float displayDepth() { return playing && pointer < 0 ? effects.shownZ(mixHead) : z; }

        private boolean touch(float x, float y) {
            return volume ? volumeField.touch(x, y, displayDepth(), point) : field.touch(x, y, point);
        }

        private void move(MotionEvent event, int index) {
            if (field != null) {
                touch(event.getX(index), event.getY(index));
                x = unit(point[0]);
                y = unit(point[1]);
            } else {
                float extent = Math.max(1, getWidth() - 2f * inset);
                x = unit((event.getX(index) - inset) / extent);
                y = unit((event.getY(index) - inset) / extent);
            }
            if (recorder != null) recorder.write(event.getEventTime(), x, y, z);
            if (volume) updateDepth();
            publishPosition();
            invalidatePads();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (field != null && (fieldPointer >= 0 || fieldEditing && pointer < 0)) return editPoint(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (field != null && !touch(event.getX(), event.getY())) return false;
                owner.controllerLayersTouched();
                if (playing) {
                    holdCurrentPosition();
                    playing = false;
                    saveAndPublish();
                }
                pointer = event.getPointerId(0);
                beforeX = x;
                beforeY = y;
                getParent().requestDisallowInterceptTouchEvent(true);
                if (armed) {
                    startRecording(event.getEventTime());
                }
                if (recordInput == RecordInput.WAITING) recordInput = RecordInput.TOUCH;
                move(event, 0);
                return true;
            }
            int index = event.findPointerIndex(pointer);
            if (action == MotionEvent.ACTION_MOVE && index >= 0) move(event, index);
            if (action == MotionEvent.ACTION_CANCEL) finish(event.getEventTime(), false);
            else if (index >= 0 && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                    && event.getActionIndex() == index) {
                move(event, index);
                finish(event.getEventTime(), true);
                performClick();
            }
            return true;
        }

        private boolean editPoint(MotionEvent event) {
            float size = getWidth();
            if (size <= 0) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                float x = event.getX(), y = event.getY();
                boolean inside = touch(x, y);
                if (influenceTracking || depthTracking || fieldDragging) return inside;
                float radius = owner.dp(25);
                float nearest = radius * radius;
                dragSite = -1;
                int count = volume ? NoutLayerVolume.COUNT : NoutLayerField.COUNT;
                for (int site = 0; site < count; site++) {
                    if (volume) volumeField.sitePosition(volumeLayout, site, point);
                    else field.sitePosition(fieldLayout, site, point);
                    float dx = point[0] - x, dy = point[1] - y;
                    float distance = dx * dx + dy * dy;
                    if (distance < nearest) {
                        nearest = distance;
                        dragSite = site;
                    }
                }
                if (dragSite < 0) return inside;
                if (volume) volumeField.siteDragPosition(x, y, volumeLayout.z(dragSite), point);
                else field.siteDragPosition(x, y, point);
                selectedSite = dragSite;
                fieldPointer = event.getPointerId(0);
                fieldDragging = true;
                influence.setEnabled(false);
                depth.setEnabled(false);
                beforeDrag = fieldLayout;
                volumeBeforeDrag = volumeLayout;
                dragStartX = point[0];
                dragStartY = point[1];
                getParent().requestDisallowInterceptTouchEvent(true);
                refreshInfluence();
                updateDepth();
                invalidatePads();
                return true;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                finishFieldDrag(false);
                return true;
            }
            int index = event.findPointerIndex(fieldPointer);
            if (index < 0) return true;
            boolean up = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                    && event.getActionIndex() == index;
            if (action == MotionEvent.ACTION_MOVE || up) {
                if (volume) {
                    float z = volumeBeforeDrag.z(dragSite);
                    volumeField.siteDragPosition(event.getX(index), event.getY(index), z, point);
                    float x = volumeBeforeDrag.x(dragSite) + (point[0] - dragStartX);
                    float y = volumeBeforeDrag.y(dragSite) + (point[1] - dragStartY);
                    assignVolumeLayout(volumeLayout.moved(dragSite, x, y, z));
                    updateDepth();
                } else {
                    field.siteDragPosition(event.getX(index), event.getY(index), point);
                    float x = beforeDrag.x(dragSite) + (point[0] - dragStartX);
                    float y = beforeDrag.y(dragSite) + (point[1] - dragStartY);
                    assignFieldLayout(fieldLayout.moved(dragSite, x, y));
                }
            }
            if (up) finishFieldDrag(true);
            return true;
        }

        private void finishFieldDrag(boolean keep) {
            if (fieldPointer < 0) return;
            fieldPointer = -1;
            fieldDragging = false;
            influence.setEnabled(true);
            depth.setEnabled(true);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (keep) {
                if (volume ? volumeBeforeDrag != volumeLayout : beforeDrag != fieldLayout) saveFieldLayout();
            } else {
                if (volume) assignVolumeLayout(volumeBeforeDrag);
                else assignFieldLayout(beforeDrag);
                refreshInfluence();
                updateDepth();
            }
            beforeDrag = null;
            volumeBeforeDrag = null;
        }

        private void finish(long time, boolean keep) {
            if (pointer < 0) return;
            pointer = -1;
            getParent().requestDisallowInterceptTouchEvent(false);
            if (recordInput == RecordInput.TOUCH) {
                finishRecording(time, keep);
                return;
            }
            if (keep) saveAndPublish();
            else {
                x = beforeX;
                y = beforeY;
                publish();
            }
        }

        @Override public boolean performClick() { return super.performClick(); }
    }
}
