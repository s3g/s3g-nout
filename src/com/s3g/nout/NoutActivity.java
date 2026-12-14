package com.s3g.nout;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PowerManager;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Display;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public final class NoutActivity extends Activity {
    static final int BOTH = 0, RADIUS = 1, ANGLE = 2;
    static final int SIDEBAR_INSET_DP = 10;
    private static final int SCREEN_PERMISSION = 4;
    private static final int OPEN_WAV = 1, MIC_PERMISSION = 2, IMPORT_LIBRARY = 3;
    private static final float[] DEFAULT_RATES = NoutEngine.DEFAULT_RATES;
    private static final int BACK = 0xff101719, BUTTON = 0xff233238;
    private static final int SECTION_RULE = 0xff3b5056;
    static final int PANEL = 0xff151e22;
    static final int INK = 0xffedf5f3, MUTED = 0xffa4b4b5, ACTIVE = 0xffb1f4da;
    static final int RECORD = 0xfff2af98;
    private static final String[] DEMO_NAMES = {"Pulse", "Bell", "Dust", "Tone", "Wire", "Drone"};
    private static final String[] DRAG_NAMES = {"Drag both", "Radius only", "Angle only"};

    private enum MotionInput { NONE, UNCLAIMED, TOUCH, JOYSTICK }

    private final NoutWave.Sample[] demos = NoutWave.demos();
    final NoutWave.Sample[] sources = demos.clone();
    final String[] sourceNames = DEMO_NAMES.clone();
    private final float[] rates = DEFAULT_RATES.clone();
    private final float[] radii = new float[NoutEngine.COUNT], angles = new float[NoutEngine.COUNT];
    private final NoutEngine.Motion[] motions = new NoutEngine.Motion[NoutEngine.COUNT];
    private final boolean[] looping = new boolean[NoutEngine.COUNT];
    private final boolean[] matching = new boolean[NoutEngine.COUNT];
    private final Button[] headButtons = new Button[NoutEngine.COUNT], sourceButtons = new Button[NoutEngine.COUNT];
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler();
    private final Runnable refresh = this::refreshStatus;
    private final ExecutorService captureWorker = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE);
                task.run();
            }, "NOUT USB sharing"));
    private NoutCapture capture;
    private View captureRoot;
    private Button captureButton;
    private AlertDialog captureDialog;
    private int captureRequest;
    private boolean captureStarting;
    private boolean requestingScreen, tabletTake, taking, savingTake, bothScreensTake;
    private Intent screenGrant;
    NoutAudio audio;
    int selectedHead, selectedSource, dragMode;
    private int pendingSlot, pendingImportRequest;
    private Intent pendingImport;
    private boolean loading, armed, groupMotion, started, warmthSuspendedByFocus, releaseFocusAfterPause;
    private NoutMotionTake take;
    private MotionInput motionInput = MotionInput.NONE;
    private long motionStartedAt;
    private AtomicBoolean micStop;
    private NoutDeck deck;
    private NoutPanels panels;
    NoutFieldScreen fieldScreen;
    private SharedPreferences prefs;
    private NoutStore store;
    private NoutStore.Project currentProject;
    private NoutBrowser browser;
    private MediaPlayer preview;
    private String previewId;
    private AudioManager audioManager;
    private AudioFocusRequest focus;
    private Button play, libraryButton, projectsButton, load, mic, match, record, motion, clear, motionMode;
    private Button outputRateButton;
    private TextView outputFormat;
    private int outputRateChoice;
    private AudioDeviceInfo audiohub;
    private final AudioDeviceCallback outputDevices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] devices) {
            if (started) refreshOutputDevices();
        }

        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) {
            if (started) refreshOutputDevices();
        }
    };
    private NoutDropdown mode;
    private TextView status, projectTitle, readout, rateValue, sourceLabel, sourceLevel, outputLevel;
    private NoutSlider rate;
    private float shownRate = Float.NaN;
    private String message = "";
    private NoutPerformance performance;
    private PowerManager powerManager;
    private int thermalStatus;
    private long nextThermalCheck;
    private DisplayManager thorDisplays;
    private NoutThorPresentation thorPresentation;
    private NoutThorController thorController;
    private AlertDialog thorControllerEditor;
    private View thorControls;
    private final DisplayManager.DisplayListener thorDisplayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { showThorPresentation(); }
        @Override public void onDisplayChanged(int displayId) {
            if (thorPresentation == null) showThorPresentation();
        }
        @Override public void onDisplayRemoved(int displayId) {
            if (thorPresentation != null && thorPresentation.getDisplay().getDisplayId() == displayId) {
                stopThorPresentation();
            }
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        prefs = getSharedPreferences("nout", MODE_PRIVATE);
        performance = NoutPerformance.forThor(thorBuild());
        for (NoutWave.Sample sample : sources) sample.setPeakCount(performance.waveformPoints);
        store = new NoutStore(getFilesDir());
        browser = new NoutBrowser(this);
        audioManager = getSystemService(AudioManager.class);
        powerManager = getSystemService(PowerManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) {
                        warmthSuspendedByFocus = true;
                        refreshOutputWarmth();
                        stopPreview();
                        if (audio.playing || audio.auditioning()) stopPlayback();
                    }
                }, ui)
                .build();
        audio = new NoutAudio(sources, performance);
        audio.setOutputDb(savedOutputDb());
        if (thorBuild()) {
            int savedRate = prefs.getInt("outputRate", 0);
            outputRateChoice = savedRate == 48_000 || savedRate == 96_000 ? savedRate : 0;
            thorDisplays = getSystemService(DisplayManager.class);
            thorController = new NoutThorController(this);
        }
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
        deck.setRenderActive(true);
        warmthSuspendedByFocus = false;
        if (thorBuild()) {
            refreshOutputDevices();
            audioManager.registerAudioDeviceCallback(outputDevices, ui);
        }
        refreshOutputWarmth();
        if (thorDisplays != null) {
            thorDisplays.registerDisplayListener(thorDisplayListener, ui);
            showThorPresentation();
        }
        panels.startAutomation();
        refreshStatus();
    }

    @Override protected void onStop() {
        started = false;
        deck.setRenderActive(false);
        if (thorBuild()) audioManager.unregisterAudioDeviceCallback(outputDevices);
        panels.stopAutomation();
        refreshOutputWarmth();
        ui.removeCallbacks(refresh);
        if (thorDisplays != null) {
            thorDisplays.unregisterDisplayListener(thorDisplayListener);
            stopThorPresentation();
        }
        if (thorController != null) thorController.cancel();
        if (!requestingScreen) {
            stopTabletTake();
            dismissCaptureDialog();
            deck.cancel();
            if (fieldScreen != null) fieldScreen.cancelTouch();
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

    boolean thorBuild() { return "com.s3g.nout.thor".equals(getPackageName()); }
    int maxGrainDensity() { return performance.maxGrainDensity; }
    int visualFrameMs() { return performance.visualFrameMs; }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return handleThorKey(event) || super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return handleThorMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (thorPresentation == null && event.getActionMasked() == MotionEvent.ACTION_DOWN) clearControllerFocus();
        return super.dispatchTouchEvent(event);
    }

    boolean handleThorKey(KeyEvent event) { return thorController != null && thorController.key(event); }
    boolean handleThorTransport(KeyEvent event) {
        return thorController != null && thorController.transportKey(event);
    }
    boolean handleThorMotion(MotionEvent event) { return thorController != null && thorController.motion(event); }
    void cancelThorController() { if (thorController != null) thorController.cancel(); }
    void clearControllerFocus() { if (thorController != null) thorController.clearFocus(); }

    void routeThorEditorKeys(AlertDialog dialog) {
        if (thorController == null) return;
        dialog.setOnShowListener(shown -> thorControllerEditor = dialog);
        dialog.setOnKeyListener((ignored, code, event) -> thorController.key(event,
                (ViewGroup) dialog.getWindow().getDecorView()));
    }

    ViewGroup controllerEditor() {
        if (thorControllerEditor == null) return null;
        if (thorControllerEditor.isShowing()) return (ViewGroup) thorControllerEditor.getWindow().getDecorView();
        thorControllerEditor = null;
        return null;
    }

    ViewGroup controllerPanel() { return (ViewGroup) thorControls; }
    View controllerTab() { return panels.controllerTab(); }
    void controllerTogglePlay() { if (play.isEnabled()) play.performClick(); }
    boolean controllerClicking() { return thorController != null && thorController.clicking(); }

    AlertDialog.Builder alert() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        if (thorBuild()) builder.setOnKeyListener((dialog, code, event) -> handleThorTransport(event));
        return builder;
    }

    private void showThorPresentation() {
        if (thorDisplays == null || thorPresentation != null || deck == null || thorControls == null) return;
        for (Display display : thorDisplays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (display.getDisplayId() == Display.DEFAULT_DISPLAY || !display.isValid()) continue;
            NoutThorPresentation presentation = new NoutThorPresentation(this, display, deck, thorControls);
            presentation.setOnDismissListener(dialog -> {
                if (thorPresentation == presentation) thorPresentation = null;
            });
            try {
                presentation.show();
                thorPresentation = presentation;
            } catch (WindowManager.InvalidDisplayException unavailable) {
                presentation.dismiss();
            }
            break;
        }
    }

    private void stopThorPresentation() {
        NoutThorPresentation presentation = thorPresentation;
        thorPresentation = null;
        if (presentation != null && bothScreensTake && tabletTake) stopTabletTake();
        if (presentation != null) presentation.dismiss();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void buildInterface() {
        if (panels != null) panels.stopAutomation();
        boolean thor = thorBuild();
        if (thorPresentation != null) stopThorPresentation();
        thorControls = null;
        LinearLayout root = column();
        root.setBackgroundColor(thor ? PANEL : BACK);
        if (!thor) root.setPadding(dp(6), dp(5), dp(6), dp(3));
        deck = new NoutDeck(this);
        fieldScreen = thor ? new NoutFieldScreen(this, prefs) : null;

        LinearLayout sidebar = column();
        if (thor) {
            sidebar.setBackgroundColor(PanelStyle.BACK);
            sidebar.setPadding(0, dp(6), 0, dp(4));
        }
        int inset = panelInset();
        LinearLayout transport = row();
        transport.setPadding(inset, thor ? dp(4) : 0, inset, 0);
        libraryButton = button(thor ? "Browse" : "Library", this::showLibrary);
        projectsButton = button("Projects", browser::projects);
        captureButton = button("Capture", this::showCapture);
        updateCaptureButton();
        play = button("Play", () -> {
            if (audio.playing) pausePlayback();
            else if (acquireAudioFocus()) {
                message = "";
                audio.play(true);
                updateButtons();
                deck.invalidate();
                if (fieldScreen != null) fieldScreen.redraw();
            } else notice("Audio focus unavailable");
        });
        play.setSoundEffectsEnabled(false);
        Button[] order = thor ? new Button[]{play, libraryButton, projectsButton, captureButton}
                : new Button[]{libraryButton, projectsButton, captureButton, play};
        for (Button action : order) {
            distribute(transport, action);
        }
        if (thor) PanelStyle.action(play, PanelStyle.ACCENT, PanelStyle.BACK);
        else sidebar.addView(transport, new LinearLayout.LayoutParams(-1, -2));
        panels = new NoutPanels(this, prefs, buildDeckControls());
        LinearLayout.LayoutParams panelParams = new LinearLayout.LayoutParams(-1, 0, 1);
        panelParams.topMargin = thor ? 0 : dp(4);
        sidebar.addView(panels, panelParams);

        status = label("", 12, MUTED);
        status.setSingleLine();
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        projectTitle = label("", 13, MUTED);
        projectTitle.setSingleLine();
        projectTitle.setEllipsize(TextUtils.TruncateAt.END);
        if (thor) {
            LinearLayout info = row();
            info.setPadding(inset, 0, inset, 0);
            projectTitle.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            info.addView(projectTitle, new LinearLayout.LayoutParams(0, -1, 2));
            info.addView(status, new LinearLayout.LayoutParams(0, -1, 5));
            sidebar.addView(info, new LinearLayout.LayoutParams(-1, dp(23)));
            panelRule(sidebar, inset, 0);
            sidebar.addView(transport, new LinearLayout.LayoutParams(-1, -2));
            thorControls = sidebar;
        } else {
            LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, dp(22));
            statusParams.setMargins(inset, 0, inset, 0);
            sidebar.addView(status, statusParams);

            LinearLayout footer = row();
            footer.setPadding(inset, 0, inset, 0);
            projectTitle.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams projectParams = new LinearLayout.LayoutParams(0, -1, 1);
            projectParams.rightMargin = dp(10);
            footer.addView(projectTitle, projectParams);
            TextView title = label("NOUT", 18, INK);
            title.setLetterSpacing(.12f);
            title.setSingleLine();
            footer.addView(title, new LinearLayout.LayoutParams(-2, -1));
            sidebar.addView(footer, new LinearLayout.LayoutParams(-1, dp(27)));
        }

        ViewGroup workspace;
        if (thor) {
            FrameLayout stage = new FrameLayout(this);
            stage.addView(fieldScreen, new FrameLayout.LayoutParams(-1, -1));
            workspace = stage;
        } else {
            PanelPair pair = new PanelPair();
            pair.addView(deck);
            pair.addView(sidebar);
            workspace = pair;
        }
        root.addView(workspace, new LinearLayout.LayoutParams(-1, -1));
        captureRoot = root;
        setContentView(root);
        if (fieldScreen != null) {
            fieldScreen.start();
            panels.openTerrainControls();
        }
        updateButtons();
        if (thor && started) {
            showThorPresentation();
            panels.startAutomation();
        }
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
        alert().setTitle("Capture")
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
                NoutCapture server = new NoutCapture(getAssets(), NoutCapture.recordingFolder(getFilesDir()),
                        getCacheDir(), store, prefs::getAll, this::deleteSharedSample);
                ui.post(() -> {
                    if (isDestroyed() || request != captureRequest) {
                        server.close();
                        return;
                    }
                    capture = server;
                    captureStarting = false;
                    updateCaptureButton();
                    if (started) showCaptureCode();
                });
            } catch (IOException failure) {
                ui.post(() -> {
                    if (request != captureRequest || isDestroyed()) return;
                    captureStarting = false;
                    updateCaptureButton();
                    notice("USB sharing could not start: " + failure.getMessage());
                });
            }
        });
    }

    private void showCaptureCode() {
        captureDialog = alert().setTitle("USB sharing on")
                .setMessage("Pairing code " + capture.code + "\n\nOpen NOUT USB on your computer. This browser stays paired until sharing ends.")
                .setNeutralButton("Stop sharing", (dialog, which) -> stopCapture())
                .setNegativeButton("Record on tablet", (dialog, which) -> showTabletFormats())
                .setPositiveButton("Done", null)
                .show();
    }

    private void stopCapture() {
        captureRequest++;
        captureStarting = false;
        dismissCaptureDialog();
        if (capture != null) {
            capture.close();
            capture = null;
        }
        updateCaptureButton();
    }

    private void dismissCaptureDialog() {
        if (captureDialog != null) {
            captureDialog.dismiss();
            captureDialog = null;
        }
    }

    private void updateCaptureButton() {
        if (captureButton == null) return;
        captureButton.setEnabled(!captureStarting && !requestingScreen && !savingTake && (!tabletTake || taking));
        captureButton.setText(savingTake ? "Saving…" : tabletTake ? (taking ? "Stop take" : "Starting…") :
                capture == null ? "Capture" : "Capture on");
    }

    private void showTabletFormats() {
        if (tabletTake || requestingScreen) return;
        boolean thor = thorBuild();
        String[] formats = thor ? new String[]{"Upper screen + stereo audio · MP4",
                "Both screens + stereo audio · MP4", "Stereo audio only · WAV"}
                : new String[]{"Video + stereo audio · MP4", "Stereo audio only · WAV"};
        alert().setTitle("Record on tablet").setItems(formats, (dialog, choice) -> {
            if (choice < formats.length - 1) requestTabletVideo(choice == 1);
            else beginTabletWav();
        }).setNegativeButton("Cancel", null).show();
    }

    private void requestTabletVideo(boolean bothScreens) {
        if (Build.VERSION.SDK_INT < 29) { notice("Video recording needs Android 10 or newer."); return; }
        alert().setTitle("Record the NOUT screen")
                .setMessage((bothScreens ? "The video stacks both displays with an animated Thor controller overlay."
                        : "The video records the display while NOUT is open.") + " Leaving NOUT ends the take.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue", (dialog, which) -> {
                    bothScreensTake = bothScreens;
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
        startGrantedVideo(grant, SystemClock.uptimeMillis() + 2500);
    }

    private void startGrantedVideo(Intent grant, long deadline) {
        if (isDestroyed()) return;
        if (!started || savingTake) {
            finishTabletTake("Recording stopped before it could start.");
            return;
        }
        int width = captureRoot.getWidth(), height = captureRoot.getHeight();
        if (bothScreensTake && captureRoot.getDisplay() != null) {
            // Projection mirrors the whole upper display even while consent is changing its window insets.
            Point upper = new Point();
            captureRoot.getDisplay().getRealSize(upper);
            width = upper.x;
            height = upper.y;
        }
        Window lowerWindow = bothScreensTake && thorPresentation != null ? thorPresentation.getWindow() : null;
        View lower = lowerWindow == null ? null : lowerWindow.peekDecorView();
        if (width <= 0 || height <= 0 || bothScreensTake && (lower == null || !lower.isAttachedToWindow()
                || lower.getWidth() <= 0 || lower.getHeight() <= 0)) {
            if (SystemClock.uptimeMillis() < deadline) ui.postDelayed(() -> startGrantedVideo(grant, deadline), 33);
            else finishTabletTake("The NOUT displays are unavailable for recording.");
            return;
        }
        ResultReceiver results = new ResultReceiver(ui) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                if (code == NoutRecordService.STARTED) tabletTakeStarted();
                else finishTabletTake(data.getString("message"));
            }
        };
        try {
            Intent service = new Intent(this, NoutRecordService.class).putExtra("grant", grant)
                    .putExtra("reply", results).putExtra("width", width).putExtra("height", height);
            if (bothScreensTake) {
                Bundle screens = new Bundle();
                // The recorder service runs in the app process and uses our live presentation window.
                screens.putBinder(NoutRecordService.LOWER_SCREEN, new NoutDualScreenVideo.Source(
                        lowerWindow, width, height, lower.getWidth(), lower.getHeight(), thorController.captureControls));
                service.putExtras(screens);
            }
            startForegroundService(service);
        } catch (RuntimeException failure) {
            finishTabletTake("Could not start screen recording.");
        }
    }

    private void beginTabletWav() {
        beginTabletTake();
        try {
            NoutTake.start(NoutCapture.recordingFolder(getFilesDir()), null, null, ui, 0, 0, 0,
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
        requestingScreen = tabletTake = taking = savingTake = bothScreensTake = false;
        if (isDestroyed()) return;
        updateCaptureButton();
        notice(result);
        android.widget.Toast.makeText(this, result, android.widget.Toast.LENGTH_SHORT).show();
    }

    private LinearLayout buildDeckControls() {
        LinearLayout controls = column();
        addSectionHeading(controls, "HEAD");
        LinearLayout heads = row();
        for (int head = 0; head < headButtons.length; head++) {
            final int index = head;
            headButtons[head] = selectionButton("H" + (head + 1), () -> selectHead(index));
            distribute(heads, headButtons[head]);
        }
        controls.addView(heads);
        readout = label("", 13, MUTED);
        readout.setSingleLine();
        readout.setEllipsize(TextUtils.TruncateAt.END);
        controls.addView(readout, new LinearLayout.LayoutParams(-1, dp(thorBuild() ? 25 : 30)));
        LinearLayout rateRow = row();
        rateRow.addView(label(thorBuild() ? "RATE" : "Rate", 14, INK));
        rateValue = label("", 14, ACTIVE);
        rateValue.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        rateRow.addView(rateValue, new LinearLayout.LayoutParams(0, -1, 1));
        LinearLayout rateField = thorBuild() ? column() : controls;
        rateField.addView(rateRow, new LinearLayout.LayoutParams(-1, dp(22)));
        rate = new NoutSlider(this);
        shownRate = Float.NaN;
        rate.setMax(160);
        if (thorBuild()) rate.setKeyProgressIncrement(10);
        rate.setContentDescription("Head playback rate");
        rate.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;

            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser) return;
                int head = selectedHead;
                float speed = (value - 80) / 40f;
                rates[head] = speed;
                sendRate(head);
                if (!dragging) persistRate(head);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                persistRate(selectedHead);
            }
        });
        rateField.addView(rate, new LinearLayout.LayoutParams(-1, dp(thorBuild() ? 32 : 39)));
        mode = new NoutDropdown(this, "Drag mode", DRAG_NAMES, value -> {
            dragMode = value;
            updateButtons();
        });
        Button reverse = button("Reverse", () -> changeSpeed(-rates[selectedHead]));
        Button normalRate = button("1×", () -> changeSpeed(1f));
        motionMode = button("Head", () -> {
            groupMotion = !groupMotion;
            updateButtons();
        });
        record = button("Rec", () -> {
            if (thorBuild()) {
                long time = SystemClock.uptimeMillis();
                if (take != null) finishMotionTake(false, time);
                else beginMotionTake(selectedHead, MotionInput.UNCLAIMED,
                        dragMode != ANGLE, dragMode != RADIUS, time);
            } else if (take == null) {
                armed = !armed;
                updateButtons();
            }
        });
        motion = button("Loop off", () -> changeMotion(false));
        clear = button("Clear", () -> changeMotion(true));
        if (thorBuild()) {
            panelRule(controls, 0, 4);
            LinearLayout playback = row();
            playback.addView(rateField, new LinearLayout.LayoutParams(0, -2, 4));
            LinearLayout manual = row();
            for (Button control : new Button[]{mode.button, reverse, normalRate}) distribute(manual, control);
            ((LinearLayout.LayoutParams) mode.button.getLayoutParams()).weight = 1.45f;
            ((LinearLayout.LayoutParams) reverse.getLayoutParams()).weight = 1.15f;
            ((LinearLayout.LayoutParams) normalRate.getLayoutParams()).weight = .7f;
            LinearLayout.LayoutParams manualSize = new LinearLayout.LayoutParams(0, -2, 6);
            manualSize.leftMargin = dp(8);
            playback.addView(manual, manualSize);
            controls.addView(playback);
            addSectionHeading(controls, "MOTION");
            LinearLayout performance = row();
            for (Button control : new Button[]{motionMode, record, motion, clear}) {
                distribute(performance, control);
            }
            controls.addView(performance);
        } else {
            LinearLayout manual = row();
            distribute(manual, mode.button);
            distribute(manual, reverse);
            distribute(manual, normalRate);
            controls.addView(manual);
            controls.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
            addSectionHeading(controls, "MOTION");
            LinearLayout motionRow = row();
            distribute(motionRow, motionMode);
            distribute(motionRow, record);
            distribute(motionRow, motion);
            distribute(motionRow, clear);
            controls.addView(motionRow);
            controls.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        }
        addSectionHeading(controls, "SOURCES");
        LinearLayout rings = row();
        for (int slot = 0; slot < sourceButtons.length; slot++) {
            final int index = slot;
            sourceButtons[slot] = selectionButton(slotName(index), () -> {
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
        sourceLevel = label("", 12, MUTED);
        sourceLevel.setSingleLine();
        sourceLevel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout sourceActions = row();
        load = button("Import WAV", () -> pickWav(false));
        mic = button("Record mic", this::requestMic);
        distribute(sourceActions, load);
        distribute(sourceActions, mic);
        match = button("Match level", this::toggleMatch);
        distribute(sourceActions, match);
        if (thorBuild()) {
            LinearLayout details = column();
            details.addView(sourceLabel, new LinearLayout.LayoutParams(-1, dp(24)));
            details.addView(sourceLevel, new LinearLayout.LayoutParams(-1, dp(24)));
            LinearLayout footer = row();
            footer.addView(details, new LinearLayout.LayoutParams(0, dp(48), 4));
            LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(0, -2, 7);
            actionParams.leftMargin = dp(8);
            footer.addView(sourceActions, actionParams);
            controls.addView(footer);
        } else {
            controls.addView(sourceLabel, new LinearLayout.LayoutParams(-1, dp(30)));
            controls.addView(sourceLevel, new LinearLayout.LayoutParams(-1, dp(24)));
            controls.addView(sourceActions);
        }

        return controls;
    }

    private int savedOutputDb() {
        return NoutEngine.boundOutputDb(prefs.getInt("outputDb", NoutEngine.OUTPUT_DEFAULT_DB));
    }

    void buildOutputControl(LinearLayout controls) {
        LinearLayout outputRow = row();
        outputRow.addView(label("Level", 14, INK));
        int initialDb = savedOutputDb();
        TextView value = label(outputText(initialDb), 14, ACTIVE);
        value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        outputRow.addView(value, new LinearLayout.LayoutParams(0, -1, 1));
        controls.addView(outputRow, new LinearLayout.LayoutParams(-1, dp(22)));

        SeekBar output = new NoutSlider(this);
        output.setContentDescription("Output gain");
        output.setMax(NoutEngine.OUTPUT_MAX_DB - NoutEngine.OUTPUT_MIN_DB);
        output.setProgress(initialDb - NoutEngine.OUTPUT_MIN_DB);
        output.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int db = progress + NoutEngine.OUTPUT_MIN_DB;
                value.setText(outputText(db));
                audio.setOutputDb(db);
                prefs.edit().putInt("outputDb", db).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        controls.addView(output, new LinearLayout.LayoutParams(-1, dp(39)));
        outputLevel = label("Peak —   RMS —", 12, MUTED);
        if (thorBuild()) {
            controls.addView(outputLevel, new LinearLayout.LayoutParams(-1, dp(34)));
            LinearLayout rateRow = row();
            rateRow.addView(label("Output sample rate", 14, INK),
                    new LinearLayout.LayoutParams(0, dp(34), 1));
            outputRateButton = button("", this::chooseOutputRate);
            outputRateButton.setContentDescription("Choose output sample rate");
            rateRow.addView(outputRateButton, new LinearLayout.LayoutParams(dp(128), dp(34)));
            controls.addView(rateRow);
            outputFormat = label("", 12, MUTED);
            outputFormat.setSingleLine();
            outputFormat.setEllipsize(TextUtils.TruncateAt.END);
            controls.addView(outputFormat, new LinearLayout.LayoutParams(-1, dp(24)));
            refreshOutputSettings();
        } else {
            controls.addView(outputLevel, new LinearLayout.LayoutParams(-1, dp(24)));
        }
    }

    private void refreshOutputSettings() {
        if (outputRateButton == null) return;
        String rateText = outputRateChoice == 0 ? "Auto" : (outputRateChoice / 1000) + " kHz";
        if (!rateText.contentEquals(outputRateButton.getText())) outputRateButton.setText(rateText);
        outputRateButton.setEnabled(canChangeOutputRate());
        String formatText = "Output closed";
        if (audio.active && audio.outputRate > 0) {
            String name = audio.outputDeviceName;
            if (name.equals("USB-Audio - Audiohub 2x4")) name = "Audiohub";
            if (name.isEmpty()) name = audio.oboeActive ? "Oboe" : "AudioTrack";
            formatText = name + " · " + audio.outputRate / 1000 + " kHz · "
                    + (audio.fast ? "Fast" : "Standard")
                    + (audio.outputRateFallback ? " · 96 kHz unavailable" : "");
        }
        if (!formatText.contentEquals(outputFormat.getText())) outputFormat.setText(formatText);
    }

    private boolean canChangeOutputRate() {
        return !audio.oboeRequested() && !audio.playing && !audio.auditioning()
                && (!audio.active || audio.outputIdle) && !micBusy()
                && !requestingScreen && !tabletTake && NoutTake.active == null;
    }

    private void chooseOutputRate() {
        if (!canChangeOutputRate()) return;
        String[] labels = audiohub == null ? new String[]{"Auto", "48 kHz"}
                : new String[]{"Auto", "48 kHz", "96 kHz"};
        int initial = outputRateChoice == 48_000 ? 1 : outputRateChoice == 96_000
                && audiohub != null ? 2 : outputRateChoice == 0 ? 0 : -1;
        alert().setTitle("Output sample rate")
                .setSingleChoiceItems(labels, initial, (dialog, selection) -> {
                    dialog.dismiss();
                    if (!canChangeOutputRate() || selection == 2 && audiohub == null) return;
                    outputRateChoice = selection == 0 ? 0 : selection == 1 ? 48_000 : 96_000;
                    prefs.edit().putInt("outputRate", outputRateChoice).apply();
                    audio.configureOutput(outputRateChoice, audiohub);
                    refreshOutputSettings();
                }).setNegativeButton("Cancel", null).show();
    }

    private void refreshOutputDevices() {
        audiohub = NoutAudio.findFastAudiohub(audioManager);
        audio.configureOutput(outputRateChoice, audiohub);
    }

    static String outputText(int db) {
        return (db > 0 ? "+" : "") + db + " dB";
    }

    void captureHeadPosition() {
        int head = selectedHead;
        NoutEngine.Head cursor = audio.engine.heads[head];
        float phase = cursor.phaseOf(Math.round(cursor.radius));
        angles[head] = phase;
        prefs.edit().putFloat("angle" + head, phase).apply();
        audio.setCuePosition(head, phase);
    }

    boolean micBusy() { return micStop != null; }

    private boolean beginMotionTake(int head, MotionInput input, boolean radial, boolean angular, long time) {
        if (loading || micBusy() || take != null) return false;
        take = new NoutMotionTake(time, groupMotion);
        motionInput = input;
        motionStartedAt = time;
        NoutEngine.Head cursor = audio.engine.heads[head];
        float radius = cursor.radius;
        float angle = cursor.phaseOf(Math.round(radius));
        radii[head] = radius;
        angles[head] = angle;
        take.grab(head, radial, angular, time);
        take.write(head, radius, angle, time);
        updateButtons();
        return true;
    }

    private void finishMotionTake(boolean cancelled, long time) {
        NoutMotionTake activeTake = take;
        if (activeTake == null) return;
        long finishedAt = thorBuild()
                ? Math.max(time, motionStartedAt + NoutMotionTake.MIN_MS) : time;
        NoutEngine.Motion[] result = cancelled ? null
                : activeTake.finish(finishedAt, groupMotion ? NoutStore.newId() : null);
        take = null;
        motionInput = MotionInput.NONE;
        motionStartedAt = 0;
        armed = false;
        int changed = 0;
        if (result != null) {
            for (int index = 0; index < result.length; index++) {
                if (result[index] == null) continue;
                motions[index] = result[index];
                looping[index] = true;
                changed |= 1 << index;
            }
        }
        if (changed != 0) saveMotions(changed);
        if (Integer.bitCount(changed) > 1) notice("Recorded " + Integer.bitCount(changed) + " heads");
        updateButtons();
    }

    void triggerExciter(int head, NoutPlayback.Mode mode, int event) {
        if (event != NoutPlayback.DAMP && !prepareExciterAudition()) return;
        audio.triggerExciter(head, mode, event);
        updateButtons();
    }

    void previewExciter(int head) {
        if (!audio.playing && prepareExciterAudition()) audio.previewExciter(head);
    }

    private boolean prepareExciterAudition() {
        if (loading || micBusy()) return false;
        stopPreview();
        if (!audio.playing && !audio.auditioning() && !acquireAudioFocus()) return false;
        if (!audio.playing) releaseFocusAfterPause = true;
        return true;
    }

    private void beginHeadGesture(int head, boolean radial, boolean angular, MotionInput input, long time) {
        if (input != MotionInput.JOYSTICK || head != selectedHead) selectHead(head);
        if (!audio.playing && !audio.auditioning()) stopPreview();
        if (audio.playing || audio.auditioning() || acquireAudioFocus()) {
            audio.audition(head, true);
            if (input == MotionInput.TOUCH && panels.engineMode(head) == NoutPlayback.Mode.FISSURE) {
                if (!audio.playing) releaseFocusAfterPause = true;
                audio.triggerExciter(head, NoutPlayback.Mode.FISSURE, NoutPlayback.STRIKE);
            }
        }
        if (take == null) return;
        claimMotionInput(input);
        take.grab(head, radial, angular, time);
        NoutEngine.Head cursor = audio.engine.heads[head];
        take.write(head, cursor.radius, cursor.phaseOf(Math.round(cursor.radius)), time);
        updateButtons();
    }

    void grab(int head, boolean radial, boolean angular, long time) {
        if (!thorBuild() && armed && take == null) {
            beginMotionTake(head, MotionInput.TOUCH, radial, angular, time);
        }
        beginHeadGesture(head, radial, angular, MotionInput.TOUCH, time);
    }

    void drag(int head, float radius, float phase, boolean angular, float capturedAngle, long time) {
        claimMotionInput(MotionInput.TOUCH);
        drag(head, radius, phase, angular, capturedAngle, time, Float.NaN);
    }

    private void claimMotionInput(MotionInput input) {
        if (take != null && motionInput == MotionInput.UNCLAIMED) motionInput = input;
    }

    private void drag(int head, float radius, float phase, boolean angular, float capturedAngle,
                      long time, float angularVelocity) {
        if (radius >= 0) radii[head] = radius;
        if (angular && phase >= 0) angles[head] = phase;
        if (take != null) take.write(head, radius, capturedAngle, time);
        audio.move(head, radius, phase, true, angular, time, angularVelocity);
    }

    private void releaseHeadGesture(int head, boolean cancelled, long time, MotionInput input) {
        audio.move(head, -1, -1, false, false, time, 0);
        boolean auditioning = audio.auditioning();
        audio.audition(head, false);
        if (auditioning && !audio.auditioning() && !audio.playing) audioManager.abandonAudioFocusRequest(focus);
        prefs.edit().putFloat("radius" + head, radii[head]).putFloat("angle" + head, angles[head]).apply();
        if (take == null) return;
        claimMotionInput(input);
        take.release(head);
        if (motionInput == input && (cancelled || input == MotionInput.TOUCH)) {
            finishMotionTake(cancelled, time);
        }
    }

    void release(int head, boolean cancelled, long time) {
        releaseHeadGesture(head, cancelled, time, MotionInput.TOUCH);
    }

    void selectHead(int head) {
        if (head != selectedHead && thorController != null) {
            thorController.zoneHeadChanged();
            panels.selectLayersHead(head);
        }
        selectedHead = head;
        if (fieldScreen != null) fieldScreen.refreshEditor();
        updateButtons();
        panels.refresh();
    }

    boolean controllerBeginHead(int head, long time) {
        if (loading || micBusy()) return false;
        beginHeadGesture(head, true, true, MotionInput.JOYSTICK, time);
        return true;
    }

    void controllerMoveHead(int head, float radius, float phase, float angularVelocity, long time) {
        claimMotionInput(MotionInput.JOYSTICK);
        drag(head, radius, phase, true, phase, time, angularVelocity);
    }

    void controllerEndHead(int head, boolean cancelled, long time) {
        if (!cancelled) {
            NoutEngine.Head cursor = audio.engine.heads[head];
            radii[head] = cursor.radius;
            angles[head] = cursor.phaseOf(Math.round(cursor.radius));
        }
        releaseHeadGesture(head, cancelled, time, MotionInput.JOYSTICK);
    }
    boolean controllerHeadRecording() { return take != null; }
    float controllerHeadRadius(int head) { return audio.engine.heads[head].radius; }
    float controllerHeadPhase(int head) {
        NoutEngine.Head cursor = audio.engine.heads[head];
        return cursor.phaseOf(Math.round(cursor.radius));
    }
    boolean controllerPositionReady() { return !loading && !micBusy(); }
    void controllerSeekHead(int head, float radius, float phase, long time) {
        if (!controllerPositionReady() || take != null) return;
        thorController.releaseForSeek(head, time);
        deck.releaseHead(head, time);
        radii[head] = radius;
        angles[head] = phase;
        looping[head] = false;
        prefs.edit().putFloat("radius" + head, radius).putFloat("angle" + head, phase)
                .putBoolean("loop" + head, false).apply();
        audio.seekHead(head, radius, phase);
        updateButtons();
        deck.invalidate();
    }
    void markCue(int cue) { panels.markCue(cue); }
    void triggerCue(int cue, long time) { panels.triggerCue(cue, time); }
    void controllerBeginLayersMove() { panels.controllerBeginLayersMove(); }
    void controllerMoveLayers(float dx, float dy, long time) { panels.controllerMoveLayers(dx, dy, time); }
    void controllerCommitLayers() { panels.controllerCommitLayers(); }
    boolean controllerCenterLayers() { return panels.controllerCenterLayers(); }

    void openTerrainControls() { if (panels != null) panels.openTerrainControls(); }
    int soundMode(int head) { return panels == null ? 0 : panels.engineMode(head).ordinal(); }
    int browserEngine(int head) { return soundMode(head); }
    void loadSoundMode(int head, int slot, int mode) {
        selectedSource = slot;
        selectHead(head);
        panels.setSoundEngine(head, mode);
        float phase = audio.engine.heads[head].phaseOf(slot);
        radii[head] = slot;
        angles[head] = phase;
        audio.seekHead(head, slot, phase);
        prefs.edit().putFloat("radius" + head, slot).putFloat("angle" + head, phase).apply();
        if (fieldScreen != null) fieldScreen.redraw();
    }

    void auditionSound() {
        if (!controllerPositionReady()) return;
        int head = selectedHead;
        NoutPlayback.Mode mode = panels.engineMode(head);
        if (mode.isExciter()) {
            triggerExciter(head, mode, NoutPlayback.STRIKE);
        } else if (audio.playing || prepareExciterAudition()) {
            audio.audition(head, true);
            ui.postDelayed(() -> audio.audition(head, false), 580);
        }
    }


    void cancelControllerLayerRecording(long time) { panels.cancelControllerLayerRecording(time); }
    void controllerRingsTouched() { if (thorController != null) thorController.ringsTouched(); }
    void controllerLayersTouched() { if (thorController != null) thorController.layersTouched(); }

    void invalidateDeck() { deck.invalidate(); }

    NoutPlayback.Mode engineMode(int head) {
        return panels == null ? NoutPlayback.Mode.LOOP : panels.engineMode(head);
    }

    int loopJoin() { return panels == null ? NoutEngine.DEFAULT_JOIN_MS : panels.loopJoin(); }
    boolean reverseHead(int head) {
        return (panels == null ? rates[head] : panels.effectiveRate(head, rates[head])) < 0;
    }

    boolean headAudible(int head) { return panels.audible(head); }

    private void changeSpeed(float speed) {
        int head = selectedHead;
        rates[head] = speed;
        sendRate(head);
        persistRate(head);
        updateButtons();
    }

    void sendRate(int head) {
        audio.setRate(head, rates[head]);
        if (head == selectedHead) refreshRate();
    }

    void refreshRate() {
        float base = rates[selectedHead];
        float live = panels == null ? base : panels.effectiveRate(selectedHead, base);
        rate.showValue(Math.round(rates[selectedHead] * 40) + 80, Math.round(live * 40) + 80);
        if (shownRate != live) {
            shownRate = live;
            rateValue.setText(speedText(live));
        }
    }

    void setMidiRate(int head, int position) {
        float speed = position / 40f;
        if (rates[head] == speed) return;
        rates[head] = speed;
        sendRate(head);
        persistRate(head);
    }

    private void persistRate(int head) { prefs.edit().putFloat("rate" + head, rates[head]).apply(); }

    private int motionTargets() {
        NoutEngine.Motion motion = motions[selectedHead];
        if (motion == null) return 0;
        if (!groupMotion || motion.clock == null) return 1 << selectedHead;
        int targets = 0;
        for (int head = 0; head < motions.length; head++) {
            if (motions[head] != null && motions[head].clock == motion.clock) targets |= 1 << head;
        }
        return targets;
    }

    private int loopsOn(int targets) {
        int enabled = 0;
        for (int head = 0; head < looping.length; head++) {
            if (looping[head]) enabled |= 1 << head;
        }
        return enabled & targets;
    }

    private void changeMotion(boolean erase) {
        int targets = motionTargets();
        boolean enable = !erase && loopsOn(targets) != targets;
        for (int head = 0; head < motions.length; head++) {
            if ((targets & (1 << head)) == 0) continue;
            if (erase) motions[head] = null;
            looping[head] = enable;
        }
        saveMotions(targets);
        updateButtons();
    }

    private void saveMotions(int changed) {
        NoutEngine.Motion[] saved = motions.clone();
        boolean[] enabled = looping.clone();
        SharedPreferences.Editor editor = prefs.edit();
        try {
            for (int head = 0; head < saved.length; head++) {
                if ((changed & (1 << head)) == 0) continue;
                NoutEngine.Motion gesture = saved[head];
                editor.putFloat("rate" + head, rates[head]).putBoolean("loop" + head, enabled[head]);
                writeMotionTrack(editor, "points" + head, gesture == null ? null : gesture.radii);
                writeMotionTrack(editor, "angles" + head, gesture == null ? null : gesture.angles);
                if (gesture == null) editor.remove("length" + head);
                else editor.putInt("length" + head, gesture.durationMs);
                if (gesture == null || gesture.clock == null) editor.remove("motionGroup" + head);
                else editor.putString("motionGroup" + head, gesture.clock.id);
            }
        } catch (JSONException invalid) { return; }
        editor.apply();
        audio.command(() -> {
            for (int head = 0; head < saved.length; head++) {
                if ((changed & (1 << head)) != 0) audio.engine.setMotion(head, saved[head], enabled[head]);
            }
        });
    }

    static void writeMotionTrack(SharedPreferences.Editor editor, String key, float[] values)
            throws JSONException {
        if (values == null) {
            editor.remove(key);
            return;
        }
        JSONArray points = new JSONArray();
        for (float point : values) points.put((double) point);
        editor.putString(key, points.toString());
    }

    float[] readMotionTrack(String key, float max) throws JSONException {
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
        Map<String, NoutEngine.MotionClock> clocks = new HashMap<>();
        for (int i = 0; i < rates.length; i++) {
            final int head = i;
            rates[head] = prefs.getFloat("rate" + head, DEFAULT_RATES[head]);
            radii[head] = prefs.getFloat("radius" + head, head);
            angles[head] = prefs.getFloat("angle" + head, NoutEngine.defaultAngle(head));
            audio.resetPosition(head, radii[head], angles[head], rates[head]);
            motions[head] = null;
            looping[head] = false;
            try {
                int duration = prefs.getInt("length" + head, 0);
                if (duration >= NoutMotionTake.MIN_MS && duration <= NoutMotionTake.MAX_MS) {
                    // The points key is the radius track in older saved takes.
                    float[] radii = readMotionTrack("points" + head, NoutEngine.COUNT - 1);
                    float[] angles = readMotionTrack("angles" + head, Math.nextDown(1f));
                    if (radii != null || angles != null) {
                        String groupId = prefs.getString("motionGroup" + head, null);
                        NoutEngine.MotionClock clock = null;
                        if (groupId != null && !groupId.isEmpty()) {
                            NoutEngine.MotionClock shared = clocks.get(groupId);
                            if (shared == null) {
                                shared = new NoutEngine.MotionClock(groupId, duration);
                                clocks.put(groupId, shared);
                            }
                            if (shared.durationMs == duration) clock = shared;
                        }
                        motions[head] = new NoutEngine.Motion(radii, angles, duration, clock);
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

    private void pausePlayback() {
        audio.play(false);
        audio.stopAuditions();
        releaseFocusAfterPause = true;
        updateButtons();
        deck.invalidate();
    }

    private void stopPlayback() {
        audio.stopPlayback();
        releaseFocusAfterPause = false;
        audioManager.abandonAudioFocusRequest(focus);
        updateButtons();
    }

    private void refreshOutputWarmth() {
        audio.keepOutputOpen(started && !micBusy() && !warmthSuspendedByFocus);
    }

    private boolean acquireAudioFocus() {
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false;
        releaseFocusAfterPause = false;
        warmthSuspendedByFocus = false;
        refreshOutputWarmth();
        return true;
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
            NoutWave.Sample sample = NoutWave.readImport(input);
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
        if (take != null) finishMotionTake(true, SystemClock.uptimeMillis());
        armed = false;
        stopPlayback();
        AtomicBoolean stop = new AtomicBoolean();
        micStop = stop;
        refreshOutputWarmth();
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

    static boolean isDemo(String id) { return id != null && id.matches("demo-[0-5]"); }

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

    void assignSample(int slot, NoutStore.Entry entry, Consumer<String> assigned) {
        stopPreview();
        work("Load sample", () -> loadSample(entry.id, new HashMap<>()), loaded -> {
            assignLoaded(slot, loaded);
            String note = loaded.entry.name + " loaded on ring " + slotName(slot);
            notice(note);
            assigned.accept(note);
        });
    }

    void showLibrary() {
        work("Sample library", () -> {
            List<NoutStore.Entry> entries = store.library();
            for (int demo = 0; demo < demos.length; demo++) entries.add(demoEntry(demo));
            return entries;
        }, browser::library);
    }

    void renameSample(NoutStore.Entry entry, String name) {
        work("Rename sample", () -> { store.rename(entry.id, name); return name; }, renamed -> {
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

    private boolean deleteSharedSample(String id) throws IOException {
        CompletableFuture<Boolean> deletion = new CompletableFuture<>();
        // Check on the UI thread after any preceding load has committed its ring assignment.
        // The file worker then orders deletion with new loads, renames and project saves.
        if (!ui.post(() -> {
            if (deletion.isDone()) return;
            if (isDestroyed() || loading || micBusy()) {
                deletion.complete(false);
                return;
            }
            files.execute(() -> {
                if (deletion.isDone()) return;
                try {
                    store.removeSample(id, NoutStore.snapshot(prefs.getAll()));
                    deletion.complete(true);
                } catch (IOException | RuntimeException failure) {
                    deletion.completeExceptionally(failure);
                }
            });
        })) return false;
        try {
            return deletion.get();
        } catch (InterruptedException stopped) {
            deletion.cancel(false);
            Thread.currentThread().interrupt();
            throw new IOException("Sharing stopped.", stopped);
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof IOException) throw (IOException) cause;
            throw new IOException("NOUT could not delete this sample.", cause);
        }
    }

    void preview(NoutStore.Entry entry) {
        if (preview != null) {
            boolean same = entry.id.equals(previewId);
            stopPreview();
            if (same) return;
        }
        stopPlayback();
        if (!acquireAudioFocus()) {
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
        alert().setTitle("Save changes to " + projectName() + "?")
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
        if (fieldScreen != null) fieldScreen.cancelTouch();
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
        if (thorController != null) thorController.cancel();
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
        motionInput = MotionInput.NONE;
        motionStartedAt = 0;
        armed = groupMotion = false;
        for (int slot = 0; slot < session.rings.length; slot++) {
            Loaded data = session.rings[slot];
            installSource(slot, data.sample, data.entry.name, data.match);
        }
        int db = savedOutputDb();
        audio.setOutputDb(db);
        buildInterface();
        restorePerformance();
        notice(session.project == null ? "New project" : "Opened " + session.project.name);
    }

    private interface FileTask<T> { T run() throws IOException; }

    private <T> void work(String title, FileTask<T> task, Consumer<T> done) {
        if (loading || micBusy()) return;
        loading = true;
        updateButtons();
        AlertDialog progress = alert().setTitle(title)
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
        sample.setPeakCount(performance.waveformPoints);
        sources[slot] = sample;
        sourceNames[slot] = name;
        matching[slot] = boost;
        audio.updateSample(slot, sample, boost);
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
            refreshOutputWarmth();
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
        audio.matchSource(slot, enabled);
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
            tab(headButtons[i], i == selectedHead, thorBuild() ? NoutDeck.COLORS[i] : ACTIVE);
            tab(sourceButtons[i], i == selectedSource, NoutDeck.COLORS[i]);
            sourceButtons[i].setEnabled(!busy);
        }
        load.setEnabled(!busy && !loading);
        match.setEnabled(!busy && !loading);
        shade(match, matching[selectedSource], ACTIVE);
        match.setContentDescription(matching[selectedSource] ? "Match level on" : "Match level off");
        mic.setEnabled(!loading && take == null && (!busy || !micStop.get()));
        mic.setText(busy ? "Stop mic" : "Record mic");
        mic.setContentDescription(busy ? "Stop microphone recording" : "Record built-in microphone to selected ring");
        shade(mic, busy, RECORD);
        mode.set(dragMode);
        mode.button.setEnabled(take == null);
        motionMode.setEnabled(!busy && take == null);
        motionMode.setText(groupMotion ? "Group" : "Head");
        motionMode.setContentDescription(groupMotion ? "Motion capture scope: Group" : "Motion capture scope: Single head");
        shade(motionMode, groupMotion, ACTIVE);
        boolean immediateRecord = thorBuild();
        record.setEnabled(!busy && !loading && (immediateRecord || take == null));
        record.setText(immediateRecord ? take != null ? "Stop rec" : "Rec"
                : take != null ? "Recording" : armed ? "Armed" : "Rec");
        record.setContentDescription(immediateRecord
                ? take != null ? "Stop motion recording and start its loop" : "Start motion recording now"
                : take != null ? "Recording motion"
                : armed ? "Disarm motion recording" : "Arm motion recording");
        shade(record, immediateRecord ? take != null : armed, RECORD);
        int targets = motionTargets();
        int enabled = loopsOn(targets);
        boolean linked = Integer.bitCount(targets) > 1;
        boolean canEdit = targets != 0 && !busy && take == null;
        motion.setEnabled(canEdit);
        String loopState = enabled == 0 ? "off" : enabled == targets ? "on" : "mixed";
        motion.setText("mixed".equals(loopState) ? "Mixed" : "Loop " + loopState);
        motion.setContentDescription((linked ? "Group loop " : "Motion loop ") + loopState);
        shade(motion, enabled != 0, ACTIVE);
        clear.setContentDescription(linked ? "Clear group motion" : "Clear head motion");
        clear.setEnabled(canEdit);
        refreshRate();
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
        String blend = mix == 0 || inner == NoutEngine.COUNT - 1 ? slotName(inner)
                : slotName(inner) + "→" + slotName(inner + 1) + " " + mix + "%";
        NoutEngine.Motion gesture = motions[selectedHead];
        String description = "";
        if (gesture != null) {
            description = String.format(Locale.US, " · %.1fs%s", gesture.durationMs / 1000f,
                    gesture.clock == null ? "" : " group");
        }
        readout.setText(blend + " · " + (int) (head.phaseOf(nearest) * 360) + "°" + description);
    }

    private void refreshStatus() {
        if (!started) return;
        if (releaseFocusAfterPause && (!audio.active || audio.outputIdle)
                && !audio.playing && !audio.auditioning()) {
            audioManager.abandonAudioFocusRequest(focus);
            releaseFocusAfterPause = false;
        }
        String shadowStatus = performance.high ? audio.nativeShadowStatus() : "";
        refreshOutputSettings();
        panels.refreshInspector();
        if (fieldScreen != null) fieldScreen.redraw();
        updateReadout();
        if (audio.active && !audio.outputIdle) {
            outputLevel.setText("Peak " + dbFs(audio.engine.outputPeak) + "   ·   RMS " + dbFs(audio.engine.outputRms));
        } else outputLevel.setText("Peak —   RMS —");
        if (!audio.error.isEmpty()) {
            play.setText("Play");
            status.setText(audio.error);
        } else if (audio.active && !audio.outputIdle) {
            if (performance.high) {
                long now = SystemClock.uptimeMillis();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && now >= nextThermalCheck) {
                    thermalStatus = powerManager.getCurrentThermalStatus();
                    nextThermalCheck = now + 1000;
                }
                status.setText(String.format(Locale.US,
                        "%s · %dk · %s%df · DSP %d/%d%% · u%d m%d · %s · %s",
                        audio.oboeActive ? "Oboe" : performance.label,
                        audio.outputRate / 1000, audio.fast ? "F" : "B",
                        audio.bufferFrames, audio.renderAveragePercent, audio.renderPeakPercent,
                        audio.underruns, audio.deadlineMisses, thermalText(thermalStatus), shadowStatus));
            } else {
                status.setText(String.format(Locale.US, "%d Hz · %s%d frames · underruns %d", audio.outputRate,
                        audio.fast ? "fast · " : "", audio.bufferFrames, audio.underruns));
            }
        } else if (!message.isEmpty()) {
            status.setText(message);
        } else if (audio.active && audio.outputIdle && performance.high) {
            status.setText((audio.oboeActive ? "Oboe" : "AudioTrack") + " · Output ready");
        } else {
            status.setText("Drag a head to scrub and blend");
        }
        ui.postDelayed(refresh, 125);
    }

    private void notice(String note) { message = note; status.setText(note); }
    private static String thermalText(int status) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "T —";
        switch (status) {
            case PowerManager.THERMAL_STATUS_LIGHT: return "T light";
            case PowerManager.THERMAL_STATUS_MODERATE: return "T moderate";
            case PowerManager.THERMAL_STATUS_SEVERE: return "T severe";
            case PowerManager.THERMAL_STATUS_CRITICAL: return "T critical";
            case PowerManager.THERMAL_STATUS_EMERGENCY: return "T emergency";
            case PowerManager.THERMAL_STATUS_SHUTDOWN: return "T shutdown";
            default: return "T cool";
        }
    }
    static String slotName(int slot) { return String.valueOf((char) ('A' + slot)); }
    private static String speedText(float speed) { return String.format(Locale.US, "%.2f×", speed); }
    int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    int panelInset() { return dp(thorBuild() ? 18 : SIDEBAR_INSET_DP); }
    LinearLayout column() { LinearLayout part = new LinearLayout(this); part.setOrientation(LinearLayout.VERTICAL); return part; }
    LinearLayout row() { LinearLayout part = new LinearLayout(this); part.setGravity(Gravity.CENTER_VERTICAL); return part; }
    TextView label(String text, int size, int color) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTypeface(thorBuild() ? PanelStyle.regular(this) : Typeface.MONOSPACE);
        if (thorBuild()) label.setIncludeFontPadding(false);
        label.setTextSize(size);
        label.setTextColor(panelInk(color));
        label.setGravity(Gravity.CENTER_VERTICAL);
        return label;
    }
    void addSectionHeading(LinearLayout page, String title) {
        panelRule(page, 0, dp(thorBuild() ? 4 : 6));

        TextView heading = label(title, 12, MUTED);
        int headingPadding = dp(thorBuild() ? 3 : 4);
        heading.setPadding(0, headingPadding, 0, headingPadding);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) heading.setAccessibilityHeading(true);
        page.addView(heading, new LinearLayout.LayoutParams(-1, -2));
    }

    void panelRule(LinearLayout page, int inset, int space) {
        View rule = new View(this);
        rule.setBackgroundColor(thorBuild() ? PanelStyle.LINE : SECTION_RULE);
        rule.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams ruleParams = new LinearLayout.LayoutParams(-1, dp(1));
        ruleParams.setMargins(inset, space, inset, 0);
        page.addView(rule, ruleParams);
    }

    private int panelInk(int color) {
        if (!thorBuild()) return color;
        if (color == ACTIVE) return PanelStyle.ACCENT;
        if (color == MUTED) return PanelStyle.DIM;
        return color == INK ? PanelStyle.TEXT : color;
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
        if (thorBuild()) PanelStyle.typography(button);
        if (action != null) button.setOnClickListener(view -> action.run());
        shade(button, false, ACTIVE);
        return button;
    }

    Button selectionButton(String text, Runnable action) {
        Button button = button(text, action);
        if (thorBuild()) NoutPanelNavigation.selectOnFocus(button);
        return button;
    }
    void shade(Button button, boolean selected, int color) {
        if (thorBuild()) {
            PanelStyle.action(button, selected ? panelInk(color) : PanelStyle.PANEL,
                    selected ? PanelStyle.BACK : PanelStyle.TEXT);
            button.setSelected(selected);
            button.setAlpha(button.isEnabled() ? 1f : .48f);
            return;
        }
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x33ffffff),
                new android.graphics.drawable.ColorDrawable(selected ? color : BUTTON), null));
        button.setTextColor(selected ? Color.rgb(14, 25, 28) : INK);
        button.setSelected(selected);
        button.setAlpha(button.isEnabled() ? 1f : .48f);
    }

    void tab(Button button, boolean selected, int color) {
        if (thorBuild()) PanelStyle.tab(button, selected, panelInk(color));
        else shade(button, selected, color);
    }
    void distribute(LinearLayout row, Button button) {
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(thorBuild() ? 42 : 44), 1);
        if (row.getChildCount() != 0) cell.leftMargin = dp(5);
        row.addView(button, cell);
    }

    private final class PanelPair extends ViewGroup {
        private int deckWidth, gap;
        PanelPair() { super(NoutActivity.this); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
            gap = Math.min(width, dp(6));
            int available = width - gap;
            int controlMinimum = Math.min(dp(320), available / 2);
            int desiredDeck = Math.min(available * 63 / 100, Math.max(height, available * 11 / 20));
            deckWidth = Math.min(desiredDeck, available - controlMinimum);
            int vertical = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
            getChildAt(0).measure(MeasureSpec.makeMeasureSpec(deckWidth, MeasureSpec.EXACTLY), vertical);
            getChildAt(1).measure(MeasureSpec.makeMeasureSpec(available - deckWidth, MeasureSpec.EXACTLY), vertical);
            setMeasuredDimension(width, height);
        }
        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int height = bottom - top;
            getChildAt(0).layout(0, 0, deckWidth, height);
            getChildAt(1).layout(deckWidth + gap, 0, right - left, height);
        }
    }

    /** Wide upper-screen workspace used only by the THOR package. */
    private final class ThorTopPair extends ViewGroup {
        private int ringSize, padSize, gap, padTop;

        ThorTopPair() { super(NoutActivity.this); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
            gap = Math.min(width, dp(8));
            int available = Math.max(0, width - gap * 2);
            ringSize = Math.min(height, available);
            padSize = Math.min(height, Math.max(0, available - ringSize));
            padTop = Math.max(0, (height - padSize) / 2);
            int exactRing = MeasureSpec.makeMeasureSpec(ringSize, MeasureSpec.EXACTLY);
            int exactPad = MeasureSpec.makeMeasureSpec(padSize, MeasureSpec.EXACTLY);
            getChildAt(0).measure(exactRing, exactRing);
            getChildAt(1).measure(exactPad, exactPad);
            setMeasuredDimension(width, height);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            getChildAt(0).layout(0, 0, ringSize, ringSize);
            int padLeft = ringSize + gap;
            getChildAt(1).layout(padLeft, padTop, padLeft + padSize, padTop + padSize);
        }
    }

}
