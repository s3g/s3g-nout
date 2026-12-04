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
    private enum RecordInput { WAITING, TOUCH, STICK }
    private static final class Mix {
        final float x, y;
        final NoutLayerMotion.Take take;
        final boolean playing;

        Mix(float x, float y, NoutLayerMotion.Take take, boolean playing) {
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
    private Button editField;
    private LinearLayout fieldTools;
    private NoutSlider influence;
    private TextView influenceLabel;
    private NoutDropdown palettePicker;
    private final Pad pad;
    private final List<Pad> pads = new ArrayList<>();
    private final String[] cornerNames = new String[NoutLayerPatch.COUNT];
    private final String[] fieldLabels = new String[NoutLayerPatch.COUNT];
    private final float[] controllerPoint = new float[2];
    private float x, y;
    private int mixHead;
    private boolean controllerMoving;
    private float controllerBeforeX, controllerBeforeY;
    private boolean armed, playing, visible;
    private NoutLayerMotion recorder;
    private RecordInput recordInput;
    private NoutLayerMotion.Take take;
    private NoutLayerField.Layout fieldLayout = NoutLayerField.DEFAULT;
    private int fieldPalette, selectedSite;
    private boolean fieldEditing, fieldDragging, influenceTracking;

    NoutLayersPanel(NoutActivity owner, SharedPreferences prefs, LinearLayout sends, Runnable edit) {
        super(owner);
        this.owner = owner;
        this.prefs = prefs;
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
        if (owner.thorBuild()) buildFieldTools();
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
            cornerNames[i] = corners[i].effect.label;
            fieldLabels[i] = NoutActivity.slotName(i) + " · " + cornerNames[i];
        }
        if (influence != null) refreshInfluence();
        pad.describe();
        for (Pad candidate : pads) candidate.describe();
        invalidatePads();
    }

    int fieldMarkerColor(int site) {
        return NoutLayerFieldDrawing.markerColor(fieldPalette, site);
    }

    View thorPad(Context context) {
        Pad companion = new Pad(context, true);
        companion.describe();
        return companion;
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
            recorder.write(time, x, y);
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
        armed = false;
        recorder = new NoutLayerMotion(time);
        recordInput = RecordInput.WAITING;
        recorder.write(time, x, y);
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
        x = y = .5f;
        saveAndPublish();
        return true;
    }

    void show(boolean shown) {
        visible = shown;
        owner.audio.command(() -> effects.show(shown));
        if (!shown && fieldEditing) setFieldEditing(false);
        if (shown) invalidatePads();
    }

    void refreshPosition() { if (playing) invalidatePads(); }

    private void readSaved() {
        Mix fallback = readMix("");
        for (int head = 0; head < mixes.length; head++) {
            String key = Integer.toString(head);
            mixes[head] = mixes.length > 1 && prefs.contains(X + key) ? readMix(key)
                    : new Mix(fallback.x, fallback.y, fallback.take, fallback.playing);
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
        }
    }

    private Mix readMix(String suffix) {
        float storedX = unit(prefs.getFloat(X + suffix, 0)), storedY = unit(prefs.getFloat(Y + suffix, 0));
        int duration = prefs.getInt(DURATION + suffix, 0);
        if (duration < NoutMotionTake.MIN_MS || duration > NoutMotionTake.MAX_MS) {
            return new Mix(storedX, storedY, null, false);
        }
        try {
            float[] tx = owner.readMotionTrack(TRACK_X + suffix, 1), ty = owner.readMotionTrack(TRACK_Y + suffix, 1);
            if (tx != null && ty != null && tx.length == ty.length) {
                return new Mix(storedX, storedY, new NoutLayerMotion.Take(duration, tx, ty),
                        prefs.getBoolean(PLAY + suffix, true));
            }
        } catch (JSONException invalid) { /* An incomplete take leaves the static position active. */ }
        return new Mix(storedX, storedY, null, false);
    }

    private void loadMix(int head) {
        mixHead = head;
        Mix mix = mixes[head];
        x = mix.x;
        y = mix.y;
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
                assignFieldLayout(fieldLayout.weighted(selectedSite, value - NoutLayerField.INFLUENCE_LIMIT));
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
            assignFieldLayout(NoutLayerField.DEFAULT);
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
            if (influenceTracking) saveFieldLayout();
            influenceTracking = false;
        }
        fieldEditing = editing;
        fieldTools.setVisibility(editing ? VISIBLE : GONE);
        editField.setText(editing ? "Done" : "Edit Field");
        owner.shade(editField, editing, NoutActivity.ACTIVE);
        if (editing) refreshInfluence();
        for (Pad candidate : pads) candidate.describe();
        invalidatePads();
    }

    private void finishFieldDrags(boolean keep) {
        for (Pad candidate : pads) candidate.finishFieldDrag(keep);
    }

    private void refreshInfluence() {
        int value = fieldLayout.influence(selectedSite);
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

    private void saveFieldLayout() {
        SharedPreferences.Editor editor = prefs.edit();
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
    }

    private void saveAndPublish() {
        String suffix = mixes.length == 1 ? "" : Integer.toString(mixHead);
        SharedPreferences.Editor editor = prefs.edit().putFloat(X + suffix, x).putFloat(Y + suffix, y)
                .putBoolean(PLAY + suffix, playing);
        try {
            if (take == null) editor.remove(DURATION + suffix);
            else editor.putInt(DURATION + suffix, take.milliseconds);
            NoutActivity.writeMotionTrack(editor, TRACK_X + suffix, take == null ? null : take.x);
            NoutActivity.writeMotionTrack(editor, TRACK_Y + suffix, take == null ? null : take.y);
        } catch (JSONException invalid) { return; }
        editor.apply();
        publish();
    }

    private void publish() {
        mixes[mixHead] = new Mix(x, y, take, playing);
        publishMix(mixHead);
        updateTraces();
        refresh();
    }

    private void publishMix(int head) {
        Mix mix = mixes[head];
        owner.audio.command(() -> {
            effects.setMotion(head, mix.take, mix.playing);
            effects.move(head, mix.x, mix.y, false);
        });
    }

    private void publishPosition() {
        int head = mixHead;
        float px = x, py = y;
        owner.audio.command(() -> effects.move(head, px, py, true));
    }

    private void refresh() {
        for (int head = 0; head < headButtons.length; head++) {
            owner.shade(headButtons[head], head == mixHead, NoutDeck.COLORS[head]);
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
        private final float[] point = new float[2];
        private final float[] headPositions = new float[NoutEngine.COUNT * 2];
        private int pointer = -1;
        private float beforeX, beforeY;
        private int fieldPointer = -1, dragSite;
        private float dragStartX, dragStartY;
        private NoutLayerField.Layout beforeDrag;

        Pad(Context context, boolean companion) {
            super(context);
            this.companion = companion;
            inset = owner.dp(12);
            field = companion ? new NoutLayerFieldDrawing(getResources().getDisplayMetrics().density) : null;
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(owner.dp(13));
            setClickable(true);
            if (companion) {
                setFocusable(false);
                setDefaultFocusHighlightEnabled(false);
                setSoundEffectsEnabled(false);
            }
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
                fieldPointer = -1;
                beforeDrag = null;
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
            if (field != null) field.layout(width);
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

        private void move(MotionEvent event, int index) {
            if (field != null) {
                field.touch(event.getX(index), event.getY(index), point);
                x = unit(point[0]);
                y = unit(point[1]);
            } else {
                float extent = Math.max(1, getWidth() - 2f * inset);
                x = unit((event.getX(index) - inset) / extent);
                y = unit((event.getY(index) - inset) / extent);
            }
            if (recorder != null) recorder.write(event.getEventTime(), x, y);
            publishPosition();
            invalidatePads();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (field != null && (fieldPointer >= 0 || fieldEditing && pointer < 0)) return editPoint(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (field != null && !field.touch(event.getX(), event.getY(), point)) return false;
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
                if (!field.touch(event.getX(), event.getY(), point)) return false;
                if (influenceTracking || fieldDragging) return true;
                float x = event.getX() / size, y = event.getY() / size;
                float radius = owner.dp(25) / size;
                float nearest = radius * radius;
                dragSite = -1;
                for (int site = 0; site < NoutLayerField.COUNT; site++) {
                    float dx = fieldLayout.x(site) - x, dy = fieldLayout.y(site) - y;
                    float distance = dx * dx + dy * dy;
                    if (distance < nearest) {
                        nearest = distance;
                        dragSite = site;
                    }
                }
                if (dragSite >= 0) {
                    selectedSite = dragSite;
                    fieldPointer = event.getPointerId(0);
                    fieldDragging = true;
                    influence.setEnabled(false);
                    beforeDrag = fieldLayout;
                    dragStartX = x;
                    dragStartY = y;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    refreshInfluence();
                    invalidatePads();
                }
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
                float x = beforeDrag.x(dragSite) + (event.getX(index) / size - dragStartX);
                float y = beforeDrag.y(dragSite) + (event.getY(index) / size - dragStartY);
                assignFieldLayout(fieldLayout.moved(dragSite, x, y));
            }
            if (up) finishFieldDrag(true);
            return true;
        }

        private void finishFieldDrag(boolean keep) {
            if (fieldPointer < 0) return;
            fieldPointer = -1;
            fieldDragging = false;
            influence.setEnabled(true);
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
            if (keep) {
                if (beforeDrag != fieldLayout) saveFieldLayout();
            } else {
                assignFieldLayout(beforeDrag);
                refreshInfluence();
            }
            beforeDrag = null;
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
