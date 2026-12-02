package com.s3g.nout;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class NoutActivity extends Activity {
    static final int BOTH = 0, RADIUS = 1, ANGLE = 2;
    private static final int SCREEN_PERMISSION = 4;
    private static final int OPEN_WAV = 1, MIC_PERMISSION = 2, IMPORT_LIBRARY = 3, MAX_MOTION_MS = 30_000;
    private static final float[] DEFAULT_RATES = {1f, .5f, -.5f, .75f};
    private static final int BACK = 0xff101719, BUTTON = 0xff233238;
    static final int PANEL = 0xff151e22;
    static final int INK = 0xffedf5f3, MUTED = 0xffa4b4b5, ACTIVE = 0xffb1f4da;
    static final int RECORD = 0xfff2af98;
    private static final String[] DEMO_NAMES = {"Pulse", "Bell", "Dust", "Tone"};
    private static final String[] DRAG_NAMES = {"Drag both", "Radius only", "Angle only"};

    private final NoutWave.Sample[] demos = NoutWave.demos();
    final NoutWave.Sample[] sources = demos.clone();
    final String[] sourceNames = DEMO_NAMES.clone();
    private final float[] rates = DEFAULT_RATES.clone();
    private final float[] radii = new float[NoutEngine.COUNT], angles = new float[NoutEngine.COUNT];
    private final NoutEngine.Motion[] motions = new NoutEngine.Motion[4];
    private final boolean[] looping = new boolean[4];
    private final boolean[] matching = new boolean[4];
    private final Button[] headButtons = new Button[4], sourceButtons = new Button[4];
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler();
    private final Runnable refresh = this::refreshStatus;
    private final ExecutorService captureWorker = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE);
                task.run();
            }, "NOUT capture encoder"));
    private final Runnable captureTick = this::captureFrame;
    private NoutCapture capture;
    private Bitmap captureBitmap;
    private NoutVideo motionVideo;
    private View captureRoot;
    private Button captureButton;
    private AlertDialog captureDialog;
    private int captureRequest;
    private boolean captureStarting;
    private boolean requestingScreen, tabletTake, taking, savingTake;
    private Intent screenGrant;
    private volatile boolean encodingFrame;
    NoutAudio audio;
    int selectedHead, selectedSource, dragMode;
    private int pendingSlot, pendingImportRequest;
    private Intent pendingImport;
    private boolean loading, armed, started;
    private MotionTake take;
    private AtomicBoolean micStop;
    private NoutDeck deck;
    private NoutPanels panels;
    private SharedPreferences prefs;
    private NoutStore store;
    private NoutStore.Project currentProject;
    private NoutBrowser browser;
    private MediaPlayer preview;
    private String previewId;
    private AudioManager audioManager;
    private AudioFocusRequest focus;
    private Button play, libraryButton, projectsButton, load, mic, match, record, motion, clear, mode;
    private TextView status, projectTitle, readout, rateValue, sourceLabel, sourceLevel, outputLevel;
    private SeekBar rate;
    private String message = "";

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        prefs = getSharedPreferences("nout", MODE_PRIVATE);
        store = new NoutStore(getFilesDir());
        browser = new NoutBrowser(this);
        audioManager = getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) { stopPreview(); if (audio.playing) stopPlayback(); }
                }, ui)
                .build();
        audio = new NoutAudio(sources);
        audio.command(() -> audio.engine.setOutputDb(savedOutputDb()));
        if (saved != null) pendingSlot = saved.getInt("pendingSlot");
        loading = true;
        buildInterface();
        restorePerformance();
        files.execute(this::restoreSession);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("pendingSlot", pendingSlot);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        refreshStatus();
    }

    @Override protected void onStop() {
        started = false;
        ui.removeCallbacks(refresh);
        if (!requestingScreen) {
            stopTabletTake();
            stopCapture();
            deck.cancel();
            stopPlayback();
            stopPreview();
            if (micStop != null) micStop.set(true);
        }
        super.onStop();
    }

    @Override protected void onDestroy() {
        stopTabletTake();
        stopCapture();
        audio.close();
        files.shutdown();
        captureWorker.shutdown();
        super.onDestroy();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void buildInterface() {
        LinearLayout root = column();
        root.setBackgroundColor(BACK);
        root.setPadding(dp(14), dp(8), dp(14), dp(4));
        LinearLayout header = row();
        TextView title = label("NOUT", 24, INK);
        title.setLetterSpacing(.12f);
        header.addView(title);
        projectTitle = label("", 14, MUTED);
        projectTitle.setPadding(dp(16), 0, dp(8), 0);
        projectTitle.setSingleLine();
        projectTitle.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(projectTitle, new LinearLayout.LayoutParams(0, -1, 1));
        libraryButton = button("Library", this::showLibrary);
        projectsButton = button("Projects", browser::projects);
        captureButton = button("Capture", this::showCapture);
        updateCaptureButton();
        for (Button action : new Button[]{libraryButton, projectsButton, captureButton}) {
            LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(dp(88), dp(44));
            cell.rightMargin = dp(5);
            header.addView(action, cell);
        }
        play = button("Play", () -> {
            if (audio.playing) stopPlayback();
            else if (audioManager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                message = "";
                audio.play(true);
                updateButtons();
                deck.invalidate();
            } else notice("Audio focus unavailable");
        });
        header.addView(play, new LinearLayout.LayoutParams(dp(96), dp(44)));
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(46)));

        PanelPair pair = new PanelPair();
        deck = new NoutDeck(this);
        pair.addView(deck);
        LinearLayout controls = buildDeckControls();
        panels = new NoutPanels(this, prefs, controls);
        pair.addView(panels);
        root.addView(pair, new LinearLayout.LayoutParams(-1, 0, 1));
        status = label("", 12, MUTED);
        status.setSingleLine();
        status.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(status, new LinearLayout.LayoutParams(-1, dp(30)));
        captureRoot = root;
        setContentView(root);
        updateButtons();
    }

    private void showCapture() {
        if (tabletTake) {
            stopTabletTake();
            return;
        }
        if (capture != null) {
            showCaptureCode();
            return;
        }
        if (captureStarting) return;
        new AlertDialog.Builder(this).setTitle("Capture")
                .setMessage("Record a take on the tablet or enable sharing with the computer connected by USB.")
                .setNeutralButton("Record on tablet", (dialog, which) -> showTabletFormats())
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Enable", (dialog, which) -> startCapture())
                .show();
    }

    private void startCapture() {
        int request = ++captureRequest;
        captureStarting = true;
        captureButton.setEnabled(false);
        captureWorker.execute(() -> {
            try {
                NoutCapture server = new NoutCapture(getAssets(), NoutCapture.recordingFolder(getFilesDir()), () -> audio.playing,
                        enabled -> ui.post(() -> {
                            if (request == captureRequest && capture != null && play.isEnabled()
                                    && enabled != audio.playing) play.performClick();
                        }));
                ui.post(() -> {
                    if (!started || isDestroyed() || request != captureRequest) {
                        server.close();
                        return;
                    }
                    capture = server;
                    audio.capture = server;
                    captureStarting = false;
                    updateCaptureButton();
                    ui.post(captureTick);
                    showCaptureCode();
                });
            } catch (IOException failure) {
                ui.post(() -> {
                    if (request != captureRequest || isDestroyed()) return;
                    captureStarting = false;
                    updateCaptureButton();
                    notice("USB capture could not start: " + failure.getMessage());
                });
            }
        });
    }

    private void showCaptureCode() {
        captureDialog = new AlertDialog.Builder(this).setTitle("USB capture on")
                .setMessage("Pairing code " + capture.code + "\n\nOpen the USB capture page on your computer and enter this code.")
                .setNeutralButton("Stop sharing", (dialog, which) -> stopCapture())
                .setNegativeButton("Record on tablet", (dialog, which) -> showTabletFormats())
                .setPositiveButton("Done", null)
                .show();
    }

    private void stopCapture() {
        captureRequest++;
        captureStarting = false;
        ui.removeCallbacks(captureTick);
        if (captureDialog != null) {
            captureDialog.dismiss();
            captureDialog = null;
        }
        audio.capture = null;
        if (capture != null) {
            capture.close();
            capture = null;
        }
        captureBitmap = null;
        stopMotionVideo();
        updateCaptureButton();
    }

    private void updateCaptureButton() {
        if (captureButton == null) return;
        captureButton.setEnabled(!captureStarting && !requestingScreen && !savingTake && (!tabletTake || taking));
        captureButton.setText(savingTake ? "Saving…" : tabletTake ? (taking ? "Stop take" : "Starting…") :
                capture == null ? "Capture" : "Capture on");
    }

    private void showTabletFormats() {
        if (tabletTake || requestingScreen) return;
        String[] formats = {"Video + stereo audio · MP4", "Stereo audio only · WAV"};
        new AlertDialog.Builder(this).setTitle("Record on tablet").setItems(formats, (dialog, choice) -> {
            if (choice == 0) requestTabletVideo();
            else beginTabletWav();
        }).setNegativeButton("Cancel", null).show();
    }

    private void requestTabletVideo() {
        if (Build.VERSION.SDK_INT < 29) { notice("Video recording needs Android 10 or newer."); return; }
        if (capture != null && capture.videoProfile() >= NoutCapture.RECORD) {
            notice("Stop the browser video recording before starting a tablet video.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Record the NOUT screen")
                .setMessage("The video records the display while NOUT is open. Leaving NOUT ends the take.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue", (dialog, which) -> {
                    requestingScreen = true;
                    updateCaptureButton();
                    try {
                        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
                        Intent consent = Build.VERSION.SDK_INT >= 34
                                ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                                : manager.createScreenCaptureIntent();
                        startActivityForResult(consent, SCREEN_PERMISSION);
                    } catch (RuntimeException unavailable) {
                        finishTabletTake("Screen capture is unavailable.");
                    }
                }).show();
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        if (screenGrant == null) return;
        Intent grant = screenGrant;
        screenGrant = null;
        beginTabletTake();
        ResultReceiver results = new ResultReceiver(ui) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                if (code == NoutRecordService.STARTED) tabletTakeStarted();
                else finishTabletTake(data.getString("message"));
            }
        };
        try {
            startForegroundService(new Intent(this, NoutRecordService.class).putExtra("grant", grant)
                    .putExtra("reply", results).putExtra("width", captureRoot.getWidth())
                    .putExtra("height", captureRoot.getHeight()));
        } catch (RuntimeException failure) {
            finishTabletTake("Could not start screen recording.");
        }
    }

    private void beginTabletWav() {
        beginTabletTake();
        try {
            NoutTake.start(NoutCapture.recordingFolder(getFilesDir()), null, ui, 0, 0, 0,
                    new NoutTake.Listener() {
                        @Override public void started() { tabletTakeStarted(); }
                        @Override public void finished(String message) { finishTabletTake(message); }
                    });
        } catch (RuntimeException failure) {
            finishTabletTake(failure.getMessage());
        }
    }

    private void beginTabletTake() {
        tabletTake = true;
        updateCaptureButton();
    }

    private void tabletTakeStarted() {
        if (!tabletTake || isDestroyed()) return;
        if (!started || savingTake) { stopTabletTake(); return; }
        taking = true;
        updateCaptureButton();
        notice("Recording on tablet");
    }

    private void stopTabletTake() {
        if (!tabletTake) return;
        savingTake = true;
        NoutTake current = NoutTake.active;
        if (current != null) current.stop();
        updateCaptureButton();
    }

    private void finishTabletTake(String result) {
        requestingScreen = tabletTake = taking = savingTake = false;
        if (isDestroyed()) return;
        updateCaptureButton();
        notice(result);
        android.widget.Toast.makeText(this, result, android.widget.Toast.LENGTH_SHORT).show();
    }

    private void captureFrame() {
        NoutCapture session = capture;
        if (session == null || !started) return;
        int profile = session.videoProfile();
        NoutCapture.MotionStream motion = session.motion;
        if (motionVideo != null && motionVideo.stream != motion) stopMotionVideo();
        if (profile == NoutCapture.MOTION) {
            if (motionVideo == null && motion != null && captureRoot.getWidth() > 1 && captureRoot.getHeight() > 1) {
                motionVideo = new NoutVideo(ui, captureRoot, motion);
            }
            if (!encodingFrame) captureBitmap = null;
            ui.postDelayed(captureTick, 125);
            return;
        }
        if (encodingFrame) {
            ui.postDelayed(captureTick, 16);
            return;
        }
        ui.postDelayed(captureTick, profile == NoutCapture.RECORD ? 100 : 125);
        if (profile == NoutCapture.AUDIO_ONLY) {
            captureBitmap = null;
            return;
        }
        View view = captureRoot;
        int sourceWidth = view.getWidth(), sourceHeight = view.getHeight();
        if (sourceWidth < 2 || sourceHeight < 2) return;
        int limitWidth = profile == NoutCapture.RECORD ? 2560 : 1600;
        int limitHeight = profile == NoutCapture.RECORD ? 1600 : 1000;
        float scale = Math.min(1, Math.min(limitWidth / (float) sourceWidth, limitHeight / (float) sourceHeight));
        // H.264 uses even dimensions. Preserve the native frame when it fits.
        int width = Math.max(2, (int) (sourceWidth * scale) & ~1);
        int height = Math.max(2, (int) (sourceHeight * scale) & ~1);
        if (captureBitmap == null || captureBitmap.getWidth() != width || captureBitmap.getHeight() != height) {
            captureBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        Bitmap frame = captureBitmap;
        long time = SystemClock.elapsedRealtime();
        encodingFrame = true;
        drawCapture(view, session, frame, profile, time);
    }

    private void stopMotionVideo() {
        if (motionVideo == null) return;
        motionVideo.close();
        motionVideo = null;
    }

    private void drawCapture(View view, NoutCapture session, Bitmap frame, int profile, long time) {
        Canvas canvas = new Canvas(frame);
        canvas.scale(frame.getWidth() / (float) view.getWidth(), frame.getHeight() / (float) view.getHeight());
        view.draw(canvas);
        encodeCapture(session, frame, profile, time);
    }

    private void encodeCapture(NoutCapture session, Bitmap frame, int profile, long time) {
        captureWorker.execute(() -> {
            try {
                if (session.videoProfile() != profile) return;
                ByteArrayOutputStream jpeg = new ByteArrayOutputStream(profile == NoutCapture.RECORD ? 160_000 : 64_000);
                int quality = profile == NoutCapture.RECORD ? 93 : 92;
                if (frame.compress(Bitmap.CompressFormat.JPEG, quality, jpeg)) {
                    session.video(jpeg.toByteArray(), time, profile);
                }
            } finally {
                encodingFrame = false;
            }
        });
    }

    private LinearLayout buildDeckControls() {
        LinearLayout controls = column();
        controls.addView(label("HEAD", 12, MUTED));
        LinearLayout heads = row();
        for (int head = 0; head < headButtons.length; head++) {
            final int index = head;
            headButtons[head] = button("H" + (head + 1), () -> selectHead(index));
            distribute(heads, headButtons[head]);
        }
        controls.addView(heads);
        readout = label("", 13, MUTED);
        controls.addView(readout, new LinearLayout.LayoutParams(-1, dp(30)));
        LinearLayout rateRow = row();
        rateRow.addView(label("Rate", 14, INK));
        rateValue = label("", 14, ACTIVE);
        rateValue.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        rateRow.addView(rateValue, new LinearLayout.LayoutParams(0, -1, 1));
        controls.addView(rateRow, new LinearLayout.LayoutParams(-1, dp(22)));
        rate = new SeekBar(this);
        rate.setMax(160);
        rate.setContentDescription("Head playback rate");
        rate.setProgressTintList(android.content.res.ColorStateList.valueOf(ACTIVE));
        rate.setThumbTintList(android.content.res.ColorStateList.valueOf(ACTIVE));
        rate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                int head = selectedHead;
                float speed = (value - 80) / 40f;
                rates[head] = speed;
                audio.command(() -> audio.engine.setRate(head, speed));
                rateValue.setText(speedText(speed));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { persistRate(selectedHead); }
        });
        controls.addView(rate, new LinearLayout.LayoutParams(-1, dp(39)));
        LinearLayout manual = row();
        mode = button(DRAG_NAMES[BOTH], () -> {
            dragMode = (dragMode + 1) % DRAG_NAMES.length;
            updateButtons();
        });
        distribute(manual, mode);
        distribute(manual, button("Reverse", () -> changeSpeed(-rates[selectedHead])));
        distribute(manual, button("1×", () -> changeSpeed(1f)));
        controls.addView(manual);
        controls.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        controls.addView(heading("MOTION"));
        LinearLayout motionRow = row();
        record = button("Rec motion", () -> {
            if (take != null) return;
            armed = !armed;
            updateButtons();
        });
        motion = button("Motion off", () -> updateMotion(selectedHead, motions[selectedHead], !looping[selectedHead]));
        clear = button("Clear", () -> updateMotion(selectedHead, null, false));
        distribute(motionRow, record);
        distribute(motionRow, motion);
        distribute(motionRow, clear);
        controls.addView(motionRow);

        controls.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        controls.addView(heading("SOURCES"));
        LinearLayout rings = row();
        for (int slot = 0; slot < sourceButtons.length; slot++) {
            final int index = slot;
            sourceButtons[slot] = button(slotName(index), () -> {
                selectedSource = index;
                updateButtons();
                deck.invalidate();
            });
            distribute(rings, sourceButtons[slot]);
        }
        controls.addView(rings);
        sourceLabel = label("", 13, MUTED);
        sourceLabel.setSingleLine();
        sourceLabel.setEllipsize(TextUtils.TruncateAt.END);
        controls.addView(sourceLabel, new LinearLayout.LayoutParams(-1, dp(30)));
        sourceLevel = label("", 12, MUTED);
        controls.addView(sourceLevel, new LinearLayout.LayoutParams(-1, dp(24)));
        LinearLayout sourceActions = row();
        load = button("Import WAV", () -> pickWav(false));
        mic = button("Record mic", this::requestMic);
        distribute(sourceActions, load);
        distribute(sourceActions, mic);
        match = button("Match level", this::toggleMatch);
        distribute(sourceActions, match);
        controls.addView(sourceActions);

        return controls;
    }

    private int savedOutputDb() {
        return NoutEngine.boundOutputDb(prefs.getInt("outputDb", NoutEngine.OUTPUT_DEFAULT_DB));
    }

    void buildOutputControl(LinearLayout controls) {
        LinearLayout outputRow = row();
        outputRow.addView(label("Output", 14, INK));
        int initialDb = savedOutputDb();
        TextView value = label(outputText(initialDb), 14, ACTIVE);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        outputRow.addView(value, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(-1, dp(22));
        rowParams.topMargin = dp(12);
        controls.addView(outputRow, rowParams);

        SeekBar output = new SeekBar(this);
        output.setContentDescription("Output gain");
        output.setMax(NoutEngine.OUTPUT_MAX_DB - NoutEngine.OUTPUT_MIN_DB);
        output.setProgress(initialDb - NoutEngine.OUTPUT_MIN_DB);
        output.setProgressTintList(android.content.res.ColorStateList.valueOf(ACTIVE));
        output.setThumbTintList(android.content.res.ColorStateList.valueOf(ACTIVE));
        output.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int db = progress + NoutEngine.OUTPUT_MIN_DB;
                value.setText(outputText(db));
                audio.command(() -> audio.engine.setOutputDb(db));
                prefs.edit().putInt("outputDb", db).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        controls.addView(output, new LinearLayout.LayoutParams(-1, dp(39)));
        outputLevel = label("Peak —   RMS —", 12, MUTED);
        controls.addView(outputLevel, new LinearLayout.LayoutParams(-1, dp(24)));
    }

    static String outputText(int db) {
        return (db > 0 ? "+" : "") + db + " dB";
    }

    void captureFormantPosition() {
        int head = selectedHead;
        NoutEngine.Head cursor = audio.engine.heads[head];
        float phase = cursor.phaseOf(Math.round(cursor.radius));
        angles[head] = phase;
        prefs.edit().putFloat("angle" + head, phase).apply();
        audio.command(() -> audio.engine.setFormantPosition(head, phase));
    }

    boolean micBusy() { return micStop != null; }

    void grab(int head, boolean radial, boolean angular) {
        selectHead(head);
        if (!armed || take != null) return;
        take = new MotionTake(head, radial, angular);
        updateButtons();
    }

    void drag(int head, float radius, float phase, boolean angular, float capturedAngle) {
        if (radius >= 0) radii[head] = radius;
        if (angular && phase >= 0) angles[head] = phase;
        if (take != null && take.head == head) take.write(radius, capturedAngle);
        audio.move(head, radius, phase, true, angular);
    }

    void release(int head, boolean cancelled) {
        audio.move(head, -1, -1, false, false);
        prefs.edit().putFloat("radius" + head, radii[head]).putFloat("angle" + head, angles[head]).apply();
        if (take == null || take.head != head) return;
        NoutEngine.Motion result = cancelled ? null : take.finish();
        take = null;
        armed = false;
        if (result != null) updateMotion(head, result, true);
        else updateButtons();
    }

    void selectHead(int head) {
        selectedHead = head;
        updateButtons();
        panels.refresh();
    }

    void invalidateDeck() { deck.invalidate(); }

    NoutPlayback.Mode engineMode(int head) {
        return panels == null ? NoutPlayback.Mode.LOOP : panels.engineMode(head);
    }

    int loopJoin() { return panels == null ? NoutEngine.DEFAULT_JOIN_MS : panels.loopJoin(); }
    boolean reverseHead(int head) { return rates[head] < 0; }

    boolean headAudible(int head) { return panels.audible(head); }

    private void changeSpeed(float speed) {
        int head = selectedHead;
        rates[head] = speed;
        audio.command(() -> audio.engine.setRate(head, speed));
        persistRate(head);
        updateButtons();
    }

    private void persistRate(int head) { prefs.edit().putFloat("rate" + head, rates[head]).apply(); }

    private void updateMotion(int head, NoutEngine.Motion gesture, boolean enabled) {
        motions[head] = gesture;
        looping[head] = gesture != null && enabled;
        audio.command(() -> audio.engine.setMotion(head, gesture, enabled));
        saveHead(head);
        updateButtons();
    }

    private void saveHead(int head) {
        SharedPreferences.Editor editor = prefs.edit().putFloat("rate" + head, rates[head])
                .putBoolean("loop" + head, looping[head]);
        NoutEngine.Motion gesture = motions[head];
        if (gesture == null) editor.remove("points" + head).remove("angles" + head).remove("length" + head);
        else {
            try {
                writeMotionTrack(editor, "points" + head, gesture.radii);
                writeMotionTrack(editor, "angles" + head, gesture.angles);
            } catch (JSONException invalid) { return; }
            editor.putInt("length" + head, gesture.durationMs);
        }
        editor.apply();
    }

    private static void writeMotionTrack(SharedPreferences.Editor editor, String key, float[] values)
            throws JSONException {
        if (values == null) {
            editor.remove(key);
            return;
        }
        JSONArray points = new JSONArray();
        for (float point : values) points.put((double) point);
        editor.putString(key, points.toString());
    }

    private float[] readMotionTrack(String key, float max) throws JSONException {
        String data = prefs.getString(key, null);
        if (data == null) return null;
        JSONArray points = new JSONArray(data);
        if (points.length() < 2 || points.length() > 1900) return null;
        float[] values = new float[points.length()];
        for (int j = 0; j < values.length; j++) {
            float point = (float) points.getDouble(j);
            if (!Float.isFinite(point)) return null;
            values[j] = Math.max(0, Math.min(max, point));
        }
        return values;
    }

    private void restorePerformance() {
        for (int i = 0; i < rates.length; i++) {
            final int head = i;
            rates[head] = prefs.getFloat("rate" + head, DEFAULT_RATES[head]);
            radii[head] = prefs.getFloat("radius" + head, head);
            angles[head] = prefs.getFloat("angle" + head, NoutEngine.defaultAngle(head));
            audio.command(() -> audio.engine.resetPosition(head, radii[head], angles[head], rates[head]));
            motions[head] = null;
            looping[head] = false;
            try {
                int duration = prefs.getInt("length" + head, 0);
                if (duration >= 140 && duration <= MAX_MOTION_MS) {
                    // The points key is the radius track in older saved takes.
                    float[] radii = readMotionTrack("points" + head, 3f);
                    float[] angles = readMotionTrack("angles" + head, Math.nextDown(1f));
                    if (radii != null || angles != null) {
                        motions[head] = new NoutEngine.Motion(radii, angles, duration);
                        looping[head] = prefs.getBoolean("loop" + head, true);
                    }
                }
            } catch (JSONException ignored) { }
            NoutEngine.Motion motion = motions[head];
            boolean enabled = looping[head];
            audio.command(() -> audio.engine.setMotion(head, motion, enabled));
        }
        updateButtons();
    }

    private void stopPlayback() {
        if (audio.playing) audio.play(false);
        audioManager.abandonAudioFocusRequest(focus);
        updateButtons();
    }

    void pickWav(boolean library) {
        if (loading || micBusy()) return;
        pendingSlot = selectedSource;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("audio/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, library);
        try { startActivityForResult(intent, library ? IMPORT_LIBRARY : OPEN_WAV); }
        catch (ActivityNotFoundException unavailable) { notice("Android file picker unavailable"); }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == SCREEN_PERMISSION) {
            requestingScreen = false;
            screenGrant = result == RESULT_OK ? data : null;
            updateCaptureButton();
            return;
        }
        if ((request != OPEN_WAV && request != IMPORT_LIBRARY) || result != RESULT_OK || data == null) return;
        if (loading) {
            pendingImport = data;
            pendingImportRequest = request;
            return;
        }
        handleImport(request, data);
    }

    private void dispatchPendingImport() {
        if (pendingImport == null) return;
        Intent data = pendingImport;
        pendingImport = null;
        handleImport(pendingImportRequest, data);
    }

    private void handleImport(int request, Intent data) {
        List<Uri> items = new ArrayList<>();
        android.content.ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) items.add(clips.getItemAt(i).getUri());
        } else if (data.getData() != null) items.add(data.getData());
        if (items.isEmpty()) return;
        int slot = pendingSlot;
        if (request == OPEN_WAV) {
            work("Import WAV", () -> importSample(items.get(0), true), imported -> {
                assignLoaded(slot, imported);
                notice("Imported to the library and ring " + slotName(slot));
            });
        } else {
            work("Import WAVs", () -> {
                int count = 0;
                String problem = "";
                for (Uri uri : items) {
                    try { importSample(uri, false); count++; }
                    catch (IOException | RuntimeException error) { problem = reason(error); }
                }
                return count + " of " + items.size() + " imported" + (problem.isEmpty() ? "" : "\n" + problem);
            }, summary -> {
                notice(summary.replace('\n', ' '));
                showLibrary();
                if (summary.contains("\n")) browser.failure(summary);
            });
        }
    }

    private Loaded importSample(Uri uri, boolean assign) throws IOException {
        try (InputStream input = getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("WAV could not open");
            NoutWave.Sample sample = NoutWave.read(input);
            String name = "Imported WAV";
            try (android.database.Cursor details = getContentResolver().query(uri,
                    new String[] {android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (details != null && details.moveToFirst() && !details.isNull(0)) name = details.getString(0);
            }
            String id = NoutStore.newId();
            store.addSample(id, name, sample, false);
            return assign ? new Loaded(store.sample(id), sample, false) : null;
        }
    }

    private void requestMic() {
        if (micStop != null) {
            micStop.set(true);
            notice("Saving microphone take…");
            updateButtons();
            return;
        }
        if (loading) return;
        pendingSlot = selectedSource;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, MIC_PERMISSION);
        } else startMic(pendingSlot);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != MIC_PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startMic(pendingSlot);
        else notice("Microphone permission denied");
    }

    private void startMic(int slot) {
        if (loading || micBusy()) return;
        deck.cancel();
        armed = false;
        stopPlayback();
        AtomicBoolean stop = new AtomicBoolean();
        micStop = stop;
        notice("Recording ring " + slotName(slot) + " · 0 s");
        updateButtons();
        files.execute(() -> {
            try {
                NoutWave.Sample sample = audio.record(stop, audioManager, seconds -> ui.post(() -> {
                    if (!stop.get()) notice("Recording ring " + slotName(slot) + " · " + seconds + " s");
                }));
                if (sample == null) finishOperation("Take too short");
                else {
                    String id = NoutStore.newId();
                    String stamp = new SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(new Date());
                    store.addSample(id, "Mic " + stamp, sample, true);
                    Loaded loaded = new Loaded(store.sample(id), sample, true);
                    ui.post(() -> {
                        if (isDestroyed()) return;
                        assignLoaded(slot, loaded);
                        finishOperation("Mic take added to the library and ring " + slotName(slot));
                    });
                }
            } catch (IOException | RuntimeException failure) { reportFailure(failure); }
        });
    }

    static boolean isDemo(String id) { return id != null && id.matches("demo-[0-3]"); }

    private NoutStore.Entry demoEntry(int slot) {
        NoutWave.Sample sample = demos[slot];
        return new NoutStore.Entry("demo-" + slot, DEMO_NAMES[slot], sample.frames,
                sample.rate, sample.channels, false);
    }

    private static final class Loaded {
        final NoutStore.Entry entry;
        final NoutWave.Sample sample;
        final boolean match;

        Loaded(NoutStore.Entry entry, NoutWave.Sample sample, boolean match) {
            this.entry = entry;
            sample.prepareWavesets();
            sample.prepareFormants();
            this.sample = sample;
            this.match = match;
        }
    }

    private Loaded loadSample(String id, Map<String, Loaded> cache) throws IOException {
        Loaded existing = cache.get(id);
        if (existing != null) return existing;
        Loaded loaded;
        if (isDemo(id)) {
            int slot = id.charAt(5) - '0';
            loaded = new Loaded(demoEntry(slot), demos[slot], false);
        } else {
            NoutStore.Entry entry = store.sample(id);
            loaded = new Loaded(entry, store.loadWave(id), entry.match);
        }
        cache.put(id, loaded);
        return loaded;
    }

    private Loaded loadRing(Map<String, Object> values, int slot, Map<String, Loaded> cache) throws IOException {
        String id = (String) values.getOrDefault(NoutStore.ringKey(slot), "demo-" + slot);
        Loaded data = loadSample(id, cache);
        return new Loaded(data.entry, data.sample, Boolean.TRUE.equals(values.get("match" + slot)));
    }

    private void restoreSession() {
        String warning = "";
        if (!prefs.getBoolean(NoutStore.MIGRATED, false)) {
            try { migrateRings(); }
            catch (IOException | RuntimeException error) { warning = "Could not migrate samples: " + reason(error); }
        }
        Map<String, Object> values = NoutStore.snapshot(prefs.getAll());
        Loaded[] rings = new Loaded[sources.length];
        Map<String, Loaded> cache = new HashMap<>();
        for (int slot = 0; slot < rings.length; slot++) {
            try { rings[slot] = loadRing(values, slot, cache); }
            catch (IOException | RuntimeException error) { warning = "Could not reopen ring " + slotName(slot) + ": " + reason(error); }
        }
        NoutStore.Project saved = null;
        String id = prefs.getString(NoutStore.ACTIVE, null);
        if (id != null) {
            try { saved = store.project(id); }
            catch (IOException error) { warning = "Could not read saved project: " + reason(error); }
        }
        NoutStore.Project reopened = saved;
        String result = warning;
        ui.post(() -> {
            if (isDestroyed()) return;
            currentProject = reopened;
            for (int slot = 0; slot < rings.length; slot++) {
                Loaded ring = rings[slot];
                if (ring != null) useSource(slot, ring.sample, ring.entry.name, ring.match);
            }
            loading = false;
            notice(result);
            updateButtons();
            dispatchPendingImport();
        });
    }

    private void migrateRings() throws IOException {
        IOException failure = null;
        for (int slot = 0; slot < sources.length; slot++) {
            if (prefs.contains(NoutStore.ringKey(slot))) continue;
            NoutWave.Sample legacy;
            try { legacy = store.loadLegacy(slot); }
            catch (FileNotFoundException absent) { continue; }
            catch (IOException problem) { failure = problem; continue; }
            String name = prefs.getString("name" + slot, "Saved take");
            boolean match = prefs.getBoolean("match" + slot, name.equals("Mic take"));
            String id = "legacy-" + slot;
            try {
                if (!store.hasSample(id)) store.addSample(id, name, legacy, match);
                if (!prefs.edit().putString(NoutStore.ringKey(slot), id).putBoolean("match" + slot, match)
                        .remove("name" + slot).commit()) throw new IOException("Could not save ring " + slotName(slot));
            } catch (IOException problem) { failure = problem; }
        }
        if (failure != null) throw failure;
        if (!prefs.edit().putBoolean(NoutStore.MIGRATED, true).commit()) {
            throw new IOException("Could not save library migration");
        }
    }

    private void assignLoaded(int slot, Loaded loaded) {
        prefs.edit().putString(NoutStore.ringKey(slot), loaded.entry.id)
                .putBoolean("match" + slot, loaded.match).apply();
        useSource(slot, loaded.sample, loaded.entry.name, loaded.match);
    }

    void assignSample(int slot, NoutStore.Entry entry) {
        work("Load sample", () -> loadSample(entry.id, new HashMap<>()), loaded -> {
            assignLoaded(slot, loaded);
            notice(entry.name + " loaded on ring " + slotName(slot));
        });
    }

    void showLibrary() {
        int slot = selectedSource;
        work("Sample library", () -> {
            List<NoutStore.Entry> entries = store.library();
            for (int demo = 0; demo < demos.length; demo++) entries.add(demoEntry(demo));
            return entries;
        }, entries -> browser.library(entries, slot));
    }

    void renameSample(NoutStore.Entry entry, String name) {
        work("Rename sample", () -> { store.rename(entry, name); return name; }, renamed -> {
            for (int slot = 0; slot < sourceNames.length; slot++) {
                if (entry.id.equals(prefs.getString(NoutStore.ringKey(slot), null))) sourceNames[slot] = renamed;
            }
            updateButtons();
            showLibrary();
        });
    }

    void deleteSample(NoutStore.Entry entry) {
        Map<String, Object> draft = NoutStore.snapshot(prefs.getAll());
        work("Delete sample", () -> { store.removeSample(entry.id, draft); return entry.name; },
                name -> { notice(name + " removed from library"); showLibrary(); });
    }

    void preview(NoutStore.Entry entry) {
        if (preview != null) {
            boolean same = entry.id.equals(previewId);
            stopPreview();
            if (same) return;
        }
        stopPlayback();
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            browser.failure("Audio focus unavailable");
            return;
        }
        try {
            File file;
            if (isDemo(entry.id)) {
                file = new File(getCacheDir(), entry.id + ".wav");
                if (!file.exists()) {
                    try (FileOutputStream output = new FileOutputStream(file)) {
                        NoutWave.write(demos[entry.id.charAt(5) - '0'], output);
                    }
                }
            } else file = store.previewFile(entry.id);
            MediaPlayer player = new MediaPlayer();
            preview = player;
            previewId = entry.id;
            player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build());
            try (FileInputStream input = new FileInputStream(file)) { player.setDataSource(input.getFD()); }
            player.setOnPreparedListener(ready -> { if (preview == ready) ready.start(); });
            player.setOnCompletionListener(done -> { if (preview == done) stopPreview(); });
            player.setOnErrorListener((failed, what, extra) -> {
                if (preview == failed) { stopPreview(); browser.failure("Could not preview " + entry.name); }
                return true;
            });
            player.prepareAsync();
        } catch (IOException | RuntimeException error) {
            stopPreview();
            audioManager.abandonAudioFocusRequest(focus);
            browser.failure(reason(error));
        }
    }

    void stopPreview() {
        if (preview == null) return;
        preview.release();
        preview = null;
        previewId = null;
        audioManager.abandonAudioFocusRequest(focus);
    }

    String projectName() { return currentProject == null ? "Untitled project" : currentProject.name; }

    boolean isCurrentProject(NoutStore.Project project) {
        return currentProject != null && currentProject.id.equals(project.id);
    }

    void leaveDraft(Runnable next) {
        Map<String, Object> draft = NoutStore.snapshot(prefs.getAll());
        boolean edited = currentProject == null ? !draft.isEmpty() : !currentProject.values.equals(draft);
        if (!edited) { next.run(); return; }
        new AlertDialog.Builder(this).setTitle("Save changes to " + projectName() + "?")
                .setNegativeButton("Cancel", null).setNeutralButton("Discard", (dialog, which) -> next.run())
                .setPositiveButton("Save", (dialog, which) -> saveProject(false, next)).show();
    }

    void saveProject(boolean copy, Runnable after) {
        if (copy || currentProject == null) {
            browser.name(copy ? "Save as" : "Save project", "", name -> saveSnapshot(NoutStore.newId(), name, after));
        } else saveSnapshot(currentProject.id, currentProject.name, after);
    }

    private void saveSnapshot(String id, String name, Runnable after) {
        NoutStore.Project saved = new NoutStore.Project(id, name, NoutStore.snapshot(prefs.getAll()));
        work("Save project", () -> {
            for (NoutStore.Project existing : store.projects()) {
                if (!existing.id.equals(id) && existing.name.equalsIgnoreCase(name)) {
                    throw new IOException("A project named " + name + " already exists");
                }
            }
            store.save(saved);
            return saved;
        }, result -> {
            currentProject = result;
            prefs.edit().putString(NoutStore.ACTIVE, result.id).apply();
            notice("Saved " + result.name);
            updateButtons();
            if (after != null) after.run();
        });
    }

    void showProjects(boolean deleting) {
        work(deleting ? "Delete project" : "Open project", store::projects, items -> browser.projects(items, deleting));
    }

    void deleteProject(NoutStore.Project item) {
        work("Delete project", () -> { store.removeProject(item.id); return item; }, removed -> {
            if (isCurrentProject(removed)) {
                prefs.edit().remove(NoutStore.ACTIVE).apply();
                currentProject = null;
            }
            notice("Deleted " + removed.name);
            updateButtons();
        });
    }

    private static final class Session {
        final NoutStore.Project project;
        final Loaded[] rings;

        Session(NoutStore.Project project, Loaded[] rings) {
            this.project = project;
            this.rings = rings;
        }
    }

    void openProject(String id) {
        deck.cancel();
        stopPlayback();
        work(id == null ? "New project" : "Open project", () -> {
            NoutStore.Project project = id == null ? null : store.project(id);
            Map<String, Object> values = project == null ? java.util.Collections.emptyMap() : project.values;
            Loaded[] rings = new Loaded[sources.length];
            Map<String, Loaded> cache = new HashMap<>();
            for (int slot = 0; slot < rings.length; slot++) rings[slot] = loadRing(values, slot, cache);
            return new Session(project, rings);
        }, this::applySession);
    }

    private void applySession(Session session) {
        SharedPreferences.Editor editor = prefs.edit().clear().putBoolean(NoutStore.MIGRATED, true);
        if (session.project != null) {
            editor.putString(NoutStore.ACTIVE, session.project.id);
            for (Map.Entry<String, Object> entry : session.project.values.entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                if (value instanceof Float) editor.putFloat(key, (Float) value);
                else if (value instanceof Integer) editor.putInt(key, (Integer) value);
                else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
                else if (value instanceof String) editor.putString(key, (String) value);
            }
        }
        if (!editor.commit()) {
            browser.failure("Could not store the open project");
            return;
        }
        currentProject = session.project;
        selectedSource = selectedHead = dragMode = 0;
        take = null;
        armed = false;
        for (int slot = 0; slot < session.rings.length; slot++) {
            Loaded data = session.rings[slot];
            installSource(slot, data.sample, data.entry.name, data.match);
        }
        int db = savedOutputDb();
        audio.command(() -> audio.engine.setOutputDb(db));
        buildInterface();
        restorePerformance();
        notice(session.project == null ? "New project" : "Opened " + session.project.name);
    }

    private interface FileTask<T> { T run() throws IOException; }

    private <T> void work(String title, FileTask<T> task, Consumer<T> done) {
        if (loading || micBusy()) return;
        loading = true;
        updateButtons();
        AlertDialog progress = new AlertDialog.Builder(this).setTitle(title)
                .setView(new android.widget.ProgressBar(this)).setCancelable(false).show();
        files.execute(() -> {
            T result = null;
            String error = null;
            try { result = task.run(); }
            catch (IOException | RuntimeException failure) { error = reason(failure); }
            T value = result;
            String message = error;
            ui.post(() -> {
                progress.dismiss();
                if (isDestroyed()) return;
                loading = false;
                updateButtons();
                if (message == null) done.accept(value);
                else browser.failure(message);
            });
        });
    }

    private void useSource(int slot, NoutWave.Sample sample, String name, boolean boost) {
        if (isDestroyed()) return;
        installSource(slot, sample, name, boost);
        deck.rebuild();
        updateButtons();
    }

    private void installSource(int slot, NoutWave.Sample sample, String name, boolean boost) {
        sources[slot] = sample;
        sourceNames[slot] = name;
        matching[slot] = boost;
        audio.command(() -> {
            audio.engine.updateSample(slot, sample);
            audio.engine.matchSource(slot, boost);
        });
    }

    private void reportFailure(Exception error) {
        finishOperation(reason(error));
    }

    private static String reason(Exception error) {
        String message = error.getMessage();
        return message == null || message.isEmpty() ? "NOUT operation failed" : message;
    }

    private void finishOperation(String note) {
        ui.post(() -> {
            if (isDestroyed()) return;
            micStop = null;
            loading = false;
            notice(note);
            updateButtons();
        });
    }

    private void toggleMatch() {
        int slot = selectedSource;
        boolean enabled = !matching[slot];
        matching[slot] = enabled;
        prefs.edit().putBoolean("match" + slot, enabled).apply();
        audio.command(() -> audio.engine.matchSource(slot, enabled));
        updateButtons();
    }

    private static String dbFs(float amplitude) {
        return amplitude < 1f / 32768 ? "—" : Math.round(20 * Math.log10(amplitude)) + " dBFS";
    }

    private void updateButtons() {
        boolean busy = micBusy();
        play.setEnabled(!busy && !loading);
        libraryButton.setEnabled(!busy && !loading);
        projectsButton.setEnabled(!busy && !loading);
        projectsButton.setContentDescription("Projects · " + projectName());
        projectTitle.setText(projectName());
        play.setText(audio.playing ? "Pause" : "Play");
        for (int i = 0; i < headButtons.length; i++) {
            shade(headButtons[i], i == selectedHead, ACTIVE);
            shade(sourceButtons[i], i == selectedSource, NoutDeck.COLORS[i]);
            sourceButtons[i].setEnabled(!busy);
        }
        load.setEnabled(!busy && !loading);
        match.setEnabled(!busy && !loading);
        shade(match, matching[selectedSource], ACTIVE);
        match.setContentDescription(matching[selectedSource] ? "Match level on" : "Match level off");
        mic.setEnabled(!loading && (!busy || !micStop.get()));
        mic.setText(busy ? "Stop mic" : "Record mic");
        mic.setContentDescription(busy ? "Stop microphone recording" : "Record built-in microphone to selected ring");
        shade(mic, busy, RECORD);
        mode.setText(DRAG_NAMES[dragMode]);
        record.setEnabled(!busy && take == null);
        record.setText(take != null ? "Recording" : armed ? "Motion armed" : "Rec motion");
        shade(record, armed, RECORD);
        motion.setEnabled(motions[selectedHead] != null && !busy);
        motion.setText(looping[selectedHead] ? "Motion on" : "Motion off");
        shade(motion, looping[selectedHead], ACTIVE);
        clear.setEnabled(motions[selectedHead] != null && !busy);
        rate.setProgress(Math.round(rates[selectedHead] * 40) + 80);
        rateValue.setText(speedText(rates[selectedHead]));
        NoutWave.Sample sample = sources[selectedSource];
        sourceLabel.setText(String.format(Locale.US, "%s  %s  ·  %.1f s · %s", slotName(selectedSource),
                sourceNames[selectedSource], sample.frames / (float) sample.rate, sample.channels == 1 ? "mono" : "stereo"));
        float gain = matching[selectedSource] ? sample.matchedGain() : 1f;
        sourceLevel.setText("Source RMS " + dbFs(sample.rms) + "   ·   "
                + (gain > 1f ? outputText(Math.round(20 * (float) Math.log10(gain))) + " matched" : "Original level"));
        updateReadout();
    }

    private void updateReadout() {
        NoutEngine.Head head = audio.engine.heads[selectedHead];
        float radius = head.radius;
        int nearest = Math.round(radius);
        int inner = (int) radius;
        int mix = Math.round((radius - inner) * 100);
        String blend = mix == 0 || inner == 3 ? slotName(inner) : slotName(inner) + " → " + slotName(inner + 1) + " " + mix + "%";
        NoutEngine.Motion gesture = motions[selectedHead];
        String description = "";
        if (gesture != null) {
            String axes = gesture.angles == null ? "radius" : gesture.radii == null ? "angle" : "radius + angle";
            description = String.format(Locale.US, "   ·   %.1f s %s", gesture.durationMs / 1000f, axes);
        }
        readout.setText(blend + "   ·   " + (int) (head.phaseOf(nearest) * 360) + "°" + description);
    }

    private void refreshStatus() {
        if (!started) return;
        panels.refreshInspector();
        updateReadout();
        if (audio.playing && audio.active) {
            outputLevel.setText("Peak " + dbFs(audio.engine.outputPeak) + "   ·   RMS " + dbFs(audio.engine.outputRms));
        } else outputLevel.setText("Peak —   RMS —");
        if (!audio.error.isEmpty()) {
            play.setText("Play");
            status.setText(audio.error);
        } else if (audio.playing && audio.active) {
            status.setText(String.format(Locale.US, "%d Hz · %s%d frames · underruns %d", audio.outputRate,
                    audio.fast ? "fast · " : "", audio.bufferFrames, audio.underruns));
        } else status.setText(message.isEmpty() ? "Drag a head to scrub and blend" : message);
        ui.postDelayed(refresh, 125);
    }

    private void notice(String note) { message = note; status.setText(note); }
    static String slotName(int slot) { return String.valueOf((char) ('A' + slot)); }
    private static String speedText(float speed) { return String.format(Locale.US, "%.2f×", speed); }
    int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    LinearLayout column() { LinearLayout part = new LinearLayout(this); part.setOrientation(LinearLayout.VERTICAL); return part; }
    LinearLayout row() { LinearLayout part = new LinearLayout(this); part.setGravity(Gravity.CENTER_VERTICAL); return part; }
    TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTypeface(Typeface.MONOSPACE);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER_VERTICAL);
        return label;
    }
    private TextView heading(String text) {
        TextView label = label(text, 12, MUTED);
        label.setPadding(0, dp(10), 0, dp(4));
        return label;
    }
    Button button(String text, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setSingleLine();
        button.setTextSize(13);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(4), 0, dp(4), 0);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        shade(button, false, ACTIVE);
        return button;
    }
    void shade(Button button, boolean selected, int color) {
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff),
                new android.graphics.drawable.ColorDrawable(selected ? color : BUTTON), null));
        button.setTextColor(selected ? Color.rgb(14, 25, 28) : INK);
        button.setSelected(selected);
        button.setAlpha(button.isEnabled() ? 1f : .48f);
    }
    void distribute(LinearLayout row, Button button) {
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(44), 1);
        if (row.getChildCount() != 0) cell.leftMargin = dp(5);
        row.addView(button, cell);
    }

    private final class PanelPair extends ViewGroup {
        private int side;
        PanelPair() { super(NoutActivity.this); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
            side = Math.max(0, Math.min((w - dp(10)) / 2, h));
            int square = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) getChildAt(i).measure(square, square);
            setMeasuredDimension(w, h);
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int gap = dp(10), x = (right - left - side * 2 - gap) / 2, y = (bottom - top - side) / 2;
            getChildAt(0).layout(x, y, x + side, y + side);
            x += side + gap;
            getChildAt(1).layout(x, y, x + side, y + side);
        }
    }

    private static final class MotionTake {
        private static final int INTERVAL = 16;
        private static final int CAPACITY = MAX_MOTION_MS / INTERVAL + 1;
        final int head;
        final long start = SystemClock.uptimeMillis();
        final float[] radii, angles;
        int next;
        float lastRadius, lastAngle;

        MotionTake(int head, boolean radial, boolean angular) {
            this.head = head;
            radii = radial ? new float[CAPACITY] : null;
            angles = angular ? new float[CAPACITY] : null;
        }

        void write(float radius, float angle) {
            int index = (int) Math.min(CAPACITY - 1, (SystemClock.uptimeMillis() - start) / INTERVAL);
            if (index + 1 < next) return;
            if (angle >= 1f) angle = 0f;
            if (radii != null) fill(radii, index, next == 0 ? radius : lastRadius, radius, false);
            if (angles != null) fill(angles, index, next == 0 ? angle : lastAngle, angle, true);
            next = index + 1;
            lastRadius = radius;
            lastAngle = angle;
        }

        private void fill(float[] values, int index, float from, float to, boolean circular) {
            int missing = index - next + 1;
            float delta = circular ? NoutEngine.angleDelta(to - from) : to - from;
            for (int i = 0; i < missing; i++) {
                float value = from + delta * (i + 1) / missing;
                values[next + i] = circular ? value - (float) Math.floor(value) : value;
            }
            values[index] = to;
        }

        NoutEngine.Motion finish() {
            int duration = (int) Math.min(MAX_MOTION_MS, SystemClock.uptimeMillis() - start);
            if (duration < 140 || next == 0) return null;
            write(lastRadius, lastAngle);
            return new NoutEngine.Motion(radii == null ? null : Arrays.copyOf(radii, next),
                    angles == null ? null : Arrays.copyOf(angles, next), duration);
        }
    }
}
