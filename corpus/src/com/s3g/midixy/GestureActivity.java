package com.s3g.midixy;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiInputPort;
import android.media.midi.MidiManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.AtomicFile;
import android.util.Log;
import android.util.SparseArray;
import android.view.Choreographer;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class GestureActivity extends Activity implements RoutModEditor.Host, RoutMidiInput.Listener {
    private static final String TAG = "S3GNOUT";
    private static final int STICK_SCRUB_POINTER = Integer.MAX_VALUE;
    private static final int CHOOSE_ROUT_FOLDER = 420, OPEN_ROUT_PROJECT = 421;
    private static final int OPEN_MATERIAL = 422, OPEN_MATERIAL_FOLDER = 423, OPEN_IMPULSE = 424;
    private TransformEditor transformEditor, impulsePicker;
    private static final ExecutorService MATERIAL_FILES = Executors.newSingleThreadExecutor(task ->
            new Thread(() -> {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                task.run();
            }, "SLAB Material"));
    private int importBank;
    private boolean importingMaterial, recordingClip, sampleEditor, corpusBrowserFromEditor;
    private int sampleEditorLane = -1, clipEditorFocus = -1, clipEditorLane = -1, clipEditorBank = -1;
    private int clipEditorPage;
    private NoutEditorNavigation corpusNavigation;
    private RoutFxEditor fxEditor;
    private NoutClipTimeline clipTimeline;
    private NoutSoundField[] sampleFields = new NoutSoundField[0];
    private NoutEnvelopePlot sampleEnvelopePlot;
    private int sampleSection, clipEditorSection;
    private static final int[] CORPUS_AMP = {NoutSamplePatch.AMP_ATTACK, NoutSamplePatch.AMP_CURVE,
            NoutSamplePatch.AMP_DECAY, NoutSamplePatch.AMP_SUSTAIN, NoutSamplePatch.AMP_RELEASE};
    private static final int[] CORPUS_FILTER = {NoutSamplePatch.FILTER_ATTACK, NoutSamplePatch.FILTER_CURVE,
            NoutSamplePatch.FILTER_DECAY, NoutSamplePatch.FILTER_SUSTAIN, NoutSamplePatch.FILTER_RELEASE,
            NoutSamplePatch.FILTER_CUTOFF, NoutSamplePatch.FILTER_RESONANCE,
            NoutSamplePatch.FILTER_PEAK, NoutSamplePatch.FILTER_AMOUNT};
    private int previewArticulation;
    private final Runnable endMaterialPreview = this::stopMaterialPreview;
    private static final String CORPUS_BROWSER_AUTO = "corpusBrowserAuto";
    private final java.util.BitSet clipWritten = new java.util.BitSet();
    private PercPage clipEditorMixer;
    private final String[] materialRequests = new String[GestureEngine.MIDI_BANKS];
    private final java.util.LinkedHashMap<String, NoutCorpus> materialCache =
            new java.util.LinkedHashMap<String, NoutCorpus>(12, .75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, NoutCorpus> eldest) {
                    return size() > GestureEngine.MIDI_BANKS;
                }
            };
    private static final int FOLDER_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static final String OUTPUT_BUFFER = "outputBuffer";
    private static final String PROJECT_TREE = "projectTree", PROJECT_FOLDER = "projectFolder";
    private static final String SAMPLE_FOLDER = "sampleFolder";
    private static final ExecutorService SCENE_FILES = Executors.newSingleThreadExecutor();
    private static RoutSceneLibrary.Working pendingWorking; // Accessed by the UI thread.
    private static final int BACKGROUND = 0xff11171a;
    private static final int SURFACE = 0xff171f23;
    private static final int CONTROL_PANEL = 0xff1d282c;
    private static final int SURFACE_EDGE = 0xff344549;
    private static final int TRANSPORT_ACTIVE = 0xff243339;
    private static final int INK = 0xffeef2e7;
    private static final int MUTED = 0xffa5b6b6;
    private static final int RECORD = 0xffffa89b;
    private static final int MAX_PATH_POINTS = 12;
    private static final int MIDI_MONITOR_LINES = 4;
    private static final int CONTROL_PANEL_GAP_DP = 6;
    private static final int THOR_LANES = 0, THOR_GROUPS = 1, THOR_CREATE = 2, THOR_SCENES = 3;
    private static final int THOR_SETUP = 4, THOR_PERC = 5, THOR_SYNTH = 6, THOR_MIDI_CC = 7, THOR_PAGE_COUNT = 8;
    private enum BankInstrument { MIDI_CC, TIME, SPECTRAL }
    private int sampleEditPage;
    private static final int SCENES_PER_PAGE = 6;
    private static final int SCENE_SLOT = 0xff293747, SCENE_CURRENT = 0xff3d5368;
    private static final int SCENE_NAV = 0xff33475a, SCENE_INACTIVE = 0xff202930;
    private static final int THOR_LANE_GAP_DP = 4, THOR_BUTTON_HEIGHT_DP = 42;
    private static final int EDIT_PATH = 0, EDIT_ROTATE = 1, EDIT_XY = 2;
    private static final int[] COLORS = {
            0xff8ee6ce, 0xffffa89b, 0xffbec5ff, 0xffeac582, 0xffb9dc8a, 0xff9ad6ff
    };

    private static final int[] PERC_COLORS = {
            0xffff866f, 0xffc896ff, 0xffffd55e, 0xff75efd9, 0xff8ea8ff, 0xffffa65d
    };
    private final int[] laneColors = COLORS.clone();

    private GestureEngine engine;
    private GestureEngine[] banks;
    private int activeBank;
    private final int[] bankSelections = new int[GestureEngine.MIDI_BANKS];
    private final int[] laneEditorSelections = new int[GestureEngine.MIDI_BANKS];
    private final int[] bankPads = new int[GestureEngine.MIDI_BANKS];
    private final byte[] midiBytes = new byte[GestureEngine.MIDI_BUFFER_BYTES];
    private final RoutMidiNotes[] noteBanks = new RoutMidiNotes[GestureEngine.MIDI_BANKS];
    private final RoutMidiNotes.Wire noteWire = this::sendNote;
    private final RoutPercussion.HitSink[] strikeSinks = new RoutPercussion.HitSink[GestureEngine.MIDI_BANKS];
    private GestureMidiMap midiMap;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final RoutPercussionAudio percussionAudio = new RoutPercussionAudio(handler, this::refreshAudioOutput,
            () -> handler.post(() -> { if (this.started) toast("SLAB audio output stopped"); }));
    private final RoutPercussion.Clock tempoClock = new RoutPercussion.Clock();
    private int masterLevel = 100;
    private TextView audioStatus;
    private Button bankClipButton;
    private Button audioRestart;
    private Button outputBuffer, outputJack;
    private TextView outputTrimValue;
    private SeekBar outputTrimSlider;
    private enum PercPage { SOUND, MIX, EQ, SENDS, FX }
    private PercPage percPage = PercPage.SOUND, synthPage = PercPage.SOUND, previousNotePage = PercPage.MIX;
    private final java.util.EnumMap<PercPage, RoutMixerNavigation.Position> mixerFocus =
            new java.util.EnumMap<>(PercPage.class);
    private RoutMixerNavigation mixerNavigation;
    private BankMeter[] bankMeters;
    private final Runnable meterUpdate = this::refreshBankMeters;
    private RoutModPatchView modPatch;
    private LinearLayout modReminder;
    private Button modReminderButton;
    private ScrollView modReminderList;
    private int reminderBank = -1;
    private List<RoutModulation.Mapping> reminderRoutes;
    private PercPage mixerPage;
    private TextView ccChannels;
    private Button ccFormat, ccSpatial;
    private enum BankOverlay { NONE, MIXER, TEMPO, OUTPUT, EFFECT, SYNTH_EFFECT, EDITOR, BROWSER, CLIP }
    private enum SynthEffect { ENSEMBLE, DRIVE }
    private static final class BankView {
        final PercPage page;
        final BankOverlay overlay;
        final RoutPercussionMix.Bus bus;
        final SynthEffect synthEffect;

        BankView(PercPage page, BankOverlay overlay, RoutPercussionMix.Bus bus, SynthEffect synthEffect) {
            this.synthEffect = synthEffect;
            this.page = page;
            this.overlay = overlay;
            this.bus = bus;
        }
    }
    private BankView carriedBankView;
    private boolean editingOutput;
    private RoutDrumEditor drumEditor;
    private RoutDrumEditor.Page drumEditPage = RoutDrumEditor.Page.AMP, synthEditPage = RoutDrumEditor.Page.AMP;
    private boolean movingPercussionNodes;
    private RoutPercussionMix.Settings percEffects = RoutPercussionMix.Settings.DEFAULT;
    private RoutPercussionMix.Bus editingBus;
    private SynthEffect editingSynthEffect;
    private RoutSoundBrowser soundBrowser;
    private boolean readingDrumPresets, readingSynthPresets;
    private List<RoutDrumPresets.Preset> savedDrumPresets, savedSynthPresets;
    private final Runnable releaseSynthAudition = () -> percussionAudio.previewSynth(null, RoutSynth.REST);
    private Button midiBankMode, percBankMode, synthBankMode, percTempo, percOutput, movePercussionNodes, undoButton;
    private Button synthRoot, synthScale, synthOctave, synthRange, synthOutput, synthTempo;
    private Button synthCellEdit, synthEdit, synthBrowse, synthInput, percEdit, percBrowse;
    private Button synthDelay, synthReverb, synthEnsemble, synthDrive, synthRotary, synthTape, tapeBrakeButton;
    private LinearLayout synthCellControls, synthPitchControls, synthSoundControls, synthEffectsControls;
    private final Button[] synthTabs = new Button[PercPage.values().length];
    private SeekBar synthSize;
    private TextView synthSizeLabel;
    private boolean movingSynthCells, editingDrift;
    private LinearLayout driftControls;
    private Button driftToggle, driftFreeze;
    private boolean editingScreen, movingScreen;
    private LinearLayout screenControls;
    private SieveMapView sievePreview;
    private UpperSlider sieveCutoff;
    private final UpperSlider[] sieveShape = new UpperSlider[6];
    private Button sieveLayoutTab, sieveResponseTab, sieveResponse;
    private LinearLayout sieveLayoutControls, sieveResponseControls;
    private ScrollView sieveScroll;
    private boolean configuringSieve;
    private int pickedHole;
    private Button sieveHole;
    private final Button[] spacingButtons = new Button[SlabSieveLayout.SPACINGS];
    private UpperSlider configSize, holeSize;
    private Button screenPower, screenMove;
    private UpperSlider screenX, screenY, screenAngle, screenOpening;
    private UpperSlider driftAmount, driftSettle;
    private int selectedSynthCell;
    private final Button[] percTabs = new Button[PercPage.values().length];
    private final Button[] effectTabs = new Button[RoutPercussionMix.ALL_EFFECTS.length];
    private final Button[] mixerNodes = new Button[RoutPercussion.PADS];
    private LinearLayout percNodes, percSoundControls, percEffectControls;
    private boolean editingTempo;
    private FrameLayout upperSurfaces;
    private View upperPanel;
    private boolean showHelpers = true;
    private static final class EditState {
        final GestureScenes.Scene scene;
        RoutSceneLibrary.Entry entry;

        EditState(GestureScenes.Scene scene, RoutSceneLibrary.Entry entry) {
            this.scene = scene;
            this.entry = entry;
        }

        boolean sameEdit(EditState other) {
            boolean sameEntry = entry == other.entry
                    || entry != null && other.entry != null && entry.file.equals(other.entry.file);
            return sameEntry && scene.sameEdit(other.scene);
        }
    }

    private final RoutHistory<EditState> edits = new RoutHistory<>();
    private final RoutHistory<RoutSceneChain> chainEdits = new RoutHistory<>();
    private RoutClipboard clipboard;
    private int soundVariationPercent = 8;
    private Button redoButton;
    private RoutSceneLibrary.Entry currentScene, editingChain;
    private List<RoutSceneLibrary.Entry> sceneEntries = Collections.emptyList();
    private int scenePageIndex;
    private final Button[] scenePads = new Button[SCENES_PER_PAGE];
    private Button previousScenePage, nextScenePage, saveSceneButton, updateSceneButton, duplicateSceneButton;
    private TextView scenePageNumber, sceneEmpty;
    private View sceneGrid;
    private RoutSceneChain.Cursor chainCursor;
    private List<GestureScenes.Scene> chainScenes;
    private GestureEngine.PausedLoops[] chainPausedLoops;
    private long chainDraft;
    private volatile long chainLoadRequest;
    private boolean chainLoading;
    private ChainLaunch lastChain;
    private Runnable chainBack;
    private final Map<File, Button> chainLibraryButtons = new LinkedHashMap<>();
    private TextView chainStatus;
    private Button chainPlay, chainPause, chainStop, chainLoop, chainRewind, chainStopAndExit;
    private int chainStatusBeat;
    private final ArrayList<RoutSceneChain.Step> chainSteps = new ArrayList<>();
    private String chainTitle = "";
    private boolean chainLoops = true, chainOverlay, chainEditorVisible, chainHasInternalSound;
    private RoutSceneChain.Phrase scenePhrase = RoutSceneChain.Phrase.AUTO;
    private Button chainsButton;

    private static final class ChainLaunch {
        final String title;
        final File file;
        final long draft;
        final RoutSceneChain chain;

        ChainLaunch(String title, File file, long draft, RoutSceneChain chain) {
            this.title = title;
            this.file = file;
            this.draft = draft;
            this.chain = chain;
        }
    }
    private int selectedPad = -1;
    private final Button[] laneButtons = new Button[GestureEngine.LANES];
    private final LaneTile[] laneTiles = new LaneTile[GestureEngine.LANES];
    private final Runnable retry = this::scanMidi;
    private final Choreographer.FrameCallback frame = this::onFrame;
    private String midiInChoice = RoutMidiInput.AUTOMATIC, midiOutChoice = RoutMidiInput.AUTOMATIC;
    private String midiInLabel = "", midiOutLabel = "";
    private RoutMidiInput.Endpoint midiEndpoint, midiOpeningPort;
    private MidiManager midiManager;
    private MidiDevice midiDevice;
    private MidiInputPort midiPort;
    private RoutMidiInput midiInput;
    private RoutModEditor.Learn midiLearn;
    private final RoutModulationMixer modulationMixer = new RoutModulationMixer();
    private List<RoutModulation.Mapping> learnedMappings = java.util.Collections.emptyList();
    private final java.util.Map<String, int[]> midiModulation = new java.util.HashMap<>();
    private Button ccOutput;
    private SurfaceView surface;
    private GestureRingsView rings;
    private GestureSpaceView space;
    private Button fieldTab, ringsTab, spaceTab, pitchSpaceTab, pressureSpaceTab;
    private LinearLayout synthSpaceModes;
    private boolean synthSpacePitch = true;
    private LinearLayout header, captureRow, captureActions;
    private boolean ringsMode, spaceMode;
    private TextView connection;
    private String midiStatus = "Connecting USB MIDI…";
    private TextView touchReadout;
    private Button captureButton, captureModeButton;
    private Button clearAllButton;
    private Button rotateButton;
    private Button directionButton, seamButton, normalizeZButton, takeoverButton;
    private Button controlsDirectionButton, translationDirectionButton;
    private Button clearPathButton;
    private Button controlsButton, clearControlsButton;
    private Button translationButton, clearTranslationButton;
    private TextView speedLabel, controlsSpeedLabel, translationSpeedLabel;
    private TextView gainLabel, scaleLabel, angleLabel;
    private SeekBar speedBar, controlsSpeedBar, translationSpeedBar;
    private SeekBar gainBar, scaleBar, angleBar;
    private View inspector;
    private Button groupButton, clearGroupButton;
    private View pathActions;
    private View pathToolbar;
    private final Button[] groupTabs = new Button[GestureEngine.GROUPS];
    private RoutLoopTimeline groupShapeTimeline, groupXyTimeline;
    private View groupTransport;
    private Button groupMotionButton, clearGroupMotionButton, groupDirectionButton;
    private TextView groupRateLabel;
    private SeekBar groupRateBar;
    private LinearLayout groupMotionPage, groupBlendPage;
    private Button groupBlendToggle, blendFromButton, blendToButton;
    private TextView blendLabel, blendOutputLabel;
    private SeekBar blendBar;
    private boolean groupBlendVisible;
    private boolean grouping;
    private final Random seeds = new Random();
    private final ArrayList<GestureEngine.Sample> pathPoints = new ArrayList<>();
    private enum PathShape {
        RANDOM("Random path", 2, MAX_PATH_POINTS, "Tap the path points"),
        LINE("Line", 2, 2, "Tap the two endpoints"),
        POLYGON("Polygon", 3, MAX_PATH_POINTS, "Tap the vertices");
        final String label, hint;
        final int min, max;
        PathShape(String label, int min, int max, String hint) {
            this.label = label;
            this.min = min;
            this.max = max;
            this.hint = hint;
        }
    }
    private PathShape pathShape;
    private View pathBuilder, randomPathSettings;
    private Button makePathButton, fillSelectedPath, pathSeedButton, undoPathPoint;
    private static final int PATH_DURATION_STEP_MS = 100;
    private int pathDuration = 4000, pathSeed = 1, pathZ = 65;
    private float pathWander = .4f;
    private View midiIoPanel;
    private Button midiInButton, midiOutButton;
    private TextView midiInStatus, midiOutStatus, midiRxActivity, midiTxActivity;
    private long midiLastRx, midiLastTx, midiReceived, midiTransmitted;
    private final Runnable midiIoTick = this::refreshMidiIo;
    private View monitorPanel;
    private TextView monitorReadout, monitorCount;
    private final ArrayDeque<Integer> monitorMessages = new ArrayDeque<>(MIDI_MONITOR_LINES);
    private boolean monitorOpen, monitorPaused, monitorRenderQueued;
    private long monitorSent;
    private long lastMonitorRender;
    private RoutSceneLibrary scenes;
    private boolean sceneWorkPending;
    private final Runnable workingCheckpoint = this::saveWorkingSession;
    private int selection = -1;
    private int takeoverLane = -1;
    private boolean analysisEnabled;
    private boolean started;
    private boolean capture;
    private boolean captureControls;
    private boolean scaleTracking, angleTracking;
    private boolean captureLaneSliders, laneSliderCanceled;
    private GestureEngine.Lane sliderLane;
    private boolean framePending;
    private boolean midiDeviceAvailable, midiSwitchPending;
    private RoutUsbMidi usbMidiSwitch;
    private Button enableUsbMidiButton;
    private final Runnable midiSwitchExpired = () -> {
        midiSwitchPending = false;
        refreshUsbMidiButton();
        if (started && midiPort == null) toast("USB MIDI port did not appear. Check the USB data cable.");
    };
    private int connectionGeneration;
    private int zFullScale;
    private long lastReadout;
    private int reportedDevice = Integer.MIN_VALUE;
    private DisplayManager thorDisplays;
    private RoutThorPresentation thorPresentation;
    private View thorControls;
    private RoutController controller;
    private GestureEngine.Lane scrubLane, offsetLane;
    private float scrubStick, rightStickX, rightStickY;
    private long lastStickFrame;
    private boolean pathTransportPaused;
    private Button captureTakeButton, resampleButton, setupOutput;
    private LinearLayout setupPrimary, setupMidi, setupFileActions, setupShareActions, setupRecordActions;
    private android.widget.ScrollView setupMidiDetail;
    private enum SetupDesk { HOME, FILES, RECORD, IO, MONITOR }
    private SetupDesk setupDesk = SetupDesk.HOME;
    private boolean resampling;
    private enum RecordingMode {
        UPPER("Upper only", "MP4"), BOTH("Both screens", "MP4"), WAVE("Audio only", "WAV");
        final String label, extension;

        RecordingMode(String label, String extension) {
            this.label = label;
            this.extension = extension;
        }
    }
    private RecordingMode recordingMode = RecordingMode.UPPER;
    private RoutWaveCapture wave;
    private boolean recordingFinishing;
    private RoutVideo video;
    private RoutWebShare webShare;
    private RoutDialog webDialog;
    private int webRequest;
    private boolean webStarting;
    private final LinearLayout[] thorPages = new LinearLayout[THOR_PAGE_COUNT];
    private final Button[] thorPageButtons = new Button[THOR_PAGE_COUNT];
    private final Button[] bankOptions = new Button[GestureEngine.MIDI_BANKS];
    private Button bankButton;
    private View bankPicker;
    private boolean bankPickerVisible;
    private final View[] thorEditPages = new View[3];
    private final Button[] thorEditButtons = new Button[3];
    private final RoutLoopTimeline[] loopTimelines = new RoutLoopTimeline[3];
    private TextView thorEditEmpty;
    private int activeThorPage;
    private int activeThorEditPage;

    private final DisplayManager.DisplayListener thorDisplayListener =
            new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int displayId) { showThorPresentation(); }
        @Override public void onDisplayChanged(int displayId) {
            if (thorPresentation == null) showThorPresentation();
        }
        @Override public void onDisplayRemoved(int displayId) {
            if (thorPresentation != null
                    && thorPresentation.getDisplay().getDisplayId() == displayId) {
                stopThorPresentation();
            }
        }
    };

    private final MidiManager.DeviceCallback deviceCallback = new MidiManager.DeviceCallback() {
        @Override public void onDeviceAdded(MidiDeviceInfo device) {
            if (midiInput != null) midiInput.refresh();
            scanMidi();
        }

        @Override public void onDeviceRemoved(MidiDeviceInfo device) {
            if (midiInput != null) {
                midiInput.remove(device.getId());
                midiInput.refresh();
            }
            if (midiEndpoint != null && midiEndpoint.device.getId() == device.getId()
                    || midiOpeningPort != null && midiOpeningPort.device.getId() == device.getId()) {
                closeMidi();
            }
            scanMidi();
        }
    };

    @Override protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (savedState != null) importBank = savedState.getInt("materialPickerBank", 0);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        zFullScale = getPreferences(MODE_PRIVATE).getInt("zFullScalePx", 40);
        analysisEnabled = getPreferences(MODE_PRIVATE).getBoolean("spatialMidi", false);
        midiMap = GestureMidiMap.fromPreference(
                getPreferences(MODE_PRIVATE).getBoolean("midiPaired", true),
                getPreferences(MODE_PRIVATE).getString("midiCc7", null));
        showHelpers = getPreferences(MODE_PRIVATE).getBoolean("showHelpers", true);
        tempoClock.reset(SystemClock.uptimeMillis(), getPreferences(MODE_PRIVATE)
                .getInt("globalBpm", RoutPercussion.DEFAULT_BPM));
        masterLevel = getPreferences(MODE_PRIVATE).getInt("percMaster", 100);
        percussionAudio.setMaster(masterLevel);
        percussionAudio.setBuffer(RoutOutputBuffer.fromPreference(
                getPreferences(MODE_PRIVATE).getString(OUTPUT_BUFFER, null)));
        for (RoutOutputTrim.Preset preset : RoutOutputTrim.Preset.values()) {
            percussionAudio.outputTrim.setDb(preset, getPreferences(MODE_PRIVATE)
                    .getInt("outputTrim." + preset.name(), preset.defaultDb));
        }
        updatePercussionEffects();
        banks = new GestureEngine[thorBuild() ? GestureEngine.MIDI_BANKS : 1];
        for (int i = 0; i < banks.length; i++) banks[i] = new GestureEngine(i, tempoClock);
        engine = banks[0];
        Arrays.fill(bankSelections, -1);
        Arrays.fill(laneEditorSelections, -1);
        Arrays.fill(bankPads, -1);
        updateMidiRouting(midiMap, analysisEnabled);
        scenes = new RoutSceneLibrary(getFilesDir());
        for (int bank = 0; bank < noteBanks.length; bank++) {
            int index = bank;
            noteBanks[bank] = new RoutMidiNotes(bank);
            strikeSinks[bank] = hit -> routePercussionHit(index, hit);
        }
        midiManager = (MidiManager) getSystemService(MIDI_SERVICE);
        if (thorBuild()) {
            midiInChoice = getPreferences(MODE_PRIVATE).getString("midiInPort", RoutMidiInput.AUTOMATIC);
            midiOutChoice = getPreferences(MODE_PRIVATE).getString("midiOutPort", RoutMidiInput.AUTOMATIC);
            midiInLabel = getPreferences(MODE_PRIVATE).getString("midiInLabel", "");
            midiOutLabel = getPreferences(MODE_PRIVATE).getString("midiOutLabel", "");
            readLearnedMappings();
            if (midiManager != null) {
                midiInput = new RoutMidiInput(midiManager, handler, this);
                midiInput.select(midiInChoice);
            }
            setVolumeControlStream(AudioManager.STREAM_MUSIC);
            thorDisplays = getSystemService(DisplayManager.class);
            usbMidiSwitch = ShizukuUsbMidi.create(this, handler);
        }
        buildInterface();
        if (thorBuild()) recoverWorkingSession();
        if (!thorBuild()) {
            int orientation = getPreferences(MODE_PRIVATE).getInt("orientation",
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            if (orientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                setRequestedOrientation(orientation);
            }
        }
        immersive();
    }

    boolean thorBuild() { return true; }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (video != null) stopRecording();
        if (ringsMode) {
            long now = SystemClock.uptimeMillis();
            rings.releaseAll(now);
            flushMidi(now);
        }
        updateRotateLabel();
        layoutCaptureActions();
        immersive();
    }

    private void updateRotateLabel() {
        boolean wide = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        rotateButton.setText(wide ? "Portrait" : "Landscape");
    }

    private void rotateScreen() {
        boolean wide = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        int orientation = wide ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        getPreferences(MODE_PRIVATE).edit().putInt("orientation", orientation).apply();
        setRequestedOrientation(orientation);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive();
    }

    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (thorDisplays != null) {
            thorDisplays.registerDisplayListener(thorDisplayListener, handler);
            showThorPresentation();
        }
        if (midiManager != null) midiManager.registerDeviceCallback(deviceCallback, handler);
        if (midiInput != null) midiInput.start();
        refreshMidiIo();
        scanMidi();
        syncPercussionAudio();
        if (bankMeters != null) {
            percussionAudio.enableBankMeters(true);
            refreshBankMeters();
        }
        refreshPercussionPanel();
        refreshEditor();
        if (sampleEditorLane >= 0 || clipTimeline != null) nextFrame();
    }

    @Override protected void onStop() {
        percussionAudio.tapeBrake = false;
        updateTapeBrake();
        stopRecording();
        stopWebShare();
        clearChain();
        if (controller != null) controller.reset();
        long now = SystemClock.uptimeMillis();
        finishKeyCapture(now, false);
        saveWorkingSession();
        pathTransportPaused = true;
        for (GestureEngine bank : banks) bank.pause(now);
        stopSoundPreview();
        percussionAudio.close();
        takeoverLane = -1;
        if (bankMeters != null) {
            handler.removeCallbacks(meterUpdate);
            percussionAudio.enableBankMeters(false);
        }
        flushMidi(now);
        started = false;
        handler.removeCallbacks(retry);
        Choreographer.getInstance().removeFrameCallback(frame);
        framePending = false;
        if (midiManager != null) midiManager.unregisterDeviceCallback(deviceCallback);
        midiLearn = null;
        handler.removeCallbacks(midiIoTick);
        if (midiInput != null) midiInput.stop();
        if (thorDisplays != null) {
            thorDisplays.unregisterDisplayListener(thorDisplayListener);
            stopThorPresentation();
        }
        closeMidi();
        refreshLanes();
        super.onStop();
    }

    @Override protected void onDestroy() {
        stopUsbShare();
        if (transformEditor != null) transformEditor.cancel();
        handler.removeCallbacks(midiSwitchExpired);
        if (usbMidiSwitch != null) usbMidiSwitch.close();
        super.onDestroy();
    }

    private MidiDeviceInfo[] midiDevices() {
        return midiManager == null ? new MidiDeviceInfo[0] : midiManager.getDevices();
    }

    private void scanMidi() {
        if (!started) return;
        if (midiManager == null) {
            setMidiStatus("Android MIDI unavailable");
            return;
        }
        MidiDeviceInfo[] devices = midiDevices();
        List<RoutMidiInput.Endpoint> outputs = RoutMidiInput.endpoints(devices, false);
        refreshUsbMidiAvailability(devices, outputs);
        boolean automatic = midiOutChoice.equals(RoutMidiInput.AUTOMATIC);
        if (midiOutChoice.equals(RoutMidiInput.OFF)) {
            handler.removeCallbacks(retry);
            setMidiStatus("MIDI output off");
            return;
        }
        if (!automatic && RoutMidiInput.matches(outputs, midiOutChoice) > 1) {
            if (midiPort != null || midiOpeningPort != null) closeMidi();
            setMidiStatus("Multiple matching MIDI output ports");
            return;
        }
        if (midiPort != null || midiOpeningPort != null) return;
        handler.removeCallbacks(retry);
        List<RoutMidiInput.Endpoint> candidates = RoutMidiInput.outputCandidates(outputs, midiOutChoice);
        if (!candidates.isEmpty()) {
            openMidiOutput(connectionGeneration, candidates, 0);
            return;
        }
        setMidiStatus(!automatic ? "Waiting for selected port" : midiSwitchPending ? "Waiting for USB MIDI port"
                : thorBuild() ? "USB MIDI disconnected" : "Connect USB MIDI or enable MIDI USB mode");
        scheduleRetry();
    }

    private void refreshUsbMidiAvailability(MidiDeviceInfo[] devices, List<RoutMidiInput.Endpoint> outputs) {
        boolean peripheral = false;
        midiDeviceAvailable = false;
        for (MidiDeviceInfo device : devices) midiDeviceAvailable |= device.getType() == MidiDeviceInfo.TYPE_USB;
        for (RoutMidiInput.Endpoint port : outputs) peripheral |= port.peripheral();
        if (!peripheral) {
            for (RoutMidiInput.Endpoint port : RoutMidiInput.endpoints(devices, true)) peripheral |= port.peripheral();
        }
        midiDeviceAvailable |= peripheral;
        if (peripheral && midiSwitchPending) {
            midiSwitchPending = false;
            handler.removeCallbacks(midiSwitchExpired);
            if (usbMidiSwitch != null) usbMidiSwitch.close();
        }
        refreshUsbMidiButton();
    }

    private void openMidiOutput(int generation, List<RoutMidiInput.Endpoint> candidates, int index) {
        if (index >= candidates.size()) {
            midiOpeningPort = null;
            setMidiStatus("MIDI output port unavailable");
            scheduleRetry();
            return;
        }
        RoutMidiInput.Endpoint port = candidates.get(index);
        midiOpeningPort = port;
        setMidiStatus("Opening " + port.label + "…");
        try {
            midiManager.openDevice(port.device, device -> finishMidiOutput(generation, candidates, index, device), handler);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException unavailable) {
            openMidiOutput(generation, candidates, index + 1);
        }
    }

    private void finishMidiOutput(int generation, List<RoutMidiInput.Endpoint> candidates, int index, MidiDevice device) {
        if (!started || generation != connectionGeneration) {
            closeQuietly(device);
            return;
        }
        RoutMidiInput.Endpoint port = candidates.get(index);
        MidiInputPort output = null;
        try {
            if (device != null) output = device.openInputPort(port.number);
        } catch (IllegalArgumentException | IllegalStateException | SecurityException unavailable) {
            Log.d(TAG, "MIDI output disappeared while opening", unavailable);
        }
        if (output == null) {
            closeQuietly(device);
            openMidiOutput(generation, candidates, index + 1);
            return;
        }
        midiOpeningPort = null;
        midiDevice = device;
        midiPort = output;
        midiEndpoint = port;
        for (int bank = 0; bank < banks.length; bank++) {
            banks[bank].resetMidi();
            noteBanks[bank].clear((status, note, velocity) -> {});
        }
        showMidiConnection();
        refreshMidiIo();
        Log.i(TAG, "Opened MIDI output " + port.label);
        flushMidi(SystemClock.uptimeMillis());
    }

    private void refreshUsbMidiButton() {
        if (enableUsbMidiButton == null) return;
        enableUsbMidiButton.setVisibility(setupDesk == SetupDesk.HOME && started && !midiDeviceAvailable && midiPort == null
                ? View.VISIBLE : View.INVISIBLE);
        enableUsbMidiButton.setEnabled(!midiSwitchPending);
        setText(enableUsbMidiButton, midiSwitchPending ? "Wait…" : "USB MIDI");
    }

    private void enableUsbMidi() {
        if (usbMidiSwitch == null || midiSwitchPending || midiDeviceAvailable || midiPort != null) return;
        midiSwitchPending = true;
        refreshUsbMidiButton();
        usbMidiSwitch.enable(() -> !isFinishing() && !isDestroyed() && midiPort == null && !midiDeviceAvailable,
                this::usbMidiResult);
    }

    private void usbMidiResult(RoutUsbMidi.Result result) {
        if (result == RoutUsbMidi.Result.SENT && midiPort == null) {
            handler.postDelayed(midiSwitchExpired, 8_000);
            scanMidi();
            return;
        }
        midiSwitchPending = false;
        refreshUsbMidiButton();
        if (result == RoutUsbMidi.Result.START_SHIZUKU || result == RoutUsbMidi.Result.WRONG_BACKEND) {
            showShizukuHelp("Start Shizuku using Wireless debugging, then return to SLAB and tap USB MIDI.");
        } else if (result == RoutUsbMidi.Result.DENIED) {
            showShizukuHelp("Allow SLAB in Shizuku’s authorized applications, then try again.");
        } else if (result == RoutUsbMidi.Result.FAILED) {
            toast("Could not switch USB mode. Check Shizuku and try again.");
            scanMidi();
        }
    }

    private void showShizukuHelp(String message) {
        menu().setTitle("Enable USB MIDI")
                .setMessage(message).setNegativeButton("Close", null)
                .setPositiveButton("Open Shizuku", (ignored, button) -> {
                    Intent open = getPackageManager().getLaunchIntentForPackage(RoutUsbMidi.SHIZUKU_PACKAGE);
                    if (open == null) open = new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://shizuku.rikka.app/download/"));
                    try { startActivity(open); }
                    catch (ActivityNotFoundException unavailable) { toast("Open Shizuku to continue."); }
                }).show();
    }

    private void showThorPresentation() {
        if (thorDisplays == null || thorPresentation != null || thorControls == null) return;
        for (Display display : thorDisplays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (display.getDisplayId() == Display.DEFAULT_DISPLAY || !display.isValid()) continue;
            RoutThorPresentation presentation =
                    new RoutThorPresentation(this, display, thorControls);
            presentation.setOnDismissListener(dialog -> {
                if (thorPresentation == presentation) {
                    thorPresentation = null;
                    if (recordingMode == RecordingMode.BOTH) stopRecording();
                }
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
        RoutThorPresentation presentation = thorPresentation;
        thorPresentation = null;
        if (presentation != null) presentation.dismiss();
    }

    private void scheduleRetry() {
        handler.removeCallbacks(retry);
        if (started) handler.postDelayed(retry, 1200);
    }

    private void closeMidi() {
        connectionGeneration++;
        midiOpeningPort = null;
        MidiInputPort port = midiPort;
        midiPort = null;
        midiEndpoint = null;
        midiLastTx = 0;
        if (port != null) {
            for (GestureEngine bank : banks) {
                int size = bank.silenceMidi(midiBytes);
                if (size == 0) continue;
                try {
                    port.send(midiBytes, 0, size, System.nanoTime());
                } catch (IOException ignored) {
                    break;
                }
            }
        }
        byte[] release = new byte[3];
        for (RoutMidiNotes notes : noteBanks) {
            handler.removeCallbacksAndMessages(notes);
            notes.clear((status, pitch, velocity) -> {
                if (port == null) return;
                release[0] = (byte) status;
                release[1] = (byte) pitch;
                release[2] = 0;
                try {
                    port.send(release, 0, release.length, System.nanoTime());
                } catch (IOException ignored) {
                    // A physically disconnected endpoint can no longer receive a release.
                }
            });
        }
        closeQuietly(port);
        closeQuietly(midiDevice);
        midiDevice = null;
        refreshUsbMidiButton();
    }

    private static void closeQuietly(Closeable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (IOException error) {
            Log.w(TAG, "Closing MIDI connection", error);
        }
    }

    private void flushMidi(long now) {
        if (thorBuild()) {
            modulationMixer.update(banks, learnedMappings, midiModulation, now);
            if (modPatch != null) modPatch.showActivity(modulationMixer);
            if (mixerNavigation != null && bankMeters == null) {
                mixerNavigation.showModulation(activeBank, engine.synthMode(), modulationMixer);
            }
            if (drumEditor != null) drumEditor.showModulation(activeBank, modulationMixer);
        }
        for (int index = 0; index < banks.length; index++) {
            GestureEngine bank = banks[index];
            if (bank.synthMode()) updateSynthOutput(index);
            else if (midiPort != null && bank.modulation.output.usb()) sendMidi(bank.encodeMidi(midiBytes, now));
        }
    }

    private void updateSynthOutput(int index) {
        GestureEngine bank = banks[index];
        RoutSynth synth = bank.synth;
        percussionAudio.configureSynthEffects(index, synth.effects);
        ensureMaterial(index);
        long now = SystemClock.uptimeMillis();
        boolean drift = synth.corpus != null && !(index == activeBank && movingSynthCells) && synth.drift.begin(now);
        if (drift) synth.geometry.updateSites(synth);
        for (GestureEngine.Lane lane : bank.lanes) {
            int path = lane.index;
            int note = bank.synthNote(lane);
            percussionAudio.setScreenContact(index * GestureEngine.LANES + path, synth.screen, lane, synth.aspect);
            if (drift) percussionAudio.plateLevels.drive(index * GestureEngine.LANES + path, path, synth.drift, synth);
            int velocity = note < 0 ? 0 : bank.synthVelocity(lane);
            NoutSamplePatch playing = synth.playingPatch(path, now, index == activeBank && recordingClip);
            int cell = note - RoutSynth.FIRST_CELL;
            boolean seam = playing.engine == NoutSamplePatch.Engine.SEAM;
            int contact = bank.drawCrossing(lane, cell, seam);
            int crossing = synth.blendCrossings && !seam ? contact : 0;
            int adjacent = seam && contact != 0 && playing.partnerChoice() < 0
                    ? RoutSynthGeometry.crossingCell(contact) : synth.adjacentPartner(cell, playing);
            int edgePartner = crossing == 0 ? -1 : synth.adjacentPartner(RoutSynthGeometry.crossingCell(crossing), playing);
            float gesture = .5f;
            if (playing.engine.points()) {
                boolean draw = bank.drawsMaterial(lane);
                gesture = -1;
                if (draw && synth.corpus != null && synth.corpus.populated(cell)) {
                    synth.geometry.updateSites(synth);
                    gesture=GestureEngine.clamp(.5f+(lane.current.x-synth.geometry.siteX[cell])*synth.aspect
                            / Math.max(.001f,synth.geometry.spacing[cell]));
                }
            } else if (playing.engine == NoutSamplePatch.Engine.MOTION && playing.values[NoutSamplePatch.MOTION_DRIVE] == 1)
                gesture=lane.current.x;
            percussionAudio.material(index * GestureEngine.LANES + path, synth.corpus,
                    note - RoutSynth.FIRST_CELL, velocity, lane.articulation(), lane.pathArticulation, lane.current.z,
                    playing, modulationMixer.synthRoute(index, path, synth.routes[path]),
                    adjacent, crossing, edgePartner, seam ? 2 * RoutSynthGeometry.crossingShare(contact) : 0, gesture);
            if (index == activeBank && path == sampleEditorLane) {
                for (NoutSoundField field : sampleFields) if (field != null) field.show(playing);
                if (sampleEnvelopePlot != null) sampleEnvelopePlot.update(playing);
            }
        }
        if (drift) synth.drift.advance(now);
    }

    private void releaseBankNotes(int bank) {
        percussionAudio.configureSynthEffects(bank, RoutSynthBankFx.Settings.DEFAULT);
        RoutMidiNotes notes = noteBanks[bank];
        handler.removeCallbacksAndMessages(notes);
        notes.clear(noteWire);
        for (int lane = 0; lane < GestureEngine.LANES; lane++) {
            percussionAudio.material(bank * GestureEngine.LANES + lane, null, -1, 0, 0, 0, 0, null, null);
        }
    }

    private void routePercussionHit(int bank, RoutPercussion.Hit hit) {
        RoutPercussion kit = banks[bank].percussion;
        if (kit.output.internal()) {
            hit.mix.bank = bank;
            percussionAudio.strike(hit);
        }
        if (!kit.output.midi() || midiPort == null) return;
        RoutMidiNotes notes = noteBanks[bank];
        handler.postAtTime(() -> {
            if (midiPort == null || !hit.valid() || !kit.audible(hit.pad)) return;
            int pitch = kit.note(hit.pad);
            int velocity = Math.max(1, Math.round(127 * hit.velocity));
            int id = notes.hit(pitch, velocity, noteWire);
            if (midiPort != null) {
                handler.postAtTime(() -> notes.releaseHit(pitch, id, noteWire), notes,
                        SystemClock.uptimeMillis() + 45);
            }
        }, notes, (long) Math.ceil(hit.at));
    }

    private void sendNote(int status, int note, int velocity) {
        if (midiPort == null) return;
        midiBytes[0] = (byte) status;
        midiBytes[1] = (byte) note;
        midiBytes[2] = (byte) velocity;
        sendMidi(3);
    }

    private void updateMidiRouting(GestureMidiMap map, boolean spatial) {
        midiMap = map;
        analysisEnabled = spatial;
        for (GestureEngine bank : banks) {
            int cleared = bank.changeMidiMap(map, midiBytes);
            if (!bank.noteMode() && bank.modulation.output.usb()) sendMidi(cleared);
            bank.setAnalysisEnabled(spatial);
        }
        refreshCcPage();
    }

    private void setMidiStatus(String status) {
        midiStatus = status;
        showMidiConnection();
        refreshMidiIo();
    }

    private void showMidiConnection() {
        if (engine.percussionMode()) {
            setText(connection, "PERC  /  " + tempoClock.bpm + " BPM" + noteConnection(engine.percussion.output));
        } else if (engine.synthMode()) {
            setText(connection, sampleMode(engine.synth) + "  /  " + tempoClock.bpm + " BPM");
        } else if (engine.modulation.output == RoutModulation.Output.INTERNAL) {
            setText(connection, "MIDI CC  /  INTERNAL");
        } else if (midiPort != null) {
            setText(connection, "USB MIDI  /  " + midiMap.formatLabel() + "  /  CH " + (activeBank * 2 + 1));
        } else {
            setText(connection, midiStatus);
        }
    }

    private String noteConnection(RoutMidiNotes.Output output) {
        if (!output.midi()) return "  /  INTERNAL";
        return "  /  " + output.label + "  /  " + (midiPort == null ? "USB NOT CONNECTED" : "CH " + (activeBank * 2 + 1));
    }

    private void sendMidi(int length) {
        if (midiPort == null || length == 0) return;
        try {
            midiPort.send(midiBytes, 0, length, System.nanoTime());
            midiLastTx = SystemClock.uptimeMillis();
            midiTransmitted += length / 3;
            if (monitorOpen && !monitorPaused) recordMonitorMessages(length);
        } catch (IOException error) {
            Log.w(TAG, "MIDI send failed", error);
            closeMidi();
            scheduleRetry();
            setMidiStatus("Reconnecting MIDI output…");
        }
    }

    private void recordMonitorMessages(int length) {
        for (int i = 0; i + 2 < length; i += 3) {
            if (monitorMessages.size() == MIDI_MONITOR_LINES) monitorMessages.removeFirst();
            int message = (midiBytes[i] & 255) << 16 | (midiBytes[i + 1] & 127) << 8
                    | midiBytes[i + 2] & 127;
            monitorMessages.addLast(message);
            monitorSent++;
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastMonitorRender >= 125) renderMidiMonitor();
        else if (!monitorRenderQueued) {
            monitorRenderQueued = true;
            handler.postAtTime(this::renderMidiMonitor, lastMonitorRender + 125);
        }
    }

    private void renderMidiMonitor() {
        monitorRenderQueued = false;
        if (!monitorOpen) return;
        lastMonitorRender = SystemClock.uptimeMillis();
        setText(monitorCount, "MIDI out · " + monitorSent + " messages");
        StringBuilder lines = new StringBuilder();
        for (int message : monitorMessages) {
            if (lines.length() != 0) lines.append('\n');
            int status = (message >> 16) & 0xf0;
            String type = status == 0x90 ? "ON" : status == 0x80 ? "OFF" : "CC";
            lines.append(String.format(Locale.US, "CH %02d   %3s %03d   %03d", ((message >> 16) & 15) + 1,
                    type, (message >> 8) & 127, message & 127));
        }
        setText(monitorReadout, lines.length() == 0 ? "Waiting for outgoing MIDI…" : lines.toString());
    }

    private void buildMidiMonitor(LinearLayout root) {
        boolean thor = thorBuild();
        LinearLayout box = controlPanel(thor ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(8), dp(6), dp(5), dp(6));
        LinearLayout log = new LinearLayout(this);
        log.setOrientation(LinearLayout.VERTICAL);
        monitorCount = label("", 12, INK);
        log.addView(monitorCount);
        monitorReadout = label("", 11, MUTED);
        monitorReadout.setTypeface(Typeface.MONOSPACE);
        monitorReadout.setLines(thor ? 3 : MIDI_MONITOR_LINES);
        log.addView(monitorReadout);
        box.addView(log, new LinearLayout.LayoutParams(thor ? -1 : 0, -2, thor ? 0 : 1));
        LinearLayout actions = thor ? new LinearLayout(this) : box;
        Button pause = button("Pause");
        fixButtonWidth(pause, "Pause", "Resume");
        pause.setOnClickListener(view -> {
            monitorPaused = !monitorPaused;
            pause.setText(monitorPaused ? "Resume" : "Pause");
        });
        appendButton(actions, pause);
        Button clear = button("Clear");
        clear.setContentDescription("Clear MIDI monitor");
        clear.setOnClickListener(view -> {
            monitorMessages.clear();
            monitorSent = 0;
            renderMidiMonitor();
        });
        appendButton(actions, clear);
        Button close = button("Close");
        close.setContentDescription("Close MIDI monitor");
        close.setOnClickListener(view -> toggleMidiMonitor());
        appendButton(actions, close);
        if (thor) {
            LinearLayout.LayoutParams actionLayout = new LinearLayout.LayoutParams(-1, -2);
            actionLayout.topMargin = dp(3);
            box.addView(actions, actionLayout);
        }
        addPanelBelow(root, box, -1);
        box.setVisibility(View.GONE);
        monitorPanel = box;
    }

    private void toggleMidiMonitor() {
        if (thorBuild()) {
            activateThorPage(THOR_SETUP);
            toggleSetupDesk(SetupDesk.MONITOR);
            return;
        }
        monitorOpen = !monitorOpen;
        monitorPanel.setVisibility(monitorOpen ? View.VISIBLE : View.GONE);
        if (monitorOpen && midiIoPanel != null) {
            midiIoPanel.setVisibility(View.GONE);
            refreshMidiIo();
        }
        renderMidiMonitor();
    }

    private void toggleMidiIo() { toggleSetupDesk(SetupDesk.IO); }

    private void toggleSetupDesk(SetupDesk next) {
        if (editingOutput) closeUpperPanel();
        showSetupDesk(setupDesk == next ? SetupDesk.HOME : next);
    }

    private void showSetupDesk(SetupDesk next) {
        setupDesk = next;
        if (setupMidiDetail == null) return;
        boolean home = next == SetupDesk.HOME;
        boolean midi = next == SetupDesk.IO || next == SetupDesk.MONITOR;
        int primary = next == SetupDesk.FILES ? 0 : next == SetupDesk.RECORD ? 3 : -1;
        for (int i = 0; i < 4; i++) {
            setupPrimary.getChildAt(i).setVisibility(home || i == primary ? View.VISIBLE : View.INVISIBLE);
            setupMidi.getChildAt(i).setVisibility(home || next == SetupDesk.IO && i == 0
                    || next == SetupDesk.MONITOR && i == 3 ? View.VISIBLE : View.INVISIBLE);
        }
        setText((Button)setupPrimary.getChildAt(0), next == SetupDesk.FILES ? "Back" : "Files");
        setText((Button)setupPrimary.getChildAt(3), next == SetupDesk.RECORD ? "Back" : "Record");
        setText((Button)setupMidi.getChildAt(0), next == SetupDesk.IO ? "Back" : "MIDI I/O");
        setText((Button)setupMidi.getChildAt(3), next == SetupDesk.MONITOR ? "Back" : "MIDI Monitor");
        setupMidi.setVisibility(home || midi ? View.VISIBLE : View.GONE);
        setupFileActions.setVisibility(next == SetupDesk.FILES ? View.VISIBLE : View.GONE);
        setupShareActions.setVisibility(next == SetupDesk.FILES ? View.VISIBLE : View.GONE);
        setupRecordActions.setVisibility(next == SetupDesk.RECORD ? View.VISIBLE : View.GONE);
        setupMidiDetail.setVisibility(midi ? View.VISIBLE : View.GONE);
        setupMidiDetail.scrollTo(0, 0);
        midiIoPanel.setVisibility(next == SetupDesk.IO ? View.VISIBLE : View.GONE);
        monitorOpen = next == SetupDesk.MONITOR;
        monitorPanel.setVisibility(monitorOpen ? View.VISIBLE : View.GONE);
        if (monitorOpen) renderMidiMonitor();
        refreshUsbMidiButton();
        refreshMidiIo();
    }

    private void buildMidiIo(LinearLayout setup) {
        LinearLayout panel = controlPanel(LinearLayout.VERTICAL);
        addMidiIoRow(panel, true);
        addMidiIoRow(panel, false);
        addPanelBelow(setup, panel, -1);
        panel.setVisibility(View.GONE);
        midiIoPanel = panel;
    }

    private void addMidiIoRow(LinearLayout panel, boolean input) {
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView direction = label(input ? "IN" : "OUT", 13, INK);
        row.addView(direction, new LinearLayout.LayoutParams(dp(37), -2));
        Button choice = action(row, "", () -> chooseMidiIo(input));
        choice.setSingleLine();
        choice.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ((LinearLayout.LayoutParams) choice.getLayoutParams()).weight = 2;
        TextView status = label("", 12, MUTED);
        status.setSingleLine();
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams statusLayout = new LinearLayout.LayoutParams(0, -2, 2);
        statusLayout.leftMargin = dp(8);
        row.addView(status, statusLayout);
        TextView activity = label("", 13, MUTED);
        activity.setGravity(Gravity.END);
        activity.setSingleLine();
        row.addView(activity, new LinearLayout.LayoutParams(dp(100), -2));
        addPanelBelow(panel, row, -1);
        if (input) {
            midiInButton = choice;
            midiInStatus = status;
            midiRxActivity = activity;
        } else {
            midiOutButton = choice;
            midiOutStatus = status;
            midiTxActivity = activity;
        }
    }

    private void refreshMidiIo() {
        handler.removeCallbacks(midiIoTick);
        if (!started || midiIoPanel == null || activeThorPage != THOR_SETUP || bankPickerVisible
                || midiIoPanel.getVisibility() != View.VISIBLE) return;
        setText(midiInButton, midiChoiceName(true, midiInChoice, midiInLabel));
        setText(midiOutButton, midiChoiceName(false, midiOutChoice, midiOutLabel));
        setText(midiInStatus, midiInput == null ? "Android MIDI unavailable" : midiInput.status());
        setText(midiOutStatus, midiEndpoint == null ? midiStatus
                : midiOutChoice.isEmpty() ? midiEndpoint.label : "Connected");
        long now = SystemClock.uptimeMillis();
        showMidiActivity(midiRxActivity, "RX", midiReceived, midiLastRx, now);
        showMidiActivity(midiTxActivity, "TX", midiTransmitted, midiLastTx, now);
        handler.postDelayed(midiIoTick, 200);
    }

    private static String midiChoiceName(boolean input, String key, String label) {
        if (key.isEmpty()) return input ? "All inputs" : "Auto (USB)";
        if (key.equals(RoutMidiInput.OFF)) return "Off";
        return label.isEmpty() ? "Saved port" : label;
    }

    private static void showMidiActivity(TextView view, String prefix, long count, long last, long now) {
        setText(view, prefix + "  " + count);
        int color = last > 0 && now - last < 450 ? PanelStyle.ACCENT : MUTED;
        if (view.getCurrentTextColor() != color) view.setTextColor(color);
    }

    private void chooseMidiIo(boolean input) {
        List<RoutMidiInput.Endpoint> ports = RoutMidiInput.endpoints(midiDevices(), input);
        ports.sort((a, b) -> a.label.compareToIgnoreCase(b.label));
        String selected = input ? midiInChoice : midiOutChoice;
        ArrayList<String> keys = new ArrayList<>(), labels = new ArrayList<>();
        keys.add(RoutMidiInput.AUTOMATIC);
        labels.add(midiChoiceName(input, RoutMidiInput.AUTOMATIC, ""));
        keys.add(RoutMidiInput.OFF);
        labels.add("Off");
        for (RoutMidiInput.Endpoint port : ports) {
            if (keys.contains(port.key)) continue;
            keys.add(port.key);
            labels.add(port.label + (RoutMidiInput.matches(ports, port.key) > 1 ? " · multiple matches" : ""));
        }
        int checked = keys.indexOf(selected);
        menu().setTitle(input ? "MIDI input · Learn" : "MIDI output")
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (dialog, index) -> {
                    String key = keys.get(index);
                    if (RoutMidiInput.matches(ports, key) > 1) {
                        toast("Connect one matching device to select this port.");
                        return;
                    }
                    dialog.dismiss();
                    selectMidiIo(input, key, labels.get(index));
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void selectMidiIo(boolean input, String key, String label) {
        if (input) {
            if (midiInChoice.equals(key)) return;
            midiInChoice = key;
            midiInLabel = label;
            midiLearn = null;
            midiLastRx = 0;
            midiReceived = 0;
            if (midiInput != null) midiInput.select(key);
            getPreferences(MODE_PRIVATE).edit().putString("midiInPort", key).putString("midiInLabel", label).apply();
        } else {
            if (midiOutChoice.equals(key)) return;
            closeMidi();
            midiTransmitted = 0;
            midiOutChoice = key;
            midiOutLabel = label;
            getPreferences(MODE_PRIVATE).edit().putString("midiOutPort", key).putString("midiOutLabel", label).apply();
            scanMidi();
        }
        refreshMidiIo();
    }

    private void onFrame(long frameTimeNanos) {
        framePending = false;
        long now = SystemClock.uptimeMillis();
        boolean sticksMoving = tickController(now);
        advanceChain(now);
        boolean active = chainCursor != null && !chainCursor.paused() || engine.capturingSynthKeys();
        if (engine.keyCaptureLimitReached(now)) {
            if (finishKeyCapture(now, true)) scheduleWorkingSession();
            refreshLanes();
            refreshEditor();
        }
        for (int index = 0; index < banks.length; index++) {
            GestureEngine bank = banks[index];
            active |= bank.tick(now);
            if (bank.synthMode() && bank.synth.corpus != null && !bank.synth.drift.frozen && bank.synth.drift.amount > 0) {
                active |= bank.synth.drift.moving && !(index == activeBank && movingSynthCells);
                for (GestureEngine.Lane lane : bank.lanes) active |= lane.gate;
            }
        }
        if (engine.percussionMode()) {
            for (double flash : engine.percussion.flash) active |= flash > 0 && now - flash < 230;
        }
        flushMidi(now);
        for (int index = 0; index < banks.length; index++) banks[index].playPercussion(now, strikeSinks[index]);
        invalidateSurface();
        if (drumEditor != null) drumEditor.animatePlot();
        refreshAutomation();
        for (int i = 0; i < laneTiles.length; i++) {
            if (engine.lanes[i].playing || engine.lanes[i].scrubPointer >= 0) laneTiles[i].invalidate();
        }
        boolean clipVisible = clipTimeline != null && clipTimeline.advance(now);
        boolean clipMixerVisible = mixerNavigation != null && bankMeters == null
                && (mixerPage == PercPage.MIX || mixerPage == PercPage.SENDS) && engine.synthMode() && engine.synth.clips.playing
                && !engine.synth.clipPaused() && engine.synth.clips.current().lanes.ceilingKey(NoutParameterClip.MIX_BASE) != null;
        if (active || sticksMoving || clipVisible || clipMixerVisible || sampleEditorLane >= 0 && engine.synthMode()
                && engine.synth.clips.playing && !engine.synth.clipPaused() && engine.synth.clips.current().playsPath(sampleEditorLane)) nextFrame();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        return handleControllerKey(event) || super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return handleControllerMotion(event) || super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        controllerTouch(event);
        return super.dispatchTouchEvent(event);
    }

    @Override public void onBackPressed() {
        if (configuringSieve) closeUpperPanel();
        else if (transformEditor != null) {
            if (transformEditor.picking) transformEditor.controls(); else showMaterialSettings();
        } else if (chainBack != null) chainBack.run();
        else if (thorBuild() && activeThorPage == THOR_SETUP && setupDesk != SetupDesk.HOME)
            showSetupDesk(SetupDesk.HOME);
        else super.onBackPressed();
    }

    ViewGroup chainNavigationPanel() { return chainOverlay || editingOutput ? (ViewGroup) upperPanel : null; }

    void invalidateUpperFocus() {
        if (upperSurfaces != null) upperSurfaces.invalidate();
    }

    boolean handleControllerKey(KeyEvent event) { return controller != null && controller.key(event); }
    boolean handleControllerMotion(MotionEvent event) { return controller != null && controller.motion(event); }

    void controllerTouch(MotionEvent event) {
        if (controller != null && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            controller.clearFocus();
            if (scrubLane != null) controllerSticks(0, rightStickX, rightStickY);
        }
    }

    View controllerDefaultFocus() {
        return bankPickerVisible ? bankOptions[activeBank] : thorPageButtons[activeThorPage];
    }

    boolean controllerButton(int code, boolean press) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A:
                if (press && selection >= 0) editLane(selection, false);
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
                if (press && chainBack != null) chainBack.run();
                else if (press && editingOutput) closeUpperPanel();
                else if (press && bankPickerVisible) setBankPickerVisible(false);
                else if (press && bankMeters != null) closeBankMixer();
                else if (press && modPatch != null) closeUpperPanel();
                else if (press && mixerPanelOpen()) selectNotePage(PercPage.SOUND);
                else if (press && selection >= 0 && fieldMode() && !grouping
                        && !creatingPath() && activeThorPage != THOR_CREATE) armTakeover(selection);
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                if (press) setSurfaceMode(fieldMode() ? 1 : ringsMode ? 2 : 0);
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (press && activeThorPage == THOR_LANES) activateThorEditPage((activeThorEditPage + 1) % 3);
                else if (press && activeThorPage == THOR_GROUPS) groupBlendToggle.performClick();
                else if (press && !bankPickerVisible && (activeThorPage == THOR_PERC || activeThorPage == THOR_SYNTH)) {
                    PercPage current = currentNotePage();
                    selectNotePage(current != previousNotePage ? previousNotePage
                            : current == PercPage.SOUND ? PercPage.MIX : PercPage.SOUND);
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (press) {
                    int step = code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1;
                    if (activeThorPage == THOR_SCENES && !bankPickerVisible) stepScene(step);
                    else if (mixerPanelOpen() && !bankPickerVisible) mixerNavigation.stepStrip(step);
                    else if (activeThorPage == THOR_PERC && percPage == PercPage.SOUND
                            && upperPanel == null && !bankPickerVisible) {
                        mixerNodes[Math.floorMod(mixerPad() + step, RoutPercussion.PADS)].performClick();
                    } else stepControllerLane(step);
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_START:
                if (press) toggleControllerTransport();
                return true;
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
                if (press && selectedLoop() != null) {
                    long now = SystemClock.uptimeMillis();
                    finishControllerScrub(now);
                    scrubStick = 0;
                    engine.rewind(selectedLoop(), now);
                    updateAfterLoopEdit(now);
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_THUMBR:
                if (press && controllerCanBlend()) {
                    setGroupBlend(.5f, SystemClock.uptimeMillis());
                    blendBar.setProgress(50);
                }
                return true;
            default:
                return false;
        }
    }

    void stepBank(int direction, boolean skipEmpty) {
        switchBank(GestureEngine.adjacentBank(banks, activeBank, direction, skipEmpty));
    }

    private void stepControllerLane(int step) {
        long now = SystemClock.uptimeMillis();
        finishControllerScrub(now);
        selection = selection == -1 ? (step > 0 ? 0 : engine.lanes.length - 1)
                : Math.floorMod(selection + step, engine.lanes.length);
        takeoverLane = -1;
        if (engine.synthMode() && activeThorPage == THOR_SYNTH && synthPage == PercPage.SOUND) {
            engine.synth.nextKeyPath = -1;
            refreshSynthPage();
        }
        updateAfterLoopEdit(now);
    }

    void toggleControllerTransport() {
        if (chainCursor != null) {
            stopChain();
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (finishKeyCapture(now, true)) {
            updateAfterLoopEdit(now);
            return;
        }
        pathTransportPaused = GestureEngine.togglePathTransport(banks, pathTransportPaused, now);
        updateAfterLoopEdit(now);
    }

    void controllerSticks(float scrub, float rightX, float rightY) {
        long now = SystemClock.uptimeMillis();
        if (scrubStick == 0 && rightStickX == 0 && rightStickY == 0) lastStickFrame = now;
        scrubStick = scrub;
        rightStickX = rightX;
        rightStickY = rightY;
        if (scrub == 0) finishControllerScrub(now);
        if (scrub != 0 || rightX != 0 || rightY != 0 || offsetLane != null) nextFrame();
    }

    private void finishControllerScrub(long now) {
        if (scrubLane == null) return;
        if (scrubLane.scrubPointer == STICK_SCRUB_POINTER) engine.endScrub(scrubLane, now);
        scrubLane = null;
        flushMidi(now);
        nextFrame();
    }

    private boolean controllerCanBlend() {
        return activeThorPage == THOR_GROUPS && !bankPickerVisible && groupBlendVisible && blendBar.isEnabled();
    }

    private boolean tickController(long now) {
        float seconds = Math.min(50, Math.max(0, now - lastStickFrame)) / 1000f;
        lastStickFrame = now;
        GestureEngine.Lane lane = selectedLoop();
        boolean scrubbing = scrubStick != 0 && lane != null && !creatingPath();
        if (scrubLane != null && (!scrubbing || scrubLane != lane)) finishControllerScrub(now);
        if (scrubbing) {
            if (scrubLane == null && engine.beginScrub(lane, STICK_SCRUB_POINTER, now)) scrubLane = lane;
            if (scrubLane == lane && lane.scrubPointer == STICK_SCRUB_POINTER && seconds > 0) {
                float delta = Math.copySign(scrubStick * scrubStick, scrubStick) * seconds;
                engine.scrubTo(lane, engine.playhead(lane) + delta, now, true);
            } else if (lane.scrubPointer != STICK_SCRUB_POINTER) scrubLane = null;
        }
        boolean movingPath = activeThorPage == THOR_LANES && !bankPickerVisible && !creatingPath()
                && (rightStickX != 0 || rightStickY != 0);
        routeLiveOffset(movingPath ? lane : null, now);
        boolean blending = rightStickX != 0 && controllerCanBlend();
        if (blending && seconds > 0) {
            float old = engine.activeGroupBlend().amount;
            float amount = Math.max(0, Math.min(1, old + rightStickX * seconds));
            if (amount != old) {
                setGroupBlend(amount, now);
                blendBar.setProgress(Math.round(amount * 100f));
            }
        }
        return scrubbing || blending;
    }

    private void routeLiveOffset(GestureEngine.Lane lane, long now) {
        if (offsetLane != null && offsetLane != lane) engine.setLiveOffset(offsetLane, 0, 0, now);
        offsetLane = lane;
        if (lane != null) engine.setLiveOffset(lane, rightStickX, rightStickY, now);
    }

    private void invalidateSurface() {
        if (spaceMode) space.invalidate();
        else if (ringsMode) rings.invalidate();
        else surface.invalidate();
    }

    private void nextFrame() {
        if (!started || framePending) return;
        framePending = true;
        Choreographer.getInstance().postFrameCallback(frame);
    }

    private void buildInterface() {
        boolean thor = thorBuild();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setMotionEventSplittingEnabled(true);
        root.setPadding(thor ? dp(8) : dp(16), thor ? dp(8) : dp(12),
                thor ? dp(8) : dp(16), thor ? dp(8) : dp(9));
        root.setBackgroundColor(BACKGROUND);

        LinearLayout controls = root;
        if (thor) {
            controls = new LinearLayout(this) {
                @Override protected void dispatchDraw(Canvas canvas) {
                    super.dispatchDraw(canvas);
                    if (controller != null) controller.drawFocus(canvas, this);
                }
            };
            controls.setOrientation(LinearLayout.VERTICAL);
            controls.setMotionEventSplittingEnabled(true);
            controls.setPadding(dp(18), dp(6), dp(18), dp(4));
            controls.setBackgroundColor(PanelStyle.BACK);
        }

        header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        connection = label(midiStatus, 11, MUTED);
        if (!thor) connection.setTypeface(Typeface.MONOSPACE);
        connection.setSingleLine();
        if (!thor) {
            LinearLayout identity = new LinearLayout(this);
            identity.setOrientation(LinearLayout.VERTICAL);
            TextView title = label("s3g SLAB", 24, INK);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            identity.addView(title);
            identity.addView(connection);
            header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        }
        LinearLayout viewActions = thor ? new LinearLayout(this) : controlPanel(LinearLayout.HORIZONTAL);
        buildSurfaceTabs(viewActions);
        rotateButton = button("");
        fixButtonWidth(rotateButton, "Portrait", "Landscape");
        rotateButton.setOnClickListener(view -> rotateScreen());
        updateRotateLabel();
        appendButton(viewActions, rotateButton);
        rotateButton.setVisibility(thor ? View.GONE : View.VISIBLE);
        header.addView(viewActions, new LinearLayout.LayoutParams(thor ? 0 : -2, -2, thor ? 1 : 0));
        captureActions = thor ? new LinearLayout(this) : controlPanel(LinearLayout.HORIZONTAL);
        captureModeButton = button("Path");
        fixButtonWidth(captureModeButton, "Path", "Notes", "Controls");
        captureModeButton.setContentDescription("Capture mode: Path");
        captureModeButton.setOnClickListener(view -> setCaptureTarget(!captureControls));
        if (!thor) appendButton(captureActions, captureModeButton);
        captureButton = button("Capture off");
        fixButtonWidth(captureButton, "Capture off", "● Capture on");
        captureButton.setOnClickListener(view -> {
            long now = SystemClock.uptimeMillis();
            if (padControls()) surface.cancelTouches(now);
            if (finishKeyCapture(now, true)) updateAfterLoopEdit(now);
            else {
                capture = !capture;
                refreshCapture();
            }
        });
        appendButton(captureActions, captureButton);
        if (thor) appendButton(captureActions, captureModeButton);
        controls.addView(header, new LinearLayout.LayoutParams(-1, -2));
        captureRow = new LinearLayout(this);
        captureRow.setGravity(Gravity.END);
        if (!thor) controls.addView(captureRow);
        layoutCaptureActions();
        LinearLayout strip = new LinearLayout(this);
        LinearLayout.LayoutParams stripLayout = new LinearLayout.LayoutParams(-1, -2);
        stripLayout.topMargin = dp(thor ? 8 : 9);
        if (thor) {
            controls.addView(strip, stripLayout);
            buildThorPages(controls);
        }
        if (!thor) buildMidiMonitor(controls);

        surface = new SurfaceView();
        rings = new GestureRingsView(this, engine, laneColors, this::ringChanged);
        rings.setVisibility(View.GONE);
        space = new GestureSpaceView(this, engine, laneColors);
        space.setVisibility(View.GONE);
        FrameLayout surfaces = new FrameLayout(this) {
            @Override protected void dispatchDraw(android.graphics.Canvas canvas) {
                super.dispatchDraw(canvas);
                if (controller != null && (chainOverlay || editingOutput)) controller.drawFocus(canvas, this);
            }
        };
        upperSurfaces = surfaces;
        surfaces.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        surfaces.addView(rings, new FrameLayout.LayoutParams(-1, -1));
        surfaces.addView(space, new FrameLayout.LayoutParams(-1, -1));
        if (thor) {
            buildModReminder(surfaces);
            buildSynthSpaceModes(surfaces);
        }
        LinearLayout.LayoutParams fieldLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        if (!thor) fieldLayout.topMargin = dp(CONTROL_PANEL_GAP_DP);
        root.addView(surfaces, fieldLayout);
        LinearLayout createPage = thor ? thorPages[THOR_CREATE] : controls;
        LinearLayout lanesPage = thor ? thorPages[THOR_LANES] : controls;
        buildPathBuilder(createPage);
        buildPathToolbar(createPage);
        if (thor) buildGroupsPage(thorPages[THOR_GROUPS]);
        else buildLegacyGroupMotion(lanesPage);

        // The SM-T700 GPU can lose strip backgrounds during live rotation.
        strip.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        for (int i = 0; i < laneButtons.length; i++) {
            final int laneIndex = i;
            LinearLayout column = new LinearLayout(this);
            column.setOrientation(LinearLayout.VERTICAL);
            LaneTile tile = new LaneTile(i);
            tile.setOnClickListener(view -> selectLane(laneIndex));
            tile.setOnLongClickListener(view -> {
                if (!grouping && fieldMode() && (!thorBuild() || activeThorPage != THOR_CREATE)) {
                    armTakeover(laneIndex);
                }
                return true;
            });
            column.addView(tile, new LinearLayout.LayoutParams(-1, dp(thor ? 52 : 56)));
            laneTiles[i] = tile;
            Button control = button("");
            control.setOnClickListener(view -> editLane(laneIndex, false));
            control.setOnLongClickListener(view -> {
                editLane(laneIndex, true);
                return true;
            });
            LinearLayout.LayoutParams transport = new LinearLayout.LayoutParams(-1, dp(thor ? THOR_BUTTON_HEIGHT_DP : 38));
            transport.topMargin = dp(2);
            if (thor) transport.bottomMargin = dp(2);
            column.addView(control, transport);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) params.leftMargin = dp(thor ? THOR_LANE_GAP_DP : 5);
            strip.addView(column, params);
            laneButtons[i] = control;
        }
        if (!thor) controls.addView(strip, stripLayout);
        buildInspector(lanesPage);
        touchReadout = label("Tap a path to edit  ·  hold to take over", 12, MUTED);
        applyHelperVisibility();
        if (!thor) touchReadout.setTypeface(Typeface.MONOSPACE);
        Button settings = button("Settings");
        settings.setOnClickListener(view -> tuneSettings());
        Button midiButton = button("MIDI");
        midiButton.setContentDescription("MIDI monitor");
        midiButton.setOnClickListener(view -> toggleMidiMonitor());
        clearAllButton = button(thor ? "Clear Bank" : "Clear All");
        clearAllButton.setTextColor(RECORD);
        clearAllButton.setContentDescription(thor ? "Clear recorded loops in this bank" : "Clear all recorded loops");
        clearAllButton.setOnClickListener(view -> {
            if (engine.hasRecordedPaths()) rememberUndo();
            engine.clearRecordedLoops();
            selection = -1;
            setGrouping(false);
            closePathBuilder();
            takeoverLane = -1;
            updateAfterLoopEdit(SystemClock.uptimeMillis());
        });
        if (thor) {
            LinearLayout setup = thorPages[THOR_SETUP];
            setupPrimary = controlPanel(LinearLayout.HORIZONTAL);
            action(setupPrimary, "Files", () -> toggleSetupDesk(SetupDesk.FILES));
            appendButton(setupPrimary, settings);
            setupOutput = action(setupPrimary, "Output", () -> {
                if (editingOutput) closeUpperPanel(); else showAudioOutput();
                setText(setupOutput, editingOutput ? "Back" : "Output");
            });
            action(setupPrimary, "Record", () -> toggleSetupDesk(SetupDesk.RECORD));
            addPanelBelow(setup, setupPrimary, -1);

            setupMidi = controlPanel(LinearLayout.HORIZONTAL);
            action(setupMidi, "MIDI I/O", this::toggleMidiIo);
            action(setupMidi, "MIDI Learn", () -> new RoutModEditor(this, this).show());
            enableUsbMidiButton = action(setupMidi, "USB MIDI", this::enableUsbMidi);
            enableUsbMidiButton.setContentDescription("Enable USB MIDI");
            midiButton.setText("MIDI Monitor");
            appendButton(setupMidi, midiButton);
            addPanelBelow(setup, setupMidi, -1);

            setupFileActions = controlPanel(LinearLayout.HORIZONTAL);
            action(setupFileActions, "Load project", this::chooseProject);
            action(setupFileActions, "Save project", this::backupProject);
            action(setupFileActions, "App folder", this::chooseBackupFolder);
            addPanelBelow(setup, setupFileActions, -1);
            setupShareActions = controlPanel(LinearLayout.HORIZONTAL);
            action(setupShareActions, "Wi-Fi share", this::showWebOptions);
            action(setupShareActions, "USB Finder", this::showUsbShare);
            addPanelBelow(setup, setupShareActions, -1);
            setupRecordActions = controlPanel(LinearLayout.HORIZONTAL);
            captureTakeButton = action(setupRecordActions, "Capture", this::chooseCapture);
            resampleButton = action(setupRecordActions, "Resample", () -> {
                if (resampling) stopRecording(); else startWaveRecording(true);
            });
            addPanelBelow(setup, setupRecordActions, -1);

            setupMidiDetail = new android.widget.ScrollView(this);
            LinearLayout details = new LinearLayout(this);
            details.setOrientation(LinearLayout.VERTICAL);
            buildMidiIo(details);
            buildMidiMonitor(details);
            setupMidiDetail.addView(details);
            setup.addView(setupMidiDetail, new LinearLayout.LayoutParams(-1, 0, 1));
            showSetupDesk(SetupDesk.HOME);
            refreshVideoButtons();

            LinearLayout status = new LinearLayout(this);
            status.setGravity(Gravity.CENTER_VERTICAL);
            status.addView(connection, new LinearLayout.LayoutParams(0, -1, 1));
            touchReadout.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            touchReadout.setSingleLine();
            touchReadout.setEllipsize(android.text.TextUtils.TruncateAt.END);
            status.addView(touchReadout, new LinearLayout.LayoutParams(0, -1, 2));
            LinearLayout.LayoutParams statusLayout = new LinearLayout.LayoutParams(-1, dp(25));
            statusLayout.topMargin = dp(3);
            controls.addView(status, statusLayout);
            addPanelRule(controls);
            LinearLayout.LayoutParams captureSize = new LinearLayout.LayoutParams(0, -2, 2.4f);
            captureRow.addView(captureActions, captureSize);
            ((LinearLayout.LayoutParams) captureButton.getLayoutParams()).weight = 1.6f;
            undoButton = button("Undo");
            undoButton.setEnabled(false);
            undoButton.setOnClickListener(view -> stepHistory(false));
            appendButton(captureRow, undoButton);
            redoButton = action(captureRow, "Redo", () -> stepHistory(true));
            redoButton.setEnabled(false);
            Button clipboardButton = action(captureRow, "Clipboard", this::showClipboard);
            clipboardButton.setOnLongClickListener(view -> {
                if (!engine.synthMode()) return false;
                copySoundToPaths(Math.max(0, selection));
                return true;
            });
            clipboardButton.setContentDescription("Clipboard. In Time or Spectral, hold to copy a sound to paths.");
            appendButton(captureRow, clearAllButton);
            ((LinearLayout.LayoutParams) undoButton.getLayoutParams()).weight = .675f;
            ((LinearLayout.LayoutParams) redoButton.getLayoutParams()).weight = .675f;
            ((LinearLayout.LayoutParams) clipboardButton.getLayoutParams()).weight = 1.15f;
            ((LinearLayout.LayoutParams) clearAllButton.getLayoutParams()).weight = 1.15f;
            controls.addView(captureRow, new LinearLayout.LayoutParams(-1, -2));
            thorControls = controls;
            controller = new RoutController(this, controls);
            activateThorPage(THOR_LANES);
        } else {
            LinearLayout footer = new LinearLayout(this);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.addView(touchReadout, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout utilities = controlPanel(LinearLayout.HORIZONTAL);
            appendButton(utilities, settings);
            action(utilities, "Scenes", this::showScenes);
            appendButton(utilities, midiButton);
            LinearLayout.LayoutParams utilitiesLayout = new LinearLayout.LayoutParams(-2, -2);
            utilitiesLayout.leftMargin = dp(6);
            footer.addView(utilities, utilitiesLayout);
            appendButton(footer, clearAllButton);
            LinearLayout.LayoutParams footerLayout = new LinearLayout.LayoutParams(-1, -2);
            footerLayout.topMargin = dp(6);
            controls.addView(footer, footerLayout);
        }
        setContentView(root);
        refreshLanes();
        refreshEditor();
    }

    // Content top to first button: page inset, row margin, panel padding,
    // and button margin. Round each dp term just as Android lays out Setup.
    private int firstButtonInset() { return dp(4) + dp(4) + dp(3) + dp(2); }

    private void buildThorPages(LinearLayout controls) {
        LinearLayout tabs = new LinearLayout(this);
        String[] labels = {"Lanes", "Groups", "Create", "Scenes", "Setup", "Slice", "Slice", "MIDI CC"};
        for (int i = 0; i < labels.length; i++) {
            int page = i;
            Button tab = button(labels[i]);
            tab.setOnClickListener(view -> activateThorPage(page));
            appendButton(tabs, tab);
            thorPageButtons[i] = tab;
        }
        thorPageButtons[THOR_PERC].setVisibility(View.GONE);
        thorPageButtons[THOR_SYNTH].setVisibility(View.GONE);
        bankButton = button("Bank A");
        bankButton.setOnClickListener(view -> { if (!bankPickerVisible) setBankPickerVisible(true); });
        appendButton(tabs, bankButton);
        controls.addView(tabs, 0, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout content = new FrameLayout(this);
        for (int i = 0; i < thorPages.length; i++) {
            LinearLayout page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            int top = dp(4);
            if (i == THOR_GROUPS) top = firstButtonInset(); // edge-to-edge lane cells
            if (i == THOR_LANES) top = firstButtonInset() - dp(2); // tab button margin
            page.setPadding(0, top, 0, 0);
            thorPages[i] = page;
            content.addView(page, new FrameLayout.LayoutParams(-1, -1));
        }
        buildScenePage(thorPages[THOR_SCENES]);
        buildPercussionPage(thorPages[THOR_PERC]);
        buildSynthPage(thorPages[THOR_SYNTH]);
        buildCcPage(thorPages[THOR_MIDI_CC]);
        buildBankPicker(content);
        LinearLayout.LayoutParams contentLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        controls.addView(content, contentLayout);
    }

    private void buildCcPage(LinearLayout page) {
        ccChannels = label("", 13, INK);
        ccChannels.setGravity(Gravity.CENTER_VERTICAL);
        ccChannels.setPadding(dp(6), 0, 0, 0);
        LinearLayout controls = controlPanel(LinearLayout.HORIZONTAL);
        ccFormat = action(controls, "14-bit CC", () -> applyCcSettings(
                new GestureMidiMap(!midiMap.paired, midiMap.standardCopy()), analysisEnabled));
        ccSpatial = action(controls, "Spatial CC", () -> applyCcSettings(midiMap, !analysisEnabled));
        action(controls, "CC assignments", () -> {
            boolean paired = midiMap.paired;
            int[] assigned = midiMap.standardCopy();
            new CcEditor(paired, assigned, () -> applyCcSettings(new GestureMidiMap(paired, assigned),
                    analysisEnabled)).show();
        });
        action(controls, "MIDI monitor", () -> {
            if (monitorOpen) activateThorPage(THOR_SETUP);
            else toggleMidiMonitor();
        });
        addPanelBelow(page, controls, -1);
        page.addView(ccChannels, new LinearLayout.LayoutParams(-1, dp(42)));
        LinearLayout routing = controlPanel(LinearLayout.HORIZONTAL);
        ccOutput = action(routing, "CC OUTPUT", this::chooseCcOutput);
        PanelStyle.choice(ccFormat);
        PanelStyle.choice(ccOutput);
        action(routing, "MOD MAP", () -> showModMap(null));
        addPanelBelow(page, routing, -1);
        refreshCcPage();
    }

    private void showModMap(RoutModPatchView previous) {
        LinearLayout panel = makeUpperPanel("MOD MAP", this::closeUpperPanel);
        modPatch = new RoutModPatchView(this, this, activeBank);
        panel.addView(modPatch, new LinearLayout.LayoutParams(-1, 0, 1));
        if (previous != null) modPatch.restoreView(previous);
        modPatch.showActivity(modulationMixer);
    }

    @Override public void goToModTarget(int target) {
        int bank = RoutModulation.targetBank(target);
        boolean synth = RoutModulation.targetSynth(target);
        if (synth ? !banks[bank].synthMode() : !banks[bank].percussionMode()) return;
        int strip = RoutModulation.targetStrip(target);
        RoutModulation.Parameter parameter = RoutModulation.targetParameter(target);
        closeUpperPanel();
        switchBank(bank);
        activateThorPage(synth ? THOR_SYNTH : THOR_PERC);
        if (parameter == RoutModulation.Parameter.CUTOFF) {
            selectNotePage(PercPage.SOUND);
            selection = bankSelections[bank] = strip;
            refreshSynthPage();
            showSynthEditor();
            drumEditor.focusCutoff();
        } else {
            selectNotePage(parameter == RoutModulation.Parameter.LEVEL || parameter == RoutModulation.Parameter.PAN
                    ? PercPage.MIX : PercPage.SENDS);
            mixerNavigation.restore(new RoutMixerNavigation.Position(strip, parameter.name()), strip);
        }
        flushMidi(SystemClock.uptimeMillis());
    }

    private void buildModReminder(FrameLayout surfaces) {
        modReminder = controlPanel(LinearLayout.VERTICAL);
        modReminder.setGravity(Gravity.END);
        modReminderButton = button("MAPPED");
        modReminderButton.setOnClickListener(view -> {
            if (modReminderList.getVisibility() == View.VISIBLE) modReminderList.setVisibility(View.GONE);
            else modReminderList.setVisibility(View.VISIBLE);
        });
        modReminder.addView(modReminderButton, new LinearLayout.LayoutParams(dp(108), dp(38)));
        modReminderList = new ScrollView(this);
        modReminderList.setBackgroundColor(PanelStyle.BACK);
        modReminderList.setVisibility(View.GONE);
        modReminder.addView(modReminderList, new LinearLayout.LayoutParams(dp(316), dp(136)));
        FrameLayout.LayoutParams position = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT);
        position.topMargin = dp(12);
        position.rightMargin = dp(14);
        surfaces.addView(modReminder, position);
        refreshModReminder();
    }

    private void refreshModReminder() {
        if (modReminder == null) return;
        List<RoutModulation.Mapping> routes = engine.modulation.mappings;
        if (engine.noteMode() || !fieldMode() || upperPanel != null || routes.isEmpty()) {
            modReminder.setVisibility(View.GONE);
            modReminderList.setVisibility(View.GONE);
            return;
        }
        modReminder.setVisibility(View.VISIBLE);
        if (reminderRoutes == routes && reminderBank == activeBank) return;
        if (reminderBank != activeBank) modReminderList.setVisibility(View.GONE);
        reminderBank = activeBank;
        reminderRoutes = routes;
        int bank = activeBank;
        modReminderList.removeAllViews();
        LinearLayout rows = controlPanel(LinearLayout.VERTICAL);
        for (RoutModulation.Mapping mapping : routes) {
            TextView row = new TextView(this);
            PanelStyle.menuRow(row, true);
            row.setText(mapping.sourceLabel() + "  →  " + RoutModulation.targetLabel(mapping.target));
            row.setOnClickListener(v -> {
                showModMap(null);
                modPatch.reveal(bank, mapping);
            });
            rows.addView(row, new LinearLayout.LayoutParams(-1, dp(44)));
        }
        modReminderList.addView(rows);
        modReminderList.getLayoutParams().height = dp(44 * Math.min(3, routes.size()));
        setText(modReminderButton, "MAPPED " + routes.size());
    }

    private void chooseCcOutput() {
        int bank = activeBank;
        RoutModulation.Output[] outputs = RoutModulation.Output.values();
        String[] labels = new String[outputs.length];
        for (int i = 0; i < outputs.length; i++) labels[i] = outputs[i].label;
        menu().setTitle("BANK " + RoutPercussion.bankName(activeBank) + "  /  CC OUTPUT")
                .setSingleChoiceItems(labels, engine.modulation.output.ordinal(),
                        (dialog, which) -> setCcOutput(bank, outputs[which]))
                .setNegativeButton("Cancel", null).show();
    }

    @Override public void setCcOutput(int index, RoutModulation.Output output) {
        GestureEngine bank = banks[index];
        if (bank.noteMode() || bank.modulation.output == output) return;
        rememberUndo();
        setModulation(bank, new RoutModulation.Config(output, bank.modulation.mappings));
        refreshCcPage();
        showMidiConnection();
        flushMidi(SystemClock.uptimeMillis());
    }

    private void setModulation(GestureEngine bank, RoutModulation.Config configuration) {
        if (bank.modulation.output.usb() && !configuration.output.usb() && !bank.noteMode()) {
            sendMidi(bank.silenceMidi(midiBytes));
        } else if (!bank.modulation.output.usb() && configuration.output.usb()) {
            bank.resetMidi();
        }
        bank.modulation = configuration;
    }

    @Override public GestureEngine[] banks() { return banks; }
    @Override public int midiPorts() { return midiInput == null ? 0 : midiInput.connectedPorts(); }
    @Override public void learn(RoutModEditor.Learn callback) { midiLearn = callback; }

    @Override public List<RoutModulation.Mapping> mappings(int bank) {
        return bank < 0 ? learnedMappings : banks[bank].modulation.mappings;
    }

    @Override public void save(int bank, List<RoutModulation.Mapping> mappings) {
        if (mappings.equals(mappings(bank))) return;
        if (bank < 0) persistLearnedMappings(mappings);
        else {
            rememberUndo();
            GestureEngine source = banks[bank];
            setModulation(source, new RoutModulation.Config(source.modulation.output, mappings));
            refreshModReminder();
        }
        flushMidi(SystemClock.uptimeMillis());
    }

    @Override public void cc(String port, int source, int value) {
        midiReceived++;
        midiLastRx = SystemClock.uptimeMillis();
        int[] values = midiModulation.get(port);
        if (values == null) {
            values = new int[2048];
            Arrays.fill(values, -1);
            midiModulation.put(port, values);
        }
        values[source] = value;
        RoutModEditor.Learn armed = midiLearn;
        if (armed != null) {
            midiLearn = null;
            armed.gotCc(port, source);
        }
        if (!learnedMappings.isEmpty()) nextFrame();
    }

    @Override public void disconnected(String port) {
        if (midiModulation.remove(port) != null && started) nextFrame();
    }

    private void readLearnedMappings() {
        String saved = getPreferences(MODE_PRIVATE).getString("midiLearn", "");
        if (saved.isEmpty()) return;
        try {
            byte[] data = android.util.Base64.decode(saved, android.util.Base64.DEFAULT);
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(data));
            learnedMappings = RoutModulation.readMappings(in, true);
        } catch (IllegalArgumentException | IOException error) {
            Log.w(TAG, "Reading MIDI Learn assignments", error);
        }
    }

    private void persistLearnedMappings(List<RoutModulation.Mapping> mappings) {
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            RoutModulation.writeMappings(new java.io.DataOutputStream(bytes), mappings, true);
            String encoded = android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP);
            getPreferences(MODE_PRIVATE).edit().putString("midiLearn", encoded).apply();
            learnedMappings = java.util.Collections.unmodifiableList(new ArrayList<>(mappings));
        } catch (IOException error) {
            Log.w(TAG, "Saving MIDI Learn assignments", error);
            toast("Could not save MIDI Learn assignments");
        }
    }

    private void refreshCcPage() {
        if (ccChannels == null) return;
        int channel = 2 * activeBank + 1;
        setText(ccChannels, "PATH CH " + channel + "   /   SPATIAL CH " + (channel + 1));
        setText(ccOutput, "CC OUTPUT  /  " + engine.modulation.output.label);
        setText(ccFormat, midiMap.formatLabel());
        setText(ccSpatial, analysisEnabled ? "Spatial on" : "Spatial off");
        PanelStyle.toggle(ccSpatial, analysisEnabled, PanelStyle.ACCENT);
        refreshModReminder();
    }

    private void applyCcSettings(GestureMidiMap map, boolean spatial) {
        updateMidiRouting(map, spatial);
        getPreferences(MODE_PRIVATE).edit().putBoolean("spatialMidi", spatial)
                .putBoolean("midiPaired", map.paired).putString("midiCc7", map.preference()).apply();
        showMidiConnection();
        flushMidi(SystemClock.uptimeMillis());
    }

    private int instrumentPage() {
        return engine.percussionMode() ? THOR_PERC : engine.synthMode() ? THOR_SYNTH : THOR_MIDI_CC;
    }

    private void refreshInstrumentTab() {
        int page = instrumentPage();
        for (int i = THOR_PERC; i <= THOR_MIDI_CC; i++) {
            thorPageButtons[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
        }
        if (engine.synthMode()) {
            Button tab = thorPageButtons[THOR_SYNTH];
            setText(tab, engine.synth.spectralMode ? "SPECTR" : "TIME");
            tab.setContentDescription(sampleMode(engine.synth) + " controls");
        }
        if (activeThorPage >= THOR_PERC && activeThorPage != page) showThorPage(page);
    }

    private void buildBankPicker(FrameLayout content) {
        LinearLayout picker = controlPanel(LinearLayout.VERTICAL);
        picker.setPadding(0, firstButtonInset() - dp(3) - dp(2), 0, picker.getPaddingBottom());
        for (int first = 0; first < banks.length; first += 4) {
            LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
            for (int i = first; i < first + 4; i++) {
                int bank = i, laneChannel = 2 * i + 1, spatialChannel = laneChannel + 1;
                Button choice = button(RoutPercussion.bankName(i) + "   CH " + laneChannel + "/" + spatialChannel);
                choice.setContentDescription("Bank " + RoutPercussion.bankName(i) + ", paths on MIDI channel "
                        + laneChannel + ", spatial on channel " + spatialChannel);
                choice.setOnClickListener(view -> switchBank(bank));
                bankOptions[i] = choice;
                appendButton(row, choice);
            }
            picker.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout modes = controlPanel(LinearLayout.HORIZONTAL);
        midiBankMode = button("MIDI CC");
        midiBankMode.setContentDescription("Use MIDI CC for the selected bank");
        midiBankMode.setOnClickListener(view -> setBankInstrument(BankInstrument.MIDI_CC));
        appendButton(modes, midiBankMode);
        percBankMode = button("TIME");
        percBankMode.setContentDescription("Use time-domain engines for the selected bank");
        percBankMode.setOnClickListener(view -> setBankInstrument(BankInstrument.TIME));
        appendButton(modes, percBankMode);
        synthBankMode = button("SPECTRAL");
        synthBankMode.setContentDescription("Use spectral engines for the selected bank");
        synthBankMode.setOnClickListener(view -> setBankInstrument(BankInstrument.SPECTRAL));
        appendButton(modes, synthBankMode);
        action(modes, "MIX ALL", this::showBankMixer);
        addPanelBelow(picker, modes, -1);
        picker.setVisibility(View.GONE);
        bankPicker = picker;
        content.addView(picker, new FrameLayout.LayoutParams(-1, -1));
    }

    private void setBankPickerVisible(boolean visible) {
        if (bankPickerVisible != visible && controller != null) controller.clearFocus();
        if (visible && (currentBankView() == null || soundPanelOpen())) closeUpperPanel();
        bankPickerVisible = visible;
        refreshThorNavigation();
        refreshBankPicker();
        refreshMidiIo();
        nextFrame();
    }

    private void refreshThorNavigation() {
        bankPicker.setVisibility(bankPickerVisible ? View.VISIBLE : View.GONE);
        PanelStyle.tab(bankButton, bankPickerVisible, PanelStyle.ACCENT);
        for (int i = 0; i < thorPages.length; i++) {
            boolean visible = !bankPickerVisible && i == activeThorPage;
            thorPages[i].setVisibility(visible ? View.VISIBLE : View.GONE);
            PanelStyle.tab(thorPageButtons[i], visible, PanelStyle.ACCENT);
        }
    }

    private void refreshBankPicker() {
        for (int i = 0; i < banks.length; i++) {
            GestureEngine bank = banks[i];
            int channel = 2 * i + 1;
            String mode = bank.synthMode() ? sampleMode(bank.synth) : "CH " + channel + "/" + (channel + 1);
            setText(bankOptions[i], RoutPercussion.bankName(i) + "  " + mode);
            bankOptions[i].setContentDescription("Bank " + RoutPercussion.bankName(i) + ", " + mode);
            PanelStyle.tab(bankOptions[i], i == activeBank, PanelStyle.ACCENT);
        }
        PanelStyle.tab(midiBankMode, !engine.noteMode(), PanelStyle.ACCENT);
        PanelStyle.tab(percBankMode, engine.synthMode() && !engine.synth.spectralMode, PanelStyle.ACCENT);
        PanelStyle.tab(synthBankMode, engine.synthMode() && engine.synth.spectralMode, PanelStyle.ACCENT);
    }

    private void setBankInstrument(BankInstrument instrument) {
        long now = SystemClock.uptimeMillis();
        boolean synth = instrument != BankInstrument.MIDI_CC;
        boolean spectral = instrument == BankInstrument.SPECTRAL;
        if (synth != engine.synthMode() || synth && engine.synth.spectralMode != spectral) {
            finishKeyCapture(now, false);
            cancelBankTouch(now);
            closePathBuilder();
            if (!engine.noteMode()) sendMidi(engine.silenceMidi(midiBytes));
            releaseBankNotes(activeBank);
            rememberUndo();
            if (engine.percussion != null) engine.setPercussion(false, now);
            if (engine.synth != null || synth) engine.setSynth(synth, now);
            if (synth) {
                engine.synth.spectralMode = spectral;
                engine.synth.migratedSpectralPaths = 0;
            }
            recordingClip = false;
            syncPercussionAudio();
            bankSelections[activeBank] = selection;
            showBank(activeBank);
            updateAfterLoopEdit(now);
        }
        activateThorPage(instrumentPage());
    }

    private static boolean internalSound(GestureEngine bank) {
        return bank.percussionMode() && bank.percussion.output.internal()
                || bank.synthMode() && bank.synth.output.internal();
    }

    static String sampleMode(RoutSynth synth) { return synth.spectralMode ? "SPECTRAL" : "TIME"; }

    private File materialLibrary() { return new File(getFilesDir(), "material"); }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("materialPickerBank", importBank);
    }

    private void chooseMaterial(boolean folder) {
        if (importingMaterial) return;
        importBank = activeBank;
        Intent picker = new Intent(folder ? Intent.ACTION_OPEN_DOCUMENT_TREE : Intent.ACTION_OPEN_DOCUMENT);
        if (!folder) picker.setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        String initial = getPreferences(MODE_PRIVATE).getString(SAMPLE_FOLDER,
                getPreferences(MODE_PRIVATE).getString(PROJECT_FOLDER, null));
        openFiles(picker, initial == null ? RoutDocuments.DOCUMENTS : Uri.parse(initial),
                folder ? OPEN_MATERIAL_FOLDER : OPEN_MATERIAL);
    }

    static List<Uri> selectedWavs(Intent result) {
        LinkedHashSet<Uri> files = new LinkedHashSet<>();
        ClipData clip = result.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) files.add(uri);
            }
        }
        if (result.getData() != null) files.add(result.getData());
        return new ArrayList<>(files);
    }

    private void importMaterial(List<Uri> selection, boolean folder) {
        int bank = importBank;
        RoutSynth instrument = banks[bank].synth;
        if (importingMaterial || instrument == null) return;
        int sort = instrument.materialSort;
        NoutAnalysis analysis = instrument.analysis.legacy ? NoutAnalysis.DEFAULT : instrument.analysis;
        importingMaterial = true;
        toast(selection.size() > 1 ? "Analysing " + selection.size() + " WAVs" : "Analysing material");
        MATERIAL_FILES.execute(() -> {
            try {
                NoutCorpus.Source source = NoutCorpus.importSource(getContentResolver(), selection, folder, materialLibrary(), sort, analysis);
                handler.post(() -> {
                    importingMaterial = false;
                    if (isDestroyed() || banks[bank].synth != instrument) return;
                    rememberUndo();
                    instrument.materialSort = sort;
                    instrument.analysis = analysis;
                    instrument.drift.home();
                    instrument.materialId = source.id;
                    instrument.materialName = source.name.length() > 230 ? source.name.substring(0, 230) : source.name;
                    instrument.corpus = source.corpus;
                    materialCache.put(materialKey(instrument), source.corpus);
                    materialRequests[bank] = null;
                    toast(source.name + "  /  " + source.corpus.count + " slices");
                    if (bank == activeBank) {
                        touchReadout.setText(instrument.materialName);
                        refreshSynthPage();
                    }
                    updateAfterLoopEdit(SystemClock.uptimeMillis());
                });
            } catch (IOException | RuntimeException | LinkageError failure) {
                handler.post(() -> {
                    importingMaterial = false;
                    if (!isDestroyed()) toast("Could not analyse material: " + failure.getMessage());
                });
            }
        });
    }

    private static String materialKey(RoutSynth material) {
        return material.materialId + "/" + material.materialSort + "/" + material.analysis.key();
    }

    private void ensureMaterial(int bank) {
        RoutSynth material = banks[bank].synth;
        if (material == null || material.corpus != null || material.materialId.isEmpty()) return;
        String key = materialKey(material);
        NoutCorpus cached = materialCache.get(key);
        if (cached != null) {
            material.corpus = cached;
            if (activeBank == bank && soundBrowser != null) soundBrowser.refreshMaterial();
            return;
        }
        if (key.equals(materialRequests[bank])) return;
        materialRequests[bank] = key;
        String id = material.materialId;
        int sort = material.materialSort;
        NoutAnalysis analysis = material.analysis;
        MATERIAL_FILES.execute(() -> {
            try {
                NoutCorpus corpus = NoutCorpus.read(materialLibrary(), id, sort, analysis);
                handler.post(() -> {
                    if (isDestroyed()) return;
                    materialCache.put(key, corpus);
                    if (banks[bank].synth == material && key.equals(materialKey(material))) {
                        material.corpus = corpus;
                        if (activeBank == bank) refreshSynthPage();
                        invalidateSurface();
                        nextFrame();
                    }
                    if (key.equals(materialRequests[bank])) materialRequests[bank] = null;
                });
            } catch (IOException | RuntimeException | LinkageError failure) {
                handler.post(() -> {
                    if (!isDestroyed() && banks[bank].synth == material) toast("Could not read " + material.materialName);
                    else if (key.equals(materialRequests[bank])) materialRequests[bank] = null;
                });
            }
        });
    }

    private void togglePlateDrift() {
        closeUpperPanel();
        movingSynthCells = false;
        editingDrift = !editingDrift;
        if (editingDrift) setSurfaceMode(0);
        refreshSynthPage();
        invalidateSurface();
        nextFrame();
    }

    private void refreshDriftFreeze(boolean frozen) {
        setText(driftFreeze, frozen ? "Freeze on" : "Freeze off");
        PanelStyle.toggle(driftFreeze, frozen, PanelStyle.ACCENT);
    }

    private void buildDriftControls(LinearLayout page) {
        driftControls = new LinearLayout(this);
        driftControls.setOrientation(LinearLayout.VERTICAL);
        LinearLayout sliders = new LinearLayout(this);
        LinearLayout a = new LinearLayout(this), b = new LinearLayout(this);
        sliders.addView(a, new LinearLayout.LayoutParams(0, -2, 1));
        sliders.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        driftAmount = addUpperSlider(a, "AMOUNT", 0, 100, SlabDrift.DEFAULT_AMOUNT, v -> v + "%", v -> {
            SlabDrift drift = engine.synth.drift;
            drift.amount = v;
            if (v == 0) drift.home();
            nextFrame();
        });
        driftAmount.enableReset(SlabDrift.DEFAULT_AMOUNT);
        driftSettle = addUpperSlider(b, "SETTLE", 0, 100, SlabDrift.DEFAULT_SETTLE, v -> v + "%", v -> {
            engine.synth.drift.settle = v;
            nextFrame();
        });
        driftSettle.enableReset(SlabDrift.DEFAULT_SETTLE);
        driftControls.addView(sliders);
        LinearLayout actions = controlPanel(LinearLayout.HORIZONTAL);
        driftFreeze = action(actions, "Freeze", () -> {
            rememberUndo();
            SlabDrift drift = engine.synth.drift;
            drift.frozen = !drift.frozen;
            refreshDriftFreeze(drift.frozen);
            scheduleWorkingSession();
            nextFrame();
        });
        action(actions, "Home", () -> {
            rememberUndo();
            engine.synth.drift.home();
            scheduleWorkingSession();
            nextFrame();
        });
        driftControls.addView(actions);
        addPanelBelow(page, driftControls, -1);
    }

    private void openScreenControls() {
        if (!engine.synthMode()) return;
        closeUpperPanel();
        setSurfaceMode(0);
        if (movingSynthCells) surface.cancelTouches(SystemClock.uptimeMillis());
        editingDrift = movingSynthCells = movingScreen = false;
        configuringSieve = false;
        editingScreen = true;
        refreshSynthPage();
        invalidateSurface();
    }

    private void buildScreenControls(LinearLayout page) {
        screenControls = controlPanel(LinearLayout.VERTICAL);
        LinearLayout actions = controlPanel(LinearLayout.HORIZONTAL);
        action(actions, "Back", () -> {
            if (configuringSieve) closeUpperPanel();
            editingScreen = movingScreen = false;
            refreshSynthPage();
            invalidateSurface();
        });
        screenPower = action(actions, "Sieve off", () -> {
            rememberUndo();
            engine.synth.screen.enabled = !engine.synth.screen.enabled;
            scheduleWorkingSession();
            refreshScreenControls();
            nextFrame();
        });
        screenMove = action(actions, "Move sieve", () -> {
            if (configuringSieve) closeUpperPanel();
            if (!movingScreen) surface.cancelTouches(SystemClock.uptimeMillis());
            movingScreen = !movingScreen;
            refreshScreenControls();
            invalidateSurface();
        });
        action(actions, "Home", () -> {
            rememberUndo();
            engine.synth.screen.place(.5f, .5f, 0);
            scheduleWorkingSession();
            refreshScreenControls();
            nextFrame();
        });
        action(actions, "Configure", this::showSieveConfiguration);
        screenControls.addView(actions);
        LinearLayout offsets = controlPanel(LinearLayout.HORIZONTAL);
        screenX = screenSlider(offsets, "X", -50, 50, 0, "%", v -> {
            SlabScreen s = engine.synth.screen;
            s.place(.5f + v / 100f, s.centerY, s.angle);
        });
        screenY = screenSlider(offsets, "Y", -50, 50, 0, "%", v -> {
            SlabScreen s = engine.synth.screen;
            s.place(s.centerX, .5f + v / 100f, s.angle);
        });
        screenControls.addView(offsets);
        LinearLayout shape = controlPanel(LinearLayout.HORIZONTAL);
        screenAngle = screenSlider(shape, "Angle", -180, 180, 0, "°", v -> {
            SlabScreen s = engine.synth.screen;
            s.place(s.centerX, s.centerY, v);
        });
        screenOpening = screenSlider(shape, "Size", 0, 100, SlabScreen.DEFAULT_OPENING, "%",
                v -> {
                    engine.synth.screen.opening = v;
                    if (configuringSieve) {
                        configSize.update(v);
                        sievePreview.invalidate();
                    }
                });
        screenControls.addView(shape);
        addPanelBelow(page, screenControls, -1);
    }

    private void selectMiddleHole() {
        SlabSieveLayout map = engine.synth.screen.layout();
        pickedHole = map.mesh.cellAt(0, 0);
    }

    private void chooseSieveSpacing(int spacing) {
        SlabScreen screen = engine.synth.screen;
        if (screen.spacing() == spacing) return;
        rememberUndo();
        screen.select(spacing);
        selectMiddleHole();
        updateSieveConfiguration();
    }

    private void updateSieveConfiguration() {
        scheduleWorkingSession();
        refreshScreenControls();
        invalidateSurface();
        nextFrame();
    }

    private void showSieveConfiguration() {
        LinearLayout panel = makeUpperPanel("SIEVE  /  BANK " + RoutPercussion.bankName(activeBank), this::closeUpperPanel);
        movingScreen = false;
        selectMiddleHole();
        LinearLayout spacings = controlPanel(LinearLayout.HORIZONTAL);
        for (int i = 0; i < spacingButtons.length; i++) {
            final int spacing = i;
            spacingButtons[i] = action(spacings, SlabSieveLayout.SPACING_NAMES[i], () -> chooseSieveSpacing(spacing));
        }
        panel.addView(spacings);
        LinearLayout body = controlPanel(LinearLayout.HORIZONTAL);
        panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        sievePreview = new SieveMapView();
        LinearLayout map = controlPanel(LinearLayout.VERTICAL);
        body.addView(map, new LinearLayout.LayoutParams(0, -1, 1));
        map.addView(sievePreview, new LinearLayout.LayoutParams(-1, 0, 1));
        if (showHelpers) {
            TextView hint = label("D-pad selects  ·  A / Select toggles", 12, MUTED);
            hint.setGravity(Gravity.CENTER);
            map.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout side = controlPanel(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sideSize = new LinearLayout.LayoutParams(0, -1, 1.2f);
        sideSize.leftMargin = dp(12);
        body.addView(side, sideSize);
        LinearLayout tabs = controlPanel(LinearLayout.HORIZONTAL);
        side.addView(tabs);
        sieveLayoutTab = action(tabs, "Openings", () -> showSieveTab(false));
        sieveResponseTab = action(tabs, "Response", () -> showSieveTab(true));
        sieveScroll = new ScrollView(this);
        side.addView(sieveScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout pages = controlPanel(LinearLayout.VERTICAL);
        sieveScroll.addView(pages);
        sieveLayoutControls = controlPanel(LinearLayout.VERTICAL);
        sieveResponseControls = controlPanel(LinearLayout.VERTICAL);
        pages.addView(sieveLayoutControls);
        pages.addView(sieveResponseControls);
        LinearLayout modeRow = controlPanel(LinearLayout.HORIZONTAL);
        sieveResponseControls.addView(modeRow);
        sieveResponse = action(modeRow, "Response", this::chooseSieveResponse);
        SlabScreen screen = engine.synth.screen;
        sieveCutoff = addUpperSlider(sieveResponseControls, "CUTOFF", 0, 100, screen.cutoff,
                v -> SlabScreen.cutoffHz(v) + " Hz", v -> { engine.synth.screen.cutoff = v; nextFrame(); });
        sieveCutoff.enableReset(SlabScreen.DEFAULT_CUTOFF);
        String[] names = {"SENSITIVITY", "DECAY", "SPACING", "WIDTH", "MEMORY", "TAIL"};
        for (int i = 0; i < names.length; i++) {
            final int id = i;
            sieveShape[i] = addUpperSlider(sieveResponseControls, names[i], 0, 100, i % 2 == 0 ? screen.amount : screen.shape,
                    v -> id == 1 ? SlabScreen.decayMs(v) + " ms" : id == 4 ? SlabScreen.memoryMs(v) + " ms"
                    : id == 5 ? SlabScreen.tailMs(v) + " ms" : id == 2 ? Math.round(3+.21f*v) + " st" : v + "%",
                    v -> { if (id % 2 == 0) engine.synth.screen.amount = v; else engine.synth.screen.shape = v; nextFrame(); });
            sieveShape[i].enableReset(50);
        }
        configSize = addUpperSlider(sieveLayoutControls, "SIZE", 0, 100, screen.opening, v -> v + "%", v -> {
            engine.synth.screen.opening = v;
            screenOpening.update(v);
            sievePreview.invalidate();
            nextFrame();
        });
        configSize.enableReset(SlabScreen.DEFAULT_OPENING);
        LinearLayout cell = controlPanel(LinearLayout.HORIZONTAL);
        sieveLayoutControls.addView(cell);
        sieveHole = action(cell, "Cell", () -> {
            rememberUndo();
            engine.synth.screen.toggle(pickedHole);
            updateSieveConfiguration();
        });
        holeSize = addUpperSlider(sieveLayoutControls, "HOLE", 25, 150, screen.layout().size(pickedHole), v -> v + "%", v -> {
            engine.synth.screen.resize(pickedHole, v);
            sievePreview.invalidate();
            nextFrame();
        });
        holeSize.enableReset(100);
        configuringSieve = true;
        showSieveTab(false);
        refreshScreenControls();
        invalidateSurface();
    }

    private void showSieveTab(boolean response) {
        sieveLayoutControls.setVisibility(response ? View.GONE : View.VISIBLE);
        sieveResponseControls.setVisibility(response ? View.VISIBLE : View.GONE);
        PanelStyle.tab(sieveLayoutTab, !response, PanelStyle.ACCENT);
        PanelStyle.tab(sieveResponseTab, response, PanelStyle.ACCENT);
        sieveScroll.scrollTo(0, 0);
    }

    private void chooseSieveResponse() {
        SlabScreen screen = engine.synth.screen;
        SlabScreen.Response[] types = SlabScreen.Response.values();
        String[] names = new String[types.length];
        for (int i = 0; i < names.length; i++) names[i] = types[i].label;
        chooseParameter("Sieve", "Response", names, screen.response.ordinal(), index -> {
            if (screen.response == types[index]) return;
            rememberUndo();
            screen.response = types[index];
            updateSieveConfiguration();
        });
    }

    private final class SieveMapView extends View {
        private final SlabScreenOverlay overlay = new SlabScreenOverlay();

        SieveMapView() {
            super(GestureActivity.this);
            setContentDescription("Sieve map. Tap a cell to edit its opening.");
            setClickable(true);
        }

        void move(int dx, int dy) {
            SlabScreen screen = engine.synth.screen;
            pickedHole = screen.layout().mesh.adjacentCell(pickedHole, dx, dy);
            refreshPickedHole(screen);
        }

        boolean key(KeyEvent event) {
            int code = event.getKeyCode();
            boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
            if (code >= KeyEvent.KEYCODE_DPAD_UP && code <= KeyEvent.KEYCODE_DPAD_RIGHT) {
                // The controller merges hardware key and joystick-hat direction events.
                if (event.isFromSource(InputDevice.SOURCE_GAMEPAD) || event.isFromSource(InputDevice.SOURCE_DPAD))
                    return false;
                if (down) {
                    int dx = code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
                    int dy = code == KeyEvent.KEYCODE_DPAD_UP ? -1 : code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0;
                    move(dx, dy);
                }
                return true;
            }
            switch (code) {
                case KeyEvent.KEYCODE_BUTTON_SELECT:
                case KeyEvent.KEYCODE_BUTTON_A:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (down && event.getRepeatCount() == 0) sieveHole.performClick();
                    return true;
                case KeyEvent.KEYCODE_BUTTON_B:
                case KeyEvent.KEYCODE_BACK:
                    if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) closeUpperPanel();
                    return true;
                default:
                    return false;
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            overlay.editor(canvas, engine.synth.screen, getWidth(), getHeight(),
                    getResources().getDisplayMetrics().density, pickedHole);
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                SlabSieveLayout.Mesh mesh = engine.synth.screen.layout().mesh;
                float scale = SlabScreenOverlay.editorScale(mesh, getWidth(), getHeight());
                float x = (event.getX() - getWidth() * .5f) / scale;
                float y = (getHeight() * .5f - event.getY()) / scale;
                if (Math.abs(x) <= mesh.halfW && Math.abs(y) <= mesh.halfH) {
                    pickedHole = mesh.cellAt(x, y);
                    refreshPickedHole(engine.synth.screen);
                    performClick();
                }
            }
            return true;
        }

        @Override public boolean performClick() { super.performClick(); return true; }
    }

    private UpperSlider screenSlider(LinearLayout row, String name, int min, int max, int initial,
                                     String unit, SliderChange change) {
        LinearLayout column = controlPanel(LinearLayout.VERTICAL);
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        UpperSlider slider = addUpperSlider(column, name, min, max, initial, v -> v + unit, v -> {
            change.update(v);
            nextFrame();
        }, true);
        slider.readout.getLayoutParams().width = dp(83);
        slider.enableReset(initial);
        return slider;
    }

    private void refreshScreenControls() {
        SlabScreen s = engine.synth.screen;
        setText(screenPower, s.enabled ? "Sieve on" : "Sieve off");
        PanelStyle.toggle(screenPower, s.enabled, PanelStyle.ACCENT);
        PanelStyle.toggle(screenMove, movingScreen, PanelStyle.ACCENT);
        screenX.update(Math.round((s.centerX-.5f)*100));
        screenY.update(Math.round((s.centerY-.5f)*100));
        screenAngle.update(Math.round(s.angle));
        screenOpening.update(s.opening);
        if (!configuringSieve) return;
        configSize.update(s.opening);
        setText(sieveResponse, s.response.label + "  ▾");
        sieveResponse.setContentDescription("Sieve response: " + s.response.label);
        ((View)sieveCutoff.slider.getParent()).setVisibility(s.response == SlabScreen.Response.LOW || s.response == SlabScreen.Response.HIGH || s.response == SlabScreen.Response.BANDS ? View.VISIBLE : View.GONE);
        sieveCutoff.update(s.cutoff);
        int pair = s.response == SlabScreen.Response.MEMORY ? 2 : s.response == SlabScreen.Response.BANDS ? 1
                : s.response == SlabScreen.Response.TRANSIENT || s.response == SlabScreen.Response.BODY ? 0 : -1;
        for (int i = 0; i < sieveShape.length; i++) {
            ((View)sieveShape[i].slider.getParent()).setVisibility(i/2 == pair ? View.VISIBLE : View.GONE);
            sieveShape[i].update(i%2 == 0 ? s.amount : s.shape);
        }
        for (int i = 0; i < spacingButtons.length; i++)
            PanelStyle.tab(spacingButtons[i], i == s.spacing(), PanelStyle.ACCENT);
        refreshPickedHole(s);
    }

    private void refreshPickedHole(SlabScreen s) {
        SlabSieveLayout map = s.layout();
        if (pickedHole < 0 || pickedHole >= map.mesh.count) selectMiddleHole();
        sievePreview.invalidate();
        setText(sieveHole, (map.open(pickedHole) ? "Close cell " : "Open cell ") + (pickedHole + 1));
        PanelStyle.toggle(sieveHole, map.open(pickedHole), PanelStyle.ACCENT);
        holeSize.update(map.size(pickedHole));
    }

    private void showMaterialSettings() {
        RoutSynth material = engine.synth;
        LinearLayout panel = makeUpperPanel("MATERIAL  /  " + RoutPercussion.bankName(activeBank), this::closeUpperPanel);
        NoutAnalysis setup = material.analysis.legacy ? NoutAnalysis.DEFAULT : material.analysis;
        int[] draft = {setup.cells, Math.max(0, setup.rests), setup.single, setup.perFile, setup.total};
        UpperSlider[] restControl = new UpperSlider[1];
        int[] order = {material.materialSort};
        boolean[] regions = {setup.regions};
        LinearLayout choices = controlPanel(LinearLayout.HORIZONTAL);
        addMaterialChoice(choices, "Analysis", new String[]{"Hits", "Regions"}, regions[0] ? 1 : 0,
                value -> regions[0] = value == 1);
        addMaterialChoice(choices, "Sort", NoutCorpus.SORT, order[0], value -> order[0] = value);
        addMaterialChoice(choices, "Crossing", new String[]{"Strike", "Blend"}, material.blendCrossings ? 1 : 0, value -> {
            if (material.blendCrossings == (value == 1)) return;
            rememberUndo();
            material.blendCrossings = value == 1;
            scheduleWorkingSession();
            nextFrame();
        });
        addPanelBelow(panel, choices, -1);
        if (material.corpus != null && material.corpus.transformed) {
            choices.getChildAt(0).setVisibility(View.GONE);
            choices.getChildAt(1).setVisibility(View.GONE);
            panel.addView(label("Rendered plates · boundaries and layout are stored with this field",13,MUTED));
            LinearLayout actions = controlPanel(LinearLayout.HORIZONTAL);
            action(actions,"Transform",this::openTransform);
            addPanelBelow(panel,actions,-1);
            return;
        }
        addUpperSlider(panel, "CELL LIMIT", 1, NoutCorpus.ZONES, draft[0], Integer::toString, value -> {
            draft[0] = value;
            draft[1] = Math.min(draft[1], value - 1);
            restControl[0].setMaximum(value - 1, draft[1]);
        }, false).enableReset(NoutAnalysis.DEFAULT.cells);
        restControl[0] = addUpperSlider(panel, "REST CELLS", 0, draft[0] - 1, draft[1], Integer::toString,
                value -> draft[1] = value, false);
        restControl[0].enableReset(NoutAnalysis.DEFAULT.rests);
        addUpperSlider(panel, "SINGLE WAV", 1, 120, draft[2], value -> value + " S", value -> draft[2] = value, false).enableReset(NoutAnalysis.DEFAULT.single);
        addUpperSlider(panel, "PER FILE", 1, 120, draft[3], value -> value + " S", value -> draft[3] = value, false).enableReset(NoutAnalysis.DEFAULT.perFile);
        addUpperSlider(panel, "GROUP TOTAL", 32, 600, draft[4], value -> value + " S", value -> draft[4] = value, false).enableReset(NoutAnalysis.DEFAULT.total);
        LinearLayout actions = controlPanel(LinearLayout.HORIZONTAL);
        action(actions,"Transform",this::openTransform).setEnabled(material.corpus != null);
        action(actions, material.materialId.isEmpty() ? "APPLY" : "APPLY & REANALYZE", () ->
                applyAnalysis(material, order[0], new NoutAnalysis(draft[0], draft[2], draft[3], draft[4], draft[1], false, regions[0])));
        addPanelBelow(panel, actions, -1);
    }

    private void openTransform() {
        if (importingMaterial || engine.synth.corpus == null) { toast("Wait for material to load"); return; }
        LinearLayout panel = makeUpperPanel("TRANSFORM  /  " + RoutPercussion.bankName(activeBank), () -> {
            if (transformEditor != null && transformEditor.picking) transformEditor.controls();
            else showMaterialSettings();
        });
        transformEditor = new TransformEditor(panel);
        transformEditor.controls();
    }

    private final class TransformEditor {
        final int bank = activeBank;
        final RoutSynth owner = engine.synth;
        final NoutCorpus source = owner.corpus;
        final LinearLayout panel;
        LinearLayout body;
        TextView status;
        Button apply;
        int cell, mode, stretch = 160, blur = 20, partials = 16, wet = 75, irMs = 500;
        boolean families, tail = true, picking;
        NoutTransform.Normalize normalize = NoutTransform.Normalize.PLATE;
        short[] ir;
        String irLabel = "Choose impulse";
        int motionCell = -1, transfer = 80, variation = 1, contour;
        int[] learningCells;
        static final int PICK_PLATE = 0, PICK_IR = 1, PICK_MOTION = 2, PICK_LEARN = 3;
        int match=65;
        NoutTransform job;
        NoutCorpus built;

        TransformEditor(LinearLayout panel) {
            this.panel = panel;
            cell = source.populated(selectedSynthCell) ? selectedSynthCell : 0;
            while (!source.populated(cell)) cell++;
        }
        boolean current() {
            return transformEditor == this && !isDestroyed() && activeBank == bank
                    && engine.synth == owner && owner.corpus == source;
        }
        void cancel() {
            if (job != null) job.cancelled = true;
            job = null;
            stopMaterialPreview();
        }
        int[] trainingCells() {
            if (learningCells != null) return learningCells;
            int[] nearby = new int[Math.min(4, source.playableCells())];
            int count = 0;
            for (int i = 0; i < source.count && count < nearby.length; i++) {
                int next = source.anchorCell(source.neighbor(cell, i));
                if (next >= 0) nearby[count++] = next;
            }
            return Arrays.copyOf(nearby, count);
        }
        NoutTransform recipe() {
            NoutTransform.Generation generation = null;
            if (mode == NoutTransform.BREED || mode == NoutTransform.LEARN) {
                int[] cells = mode == NoutTransform.LEARN ? trainingCells() : new int[0];
                int[] examples = new int[cells.length];
                for (int i = 0; i < cells.length; i++) examples[i] = source.neighbor(cells[i], 0);
                int motion = motionCell < 0 ? -1 : source.neighbor(motionCell, 0);
                generation = new NoutTransform.Generation(motion, transfer, variation, contour, examples);
            }
            return new NoutTransform(source, mode, families, stretch, mode==NoutTransform.SELFSIM ? match : blur, partials, wet, irMs, tail, ir, normalize, generation);
        }
        void clearBody() {
            while (panel.getChildCount() > 2) panel.removeViewAt(2);
        }
        void changed() {
            built = null;
            if (apply != null) apply.setEnabled(false);
            if (status != null) status.setText(summary());
        }
        String summary() {
            if (!families) return source.playableCells() + " playable plates · keep current positions and rests";
            int groups = recipe().familyCount();
            return groups + " of " + source.playableCells() + " source plates × 3 · "
                    + (groups*3 + source.cells-source.playableCells()) + " cells including rests";
        }
        LinearLayout row(LinearLayout parent) {
            LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
            addPanelBelow(parent,row,-1);
            return row;
        }
        void controls() {
            picking = false;
            clearBody();
            status = null; apply = null;
            ScrollView scroll = new ScrollView(GestureActivity.this);
            body = controlPanel(LinearLayout.VERTICAL);
            scroll.addView(body);
            panel.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            LinearLayout modes = row(body);
            addMaterialChoice(modes,"Method",NoutTransform.METHODS,mode, n -> {
                if (mode != n) { mode=n; changed(); controls(); }
            });
            addMaterialChoice(modes,"Field",new String[]{"Keep Layout","Build Families"},families?1:0,n -> {
                if (families == (n == 1)) return;
                families = n == 1;
                if (!families && normalize == NoutTransform.Normalize.FAMILY) normalize = NoutTransform.Normalize.PLATE;
                changed();
                controls();
            });
            LinearLayout sources = row(body);
            action(sources,(mode == NoutTransform.BREED ? "Body · " : "Plate · ") + owner.cellLabel(cell), () -> pick(PICK_PLATE));
            if (mode == NoutTransform.CONVOLVE) {
                action(sources,"IR plate", () -> pick(PICK_IR));
                action(sources,"IR WAV", () -> {
                    impulsePicker = this;
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
                    openFiles(intent,RoutDocuments.DOCUMENTS,OPEN_IMPULSE);
                });
                body.addView(label("IR · " + irLabel,13,MUTED));
                addUpperSlider(body,"IR LENGTH",1,2000,irMs,v->v+" ms",v->{irMs=v; changed();},false).enableReset(500);
                addUpperSlider(body,"WET MIX",0,100,wet,v->v+"%",v->{wet=v; changed();},false).enableReset(75);
            } else if (mode == NoutTransform.SELFSIM) {
                addUpperSlider(body,"MATCH",0,100,match,v->v+"%",v->{match=v; changed();},false).enableReset(65);
                addUpperSlider(body,"WET MIX",0,100,wet,v->v+"%",v->{wet=v; changed();},false).enableReset(75);
            } else if (mode == NoutTransform.BREED || mode == NoutTransform.LEARN) {
                if (mode == NoutTransform.BREED) {
                    action(sources, "Motion · " + (motionCell < 0 ? "Self" : owner.cellLabel(motionCell)), () -> pick(PICK_MOTION));
                    body.addView(label("Build uses each source plate as Body. Self follows that plate.", 13, MUTED));
                } else {
                    action(sources, (learningCells == null ? "Nearby · " : "Sources · ") + trainingCells().length, () -> pick(PICK_LEARN));
                    addMaterialChoice(row(body), "Contour", NoutTransform.Generation.CONTOURS, contour,
                            n -> { contour=n; changed(); });
                }
                addUpperSlider(body,mode == NoutTransform.BREED ? "TRANSFER" : "AMOUNT",0,100,transfer,
                        v->v+"%",v->{transfer=v; changed();},false).enableReset(80);
                addUpperSlider(body,"VARIATION",1,128,variation,Integer::toString,
                        v->{variation=v; changed();},false).enableReset(1);
            } else {
                addUpperSlider(body,"STRETCH",50,400,stretch,v->v+"%",v->{stretch=v; changed();},false).enableReset(160);
                if (mode == NoutTransform.PVOC)
                    addUpperSlider(body,"BLUR",0,100,blur,v->v+"%",v->{blur=v; changed();},false).enableReset(20);
                else addUpperSlider(body,"PARTIALS",1,64,partials,Integer::toString,v->{partials=v; changed();},false).enableReset(16);
            }
            LinearLayout output = row(body);
            if (mode == NoutTransform.CONVOLVE)
                addMaterialChoice(output,"Tail",new String[]{"Trim","Full"},tail?1:0,n->{tail=n==1; changed();});
            String[] levels = families ? new String[]{"Off", "Plate", "Family"} : new String[]{"Off", "Plate"};
            addMaterialChoice(output, "Normalize", levels, normalize.ordinal(), n -> {
                NoutTransform.Normalize selected = NoutTransform.Normalize.values()[n];
                if (selected != normalize) { normalize = selected; changed(); }
            });
            status=label(built == null ? summary() : "Field ready · Apply to this bank",13,MUTED);
            panel.addView(status);
            LinearLayout actions=row(panel);
            action(actions,"Dry",()->playPlate(source,cell));
            action(actions,"Wet",()->run(true));
            action(actions,"Build",()->run(false));
            apply=action(actions,"Apply",this::save);
            apply.setEnabled(built!=null);
        }
        void pick(int target) {
            picking=true; clearBody();
            LinkedHashSet<Integer> chosen = new LinkedHashSet<>();
            if (target == PICK_LEARN) for (int c : trainingCells()) chosen.add(c);
            TextView prompt = label(target == PICK_LEARN ? "Tap 1–6 source plates · selected " + chosen.size()
                    : target == PICK_IR ? "Tap a playable impulse plate"
                    : target == PICK_MOTION ? "Tap a plate for its motion" : "Tap a plate to audition",14,INK);
            panel.addView(prompt);
            RoutSynthField field=new RoutSynthField();
            View map=new View(GestureActivity.this) {
                final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas canvas) {
                    if (!current()) return;
                    field.draw(canvas,engine,getWidth(),getHeight(),getResources().getDisplayMetrics().density,
                            PanelStyle.regular(getContext()),target == PICK_MOTION && motionCell >= 0 ? motionCell : cell,null,bank,laneColors);
                    if (target == PICK_LEARN) {
                        marker.setColor(PanelStyle.ACCENT);
                        for (int c : chosen) canvas.drawCircle(owner.geometry.siteX[c] * getWidth(),
                                (1-owner.geometry.siteY[c]) * getHeight(), dp(4), marker);
                    }
                }
                @Override public boolean onTouchEvent(MotionEvent event) {
                    if (event.getActionMasked()==MotionEvent.ACTION_UP && current()) {
                        int value=owner.geometry.cellAt(event.getX()/getWidth(),1-event.getY()/getHeight());
                        if (source.populated(value)) {
                            if (target == PICK_LEARN) {
                                if (!chosen.remove(value)) {
                                    if (chosen.size() >= NoutTransform.Generation.MAX_EXAMPLES) {
                                        toast("Choose up to six plates"); return true;
                                    }
                                    chosen.add(value);
                                }
                                prompt.setText("Tap 1–6 source plates · selected " + chosen.size());
                                invalidate();
                                return true;
                            } else if (target == PICK_IR) {
                                ir=NoutTransform.cellImpulse(source,value); irLabel=owner.cellLabel(value); changed();
                            } else if (target == PICK_MOTION) {
                                motionCell=value; changed();
                            } else {
                                cell=value;
                                if (mode == NoutTransform.LEARN && learningCells == null) changed();
                            }
                            controls();
                        } else toast("Choose a playable plate");
                    }
                    return true;
                }
            };
            panel.addView(map,new LinearLayout.LayoutParams(-1,0,1));
            if (target == PICK_MOTION) {
                action(row(panel),"Self",()->{motionCell=-1; changed(); controls();});
            } else if (target == PICK_LEARN) {
                LinearLayout actions=row(panel);
                action(actions,"Nearby",()->{learningCells=null; changed(); controls();});
                action(actions,"Done",()->{
                    if (chosen.isEmpty()) { toast("Choose at least one source plate"); return; }
                    learningCells=new int[chosen.size()];
                    int i=0;
                    for (int c : chosen) learningCells[i++]=c;
                    changed(); controls();
                });
            }
        }
        void busy(String message) {
            clearBody(); apply=null;
            status=label(message,16,INK);
            panel.addView(status,new LinearLayout.LayoutParams(-1,0,1));
            action(row(panel),"Cancel",()->{cancel(); controls();});
        }
        void fail(NoutTransform request, Throwable e) {
            handler.post(()->{
                if (current() && job==request) { job=null; controls(); toast(e.getMessage()); }
            });
        }
        void loadIr(Uri uri) {
            NoutTransform request=job=recipe();
            busy("Reading impulse…");
            MATERIAL_FILES.execute(()->{
                File tmp=null;
                try {
                    tmp=File.createTempFile("plate-ir-",".wav",getCacheDir());
                    NoutCorpus.copy(getContentResolver(),uri,tmp);
                    short[] samples=NoutTransform.loadImpulse(tmp.getAbsolutePath());
                    String name=NoutCorpus.name(getContentResolver(),uri,"WAV");
                    handler.post(()->{
                        if (!current() || job!=request) return;
                        job=null; ir=samples; irLabel=name; changed(); controls();
                    });
                } catch(IOException | RuntimeException | OutOfMemoryError e) { fail(request,e); }
                finally { if (tmp!=null) tmp.delete(); }
            });
        }
        void run(boolean preview) {
            stopMaterialPreview();
            if (mode==NoutTransform.CONVOLVE && ir==null) { toast("Choose an IR plate or IR WAV"); return; }
            NoutTransform request=job=recipe();
            final int audition=preview ? cell : -1;
            busy(preview ? "Rendering plate…" : "Building field…");
            MATERIAL_FILES.execute(()->{
                try {
                    int[] last={-1};
                    NoutCorpus result=request.build(audition, percent->{
                        if (last[0]==percent/5) return;
                        last[0]=percent/5;
                        handler.post(()->{if (current() && job==request) status.setText((preview?"Rendering plate · ":"Building field · ")+percent+"%");});
                    });
                    handler.post(()->{
                        if (!current() || job!=request) return;
                        job=null;
                        if (!preview) built=result;
                        controls();
                        if (preview && started) playPlate(result,0);
                    });
                } catch(IOException | RuntimeException | OutOfMemoryError e) { fail(request,e); }
            });
        }
        void save() {
            if (!current() || built==null) return;
            final NoutCorpus result=built;
            final boolean regroup=families;
            String title=NoutTransform.METHODS[mode]+" · "+owner.materialName;
            String name=title.substring(0,Math.min(230,title.length()));
            NoutTransform request=job=recipe();
            busy("Saving transformed field…");
            MATERIAL_FILES.execute(()->{
                try {
                    NoutCorpus.Source saved=NoutPlateFile.save(materialLibrary(),name,result);
                    handler.post(()->{
                        if (!current() || job!=request) {
                            MATERIAL_FILES.execute(()->{
                                File folder=new File(materialLibrary(),saved.id);
                                new File(folder,"00.wav").delete(); folder.delete();
                            });
                            return;
                        }
                        rememberUndo();
                        job=null;
                        if (regroup) {
                            owner.drift.home();
                            for (int c=0;c<RoutSynth.FIELD_CELLS;c++) owner.resetCell(c);
                        }
                        owner.materialId=saved.id; owner.materialName=saved.name; owner.corpus=saved.corpus;
                        materialCache.put(materialKey(owner),saved.corpus);
                        materialRequests[bank]=null;
                        closeUpperPanel(); refreshSynthPage();
                        updateAfterLoopEdit(SystemClock.uptimeMillis());
                        toast("Transformed field applied");
                    });
                } catch(IOException | RuntimeException | OutOfMemoryError e) { fail(request,e); }
            });
        }
    }

    private void playPlate(NoutCorpus corpus,int cell) {
        percussionAudio.open(getSystemService(AudioManager.class));
        handler.removeCallbacks(endMaterialPreview);
        percussionAudio.material(NoutCorpusVoices.PREVIEW,corpus,cell,108,++previewArticulation,0,.32f,
                NoutSamplePatch.SAMPLE,RoutPercussion.Route.PREVIEW);
        handler.postDelayed(endMaterialPreview,20+corpus.length(corpus.neighbor(cell,0))*1000L/NoutCorpus.RATE);
    }

    private void addMaterialChoice(LinearLayout row, String label, String[] names, int initial,
                                   java.util.function.IntConsumer changed) {
        int[] current = {initial};
        Button button = button(label + " · " + names[initial]);
        appendButton(row, button);
        button.setOnClickListener(view -> menu().setTitle(label).setSingleChoiceItems(names, current[0], (dialog, i) -> {
            current[0] = i;
            button.setText(label + " · " + names[i]);
            changed.accept(i);
        }).setNegativeButton("Cancel", null).show());
    }

    private void applyAnalysis(RoutSynth material, int sort, NoutAnalysis analysis) {
        if (importingMaterial || engine.synth != material) return;
        if (sort == material.materialSort && material.analysis.same(analysis)) {
            closeUpperPanel();
            return;
        }
        if (material.materialId.isEmpty()) {
            commitAnalysis(material, sort, analysis, null);
            return;
        }
        int bank = activeBank;
        String id = material.materialId;
        importingMaterial = true;
        toast("Analysing material");
        MATERIAL_FILES.execute(() -> {
            try {
                NoutCorpus corpus = NoutCorpus.read(materialLibrary(), id, sort, analysis);
                handler.post(() -> {
                    importingMaterial = false;
                    if (!isDestroyed() && banks[bank].synth == material && id.equals(material.materialId)) {
                        commitAnalysis(material, sort, analysis, corpus);
                    }
                });
            } catch (IOException | RuntimeException | LinkageError failure) {
                handler.post(() -> {
                    importingMaterial = false;
                    if (!isDestroyed()) toast("Could not analyse material: " + failure.getMessage());
                });
            }
        });
    }

    private void commitAnalysis(RoutSynth material, int sort, NoutAnalysis analysis, NoutCorpus corpus) {
        rememberUndo();
        material.drift.home();
        material.materialSort = sort;
        material.analysis = analysis;
        material.corpus = corpus;
        if (corpus != null) materialCache.put(materialKey(material), corpus);
        if (engine.synth == material) {
            closeUpperPanel();
            refreshSynthPage();
        }
        updateAfterLoopEdit(SystemClock.uptimeMillis());
    }

    private void showSampleBrowser() { showSampleBrowser(false); }

    private void showSampleBrowser(boolean fromEditor) {
        if (!engine.synthMode()) return;
        int oldFocus = fromEditor && corpusNavigation != null ? corpusNavigation.field() : -1;
        closeUpperPanel();
        surface.cancelTouches(SystemClock.uptimeMillis());
        controllerSticks(0, 0, 0);
        if (controller != null) controller.clearFocus();

        RoutSynth material = engine.synth;
        int path = Math.max(0, selection);
        int bank = activeBank;
        ensureMaterial(bank);
        boolean auto = getPreferences(MODE_PRIVATE).getBoolean(CORPUS_BROWSER_AUTO, false);
        Runnable back = fromEditor ? () -> showSampleEditor(oldFocus) : this::closeUpperPanel;
        soundBrowser = new RoutSoundBrowser(this, pathAddress(path), path, material, auto, (patch, allPaths) -> {
            if (activeBank != bank || engine.synth != material || Math.max(0, selection) != path) return;
            RoutSoundBrowser browser = soundBrowser;
            java.util.function.Consumer<SlabSoundLoad> commit = plan -> {
                if (activeBank != bank || engine.synth != material || Math.max(0, selection) != path
                        || upperPanel != browser) return;
                NoutSamplePatch.Engine prior = material.samplePatch(path).engine;
                if (plan.count > 0) {
                    rememberUndo();
                    plan.apply(material);
                    sampleEditPage = 0;
                    scheduleWorkingSession();
                    refreshSynthPage();
                }
                if (fromEditor && material.samplePatch(path).engine != prior) showSampleEditor();
                else back.run();
            };
            if (allPaths) showBankSoundLoad(material, patch, path, commit);
            else commit.accept(SlabSoundLoad.single(material, patch, path));
        }, back);
        corpusBrowserFromEditor = fromEditor;
        upperPanel = soundBrowser;
        upperSurfaces.addView(soundBrowser, new FrameLayout.LayoutParams(-1, -1));
        soundBrowser.requestFocus();
        soundBrowser.startPreview();
        refreshModReminder();
    }

    private void showBankSoundLoad(RoutSynth material, NoutSamplePatch patch, int path,
                                   java.util.function.Consumer<SlabSoundLoad> commit) {
        LinearLayout body = controlPanel(LinearLayout.VERTICAL);
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        boolean[] fill = {true};
        int[] range = {0};
        RoutDialog dialog = menu().setTitle("LOAD ALL 6  /  " + patch.engine.label).setView(body)
                .setNegativeButton("Cancel", null).setPositiveButton("Load", (d, i) ->
                        commit.accept(new SlabSoundLoad(material, patch, path, fill[0], range[0]))).create();
        Button[] scope = new Button[2];
        TextView paths = label("", 13, INK);
        Runnable update = () -> {
            SlabSoundLoad plan = new SlabSoundLoad(material, patch, path, fill[0], range[0]);
            StringBuilder list = new StringBuilder("PATHS");
            for (int lane = 0; lane < plan.targets.length; lane++)
                if (plan.targets[lane] != null) list.append("  ").append(lane + 1);
            paths.setText(plan.count == 0 ? "NO PATHS TO CHANGE" : list.toString());
            for (int i = 0; i < 2; i++) PanelStyle.toggle(scope[i], fill[0] == (i == 0), PanelStyle.ACCENT);
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setEnabled(plan.count != 0);
        };
        scope[0] = action(row, "Fill unassigned", () -> { fill[0] = true; update.run(); });
        scope[1] = action(row, "Overwrite all", () -> { fill[0] = false; update.run(); });
        addPanelBelow(body, row, -1);
        addUpperSlider(body, "VARIATION", 0, 100, 0, value -> value == 0 ? "IDENTICAL" : value + "%",
                value -> { range[0] = value; update.run(); }, false).enableReset(0);
        body.addView(paths);
        update.run();
        dialog.show();
    }

    private void showSampleEditor() { showSampleEditor(-1); }

    private void showSampleEditor(int restoreField) {
        RoutSynth material = engine.synth;
        int lane = Math.max(0, selection);
        NoutSamplePatch initial = material.samplePatch(lane);
        LinearLayout panel = makeUpperPanel(pathAddress(lane) + "  /  " + initial.engine.label,
                this::closeUpperPanel, header -> {
                    addClipHeader(header, null, lane);
                });
        sampleEditor = true;
        sampleEditorLane = lane;
        NoutEnginePages.Page[] pages = NoutEnginePages.forEngine(initial.engine);
        sampleEditPage = Math.min(sampleEditPage, pages.length - 1);
        LinearLayout tabs = new LinearLayout(this);
        boolean wide = getResources().getConfiguration().screenWidthDp >= 720;
        String[] names = {"AMP ADSR", "FILTER ADSR", initial.engine.label};
        for (int i = 0; i < names.length; i++) {
            int section = i;
            Button tab = action(tabs, names[i], () -> showSampleSection(section));
            fitSoundRow(tab);
            PanelStyle.tab(tab, section == sampleSection, PanelStyle.ACCENT);
        }
        panel.addView(tabs, new LinearLayout.LayoutParams(-1, dp(42)));
        if (sampleSection == 2 && pages.length > 1) {
            LinearLayout pager = new LinearLayout(this);
            pager.setBaselineAligned(false);
            Button previous = action(pager, "‹", () -> stepSamplePage(-1));
            fitSoundRow(previous);
            previous.setContentDescription("Previous engine page");
            TextView title = label(pages[sampleEditPage].name + "  " + (sampleEditPage + 1)
                    + "/" + pages.length, 13, INK);
            title.setGravity(Gravity.CENTER);
            pager.addView(title, new LinearLayout.LayoutParams(0, -1, 6));
            Button next = action(pager, "›", () -> stepSamplePage(1));
            fitSoundRow(next);
            next.setContentDescription("Next engine page");
            LinearLayout.LayoutParams bounds = new LinearLayout.LayoutParams(-1, dp(40));
            bounds.topMargin = dp(8);
            panel.addView(pager, bounds);
        } else if (sampleSection < 2) {
            sampleEnvelopePlot = new NoutEnvelopePlot(this, sampleSection == 1, initial);
            LinearLayout.LayoutParams plot = new LinearLayout.LayoutParams(-1, 0, 1);
            plot.topMargin = dp(8);
            panel.addView(sampleEnvelopePlot, plot);
        }

        int[] parameters = sampleSection == 0 ? CORPUS_AMP : sampleSection == 1 ? CORPUS_FILTER
                : pages[sampleEditPage].controls;
        int count = 0;
        for (int parameter : parameters) {
            if (sampleSection < 2 || NoutEnginePages.visible(initial, parameter)) count++;
        }
        sampleFields = new NoutSoundField[count];
        int field = 0;
        for (int parameter : parameters) {
            if (sampleSection == 2 && !NoutEnginePages.visible(initial, parameter)) continue;
            sampleFields[field++] = new NoutSoundField(material, lane, parameter);
        }
        LinearLayout controls = controlPanel(LinearLayout.VERTICAL);
        controls.setPadding(0, 0, 0, 0);
        int columns = sampleSection == 0 && wide ? count : sampleSection < 2 ? 5 : 4;
        RoutParameterField.addGrid(controls, sampleFields, columns, sampleSection < 2 ? 68 : 94);
        if (sampleSection == 2) {
            ScrollView scroller = new ScrollView(this);
            scroller.setVerticalScrollBarEnabled(false);
            scroller.addView(controls, new ScrollView.LayoutParams(-1, -2));
            LinearLayout.LayoutParams body = new LinearLayout.LayoutParams(-1, 0, 1);
            if (pages.length == 1) body.topMargin = dp(8);
            panel.addView(scroller, body);
        } else panel.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        if (showHelpers && sampleSection < 2)
            panel.addView(label("D-pad selects  ·  Select adjusts  ·  X auditions", 12, MUTED),
                    new LinearLayout.LayoutParams(-1, dp(22)));
        LinearLayout row = new LinearLayout(this);
        fitSoundRow(action(row, "Audition", () -> auditionMaterial(lane)));
        fitSoundRow(action(row, "Browse Sounds", () -> showSampleBrowser(true)));
        fitSoundRow(action(row, "Copy to…", () -> copySoundToPaths(lane)));
        panel.addView(row, new LinearLayout.LayoutParams(-1, dp(44)));
        corpusNavigation = new NoutEditorNavigation(panel, this::closeUpperPanel, () -> auditionMaterial(lane));
        corpusNavigation.restoreField(restoreField);
        nextFrame();
    }

    private void fitSoundRow(Button button) {
        LinearLayout.LayoutParams bounds = (LinearLayout.LayoutParams) button.getLayoutParams();
        bounds.height = -1;
        bounds.topMargin = bounds.bottomMargin = 0;
        PanelStyle.menuButton(button, thorBuild(), false);
    }

    private void showSampleSection(int section) {
        sampleSection = section;
        showSampleEditor();
    }

    private void stepSamplePage(int step) {
        NoutSamplePatch patch = engine.synth.samplePatch(Math.max(0, selection));
        sampleEditPage = Math.floorMod(sampleEditPage + step, NoutEnginePages.forEngine(patch.engine).length);
        showSampleEditor();
    }

    private final class NoutSoundField extends RoutParameterField {
        private final RoutSynth material;
        private final int lane, parameter, low, high;
        private final NoutSamplePatch.Control control;
        private final NoutSamplePatch.Engine soundEngine;

        NoutSoundField(RoutSynth material, int lane, int parameter) {
            super(GestureActivity.this, parameter == NoutSamplePatch.SPREAD && material.samplePatch(lane).pairedGrains()
                    ? "PARTNER SHARE" : sampleParameterName(material.samplePatch(lane).engine, parameter),
                    NoutEnginePages.sliderTravel(material.samplePatch(lane).engine, parameter));
            this.material = material;
            this.lane = lane;
            this.parameter = parameter;
            control = NoutSamplePatch.CONTROLS[parameter];
            low = control.min;
            soundEngine = material.samplePatch(lane).engine;
            high = NoutEnginePages.sliderMax(soundEngine, parameter);
            focusTarget().setTag(parameter);
            show(material.samplePatch(lane));
        }

        private int position(int value) {
            return NoutEnginePages.sliderPosition(soundEngine, parameter, value);
        }

        void show(NoutSamplePatch playing) {
            if (!isTouchEditing()) updateField(playing);
        }

        private void updateField(NoutSamplePatch playing) {
            if (NoutEnginePages.automatic(playing, parameter)) {
                showValue("AUTO", 0, false, Float.NaN);
                showFocus(false, false, false);
                return;
            }
            int base = material.samplePatch(lane).values[parameter];
            int live = playing.values[parameter];
            int travel = NoutEnginePages.sliderTravel(playing.engine, parameter);
            float marker = base == live || travel == 0 ? Float.NaN : position(live) / (float) travel;
            showValue(control.display(base) + (base == live ? "" : "  /  " + control.display(live)),
                    Math.min(travel, position(base)), base != live, marker);
            showFocus(false, false, parameter != NoutSamplePatch.FILTER_AMOUNT
                    || material.samplePatch(lane).values[NoutSamplePatch.FILTER_PEAK] == 0);
        }

        @Override void focusField() {
            if (corpusNavigation != null) corpusNavigation.focus(focusTarget());
        }

        @Override boolean adjustPosition(int position, boolean undo) {
            return applyValue(NoutEnginePages.sliderValue(soundEngine, parameter, position), undo);
        }

        @Override boolean controllerStep(int direction, boolean coarse) {
            if (!NoutEnvelope.timedControl(parameter) && NoutEnginePages.lowRange(soundEngine, parameter) == null) return false;
            int value = material.samplePatch(lane).values[parameter];
            int step = coarse ? 10 : 1;
            if (applyValue(Math.max(low, Math.min(high, value + direction * step)), true)) finishChange();
            return true;
        }

        private boolean applyValue(int value, boolean undo) {
            if (material.samplePatch(lane).values[parameter] == value) return false;
            if (undo) rememberUndo();
            editSampleControl(material, lane, parameter, value);
            updateField(material.samplePatch(lane));
            return true;
        }

        @Override void finishChange() {
            scheduleWorkingSession();
            show(material.samplePatch(lane));
        }

        @Override void restoreDefault() {
            int initial = NoutSamplePatch.defaults(material.samplePatch(lane).engine).values[parameter];
            if (applyValue(initial, true)) finishChange();
        }

        @Override void choose() {
            int value = material.samplePatch(lane).values[parameter];
            int selected = value;
            int[] order = parameter == NoutSamplePatch.LAYERS ? NoutSamplePatch.WEAVE_MENU_ORDER : null;
            String[] names = control.choices;
            if (order != null) {
                names = new String[order.length];
                for (int i = 0; i < order.length; i++) {
                    names[i] = control.display(order[i]);
                    if (order[i] == value) selected = i;
                }
            }
            menu().setTitle(control.label).setSingleChoiceItems(names, selected, (dialog, row) -> {
                        if (applyValue(order == null ? row : order[row], true)) finishChange();
                        showSampleEditor(parameter);
                    }).setNegativeButton("Cancel", null).show();
        }
    }

    private void editSampleControl(RoutSynth material, int lane, int parameter, int value) {
        NoutSamplePatch patch = material.samplePatch(lane);
        recordControl(material, lane * NoutParameterClip.STRIDE + parameter, patch.values[parameter], value);
        material.setSamplePatch(lane, patch.with(parameter, value));
        nextFrame();
    }

    private void recordControl(RoutSynth material, int key, int before, int value) {
        if (!recordingClip || before == value) return;
        NoutParameterClip clip = material.clips.current();
        int tick = material.clipTick(SystemClock.uptimeMillis());
        if (clip.record(key, tick, before, value, !clipWritten.get(key))) clipWritten.set(key);
    }

    private void editClipMix(RoutSynth synth, int lane, int control, int value) {
        boolean ensemble = control == NoutParameterClip.ENSEMBLE;
        int before = ensemble ? synth.ensembleSends[lane] : synth.mix[lane][control];
        recordControl(synth, NoutParameterClip.mixKey(lane, control), before, value);
        if (ensemble) synth.setEnsembleSend(lane, value);
        else synth.setMix(lane, RoutSynth.MIX[control], value);
        flushMidi(SystemClock.uptimeMillis());
    }

    static String sampleParameterName(NoutSamplePatch.Engine engine, int parameter) {
        if (engine == NoutSamplePatch.Engine.MOTION && parameter == NoutSamplePatch.JITTER) return "JITTER";
        if (engine == NoutSamplePatch.Engine.MOTION && parameter == NoutSamplePatch.MOTOR_RATE) return "PACKET RATE";
        return NoutSamplePatch.CONTROLS[parameter].label;
    }

    static String sampleParameterLabel(int parameter, int value) {
        return NoutSamplePatch.CONTROLS[parameter].display(value);
    }

    private void auditionMaterial(int lane) { auditionMaterial(engine.synth.samplePatch(lane)); }

    void auditionMaterial(NoutSamplePatch patch) {
        RoutSynth material = engine.synth;
        if (material.corpus == null) {
            toast("Load material first");
            return;
        }
        int cell = 0;
        while (cell < material.corpus.cells && !material.corpus.populated(cell)) cell++;
        if (cell == material.corpus.cells) {
            toast("No playable cells");
            return;
        }
        percussionAudio.open(getSystemService(AudioManager.class));
        handler.removeCallbacks(endMaterialPreview);
        int stamp = ++previewArticulation;
        percussionAudio.material(NoutCorpusVoices.PREVIEW, material.corpus, cell, 108, stamp, 0, .32f,
                patch, RoutPercussion.Route.PREVIEW, material.adjacentPartner(cell, patch));
        handler.postDelayed(endMaterialPreview, NoutEnvelope.auditionGateMs(patch));
    }

    void stopMaterialPreview() {
        handler.removeCallbacks(endMaterialPreview);
        percussionAudio.material(NoutCorpusVoices.PREVIEW, null, -1, 0, 0, 0, 0, null, null);
    }

    private void addClipHeader(LinearLayout header, PercPage mixer, int lane) {
        Button stop = action(header, "STOP REC", () -> {
            if (mixer == null) stopParameterRecording();
            else {
                finishParameterRecording();
                showNotePage(mixer);
            }
        });
        stop.setVisibility(recordingClip ? View.VISIBLE : View.GONE);
        PanelStyle.menuButton(stop, thorBuild(), true);
        Button clip = action(header, recordingClip ? "BACK TO CLIP" : "CONTROL CLIP", () -> {
            clipEditorMixer = mixer;
            clipEditorFocus = corpusNavigation == null ? -1 : corpusNavigation.field();
            clipEditorLane = lane;
            clipEditorBank = activeBank;
            clipEditorPage = sampleEditPage;
            clipEditorSection = sampleSection;
            showParameterClip(true);
        });
        PanelStyle.menuButton(clip, thorBuild(), false);
    }

    private void stopParameterRecording() {
        int focus = corpusNavigation == null ? -1 : corpusNavigation.field();
        finishParameterRecording();
        showSampleEditor(focus);
    }

    private void finishParameterRecording() {
        recordingClip = false;
        engine.synth.restartClip(SystemClock.uptimeMillis());
        scheduleWorkingSession();
        refreshSynthPage();
    }

    private void resumeClipEditor() {
        if (clipEditorBank == activeBank && clipEditorMixer != null) {
            showNotePage(clipEditorMixer);
        } else if (clipEditorBank == activeBank && clipEditorLane >= 0) {
            selection = clipEditorLane;
            sampleEditPage = clipEditorPage;
            sampleSection = clipEditorSection;
            refreshSynthPage();
            showSampleEditor(clipEditorFocus);
        } else showSampleEditor();
    }

    private void showParameterClip() {
        if (!engine.synthMode()) return;
        clipEditorFocus = clipEditorLane = clipEditorBank = -1;
        clipEditorMixer = null;
        showParameterClip(false);
    }

    private void showParameterClip(boolean fromEditor) {
        RoutSynth material = engine.synth;
        Runnable back = fromEditor ? this::resumeClipEditor : this::closeUpperPanel;
        LinearLayout panel = makeUpperPanel("CONTROL CLIP  /  BANK " + RoutPercussion.bankName(activeBank)
                + (recordingClip ? "  /  REC" : ""), back);
        NoutClipBank clips = material.clips;
        NoutParameterClip selected = clips.current();
        LinearLayout slots = controlPanel(LinearLayout.HORIZONTAL);
        for (int i = 0; i < NoutClipBank.SLOTS; i++) {
            int slot = i;
            Button choice = action(slots, "CLIP " + (i + 1) + (clips.slots[i].lanes.isEmpty() ? "" : "  •"), () -> {
                if (slot == clips.selected) return;
                rememberUndo();
                recordingClip = false;
                material.selectClip(slot, SystemClock.uptimeMillis());
                refreshSynthPage();
                scheduleWorkingSession();
                showParameterClip(fromEditor);
                nextFrame();
            });
            PanelStyle.tab(choice, slot == clips.selected, PanelStyle.ACCENT);
        }
        addPanelBelow(panel, slots, -1);
        LinearLayout timing = controlPanel(LinearLayout.HORIZONTAL);
        LinearLayout length = controlPanel(LinearLayout.VERTICAL);
        addUpperSlider(length, "LENGTH", 250, 30_000, selected.length,
                value -> String.format(Locale.ROOT, "%.2f S", value * .001), value -> selected.length = value).enableReset(NoutParameterClip.DEFAULT_LENGTH);
        timing.addView(length, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout slew = controlPanel(LinearLayout.VERTICAL);
        addUpperSlider(slew, "SLEW", 0, NoutParameterClip.MAX_SLEW_MS, selected.slewMs,
                value -> value == 0 ? "OFF" : value + " MS", value -> selected.slewMs = value).enableReset(NoutParameterClip.DEFAULT_SLEW);
        LinearLayout.LayoutParams slewLayout = new LinearLayout.LayoutParams(0, -2, 1);
        slewLayout.leftMargin = dp(14);
        timing.addView(slew, slewLayout);
        addPanelBelow(panel, timing, -1);
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        Button record = action(row, recordingClip ? "STOP REC" : "RECORD", () -> {
            if (recordingClip) {
                finishParameterRecording();
                showParameterClip(fromEditor);
                return;
            }
            rememberUndo();
            recordingClip = true;
            clipWritten.clear();
            clips.playing = true;
            material.restartClip(SystemClock.uptimeMillis());
            refreshSynthPage();
            resumeClipEditor();
        });
        PanelStyle.toggle(record, recordingClip, RECORD);
        action(row, "EDIT CONTROLS", this::resumeClipEditor);
        Button clipPlay = action(row, clips.playing ? "PLAY ON" : "PLAY OFF", () -> {
            rememberUndo();
            recordingClip = false;
            clips.playing = !clips.playing;
            material.restartClip(SystemClock.uptimeMillis());
            scheduleWorkingSession();
            showParameterClip(fromEditor);
            nextFrame();
        });
        PanelStyle.toggle(clipPlay, clips.playing, PanelStyle.ACCENT);
        action(row, "REWIND", () -> {
            material.restartClip(SystemClock.uptimeMillis());
            nextFrame();
        }).setEnabled(clips.playing && !recordingClip && !selected.lanes.isEmpty());
        action(row, "CLEAR", () -> menu().setTitle("Clear clip " + (clips.selected + 1) + "?")
                .setPositiveButton("Clear", (dialog, which) -> {
                    if (upperPanel != panel || engine.synth != material || clips.current() != selected) return;
                    rememberUndo();
                    recordingClip = false;
                    selected.clear();
                    refreshSynthPage();
                    scheduleWorkingSession();
                    showParameterClip(fromEditor);
                    nextFrame();
                }).setNegativeButton("Cancel", null).show()).setEnabled(!selected.lanes.isEmpty());
        addPanelBelow(panel, row, -1);
        corpusNavigation = new NoutEditorNavigation(panel, back, null);
        clipTimeline = new NoutClipTimeline(this, material, laneColors);
        LinearLayout.LayoutParams timelineLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        timelineLayout.topMargin = dp(10);
        panel.addView(clipTimeline, timelineLayout);
        if (clipTimeline.advance(SystemClock.uptimeMillis())) nextFrame();
    }

    private void buildSynthPage(LinearLayout page) {
        LinearLayout tabs = controlPanel(LinearLayout.HORIZONTAL);
        for (PercPage category : PercPage.values()) {
            synthTabs[category.ordinal()] = action(tabs, category.name(), () -> selectNotePage(category));
        }
        synthTempo = action(tabs, "BPM", this::showNoteTempo);
        addPanelBelow(page, tabs, -1);

        LinearLayout pitch = synthPitchControls = controlPanel(LinearLayout.HORIZONTAL);
        synthRoot = action(pitch, "LOAD WAVS", () -> chooseMaterial(false));
        synthOctave = action(pitch, "FOLDER", () -> chooseMaterial(true));
        synthOctave.setContentDescription("Load a folder of WAV files");
        synthRange = action(pitch, "MATERIAL", this::showMaterialSettings);
        synthScale = action(pitch, "CLIPS", this::showParameterClip);
        synthInput = action(pitch, "DRAW", this::toggleSynthKeyboard);
        synthInput.setTooltipText("Switch between drawing paths and playing cells as keys");
        addPanelBelow(page, pitch, -1);

        synthCellControls = controlPanel(LinearLayout.HORIZONTAL);
        synthCellControls.setGravity(Gravity.CENTER_VERTICAL);
        synthSizeLabel = label("", 13, INK);
        synthCellControls.addView(synthSizeLabel, new LinearLayout.LayoutParams(dp(104), -2));
        synthSize = slider(200, progress -> changeSynthCellSize(progress - 100), this::rememberUndo, null);
        synthSize.setContentDescription("Cell size");
        synthCellControls.addView(synthSize, new LinearLayout.LayoutParams(0, dp(42), 2));
        action(synthCellControls, "Reset", () -> {
            rememberUndo();
            engine.synth.resetCell(selectedSynthCell);
            refreshSynthCellControls();
            invalidateSurface();
            nextFrame();
        });
        synthCellControls.setVisibility(View.GONE);
        addPanelBelow(page, synthCellControls, -1);

        LinearLayout actions = synthSoundControls = controlPanel(LinearLayout.HORIZONTAL);
        synthEdit = action(actions, "Edit P1", this::showSynthEditor);
        synthCellEdit = action(actions, "Move cells", this::toggleSynthCellEdit);
        driftToggle = action(actions, "Drift", this::togglePlateDrift);
        action(actions, "Sieve", this::openScreenControls);
        synthBrowse = action(actions, "Browse", this::showSampleBrowser);
        synthBrowse.setContentDescription("Browse sounds");
        addPanelBelow(page, actions, -1);
        buildDriftControls(page);
        buildScreenControls(page);

        synthEffectsControls = controlPanel(LinearLayout.VERTICAL);
        LinearLayout effects = controlPanel(LinearLayout.HORIZONTAL);
        synthDrive = action(effects, "Drive", () -> showSynthEffect(SynthEffect.DRIVE));
        synthEnsemble = action(effects, "Ensemble", () -> showSynthEffect(SynthEffect.ENSEMBLE));
        synthDelay = action(effects, "Delay", () -> showPercussionEffect(RoutPercussionMix.Bus.DELAY));
        synthReverb = action(effects, "Reverb", () -> showPercussionEffect(RoutPercussionMix.Bus.REVERB));
        synthEffectsControls.addView(effects);
        synthOutput = addOutputButton(synthEffectsControls, this::showSynthOutput);
        addPanelBelow(page, synthEffectsControls, -1);
    }

    private PercPage currentNotePage() { return engine.synthMode() ? synthPage : percPage; }

    private void selectNotePage(PercPage next) {
        PercPage current = currentNotePage();
        if (next != current) previousNotePage = current;
        showNotePage(next);
    }

    private void showNotePage(PercPage page) {
        surface.cancelTouches(SystemClock.uptimeMillis());
        editingScreen = movingScreen = false;
        closeUpperPanel();
        boolean melodic = engine.synthMode();
        if (melodic) {
            synthPage = page;
            movingSynthCells = false;
            refreshSynthPage();
        } else {
            percPage = page;
            movingPercussionNodes = false;
            refreshPercussionPanel();
        }
        if (page == PercPage.EQ) showMixerEq(melodic);
        else if (page == PercPage.MIX || page == PercPage.SENDS) {
            if (melodic) showSynthMixer(page == PercPage.SENDS);
            else showPercussionMixer(page == PercPage.SENDS);
        }
    }

    private void toggleSynthKeyboard() {
        long now = SystemClock.uptimeMillis();
        closeUpperPanel();
        finishKeyCapture(now, false);
        surface.cancelTouches(now);
        rememberUndo();
        engine.synth.keyboard = !engine.synth.keyboard;
        engine.synth.nextKeyPath = -1;
        takeoverLane = -1;
        if (engine.synth.keyboard) {
            setCaptureTarget(false);
            setSurfaceMode(0);
        }
        refreshCapture();
        refreshSynthPage();
        updateAfterLoopEdit(now);
    }

    private void toggleSynthCellEdit() {
        if (!engine.synthMode()) return;
        closeUpperPanel();
        surface.cancelTouches(SystemClock.uptimeMillis());
        editingDrift = false;
        movingSynthCells = !movingSynthCells;
        if (movingSynthCells) setSurfaceMode(0);
        if (showHelpers) touchReadout.setText(movingSynthCells
                ? "Drag a cell to move it" : "Tap a path to edit  ·  hold to take over");
        refreshSynthPage();
        invalidateSurface();
    }

    private boolean editingSynthCells() {
        return engine.synthMode() && activeThorPage == THOR_SYNTH && movingSynthCells && fieldMode();
    }

    private void refreshSynthCellControls() {
        RoutSynth synth = engine.synth;
        synth.geometry.update(synth);
        if (!synth.geometry.contains(selectedSynthCell)) selectedSynthCell = synth.geometry.cells[0];
        int weight = synth.cellSize[selectedSynthCell];
        setText(synthSizeLabel, String.format(Locale.US, "%s  SIZE %+d",
                synth.cellLabel(selectedSynthCell), weight));
        synthSize.setProgress(weight + 100);
    }

    private void changeSynthCellSize(int weight) {
        if (!editingSynthCells()) return;
        engine.synth.resizeCell(selectedSynthCell, weight);
        refreshSynthCellControls();
        invalidateSurface();
        nextFrame();
    }

    private void showSynthMixer(boolean sends) {
        RoutSynth synth = engine.synth;
        LinearLayout strips = openMixer(sends ? PercPage.SENDS : PercPage.MIX);
        for (int path = 0; path < GestureEngine.LANES; path++) {
            int lane = path;
            String address = pathAddress(path);
            int[] values = synth.mix[path];
            LinearLayout strip = mixerStrip(strips, path, address, synth.soundName(path), false);
            if (sends) {
                for (RoutSynth.Mix bus : new RoutSynth.Mix[] {RoutSynth.Mix.DELAY, RoutSynth.Mix.REVERB}) {
                    RoutMixerControl knob = mixerControl(bus.name(), address + " " + bus.name(),
                            false, false, 100, values[bus.ordinal()], 0, value -> value + "%", value -> {
                                editClipMix(synth, lane, bus.ordinal(), value);
                            });
                    mixerNavigation.add(lane, bus.name(), knob);
                    strip.addView(knob, new LinearLayout.LayoutParams(-1, 0, 1));
                }
                RoutMixerControl ensemble = mixerControl("ENSEMBLE", address + " ensemble send",
                        false, false, 100, synth.ensembleSends[path], 0, value -> value + "%", value -> {
                            editClipMix(synth, lane, NoutParameterClip.ENSEMBLE, value);
                        });
                mixerNavigation.add(lane, "ENSEMBLE", ensemble);
                strip.addView(ensemble, new LinearLayout.LayoutParams(-1, 0, 1));
            } else {
                addMixerLevelPan(strip, lane, address, values[RoutSynth.Mix.LEVEL.ordinal()],
                        values[RoutSynth.Mix.PAN.ordinal()], value -> {
                            editClipMix(synth, lane, RoutSynth.Mix.LEVEL.ordinal(), value);
                        }, value -> {
                            editClipMix(synth, lane, RoutSynth.Mix.PAN.ordinal(), value);
                        });
                addMixerMuteSolo(strip, address, path, null, synth);
            }
        }
        if (!sends) addBankMixerStrip(strips, synth.bankLevel);
        restoreMixerFocus();
    }

    private void showMixerEq(boolean melodic) {
        RoutSynth synth = engine.synth;
        RoutPercussion kit = engine.percussion;
        LinearLayout strips = openMixer(PercPage.EQ);
        RoutMixerEq.Settings[] equalizers = melodic ? synth.equalizers : kit.equalizers;
        int max = RoutMixerEq.MAX_GAIN;
        for (int i = 0; i < equalizers.length; i++) {
            int channel = i;
            String address = melodic ? pathAddress(channel) : nodeAddress(channel);
            String sound = melodic ? synth.soundName(channel) : RoutPercussion.SOUNDS[kit.patches[channel].sound].label;
            LinearLayout strip = mixerStrip(strips, channel, address, sound, false);
            java.util.function.Consumer<RoutMixerEq.Settings> change = eq -> {
                if (melodic) {
                    synth.setEq(channel, eq);
                    updateSynthOutput(activeBank);
                } else {
                    kit.setEq(channel, eq);
                }
            };
            for (RoutMixerEq.Band band : RoutMixerEq.BANDS) {
                RoutMixerControl knob = mixerControl(band.label, address + " " + band.label + " EQ",
                        false, true, 2 * max, max + equalizers[channel].gain(band), max,
                        value -> (value > max ? "+" : "") + (value - max) + " dB",
                        value -> change.accept(equalizers[channel].edit(band, value - max)));
                mixerNavigation.add(channel, band.name(), knob);
                strip.addView(knob, new LinearLayout.LayoutParams(-1, 0, 1));
                if (band == RoutMixerEq.Band.MID) {
                    int min = RoutMixerEq.MIN_MID_STEP;
                    RoutMixerControl frequency = mixerControl("MID FREQ", address + " mid frequency",
                            false, false, RoutMixerEq.MID_STEPS - 1, equalizers[channel].midStep - min, RoutMixerEq.Settings.FLAT.midStep - min,
                            value -> RoutMixerEq.midFrequency(value + min) + " Hz",
                            value -> change.accept(equalizers[channel].withMidStep(value + min)));
                    mixerNavigation.add(channel, "MID FREQ", frequency);
                    strip.addView(frequency, new LinearLayout.LayoutParams(-1, 0, 1));
                }
            }
        }
        restoreMixerFocus();
    }

    static String panLabel(int value) {
        return value == 100 ? "C" : (value < 100 ? "L " : "R ") + Math.abs(100 - value);
    }

    private void chooseSynthOctave() {
        String[] choices = new String[engine.synth.maxOctave() + 1];
        for (int i = 0; i < choices.length; i++) {
            int low = (i + 1) * 12 + engine.synth.root;
            int high = low + 12 * (engine.synth.octaves - 1);
            choices[i] = RoutSynth.name(low) + "  /  " + RoutSynth.name(high);
        }
        chooseSynthSetting("Pitch range", choices, engine.synth.octave, value -> engine.synth.octave = value);
    }

    private void chooseSynthSetting(String title, String[] choices, int current, SliderChange update) {
        menu().setTitle(title).setSingleChoiceItems(choices, current, (dialog, value) -> {
            if (value == current) return;
            rememberUndo();
            update.update(value);
            syncPercussionAudio();
            refreshSynthPage();
            showMidiConnection();
            flushMidi(SystemClock.uptimeMillis());
            nextFrame();
        }).setNegativeButton("Cancel", null).show();
    }

    private void refreshSynthPage() {
        if (!engine.synthMode()) return;
        if (soundBrowser != null) soundBrowser.refreshMaterial();
        NoutCorpus corpus = engine.synth.corpus;
        setText(synthRange, corpus == null ? "MATERIAL"
                : "CELLS " + (corpus.fixedEdgeRests ? corpus.playableCells() : corpus.cells));
        setText(synthScale, recordingClip ? "CLIP REC" : "CLIPS");
        setText(synthOutput, "OUTPUT " + engine.synth.bankLevel + "%");
        setText(synthInput, engine.synth.keyboard ? "KEYS" : "DRAW");
        synthInput.setContentDescription(sampleMode(engine.synth) + (engine.synth.keyboard
                ? " input: Keys. Switch to Draw" : " input: Draw. Switch to Keys"));
        PanelStyle.toggle(synthInput, engine.synth.keyboard, PanelStyle.ACCENT);
        for (PercPage category : PercPage.values()) {
            PanelStyle.tab(synthTabs[category.ordinal()], category == synthPage, PanelStyle.ACCENT);
        }
        boolean sound = synthPage == PercPage.SOUND;
        if (!sound) editingDrift = editingScreen = movingScreen = false;
        if (!editingScreen && configuringSieve) closeUpperPanel();
        screenControls.setVisibility(editingScreen ? View.VISIBLE : View.GONE);
        if (editingScreen) refreshScreenControls();
        driftControls.setVisibility(editingDrift ? View.VISIBLE : View.GONE);
        if (editingDrift) {
            driftAmount.update(engine.synth.drift.amount);
            driftSettle.update(engine.synth.drift.settle);
            refreshDriftFreeze(engine.synth.drift.frozen);
        }
        setText(driftToggle, editingDrift ? "Back" : "Drift");
        synthPitchControls.setVisibility(sound && !editingScreen && !movingSynthCells && !editingDrift ? View.VISIBLE : View.GONE);
        synthSoundControls.setVisibility(sound && !editingScreen ? View.VISIBLE : View.GONE);
        synthEffectsControls.setVisibility(synthPage == PercPage.FX ? View.VISIBLE : View.GONE);
        setText(synthEdit, "Edit " + RoutPercussion.pathName(Math.max(0, selection)));
        synthRoot.setContentDescription(engine.synth.materialName.isEmpty()
                ? "Load one or more WAVs" : "Load one or more WAVs. Current material " + engine.synth.materialName);
        refreshCellActions(synthCellEdit, synthEdit, synthBrowse, movingSynthCells);
        synthCellControls.setVisibility(sound && movingSynthCells ? View.VISIBLE : View.GONE);
        if (movingSynthCells) refreshSynthCellControls();
        refreshTempoTabs();
    }

    private void syncPercussionAudio() {
        if (started) {
            if (wave != null || chainCursor != null && chainHasInternalSound) {
                percussionAudio.open(getSystemService(AudioManager.class));
                return;
            }
            for (GestureEngine bank : banks) {
                if (internalSound(bank)) {
                    percussionAudio.open(getSystemService(AudioManager.class));
                    return;
                }
            }
        }
        percussionAudio.close();
    }

    private void buildPercussionPage(LinearLayout page) {
        LinearLayout tabs = controlPanel(LinearLayout.HORIZONTAL);
        for (PercPage category : PercPage.values()) {
            percTabs[category.ordinal()] = action(tabs, category.name(), () -> selectNotePage(category));
        }
        percTempo = action(tabs, "BPM", this::showNoteTempo);
        addPanelBelow(page, tabs, -1);

        percNodes = controlPanel(LinearLayout.HORIZONTAL);
        for (int i = 0; i < mixerNodes.length; i++) {
            int pad = i;
            mixerNodes[i] = action(percNodes, RoutPercussion.nodeName(pad), () -> {
                surface.cancelTouches(SystemClock.uptimeMillis());
                selectedPad = pad;
                if (drumEditor != null) showDrumEditor();
                else if (soundBrowser != null) openDrumPresets();
                refreshPercussionPanel();
                invalidateSurface();
            });
        }
        addPanelBelow(page, percNodes, -1);

        percSoundControls = controlPanel(LinearLayout.HORIZONTAL);
        percEdit = action(percSoundControls, "Edit N1", this::showDrumEditor);
        movePercussionNodes = action(percSoundControls, "Move cells", this::togglePercussionNodePlacement);
        percBrowse = action(percSoundControls, "Browse sounds", this::openDrumPresets);
        addPanelBelow(page, percSoundControls, -1);

        percEffectControls = controlPanel(LinearLayout.VERTICAL);
        LinearLayout effects = controlPanel(LinearLayout.HORIZONTAL);
        addPercussionEffectButton(effects, RoutPercussionMix.Bus.DUCK);
        addPercussionEffectButton(effects, RoutPercussionMix.Bus.DRUM);
        addPercussionEffectButton(effects, RoutPercussionMix.Bus.DELAY);
        addPercussionEffectButton(effects, RoutPercussionMix.Bus.REVERB);
        percEffectControls.addView(effects);
        percOutput = addOutputButton(percEffectControls, this::showPercussionOutput);
        addPanelBelow(page, percEffectControls, -1);
    }

    private Button addOutputButton(LinearLayout page, Runnable open) {
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        Button output = action(row, "Output", open);
        if (page == synthEffectsControls) {
            synthRotary = action(row, "Rotary", () -> showPercussionEffect(RoutPercussionMix.Bus.ROTARY));
            synthTape = action(row, "Tape", () -> showPercussionEffect(RoutPercussionMix.Bus.TAPE));
        } else {
            addPercussionEffectButton(row, RoutPercussionMix.Bus.ROTARY);
            addPercussionEffectButton(row, RoutPercussionMix.Bus.TAPE);
        }
        row.addView(new View(this), new LinearLayout.LayoutParams(0, 0, 2));
        addPanelBelow(page, row, -1);
        return output;
    }

    private void addPercussionEffectButton(LinearLayout row, RoutPercussionMix.Bus bus) {
        String title = bus == RoutPercussionMix.Bus.DUCK ? "Duck" : bus.label;
        effectTabs[bus.ordinal()] = action(row, title, () -> showPercussionEffect(bus));
    }

    private Button action(LinearLayout row, String text, Runnable callback) {
        Button button = button(text);
        button.setOnClickListener(view -> callback.run());
        appendButton(row, button);
        return button;
    }

    private void togglePercussionNodePlacement() {
        closeUpperPanel();
        surface.cancelTouches(SystemClock.uptimeMillis());
        movingPercussionNodes = !movingPercussionNodes;
        if (movingPercussionNodes) setSurfaceMode(0);
        if (showHelpers) touchReadout.setText(movingPercussionNodes
                ? "Drag a cell to move it" : "Tap a path to edit  ·  hold to take over");
        refreshPercussionPanel();
        invalidateSurface();
    }

    private int mixerPad() { return Math.max(0, selectedPad); }

    private void showPercussionMixer(boolean sends) {
        RoutPercussion kit = engine.percussion;
        LinearLayout strips = openMixer(sends ? PercPage.SENDS : PercPage.MIX);
        for (int i = 0; i < RoutPercussion.PADS; i++) {
            int node = i;
            String address = nodeAddress(node);
            LinearLayout strip = mixerStrip(strips, i, address, RoutPercussion.SOUNDS[kit.patches[node].sound].label, false);
            if (sends) {
                for (RoutPercussionMix.Bus bus : new RoutPercussionMix.Bus[] {
                        RoutPercussionMix.Bus.DELAY, RoutPercussionMix.Bus.REVERB,
                        RoutPercussionMix.Bus.DRUM, RoutPercussionMix.Bus.DUCK}) {
                    int field = bus.ordinal();
                    RoutMixerControl knob = mixerControl(bus.shortLabel, address + " " + bus.label,
                            false, false, 100, kit.sends[node][field], 0, value -> value + "%", value -> {
                                kit.sends[node][field] = value;
                                kit.updateMix(node);
                            });
                    mixerNavigation.add(node, bus.name(), knob);
                    strip.addView(knob, new LinearLayout.LayoutParams(-1, 0, 1));
                }
            } else {
                addMixerLevelPan(strip, node, address, kit.levels[node], kit.pans[node], value -> {
                    kit.levels[node] = value;
                    kit.updateMix(node);
                }, value -> {
                    kit.pans[node] = value;
                    kit.updateMix(node);
                });
                addMixerMuteSolo(strip, address, node, kit, null);
            }
        }
        if (!sends) addBankMixerStrip(strips, kit.bankLevel);
        restoreMixerFocus();
        refreshPercTabs();
    }

    private void addBankMixerStrip(LinearLayout strips, int level) {
        int index = engine.lanes.length;
        String bank = "BANK " + RoutPercussion.bankName(activeBank);
        LinearLayout strip = mixerStrip(strips, index, bank, "OUTPUT", true);
        ((LinearLayout.LayoutParams) strip.getLayoutParams()).weight = .85f;
        RoutMixerControl fader = mixerControl("LEVEL", bank + " output level", true, false, 100, level, 100,
                value -> value + "%", this::changeBankLevel);
        mixerNavigation.add(index, "LEVEL", fader);
        strip.addView(fader, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void showBankMixer() {
        setBankPickerVisible(false);
        LinearLayout panel = makeUpperPanel("BANK MIX", this::closeBankMixer);
        LinearLayout strips = new LinearLayout(this);
        panel.addView(strips, new LinearLayout.LayoutParams(-1, 0, 1));
        bankMeters = new BankMeter[banks.length];
        mixerNavigation = new RoutMixerNavigation(banks.length);
        mixerPage = null;
        for (int i = 0; i < banks.length; i++) {
            int index = i;
            GestureEngine bank = banks[index];
            String address = "BANK " + RoutPercussion.bankName(index);
            String mode = bank.synthMode() ? sampleMode(bank.synth) : "MIDI CC";
            LinearLayout strip = mixerStrip(strips, index, address, mode, activeBank == index);
            if (!bank.noteMode()) {
                TextView cc = label("CC", 14, MUTED);
                cc.setGravity(Gravity.CENTER);
                strip.addView(cc, new LinearLayout.LayoutParams(-1, 0, 1));
                mixerNavigation.add(index, "CC", cc);
                continue;
            }
            int level = bank.synthMode() ? bank.synth.bankLevel : bank.percussion.bankLevel;
            RoutMixerControl fader = mixerControl("LEVEL", address + " output level", true, false, 100, level, 100,
                    value -> value + "%", value -> changeBankLevel(index, value));
            LinearLayout pair = controlPanel(LinearLayout.HORIZONTAL);
            pair.addView(fader, new LinearLayout.LayoutParams(0, -1, 1));
            BankMeter meter = new BankMeter(index);
            bankMeters[index] = meter;
            pair.addView(meter, new LinearLayout.LayoutParams(dp(17), -1));
            strip.addView(pair, new LinearLayout.LayoutParams(-1, 0, 1));
            mixerNavigation.add(index, "LEVEL", fader);
            Button mute = button("MUTE");
            mute.setContentDescription(address + " internal audio mute");
            mute.setOnClickListener(view -> {
                rememberUndo();
                bank.setBankMuted(!bank.bankMuted);
                PanelStyle.mixerSwitch(mute, "MUTE", bank.bankMuted, RECORD);
                flushMidi(SystemClock.uptimeMillis());
            });
            PanelStyle.mixerSwitch(mute, "MUTE", bank.bankMuted, RECORD);
            strip.addView(mute, new LinearLayout.LayoutParams(-1, dp(41)));
            mixerNavigation.add(index, "MUTE", mute);
        }
        mixerNavigation.restore(null, activeBank);
        percussionAudio.enableBankMeters(true);
        refreshBankMeters();
    }

    private void closeBankMixer() {
        closeUpperPanel();
        setBankPickerVisible(true);
    }

    private void refreshBankMeters() {
        if (bankMeters == null) return;
        for (BankMeter meter : bankMeters) if (meter != null) meter.invalidate();
        handler.postDelayed(meterUpdate, 33);
    }

    private final class BankMeter extends View {
        private final int bank;
        private final Paint paint = new Paint();

        BankMeter(int bank) {
            super(GestureActivity.this);
            this.bank = bank;
            setContentDescription("Bank " + RoutPercussion.bankName(bank) + " stereo peak level");
        }

        @Override protected void onDraw(Canvas canvas) {
            float bottom = getHeight() - dp(23);
            float height = Math.max(0, bottom - dp(12));
            float slot = getWidth() * .5f;
            float width = Math.min(slot, dp(2));
            for (int channel = 0; channel < 2; channel++) {
                float left = slot * (channel + .5f) - width * .5f;
                paint.setColor(PanelStyle.LINE);
                canvas.drawRect(left, bottom - height, left + width, bottom, paint);
                float db = (float) (20 * Math.log10(Math.max(.001f, percussionAudio.peak(bank, channel))));
                float amount = GestureEngine.clamp(1f + db / 60f);
                drawBand(canvas, left, width, bottom, height, amount, 0, .8f, 0xff52bb78);
                drawBand(canvas, left, width, bottom, height, amount, .8f, .95f, 0xffd0b750);
                drawBand(canvas, left, width, bottom, height, amount, .95f, 1, 0xffda6557);
            }
        }

        private void drawBand(Canvas canvas, float left, float width, float bottom, float height,
                              float amount, float from, float to, int color) {
            if (amount <= from) return;
            paint.setColor(color);
            canvas.drawRect(left, bottom - height * Math.min(to, amount), left + width,
                    bottom - height * from, paint);
        }
    }

    private LinearLayout openMixer(PercPage page) {
        LinearLayout panel = makeUpperPanel(page.name() + "  /  BANK " + RoutPercussion.bankName(activeBank),
                () -> selectNotePage(PercPage.SOUND), engine.synthMode() && (page == PercPage.MIX || page == PercPage.SENDS)
                        ? header -> addClipHeader(header, page, -1) : null);
        mixerPage = page;
        mixerNavigation = new RoutMixerNavigation(engine.lanes.length + (page == PercPage.MIX ? 1 : 0));
        LinearLayout strips = new LinearLayout(this);
        panel.addView(strips, new LinearLayout.LayoutParams(-1, 0, 1));
        return strips;
    }

    private void restoreMixerFocus() {
        mixerNavigation.restore(mixerFocus.get(mixerPage), engine.percussionMode() ? mixerPad() : selection);
        mixerNavigation.showModulation(activeBank, engine.synthMode(), modulationMixer);
    }

    boolean mixerPanelOpen() { return mixerNavigation != null && !bankPickerVisible; }
    void moveMixerFocus(int horizontal, int vertical) { mixerNavigation.move(horizontal, vertical); }
    void activateMixerFocus() { mixerNavigation.activate(); }

    private LinearLayout mixerStrip(LinearLayout strips, int index, String address, String sound, boolean emphasized) {
        LinearLayout strip = controlPanel(LinearLayout.VERTICAL);
        strip.setBackground(PanelStyle.mixerStripFace(this, emphasized));
        strip.setPadding(dp(6), dp(8), dp(6), dp(8));
        LinearLayout.LayoutParams column = new LinearLayout.LayoutParams(0, -1, 1);
        if (index > 0) column.leftMargin = dp(5);
        strips.addView(strip, column);
        TextView title = label(address, 15, INK);
        title.setGravity(Gravity.CENTER);
        strip.addView(title, new LinearLayout.LayoutParams(-1, dp(25)));
        TextView description = label(sound.toUpperCase(Locale.ROOT), 11, MUTED);
        description.setGravity(Gravity.CENTER);
        description.setMaxLines(1);
        description.setEllipsize(android.text.TextUtils.TruncateAt.END);
        strip.addView(description, new LinearLayout.LayoutParams(-1, dp(22)));
        addPanelRule(strip);
        return strip;
    }

    private void addMixerLevelPan(LinearLayout strip, int index, String address, int level, int pan,
                                  java.util.function.IntConsumer volume, java.util.function.IntConsumer position) {
        RoutMixerControl panKnob = mixerControl("PAN", address + " pan", false, true, 200, pan + 100, 100,
                GestureActivity::panLabel, value -> position.accept(value - 100));
        RoutMixerControl fader = mixerControl("LEVEL", address + " level", true, false, 100, level, 100,
                value -> value + "%", volume);
        mixerNavigation.add(index, "PAN", panKnob);
        mixerNavigation.add(index, "LEVEL", fader);
        strip.addView(panKnob, new LinearLayout.LayoutParams(-1, dp(91)));
        strip.addView(fader, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private RoutMixerControl mixerControl(String label, String description, boolean fader, boolean bipolar,
                                           int max, int value, int defaultValue, java.util.function.IntFunction<String> format,
                                           java.util.function.IntConsumer change) {
        return new RoutMixerControl(this, label, description, fader, bipolar, max, value, defaultValue,
                format, this::rememberUndo, valueNow -> {
                    change.accept(valueNow);
                    scheduleWorkingSession();
                });
    }

    private void addMixerMuteSolo(LinearLayout strip, String address, int path,
                                  RoutPercussion kit, RoutSynth synth) {
        int bit = 1 << path;
        LinearLayout buttons = controlPanel(LinearLayout.HORIZONTAL);
        for (boolean solo : new boolean[] {false, true}) {
            Button button = button(solo ? "S" : "M");
            button.setContentDescription(address + (solo ? " solo" : " mute"));
            java.util.function.IntSupplier mask = () -> kit != null ? (solo ? kit.soloMask : kit.muteMask)
                    : (solo ? synth.soloMask : synth.muteMask);
            int color = solo ? PanelStyle.ACCENT : RECORD;
            button.setOnClickListener(view -> {
                rememberUndo();
                int next = mask.getAsInt() ^ bit;
                if (kit != null) {
                    if (solo) kit.soloMask = next;
                    else kit.muteMask = next;
                    kit.updateMix();
                } else {
                    if (solo) synth.soloMask = next;
                    else synth.muteMask = next;
                    synth.updateMix();
                    updateSynthOutput(activeBank);
                }
                PanelStyle.mixerSwitch(button, solo ? "S" : "M", (next & bit) != 0, color);
            });
            PanelStyle.mixerSwitch(button, solo ? "S" : "M", (mask.getAsInt() & bit) != 0, color);
            mixerNavigation.add(path, solo ? "SOLO" : "MUTE", button);
            appendButton(buttons, button);
        }
        strip.addView(buttons, new LinearLayout.LayoutParams(-1, -2));
    }

    private void showSynthEffect(SynthEffect effect) {
        if (!engine.synthMode()) return;
        RoutSynth synth = engine.synth;
        LinearLayout panel = makeUpperPanel(effect.name() + "  /  BANK " + RoutPercussion.bankName(activeBank),
                this::closeUpperPanel);
        editingSynthEffect = effect;
        String hint = effect == SynthEffect.ENSEMBLE
                ? "Set each path’s ENSEMBLE send in SENDS."
                : "Shapes the whole bank before feeding the sends.";
        java.util.ArrayList<RoutFxEditor.Control> controls = new java.util.ArrayList<>();
        for (RoutSynthBankFx.Control control : RoutSynthBankFx.Control.values()) {
            if (!control.name().startsWith(effect.name())) continue;
            RoutPercussionMix.Parameter parameter = control == RoutSynthBankFx.Control.DRIVE_CURVE
                    ? new RoutPercussionMix.Parameter(control.label, control.initial, "SOFT CLIP", "FOLD")
                    : new RoutPercussionMix.Parameter(control.label, control.min, control.max, control.initial);
            controls.add(new RoutFxEditor.Control(parameter, () -> synth.effects.value(control),
                    value -> changeSynthEffect(synth, control, value), value -> formatSynthEffect(control, value),
                    () -> true, null));
        }
        addFxEditor(panel, effect.name(), hint, controls);
        refreshPercTabs();
    }

    private String formatSynthEffect(RoutSynthBankFx.Control control, int value) {
        switch (control) {
            case ENSEMBLE_RATE: return String.format(Locale.US, "%.2f Hz", value * .01);
            case DRIVE_GAIN:
            case DRIVE_TRIM: return value + " dB";
            default: return value + "%";
        }
    }

    private void changeSynthEffect(RoutSynth synth, RoutSynthBankFx.Control control, int value) {
        synth.effects = synth.effects.edit(control, value);
        percussionAudio.configureSynthEffects(activeBank, synth.effects);
    }

    private void showPercussionEffect(RoutPercussionMix.Bus bus) {
        boolean melodic = engine.synthMode();
        LinearLayout panel = makeUpperPanel(bus == RoutPercussionMix.Bus.DUCK ? "DUCK" : bus.label,
                this::closeUpperPanel);
        editingBus = bus;
        String hint = bus == RoutPercussionMix.Bus.TAPE ? "Shared stereo tape after Rotary. X brakes or restarts the tape when Inertia and Mix are up."
                : bus == RoutPercussionMix.Bus.ROTARY ? "Shared stereo cabinet before Tape. Raise Mix to hear the horn and drum."
                : bus == RoutPercussionMix.Bus.DUCK
                ? "Raise KEY on the foreground nodes. Their hits duck the other nodes and their sends."
                : melodic ? "Set each path’s send in SENDS."
                : "Raise this effect’s send for a node in PERC → SENDS.";
        java.util.ArrayList<RoutFxEditor.Control> controls = new java.util.ArrayList<>();
        for (int field : effectParameterOrder(bus)) {
            RoutPercussionMix.Parameter parameter = bus.parameters[field];
            int[] order = bus == RoutPercussionMix.Bus.DELAY && parameter.choices != null
                    ? new int[] {5, 0, 1, 2, 3, 4, 6} : null;
            controls.add(new RoutFxEditor.Control(parameter, () -> percEffects.value(bus, field),
                    value -> changePercussionEffect(bus, field, value), value -> formatEffect(bus, parameter, value),
                    () -> bus != RoutPercussionMix.Bus.DRUM || field != 5 || percEffects.value(bus, 4) != 0, order));
        }
        addFxEditor(panel, bus.label, hint, controls);
        refreshPercTabs();
    }

    private void addFxEditor(LinearLayout panel, String title, String description,
                             java.util.List<RoutFxEditor.Control> controls) {
        if (controller != null) controller.clearFocus();
        if (showHelpers) {
            panel.addView(label(description, 12, MUTED), new LinearLayout.LayoutParams(-1, dp(22)));
        }
        fxEditor = new RoutFxEditor(this, panel, title, controls);
        panel.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));
        if (showHelpers) {
            panel.addView(label("D-pad selects  ·  SELECT adjusts  ·  Y resets", 12, MUTED),
                    new LinearLayout.LayoutParams(-1, dp(22)));
        }
        LinearLayout actions = controlPanel(LinearLayout.HORIZONTAL);
        action(actions, "Play / Pause", this::toggleControllerTransport);
        if (editingBus == RoutPercussionMix.Bus.TAPE) {
            tapeBrakeButton = action(actions, "Brake tape", () -> handleTapeBrake(true));
            updateTapeBrake();
        }
        action(actions, "Reset", fxEditor::reset);
        addPanelBelow(panel, actions, -1);
    }

    boolean handleTapeBrake(boolean press) {
        if (tapeBrakeButton == null) return false;
        if (press && tapeBrakeButton.isEnabled()) {
            percussionAudio.tapeBrake = !percussionAudio.tapeBrake;
            updateTapeBrake();
        }
        return true;
    }

    private void updateTapeBrake() {
        if (tapeBrakeButton == null) return;
        boolean available = percEffects.value(RoutPercussionMix.Bus.TAPE, 5) > 0
                && percEffects.value(RoutPercussionMix.Bus.TAPE, 7) > 0;
        if (!available) percussionAudio.tapeBrake = false;
        setText(tapeBrakeButton, percussionAudio.tapeBrake ? "RUN TAPE" : "BRAKE TAPE");
        tapeBrakeButton.setEnabled(available);
    }

    private static String formatEffect(RoutPercussionMix.Bus bus, RoutPercussionMix.Parameter parameter, int value) {
        if (bus == RoutPercussionMix.Bus.TAPE) {
            if (parameter.label.equals("HISS")) return value == -84 ? "OFF" : value + " dBFS";
            if (parameter.label.equals("INERTIA")) return value == 0 ? "OFF" : SlabTape.inertiaMs(value) + " ms";
        }
        if (bus == RoutPercussionMix.Bus.ROTARY) {
            if (parameter.label.equals("RATE")) return String.format(Locale.US, "%.2f Hz", value * .01);
            if (parameter.label.equals("CROSS PAN")) {
                if (value == -100) return "NORMAL";
                if (value == 0) return "MONO";
                if (value == 100) return "SWAP";
            }
            if (parameter.label.equals("BALANCE"))
                return value == 0 ? "EVEN" : Math.abs(value) + "% " + (value < 0 ? "DRUM" : "HORN");
        }
        if (parameter.label.endsWith(" MS")) return value + " ms";
        if (parameter.label.endsWith(" DB")) return value + " dB";
        if (parameter.label.endsWith(" HZ")) return value + " Hz";
        return value + "%";
    }

    private static int[] effectParameterOrder(RoutPercussionMix.Bus bus) {
        switch (bus) {
            case DRUM: return new int[] {4, 1, 5, 2, 6, 7, 3, 0};
            case DUCK: return new int[] {7, 0, 1, 2, 3, 4, 5, 6};
            case ROTARY:
            case TAPE: return new int[] {0, 1, 2, 3, 4, 5, 6, 7};
            case DELAY: return new int[] {1, 2, 3, 4, 0};
            default: return new int[] {4, 1, 5, 2, 3, 0};
        }
    }

    private void changePercussionEffect(RoutPercussionMix.Bus bus, int field, int value) {
        percEffects = percEffects.edit(bus, field, value);
        updatePercussionEffects();
    }

    private void updatePercussionEffects() {
        percussionAudio.configureEffects(percEffects, tempoClock.bpm);
        updateTapeBrake();
    }

    private String outputTitle() { return "OUTPUT  /  BANK " + RoutPercussion.bankName(activeBank); }

    private void showAudioOutput() {
        if (engine.synthMode()) showSynthOutput();
        else if (engine.percussionMode()) showPercussionOutput();
        else {
            LinearLayout panel = makeUpperPanel(outputTitle(), this::closeUpperPanel);
            editingOutput = true;
            addOutputLevels(panel, -1);
        }
    }

    private void showPercussionOutput() {
        RoutPercussion kit = engine.percussion;
        LinearLayout panel = makeUpperPanel(outputTitle(), this::closeUpperPanel);
        editingOutput = true;
        LinearLayout routes = addOutputLevels(panel, kit.bankLevel);
        addOutputModes(routes, kit.output, output -> {
            if (kit.output.midi() && !output.midi()) releaseBankNotes(activeBank);
            if (kit.output.internal() && !output.internal()) kit.kitGeneration.cancel();
            kit.output = output;
        });
    }

    private void showSynthOutput() {
        RoutSynth synth = engine.synth;
        LinearLayout panel = makeUpperPanel(outputTitle(), this::closeUpperPanel);
        editingOutput = true;
        addOutputLevels(panel, synth.bankLevel);

    }

    private void addOutputModes(LinearLayout panel, RoutMidiNotes.Output selected,
                                java.util.function.Consumer<RoutMidiNotes.Output> change) {
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        RoutMidiNotes.Output[] outputs = RoutMidiNotes.Output.values();
        Button[] options = new Button[outputs.length];
        for (RoutMidiNotes.Output output : outputs) {
            Button button = action(row, output.label, () -> {
                if (options[output.ordinal()].isSelected()) return;
                rememberUndo();
                change.accept(output);
                for (RoutMidiNotes.Output choice : outputs) {
                    PanelStyle.tab(options[choice.ordinal()], output == choice, PanelStyle.ACCENT);
                }
                syncPercussionAudio();
                showMidiConnection();
            });
            options[output.ordinal()] = button;
            PanelStyle.tab(button, selected == output, PanelStyle.ACCENT);
        }
        addPanelBelow(panel, row, -1);
    }

    private void changeBankLevel(int level) { changeBankLevel(activeBank, level); }

    private void changeBankLevel(int index, int level) {
        GestureEngine bank = banks[index];
        if (bank.synthMode()) {
            bank.synth.setBankLevel(level);
            if (index == activeBank) setText(synthOutput, "OUTPUT " + level + "%");
        } else if (bank.percussionMode()) {
            bank.percussion.bankLevel = level;
            bank.percussion.updateMix();
            if (index == activeBank) setText(percOutput, "OUTPUT " + level + "%");
        }
        flushMidi(SystemClock.uptimeMillis());
    }

    private LinearLayout addOutputLevels(LinearLayout panel, int bankLevel) {
        LinearLayout tabs = controlPanel(LinearLayout.HORIZONTAL);
        ThorOutputLayout audio = new ThorOutputLayout(this, 790);
        LinearLayout routing = controlPanel(LinearLayout.VERTICAL);
        Button audioTab = action(tabs, "Audio", () -> {});
        PanelStyle.tab(audioTab, true, PanelStyle.ACCENT);
        if (engine.percussionMode()) {
            Button routeTab = action(tabs, "Bank routing", () -> {});
            PanelStyle.tab(routeTab, false, PanelStyle.ACCENT);
            View.OnClickListener select = view -> {
                boolean routes = view == routeTab;
                audio.setVisibility(routes ? View.GONE : View.VISIBLE);
                routing.setVisibility(routes ? View.VISIBLE : View.GONE);
                PanelStyle.tab(audioTab, !routes, PanelStyle.ACCENT);
                PanelStyle.tab(routeTab, routes, PanelStyle.ACCENT);
            };
            audioTab.setOnClickListener(select);
            routeTab.setOnClickListener(select);
        }
        routing.setVisibility(View.GONE);
        // Preserve the standard header inset; the Output grid has its own card margins.
        for (int i = 0; i < panel.getChildCount(); ++i) {
            LinearLayout.LayoutParams child = (LinearLayout.LayoutParams) panel.getChildAt(i).getLayoutParams();
            child.leftMargin = panel.getPaddingLeft();
            child.rightMargin = panel.getPaddingRight();
        }
        panel.setPadding(0, panel.getPaddingTop(), 0, panel.getPaddingBottom());
        ThorOutputLayout body = new ThorOutputLayout(this, 890);
        panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        tabs.setPadding(0, 0, 0, 0);
        body.place(tabs, 30, 2, 1804, 96);
        body.place(audio, 0, 100, 1884, 790);
        body.place(routing, 42, 100, 1800, 790);
        audioStatus = label("", 15, INK);
        audioStatus.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        audio.place(audioStatus, 30, 6, 1804, 66);

        LinearLayout first = controlPanel(LinearLayout.HORIZONTAL);
        LinearLayout second = controlPanel(LinearLayout.HORIZONTAL);
        LinearLayout bank = outputCard(first);
        if (bankLevel >= 0) outputFader(bank, "BANK LEVEL", bankLevel, this::changeBankLevel);
        else bank.setVisibility(View.INVISIBLE);
        outputFader(outputCard(first), "MASTER", masterLevel, value -> {
            masterLevel = value;
            percussionAudio.setMaster(value);
            getPreferences(MODE_PRIVATE).edit().putInt("percMaster", value).apply();
        });
        RoutOutputTrim trim = percussionAudio.outputTrim;
        outputJack = outputChoice(first, "JACK MODE", () -> {
            RoutOutputTrim.Preset[] choices = RoutOutputTrim.Preset.values();
            String[] names = new String[choices.length];
            for (int i = 0; i < names.length; i++) names[i] = choices[i].label + "  " + trimDb(trim.db(choices[i]));
            menu().setTitle("Jack mode").setItems(names, (dialog, i) -> {
                trim.select(choices[i]);
                refreshAudioOutput();
            }).show();
        });
        outputBuffer = outputChoice(second, "BUFFER", () -> {
            RoutOutputBuffer[] choices = RoutOutputBuffer.values();
            String[] names = new String[choices.length];
            for (int i = 0; i < names.length; i++) names[i] = choices[i].name();
            menu().setTitle("Audio buffer").setItems(names, (dialog, i) -> {
                percussionAudio.setBuffer(choices[i]);
                getPreferences(MODE_PRIVATE).edit().putString(OUTPUT_BUFFER, names[i]).apply();
                refreshAudioOutput();
            }).show();
        });
        audioRestart = outputChoice(second, "AUDIO STREAM", () -> {
            if (wave != null) stopRecording();
            percussionAudio.restart();
        });
        audioRestart.setText("Restart audio");
        LinearLayout device = outputCard(second);
        device.addView(label("DEVICE TRIM", 12, MUTED));
        outputTrimValue = label("", 17, INK);
        device.addView(outputTrimValue);
        SliderChange trimChange = progress -> {
            if (!trim.available()) return;
            int db = RoutOutputTrim.MIN_DB + progress;
            trim.setDb(trim.preset(), db);
            getPreferences(MODE_PRIVATE).edit().putInt("outputTrim." + trim.preset().name(), db).apply();
            setText(outputTrimValue, trimDb(db));
        };
        outputTrimSlider = slider(RoutOutputTrim.MAX_DB - RoutOutputTrim.MIN_DB, trimChange, null, null);
        Runnable resetTrim = () -> {
            if (!trim.available()) return;
            int progress = trim.preset().defaultDb - RoutOutputTrim.MIN_DB;
            trimChange.update(progress);
            outputTrimSlider.setProgress(progress);
        };
        BoxTouch.bind(device, resetTrim, outputTrimSlider);
        outputTrimSlider.setContentDescription("Device trim");
        device.addView(outputTrimSlider, new LinearLayout.LayoutParams(-1, 0, 1));
        first.setPadding(0, 0, 0, 0);
        second.setPadding(0, 0, 0, 0);
        audio.place(first, 30, 178, 1804, 156);
        audio.place(second, 30, 380, 1804, 156);
        refreshAudioOutput();
        return routing;
    }

    private LinearLayout outputCard(LinearLayout row) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.TOP);
        card.setBackground(PanelStyle.menuSurface(this, PanelStyle.PANEL, PanelStyle.LINE));
        card.setPadding(dp(8), dp(5), dp(8), dp(5));
        LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(82), 1);
        if (row.getChildCount() > 0) cell.leftMargin = dp(6);
        row.addView(card, cell);
        return card;
    }

    private Button outputChoice(LinearLayout row, String name, Runnable action) {
        LinearLayout card = outputCard(row);
        card.addView(label(name, 12, MUTED));
        Button choice = button("");
        choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        choice.setOnClickListener(view -> action.run());
        card.setOnClickListener(view -> { if (choice.isEnabled()) choice.performClick(); });
        card.setFocusable(false);
        card.addView(choice, new LinearLayout.LayoutParams(-1, 0, 1));
        return choice;
    }

    private void outputFader(LinearLayout card, String name, int initial, SliderChange change) {
        card.addView(label(name, 12, MUTED));
        TextView value = label(initial + "%", 17, INK);
        card.addView(value);
        SliderChange apply = n -> {
            change.update(n);
            setText(value, n + "%");
            scheduleWorkingSession();
        };
        SeekBar level = slider(100, apply, this::rememberUndo, null);
        Runnable reset = () -> {
            if (level.getProgress() == 100) return;
            rememberUndo();
            apply.update(100);
            level.setProgress(100);
        };
        BoxTouch.bind(card, reset, level);
        level.setContentDescription(name);
        level.setProgress(initial);
        card.addView(level, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private static String trimDb(int db) { return (db > 0 ? "+" : "") + db + " dB"; }

    private void refreshAudioOutput() {
        if (audioStatus == null || outputTrimSlider == null) return;
        String pending = percussionAudio.bufferChangePending() ? "  ·  RESTART TO APPLY" : "";
        setText(audioStatus, percussionAudio.status() + pending);
        audioRestart.setEnabled(percussionAudio.canRestart());
        setText(outputBuffer, percussionAudio.buffer().name());
        RoutOutputTrim trim = percussionAudio.outputTrim;
        outputJack.setEnabled(trim.selectable());
        setText(outputJack, trim.available() ? trim.preset().label : "Inactive");
        outputTrimSlider.setEnabled(trim.available());
        outputTrimSlider.setProgress(trim.effectiveDb() - RoutOutputTrim.MIN_DB);
        setText(outputTrimValue, trimDb(trim.effectiveDb()));
    }

    private String nodeAddress(int pad) {
        return RoutPercussion.bankName(activeBank) + ":" + RoutPercussion.nodeName(pad);
    }

    private String pathAddress(int lane) {
        return RoutPercussion.bankName(activeBank) + ":" + RoutPercussion.pathName(lane);
    }

    private LinearLayout makeUpperPanel(String title, Runnable back) {
        return makeUpperPanel(title, back, null);
    }

    private LinearLayout makeUpperPanel(String title, Runnable back,
                                        java.util.function.Consumer<LinearLayout> headerActions) {
        return makeUpperPanel(title, "Back", back, headerActions);
    }

    private LinearLayout makeUpperPanel(String title, String backLabel, Runnable back,
                                        java.util.function.Consumer<LinearLayout> headerActions) {
        closeUpperPanel();
        surface.cancelTouches(SystemClock.uptimeMillis());
        LinearLayout panel = controlPanel(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(8), dp(18), dp(8));
        panel.setBackgroundColor(PanelStyle.BACK);
        panel.setClickable(true);
        addEditorHeader(panel, title, backLabel, back, headerActions);
        upperPanel = panel;
        upperSurfaces.addView(panel, new FrameLayout.LayoutParams(-1, -1));
        refreshModReminder();
        return panel;
    }

    void addEditorHeader(LinearLayout panel, String title, Runnable back) {
        addEditorHeader(panel, title, "Back", back, null);
    }

    private void addEditorHeader(LinearLayout panel, String title, String backLabel, Runnable back,
                                 java.util.function.Consumer<LinearLayout> headerActions) {
        LinearLayout header = PanelStyle.editorHeader(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = label(title, 17, INK);
        titleView.setSingleLine();
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(titleView, new LinearLayout.LayoutParams(0, -2, 4));
        if (headerActions != null) headerActions.accept(header);
        Button close = action(header, backLabel, back);
        PanelStyle.menuButton(close, thorBuild(), false);
        panel.addView(header, new LinearLayout.LayoutParams(-1, -2));
        addPanelRule(panel);
    }

    void closeUpperPanel() {
        if (upperPanel == null) return;
        if (tapeBrakeButton != null) {
            tapeBrakeButton = null;
            percussionAudio.tapeBrake = false;
        }
        if (configuringSieve) {
            configuringSieve = false;
            sievePreview = null;
            sieveCutoff = configSize = holeSize = null;
            java.util.Arrays.fill(sieveShape,null);
            sieveHole = null;
            java.util.Arrays.fill(spacingButtons, null);
            sieveResponse = sieveResponseTab = sieveLayoutTab = null;
            sieveResponseControls = sieveLayoutControls = null;
            sieveScroll = null;
        }
        if (transformEditor != null) {
            transformEditor.cancel();
            transformEditor = null;
            impulsePicker = null;
        }
        if (corpusNavigation != null) corpusNavigation.clear();
        corpusNavigation = null;
        fxEditor = null;
        modPatch = null;
        if (bankMeters != null) {
            bankMeters = null;
            handler.removeCallbacks(meterUpdate);
            percussionAudio.enableBankMeters(false);
        }
        if (mixerNavigation != null) {
            if (mixerPage != null) mixerFocus.put(mixerPage, mixerNavigation.position());
            mixerNavigation.clear();
            mixerNavigation = null;
        }
        if (soundPanelOpen()) stopSoundPreview();
        if (sampleEditor || soundBrowser != null && soundBrowser.corpus()) stopMaterialPreview();
        sampleEditor = corpusBrowserFromEditor = false;
        sampleEditorLane = -1;
        clipTimeline = null;
        sampleFields = new NoutSoundField[0];
        sampleEnvelopePlot = null;
        if (drumEditor != null) {
            if (drumEditor.melodic()) synthEditPage = drumEditor.page();
            else drumEditPage = drumEditor.page();
        }
        soundBrowser = null;
        drumEditor = null;
        upperSurfaces.removeView(upperPanel);
        upperPanel = null;
        editingBus = null;
        editingSynthEffect = null;
        if (editingOutput && controller != null) controller.clearFocus();
        editingTempo = editingOutput = false;
        if (setupOutput != null) setText(setupOutput, "Output");
        outputTrimSlider = null;
        outputTrimValue = null;
        audioStatus = null;
        audioRestart = null;
        outputJack = outputBuffer = null;
        refreshPercTabs();
        if (chainOverlay && controller != null) controller.clearFocus();
        chainOverlay = false;
        chainEditorVisible = false;
        chainBack = null;
        chainLibraryButtons.clear();
        chainStatus = null;
        chainPlay = chainPause = chainStop = chainLoop = chainRewind = chainStopAndExit = null;
        refreshHistoryButtons();
        refreshModReminder();
        invalidateSurface();
    }

    void refreshSoundModulation(RoutDrumEditor editor) {
        editor.showModulation(activeBank, modulationMixer);
    }

    private void showDrumEditor() { showSoundEditor(false); }

    private void showSynthEditor() { showSampleEditor(); }

    private void showSoundEditor(boolean melodic) {
        closeUpperPanel();
        surface.cancelTouches(SystemClock.uptimeMillis());
        controllerSticks(0, 0, 0);
        if (controller != null) controller.clearFocus();
        int slot = melodic ? Math.max(0, selection) : mixerPad();
        String address = melodic ? pathAddress(slot) : nodeAddress(slot);
        drumEditor = new RoutDrumEditor(this, melodic ? null : engine.percussion, melodic ? engine.synth : null,
                slot, address, melodic ? synthEditPage : drumEditPage);
        upperPanel = drumEditor;
        upperSurfaces.addView(drumEditor, new FrameLayout.LayoutParams(-1, -1));
        drumEditor.requestFocus();
    }

    private RoutDrumPatch patchAt(int pad) { return engine.percussion.patches[pad]; }

    void chooseDrumField(String address, RoutDrumPatch.Parameter parameter, int value, SliderChange selected) {
        chooseParameter(address, parameter.label, parameter.choices, value, selected);
    }

    void chooseParameter(String address, String title, String[] choices, int value, SliderChange selected) {
        View editor = upperPanel;
        menu().setTitle(address + "  /  " + title)
                .setSingleChoiceItems(choices, value, (dialog, choice) -> {
                    if (upperPanel == editor) selected.update(choice);
                }).setNegativeButton("Cancel", null).show();
    }

    private void addUpperSlider(LinearLayout panel, String name, int min, int max, int initial,
                                SliderChange change) {
        addUpperSlider(panel, name, min, max, initial, Integer::toString, change);
    }

    private UpperSlider addUpperSlider(LinearLayout panel, String name, int min, int max, int initial,
                                java.util.function.IntFunction<String> format, SliderChange change) {
        return addUpperSlider(panel, name, min, max, initial, format, change, true);
    }

    private UpperSlider addUpperSlider(LinearLayout panel, String name, int min, int max, int initial,
                                java.util.function.IntFunction<String> format, SliderChange change,
                                boolean trackEdit) {
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(PanelStyle.menuSurface(this, PanelStyle.PANEL, PanelStyle.LINE));
        UpperSlider control = new UpperSlider(name, min, max, initial, format, change, trackEdit);
        control.readout.setPaddingRelative(dp(8), 0, dp(8), 0);
        row.addView(control.readout, new LinearLayout.LayoutParams(dp(140), -2));
        row.addView(control.slider, new LinearLayout.LayoutParams(0, dp(44), 1));
        addPanelBelow(panel, row, -1);
        return control;
    }

    private final class UpperSlider {
        final TextView readout;
        final RoutSlider slider;
        final int minimum;
        final String name;
        final java.util.function.IntFunction<String> format;
        private int displayed;
        private final SliderChange apply;
        private final boolean trackEdit;

        UpperSlider(String name, int min, int max, int initial, java.util.function.IntFunction<String> format,
                    SliderChange change, boolean trackEdit) {
            this.name = name;
            this.trackEdit = trackEdit;
            this.format = format;
            minimum = min;
            displayed = initial;
            readout = label(caption(initial), 13, INK);
            apply = progress -> {
                int value = min + progress;
                change.update(value);
                if (trackEdit) scheduleWorkingSession();
                showValue(value);
            };
            slider = slider(max - min, apply, trackEdit ? GestureActivity.this::rememberUndo : null, null);
            slider.setProgress(initial - min);
            slider.setContentDescription(name);
        }

        void enableReset(int defaultValue) {
            Runnable reset = () -> {
                int progress = Math.min(slider.getMax(), Math.max(0, defaultValue - minimum));
                if (slider.getProgress() == progress) return;
                if (trackEdit) rememberUndo();
                apply.update(progress);
                slider.setProgress(progress);
            };
            BoxTouch.bind((View) readout.getParent(), reset, readout, slider);
        }

        void update(int value) {
            if (slider.isTracking()) return;
            int progress = Math.max(0, Math.min(slider.getMax(), value - minimum));
            if (slider.getProgress() != progress) slider.setProgress(progress);
            showValue(value);
        }

        void setMaximum(int maximum, int value) {
            slider.setMax(maximum - minimum);
            update(value);
        }

        private String caption(int value) {
            return name + "  " + format.apply(value).replace(' ', '\u00a0');
        }

        private void showValue(int value) {
            if (displayed == value) return;
            displayed = value;
            setText(readout, caption(value));
        }
    }

    private void openDrumPresets() { openSoundPresets(false, null); }

    private void openSoundPresets(boolean melodic, RoutDrumPresets.Preset saved) {
        closeUpperPanel();
        surface.cancelTouches(SystemClock.uptimeMillis());
        controllerSticks(0, 0, 0);
        if (controller != null) controller.clearFocus();

        int slot = melodic ? Math.max(0, selection) : mixerPad();
        String address = melodic ? pathAddress(slot) : nodeAddress(slot);
        RoutDrumPatch patch = melodic ? engine.synth.patches[slot] : patchAt(slot);
        boolean auto = getPreferences(MODE_PRIVATE).getBoolean(soundBrowserPreference(melodic), false);
        soundBrowser = new RoutSoundBrowser(this, address, slot, patch, auto, melodic);
        upperPanel = soundBrowser;
        upperSurfaces.addView(soundBrowser, new FrameLayout.LayoutParams(-1, -1));
        soundBrowser.requestFocus();
        List<RoutDrumPresets.Preset> presets = melodic ? savedSynthPresets : savedDrumPresets;
        if (presets == null) {
            soundBrowser.setUserPresets(Collections.emptyList(), true);
            loadSoundLibrary(melodic);
        } else {
            soundBrowser.setUserPresets(presets, false);
        }
        if (saved != null) soundBrowser.selectSaved(saved);
        soundBrowser.startPreview();
    }

    private void loadSoundLibrary(boolean melodic) {
        if (melodic ? readingSynthPresets : readingDrumPresets) return;
        if (melodic) readingSynthPresets = true;
        else readingDrumPresets = true;
        SCENE_FILES.execute(() -> {
            List<RoutDrumPresets.Preset> presets = null;
            try {
                presets = readUserSoundPresets(melodic);
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "Could not read user sound presets", error);
            }
            List<RoutDrumPresets.Preset> loaded = presets;
            handler.post(() -> {
                if (melodic) readingSynthPresets = false;
                else readingDrumPresets = false;
                if (isDestroyed() || isFinishing()) return;
                if (melodic) savedSynthPresets = loaded;
                else savedDrumPresets = loaded;
                if (soundBrowser != null && !soundBrowser.corpus() && soundBrowser.melodic() == melodic) {
                    soundBrowser.setUserPresets(loaded == null ? Collections.emptyList() : loaded, false);
                    if (loaded == null) toast("Could not read user sound presets");
                }
            });
        });
    }

    boolean soundPanelOpen() {
        return soundBrowser != null || drumEditor != null || sampleEditor || clipTimeline != null;
    }
    boolean controllerEditorOpen() { return configuringSieve || soundPanelOpen() || (!bankPickerVisible && fxEditor != null); }
    boolean soundBrowserHelpers() { return showHelpers; }

    boolean soundPanelKey(KeyEvent event) {
        if (configuringSieve) return sievePreview.key(event);
        if (!bankPickerVisible && fxEditor != null) return fxEditor.key(event);
        if (soundBrowser != null) return soundBrowser.key(event);
        if (sampleEditor) {
            int code = event.getKeyCode();
            boolean press = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
            if (code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) {
                if (press) showSampleSection(Math.floorMod(sampleSection
                        + (code == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1), 3));
                return true;
            }
            if (sampleSection == 2 && (code == KeyEvent.KEYCODE_BUTTON_L2 || code == KeyEvent.KEYCODE_BUTTON_R2)) {
                if (press) stepSamplePage(code == KeyEvent.KEYCODE_BUTTON_L2 ? -1 : 1);
                return true;
            }
        }
        if (corpusNavigation != null && corpusNavigation.key(event)) return true;
        return drumEditor != null && drumEditor.key(event);
    }

    void moveSoundPanel(int dx, int dy) {
        if (configuringSieve) sievePreview.move(dx, dy);
        else if (soundBrowser != null) soundBrowser.move(dx, dy);
        else if (fxEditor != null) fxEditor.move(dx, dy);
        else if (corpusNavigation != null) corpusNavigation.move(dx, dy);
        else if (drumEditor != null) drumEditor.move(dx, dy);
    }

    private static String soundBrowserPreference(boolean melodic) {
        return melodic ? "synthBrowserAuto" : "drumBrowserAuto";
    }

    void setSoundBrowserAuto(boolean enabled, boolean melodic) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(soundBrowserPreference(melodic), enabled).apply();
        if (!enabled) stopSoundPreview();
    }

    void setCorpusBrowserAuto(boolean enabled) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(CORPUS_BROWSER_AUTO, enabled).apply();
        if (!enabled) stopMaterialPreview();
    }

    void previewDrumPatch(RoutDrumPatch patch) {
        percussionAudio.open(getSystemService(AudioManager.class));
        percussionAudio.preview(patch);
    }

    void previewSynthPatch(RoutDrumPatch patch, int category) {
        percussionAudio.open(getSystemService(AudioManager.class));
        handler.removeCallbacks(releaseSynthAudition);
        percussionAudio.previewSynth(patch, (category == 0 ? 36 : 60) + engine.synth.root);
        handler.postDelayed(releaseSynthAudition, RoutSynthPresets.AUDITION_MS);
    }

    void stopSoundPreview() {
        percussionAudio.preview(null);
        handler.removeCallbacks(releaseSynthAudition);
        releaseSynthAudition.run();
    }

    void loadDrumBrowser(int pad, RoutDrumPatch patch) {
        closeUpperPanel();
        if (patch == patchAt(pad)) return;
        rememberUndo();
        engine.percussion.patches[pad] = patch;
        refreshPercussionPanel();
    }

    void loadSynthBrowser(int path, RoutDrumPresets.Preset preset) {
        closeUpperPanel();
        if (preset == null) return;
        rememberUndo();
        engine.synth.patches[path] = preset.patch;
        engine.synth.soundNames[path] = preset.name;
        refreshSynthPage();
        updateSynthOutput(activeBank);
        nextFrame();
    }

    private AtomicFile userSoundFile(boolean melodic) {
        return new AtomicFile(new File(getFilesDir(), melodic ? "synth-presets.bin" : "drum-presets.bin"));
    }

    private List<RoutDrumPresets.Preset> readUserSoundPresets(boolean melodic) throws IOException {
        AtomicFile file = userSoundFile(melodic);
        try (DataInputStream in = new DataInputStream(file.openRead())) {
            return RoutDrumPresets.read(in, melodic);
        } catch (FileNotFoundException error) {
            if (file.getBaseFile().exists()) throw error;
            return Collections.emptyList();
        }
    }

    void nameSoundPreset(RoutDrumPatch patch, boolean melodic) {
        View sourcePanel = upperPanel;
        String category = melodic ? RoutSynthPresets.CATEGORIES[patch.sound] : RoutPercussion.SOUNDS[patch.sound].label;
        String proposed = category + " " + patch.engine.label;
        nameItem(melodic ? "Save synth preset" : "Save drum preset", proposed,
                "Preset name", RoutDrumPresets.MAX_NAME, null, name -> {
            RoutDrumPresets.Preset preset = new RoutDrumPresets.Preset(name, patch);
            runSceneWork("Could not save sound preset", () -> {
                List<RoutDrumPresets.Preset> presets = new ArrayList<>(readUserSoundPresets(melodic));
                for (RoutDrumPresets.Preset entry : presets) {
                    if (entry.name.equalsIgnoreCase(name)) return null;
                }
                presets.add(preset);
                AtomicFile file = userSoundFile(melodic);
                FileOutputStream stream = file.startWrite();
                try {
                    RoutDrumPresets.write(new DataOutputStream(stream), presets);
                    file.finishWrite(stream);
                } catch (IOException | RuntimeException error) {
                    file.failWrite(stream);
                    throw error;
                }
                return presets;
            }, presets -> {
                if (presets == null) {
                    toast("A user preset already has that name");
                    return;
                }
                if (melodic) savedSynthPresets = presets;
                else savedDrumPresets = presets;
                if (drumEditor != null && upperPanel == sourcePanel) openSoundPresets(melodic, preset);
            });
        });
    }

    private void showNoteGrid(GestureEngine.Lane lane) {
        closeUpperPanel();
        surface.cancelTouches(SystemClock.uptimeMillis());
        menu().setTitle(pathAddress(lane.index) + "  /  GRID")
                .setSingleChoiceItems(RoutPercussion.GRIDS, engine.laneGrid(lane), (dialog, option) -> {
                    if (engine.laneGrid(lane) == option) return;
                    rememberUndo();
                    engine.setLaneGrid(lane, option, SystemClock.uptimeMillis());
                    refreshEditor();
                    nextFrame();
                }).setNegativeButton("Cancel", null).show();
    }

    private void showNoteTempo() {
        LinearLayout panel = makeUpperPanel("TEMPO  /  BANK " + RoutPercussion.bankName(activeBank),
                this::closeUpperPanel);
        editingTempo = true;
        addUpperSlider(panel, "GLOBAL BPM", RoutPercussion.MIN_BPM, RoutPercussion.MAX_BPM, tempoClock.bpm,
                Integer::toString, this::changeGlobalTempo).enableReset(RoutPercussion.DEFAULT_BPM);
        LinearLayout rows = upperList(panel);
        for (GestureEngine.Lane lane : engine.lanes) {
            LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            String address = pathAddress(lane.index);
            row.addView(label(address, 13, INK), new LinearLayout.LayoutParams(dp(72), -2));
            LinearLayout grid = new LinearLayout(this);
            Button[] gridOptions = new Button[RoutPercussion.GRIDS.length];
            for (int i = 0; i < gridOptions.length; i++) {
                int option = i;
                Button button = action(grid, RoutPercussion.GRIDS[i], () -> {
                    if (engine.laneGrid(lane) == option) return;
                    rememberUndo();
                    engine.setLaneGrid(lane, option, SystemClock.uptimeMillis());
                    for (int g = 0; g < gridOptions.length; g++) {
                        PanelStyle.tab(gridOptions[g], g == option, PanelStyle.ACCENT);
                    }
                    refreshEditor();
                    nextFrame();
                });
                button.setContentDescription(address + " grid " + RoutPercussion.GRIDS[i]);
                PanelStyle.tab(button, i == engine.laneGrid(lane), PanelStyle.ACCENT);
                gridOptions[i] = button;
            }
            row.addView(grid, new LinearLayout.LayoutParams(0, -2, 3));
            TextView rate = label(tempoRateLabel(lane), 13, INK);
            LinearLayout.LayoutParams number = new LinearLayout.LayoutParams(dp(100), -2);
            number.leftMargin = dp(20);
            row.addView(rate, number);
            SliderChange setRate = progress -> {
                changeTransport(lane, RoutPercussion.RATES[progress], lane.direction, lane.retrigger);
                setText(rate, tempoRateLabel(lane));
            };
            SeekBar multiplier = slider(RoutPercussion.RATES.length - 1, setRate, this::rememberUndo, null);
            Runnable resetRate = () -> {
                if (!multiplier.isEnabled() || lane.speed == 1f) return;
                rememberUndo();
                int unity = RoutPercussion.rateIndex(1f);
                setRate.update(unity);
                multiplier.setProgress(unity);
            };
            BoxTouch.bind(rate, resetRate, multiplier);
            multiplier.setProgress(RoutPercussion.rateIndex(lane.speed));
            multiplier.setEnabled(lane.duration > 0);
            multiplier.setContentDescription(address + " playback rate");
            row.addView(multiplier, new LinearLayout.LayoutParams(0, dp(42), 1.2f));
            rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        refreshPercTabs();
    }

    private String tempoRateLabel(GestureEngine.Lane lane) {
        int rate = RoutPercussion.rateIndex(lane.speed);
        String displayed = lane.speed == RoutPercussion.RATES[rate]
                ? RoutPercussion.RATE_LABELS[rate] : String.format(Locale.US, "%.2f", lane.speed);
        return "RATE " + displayed + "×";
    }

    private void changeGlobalTempo(int bpm) {
        if (bpm == tempoClock.bpm) return;
        long now = SystemClock.uptimeMillis();
        for (GestureEngine bank : banks) if (bank.noteMode()) bank.capturePlaybackPhases(now);
        tempoClock.setTempo(bpm, now);
        updatePercussionEffects();
        for (GestureEngine bank : banks) if (bank.noteMode()) bank.rebaseNoteClock(now);
        getPreferences(MODE_PRIVATE).edit().putInt("globalBpm", bpm).apply();
        refreshTempoTabs();
        refreshPercussionPanel();
        refreshEditor();
        nextFrame();
    }

    private boolean padControls() {
        return engine.percussionMode() && activeThorPage == THOR_PERC && fieldMode() && movingPercussionNodes;
    }

    private void refreshPercussionPanel() {
        if (percTempo == null) return;
        refreshBankPicker();
        showMidiConnection();
        refreshUsbMidiButton();
        if (!engine.percussionMode()) return;
        RoutPercussion kit = engine.percussion;
        refreshPercTabs();
        setText(percOutput, "OUTPUT " + kit.bankLevel + "%");
        percNodes.setVisibility(percPage == PercPage.SOUND ? View.VISIBLE : View.GONE);
        percSoundControls.setVisibility(percPage == PercPage.SOUND ? View.VISIBLE : View.GONE);
        percEffectControls.setVisibility(percPage == PercPage.FX ? View.VISIBLE : View.GONE);
        setText(percEdit, "Edit " + RoutPercussion.nodeName(mixerPad()));
        refreshCellActions(movePercussionNodes, percEdit, percBrowse, movingPercussionNodes);
        for (int i = 0; i < mixerNodes.length; i++) {
            mixerNodes[i].setContentDescription(nodeAddress(i) + " " + RoutPercussion.SOUNDS[kit.patches[i].sound].label);
            PanelStyle.tab(mixerNodes[i], mixerPad() == i, PanelStyle.ACCENT);
        }
    }

    private void refreshCellActions(Button move, Button edit, Button browse, boolean moving) {
        setText(move, moving ? "Done" : "Move cells");
        PanelStyle.toggle(move, moving, PanelStyle.ACCENT);
        edit.setEnabled(!moving);
        browse.setEnabled(!moving);
    }

    private void refreshPercTabs() {
        if (percTempo == null) return;
        refreshTempoTabs();
        for (PercPage page : PercPage.values()) {
            PanelStyle.tab(percTabs[page.ordinal()], page == percPage, PanelStyle.ACCENT);
        }
        for (RoutPercussionMix.Bus bus : RoutPercussionMix.ALL_EFFECTS) {
            PanelStyle.tab(effectTabs[bus.ordinal()], bus == editingBus, PanelStyle.ACCENT);
        }
        if (synthDelay != null) {
            PanelStyle.tab(synthRotary, editingBus == RoutPercussionMix.Bus.ROTARY, PanelStyle.ACCENT);
            PanelStyle.tab(synthTape, editingBus == RoutPercussionMix.Bus.TAPE, PanelStyle.ACCENT);
            PanelStyle.tab(synthDelay, editingBus == RoutPercussionMix.Bus.DELAY, PanelStyle.ACCENT);
            PanelStyle.tab(synthReverb, editingBus == RoutPercussionMix.Bus.REVERB, PanelStyle.ACCENT);
            PanelStyle.tab(synthEnsemble, editingSynthEffect == SynthEffect.ENSEMBLE, PanelStyle.ACCENT);
            PanelStyle.tab(synthDrive, editingSynthEffect == SynthEffect.DRIVE, PanelStyle.ACCENT);
        }
    }

    private void refreshTempoTabs() {
        if (percTempo == null || synthTempo == null) return;
        String label = "BPM " + tempoClock.bpm;
        setText(percTempo, label);
        setText(synthTempo, label);
        PanelStyle.tab(percTempo, editingTempo, PanelStyle.ACCENT);
        PanelStyle.tab(synthTempo, editingTempo, PanelStyle.ACCENT);
    }

    void rememberUndo() {
        scheduleWorkingSession();
        edits.record(new EditState(snapshotScene(), currentScene));
        refreshHistoryButtons();
    }

    private void refreshHistoryButtons() {
        if (undoButton == null || redoButton == null) return;
        boolean chain = chainOverlay;
        undoButton.setEnabled(chain ? chainEditorVisible && chainEdits.available(false) : edits.available(false));
        redoButton.setEnabled(chain ? chainEditorVisible && chainEdits.available(true) : edits.available(true));
    }

    private void rememberChainEdit() {
        chainEdits.record(new RoutSceneChain(chainSteps, chainLoops));
        refreshHistoryButtons();
    }

    private void stepHistory(boolean forward) {
        if (chainOverlay) {
            if (!chainEditorVisible) return;
            RoutSceneChain chain = chainEdits.move(forward, new RoutSceneChain(chainSteps, chainLoops),
                    (a, b) -> a.loop == b.loop && a.steps.equals(b.steps));
            if (chain != null) {
                chainSteps.clear();
                chainSteps.addAll(chain.steps);
                chainLoops = chain.loop;
                showChainEditor();
            }
            refreshHistoryButtons();
            return;
        }
        long now = SystemClock.uptimeMillis();
        finishKeyCapture(now, false);
        EditState current = new EditState(snapshotScene(), currentScene);
        EditState saved = edits.move(forward, current, EditState::sameEdit);
        if (saved != null) {
            clearChain();
            BankView view = currentBankView();
            RoutModPatchView patch = modPatch;
            RoutMixerNavigation.Position overview = bankMeters != null ? mixerNavigation.position() : null;
            rememberBankFocus();
            cancelBankTouch(now);
            applyHistory(current.scene, saved.scene, now);
            setCurrentScene(saved.entry);
            if (overview != null) {
                showBankMixer();
                mixerNavigation.restore(overview, activeBank);
            } else if (patch != null && activeThorPage == THOR_MIDI_CC) showModMap(patch);
            else reopenBankView(view);
            updateAfterLoopEdit(now);
        }
        refreshHistoryButtons();
    }

    private void applyHistory(GestureScenes.Scene current, GestureScenes.Scene saved, long now) {
        boolean tempoChanged = saved.bpm != tempoClock.bpm;
        if (tempoChanged) {
            for (GestureEngine bank : banks) if (bank.noteMode()) bank.capturePlaybackPhases(now);
            tempoClock.setTempo(saved.bpm, now);
        }
        masterLevel = saved.master;
        percussionAudio.setMaster(masterLevel);
        percEffects = saved.effects;
        zFullScale = saved.zRange;
        getPreferences(MODE_PRIVATE).edit().putInt("globalBpm", saved.bpm)
                .putInt("percMaster", masterLevel).putInt("zFullScalePx", zFullScale).apply();
        for (int i = 0; i < banks.length; i++) {
            GestureScenes.Scene next = saved.bank(i);
            if (!GestureScenes.Scene.sameBankEdit(current.bank(i), next)) {
                applyBankEdit(i, next, now, tempoChanged, false);
            } else if (tempoChanged && banks[i].noteMode()) {
                banks[i].rebaseNoteClock(now);
            }
        }
        updatePercussionEffects();
        syncPercussionAudio();
        showBank(activeBank);
        refreshTempoTabs();
    }

    private void applyBankEdit(int index, GestureScenes.Scene saved, long now, boolean tempoAlreadyChanged,
                               boolean replaceBank) {
        boolean keepPaused = pathTransportPaused && !GestureEngine.anyPathPlaying(banks);
        GestureEngine bank = banks[index];
        RoutPercussion oldKit = bank.percussion;
        RoutSynth oldSynth = bank.synth;
        setModulation(bank, saved == null ? RoutModulation.Config.DEFAULT : saved.modulation);
        RoutPercussion kit = saved == null ? null : saved.percussion;
        RoutSynth synth = saved == null ? null : saved.synth;
        boolean modeChanged = bank.percussionMode() != (kit != null && kit.enabled)
                || bank.synthMode() != (synth != null && synth.enabled);
        boolean percussionRoutingChanged = bank.percussionMode() && (modeChanged
                || oldKit.output != kit.output || !Arrays.equals(oldKit.midiNotes, kit.midiNotes));
        boolean retime = tempoAlreadyChanged || modeChanged
                || bank.percussionMode() && !Arrays.equals(oldKit.grids, kit.grids)
                || bank.synthMode() && !Arrays.equals(oldSynth.grids, synth.grids);
        if (retime && !tempoAlreadyChanged) bank.capturePlaybackPhases(now);
        if (replaceBank) bank.pause(now);
        if (modeChanged || percussionRoutingChanged || replaceBank) {
            if (!bank.noteMode()) sendMidi(bank.silenceMidi(midiBytes));
            releaseBankNotes(index);
            if (oldKit != null) oldKit.kitGeneration.cancel();
        }
        if (kit == null || oldKit == null) bank.percussion = kit == null ? null : kit.copy();
        else if (!oldKit.sameSettings(kit)) oldKit.applySettings(kit);
        if (synth == null || oldSynth == null) bank.synth = synth == null ? null : synth.copy();
        else if (!oldSynth.sameSettings(synth)) oldSynth.applySettings(synth);
        bank.setBankMuted(saved != null && saved.muted);
        if (saved == null) bank.clearRecordedLoops();
        else if (replaceBank) bank.load(saved.takes, saved.groupMotions, saved.groupBlends, now);
        else {
            if (retime) bank.rebaseNoteClock(now);
            bank.applyEdits(saved.takes, saved.groupMotions, saved.groupBlends, now);
        }
        if (keepPaused) bank.pause(now);
    }

    private void replaceHistoryScene(RoutSceneLibrary.Entry old, RoutSceneLibrary.Entry replacement) {
        edits.forEach(edit -> {
            if (edit.entry != null && edit.entry.file.equals(old.file)) edit.entry = replacement;
        });
    }

    private void showClipboard() {
        GestureEngine bank = engine;
        int bankIndex = activeBank;
        GestureEngine.Lane lane = selection >= 0 ? bank.lanes[selection] : bank.freeLane();
        int soundSlot = bank.synthMode() ? Math.max(0, selection) : mixerPad();
        String pathSlot = lane == null ? "" : pathAddress(lane.index);
        String soundSlotName = bank.synthMode() ? pathAddress(soundSlot) : nodeAddress(soundSlot);
        String bankName = RoutPercussion.bankName(bankIndex);
        LinearLayout rows = controlPanel(LinearLayout.VERTICAL);
        RoutDialog dialog = menu().setTitle(clipboard == null ? "Clipboard" : "Clipboard  /  " + clipboard.source)
                .setView(rows).setNegativeButton("Close", null).create();

        RoutClipboard.Path path = clipboard instanceof RoutClipboard.Path ? (RoutClipboard.Path) clipboard : null;
        addClipboardRow(rows, dialog, "Copy path " + pathSlot, lane != null && lane.duration > 0,
                () -> {
                    if (lane.duration > 0) copyToClipboard(new RoutClipboard.Path(pathSlot, bank, lane));
                },
                (lane != null && lane.duration > 0 ? "Paste over " : "Paste path ") + pathSlot,
                path != null && path.canPaste(bank, lane), () -> pastePath(path, bank, lane));
        RoutClipboard.Sound sound = clipboard instanceof RoutClipboard.Sound ? (RoutClipboard.Sound) clipboard : null;
        if (bank.noteMode()) {
            addClipboardRow(rows, dialog, "Copy sound " + soundSlotName, true,
                    () -> {
                        if (engine != bank || !bank.noteMode()) return;
                        if (bank.synthMode()) copySoundToPaths(soundSlot);
                        else copyToClipboard(new RoutClipboard.Sound(soundSlotName, bank, soundSlot));
                    },
                    "Paste sound " + soundSlotName, sound != null && sound.canPaste(bank),
                    () -> pasteSound(sound, bank, soundSlot, sound.sample));
            if (bank.synthMode() && sound != null && sound.melodic) {
                LinearLayout targets = controlPanel(LinearLayout.HORIZONTAL);
                action(targets, "Paste sound to…", () -> {
                    dialog.dismiss();
                    showSoundDestinations(sound);
                });
                addPanelBelow(rows, targets, -1);
            }
        }
        RoutClipboard.Bank bankCopy = clipboard instanceof RoutClipboard.Bank ? (RoutClipboard.Bank) clipboard : null;
        addClipboardRow(rows, dialog, "Copy bank " + bankName, true,
                () -> copyToClipboard(new RoutClipboard.Bank(bankName, snapshotBank(bank))),
                "Paste over bank " + bankName, bankCopy != null, () -> pasteBank(bankCopy, bankIndex));
        dialog.show();
    }

    private void addClipboardRow(LinearLayout rows, RoutDialog dialog, String copyLabel, boolean copyEnabled,
                                 Runnable copy, String pasteLabel, boolean pasteEnabled, Runnable paste) {
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        action(row, copyLabel, () -> { dialog.dismiss(); copy.run(); }).setEnabled(copyEnabled);
        action(row, pasteLabel, () -> { dialog.dismiss(); paste.run(); }).setEnabled(pasteEnabled);
        addPanelBelow(rows, row, -1);
    }

    private void copyToClipboard(RoutClipboard item) {
        clipboard = item;
        if (showHelpers) touchReadout.setText("Copied " + item.source);
    }

    private void pastePath(RoutClipboard.Path clip, GestureEngine bank, GestureEngine.Lane lane) {
        if (engine != bank || !clip.canPaste(bank, lane)) return;
        long now = SystemClock.uptimeMillis();
        rememberUndo();
        clip.paste(bank, lane, now);
        selection = lane.index;
        if (bank.synthMode()) refreshSynthPage();
        updateAfterLoopEdit(now);
    }

    private void copySoundToPaths(int path) {
        if (!engine.synthMode()) return;
        RoutClipboard.Sound sound = new RoutClipboard.Sound(pathAddress(path), engine, path);
        copyToClipboard(sound);
        showSoundDestinations(sound);
    }

    private void showSoundDestinations(RoutClipboard.Sound sound) {
        GestureEngine bank = engine;
        int bankIndex = activeBank;
        LinearLayout body = controlPanel(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        RoutDialog dialog = menu().setTitle(sound.source + "  /  " + sound.sample.engine.label)
                .setView(scroll).setNegativeButton("Done", null).create();
        TextView status = label("Choose a path in bank " + RoutPercussion.bankName(bankIndex), 13, MUTED);
        for (int rowIndex = 0; rowIndex < 2; rowIndex++) {
            boolean vary = rowIndex == 1;
            String title = vary ? "Paste with variation" : "Paste";
            body.addView(label(title.toUpperCase(Locale.ROOT), 13, INK));
            LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
            for (int i = 0; i < GestureEngine.LANES; i++) {
                int path = i;
                String address = pathAddress(path);
                Button button = action(row, RoutPercussion.pathName(path), () -> {
                    if (activeBank != bankIndex || engine != bank || !sound.canPaste(bank)) {
                        dialog.dismiss();
                        return;
                    }
                    NoutSamplePatch patch = vary
                            ? sound.variation(java.util.concurrent.ThreadLocalRandom.current(), soundVariationPercent)
                            : sound.sample;
                    boolean changed = pasteSound(sound, bank, path, patch);
                    status.setText(changed ? (vary ? "Variation" : "Sound") + " pasted to " + address
                            : address + " already has this sound");
                });
                button.setContentDescription(title + " to " + address);
                button.setTextColor(laneColors[path]);
                button.setEnabled(sound.canPaste(bank));
            }
            addPanelBelow(body, row, -1);
        }
        addUpperSlider(body, "VARIATION RANGE", 1, 25, soundVariationPercent, v -> v + "%",
                v -> soundVariationPercent = v, false).enableReset(8);
        body.addView(status);
        dialog.show();
    }

    private boolean pasteSound(RoutClipboard.Sound clip, GestureEngine bank, int slot, NoutSamplePatch patch) {
        if (engine != bank || !clip.canPaste(bank) || !clip.changes(bank, slot, patch)) return false;
        BankView view = currentBankView();
        rememberUndo();
        clip.paste(bank, slot, patch);
        if (bank.synthMode()) refreshSynthPage();
        else refreshPercussionPanel();
        if (view != null && view.overlay != BankOverlay.NONE && (!bank.synthMode() || slot == Math.max(0, selection))) {
            reopenBankView(view);
        }
        updateAfterLoopEdit(SystemClock.uptimeMillis());
        return true;
    }

    private void pasteBank(RoutClipboard.Bank clip, int index) {
        if (index != activeBank) return;
        long now = SystemClock.uptimeMillis();
        BankView view = currentBankView();
        finishKeyCapture(now, false);
        rememberUndo();
        rememberBankFocus();
        cancelBankTouch(now);
        applyBankEdit(index, clip.state, now, false, true);
        showBank(index);
        reopenBankView(view);
        syncPercussionAudio();
        updateAfterLoopEdit(now);
    }

    private BankView currentBankView() {
        if (activeThorPage != THOR_PERC && activeThorPage != THOR_SYNTH) return null;
        PercPage page = activeThorPage == THOR_PERC ? percPage : synthPage;
        BankOverlay overlay = BankOverlay.NONE;
        if (editingTempo) overlay = BankOverlay.TEMPO;
        else if (editingOutput) overlay = BankOverlay.OUTPUT;
        else if (editingBus != null) overlay = BankOverlay.EFFECT;
        else if (editingSynthEffect != null) overlay = BankOverlay.SYNTH_EFFECT;
        else if (drumEditor != null || sampleEditor) overlay = BankOverlay.EDITOR;
        else if (clipTimeline != null) overlay = BankOverlay.CLIP;
        else if (soundBrowser != null) overlay = BankOverlay.BROWSER;
        else if (upperPanel != null && (page == PercPage.MIX || page == PercPage.EQ || page == PercPage.SENDS)) {
            overlay = BankOverlay.MIXER;
        }
        return new BankView(page, overlay, editingBus, editingSynthEffect);
    }

    private void reopenBankView(BankView view) {
        if (view == null || !engine.noteMode()) return;
        boolean melodic = engine.synthMode();
        showThorPage(melodic ? THOR_SYNTH : THOR_PERC);
        if (view.overlay == BankOverlay.MIXER) {
            showNotePage(view.page);
            return;
        }
        if (melodic) {
            synthPage = view.page;
            refreshSynthPage();
        } else {
            percPage = view.page;
            refreshPercussionPanel();
        }
        switch (view.overlay) {
            case TEMPO: showNoteTempo(); break;
            case OUTPUT:
                showAudioOutput();
                break;
            case EFFECT:
                if (!melodic || view.bus.stereoInsert() || view.bus == RoutPercussionMix.Bus.DELAY || view.bus == RoutPercussionMix.Bus.REVERB) {
                    showPercussionEffect(view.bus);
                }
                break;
            case SYNTH_EFFECT:
                if (melodic) showSynthEffect(view.synthEffect);
                break;
            case EDITOR: showSynthEditor(); break;
            case BROWSER: showSampleBrowser(); break;
            case CLIP: if (melodic) showParameterClip(); break;
            default: break;
        }
    }

    private void rememberBankFocus() {
        bankSelections[activeBank] = selection;
        bankPads[activeBank] = selectedPad;
        if (activeThorPage == THOR_LANES) laneEditorSelections[activeBank] = selection;
    }

    private void switchBank(int bank) {
        if (bank == activeBank) return;
        long now = SystemClock.uptimeMillis();
        BankView view = currentBankView();
        if (view == null) view = carriedBankView;
        finishKeyCapture(now, false);
        rememberBankFocus();
        cancelBankTouch(now);
        closePathBuilder();
        showBank(bank);
        reopenBankView(view);
        carriedBankView = engine.noteMode() ? null : view;
        updateAfterLoopEdit(now);
    }

    private void cancelBankTouch(long now) { cancelBankTouch(now, false); }

    private void cancelBankTouch(long now, boolean preserveChainEditor) {
        scrubStick = rightStickX = rightStickY = 0;
        routeLiveOffset(null, now);
        finishControllerScrub(now);
        rings.releaseAll(now);
        surface.cancelTouches(now);
        if (!preserveChainEditor || !chainOverlay) closeUpperPanel();
        selectedPad = -1;
        selectedSynthCell = 0;
        movingPercussionNodes = movingSynthCells = editingScreen = movingScreen = false;
        takeoverLane = -1;
    }

    private void showBank(int bank) {
        if (activeBank != bank) recordingClip = false;
        activeBank = bank;
        engine = banks[bank];
        selectedPad = bankPads[bank];
        int editorSelection = laneEditorSelections[bank];
        selection = activeThorPage == THOR_LANES && editorSelection >= 0 ? editorSelection : bankSelections[bank];
        int[] palette = engine.percussionMode() ? PERC_COLORS : COLORS;
        System.arraycopy(palette, 0, laneColors, 0, laneColors.length);
        if (engine.noteMode()) surface.updateInstrumentAspect();
        rings.showBank(engine);
        space.showBank(engine);
        refreshSynthSpaceMode();
        if (bankButton != null) {
            bankButton.setText("Bank " + RoutPercussion.bankName(bank));
            touchReadout.setText(grouping ? "Tap lane traces to assign" : "Tap a lane to edit");
            refreshInstrumentTab();
            refreshPercussionPanel();
            refreshSynthPage();
            refreshCcPage();
        }
        showMidiConnection();
        refreshCapture();
    }

    private void activateThorPage(int page) {
        if (!thorBuild()) return;
        if (bankPickerVisible) setBankPickerVisible(false);
        showThorPage(page);
    }

    private void showThorPage(int page) {
        int previous = activeThorPage;
        if (previous == THOR_SETUP && page != previous) showSetupDesk(SetupDesk.HOME);
        carriedBankView = null;
        if (controller != null && previous != page && !bankPickerVisible) controller.clearFocus();
        if (page != previous) {
            if (previous == THOR_LANES) laneEditorSelections[activeBank] = selection;
            if (page == THOR_LANES && laneEditorSelections[activeBank] >= 0) {
                selection = laneEditorSelections[activeBank];
            }
            if (page == THOR_SYNTH) synthPage = PercPage.SOUND;
            if (page == THOR_PERC) percPage = PercPage.SOUND;
            if (previous == THOR_CREATE && creatingPath()) closePathBuilder();
            if (padControls() || editingSynthCells()) surface.cancelTouches(SystemClock.uptimeMillis());
            movingPercussionNodes = movingSynthCells = editingScreen = movingScreen = false;
            closeUpperPanel();
        }
        activeThorPage = page;
        if (page == THOR_SCENES) {
            if (bankClipButton != null) bankClipButton.setEnabled(engine.synthMode());
            refreshSceneLibrary(true);
        }
        if (page == THOR_PERC) {
            setSurfaceMode(0);
            refreshPercussionPanel();
        } else if (page == THOR_SYNTH) {
            setSurfaceMode(0);
            refreshSynthPage();
        } else if (page == THOR_MIDI_CC) {
            refreshCcPage();
        }
        refreshThorNavigation();
        refreshMidiIo();
        boolean wasGrouping = grouping;
        if (page == THOR_GROUPS && !wasGrouping) {
            takeoverLane = -1;
            if (creatingPath()) closePathBuilder();
        }
        setGrouping(page == THOR_GROUPS);
        clearAllButton.setVisibility(page == THOR_LANES ? View.VISIBLE : View.INVISIBLE);
        if (wasGrouping != grouping || page == THOR_LANES
                || page == THOR_CREATE || previous == THOR_CREATE) {
            touchReadout.setText(grouping ? "Tap lane traces to assign"
                    : page == THOR_CREATE ? "Select a path to generate"
                    : "Tap a lane to edit");
            refreshLanes();
            refreshEditor();
            invalidateSurface();
        }
        refreshLoopTimeline(selectedLoop());
        nextFrame();
    }

    private void buildSurfaceTabs(LinearLayout row) {
        fieldTab = button("Field");
        ringsTab = button("Rings");
        spaceTab = button("Space");
        fixButtonWidth(fieldTab, "Field", "Rings", "Space");
        fixButtonWidth(ringsTab, "Field", "Rings", "Space");
        fixButtonWidth(spaceTab, "Field", "Rings", "Space");
        fieldTab.setOnClickListener(view -> setSurfaceMode(0));
        ringsTab.setOnClickListener(view -> setSurfaceMode(1));
        spaceTab.setOnClickListener(view -> setSurfaceMode(2));
        appendButton(row, fieldTab);
        appendButton(row, ringsTab);
        appendButton(row, spaceTab);
        refreshSurfaceTabs();
    }

    private void buildSynthSpaceModes(FrameLayout surfaces) {
        synthSpacePitch = getPreferences(MODE_PRIVATE).getBoolean("synthSpacePitch", true);
        synthSpaceModes = controlPanel(LinearLayout.HORIZONTAL);
        pitchSpaceTab = button("TERRAIN");
        pressureSpaceTab = button("PRESSURE");
        pitchSpaceTab.setOnClickListener(view -> setSynthSpacePitch(true));
        pressureSpaceTab.setOnClickListener(view -> setSynthSpacePitch(false));
        synthSpaceModes.addView(pitchSpaceTab, new LinearLayout.LayoutParams(dp(86), -1));
        synthSpaceModes.addView(pressureSpaceTab, new LinearLayout.LayoutParams(dp(100), -1));
        FrameLayout.LayoutParams controls = new FrameLayout.LayoutParams(-2, dp(44), Gravity.TOP | Gravity.END);
        controls.topMargin = dp(8);
        controls.rightMargin = dp(12);
        surfaces.addView(synthSpaceModes, controls);
        refreshSynthSpaceMode();
    }

    private void setSynthSpacePitch(boolean pitch) {
        synthSpacePitch = pitch;
        getPreferences(MODE_PRIVATE).edit().putBoolean("synthSpacePitch", pitch).apply();
        refreshSynthSpaceMode();
    }

    private void refreshSynthSpaceMode() {
        if (synthSpaceModes == null) return;
        synthSpaceModes.setVisibility(spaceMode && engine.synthMode() ? View.VISIBLE : View.GONE);
        PanelStyle.tab(pitchSpaceTab, synthSpacePitch, PanelStyle.ACCENT);
        PanelStyle.tab(pressureSpaceTab, !synthSpacePitch, PanelStyle.ACCENT);
        space.setPitchView(synthSpacePitch);
    }

    private boolean fieldMode() {
        return !ringsMode && !spaceMode;
    }

    private void layoutCaptureActions() {
        if (thorBuild()) {
            captureActions.setVisibility(fieldMode() ? View.VISIBLE : View.INVISIBLE);
            return;
        }
        boolean compact = getResources().getConfiguration().screenWidthDp < 480;
        LinearLayout row = compact ? captureRow : header;
        if (captureActions.getParent() != row) {
            if (captureActions.getParent() != null) {
                ((LinearLayout) captureActions.getParent()).removeView(captureActions);
            }
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-2, -2);
            if (compact) layout.topMargin = dp(CONTROL_PANEL_GAP_DP);
            else layout.leftMargin = dp(8);
            row.addView(captureActions, layout);
        }
        captureRow.setVisibility(compact && fieldMode() ? View.VISIBLE : View.GONE);
        captureActions.setVisibility(fieldMode() ? View.VISIBLE : View.INVISIBLE);
    }

    private void refreshSurfaceTabs() {
        if (thorBuild()) {
            PanelStyle.tab(fieldTab, fieldMode(), PanelStyle.ACCENT);
            PanelStyle.tab(ringsTab, ringsMode, PanelStyle.ACCENT);
            PanelStyle.tab(spaceTab, spaceMode, PanelStyle.ACCENT);
            return;
        }
        fieldTab.setSelected(fieldMode());
        ringsTab.setSelected(ringsMode);
        spaceTab.setSelected(spaceMode);
        setButtonFill(fieldTab, fieldMode() ? TRANSPORT_ACTIVE : SURFACE);
        setButtonFill(ringsTab, ringsMode ? TRANSPORT_ACTIVE : SURFACE);
        setButtonFill(spaceTab, spaceMode ? TRANSPORT_ACTIVE : SURFACE);
    }

    private void setSurfaceMode(int mode) {
        boolean nextRings = mode == 1;
        boolean nextSpace = mode == 2;
        if (ringsMode == nextRings && spaceMode == nextSpace) return;
        long now = SystemClock.uptimeMillis();
        if (ringsMode) rings.releaseAll(now);
        else if (!spaceMode) surface.cancelTouches(now);
        ringsMode = nextRings;
        spaceMode = nextSpace;
        if (!fieldMode() && editingScreen) {
            editingScreen = movingScreen = false;
            refreshSynthPage();
        }
        if (!fieldMode() && movingSynthCells) {
            movingSynthCells = false;
            refreshSynthPage();
        }
        if (!fieldMode() && movingPercussionNodes) {
            movingPercussionNodes = false;
            refreshPercussionPanel();
        }
        if (!fieldMode() && creatingPath()) closePathBuilder();
        if (!fieldMode() && selection >= 0 && engine.lanes[selection].duration == 0
                && (!thorBuild() || activeThorPage != THOR_CREATE)) {
            selection = -1;
        }
        refreshModReminder();
        surface.setVisibility(fieldMode() ? View.VISIBLE : View.GONE);
        rings.setVisibility(ringsMode ? View.VISIBLE : View.GONE);
        space.setVisibility(spaceMode ? View.VISIBLE : View.GONE);
        refreshSynthSpaceMode();
        layoutCaptureActions();
        refreshSurfaceTabs();
        takeoverLane = -1;
        touchReadout.setText(spaceMode ? "Orbit above  ·  select a lane to edit below"
                : ringsMode ? "Scrub above  ·  select a lane to edit below"
                : "Tap a lane to edit");
        updateAfterLoopEdit(now);
    }

    private void ringChanged(int lane, long time) {
        if (lane >= 0) {
            selection = lane;
            rings.select(lane);
            if (thorBuild() && !grouping && activeThorPage != THOR_CREATE) openLaneEditor(lane);
        }
        if (selection >= 0) laneTiles[selection].invalidate();
        refreshEditor();
        flushMidi(time);
        nextFrame();
    }

    private void buildPathToolbar(LinearLayout createPage) {
        LinearLayout paths = controlPanel(LinearLayout.HORIZONTAL);
        pathActions = paths;
        if (thorBuild()) {
            for (PathShape shape : PathShape.values()) {
                action(paths, shape.label, () -> openPathBuilder(shape));
            }
            fillSelectedPath = action(paths, "Fill selected", this::fillSelectedPath);
            pathToolbar = paths;
            addPanelBelow(createPage, paths, -1);
            return;
        }
        action(paths, PathShape.RANDOM.label, () -> openPathBuilder(PathShape.RANDOM));
        action(paths, "Fill lanes", () -> {
            long now = SystemClock.uptimeMillis();
            if (engine.freeLane() != null) rememberUndo();
            int added = engine.fillRandomPaths(nextSeed(), pathWander, now);
            if (added == 0) {
                toast("All six lanes are in use");
                return;
            }
            touchReadout.setText(added + (added == 1 ? " path generated" : " paths generated"));
            closePathBuilder();
            updateAfterLoopEdit(now);
        });
        groupButton = button("Group");
        fixButtonWidth(groupButton, "Group", "Done");
        groupButton.setOnClickListener(view -> {
            setGrouping(!grouping);
            selection = -1;
            takeoverLane = -1;
            closePathBuilder();
            updateAfterLoopEdit(SystemClock.uptimeMillis());
        });
        LinearLayout groupActions = controlPanel(LinearLayout.HORIZONTAL);
        appendButton(groupActions, groupButton);
        clearGroupButton = button("Deselect all");
        clearGroupButton.setOnClickListener(view -> unassignGroup());
        appendButton(groupActions, clearGroupButton);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(groupActions, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout.LayoutParams pathsLayout = new LinearLayout.LayoutParams(-2, -2);
        pathsLayout.leftMargin = dp(6);
        bar.addView(paths, pathsLayout);
        pathToolbar = bar;
        addPanelBelow(createPage, bar, -1);
    }

    private void buildLegacyGroupMotion(LinearLayout lanesPage) {
        LinearLayout motion = controlPanel(LinearLayout.HORIZONTAL);
        groupMotionButton = button("Group motion empty");
        fixAutomationWidth(groupMotionButton, "Group motion");
        groupMotionButton.setOnClickListener(view -> editGroupMotion(false));
        appendButton(motion, groupMotionButton);
        clearGroupMotionButton = button("Clear motion");
        clearGroupMotionButton.setContentDescription("Clear group motion");
        clearGroupMotionButton.setOnClickListener(view -> editGroupMotion(true));
        appendButton(motion, clearGroupMotionButton);
        addPanelBelow(lanesPage, motion, -2);
        groupTransport = motion;
        setGrouping(false);
    }

    private void buildGroupsPage(LinearLayout page) {
        LinearLayout tabs = new LinearLayout(this);
        for (int i = 0; i < groupTabs.length; i++) {
            int group = i;
            Button tab = button(groupName(i));
            tab.setContentDescription("Group " + (i + 1));
            tab.setOnClickListener(view -> {
                if (engine.activeGroup == group || groupTouchInProgress()) return;
                engine.activeGroup = group;
                refreshLanes();
                refreshEditor();
                invalidateSurface();
            });
            groupTabs[i] = tab;
            addLaneCell(tabs, tab, 1);
        }
        groupBlendToggle = button("Blend");
        groupBlendToggle.setOnClickListener(view -> {
            groupBlendVisible = !groupBlendVisible;
            refreshGroupControls();
            refreshAutomation();
        });
        addLaneCell(tabs, groupBlendToggle, 1);
        clearGroupButton = button("Unassign");
        clearGroupButton.setContentDescription("Unassign all lanes in this group");
        clearGroupButton.setOnClickListener(view -> unassignGroup());
        addLaneCell(tabs, clearGroupButton, 1);
        appendLaneRow(page, tabs);

        groupMotionPage = new LinearLayout(this);
        groupMotionPage.setOrientation(LinearLayout.VERTICAL);
        addPanelBelow(page, groupMotionPage, -1);
        buildGroupBlendPage(page);

        groupMotionButton = button("Play");
        groupMotionButton.setOnClickListener(view -> editGroupMotion(false));
        clearGroupMotionButton = button("Clear");
        clearGroupMotionButton.setContentDescription("Clear group motion");
        clearGroupMotionButton.setOnClickListener(view -> editGroupMotion(true));
        groupShapeTimeline = new RoutLoopTimeline(this, "Group Scale/Rotate", "SCALE", "ANGLE");
        appendLaneRow(groupMotionPage, laneRow(groupShapeTimeline, 4, groupMotionButton, clearGroupMotionButton));
        groupXyTimeline = new RoutLoopTimeline(this, "Group XY", "X", "Y");
        appendLaneRow(groupMotionPage, laneRow(groupXyTimeline, 4));

        LinearLayout timing = new LinearLayout(this);
        timing.setGravity(Gravity.CENTER_VERTICAL);
        groupRateLabel = label("", 12, INK);
        timing.addView(groupRateLabel, new LinearLayout.LayoutParams(dp(90), -2));
        groupRateBar = slider(16, progress -> changeGroupRate(
                (float) Math.pow(2, (progress - 8) / 4f)), this::rememberUndo, null);
        groupRateBar.setContentDescription("Group motion rate");
        timing.addView(groupRateBar, new LinearLayout.LayoutParams(0, dp(38), 1));
        groupDirectionButton = button("Forward");
        groupDirectionButton.setContentDescription("Group motion direction");
        groupDirectionButton.setOnClickListener(view -> cycleGroupDirection());
        appendLaneRow(groupMotionPage, laneRow(timing, 3, groupDirectionButton));
    }

    private void buildGroupBlendPage(LinearLayout page) {
        groupBlendPage = new LinearLayout(this);
        groupBlendPage.setOrientation(LinearLayout.VERTICAL);
        addPanelBelow(page, groupBlendPage, -1);
        groupBlendPage.setVisibility(View.GONE);

        LinearLayout endpoints = new LinearLayout(this);
        blendFromButton = button("From");
        blendFromButton.setOnClickListener(view -> chooseBlendLane(true));
        addLaneCell(endpoints, blendFromButton, 3);
        blendToButton = button("To");
        blendToButton.setOnClickListener(view -> chooseBlendLane(false));
        addLaneCell(endpoints, blendToButton, 3);
        appendLaneRow(groupBlendPage, endpoints);

        LinearLayout fader = new LinearLayout(this);
        blendLabel = addPercentLabel(fader);
        blendBar = slider(100, progress -> setGroupBlend(progress / 100f, SystemClock.uptimeMillis()),
                this::rememberUndo, null);
        blendBar.setContentDescription("Path blend amount");
        fader.addView(blendBar, new LinearLayout.LayoutParams(0, dp(36), 1));
        appendLaneRow(groupBlendPage, fader);
        blendOutputLabel = label("", 12, MUTED);
        groupBlendPage.addView(blendOutputLabel, new LinearLayout.LayoutParams(-1, -2));
    }

    private void setGroupBlend(float amount, long now) {
        engine.setGroupBlend(amount, now);
        int percent = Math.round(engine.activeGroupBlend().amount * 100f);
        setText(blendLabel, "MIX " + percent + "%");
        int from = engine.activeGroupBlend().from;
        if (from != GestureEngine.NO_LANE) laneTiles[from].invalidate();
        updateAutomationOutput(now);
    }

    private void chooseBlendLane(boolean from) {
        int group = engine.activeGroup;
        GestureEngine.GroupBlend blend = engine.activeGroupBlend();
        int current = from ? blend.from : blend.to;
        List<Integer> candidates = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < engine.lanes.length; i++) {
            GestureEngine.Lane lane = engine.lanes[i];
            if (lane.group == group && lane.duration > 0) {
                candidates.add(i);
                labels.add(pathAddress(i));
            }
        }
        if (candidates.size() < 2) return;
        menu().setTitle(from ? "From lane" : "To lane")
                .setSingleChoiceItems(labels.toArray(new String[0]), candidates.indexOf(current), (choice, which) -> {
                    if (engine.activeGroup == group) {
                        long now = SystemClock.uptimeMillis();
                        rememberUndo();
                        engine.setBlendLane(from, candidates.get(which), now);
                        updateAfterLoopEdit(now);
                    }
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void refreshGroupBlendControls() {
        GestureEngine.GroupBlend blend = engine.activeGroupBlend();
        boolean ready = blend.to != GestureEngine.NO_LANE;
        setText(blendFromButton, blend.from == GestureEngine.NO_LANE ? "From —" : "From " + RoutPercussion.pathName(blend.from));
        setText(blendToButton, ready ? "To " + RoutPercussion.pathName(blend.to) : "To —");
        blendFromButton.setTextColor(ready ? laneColors[blend.from] : MUTED);
        blendToButton.setTextColor(ready ? laneColors[blend.to] : MUTED);
        blendFromButton.setEnabled(ready);
        blendToButton.setEnabled(ready);
        blendBar.setEnabled(ready);
        int percent = Math.round(blend.amount * 100f);
        blendBar.setProgress(percent);
        setText(blendLabel, "MIX " + percent + "%");
        setText(blendOutputLabel, ready ? "Follows " + pathAddress(blend.from) + " playhead"
                : "Assign two recorded lanes to this group");
    }

    private static String groupName(int group) {
        return "G" + (group + 1);
    }

    private boolean groupTouchInProgress() {
        return surface.dragging && surface.transformingGroup || engine.activeGroupMotion().recording();
    }

    private void setGrouping(boolean active) {
        if (grouping && !active) surface.cancelGroupTouch(SystemClock.uptimeMillis());
        grouping = active;
        if (groupButton != null) {
            setText(groupButton, grouping ? "Done" : "Group");
            pathActions.setVisibility(grouping ? View.GONE : View.VISIBLE);
            clearGroupButton.setVisibility(grouping ? View.VISIBLE : View.GONE);
        }
        refreshGroupControls();
    }

    private void refreshGroupControls() {
        if (thorBuild()) {
            if (!grouping) return;
            for (int i = 0; i < groupTabs.length; i++) {
                PanelStyle.tab(groupTabs[i], engine.activeGroup == i, PanelStyle.ACCENT);
            }
            clearGroupButton.setEnabled(engine.groupSize() > 0);
            setText(groupBlendToggle, groupBlendVisible ? "Motion" : "Blend");
            groupMotionPage.setVisibility(groupBlendVisible ? View.GONE : View.VISIBLE);
            groupBlendPage.setVisibility(groupBlendVisible ? View.VISIBLE : View.GONE);
            if (groupBlendVisible) refreshGroupBlendControls();
        } else {
            groupTransport.setVisibility(grouping && fieldMode() ? View.VISIBLE : View.GONE);
        }
    }

    private void unassignGroup() {
        if (groupTouchInProgress() || engine.groupSize() == 0) return;
        rememberUndo();
        long now = SystemClock.uptimeMillis();
        for (GestureEngine.Lane lane : engine.lanes) {
            if (lane.group == engine.activeGroup) engine.assignGroup(lane, GestureEngine.NO_GROUP, now);
        }
        updateAfterLoopEdit(now);
    }

    private void editGroupMotion(boolean clear) {
        if (groupTouchInProgress()) return;
        long now = SystemClock.uptimeMillis();
        GestureGroupMotion motion = engine.activeGroupMotion();
        if (clear) {
            rememberUndo();
            motion.load(null, now);
        } else motion.toggle(now);
        updateGroupMotionOutput(now);
    }

    private void changeGroupRate(float rate) {
        if (groupTouchInProgress()) return;
        long now = SystemClock.uptimeMillis();
        engine.activeGroupMotion().setSpeed(rate, now);
        updateGroupMotionOutput(now);
    }

    private void cycleGroupDirection() {
        if (groupTouchInProgress()) return;
        long now = SystemClock.uptimeMillis();
        GestureGroupMotion motion = engine.activeGroupMotion();
        rememberUndo();
        motion.setDirection(nextDirection(motion.translation().direction), now);
        updateGroupMotionOutput(now);
    }

    private void updateGroupMotionOutput(long now) {
        engine.updateGroupPlayback(now);
        updateAutomationOutput(now);
    }

    private void buildInspector(LinearLayout root) {
        boolean thor = thorBuild();
        LinearLayout drawer = new LinearLayout(this);
        drawer.setOrientation(LinearLayout.VERTICAL);
        LinearLayout time = new LinearLayout(this);
        time.setGravity(Gravity.CENTER_VERTICAL);
        speedLabel = label("", 12, INK);
        time.addView(speedLabel);
        speedBar = slider(16, progress -> changeSpeed(engine.noteMode()
                ? RoutPercussion.RATES[progress] : (float) Math.pow(2, (progress - 8) / 4f)),
                this::rememberUndo, null);
        time.addView(speedBar, new LinearLayout.LayoutParams(0, thor ? -1 : dp(38), 1));
        directionButton = button("");
        fixButtonWidth(directionButton, "Forward", "Reverse", "Ping-pong");
        directionButton.setOnClickListener(view -> { if (selectedLoop() != null) rememberUndo(); cycleDirection(); });
        if (!thor) appendButton(time, directionButton);
        seamButton = button("");
        fixButtonWidth(seamButton, "Retrigger", "Continuous");
        seamButton.setOnClickListener(view -> {
            if (engine.noteMode() && selection >= 0) showNoteGrid(engine.lanes[selection]);
            else { if (selectedLoop() != null) rememberUndo(); toggleSeam(); }
        });
        if (!thor) appendButton(time, seamButton);

        LinearLayout controlsTiming = new LinearLayout(this);
        controlsTiming.setGravity(Gravity.CENTER_VERTICAL);
        controlsSpeedLabel = label("", 12, INK);
        controlsTiming.addView(controlsSpeedLabel, new LinearLayout.LayoutParams(dp(thor ? 90 : 145), -2));
        controlsSpeedBar = slider(16, progress -> changeAutomationSpeed(false,
                (float) Math.pow(2, (progress - 8) / 4f)), this::rememberUndo, null);
        controlsSpeedBar.setContentDescription("Scale and rotation automation speed");
        controlsTiming.addView(controlsSpeedBar, new LinearLayout.LayoutParams(0, dp(38), 1));
        controlsDirectionButton = button("Forward");
        fixButtonWidth(controlsDirectionButton, "Forward", "Reverse", "Ping-pong");
        controlsDirectionButton.setContentDescription("Scale and rotation automation direction");
        controlsDirectionButton.setOnClickListener(view -> cycleAutomationDirection(false));
        if (!thor) appendButton(controlsTiming, controlsDirectionButton);

        LinearLayout translationTiming = new LinearLayout(this);
        translationTiming.setGravity(Gravity.CENTER_VERTICAL);
        translationSpeedLabel = label("", 12, INK);
        translationTiming.addView(translationSpeedLabel, new LinearLayout.LayoutParams(dp(thor ? 90 : 145), -2));
        translationSpeedBar = slider(16, progress -> changeAutomationSpeed(true,
                (float) Math.pow(2, (progress - 8) / 4f)), this::rememberUndo, null);
        translationSpeedBar.setContentDescription("XY automation speed");
        translationTiming.addView(translationSpeedBar, new LinearLayout.LayoutParams(0, dp(38), 1));
        translationDirectionButton = button("Forward");
        fixButtonWidth(translationDirectionButton, "Forward", "Reverse", "Ping-pong");
        translationDirectionButton.setContentDescription("XY automation direction");
        translationDirectionButton.setOnClickListener(view -> cycleAutomationDirection(true));
        if (!thor) appendButton(translationTiming, translationDirectionButton);
        LinearLayout geometry = new LinearLayout(this);
        geometry.setGravity(Gravity.CENTER_VERTICAL);
        gainLabel = label("", 12, INK);
        geometry.addView(gainLabel);
        gainBar = slider(32, progress -> updateZGain(progress / 8f), this::rememberUndo, null);
        geometry.addView(gainBar, new LinearLayout.LayoutParams(0, thor ? -1 : dp(38), 1));
        normalizeZButton = button("Norm Z", thor);
        normalizeZButton.setOnClickListener(view -> normalizeZ());
        if (!thor) appendButton(geometry, normalizeZButton);
        Button resetPath = button("Reset", thor);
        resetPath.setContentDescription("Reset path, Z normalization, and Z gain");
        resetPath.setOnClickListener(view -> changePlacement(GestureEngine.Placement.IDENTITY, true));
        if (!thor) appendButton(geometry, resetPath);
        if (!thor) {
            takeoverButton = button("Takeover");
            fixButtonWidth(takeoverButton, "Takeover", "Armed");
            takeoverButton.setOnClickListener(view -> {
                if (selection >= 0) armTakeover(selection);
            });
            appendButton(geometry, takeoverButton);
        }

        LinearLayout transform = new LinearLayout(this);
        transform.setGravity(Gravity.CENTER_VERTICAL);
        scaleLabel = label("", 12, INK);
        scaleLabel.setAllCaps(thor);
        transform.addView(scaleLabel, new LinearLayout.LayoutParams(dp(thor ? 90 : 66), -2));
        scaleBar = slider(200, progress -> changeScaleOrAngle(progress, true),
                () -> beginLaneSlider(true), keep -> finishLaneSlider(true, keep));
        scaleBar.setContentDescription("Path scale");
        transform.addView(scaleBar, new LinearLayout.LayoutParams(0, dp(38), 1));
        LinearLayout angleField = thor ? new LinearLayout(this) : transform;
        angleField.setGravity(Gravity.CENTER_VERTICAL);
        angleLabel = label("", 12, INK);
        angleLabel.setAllCaps(thor);
        angleField.addView(angleLabel, new LinearLayout.LayoutParams(dp(thor ? 90 : 70), -2));
        angleBar = slider(360, progress -> changeScaleOrAngle(progress, false),
                () -> beginLaneSlider(false), keep -> finishLaneSlider(false, keep));
        angleBar.setContentDescription("Path rotation angle");
        angleField.addView(angleBar, new LinearLayout.LayoutParams(0, dp(38), 1));
        controlsButton = button(thor ? "Play" : "Controls empty");
        fixAutomationWidth(controlsButton, "Controls");
        controlsButton.setOnClickListener(view -> editControls(false));
        clearControlsButton = button(thor ? "Clear" : "Clear controls");
        clearControlsButton.setContentDescription("Clear scale and rotation automation");
        clearControlsButton.setOnClickListener(view -> editControls(true));
        translationButton = button(thor ? "Play" : "XY empty");
        fixAutomationWidth(translationButton, "XY");
        translationButton.setOnClickListener(view -> editTranslation(false));
        clearTranslationButton = button(thor ? "Clear" : "Clear XY");
        clearTranslationButton.setContentDescription("Clear XY automation");
        clearTranslationButton.setOnClickListener(view -> editTranslation(true));
        clearPathButton = button("Delete lane");
        if (thor) clearPathButton.setTextColor(RECORD);
        clearPathButton.setContentDescription("Delete the selected lane and all of its automation");
        clearPathButton.setOnClickListener(view -> {
            if (selection >= 0) editLane(selection, true);
        });
        LinearLayout.LayoutParams layout;
        if (thor) {
            LinearLayout pathPage = loopPage(EDIT_PATH, "Path", "POSITION", "", clearPathButton);
            appendLaneRow(pathPage, laneRow(time, 4, directionButton, seamButton));
            appendLaneRow(pathPage, laneRow(geometry, 4, normalizeZButton, resetPath));
            // Share any height shortfall across the rows and leave clearance above the footer.
            pathPage.setPadding(0, 0, 0, dp(THOR_LANE_GAP_DP));
            for (int i = 0; i < pathPage.getChildCount(); i++) {
                LinearLayout.LayoutParams row = (LinearLayout.LayoutParams) pathPage.getChildAt(i).getLayoutParams();
                if (i > 0) row.height = dp(38);
                row.weight = 1;
            }
            LinearLayout rotationPage = loopPage(EDIT_ROTATE, "Scale and rotation", "SCALE", "ANGLE",
                    controlsButton, clearControlsButton);
            appendLaneRow(rotationPage, laneRow(controlsTiming, 3, controlsDirectionButton));
            LinearLayout transforms = new LinearLayout(this);
            addLaneCell(transforms, transform, 3);
            addLaneCell(transforms, angleField, 3);
            appendLaneRow(rotationPage, transforms);
            LinearLayout xyPage = loopPage(EDIT_XY, "XY", "X", "Y", translationButton, clearTranslationButton);
            appendLaneRow(xyPage, laneRow(translationTiming, 3, translationDirectionButton));
            buildThorEditPages(drawer, pathPage, rotationPage, xyPage);
            layout = new LinearLayout.LayoutParams(-1, 0, 1);
        } else {
            LinearLayout timing = controlPanel(LinearLayout.VERTICAL);
            timing.addView(time);
            LinearLayout.LayoutParams controlsTimingLayout = new LinearLayout.LayoutParams(-1, -2);
            controlsTimingLayout.topMargin = dp(4);
            timing.addView(controlsTiming, controlsTimingLayout);
            LinearLayout.LayoutParams translationTimingLayout = new LinearLayout.LayoutParams(-1, -2);
            translationTimingLayout.topMargin = dp(2);
            timing.addView(translationTiming, translationTimingLayout);
            drawer.addView(timing);
            LinearLayout placement = controlPanel(LinearLayout.VERTICAL);
            placement.addView(geometry);
            placement.addView(transform);
            addPanelBelow(drawer, placement, -1);
            LinearLayout automation = controlPanel(LinearLayout.VERTICAL);
            LinearLayout controls = new LinearLayout(this);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            appendButton(controls, controlsButton);
            appendButton(controls, clearControlsButton);
            automation.addView(controls);
            LinearLayout translation = new LinearLayout(this);
            appendButton(translation, translationButton);
            appendButton(translation, clearTranslationButton);
            appendButton(translation, clearPathButton);
            LinearLayout.LayoutParams translationLayout = new LinearLayout.LayoutParams(-1, -2);
            translationLayout.topMargin = dp(4);
            automation.addView(translation, translationLayout);
            addPanelBelow(drawer, automation, -1);
            layout = new LinearLayout.LayoutParams(-1, -2);
            layout.topMargin = dp(6);
        }
        root.addView(drawer, layout);
        inspector = drawer;
    }

    private LinearLayout loopPage(int index, String name, String firstLabel, String secondLabel,
                                  Button... buttons) {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        RoutLoopTimeline timeline = new RoutLoopTimeline(this, name, firstLabel, secondLabel);
        loopTimelines[index] = timeline;
        appendLaneRow(page, laneRow(timeline, GestureEngine.LANES - buttons.length, buttons));
        return page;
    }

    private LinearLayout laneRow(View field, int columns, Button... buttons) {
        LinearLayout row = new LinearLayout(this);
        row.setBaselineAligned(false);
        addLaneCell(row, field, columns);
        for (Button button : buttons) addLaneCell(row, button, 1);
        int unused = GestureEngine.LANES - columns - buttons.length;
        if (unused > 0) addLaneCell(row, new android.widget.Space(this), unused);
        return row;
    }

    private void addLaneCell(LinearLayout row, View view, int columns) {
        int gap = dp(THOR_LANE_GAP_DP);
        if (view instanceof Button) {
            Button button = (Button)view;
            button.setHorizontallyScrolling(false);
            button.setGravity(Gravity.CENTER);
            button.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        }
        // A spanning cell includes the gaps that would separate its individual columns.
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams((columns - 1) * gap, -1, columns);
        if (row.getChildCount() > 0) params.leftMargin = gap;
        row.addView(view, params);
    }

    private void appendLaneRow(LinearLayout page, LinearLayout row) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(THOR_BUTTON_HEIGHT_DP));
        if (page.getChildCount() > 0) params.topMargin = dp(THOR_LANE_GAP_DP);
        page.addView(row, params);
    }

    private void buildThorEditPages(LinearLayout drawer, View path, View rotation, View xy) {
        LinearLayout tabs = new LinearLayout(this);
        String[] labels = {"Path", "Scale / Rotate", "XY"};
        for (int i = 0; i < labels.length; i++) {
            int page = i;
            Button tab = button(labels[i]);
            tab.setOnClickListener(view -> activateThorEditPage(page));
            appendButton(tabs, tab);
            thorEditButtons[i] = tab;
        }
        drawer.addView(tabs, new LinearLayout.LayoutParams(-1, -2));

        FrameLayout content = new FrameLayout(this);
        thorEditPages[EDIT_PATH] = path;
        thorEditPages[EDIT_ROTATE] = rotation;
        thorEditPages[EDIT_XY] = xy;
        for (View page : thorEditPages) {
            content.addView(page, new FrameLayout.LayoutParams(-1, -2));
        }
        thorEditEmpty = label("Select a lane on the Lanes page", 14, MUTED);
        thorEditEmpty.setGravity(Gravity.CENTER);
        content.addView(thorEditEmpty, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams contentLayout = new LinearLayout.LayoutParams(-1, 0, 1);
        contentLayout.topMargin = dp(3);
        drawer.addView(content, contentLayout);
        activeThorEditPage = EDIT_PATH;
    }

    private void activateThorEditPage(int page) {
        if (!thorBuild()) return;
        activeThorEditPage = page;
        refreshThorEditPage();
    }

    private void refreshThorEditPage() {
        if (!thorBuild() || thorEditEmpty == null) return;
        boolean laneReady = selectedLoop() != null && !creatingPath() && !grouping;
        for (int i = 0; i < thorEditPages.length; i++) {
            boolean selected = i == activeThorEditPage;
            thorEditPages[i].setVisibility(selected && laneReady ? View.VISIBLE : View.GONE);
            thorEditButtons[i].setEnabled(laneReady);
            thorEditButtons[i].setAlpha(laneReady ? 1f : .45f);
            PanelStyle.tab(thorEditButtons[i], selected, PanelStyle.ACCENT);
        }
        boolean emptyNoteLane = engine.noteMode() && selection >= 0 && !laneReady;
        thorEditEmpty.setText(selection >= 0 && engine.lanes[selection].duration == 0
                ? pathAddress(selection) + (emptyNoteLane
                    ? "  ·  GRID " + RoutPercussion.GRIDS[engine.laneGrid(engine.lanes[selection])]
                    : " targeted for the next Path capture")
                : "Select a path on the Lanes page");
        thorEditEmpty.setOnClickListener(emptyNoteLane
                ? view -> showNoteGrid(engine.lanes[selection]) : null);
        thorEditEmpty.setClickable(emptyNoteLane);
        thorEditEmpty.setVisibility(laneReady ? View.GONE : View.VISIBLE);
        refreshLoopTimeline(selectedLoop());
    }

    private TextView addPercentLabel(LinearLayout row) {
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView view = label("", 12, INK);
        row.addView(view, new LinearLayout.LayoutParams(dp(78), -2));
        return view;
    }


    private void editTranslation(boolean clear) {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        long now = SystemClock.uptimeMillis();
        if (clear) { rememberUndo(); lane.translation.clear(); }
        else lane.translation.toggle(now);
        engine.updateLaneTransform(lane, now);
        updateAutomationOutput(now);
    }

    private int nextSeed() {
        return 1 + seeds.nextInt(999999);
    }

    private void buildPathBuilder(LinearLayout root) {
        LinearLayout panel = controlPanel(LinearLayout.VERTICAL);
        boolean compact = thorBuild();
        LinearLayout fields = compact ? new LinearLayout(this) : panel;
        if (compact) panel.addView(fields, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout actions = controlPanel(LinearLayout.HORIZONTAL);
        LinearLayout settings = pathField(fields, compact);
        TextView depth = pathFieldLabel(settings, compact, 92);
        setText(depth, "NEXT Z " + pathZ + "%");
        SeekBar z = slider(100, progress -> {
            pathZ = progress;
            setText(depth, "NEXT Z " + progress + "%");
        });
        z.setContentDescription("Z of the next point");
        z.setProgress(pathZ);
        settings.addView(z, pathRailLayout(compact));

        LinearLayout duration = pathField(fields, compact);
        TextView durationValue = pathFieldLabel(duration, compact, 128);
        SliderChange updateDuration = progress -> {
            pathDuration = (progress + 1) * PATH_DURATION_STEP_MS;
            setText(durationValue, String.format(Locale.US, "DURATION %.1f s", pathDuration / 1000f));
        };
        int durationMax = GestureEngine.MAX_CAPTURE_MS / PATH_DURATION_STEP_MS - 1;
        SeekBar length = slider(durationMax, updateDuration);
        length.setContentDescription("Generated path duration");
        int durationProgress = pathDuration / PATH_DURATION_STEP_MS - 1;
        length.setProgress(durationProgress);
        updateDuration.update(durationProgress);
        duration.addView(length, pathRailLayout(compact));

        LinearLayout random = pathField(fields, compact);
        randomPathSettings = random;
        TextView wanderLabel = pathFieldLabel(random, compact, 78);
        int wanderPercent = Math.round(100 * pathWander);
        setText(wanderLabel, "WANDER " + wanderPercent + "%");
        SeekBar wander = slider(100, progress -> {
            pathWander = progress / 100f;
            setText(wanderLabel, "WANDER " + progress + "%");
        });
        wander.setContentDescription("Random path wander");
        wander.setProgress(wanderPercent);
        random.addView(wander, pathRailLayout(compact));
        pathSeedButton = action(compact ? actions : random, "Seed 1", () -> {
            pathSeed = nextSeed();
            setText(pathSeedButton, "Seed " + pathSeed);
        });
        fixButtonWidth(pathSeedButton, "Seed 000000");
        pathSeedButton.setContentDescription("New random path seed");
        undoPathPoint = action(actions, "Undo point", () -> {
            if (pathPoints.isEmpty()) return;
            pathPoints.remove(pathPoints.size() - 1);
            refreshPathBuilder();
            invalidateSurface();
        });
        makePathButton = action(actions, "Make loop", this::makePath);
        action(actions, "Cancel", this::closePathBuilder);
        panel.addView(actions);
        addPanelBelow(root, panel, -1);
        pathBuilder = panel;
        panel.setVisibility(View.GONE);
    }

    private LinearLayout pathField(LinearLayout parent, boolean compact) {
        LinearLayout field = controlPanel(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (compact) {
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, -2, 1);
            if (parent.getChildCount() > 0) layout.leftMargin = dp(THOR_LANE_GAP_DP);
            parent.addView(field, layout);
        } else {
            field.setGravity(Gravity.CENTER_VERTICAL);
            parent.addView(field);
        }
        return field;
    }

    private TextView pathFieldLabel(LinearLayout field, boolean compact, int width) {
        TextView name = label("", 12, INK);
        if (compact) {
            name.setSingleLine();
            name.setPadding(dp(6), 0, dp(4), 0);
        }
        field.addView(name, new LinearLayout.LayoutParams(compact ? -1 : dp(width), -2));
        return name;
    }

    private LinearLayout.LayoutParams pathRailLayout(boolean compact) {
        return compact ? new LinearLayout.LayoutParams(-1, dp(36))
                : new LinearLayout.LayoutParams(0, dp(36), 1);
    }

    private boolean creatingPath() { return pathShape != null; }

    private GestureEngine.Lane createTarget() {
        if (thorBuild() && selection >= 0) return engine.lanes[selection];
        return engine.freeLane();
    }

    private void openPathBuilder(PathShape shape) {
        if (creatingPath()) return;
        GestureEngine.Lane target = createTarget();
        if (!engine.canGeneratePath(target)) {
            toast("Select an available path");
            return;
        }
        if (thorBuild()) activateThorPage(THOR_CREATE);
        setSurfaceMode(0);
        surface.cancelTouches(SystemClock.uptimeMillis());
        selection = target.index;
        pathShape = shape;
        pathPoints.clear();
        pathSeed = nextSeed();
        setText(pathSeedButton, "Seed " + pathSeed);
        int randomVisibility = shape == PathShape.RANDOM ? View.VISIBLE : View.GONE;
        randomPathSettings.setVisibility(randomVisibility);
        pathSeedButton.setVisibility(randomVisibility);
        takeoverLane = -1;
        setGrouping(false);
        if (showHelpers) touchReadout.setText(shape.hint);
        refreshLanes();
        refreshEditor();
        invalidateSurface();
    }

    private void closePathBuilder() {
        pathShape = null;
        pathPoints.clear();
        refreshEditor();
        invalidateSurface();
    }

    private void refreshPathBuilder() {
        if (fillSelectedPath != null) {
            GestureEngine.Lane lane = createTarget();
            String target = lane == null ? "selected" : RoutPercussion.pathName(lane.index);
            boolean replace = lane != null && lane.duration > 0;
            setText(fillSelectedPath, (replace ? "Replace " : "Fill ") + target);
            fillSelectedPath.setEnabled(engine.canGeneratePath(lane));
        }
        if (!creatingPath()) return;
        GestureEngine.Lane lane = createTarget();
        String target = !thorBuild() || lane == null ? "loop" : RoutPercussion.pathName(lane.index);
        boolean replace = lane != null && lane.duration > 0;
        setText(makePathButton, (replace ? "Replace " : "Make ") + target);
        makePathButton.setEnabled(pathPoints.size() >= pathShape.min && engine.canGeneratePath(lane));
        undoPathPoint.setEnabled(!pathPoints.isEmpty());
    }

    private void fillSelectedPath() {
        GestureEngine.Lane target = createTarget();
        if (!engine.canGeneratePath(target)) return;
        int seed = nextSeed();
        int duration = GestureGenerator.duration(seed);
        List<GestureEngine.Sample> points = GestureGenerator.anchors(seed, target.index);
        commitGeneratedPath(target, GestureGenerator.path(points, pathWander, seed, duration), duration);
    }

    private void makePath() {
        GestureEngine.Lane target = createTarget();
        if (!creatingPath() || pathPoints.size() < pathShape.min || !engine.canGeneratePath(target)) return;
        float aspect = surface.getWidth() / (float) Math.max(1, surface.getHeight());
        List<GestureEngine.Sample> samples = pathShape == PathShape.RANDOM
                ? GestureGenerator.path(pathPoints, pathWander, pathSeed, pathDuration)
                : GestureGenerator.polygon(pathPoints, pathDuration, aspect);
        commitGeneratedPath(target, samples, pathDuration);
    }

    private void commitGeneratedPath(GestureEngine.Lane lane, List<GestureEngine.Sample> samples, int duration) {
        long now = SystemClock.uptimeMillis();
        rememberUndo();
        if (engine.putGeneratedPath(lane, samples, duration, now, thorBuild()) == null) return;
        selection = lane.index;
        closePathBuilder();
        if (showHelpers) touchReadout.setText(pathAddress(lane.index) + " generated");
        updateAfterLoopEdit(now);
    }

    interface SliderChange { void update(int progress); }
    private interface SliderTouch { void update(boolean keep); }

    private SeekBar slider(int max, SliderChange change) {
        return slider(max, change, null, null);
    }

    private RoutSlider slider(int max, SliderChange change, Runnable start, SliderTouch end) {
        RoutSlider bar = new RoutSlider(this);
        bar.setMax(max);
        boolean[] canceled = { false };
        if (end != null) {
            bar.setOnTouchListener((view, event) -> {
                canceled[0] = event.getActionMasked() == MotionEvent.ACTION_CANCEL;
                return false;
            });
        }
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar slider, int progress, boolean user) {
                if (!user) return;
                if (!bar.isTracking() && end == null && start != null) start.run();
                change.update(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar slider) {
                bar.setTracking(true);
                if (start != null) start.run();
            }
            @Override public void onStopTrackingTouch(SeekBar slider) {
                bar.setTracking(false);
                if (end != null) end.update(!canceled[0]);
            }
        });
        return bar;
    }

    private GestureEngine.Lane selectedLoop() {
        return selection >= 0 && engine.lanes[selection].duration > 0 ? engine.lanes[selection] : null;
    }

    private void selectLane(int index) {
        finishControllerScrub(SystemClock.uptimeMillis());
        GestureEngine.Lane lane = engine.lanes[index];
        if (grouping && (thorBuild() || fieldMode())) {
            if (lane.duration == 0 || groupTouchInProgress()) return;
            int group = lane.group == engine.activeGroup ? GestureEngine.NO_GROUP : engine.activeGroup;
            long now = SystemClock.uptimeMillis();
            rememberUndo();
            engine.assignGroup(lane, group, now);
            updateAfterLoopEdit(now);
            return;
        }
        if (thorBuild() && activeThorPage == THOR_CREATE) {
            selection = index;
            takeoverLane = -1;
            refreshLanes();
            refreshEditor();
            invalidateSurface();
            return;
        }
        if (engine.synthMode() && activeThorPage == THOR_SYNTH && synthPage == PercPage.SOUND) {
            engine.synth.nextKeyPath = -1;
            if (selection == index) return;
            selection = index;
            takeoverLane = -1;
            if (sampleEditor) showSynthEditor();
            else if (soundBrowser != null && soundBrowser.corpus()) showSampleBrowser(corpusBrowserFromEditor);
            refreshSynthPage();
            refreshLanes();
            refreshEditor();
            invalidateSurface();
            return;
        }
        if (lane.duration == 0 && !fieldMode()) return;
        boolean openEditor = thorBuild() && activeThorPage != THOR_LANES;
        selection = selection == index && !openEditor ? -1 : index;
        if (openEditor) openLaneEditor(index);
        takeoverLane = -1;
        if (selection == index && lane.duration == 0) {
            touchReadout.setText(pathAddress(index)
                    + " targeted  ·  choose Path + Capture on, then draw above");
        } else if (fieldMode()) {
            touchReadout.setText("Tap a lane to edit");
        }
        refreshLanes();
        refreshEditor();
        invalidateSurface();
    }

    private void openLaneEditor(int index) {
        laneEditorSelections[activeBank] = index;
        selection = index;
        activateThorPage(THOR_LANES);
    }

    private void armTakeover(int index) {
        if (!engine.lanes[index].playing || engine.lanes[index].pointer >= 0) return;
        selection = index;
        setGrouping(false);
        takeoverLane = takeoverLane == index ? -1 : index;
        touchReadout.setText(takeoverLane < 0 ? "Takeover canceled"
                : "Touch the field to take over " + pathAddress(index));
        refreshEditor();
        invalidateSurface();
    }

    private void changeSpeed(float speed) {
        GestureEngine.Lane lane = selectedLoop();
        if (lane != null) changeTransport(lane, speed, lane.direction, lane.retrigger);
    }

    private void changeAutomationSpeed(boolean translation, float speed) {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        GestureAutomation track = translation ? lane.translation : lane.controls;
        long now = SystemClock.uptimeMillis();
        track.setSpeed(speed, now);
        updateAutomationOutput(now);
    }

    private void cycleAutomationDirection(boolean translation) {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        GestureAutomation track = translation ? lane.translation : lane.controls;
        long now = SystemClock.uptimeMillis();
        rememberUndo();
        track.setDirection(nextDirection(track.direction), now);
        updateAutomationOutput(now);
    }

    private void cycleDirection() {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        changeTransport(lane, lane.speed, nextDirection(lane.direction), lane.retrigger);
    }

    private static GestureEngine.Direction nextDirection(GestureEngine.Direction current) {
        GestureEngine.Direction[] directions = GestureEngine.Direction.values();
        return directions[(current.ordinal() + 1) % directions.length];
    }

    private void toggleSeam() {
        GestureEngine.Lane lane = selectedLoop();
        if (lane != null) changeTransport(lane, lane.speed, lane.direction, !lane.retrigger);
    }

    private void changeTransport(GestureEngine.Lane lane, float speed,
                                 GestureEngine.Direction direction, boolean retrigger) {
        long now = SystemClock.uptimeMillis();
        engine.setTransport(lane, speed, direction, retrigger, now);
        updateAfterLoopEdit(now);
    }

    private void updateZGain(float gain) {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        GestureEngine.Placement p = lane.placement;
        changePlacement(new GestureEngine.Placement(p.dx, p.dy, p.scale, p.angle,
                gain, p.zLow, p.zHigh), true);
    }

    private void normalizeZ() {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        long now = SystemClock.uptimeMillis();
        if (!engine.normalizeZ(lane, now)) {
            toast("Pressure range is too narrow to normalize");
            return;
        }
        touchReadout.setText(String.format(Locale.US, "Z %.2f–%.2f expanded to full range",
                lane.placement.zLow, lane.placement.zHigh));
        updateAfterLoopEdit(now);
    }

    private void beginLaneSlider(boolean scale) {
        if (!scaleTracking && !angleTracking) {
            sliderLane = selectedLoop();
            laneSliderCanceled = false;
            if (sliderLane != null && surface.editCaptureLane == sliderLane) sliderLane = null;
            captureLaneSliders = capture && captureControls && fieldMode();
            if (sliderLane != null) {
                long now = SystemClock.uptimeMillis();
                if (captureLaneSliders) engine.beginControls(sliderLane, now);
                else if (sliderLane.controls.playing) engine.editControls(sliderLane, now, false);
            }
        }
        if (scale) scaleTracking = true;
        else angleTracking = true;
        nextFrame();
    }

    private void finishLaneSlider(boolean scale, boolean keep) {
        laneSliderCanceled |= !keep;
        if (scale) scaleTracking = false;
        else angleTracking = false;
        long now = SystemClock.uptimeMillis();
        if (scaleTracking || angleTracking) {
            if (sliderLane != null && captureLaneSliders) {
                engine.releaseControl(sliderLane, now,
                        scale ? GestureAutomation.FIRST : GestureAutomation.SECOND);
                updateAutomationOutput(now);
            }
            return;
        }
        if (sliderLane != null && captureLaneSliders) {
            engine.finishControls(sliderLane, now, !laneSliderCanceled);
        }
        sliderLane = null;
        captureLaneSliders = false;
        updateAutomationOutput(now);
    }

    private void changeScaleOrAngle(int progress, boolean scale) {
        GestureEngine.Lane lane = scaleTracking || angleTracking ? sliderLane : selectedLoop();
        if (lane == null || lane.duration == 0) return;
        if (captureLaneSliders && !lane.controls.recording()) return;
        float nextScale = scale ? (float) Math.pow(2, (progress - 120) / 40f)
                : GestureEngine.controlScale(lane);
        float nextAngle = scale ? GestureEngine.controlAngle(lane)
                : (float) Math.toRadians(progress - 180);
        long now = SystemClock.uptimeMillis();
        engine.setControls(lane, nextScale, nextAngle, now,
                scale ? GestureAutomation.FIRST : GestureAutomation.SECOND);
        updateAutomationOutput(now);
    }

    private void refreshTransform(GestureEngine.Lane lane) {
        float scale = GestureEngine.controlScale(lane);
        int scaleProgress = Math.round(120 + 40 * (float) (Math.log(scale) / Math.log(2)));
        if (!scaleTracking) scaleBar.setProgress(scaleProgress);
        int degrees = (int) Math.round(Math.toDegrees(GestureEngine.controlAngle(lane)));
        if (!angleTracking) angleBar.setProgress(degrees + 180);
        setText(scaleLabel, String.format(Locale.US, "Scale %.2f×", scale));
        setText(angleLabel, "Angle " + degrees + "°");
    }

    private void setCaptureTarget(boolean controls) {
        if (controls == captureControls) return;
        long now = SystemClock.uptimeMillis();
        if (engine.percussionMode()) surface.cancelTouches(now);
        boolean finished = finishKeyCapture(now, false);
        captureControls = controls;
        refreshCapture();
        if (finished) updateAfterLoopEdit(now);
    }

    private boolean finishKeyCapture(long time, boolean play) {
        if (!engine.capturingSynthKeys()) return false;
        int paths = engine.finishSynthKeys(time, play);
        capture = false;
        if (!play && (pathTransportPaused || GestureEngine.anyPathHeld(banks))) {
            for (GestureEngine.Lane lane : engine.lanes) {
                if ((paths & (1 << lane.index)) != 0) lane.transportHeld = true;
            }
        }
        refreshCapture();
        return true;
    }

    private void refreshCapture() {
        String mode = captureControls ? "Controls" : engine.synthMode() && engine.synth.keyboard ? "Notes" : "Path";
        setText(captureModeButton, mode);
        captureModeButton.setContentDescription("Capture mode: " + mode);
        captureButton.setText(capture ? "● Capture on" : "Capture off");
        captureButton.setTextColor(capture ? (thorBuild() ? PanelStyle.BACK : BACKGROUND) : INK);
        setButtonFill(captureButton, capture ? RECORD : SURFACE);
        if (showHelpers && (padControls() || editingSynthCells())) touchReadout.setText("Drag a cell to move it");
        invalidateSurface();
    }

    private boolean editingSelectedPath() {
        return fieldMode() && capture && captureControls && !grouping
                && !creatingPath() && selectedLoop() != null;
    }

    private void editControls(boolean clear) {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        long now = SystemClock.uptimeMillis();
        if (clear) rememberUndo();
        engine.editControls(lane, now, clear);
        updateAutomationOutput(now);
    }

    private void updateAutomationOutput(long now) {
        flushMidi(now);
        refreshAutomation();
        invalidateSurface();
        if (selection >= 0) laneTiles[selection].invalidate();
        nextFrame();
    }

    private void refreshAutomation() {
        if (grouping) {
            GestureGroupMotion motion = engine.activeGroupMotion();
            if (thorBuild()) {
                if (!groupBlendVisible) {
                    groupShapeTimeline.showAutomation(motion.shape(), PanelStyle.ACCENT);
                    groupXyTimeline.showAutomation(motion.translation(), PanelStyle.ACCENT);
                    refreshLoopActions(motion.translation(), "group", groupMotionButton, clearGroupMotionButton);
                    refreshAutomationTiming(motion.translation(), "RATE",
                            groupRateLabel, groupRateBar, groupDirectionButton);
                }
            } else {
                refreshAutomationButtons(motion.duration(), motion.recording(), motion.playing(),
                        "Group motion", groupMotionButton, clearGroupMotionButton);
            }
        }
        GestureEngine.Lane lane = selectedLoop();
        boolean thor = thorBuild();
        if (lane != null) refreshTransform(lane);
        if (lane != null || thor) {
            GestureAutomation rotation = lane == null ? null : lane.controls;
            GestureAutomation xy = lane == null ? null : lane.translation;
            refreshAutomationTiming(rotation, thor ? "RATE" : "Scale/rotate",
                    controlsSpeedLabel, controlsSpeedBar, controlsDirectionButton);
            refreshAutomationTiming(xy, thor ? "RATE" : "XY",
                    translationSpeedLabel, translationSpeedBar, translationDirectionButton);
            if (thor) {
                clearPathButton.setEnabled(lane != null && !lane.capturing);
                refreshLoopActions(rotation, "scale and rotation", controlsButton, clearControlsButton);
                refreshLoopActions(xy, "XY", translationButton, clearTranslationButton);
                refreshLoopTimeline(lane);
            } else {
                refreshAutomationButtons(rotation, "Controls", controlsButton, clearControlsButton);
                refreshAutomationButtons(xy, "XY", translationButton, clearTranslationButton);
            }
        }
    }

    private void refreshLoopTimeline(GestureEngine.Lane lane) {
        if (lane == null || activeThorPage != THOR_LANES) return;
        RoutLoopTimeline timeline = loopTimelines[activeThorEditPage];
        if (timeline == null || !timeline.isShown()) return;
        int color = laneColors[selection];
        if (activeThorEditPage == EDIT_PATH)
            timeline.showPath(lane.duration, Math.round(engine.playhead(lane) * lane.duration), color);
        else timeline.showAutomation(activeThorEditPage == EDIT_ROTATE ? lane.controls : lane.translation, color);
    }

    private static void refreshLoopActions(GestureAutomation track, String name, Button play, Button clear) {
        boolean recording = track != null && track.recording();
        boolean available = track != null && track.take != null && !recording;
        play.setEnabled(available);
        clear.setEnabled(available);
        String action = recording ? "Recording" : available && track.playing ? "Pause" : "Play";
        setText(play, action);
        String description = action + " " + name + " automation";
        if (!description.contentEquals(play.getContentDescription() == null ? "" : play.getContentDescription()))
            play.setContentDescription(description);
    }

    private static void refreshAutomationButtons(GestureAutomation track, String title,
                                                 Button transport, Button clear) {
        refreshAutomationButtons(track.take == null ? 0 : track.take.duration, track.recording(),
                track.playing, title, transport, clear);
    }

    private static void refreshAutomationTiming(GestureAutomation track, String title,
                                                TextView label, SeekBar bar, Button direction) {
        boolean available = track != null && track.take != null && !track.recording();
        float speed = track == null ? 1 : track.speed;
        setText(label, available ? String.format(Locale.US, "%s %.2f×", title, speed)
                : title + " —");
        bar.setProgress(Math.round(8f + 4f * (float) (Math.log(speed) / Math.log(2))));
        bar.setEnabled(available);
        bar.setAlpha(available ? 1 : .45f);
        direction.setText(track == null ? "Forward" : track.direction.label);
        direction.setEnabled(available);
        direction.setAlpha(available ? 1 : .45f);
    }

    private static void refreshAutomationButtons(int duration, boolean recording, boolean playing,
                                                 String title, Button transport, Button clear) {
        boolean saved = duration > 0 && !recording;
        transport.setEnabled(saved);
        clear.setEnabled(saved);
        String text = recording ? "● " + title + (duration == 0 ? " recording" : " overdub")
                : duration == 0 ? title + " empty"
                : (playing ? "Ⅱ " : "▶ ") + title + " · "
                    + String.format(Locale.US, "%.1fs", duration / 1000f);
        setText(transport, text);
    }

    private static void setText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void changePlacement(GestureEngine.Placement placement, boolean refreshControls) {
        GestureEngine.Lane lane = selectedLoop();
        if (lane == null) return;
        long now = SystemClock.uptimeMillis();
        engine.setPlacement(lane, placement, now);
        flushMidi(now);
        if (refreshControls) refreshEditor();
        else refreshTransform(lane);
        invalidateSurface();
        if (selection >= 0) laneTiles[selection].invalidate();
        nextFrame();
    }

    private void refreshEditor() {
        GestureEngine.Lane lane = selectedLoop();
        boolean emptyTarget = selection >= 0 && engine.lanes[selection].duration == 0;
        if (takeoverLane >= 0 && !engine.lanes[takeoverLane].playing) takeoverLane = -1;
        if (thorBuild()) {
            boolean editorAvailable = (lane != null || emptyTarget)
                    && !creatingPath() && !grouping;
            inspector.setVisibility(editorAvailable ? View.VISIBLE : View.GONE);
            refreshThorEditPage();
        } else {
            inspector.setVisibility(lane == null || creatingPath() || grouping
                    ? View.GONE : View.VISIBLE);
        }
        boolean creating = creatingPath() && fieldMode();
        pathToolbar.setVisibility((thorBuild() ? !creating : fieldMode()) ? View.VISIBLE : View.GONE);
        refreshGroupControls();
        pathBuilder.setVisibility(creating ? View.VISIBLE : View.GONE);
        refreshPathBuilder();
        rings.select(selection);
        space.select(selection);
        refreshAutomation();
        if (lane != null) {
            if (engine.noteMode()) {
                int index = RoutPercussion.rateIndex(lane.speed);
                String rate = lane.speed == RoutPercussion.RATES[index]
                        ? RoutPercussion.RATE_LABELS[index] : String.format(Locale.US, "%.2f", lane.speed);
                speedLabel.setText("RATE " + rate + "×");
                speedBar.setMax(RoutPercussion.RATES.length - 1);
                speedBar.setProgress(index);
            } else {
                speedLabel.setText(String.format(Locale.US, thorBuild() ? "RATE %.2f×" : "%.2f×", lane.speed));
                speedBar.setMax(16);
                speedBar.setProgress(Math.round(8f + 4f * (float) (Math.log(lane.speed) / Math.log(2))));
            }
            speedBar.setContentDescription("Playback speed");
            directionButton.setText(lane.direction.label);
            seamButton.setText(engine.noteMode() ? RoutPercussion.GRIDS[engine.laneGrid(lane)]
                    : lane.retrigger ? "Retrigger" : "Continuous");
            seamButton.setContentDescription(engine.noteMode() ? "Grid" : "Loop seam");
            GestureEngine.Placement placement = lane.placement;
            boolean normalizedZ = placement.zLow > .0005f || placement.zHigh < .9995f;
            gainLabel.setText(normalizedZ
                    ? String.format(Locale.US, "Z %.2f–%.2f · %.2f×",
                        placement.zLow, placement.zHigh, placement.zGain)
                    : String.format(Locale.US, "Z %.2f×", placement.zGain));
            gainBar.setProgress(Math.round(lane.placement.zGain * 8f));
            gainBar.setContentDescription("Loop Z gain");
            normalizeZButton.setContentDescription(normalizedZ
                    ? String.format(Locale.US, "Normalize pressure; current low %.2f, high %.2f",
                        placement.zLow, placement.zHigh)
                    : "Normalize recorded pressure to the full Z range");
            setButtonFill(normalizeZButton, normalizedZ ? TRANSPORT_ACTIVE : SURFACE);
            if (takeoverButton != null) {
                takeoverButton.setEnabled(fieldMode() && lane.playing && lane.pointer < 0);
                takeoverButton.setAlpha(fieldMode() ? 1 : .45f);
                takeoverButton.setText(takeoverLane == selection ? "Armed" : "Takeover");
            }
        }
        for (LaneTile tile : laneTiles) tile.invalidate();
    }

    private interface SceneWork<T> { T run() throws IOException; }
    private interface SceneResult<T> { void accept(T value); }

    private <T> void runSceneWork(String failure, SceneWork<T> work, SceneResult<T> finished) {
        if (sceneWorkPending) {
            toast("Scene operation in progress");
            return;
        }
        sceneWorkPending = true;
        SCENE_FILES.execute(() -> {
            try {
                T value = work.run();
                handler.post(() -> {
                    sceneWorkPending = false;
                    if (!isDestroyed() && !isFinishing()) finished.accept(value);
                });
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, failure, error);
                handler.post(() -> {
                    sceneWorkPending = false;
                    if (!isDestroyed() && !isFinishing()) toast(failure);
                });
            }
        });
    }

    private void buildScenePage(LinearLayout page) {
        LinearLayout grid = controlPanel(LinearLayout.HORIZONTAL);
        LinearLayout pads = controlPanel(LinearLayout.VERTICAL);
        pads.setPadding(0, 0, 0, 0);
        grid.addView(pads, new LinearLayout.LayoutParams(0, -2, 1));
        for (int first = 0; first < scenePads.length; first += 3) {
            LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            for (int i = first; i < first + 3; i++) {
                int slot = i;
                Button pad = action(row, "", () -> {
                    RoutSceneLibrary.Entry entry = entryAtPad(slot);
                    if (entry != null) recallScene(entry);
                });
                pad.setSingleLine(false);
                pad.setMaxLines(2);
                pad.setEllipsize(android.text.TextUtils.TruncateAt.END);
                pad.setOnLongClickListener(view -> {
                    RoutSceneLibrary.Entry entry = entryAtPad(slot);
                    if (entry == null) return false;
                    showSceneActions(entry, null);
                    return true;
                });
                scenePads[i] = pad;
            }
            if (first == 0) pads.addView(row, new LinearLayout.LayoutParams(-1, -2));
            else addPanelBelow(pads, row, -1);
        }
        LinearLayout pager = controlPanel(LinearLayout.VERTICAL);
        pager.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams pagerSize = new LinearLayout.LayoutParams(dp(51), -1);
        pagerSize.leftMargin = dp(5);
        grid.addView(pager, pagerSize);
        previousScenePage = scenePageArrow(pager, "‹", "Previous page of scenes", -1);
        scenePageNumber = label("", 10, MUTED);
        scenePageNumber.setGravity(Gravity.CENTER);
        pager.addView(scenePageNumber, new LinearLayout.LayoutParams(-1, dp(16)));
        nextScenePage = scenePageArrow(pager, "›", "Next page of scenes", 1);
        sceneGrid = grid;
        FrameLayout sceneSlots = new FrameLayout(this);
        sceneSlots.addView(grid, new FrameLayout.LayoutParams(-1, -2));

        sceneEmpty = label("No saved scenes", 13, MUTED);
        sceneEmpty.setGravity(Gravity.CENTER);
        sceneSlots.addView(sceneEmpty, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout actions = controlPanel(LinearLayout.HORIZONTAL);
        saveSceneButton = action(actions, "Save As", () -> nameNewScene(sceneEntries.size(), false));
        updateSceneButton = action(actions, "Update", () -> updateCurrentScene(false));
        action(actions, "Library", this::showScenes);
        duplicateSceneButton = action(actions, "Duplicate", () -> {
            if (currentScene != null) duplicateScene(currentScene, false);
        });
        chainsButton = action(actions, "Chains", this::showChainLibrary);
        bankClipButton = action(actions, "Clips", this::showParameterClip);
        addPanelBelow(page, actions, -1);
        addPanelBelow(page, sceneSlots, -1);
        refreshScenePage(false);
    }

    private Button scenePageArrow(LinearLayout pager, String icon, String description, int delta) {
        Button arrow = button(icon);
        arrow.setContentDescription(description);
        arrow.setOnClickListener(view -> {
            scenePageIndex += delta;
            refreshScenePage(false);
        });
        pager.addView(arrow, new LinearLayout.LayoutParams(-1, 0, 1));
        return arrow;
    }

    private RoutSceneLibrary.Entry entryAtPad(int pad) {
        int index = scenePageIndex * SCENES_PER_PAGE + pad;
        return index < sceneEntries.size() ? sceneEntries.get(index) : null;
    }

    private boolean isCurrentScene(RoutSceneLibrary.Entry entry) {
        return entry != null && currentScene != null && currentScene.file.equals(entry.file);
    }

    private void refreshSceneLibrary(boolean revealCurrent) {
        if (!thorBuild() || sceneWorkPending) return;
        runSceneWork("Could not read the scene library", scenes::list, entries -> {
            sceneEntries = entries;
            refreshScenePage(revealCurrent);
        });
    }

    private void setCurrentScene(RoutSceneLibrary.Entry entry) {
        scheduleWorkingSession();
        currentScene = entry;
        if (entry != null) setText(touchReadout, entry.name);
        refreshScenePage(true);
    }

    private void refreshScenePage(boolean revealCurrent) {
        if (sceneGrid == null) return;
        boolean empty = sceneEntries.isEmpty();
        int pages = Math.max(1, (sceneEntries.size() + SCENES_PER_PAGE - 1) / SCENES_PER_PAGE);
        if (revealCurrent && currentScene != null) {
            for (int i = 0; i < sceneEntries.size(); i++) {
                if (!isCurrentScene(sceneEntries.get(i))) continue;
                scenePageIndex = i / SCENES_PER_PAGE;
                break;
            }
        }
        scenePageIndex = Math.max(0, Math.min(pages - 1, scenePageIndex));
        sceneGrid.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
        sceneEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        previousScenePage.setEnabled(scenePageIndex > 0);
        nextScenePage.setEnabled(scenePageIndex + 1 < pages);
        PanelStyle.action(previousScenePage, previousScenePage.isEnabled() ? SCENE_NAV : SCENE_INACTIVE, PanelStyle.TEXT);
        PanelStyle.action(nextScenePage, nextScenePage.isEnabled() ? SCENE_NAV : SCENE_INACTIVE, PanelStyle.TEXT);
        setText(scenePageNumber, (scenePageIndex + 1) + "/" + pages);
        for (int i = 0; i < scenePads.length; i++) {
            Button pad = scenePads[i];
            RoutSceneLibrary.Entry entry = entryAtPad(i);
            setText(pad, entry == null ? "—" : entry.name);
            pad.setEnabled(entry != null);
            pad.setContentDescription(entry == null ? null : "Recall " + entry.name);
            boolean selected = isCurrentScene(entry);
            pad.setSelected(selected);
            int fill = entry == null ? SCENE_INACTIVE : selected ? SCENE_CURRENT : SCENE_SLOT;
            PanelStyle.action(pad, fill, selected ? PanelStyle.ACCENT : PanelStyle.TEXT);
        }
        if (bankClipButton != null) bankClipButton.setEnabled(engine.synthMode());
        setText(saveSceneButton, "Save As");
        updateSceneButton.setEnabled(currentScene != null);
        updateSceneButton.setContentDescription(currentScene == null ? "Update scene" : "Update " + currentScene.name);
        duplicateSceneButton.setEnabled(currentScene != null);
    }

    private void nameNewScene(int count, boolean reopenLibrary) {
        String proposed = "Scene " + (count + 1);
        nameItem("Save scene", proposed, "Scene name", RoutSceneLibrary.MAX_NAME,
                reopenLibrary ? this::showScenes : null, name -> {
                    GestureScenes.Scene working = snapshotScene();
                    boolean manual = chainCursor == null;
                    runSceneWork("Could not save the scene", () -> scenes.save(name, working), entry -> {
                        if (manual) setCurrentScene(entry);
                        finishSceneWrite(entry, reopenLibrary);
                    });
                });
    }

    private void updateCurrentScene(boolean reopenLibrary) {
        RoutSceneLibrary.Entry entry = currentScene;
        if (entry == null) return;
        GestureScenes.Scene working = snapshotScene();
        runSceneWork("Could not update the scene", () -> {
            scenes.update(entry, working);
            return entry;
        }, saved -> finishSceneWrite(saved, reopenLibrary));
    }

    private void duplicateScene(RoutSceneLibrary.Entry source, boolean reopenLibrary) {
        String suffix = " copy";
        String name = source.name.substring(0, Math.min(source.name.length(),
                RoutSceneLibrary.MAX_NAME - suffix.length())) + suffix;
        runSceneWork("Could not duplicate the scene", () -> scenes.save(name, scenes.read(source)),
                entry -> finishSceneWrite(entry, reopenLibrary));
    }

    private void finishSceneWrite(RoutSceneLibrary.Entry entry, boolean reopenLibrary) {
        toast("Saved " + entry.name);
        if (reopenLibrary) showScenes();
        else refreshSceneLibrary(true);
    }

    private void stepScene(int direction) {
        runSceneWork("Could not browse scenes", scenes::list, entries -> {
            if (entries.isEmpty()) {
                toast("Save a scene first");
                return;
            }
            int index = direction > 0 ? -1 : 0;
            for (int i = 0; i < entries.size(); i++) {
                if (currentScene != null && currentScene.file.equals(entries.get(i).file)) {
                    index = i;
                    break;
                }
            }
            recallScene(entries.get(Math.floorMod(index + direction, entries.size())));
        });
    }

    private void recallScene(RoutSceneLibrary.Entry entry) {
        runSceneWork("Could not recall the scene", () -> scenes.read(entry), scene -> {
            loadScene(scene);
            setCurrentScene(entry);
        });
    }

    private void showChainLibrary() {
        runSceneWork("Could not open chains", scenes::listChains, entries -> {
            LinearLayout panel = makeChainPanel("CHAINS", "Close View", this::closeUpperPanel, false);
            LinearLayout tools = controlPanel(LinearLayout.HORIZONTAL);
            action(tools, "New chain", () -> {
                editingChain = null;
                chainDraft++;
                chainEdits.clear();
                chainTitle = "Chain " + (entries.size() + 1);
                chainSteps.clear();
                chainLoops = true;
                showChainEditor();
            });
            addChainStopAndExit(tools);
            addPanelBelow(panel, tools, -1);
            addChainTransport(panel);
            LinearLayout list = upperList(panel);
            for (RoutSceneLibrary.Entry entry : entries) {
                LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
                Button select = action(row, entry.name, () -> selectLibraryChain(entry));
                select.setSingleLine(true);
                select.setEllipsize(android.text.TextUtils.TruncateAt.END);
                if (thorBuild()) ((LinearLayout.LayoutParams) select.getLayoutParams()).weight = 5;
                Button edit = action(row, "Edit", () -> openLibraryChain(entry));
                edit.setContentDescription("Edit " + entry.name);
                chainLibraryButtons.put(entry.file, select);
                addPanelBelow(list, row, -1);
            }
            refreshChainTransport(SystemClock.uptimeMillis());
        });
    }

    private LinearLayout makeChainPanel(String title, String backLabel, Runnable back, boolean editor) {
        LinearLayout panel = makeUpperPanel(title, backLabel, back, null);
        chainOverlay = true;
        chainBack = back;
        chainEditorVisible = editor;
        if (controller != null) controller.clearFocus();
        refreshHistoryButtons();
        return panel;
    }

    private void selectLibraryChain(RoutSceneLibrary.Entry entry) {
        if (chainCursor == null && !chainLoading) {
            openLibraryChain(entry);
        } else if (chainCursor != null && entry.file.equals(lastChain.file)) {
            cancelChainLoad();
            refreshChainTransport(SystemClock.uptimeMillis());
        } else {
            loadChainForPlayback(entry.name, entry.file, -1, () -> scenes.readChain(entry));
        }
    }

    private void openLibraryChain(RoutSceneLibrary.Entry entry) {
        runSceneWork("Could not open " + entry.name, () -> scenes.readChain(entry), chain -> {
            editingChain = entry;
            chainDraft++;
            chainEdits.clear();
            chainTitle = entry.name;
            chainSteps.clear();
            chainSteps.addAll(chain.steps);
            chainLoops = editingPlayingChain() ? chainCursor.looping() : chain.loop;
            showChainEditor();
        });
    }

    private LinearLayout upperList(LinearLayout panel) {
        ScrollView scroll = new ScrollView(this);
        LinearLayout rows = controlPanel(LinearLayout.VERTICAL);
        scroll.addView(rows, new ScrollView.LayoutParams(-1, -2));
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        return rows;
    }

    private void showChainEditor() {
        LinearLayout panel = makeChainPanel("SCENE CHAIN", "Close View", this::closeUpperPanel, true);
        LinearLayout header = controlPanel(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        EditText name = new EditText(this);
        name.setSingleLine();
        name.setTextColor(INK);
        name.setTypeface(PanelStyle.regular(this));
        name.setTextSize(13);
        name.setFilters(new InputFilter[] {new InputFilter.LengthFilter(RoutSceneLibrary.MAX_NAME)});
        name.setText(chainTitle);
        name.setContentDescription("Chain name");
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                chainTitle = text.toString();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        header.addView(name, new LinearLayout.LayoutParams(0, dp(44), 3));
        Button add = action(header, "Add scene", this::chooseChainScene);
        add.setEnabled(chainSteps.size() < RoutSceneChain.MAX_STEPS);
        Button rest = action(header, "Add rest", () -> {
            if (chainSteps.size() >= RoutSceneChain.MAX_STEPS) return;
            rememberChainEdit();
            chainSteps.add(RoutSceneChain.Step.rest());
            showChainEditor();
        });
        rest.setEnabled(chainSteps.size() < RoutSceneChain.MAX_STEPS);
        action(header, "Chain List", this::showChainLibrary);
        addPanelBelow(panel, header, -1);
        addChainTransport(panel);

        LinearLayout rows = upperList(panel);
        for (int i = 0; i < chainSteps.size(); i++) {
            int index = i;
            RoutSceneChain.Step step = chainSteps.get(i);
            LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = label((i + 1) + "  " + step.label, 12, step.isRest() ? MUTED : INK);
            title.setSingleLine();
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 4));
            Button fewerBeats = button("−");
            appendButton(row, fewerBeats);
            Button beats = button("");
            appendButton(row, beats);
            if (thorBuild()) ((LinearLayout.LayoutParams) beats.getLayoutParams()).weight = 2;
            else fixButtonWidth(beats, RoutSceneChain.beatText(RoutSceneChain.MAX_QUARTERS - 1) + " beats");
            Button moreBeats = button("+");
            appendButton(row, moreBeats);

            SceneResult<RoutSceneChain.Step> changeDuration = changed -> {
                RoutSceneChain.Step current = chainSteps.get(index);
                if (changed.quarters == current.quarters && changed.repeats == current.repeats) return;
                rememberChainEdit();
                chainSteps.set(index, changed);
                refreshChainDuration(index, changed, beats, fewerBeats, moreBeats);
            };
            fewerBeats.setOnClickListener(view -> changeDuration.accept(adjustChainStep(chainSteps.get(index), -1)));
            moreBeats.setOnClickListener(view -> changeDuration.accept(adjustChainStep(chainSteps.get(index), 1)));
            beats.setOnClickListener(view -> enterChainDuration(index, chainSteps.get(index), changeDuration));
            refreshChainDuration(index, step, beats, fewerBeats, moreBeats);
            action(row, "↑", () -> moveChainStep(index, -1)).setEnabled(i > 0);
            action(row, "↓", () -> moveChainStep(index, 1)).setEnabled(i + 1 < chainSteps.size());
            action(row, "Remove", () -> {
                rememberChainEdit();
                chainSteps.remove(index);
                showChainEditor();
            });
            addPanelBelow(rows, row, -1);
        }

        LinearLayout footer = controlPanel(LinearLayout.HORIZONTAL);
        Button save = action(footer, "Save", this::saveChain);
        save.setEnabled(!chainSteps.isEmpty());
        if (editingChain != null) {
            RoutSceneLibrary.Entry entry = editingChain;
            action(footer, "Delete chain", () -> confirmSceneAction("Delete " + entry.name + "?", "Delete", () ->
                runSceneWork("Could not delete the chain", () -> { scenes.delete(entry); return entry; },
                        ignored -> showChainLibrary())));
        }
        addChainStopAndExit(footer);
        panel.addView(footer, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addChainStopAndExit(LinearLayout row) {
        chainStopAndExit = action(row, "Stop & Exit", () -> {
            stopChain();
            closeUpperPanel();
        });
        chainStopAndExit.setVisibility(chainCursor != null || chainLoading ? View.VISIBLE : View.GONE);
    }

    private void addChainTransport(LinearLayout panel) {
        LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        chainPlay = chainTransportButton(row, "▶", "Play", 0xff9be875, () -> {
            if (chainCursor != null && chainCursor.paused()) resumeChain();
            else if (chainCursor == null && chainEditorVisible) startChain();
            else if (chainCursor == null && lastChain != null) {
                ChainLaunch previous = lastChain;
                loadChainForPlayback(previous.title, previous.file, previous.draft, () -> previous.chain);
            }
        });
        chainPause = chainTransportButton(row, "Ⅱ", "Pause", 0xffffcc70, this::pauseChain);
        chainStop = chainTransportButton(row, "■", "Stop", 0xffff8490, this::stopChain);
        chainRewind = chainTransportButton(row, "↤", "Rewind", 0xffd2a9ff, this::rewindChain);
        chainLoop = chainTransportButton(row, "↻", "Loop", 0xff81c5ff, () -> {
            if (chainEditorVisible) {
                rememberChainEdit();
                setChainDraftLoop(!chainLoops);
            } else if (lastChain != null) {
                setLastChainLoop(!(chainCursor == null ? lastChain.chain.loop : chainCursor.looping()));
            }
            refreshChainTransport(SystemClock.uptimeMillis());
        });
        addPanelBelow(panel, row, -1);

        chainStatus = label("", 12, MUTED);
        chainStatus.setSingleLine();
        chainStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        panel.addView(chainStatus, new LinearLayout.LayoutParams(-1, dp(24)));
        refreshChainTransport(SystemClock.uptimeMillis());
    }

    private Button chainTransportButton(LinearLayout row, String icon, String name, int color, Runnable callback) {
        Button button = action(row, icon, callback);
        button.setContentDescription(name);
        button.getLayoutParams().height = dp(48);
        if (!thorBuild()) button.setMinWidth(dp(64));
        PanelStyle.transportButton(button, color);
        return button;
    }

    private void setChainDraftLoop(boolean enabled) {
        chainLoops = enabled;
        if (editingPlayingChain()) setLastChainLoop(enabled);
    }

    private void setLastChainLoop(boolean enabled) {
        if (chainCursor != null) chainCursor.setLoop(enabled, tempoClock.beat(SystemClock.uptimeMillis()));
        ChainLaunch previous = lastChain;
        lastChain = new ChainLaunch(previous.title, previous.file, previous.draft,
                new RoutSceneChain(previous.chain.steps, enabled));
    }

    private boolean editingPlayingChain() {
        return chainCursor != null && (chainDraft == lastChain.draft
                || editingChain != null && editingChain.file.equals(lastChain.file));
    }

    private void refreshChainTransport(long now) {
        RoutSceneChain.Cursor cursor = chainCursor;
        boolean paused = cursor != null && cursor.paused();
        if (chainsButton != null) setText(chainsButton, cursor == null ? "Chains" : paused ? "Chains Ⅱ" : "Chains ▶");
        if (chainStatus == null) return;
        boolean loop = chainEditorVisible ? chainLoops : lastChain != null && lastChain.chain.loop;
        chainLoop.setContentDescription(loop ? "Loop on" : "Loop off");
        chainLoop.setEnabled(chainEditorVisible || lastChain != null);
        chainLoop.setSelected(loop);
        boolean ready = chainEditorVisible ? !chainSteps.isEmpty() : lastChain != null;
        chainPlay.setEnabled(!chainLoading && (paused || cursor == null && ready));
        chainPause.setEnabled(cursor != null && !paused);
        chainStop.setEnabled(cursor != null || chainLoading);
        if (chainStopAndExit != null) chainStopAndExit.setVisibility(chainStop.isEnabled() ? View.VISIBLE : View.GONE);
        chainRewind.setEnabled(cursor != null && !paused && !chainLoading);
        chainPlay.setSelected(cursor != null && !paused);
        chainPause.setSelected(paused);
        for (Map.Entry<File, Button> row : chainLibraryButtons.entrySet()) {
            PanelStyle.tab(row.getValue(), lastChain != null && row.getKey().equals(lastChain.file), PanelStyle.ACCENT);
        }
        updateChainPosition(now);
    }

    private void updateChainPosition(long now) {
        if (chainStatus == null) return;
        RoutSceneChain.Cursor cursor = chainCursor;
        if (cursor == null || cursor.step < 0) {
            setText(chainStatus, chainLoading ? "Loading chain"
                    : lastChain == null ? "Stopped" : "Stopped  ·  " + lastChain.title);
            return;
        }
        chainStatusBeat = cursor.quartersIntoStep(tempoClock.beat(now));
        RoutSceneChain.Step current = cursor.chain.steps.get(cursor.step);
        String prefix = !chainEditorVisible || !editingPlayingChain() ? lastChain.title + "  ·  " : "";
        String progress = RoutSceneChain.beatText(chainStatusBeat) + "/"
                + (current.countsPhrases() ? RoutSceneChain.displayBeats(cursor.phraseLength())
                        : RoutSceneChain.beatText(current.quarters)) + " beats";
        if (current.countsPhrases()) progress = "Phrase " + (cursor.repeat + 1) + "/" + current.repeats + "  ·  " + progress;
        setText(chainStatus, prefix + (cursor.paused() ? "Paused" : "Playing")
                + "  ·  " + (cursor.step + 1) + "/" + cursor.chain.steps.size()
                + "  ·  " + current.label + "  ·  " + progress);
    }

    private static RoutSceneChain.Step adjustChainStep(RoutSceneChain.Step step, int delta) {
        if (step.countsPhrases()) {
            return step.withRepeats(Math.max(1, Math.min(RoutSceneChain.MAX_REPEATS, step.repeats + delta)));
        }
        return step.withQuarters(Math.max(1, Math.min(RoutSceneChain.MAX_QUARTERS, step.quarters + delta)));
    }

    private void refreshChainDuration(int index, RoutSceneChain.Step step, Button beats, Button fewer, Button more) {
        boolean phrases = step.countsPhrases();
        String text = phrases ? "Phrase ×" + step.repeats : RoutSceneChain.beatText(step.quarters)
                + (step.quarters == RoutSceneChain.QUARTERS_PER_BEAT ? " beat" : " beats");
        setText(beats, text);
        beats.setContentDescription("Step " + (index + 1) + ": " + text + ". Edit duration");
        String increment = phrases ? "one phrase" : "a quarter beat";
        fewer.setContentDescription("Subtract " + increment + " from step " + (index + 1));
        more.setContentDescription("Add " + increment + " to step " + (index + 1));
        fewer.setEnabled((phrases ? step.repeats : step.quarters) > 1);
        more.setEnabled(phrases ? step.repeats < RoutSceneChain.MAX_REPEATS : step.quarters < RoutSceneChain.MAX_QUARTERS);
    }

    private void enterChainDuration(int index, RoutSceneChain.Step step, SceneResult<RoutSceneChain.Step> update) {
        LinearLayout body = controlPanel(LinearLayout.VERTICAL);
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        PanelStyle.menuInput(input, thorBuild());
        boolean[] phrase = {step.countsPhrases()};
        String[] values = {RoutSceneChain.beatText(step.quarters), Integer.toString(Math.max(1, step.repeats))};
        TextView hint = label("", 13, MUTED);
        LinearLayout modes = controlPanel(LinearLayout.HORIZONTAL);
        Button beats = button("Beats");
        Button phrases = button("Phrase");
        appendButton(modes, beats);
        appendButton(modes, phrases);
        double[] preview = {-1};
        Runnable refreshHint = () -> {
            if (!phrase[0]) {
                hint.setText("0.25–128 beats");
            } else if (preview[0] < 0) {
                hint.setText("Reading the scene’s phrase length");
            } else if (preview[0] == 0) {
                hint.setText("Set a phrase length or reference path in the scene’s actions");
            } else {
                int repeats = parseRepeatCount(input.getText().toString());
                String length = RoutSceneChain.displayBeats(preview[0]) + " beats per phrase";
                hint.setText(repeats >= 1 && repeats <= RoutSceneChain.MAX_REPEATS
                        ? length + "  ·  " + RoutSceneChain.displayBeats(preview[0] * repeats) + " beats total"
                        : length);
            }
        };
        Runnable configure = () -> {
            PanelStyle.tab(beats, !phrase[0], PanelStyle.ACCENT);
            PanelStyle.tab(phrases, phrase[0], PanelStyle.ACCENT);
            input.setInputType(InputType.TYPE_CLASS_NUMBER | (phrase[0] ? 0 : InputType.TYPE_NUMBER_FLAG_DECIMAL));
            input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(phrase[0] ? 2 : 6)});
            input.setHint(phrase[0] ? "Repeats" : "Beats");
            input.setContentDescription(phrase[0] ? "Chain phrase repeat count" : "Chain step beat count");
            input.setText(values[phrase[0] ? 1 : 0]);
            input.setError(null);
            input.selectAll();
            refreshHint.run();
        };
        beats.setOnClickListener(view -> {
            if (!phrase[0]) return;
            values[1] = input.getText().toString();
            phrase[0] = false;
            configure.run();
        });
        phrases.setOnClickListener(view -> {
            if (phrase[0]) return;
            values[0] = input.getText().toString();
            phrase[0] = true;
            configure.run();
        });
        if (!step.isRest()) body.addView(modes);
        body.addView(input, new LinearLayout.LayoutParams(-1, -2));
        body.addView(hint);
        configure.run();
        RoutDialog dialog = menu().setTitle("Step " + (index + 1) + " duration").setView(body)
                .setPositiveButton("Apply", null).setNegativeButton("Cancel", null).create();
        Button apply = dialog.getButton(RoutDialog.BUTTON_POSITIVE);
        apply.setOnClickListener(view -> {
            int count = phrase[0] ? parseRepeatCount(input.getText().toString())
                    : RoutSceneChain.parseQuarters(input.getText().toString());
            int max = phrase[0] ? RoutSceneChain.MAX_REPEATS : RoutSceneChain.MAX_QUARTERS;
            if (count < 1 || count > max) {
                input.setError(phrase[0] ? "Enter 1–" + max + " repeats" : "Enter 0.25–128 beats in quarter-beat steps");
                return;
            }
            int quarters = RoutSceneChain.parseQuarters(values[0]);
            RoutSceneChain.Step changed = phrase[0]
                    ? step.withQuarters(quarters >= 1 && quarters <= RoutSceneChain.MAX_QUARTERS ? quarters : step.quarters)
                            .withRepeats(count)
                    : step.withQuarters(count).withRepeats(0);
            dialog.dismiss();
            update.accept(changed);
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { refreshHint.run(); }
            @Override public void afterTextChanged(Editable text) {}
        });
        showNumberDialog(dialog, input, apply, step.isRest());
        if (!step.isRest()) {
            int bpm = tempoClock.bpm;
            SCENE_FILES.execute(() -> {
                double length = 0;
                try {
                    GestureScenes.Scene scene = scenes.read(scenes.findScene(step.scene));
                    length = scene.phrase.resolve(scene, bpm);
                } catch (IOException | RuntimeException error) {
                    Log.w(TAG, "Could not preview phrase for " + step.label, error);
                }
                double ready = length;
                handler.post(() -> {
                    if (!dialog.isShowing()) return;
                    preview[0] = ready;
                    refreshHint.run();
                });
            });
        }
    }

    private static int parseRepeatCount(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private void showNumberDialog(RoutDialog dialog, EditText input, Button apply, boolean showKeyboard) {
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            apply.performClick();
            return true;
        });
        input.setSelectAllOnFocus(true);
        input.requestFocus();
        dialog.getWindow().setSoftInputMode((showKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN) | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }

    private void chooseChainScene() {
        runSceneWork("Could not browse scenes", scenes::list, entries -> {
            LinearLayout panel = makeChainPanel("ADD SCENE", "Back to Editor", this::showChainEditor, false);
            LinearLayout rows = upperList(panel);
            if (entries.isEmpty()) rows.addView(label("Save a scene before adding a step", 13, MUTED));
            for (RoutSceneLibrary.Entry entry : entries) {
                LinearLayout row = controlPanel(LinearLayout.HORIZONTAL);
                action(row, entry.name, () -> {
                    if (chainSteps.size() < RoutSceneChain.MAX_STEPS) {
                        rememberChainEdit();
                        chainSteps.add(new RoutSceneChain.Step(entry.file.getName(), entry.name, 4));
                    }
                    showChainEditor();
                });
                addPanelBelow(rows, row, -1);
            }
        });
    }

    private void moveChainStep(int step, int delta) {
        rememberChainEdit();
        java.util.Collections.swap(chainSteps, step, step + delta);
        showChainEditor();
    }

    private void saveChain() {
        String name = chainTitle;
        RoutSceneLibrary.Entry old = editingChain;
        RoutSceneChain chain = new RoutSceneChain(chainSteps, chainLoops);
        runSceneWork("Could not save the chain", () -> scenes.saveChain(old, name, chain), entry -> {
            editingChain = entry;
            chainTitle = entry.name;
            toast("Saved " + entry.name);
            showChainEditor();
        });
    }

    private void startChain() {
        RoutSceneChain chain = new RoutSceneChain(chainSteps, chainLoops);
        if (chain.steps.isEmpty() || chainCursor != null) return;
        loadChainForPlayback(chainTitle, editingChain == null ? null : editingChain.file, chainDraft, () -> chain);
    }

    private void loadChainForPlayback(String title, File file, long draft, SceneWork<RoutSceneChain> source) {
        long request = ++chainLoadRequest;
        int bpm = tempoClock.bpm;
        chainLoading = true;
        refreshChainTransport(SystemClock.uptimeMillis());
        SCENE_FILES.execute(() -> {
            if (request != chainLoadRequest) return;
            try {
                RoutSceneChain chain = source.run();
                List<GestureScenes.Scene> loaded = scenes.prepareChain(chain);
                double[] resolved = RoutSceneChain.resolvePhrases(chain, loaded, bpm);
                handler.post(() -> {
                    if (request != chainLoadRequest || !started || isDestroyed() || isFinishing()) return;
                    chainLoading = false;
                    beginChain(new ChainLaunch(title, file, draft, chain), loaded, resolved);
                });
            } catch (IOException | RuntimeException error) {
                Log.w(TAG, "Could not play chain " + title, error);
                handler.post(() -> {
                    if (request != chainLoadRequest || !started || isDestroyed() || isFinishing()) return;
                    chainLoading = false;
                    refreshChainTransport(SystemClock.uptimeMillis());
                    toast(error.getMessage() == null ? "Could not play " + title : error.getMessage());
                });
            }
        });
    }

    private void beginChain(ChainLaunch launch, List<GestureScenes.Scene> loaded, double[] resolved) {
        rememberUndo();
        long now = SystemClock.uptimeMillis();
        pathTransportPaused = false;
        lastChain = launch;
        chainScenes = loaded;
        chainPausedLoops = null;
        chainHasInternalSound = false;
        for (GestureScenes.Scene scene : loaded) {
            if (scene == null) continue;
            for (int i = 0; i < banks.length; i++) {
                GestureScenes.Scene bank = scene.bank(i);
                chainHasInternalSound |= bank != null && (bank.percussion != null && bank.percussion.enabled
                        && bank.percussion.output.internal() || bank.synth != null && bank.synth.enabled
                        && bank.synth.output.internal());
            }
        }
        chainCursor = new RoutSceneChain.Cursor(launch.chain, tempoClock.beat(now), resolved);
        setCurrentScene(null);
        advanceChain(now);
        refreshChainTransport(now);
        nextFrame();
    }

    private void advanceChain(long now) {
        RoutSceneChain.Cursor cursor = chainCursor;
        if (cursor == null || cursor.paused()) return;
        double beat = tempoClock.beat(now);
        if (cursor.advance(beat)) {
            long time = Math.round(tempoClock.time(cursor.phraseBeat));
            if (!cursor.stepChanged) {
                for (GestureEngine bank : banks) bank.restartPhrase(time);
            } else {
                GestureScenes.Scene scene = chainScenes.get(cursor.step);
                if (scene == null) {
                    silenceChainOutput(now);
                    syncPercussionAudio();
                    updateAfterLoopEdit(now);
                } else {
                    restoreScene(scene, time, true);
                }
            }
            updateChainPosition(now);
        } else if (cursor.finished) {
            finishChain();
        } else if (chainStatus != null && cursor.quartersIntoStep(beat) != chainStatusBeat) {
            updateChainPosition(now);
        }
    }

    private void rewindChain() {
        if (chainCursor == null || chainCursor.paused() || chainLoading) return;
        long now = SystemClock.uptimeMillis();
        chainCursor.rewind(tempoClock.beat(now));
        advanceChain(now);
        nextFrame();
    }

    private void pauseChain() {
        if (chainCursor == null || chainCursor.paused()) return;
        long now = SystemClock.uptimeMillis();
        advanceChain(now);
        if (chainCursor == null) return;
        cancelBankTouch(now, true);
        chainCursor.pause(tempoClock.beat(now));
        chainPausedLoops = new GestureEngine.PausedLoops[banks.length];
        for (int i = 0; i < banks.length; i++) {
            chainPausedLoops[i] = banks[i].pauseForChain(now);
            releaseBankNotes(i);
        }
        refreshChainTransport(now);
        updateAfterLoopEdit(now);
    }

    private void resumeChain() {
        if (chainCursor == null || !chainCursor.paused()) return;
        long now = SystemClock.uptimeMillis();
        chainCursor.resume(tempoClock.beat(now));
        for (int i = 0; i < banks.length; i++) banks[i].resumeForChain(chainPausedLoops[i], now);
        chainPausedLoops = null;
        refreshChainTransport(now);
        updateAfterLoopEdit(now);
    }

    private void silenceChainOutput(long now) {
        cancelBankTouch(now, true);
        for (int i = 0; i < banks.length; i++) {
            banks[i].pause(now);

            releaseBankNotes(i);
        }
    }

    private void stopChain() {
        cancelChainLoad();
        finishChain();
    }

    private void finishChain() {
        if (chainCursor != null) {
            long now = SystemClock.uptimeMillis();
            silenceChainOutput(now);
            pathTransportPaused = true;
            clearChainPlayback();
            syncPercussionAudio();
            updateAfterLoopEdit(now);
        } else {
            refreshChainTransport(SystemClock.uptimeMillis());
        }
    }

    private void cancelChainLoad() {
        chainLoadRequest++;
        chainLoading = false;
    }

    private void clearChain() {
        cancelChainLoad();
        clearChainPlayback();
    }

    private void clearChainPlayback() {
        if (chainPausedLoops != null) {
            long now = SystemClock.uptimeMillis();
            for (GestureEngine bank : banks) if (bank.synth != null) bank.synth.resumeClip(now);
        }
        chainCursor = null;
        chainScenes = null;
        chainPausedLoops = null;
        chainHasInternalSound = false;
        refreshChainTransport(SystemClock.uptimeMillis());
    }

    private void showScenes() {
        runSceneWork("Could not open the scene library", scenes::list, this::showSceneLibrary);
    }

    private void showSceneLibrary(List<RoutSceneLibrary.Entry> entries) {
        sceneEntries = entries;
        refreshScenePage(false);
        LinearLayout body = controlPanel(LinearLayout.VERTICAL);
        body.setPadding(0, dp(8), 0, 0);
        Map<File, RoutSceneLibrary.Entry> checked = new LinkedHashMap<>();
        RoutDialog.Builder builder = menu().setTitle("Scenes").setView(body).setNegativeButton("Close", null);
        if (!entries.isEmpty()) builder.setPositiveButton("Delete", null);
        RoutSceneLibrary.Entry current = currentScene;
        if (current != null) builder.setNeutralButton("Manage", (view, which) ->
                showSceneActions(current, this::showScenes));
        RoutDialog dialog = builder.create();

        LinearLayout actions = new LinearLayout(this);
        Button create = action(actions, current == null ? "Save" : "Save as", () -> {
            dialog.dismiss();
            nameNewScene(entries.size(), true);
        });
        PanelStyle.menuButton(create, thorBuild(), false);
        Button update = action(actions, "Update", () -> {
            dialog.dismiss();
            updateCurrentScene(true);
        });
        PanelStyle.menuButton(update, thorBuild(), false);
        update.setEnabled(current != null);
        Button project = action(actions, "Project", () -> {
            dialog.dismiss();
            showProjectOptions();
        });
        PanelStyle.menuButton(project, thorBuild(), false);
        body.addView(actions, new LinearLayout.LayoutParams(-1, -2));

        if (entries.isEmpty()) {
            TextView empty = label("No saved scenes", 14, MUTED);
            empty.setGravity(Gravity.CENTER);
            body.addView(empty, new LinearLayout.LayoutParams(-1, dp(60)));
        } else {
            Button delete = dialog.getButton(RoutDialog.BUTTON_POSITIVE);
            delete.setEnabled(false);
            delete.setOnClickListener(view -> {
                List<RoutSceneLibrary.Entry> selection = new ArrayList<>(checked.values());
                confirmSceneDeletion(selection, dialog::dismiss, true);
            });
            ListView list = new ListView(this);
            PanelStyle.menuList(list);
            ArrayAdapter<RoutSceneLibrary.Entry> adapter = new ArrayAdapter<RoutSceneLibrary.Entry>(
                    this, android.R.layout.simple_list_item_1, entries) {
                @Override public View getView(int position, View recycled, ViewGroup parent) {
                    LinearLayout row = (LinearLayout) recycled;
                    if (row == null) {
                        row = new LinearLayout(GestureActivity.this);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        CheckBox box = new CheckBox(GestureActivity.this);
                        PanelStyle.menuToggle(box, thorBuild());
                        box.setFocusable(false);
                        row.addView(box, new LinearLayout.LayoutParams(dp(48), dp(46)));
                        TextView title = new TextView(GestureActivity.this);
                        PanelStyle.menuRow(title, thorBuild());
                        row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
                    }
                    RoutSceneLibrary.Entry entry = getItem(position);
                    CheckBox box = (CheckBox) row.getChildAt(0);
                    box.setOnCheckedChangeListener(null);
                    box.setChecked(checked.containsKey(entry.file));
                    box.setContentDescription("Select " + entry.name + " for deletion");
                    box.setOnCheckedChangeListener((view, selected) -> {
                        if (selected) checked.put(entry.file, entry);
                        else checked.remove(entry.file);
                        delete.setEnabled(!checked.isEmpty());
                        setText(delete, checked.isEmpty() ? "Delete" : "Delete " + checked.size());
                    });
                    TextView title = (TextView) row.getChildAt(1);
                    title.setText(entry.name);
                    boolean recalled = isCurrentScene(entry);
                    title.setActivated(recalled);
                    title.setTextColor(recalled ? PanelStyle.ACCENT : PanelStyle.TEXT);
                    return row;
                }
            };
            list.setAdapter(adapter);
            list.setOnItemClickListener((parent, row, position, id) -> {
                RoutSceneLibrary.Entry entry = adapter.getItem(position);
                dialog.dismiss();
                recallScene(entry);
            });
            list.setOnItemLongClickListener((parent, row, position, id) -> {
                RoutSceneLibrary.Entry entry = adapter.getItem(position);
                dialog.dismiss();
                showSceneActions(entry, this::showScenes);
                return true;
            });
            if (entries.size() > SCENES_PER_PAGE) {
                EditText search = new EditText(this);
                search.setSingleLine();
                search.setHint("Find a scene");
                search.setInputType(InputType.TYPE_CLASS_TEXT);
                PanelStyle.menuInput(search, thorBuild());
                search.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
                    @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                        adapter.getFilter().filter(text);
                    }
                    @Override public void afterTextChanged(Editable text) { }
                });
                addPanelBelow(body, search, -1);
                body.setFocusableInTouchMode(true);
                body.requestFocus();
            }
            int maxHeight = Math.min(dp(235), getResources().getDisplayMetrics().heightPixels / 2);
            LinearLayout.LayoutParams rows = new LinearLayout.LayoutParams(-1,
                    Math.min(maxHeight, entries.size() * dp(47)), 1);
            rows.topMargin = dp(5);
            body.addView(list, rows);
            // Keep the recalled scene visible when reopening a long list.
            for (int i = 0; i < entries.size(); i++) {
                if (isCurrentScene(entries.get(i))) {
                    list.setSelection(i);
                    break;
                }
            }
        }
        dialog.show();
    }

    private void showSceneActions(RoutSceneLibrary.Entry entry, Runnable back) {
        boolean fromLibrary = back != null;
        String[] labels = {"Duplicate", "Rename", "Delete", "Phrase length"};
        menu().setTitle(entry.name)
                .setItems(labels, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            duplicateScene(entry, fromLibrary);
                            break;
                        case 1:
                            nameItem("Rename scene", entry.name, "Scene name", RoutSceneLibrary.MAX_NAME, back, name ->
                                    runSceneWork("Could not rename the scene", () -> scenes.rename(entry, name), renamed -> {
                                        if (isCurrentScene(renamed)) setCurrentScene(renamed);
                                        replaceHistoryScene(entry, renamed);
                                        if (fromLibrary) showScenes();
                                        else refreshSceneLibrary(true);
                                    }));
                            break;
                        case 2:
                            confirmSceneDeletion(Collections.singletonList(entry), null, fromLibrary);
                            break;
                        case 3:
                            runSceneWork("Could not open " + entry.name, () -> scenes.read(entry),
                                    scene -> chooseScenePhrase(entry, scene, () -> showSceneActions(entry, back), back));
                            break;
                    }
                })
                .setNegativeButton("Back", (dialog, which) -> {
                    if (back != null) back.run();
                }).show();
    }

    private void chooseScenePhrase(RoutSceneLibrary.Entry entry, GestureScenes.Scene scene,
                                   Runnable back, Runnable done) {
        ArrayList<RoutSceneChain.Phrase> options = new ArrayList<>();
        ArrayList<String> labels = new ArrayList<>();
        options.add(RoutSceneChain.Phrase.AUTO);
        double auto = RoutSceneChain.Phrase.AUTO.resolve(scene, tempoClock.bpm);
        labels.add(auto > 0 ? "Auto  ·  " + RoutSceneChain.displayBeats(auto) + " beats" : "Auto  ·  no playing paths");
        for (int bank = 0; bank < GestureEngine.MIDI_BANKS; bank++) {
            GestureScenes.Scene item = scene.bank(bank);
            if (item == null) continue;
            for (int path = 0; path < item.takes.length; path++) {
                if (item.takes[path] == null) continue;
                RoutSceneChain.Phrase reference = RoutSceneChain.Phrase.reference(bank, path);
                options.add(reference);
                labels.add(RoutPercussion.bankName(bank) + ":" + RoutPercussion.pathName(path)
                        + "  ·  " + RoutSceneChain.displayBeats(reference.resolve(scene, tempoClock.bpm)) + " beats");
            }
        }
        int selected = scene.phrase.setting() > 0 ? labels.size() : -1;
        for (int i = 0; i < options.size(); i++) if (options.get(i).setting() == scene.phrase.setting()) selected = i;
        labels.add(scene.phrase.setting() > 0 ? "Set Beats  ·  " + RoutSceneChain.beatText(scene.phrase.setting())
                : "Set Beats");
        menu().setTitle("Phrase Length  /  " + entry.name)
                .setSingleChoiceItems(labels.toArray(new String[0]), selected, (dialog, index) -> {
                    if (index < options.size()) {
                        saveScenePhrase(entry, options.get(index), done);
                    } else {
                        enterScenePhraseBeats(entry, scene, done, () -> chooseScenePhrase(entry, scene, back, done));
                    }
                }).setNegativeButton("Back", (dialog, which) -> back.run()).show();
    }

    private void enterScenePhraseBeats(RoutSceneLibrary.Entry entry, GestureScenes.Scene scene, Runnable done, Runnable back) {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        PanelStyle.menuInput(input, thorBuild());
        input.setContentDescription("Scene phrase beats");
        input.setHint("0.25–128 beats");
        if (scene.phrase.setting() > 0) input.setText(RoutSceneChain.beatText(scene.phrase.setting()));
        RoutDialog dialog = menu().setTitle("Phrase Beats  /  " + entry.name).setView(input)
                .setPositiveButton("Save", null).setNegativeButton("Back", (view, which) -> back.run()).create();
        Button apply = dialog.getButton(RoutDialog.BUTTON_POSITIVE);
        apply.setOnClickListener(view -> {
            int quarters = RoutSceneChain.parseQuarters(input.getText().toString());
            if (quarters < 1 || quarters > RoutSceneChain.MAX_QUARTERS) {
                input.setError("Enter 0.25–128 beats in quarter-beat steps");
                return;
            }
            dialog.dismiss();
            saveScenePhrase(entry, RoutSceneChain.Phrase.fixed(quarters), done);
        });
        showNumberDialog(dialog, input, apply, true);
    }

    private void saveScenePhrase(RoutSceneLibrary.Entry entry, RoutSceneChain.Phrase setting, Runnable done) {
        runSceneWork("Could not save the scene phrase", () -> {
            scenes.update(entry, scenes.read(entry).withPhrase(setting));
            return entry;
        }, saved -> {
            if (isCurrentScene(saved)) {
                scenePhrase = setting;
                scheduleWorkingSession();
            }
            toast("Saved phrase length for " + saved.name);
            if (done != null) done.run();
        });
    }

    private void confirmSceneDeletion(List<RoutSceneLibrary.Entry> selected, Runnable closeLibrary,
                                      boolean reopenLibrary) {
        if (selected.isEmpty()) return;
        String title = selected.size() == 1 ? "Delete " + selected.get(0).name + "?"
                : "Delete " + selected.size() + " selected scenes?";
        menu().setTitle(title)
                .setMessage("If a chain uses any of these scenes, edit its steps before playing it again.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete", (dialog, which) -> {
                    if (closeLibrary != null) closeLibrary.run();
                    deleteScenes(selected, reopenLibrary);
                }).show();
    }

    private void deleteScenes(List<RoutSceneLibrary.Entry> selected, boolean reopenLibrary) {
        runSceneWork("Could not delete the selected scenes", () -> {
            List<RoutSceneLibrary.Entry> deleted = new ArrayList<>();
            for (RoutSceneLibrary.Entry entry : selected) {
                try {
                    scenes.delete(entry);
                    deleted.add(entry);
                } catch (IOException error) {
                    Log.w(TAG, "Could not delete " + entry.name, error);
                }
            }
            return deleted;
        }, deleted -> {
            for (RoutSceneLibrary.Entry entry : deleted) {
                if (isCurrentScene(entry)) setCurrentScene(null);
                replaceHistoryScene(entry, null);
            }
            int failed = selected.size() - deleted.size();
            if (failed != 0) {
                toast("Deleted " + deleted.size() + " of " + selected.size() + " selected scenes");
            }
            if (reopenLibrary) showScenes();
            else refreshSceneLibrary(false);
        });
    }

    private void nameItem(String title, String proposed, String field, int length, Runnable cancel,
                          SceneResult<String> accept) {
        LinearLayout body = new LinearLayout(this);
        body.setPadding(0, dp(8), 0, 0);
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        PanelStyle.menuInput(input, thorBuild());
        input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(length)});
        input.setText(proposed);
        input.setSelectAllOnFocus(true);
        input.setHint(field);
        body.addView(input, new LinearLayout.LayoutParams(-1, -2));
        RoutDialog dialog = menu().setTitle(title).setView(body)
                .setPositiveButton("Save", null)
                .setNegativeButton("Cancel", (view, which) -> {
                    if (cancel != null) cancel.run();
                }).create();

        dialog.getButton(RoutDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String name = input.getText().toString().trim();
            if (name.isEmpty()) {
                input.setError("Enter a name");
                return;
            }
            dialog.dismiss();
            accept.accept(name);
        });
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            dialog.getButton(RoutDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
        input.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
    }

    private void confirmSceneAction(String title, String action, Runnable confirmed) {
        menu().setTitle(title)
                .setPositiveButton(action, (view, which) -> confirmed.run())
                .setNegativeButton("Cancel", null).show();
    }

    private File pendingRecordings() { return new File(getFilesDir(), "recordings"); }

    private void chooseCapture() {
        if (recordingFinishing || resampling) return;
        if (video != null || wave != null) { stopRecording(); return; }
        menu().setTitle("Capture").setItems(new String[]{"Upper screen · MP4", "Both screens · MP4", "Stereo audio · WAV"},
                (dialog, which) -> {
                    recordingMode = RecordingMode.values()[which];
                    if (recordingMode == RecordingMode.WAVE) startWaveRecording(false);
                    else startVideo();
                }).setNegativeButton("Cancel", null).show();
    }

    private void refreshVideoButtons() {
        if (captureTakeButton == null) return;
        boolean active = video != null || wave != null;
        captureTakeButton.setEnabled(!recordingFinishing && !resampling);
        resampleButton.setEnabled(!recordingFinishing && (!active || resampling));
        setText(captureTakeButton, recordingFinishing && !resampling ? "Saving…" : active && !resampling ? "Stop take" : "Capture");
        setText(resampleButton, recordingFinishing && resampling ? "Saving…" : resampling ? "Stop resample" : "Resample");
    }

    private File recordingFile(String extension) {
        String timestamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss-SSS", Locale.US).format(new Date());
        return new File(pendingRecordings(), "SLAB-" + timestamp + "." + extension);
    }

    private void startWaveRecording(boolean sample) {
        if (wave != null || video != null || recordingFinishing) return;
        boolean percussion = chainCursor != null && chainHasInternalSound;
        for (GestureEngine bank : banks) percussion |= internalSound(bank);
        if (!percussion) {
            toast("Enable an internal instrument to record SLAB audio");
            return;
        }
        percussionAudio.open(getSystemService(AudioManager.class));
        String tree = linkedTree();
        if (sample && tree == null) {
            chooseBackupFolder();
            return;
        }
        wave = percussionAudio.record(recordingFile("wav"), (file, error) -> finishRecording(file, error, tree, true, sample));
        resampling = sample && wave != null;
        if (wave != null) recordingMode = RecordingMode.WAVE;
        if (wave == null) toast("SLAB audio is unavailable");
        refreshVideoButtons();
    }

    private void startVideo() {
        if (video != null || wave != null || recordingFinishing) return;
        boolean both = recordingMode == RecordingMode.BOTH;
        Window upper = getWindow();
        Window lower = both && thorPresentation != null ? thorPresentation.getWindow() : null;
        if (both && lower == null) {
            toast("Open the lower screen to record both screens");
            return;
        }
        Rect upperBounds = videoBounds(upper);
        Rect lowerBounds = lower == null ? null : videoBounds(lower);
        if (upperBounds.isEmpty() || lowerBounds != null && lowerBounds.isEmpty()) {
            toast("Wait for the screens to finish opening");
            return;
        }
        RoutScreenVideo.Source source = new RoutScreenVideo.Source(
                upper, upperBounds, lower, lowerBounds, controller.capture);
        String tree = linkedTree();
        video = new RoutVideo(source, recordingFile("mp4"), (file, error) -> finishRecording(file, error, tree, false, false));
        refreshVideoButtons();
    }

    private static Rect videoBounds(Window window) {
        View decor = window.getDecorView();
        return new Rect(0, 0, decor.getWidth(), decor.getHeight());
    }

    private void stopRecording() {
        if (video == null && wave == null) return;
        recordingFinishing = true;
        if (video != null) video.stop();
        else wave.stop();
        refreshVideoButtons();
    }

    private void finishRecording(File file, Exception error, String tree, boolean audio, boolean sample) {
        String type = audio ? "WAV" : "Video";
        String message;
        if (error != null) Log.w(TAG, type + " recording stopped", error);
        if (file == null) message = error == null ? "No " + (audio ? "audio" : "video") + " frames recorded"
                : "Could not save the " + type;
        else if (tree == null) message = type + " ready in Web transfer";
        else {
            try (InputStream input = new FileInputStream(file)) {
                RoutDocuments folder = RoutDocuments.open(getContentResolver(), Uri.parse(tree));
                String name = sample ? folder.receiveSample(file.getName(), "Resamples", file.length(), input)
                        : folder.receive(file.getName(), file.length(), input, true);
                if (!file.delete()) Log.w(TAG, "Could not clear the saved take from pending recordings");
                message = "Saved " + name;
            } catch (IOException | RuntimeException failure) {
                Log.w(TAG, "Could not copy the recording to Documents", failure);
                message = type + " ready in Web transfer. Check the SLAB folder to save future takes.";
            }
        }
        String result = error != null && file != null ? "Recording stopped early. " + message : message;
        handler.post(() -> {
            video = null;
            percussionAudio.releaseRecording(wave);
            wave = null;
            resampling = false;
            recordingFinishing = false;
            if (isDestroyed() || isFinishing()) return;
            if (audio && started) syncPercussionAudio();
            refreshVideoButtons();
            if (started) toast(result);
        });
    }

    private String linkedTree() { return getPreferences(MODE_PRIVATE).getString(PROJECT_TREE, null); }

    private com.s3g.finder.UsbShare usbShare;
    private boolean linkForUsb;

    private void stopUsbShare() {
        if (usbShare != null) { usbShare.close(); usbShare = null; }
    }

    private void showUsbShare() {
        String root = getPreferences(MODE_PRIVATE).getString(PROJECT_FOLDER, null);
        if (root == null) { chooseBackupFolderForUsb(); return; }
        try {
            if (usbShare == null) usbShare = new com.s3g.finder.UsbShare(this, Uri.parse(root), "SLAB");
        } catch (IOException problem) { toast("USB share: " + problem.getMessage()); return; }
        menu().setTitle("USB Finder")
                .setMessage("On your Mac, open Mount SLAB.command. Eject s3g SLAB in Finder when finished.")
                .setPositiveButton("Done", null)
                .setNegativeButton("Stop sharing", (d, w) -> stopUsbShare()).show();
    }

    private void chooseBackupFolderForUsb() {
        chooseBackupFolder();
        linkForUsb = true;
    }

    private void showWebOptions() {
        if (webShare != null) { showWebAddress(); return; }
        if (!webStarting) startWebShare();
    }

    private void startWebShare() {
        String tree = linkedTree();
        int request = ++webRequest;
        webStarting = true;
        SCENE_FILES.execute(() -> {
            RoutWebShare opened = null;
            String error = null;
            try {
                InetAddress address = wifiAddress();
                RoutDocuments folder = tree == null ? null : RoutDocuments.open(getContentResolver(), Uri.parse(tree));
                opened = new RoutWebShare(getAssets()::open, address, RoutWebShare.PORT,
                        new RoutTransferLibrary(getContentResolver(), folder, pendingRecordings()));
            } catch (IOException | RuntimeException failure) {
                Log.w(TAG, "Web transfer could not start", failure);
                error = failure.getMessage();
            }
            RoutWebShare server = opened;
            String issue = error;
            handler.post(() -> {
                if (request != webRequest || !started || isFinishing()) {
                    if (server != null) server.close();
                    return;
                }
                webStarting = false;
                webShare = server;
                if (server == null) toast(issue == null ? "Could not start Web transfer" : issue);
                else showWebAddress();
            });
        });
    }

    private InetAddress wifiAddress() throws IOException {
        ConnectivityManager manager = getSystemService(ConnectivityManager.class);
        if (manager != null) {
            for (Network network : manager.getAllNetworks()) {
                NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                if (capabilities == null || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue;
                LinkProperties properties = manager.getLinkProperties(network);
                if (properties == null) continue;
                for (LinkAddress link : properties.getLinkAddresses()) {
                    InetAddress address = link.getAddress();
                    if (address instanceof Inet4Address && !address.isLinkLocalAddress() && !address.isLoopbackAddress())
                        return address;
                }
            }
        }
        throw new IOException("Connect the Thor to Wi-Fi first");
    }

    private void showWebAddress() {
        webDialog = menu().setTitle("Wi-Fi file sharing")
                .setMessage(webShare.url() + "\n\nPairing code    " + webShare.code)
                .setPositiveButton("Done", null)
                .setNegativeButton("Stop sharing", (view, which) -> stopWebShare()).show();
        webDialog.setOnDismissListener(view -> webDialog = null);
    }

    private void stopWebShare() {
        webRequest++;
        webStarting = false;
        if (webShare != null) {
            webShare.close();
            webShare = null;
        }
        if (webDialog != null) webDialog.dismiss();
    }

    private void showProjectOptions() {
        boolean linked = getPreferences(MODE_PRIVATE).contains(PROJECT_TREE);
        String[] options = {"Back up project", "Restore project", linked ? "Change backup folder" : "Choose backup folder"};
        menu().setTitle("SLAB project")
                .setItems(options, (view, which) -> {
                    if (which == 0 && linked) backupProject();
                    else if (which == 1) chooseProject();
                    else chooseBackupFolder();
                })
                .setNegativeButton("Back", (view, which) -> showScenes()).show();
    }

    private void chooseBackupFolder() {
        linkForUsb = false;
        menu().setTitle("SLAB folder")
                .setMessage("Choose Documents in Android Files. SLAB uses your existing instrument folder or creates s3g SLAB for projects and recordings. WAV uploads go in its Samples folder.")
                .setPositiveButton("Choose folder", (view, which) -> {
                    openFiles(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                                    .addFlags(FOLDER_ACCESS | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                                            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION),
                            RoutDocuments.DOCUMENTS, CHOOSE_ROUT_FOLDER);
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void chooseProject() {
        String linked = getPreferences(MODE_PRIVATE).getString(PROJECT_FOLDER, null);
        Uri start = linked == null ? RoutDocuments.DOCUMENTS : Uri.parse(linked);
        openFiles(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), start, OPEN_ROUT_PROJECT);
    }

    private void openFiles(Intent intent, Uri initial, int request) {
        if (Build.VERSION.SDK_INT >= 26) intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, initial);
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException unavailable) {
            toast("Android Files is unavailable");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == OPEN_IMPULSE) {
            TransformEditor target = impulsePicker;
            impulsePicker = null;
            if (result == RESULT_OK && data != null && data.getData() != null && target != null && target.current())
                target.loadIr(data.getData());
            return;
        }
        if (result != RESULT_OK || data == null) return;
        if (request == OPEN_MATERIAL) {
            List<Uri> files = selectedWavs(data);
            if (!files.isEmpty()) importMaterial(files, false);
            return;
        }
        Uri uri = data.getData();
        if (uri == null) return;
        if (request == OPEN_MATERIAL_FOLDER) {
            importMaterial(Collections.singletonList(uri), true);
        } else if (request == CHOOSE_ROUT_FOLDER) {
            boolean forUsb = linkForUsb;
            linkForUsb = false;
            if ((data.getFlags() & FOLDER_ACCESS) != FOLDER_ACCESS) {
                toast("Choose a folder SLAB can read and write");
                return;
            }
            runSceneWork("Could not set up the SLAB backup folder", () -> {
                RoutDocuments documents = RoutDocuments.open(getContentResolver(), uri);
                Uri samples = documents.samples();
                getContentResolver().takePersistableUriPermission(uri, FOLDER_ACCESS);
                String previous = getPreferences(MODE_PRIVATE).getString(PROJECT_TREE, null);
                getPreferences(MODE_PRIVATE).edit().putString(PROJECT_TREE, uri.toString())
                        .putString(PROJECT_FOLDER, documents.root.toString())
                        .putString(SAMPLE_FOLDER, samples.toString()).apply();
                if (previous != null && !previous.equals(uri.toString())) {
                    try {
                        getContentResolver().releasePersistableUriPermission(Uri.parse(previous), FOLDER_ACCESS);
                    } catch (SecurityException unavailable) {
                        Log.w(TAG, "Previous backup folder grant was already unavailable", unavailable);
                    }
                }
                return documents;
            }, ignored -> {
                toast("SLAB folder ready");
                stopUsbShare();
                stopWebShare();
                if (forUsb) showUsbShare(); else showProjectOptions();
            });
        } else if (request == OPEN_ROUT_PROJECT) {
            menu().setTitle("Restore SLAB project?")
                    .setMessage("Restoring adds the saved scenes to your library and opens the backup’s working lanes and MIDI settings.")
                    .setPositiveButton("Restore", (view, which) -> restoreProject(uri))
                    .setNegativeButton("Cancel", null).show();

        }
    }

    private void backupProject() {
        String tree = getPreferences(MODE_PRIVATE).getString(PROJECT_TREE, null);
        if (tree == null) {
            chooseBackupFolder();
            return;
        }
        GestureScenes.Scene working = snapshotScene();
        GestureMidiMap routing = midiMap;
        boolean spatial = analysisEnabled;
        List<RoutModulation.Mapping> midiLearn = learnedMappings;
        String timestamp = new SimpleDateFormat("yyyy-MM-dd_HHmmss-SSS", Locale.US).format(new Date());
        String name = "SLAB-" + timestamp + RoutSceneLibrary.PROJECT_EXTENSION;
        runSceneWork("Backup failed. Check the folder in Android Files and try again.", () -> {
            File staged = File.createTempFile("rout-project-", ".tmp", getCacheDir());
            try {
                scenes.exportProject(staged, working, routing, spatial, midiLearn);
                RoutDocuments.open(getContentResolver(), Uri.parse(tree)).writeBackup(staged, name);
                return name;
            } finally {
                staged.delete();
            }
        }, saved -> toast("Saved " + saved));
    }

    private void restoreProject(Uri uri) {
        runSceneWork("Could not restore this SLAB project", () -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("Cannot read this backup");
                return scenes.importProject(in);
            }
        }, project -> {
            updateMidiRouting(project.midi, project.spatialMidi);
            persistLearnedMappings(project.midiLearn);
            getPreferences(MODE_PRIVATE).edit().putInt("zFullScalePx", project.working.zRange)
                    .putBoolean("spatialMidi", analysisEnabled).putBoolean("midiPaired", midiMap.paired)
                    .putString("midiCc7", midiMap.preference()).apply();
            clearChain();
            rememberUndo();
            restoreScene(project.working, SystemClock.uptimeMillis(), false);
            setCurrentScene(null);
            refreshSceneLibrary(false);
            toast("Restored " + project.scenes + " scenes and " + project.chains + " chains");
        });
    }

    void scheduleWorkingSession() {
        if (!thorBuild() || !started || chainCursor != null) return;
        handler.removeCallbacks(workingCheckpoint);
        handler.postDelayed(workingCheckpoint, 850);
    }

    private void saveWorkingSession() {
        handler.removeCallbacks(workingCheckpoint);
        if (!thorBuild() || !started) return;
        RoutSceneLibrary.Working working = new RoutSceneLibrary.Working(
                snapshotScene(), currentScene, selection, selectedPad);
        pendingWorking = working;
        SCENE_FILES.execute(() -> {
            try {
                scenes.writeWorking(working);
                handler.post(() -> {
                    if (pendingWorking == working) pendingWorking = null;
                });
            } catch (IOException | RuntimeException error) {
                Log.e(TAG, "Could not save the working session", error);
            }
        });
    }

    private void recoverWorkingSession() {
        try {
            RoutSceneLibrary.Working working = pendingWorking == null ? scenes.readWorking() : pendingWorking;
            if (working == null) return;
            restoreScene(working.scene, SystemClock.uptimeMillis(), false, false);
            selection = bankSelections[activeBank] = working.path;
            selectedPad = bankPads[activeBank] = working.node;
            setCurrentScene(working.entry);
            updateAfterLoopEdit(SystemClock.uptimeMillis());
        } catch (IOException error) {
            Log.w(TAG, "Could not recover the working session", error);
        }
    }

    private GestureScenes.Scene snapshotBank(GestureEngine bank) {
        return new GestureScenes.Scene(bank.snapshot(), zFullScale,
                bank.snapshotGroupMotions(), bank.snapshotGroupBlends(), bank.percussion, bank.synth,
                bank.modulation, bank.bankMuted);
    }

    private GestureScenes.Scene snapshotScene() {
        GestureScenes.Scene[] saved = new GestureScenes.Scene[banks.length];
        for (int i = 0; i < banks.length; i++) saved[i] = snapshotBank(banks[i]);
        return GestureScenes.Scene.withBanks(saved, activeBank, tempoClock.bpm, masterLevel, percEffects).withPhrase(scenePhrase);
    }

    private void loadScene(GestureScenes.Scene scene) {
        clearChain();
        rememberUndo();
        boolean play = !pathTransportPaused || GestureEngine.anyPathPlaying(banks);
        restoreScene(scene, SystemClock.uptimeMillis(), true, play);
    }

    private void restoreScene(GestureScenes.Scene scene, long now, boolean keepClock) {
        restoreScene(scene, now, keepClock, true);
    }

    private void restoreScene(GestureScenes.Scene scene, long now, boolean keepClock, boolean play) {
        recordingClip = false;
        if (engine.capturingSynthKeys()) capture = false;
        scenePhrase = scene.phrase;
        cancelBankTouch(now, keepClock);
        for (int index = 0; index < banks.length; index++) {
            banks[index].pause(now);
            releaseBankNotes(index);
        }
        flushMidi(now);
        if (!keepClock) {
            tempoClock.reset(now, scene.bpm);
            masterLevel = scene.master;
            percussionAudio.setMaster(masterLevel);
            getPreferences(MODE_PRIVATE).edit().putInt("globalBpm", tempoClock.bpm)
                    .putInt("percMaster", masterLevel).apply();
        }
        percussionAudio.tapeBrake = false;
        percEffects = scene.effects;
        updatePercussionEffects();
        for (int i = 0; i < banks.length; i++) {
            GestureScenes.Scene saved = scene.bank(i);
            GestureEngine bank = banks[i];
            if (bank.percussion != null) bank.percussion.kitGeneration.cancel();
            bank.percussion = thorBuild() && saved != null && saved.percussion != null
                    ? saved.percussion.copy() : null;
            bank.synth = saved != null && saved.synth != null ? saved.synth.copy() : null;
            if (bank.synth != null) bank.synth.restartClip(now);
            setModulation(bank, thorBuild() && saved != null ? saved.modulation : RoutModulation.Config.DEFAULT);
            bank.setBankMuted(saved != null && saved.muted);
            if (saved == null) bank.clearRecordedLoops();
            else bank.load(saved.takes, saved.groupMotions, saved.groupBlends, now);
            if (!play) bank.pause(now);
        }
        syncPercussionAudio();
        surface.updateInstrumentAspect();
        pathTransportPaused = !play;
        zFullScale = scene.zRange;
        Arrays.fill(bankSelections, -1);
        Arrays.fill(laneEditorSelections, -1);
        Arrays.fill(bankPads, -1);
        if (thorBuild()) setBankPickerVisible(false);
        else setGrouping(false);
        showBank(thorBuild() ? scene.activeBank : 0);
        closePathBuilder();
        updateAfterLoopEdit(now);
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private void editLane(int index, boolean clear) {
        GestureEngine.Lane lane = engine.lanes[index];
        long now = SystemClock.uptimeMillis();
        if (lane.duration == 0) return;
        if (clear) {
            rememberUndo();
            engine.clear(lane);
            if (lane.duration == 0) {
                selection = index;
                touchReadout.setText(pathAddress(index)
                        + " deleted  ·  ready as a Path capture target");
            }
        } else {
            engine.toggle(lane, now);
        }
        updateAfterLoopEdit(now);
    }

    private void updateAfterLoopEdit(long now) {
        scheduleWorkingSession();
        flushMidi(now);
        refreshLanes();
        refreshEditor();
        invalidateSurface();
        nextFrame();
    }

    private void refreshLanes() {
        boolean hasLoops = false;
        for (int i = 0; i < laneButtons.length; i++) {
            GestureEngine.Lane lane = engine.lanes[i];
            hasLoops |= lane.duration > 0;
            Button control = laneButtons[i];
            String state;
            if (lane.capturing || lane.recordedKeys != null && !lane.recordedKeys.isEmpty()) state = "●  Rec";
            else if (lane.pointer >= 0) state = "Live";
            else if (lane.duration == 0) state = selection == i && fieldMode() ? "Target" : "Empty";
            else state = String.format(Locale.US, "%s  %.1fs",
                    lane.playing ? "Ⅱ" : lane.transportHeld ? "Held" : "▶", lane.duration * .001f);
            control.setText(state);
            control.setEnabled(lane.duration > 0);
            control.setTextColor(laneColors[i]);
            setButtonFill(control, lane.playing || lane.duration == 0 && selection == i && fieldMode()
                    ? TRANSPORT_ACTIVE : SURFACE);
            control.setContentDescription("Gesture " + (i + 1) + ", " + state
                    + (lane.duration > 0 ? ", tap to play or pause, hold to delete lane" : ""));
            String laneAction;
            if (thorBuild() && activeThorPage == THOR_CREATE) {
                laneAction = ", tap to target for generation";
            } else if (grouping && (thorBuild() || fieldMode())) {
                if (lane.duration == 0) laneAction = "";
                else if (lane.group == engine.activeGroup) laneAction = ", tap to unassign";
                else laneAction = ", tap to assign to " + groupName(engine.activeGroup);
            } else if (lane.duration == 0) {
                laneAction = fieldMode() ? ", tap to target for Path capture" : "";
            } else if (ringsMode) laneAction = ", tap to select and edit ring";
            else if (spaceMode) laneAction = ", tap to highlight and edit trajectory";
            else laneAction = ", tap to edit, hold for takeover";
            laneTiles[i].setContentDescription("Lane " + (i + 1) + ", " + state
                    + (lane.group == GestureEngine.NO_GROUP ? "" : ", " + groupName(lane.group))
                    + laneAction);
            laneTiles[i].invalidate();
        }
        clearAllButton.setEnabled(hasLoops);
        clearAllButton.setTextColor(hasLoops ? RECORD : MUTED);
        clearAllButton.setAlpha(hasLoops ? 1f : .5f);
        if (groupButton != null) groupButton.setEnabled(hasLoops || grouping);
    }

    private void tuneSettings() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(8), 0, 0);
        TextView summary = label("", 15, INK);
        SeekBar scale = new RoutSlider(this);
        scale.setMax(112);
        scale.setProgress(zFullScale - 8);
        summary.setText("Full scale at " + zFullScale + " contact pixels");
        scale.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                summary.setText("Full scale at " + (value + 8) + " contact pixels");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        content.addView(summary);
        content.addView(scale);
        CheckBox helpers = new CheckBox(this);
        PanelStyle.menuToggle(helpers, thorBuild());
        helpers.setText("Helper text");
        helpers.setChecked(showHelpers);
        content.addView(helpers, new LinearLayout.LayoutParams(-1, dp(44)));
        CheckBox spatialMidi = new CheckBox(this);
        PanelStyle.menuToggle(spatialMidi, thorBuild());
        spatialMidi.setText(thorBuild() ? "Spatial MIDI  /  EVEN CH" : "Spatial MIDI  /  CH 2");
        spatialMidi.setChecked(analysisEnabled);
        content.addView(spatialMidi, new LinearLayout.LayoutParams(-1, dp(44)));
        CheckBox paired = new CheckBox(this);
        PanelStyle.menuToggle(paired, thorBuild());
        paired.setText("14-bit CC");
        paired.setChecked(midiMap.paired);
        content.addView(paired, new LinearLayout.LayoutParams(-1, dp(44)));
        int[] assignments = midiMap.standardCopy();
        TextView format = label("", 12, MUTED);
        format.setText(formatDescription(paired.isChecked()));
        paired.setOnCheckedChangeListener((button, checked) -> format.setText(formatDescription(checked)));
        content.addView(format);
        Button editCc = button("CC assignments");
        PanelStyle.menuButton(editCc, thorBuild(), false);
        editCc.setOnClickListener(view -> new CcEditor(paired.isChecked(), assignments).show());
        LinearLayout.LayoutParams ccLayout = new LinearLayout.LayoutParams(-1, dp(48));
        ccLayout.topMargin = dp(10);
        content.addView(editCc, ccLayout);
        if (engine.percussionMode()) {
            Button percMidi = button("PERC MIDI NOTES");
            PanelStyle.menuButton(percMidi, thorBuild(), false);
            percMidi.setOnClickListener(view -> editPercMidi());
            content.addView(percMidi, new LinearLayout.LayoutParams(-1, dp(48)));
        }
        menu()
                .setTitle("Settings")
                .setView(scrollSettings(content))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Apply", (confirmation, which) -> {
                    showHelpers = helpers.isChecked();
                    applyHelperVisibility();
                    zFullScale = scale.getProgress() + 8;
                    analysisEnabled = spatialMidi.isChecked();
                    GestureMidiMap updated = new GestureMidiMap(paired.isChecked(), assignments);
                    updateMidiRouting(updated, analysisEnabled);
                    getPreferences(MODE_PRIVATE).edit().putInt("zFullScalePx", zFullScale)
                            .putBoolean("showHelpers", showHelpers)
                            .putBoolean("spatialMidi", analysisEnabled)
                            .putBoolean("midiPaired", midiMap.paired)
                            .putString("midiCc7", midiMap.preference()).apply();
                    showMidiConnection();
                    flushMidi(SystemClock.uptimeMillis());
                })
                .show();
    }

    private void editPercMidi() {
        int bank = activeBank;
        RoutPercussion kit = engine.percussion;
        RoutPercussion draft = kit.copy();
        LinearLayout content = controlPanel(LinearLayout.VERTICAL);
        for (int pad = 0; pad < RoutPercussion.PADS; pad++) {
            int node = pad;
            Button assignment = button(percNoteLabel(draft, node));
            PanelStyle.menuButton(assignment, thorBuild(), false);
            assignment.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            assignment.setOnClickListener(view -> choosePercNote(draft, node, assignment));
            addPanelBelow(content, assignment, -1);
        }
        menu().setTitle("PERC MIDI NOTES  /  BANK " + RoutPercussion.bankName(bank) + "  /  CH " + (2 * bank + 1))
                .setView(scrollSettings(content)).setNegativeButton("Cancel", null)
                .setPositiveButton("Apply", (dialog, which) -> {
                    if (banks[bank].percussion != kit
                            || Arrays.equals(kit.midiNotes, draft.midiNotes)) return;
                    rememberUndo();
                    releaseBankNotes(bank);
                    kit.kitGeneration.cancel();
                    System.arraycopy(draft.midiNotes, 0, kit.midiNotes, 0, RoutPercussion.PADS);
                }).show();
    }

    private void choosePercNote(RoutPercussion draft, int node, Button assignment) {
        String[] choices = new String[129];
        RoutPercussion auto = draft.copy();
        auto.midiNotes[node] = RoutPercussion.AUTO_GM;
        choices[0] = "AUTO GM  /  " + RoutPercussion.gmName(auto.note(node));
        for (int note = 0; note < 128; note++) choices[note + 1] = RoutPercussion.gmName(note);
        menu().setTitle(nodeAddress(node) + "  /  MIDI NOTE")
                .setSingleChoiceItems(choices, draft.midiNotes[node] + 1, (dialog, value) -> {
                    draft.midiNotes[node] = value - 1;
                    setText(assignment, percNoteLabel(draft, node));
                }).setNegativeButton("Cancel", null).show();
    }

    private String percNoteLabel(RoutPercussion kit, int pad) {
        String setting = kit.midiNotes[pad] == RoutPercussion.AUTO_GM ? "AUTO  /  " : "";
        return nodeAddress(pad) + "  /  " + setting + RoutPercussion.gmName(kit.note(pad));
    }

    private void applyHelperVisibility() {
        if (touchReadout != null) touchReadout.setVisibility(showHelpers ? View.VISIBLE : View.INVISIBLE);
        if (rings != null) rings.setHelp(showHelpers);
        if (space != null) space.setHelp(showHelpers);
        if (surface != null) surface.invalidate();
    }

    private static String formatDescription(boolean paired) {
        return paired ? "14-bit · Automatic pairs (MSB + 32)"
                : "7-bit · One CC per control";
    }

    private ScrollView scrollSettings(LinearLayout content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(content);
        return scroll;
    }

    private final class CcEditor {
        private final boolean paired;
        private final int[] settingsDraft;
        private final int[] editing;
        private final GestureMidiMap automatic;
        private final Runnable applied;
        private final TextView[] values = new TextView[GestureMidiMap.SIGNALS];
        private final Button[] laneSelectors = new Button[GestureEngine.LANES];
        private TextView help;
        private int lane;

        CcEditor(boolean paired, int[] settingsDraft) { this(paired, settingsDraft, null); }

        CcEditor(boolean paired, int[] settingsDraft, Runnable applied) {
            this.paired = paired;
            this.settingsDraft = settingsDraft;
            this.applied = applied;
            lane = applied == null ? 0 : Math.max(0, selection);
            editing = settingsDraft.clone();
            automatic = paired ? new GestureMidiMap(true, editing) : null;
        }

        void show() {
            LinearLayout content = new LinearLayout(GestureActivity.this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(0, dp(8), 0, 0);
            content.setFocusableInTouchMode(true);
            LinearLayout selectors = new LinearLayout(GestureActivity.this);
            for (int i = 0; i < laneSelectors.length; i++) {
                int index = i;
                Button selector = button(Integer.toString(i + 1));
                selector.setContentDescription("Map lane " + (i + 1));
                selector.setOnClickListener(view -> {
                    if (index == lane || !readLane()) return;
                    lane = index;
                    renderLane();
                });
                LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(42), 1);
                if (i > 0) size.leftMargin = dp(3);
                selectors.addView(selector, size);
                laneSelectors[i] = selector;
            }
            content.addView(selectors);
            help = label("", 12, MUTED);
            help.setPadding(0, dp(8), 0, dp(4));
            content.addView(help);
            for (int i = 0; i < values.length; i += 2) {
                LinearLayout row = new LinearLayout(GestureActivity.this);
                addField(row, i);
                if (i + 1 < values.length) addField(row, i + 1);
                content.addView(row);
            }

            RoutDialog.Builder builder = menu()
                    .setTitle(paired ? "Automatic 14-bit CCs" : "Edit 7-bit CCs")
                    .setView(scrollSettings(content)).setPositiveButton("Done", null);
            if (!paired) builder.setNegativeButton("Cancel", null).setNeutralButton("Defaults", null);
            RoutDialog dialog = builder.show();

            renderLane();
            content.requestFocus();
            Window window = dialog.getWindow();
            if (window != null) window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            if (!paired) {
                dialog.getButton(RoutDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                    System.arraycopy(GestureMidiMap.defaults(), 0, editing, 0, editing.length);
                    renderLane();
                });
            }
            dialog.getButton(RoutDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (!readLane()) return;
                String problem = GestureMidiMap.validate(editing);
                if (problem != null) {
                    help.setText(problem);
                    help.setTextColor(RECORD);
                    return;
                }
                System.arraycopy(editing, 0, settingsDraft, 0, editing.length);
                dialog.dismiss();
                if (!paired && applied != null) applied.run();
            });
        }

        private void addField(LinearLayout row, int signal) {
            String name = GestureMidiMap.signalName(signal);
            LinearLayout group = new LinearLayout(GestureActivity.this);
            group.setOrientation(LinearLayout.VERTICAL);
            group.setPadding(dp(4), dp(3), dp(4), 0);
            group.addView(label(name, 12, MUTED));
            if (paired) {
                TextView value = label("", 15, INK);
                PanelStyle.menuText(value, thorBuild(), false);
                values[signal] = value;
            } else {
                EditText input = new EditText(GestureActivity.this);
                input.setSingleLine(true);
                input.setInputType(InputType.TYPE_CLASS_NUMBER);
                PanelStyle.menuInput(input, thorBuild());
                input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(3)});
                input.setHint("Off");
                values[signal] = input;
            }
            values[signal].setContentDescription(name + " CC");
            group.addView(values[signal], new LinearLayout.LayoutParams(-1, -2));
            row.addView(group, new LinearLayout.LayoutParams(0, -2, 1));
        }

        private void renderLane() {
            help.setTextColor(MUTED);
            help.setText(paired ? "MSB / LSB · Gate and Ready use one CC each"
                    : "CC 0–119 · Leave a field blank to turn it off");
            for (int i = 0; i < laneSelectors.length; i++) {
                setButtonFill(laneSelectors[i], i == lane ? TRANSPORT_ACTIVE : SURFACE);
                laneSelectors[i].setTextColor(i == lane ? laneColors[i] : INK);
                laneSelectors[i].setSelected(i == lane);
            }
            for (int signal = 0; signal < values.length; signal++) {
                if (paired) {
                    int msb = automatic.cc(lane, signal);
                    values[signal].setText(signal < GestureMidiMap.GATE
                            ? msb + " / " + (msb + GestureMidiMap.LSB_OFFSET) : Integer.toString(msb));
                } else {
                    int cc = editing[GestureMidiMap.index(lane, signal)];
                    EditText input = (EditText) values[signal];
                    input.setError(null);
                    input.setText(cc == GestureMidiMap.OFF ? "" : Integer.toString(cc));
                }
            }
        }

        private boolean readLane() {
            if (paired) return true;
            for (int signal = 0; signal < values.length; signal++) {
                EditText input = (EditText) values[signal];
                String text = input.getText().toString().trim();
                int cc = GestureMidiMap.OFF;
                if (!text.isEmpty()) {
                    try {
                        cc = Integer.parseInt(text);
                    } catch (NumberFormatException error) {
                        cc = GestureMidiMap.MAX_CC + 1;
                    }
                    if (cc < 0 || cc > GestureMidiMap.MAX_CC) {
                        input.setError("Use 0–119 or leave blank");
                        return false;
                    }
                }
                editing[GestureMidiMap.index(lane, signal)] = cc;
            }
            return true;
        }
    }

    private RoutDialog.Builder menu() { return new RoutDialog.Builder(this, thorBuild()); }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        if (thorBuild()) {
            view.setTypeface(PanelStyle.regular(this));
            view.setIncludeFontPadding(false);
        }
        view.setTextColor(!thorBuild() ? color : color == MUTED ? PanelStyle.DIM : color == INK ? PanelStyle.TEXT : color);
        return view;
    }

    private LinearLayout controlPanel(int orientation) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(orientation);
        if (thorBuild()) {
            panel.setPadding(0, dp(3), 0, dp(3));
            return panel;
        }
        GradientDrawable outline = new GradientDrawable();
        outline.setColor(CONTROL_PANEL);
        outline.setStroke(dp(1), SURFACE_EDGE);
        panel.setBackground(outline);
        int horizontal = dp(5);
        int vertical = dp(6);
        panel.setPadding(horizontal, vertical, horizontal, vertical);
        return panel;
    }

    private void addPanelBelow(LinearLayout parent, View panel, int width) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(width, -2);
        layout.topMargin = dp(thorBuild() ? 4 : CONTROL_PANEL_GAP_DP);
        parent.addView(panel, layout);
    }

    private void addPanelRule(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(PanelStyle.LINE);
        line.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private Button button(String text) {
        return button(text, false);
    }

    private Button button(String text, boolean centerCapitals) {
        Button view = centerCapitals ? new Button(this) {
            private final android.graphics.Rect cap = new android.graphics.Rect();

            @Override protected void onDraw(android.graphics.Canvas canvas) {
                // Center the visible capitals in the painted button, including after font autosizing.
                getPaint().getTextBounds("H", 0, 1, cap);
                int saved = canvas.save();
                canvas.translate(0, Math.round(getHeight() * .5f - getBaseline() - cap.exactCenterY()));
                super.onDraw(canvas);
                canvas.restoreToCount(saved);
            }
        } : new Button(this);
        view.setText(text);
        view.setTextSize(13);
        view.setTextColor(INK);
        view.setAllCaps(false);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setStateListAnimator(null);
        if (thorBuild()) PanelStyle.typography(view);
        setButtonFill(view, SURFACE);
        view.setPadding(dp(thorBuild() ? 4 : 9), dp(thorBuild() ? 1 : 0),
                dp(thorBuild() ? 4 : 9), dp(thorBuild() ? 1 : 0));
        return view;
    }

    private void setButtonFill(Button view, int color) {
        if (thorBuild()) {
            int ink = view.getCurrentTextColor();
            int background = color == SURFACE ? PanelStyle.PANEL : color == TRANSPORT_ACTIVE ? PanelStyle.ACTIVE_PANEL : color;
            PanelStyle.action(view, background, ink == INK ? PanelStyle.TEXT : ink);
            return;
        }
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),
                new ColorDrawable(color), null));
    }

    private void appendButton(LinearLayout parent, Button view) {
        LinearLayout.LayoutParams params = thorBuild()
                ? new LinearLayout.LayoutParams(0, dp(THOR_BUTTON_HEIGHT_DP), 1)
                : new LinearLayout.LayoutParams(-2, dp(48));
        if (!thorBuild() || parent.getChildCount() != 0) params.leftMargin = dp(thorBuild() ? 5 : 6);
        if (thorBuild()) {
            params.topMargin = dp(2);
            params.bottomMargin = dp(2);
        }
        parent.addView(view, params);
    }

    private void fixAutomationWidth(Button view, String title) {
        fixButtonWidth(view, title + " empty", "● " + title + " recording",
                "● " + title + " overdub", "Ⅱ " + title + " · 20.0s", "▶ " + title + " · 20.0s");
    }

    private void fixButtonWidth(Button view, String... labels) {
        if (thorBuild()) return;
        float textWidth = 0;
        for (String label : labels) textWidth = Math.max(textWidth, view.getPaint().measureText(label));
        view.setWidth((int) Math.ceil(textWidth) + view.getPaddingLeft() + view.getPaddingRight());
        view.setSingleLine();
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void reportAxes(MotionEvent event) {
        InputDevice device = event.getDevice();
        if (device == null || reportedDevice == device.getId()) return;
        reportedDevice = device.getId();
        StringBuilder axes = new StringBuilder(device.getName());
        for (InputDevice.MotionRange range : device.getMotionRanges()) {
            if (range.getSource() == event.getSource()) {
                axes.append(' ').append(MotionEvent.axisToString(range.getAxis()))
                        .append('=').append(range.getMin()).append("..").append(range.getMax());
            }
        }
        Log.i(TAG, "Touch axes: " + axes);
    }

    private float z(float major, float minor) {
        return GestureEngine.clamp((minor > 0f
                ? (float) Math.sqrt(major * minor) : major) / zFullScale);
    }

    private void readTouch(MotionEvent event, int index, float major, float minor, boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && now - lastReadout < 150) return;
        lastReadout = now;
        String value = String.format(Locale.US, "Z %.2f  ·  contact %.1f × %.1f px  ·  %d touch%s",
                z(major, minor), major, minor, event.getPointerCount(),
                event.getPointerCount() == 1 ? "" : "es");
        touchReadout.setText(value);
        Log.d(TAG, value + " pressure=" + event.getPressure(index)
                + " size=" + event.getSize(index));
    }

    private final class LaneTile extends View {
        private final int index;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        LaneTile(int index) {
            super(GestureActivity.this);
            this.index = index;
            setFocusable(true);
            setForeground(new RippleDrawable(ColorStateList.valueOf(0x22ffffff),
                    null, new ColorDrawable(0xffffffff)));
        }

        @Override public CharSequence getAccessibilityClassName() {
            return Button.class.getName();
        }

        @Override protected void onDraw(Canvas canvas) {
            GestureEngine.Lane lane = engine.lanes[index];
            int color = laneColors[index];
            int inset = dp(6);
            float left = inset, right = getWidth() - inset;
            float bottom = getHeight() - inset;
            float height = Math.max(1, bottom - dp(23));
            boolean thor = thorBuild();
            boolean groupMember = lane.group == engine.activeGroup;
            boolean selected = thor && grouping ? groupMember
                    : index == selection || grouping && fieldMode() && groupMember;
            if (thor) {
                paint.setColor(PanelStyle.PANEL);
                canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
                paint.setColor(selected ? color : PanelStyle.LINE);
                canvas.drawRect(0, 0, getWidth(), dp(selected ? 2 : 1), paint);
            } else {
                paint.setColor(selected ? color : SURFACE_EDGE);
                canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
                paint.setColor(SURFACE);
                canvas.drawRect(dp(1), dp(1), getWidth() - dp(1), getHeight() - dp(1), paint);
            }
            paint.setTypeface(thor ? PanelStyle.regular(getContext()) : Typeface.MONOSPACE);
            paint.setTextSize(dp(12));
            paint.setColor(color);
            canvas.drawText(RoutPercussion.pathName(index), left, dp(16), paint);
            if (takeoverLane == index || lane.overriding) {
                paint.setColor(RECORD);
                canvas.drawRect(right - dp(7), dp(7), right, dp(14), paint);
            } else if (thor && lane.group != GestureEngine.NO_GROUP) {
                String membership = groupName(lane.group);
                paint.setColor(grouping && groupMember ? PanelStyle.ACCENT : PanelStyle.DIM);
                canvas.drawText(membership, right - paint.measureText(membership), dp(16), paint);
            } else if (!thor && grouping && fieldMode() && groupMember) {
                canvas.drawRect(right - dp(7), dp(7), right, dp(14), paint);
            }
            paint.setStrokeWidth(dp(1));
            paint.setColor(thor ? PanelStyle.LINE : SURFACE_EDGE);
            canvas.drawLine(left, bottom, right, bottom, paint);
            if (lane.path.isEmpty()) return;
            if (lane.duration > 0) {
                paint.setColor(color);
                float previousY = 0;
                for (int step = 0; step <= 32; step++) {
                    float u = step / 32f;
                    float x = left + (right - left) * u;
                    float y = bottom - height * engine.loopSample(lane, u * lane.duration, 1f).z;
                    if (step > 0) canvas.drawLine(x - (right - left) / 32f, previousY, x, y, paint);
                    previousY = y;
                }
                paint.setColor(lane.playing ? INK : MUTED);
                float head = left + (right - left) * engine.playhead(lane);
                canvas.drawLine(head, dp(22), head, bottom, paint);
            }
        }
    }

    private final class SurfaceView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF field = new RectF();
        private final RoutPercussionField percussionField = new RoutPercussionField();
        private final RoutSynthField synthField = new RoutSynthField();
        private final SlabScreenOverlay screenOverlay = new SlabScreenOverlay();
        private SlabScreen screenGesture;
        private boolean screenChanged;
        private int screenFingers;
        private float grabX, grabY, grabAngle;
        private final SparseArray<RoutPercussion.Contact> drumTouches = new SparseArray<>();
        private int padPointer = -1, cellPointer = -1;
        private float padOffsetX, padOffsetY;
        private final Typeface mono = Typeface.MONOSPACE;
        private boolean dragging;
        private boolean transforming;
        private boolean transformingGroup;
        private boolean captureGroupEdit, groupTouchCancelled;
        private float groupX, groupY;
        private int previousPointerCount;
        private boolean recordingEdit;
        private GestureEngine.Lane editCaptureLane;
        private GestureAutomation editTrack;
        private float previousX, previousY, previousDistance, previousAngle;

        SurfaceView() {
            super(GestureActivity.this);
            setContentDescription("Shared multitouch gesture surface");
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            updateInstrumentAspect();
        }

        void updateInstrumentAspect() {
            if (getWidth() == 0 || getHeight() == 0) return;
            float aspect = (float) getWidth() / getHeight();
            for (GestureEngine bank : banks) {
                if (bank.percussion != null) bank.percussion.aspect = aspect;
                if (bank.synth != null) bank.synth.aspect = aspect;
            }
        }

        void cancelTouches(long time) {
            synthField.clearTouches();
            drumTouches.clear();
            endScreenGesture();
            padPointer = cellPointer = -1;
            for (GestureEngine.Lane lane : engine.lanes) {
                if (lane.pointer >= 0) engine.end(lane, time, lane.keyNote != RoutSynth.REST);
            }
            finishEditCapture(time, false);
            cancelGroupTouch(time);
            dragging = transforming = false;
        }

        void cancelGroupTouch(long time) {
            GestureGroupMotion motion = engine.activeGroupMotion();
            if (motion.recording()) {
                motion.finish(time, false);
                engine.updateGroupPlayback(time);
            }
            if (transformingGroup) {
                groupTouchCancelled = true;
                captureGroupEdit = false;
                dragging = false;
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            field.set(0, 0, getWidth(), getHeight());
            paint.setColor(SURFACE);
            canvas.drawRect(field, paint);
            long now = SystemClock.uptimeMillis();
            if (engine.percussionMode()) {
                percussionField.draw(canvas, engine.percussion, getWidth(), getHeight(),
                        getResources().getDisplayMetrics().density, padControls() ? selectedPad : -1, now);
            } else if (engine.synthMode()) {
                synthField.draw(canvas, engine, getWidth(), getHeight(),
                        getResources().getDisplayMetrics().density, PanelStyle.regular(getContext()),
                        editingSynthCells() ? selectedSynthCell : -1, percussionAudio, activeBank, laneColors);
                screenOverlay.draw(canvas, engine.synth.screen, getWidth(), getHeight(),
                        getResources().getDisplayMetrics().density, editingScreen,
                        -1);
            } else {
                paint.setColor(0xff36474a);
                int step = dp(20);
                for (int x = step; x < getWidth(); x += step) {
                    for (int y = step; y < getHeight(); y += step) {
                        canvas.drawCircle(x, y, dp(1) * .55f, paint);
                    }
                }
            }
            boolean plates = engine.synthMode();
            boolean hasGesture = false;
            for (int i = 0; i < engine.lanes.length; i++) {
                GestureEngine.Lane lane = engine.lanes[i];
                hasGesture |= lane.gate || lane.duration > 0;
                boolean editingLane = editingSelectedPath() && i == selection;
                if (plates && grouping) {
                    if (lane.group == engine.activeGroup) drawGroupMarker(canvas, lane);
                } else if (!plates || editingLane) {
                    drawPath(canvas, lane, laneColors[i], now, editingLane);
                }
                if (!plates) {
                    GestureEngine.Sample cursor = engine.visibleCursor(lane);
                    if (cursor != null) drawContact(canvas, cursor, lane.gate, i);
                }
            }
            if (creatingPath()) drawPathPoints(canvas);
            if (showHelpers && (movingScreen || creatingPath() || grouping || editingSelectedPath()
                    || !hasGesture && !engine.noteMode())) {
                paint.setTypeface(mono);
                paint.setTextAlign(Paint.Align.CENTER);
                paint.setColor(MUTED);
                paint.setTextSize(dp(15));
                if (movingScreen) {
                    canvas.drawText("Drag to move the sieve · twist with two fingers", getWidth() / 2f, dp(30), paint);
                } else if (creatingPath()) {
                    canvas.drawText(pathShape.hint + "  ·  " + pathPoints.size() + "/" + pathShape.max,
                            getWidth() / 2f, dp(30), paint);
                } else if (grouping) {
                    String hint = engine.groupSize() == 0 ? "Tap lane strips to group paths"
                            : capture && captureControls ? "Drag, pinch or twist to record the group"
                            : engine.groupSize() + " selected · drag, pinch or twist";
                    canvas.drawText(hint, getWidth() / 2f, dp(30), paint);
                } else if (editingSelectedPath()) {
                    canvas.drawText("Pinch and twist · 3 fingers for XY capture",
                            getWidth() / 2f, dp(30), paint);
                } else {
                    canvas.drawText(capture ? captureControls ? "Record Scale, Angle, or XY."
                            : "Draw a gesture. Lift to loop it."
                            : "Touch anywhere to play", getWidth() / 2f, getHeight() / 2f, paint);
                }
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1));
            paint.setColor(grouping ? INK : editingSelectedPath()
                    ? laneColors[selection] : capture ? RECORD : SURFACE_EDGE);
            field.inset(dp(1) * .5f, dp(1) * .5f);
            canvas.drawRect(field, paint);
            paint.setStyle(Paint.Style.FILL);
        }

        private void drawPathPoints(Canvas canvas) {
            int color = selection >= 0 ? laneColors[selection] : INK;
            paint.setColor(withAlpha(color, 165));
            paint.setStrokeWidth(dp(2));
            int count = pathPoints.size();
            int edges = count >= 3 ? count : count - 1;
            for (int i = 0; i < edges; i++) {
                GestureEngine.Sample from = pathPoints.get(i), to = pathPoints.get((i + 1) % count);
                canvas.drawLine(x(from), y(from), x(to), y(to), paint);
            }
            paint.setColor(color);
            for (GestureEngine.Sample point : pathPoints) {
                canvas.drawCircle(x(point), y(point), dp(3) + point.z * dp(6), paint);
            }
        }

        private void drawPath(Canvas canvas, GestureEngine.Lane lane, int color, long now,
                              boolean showOriginal) {
            ArrayList<GestureEngine.Sample> path = lane.path;
            boolean loop = lane.duration > 0;
            if (path.size() < 2) return;
            long idle = now - lane.lastContact;
            if (!lane.gate && lane.duration == 0 && idle >= 900) return;
            int segments = Math.min(96, path.size() - 1);
            GestureEngine.Sample a = path.get(0);
            GestureEngine.Sample shownA = loop ? engine.loopSample(lane, 0, 1f) : a;
            for (int index = 1; index <= segments; index++) {
                float u = (float) index / segments;
                GestureEngine.Sample b = path.get(index * (path.size() - 1) / segments);
                float position = lane.duration * u;
                GestureEngine.Sample shownB = loop ? engine.loopSample(lane, position, 1f) : b;
                if (showOriginal) {
                    paint.setColor(withAlpha(INK, 60));
                    paint.setStrokeWidth(dp(1));
                    canvas.drawLine(x(a), y(a), x(b), y(b), paint);
                }
                float strength = (shownA.z + shownB.z) * .5f;
                int alpha;
                if (loop) {
                    int age = Math.round(Math.abs(engine.playhead(lane) * lane.duration - position));
                    alpha = lane.playing && age >= 0 && age < 520
                            ? 80 + (520 - age) * 145 / 520 : showOriginal ? 120 : 47;
                    if (grouping && lane.group == engine.activeGroup) alpha = Math.max(alpha, 120);
                } else {
                    float fade = lane.gate ? 1f : GestureEngine.clamp(1f - idle / 900f);
                    alpha = Math.round(fade * (44f + 166f * u));
                }
                paint.setColor(withAlpha(color, alpha));
                paint.setStrokeWidth(dp(1) * (1.2f + 5f * strength));
                canvas.drawLine(x(shownA), y(shownA), x(shownB), y(shownB), paint);
                shownA = shownB;
                a = b;
            }
        }

        private void drawGroupMarker(Canvas canvas, GestureEngine.Lane lane) {
            GestureEngine.Sample at = engine.visibleCursor(lane);
            if (at == null) return;
            float radius = dp(7 + lane.index * 2), arm = dp(4);
            float cx = Math.max(radius, Math.min(getWidth() - radius, x(at)));
            float cy = Math.max(radius, Math.min(getHeight() - radius, y(at)));
            paint.setColor(withAlpha(laneColors[lane.index], lane.gate ? 238 : 174));
            paint.setStrokeWidth(dp(1.25f));
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    float x = cx + sx * radius, y = cy + sy * radius;
                    canvas.drawLine(x, y, x - sx * arm, y, paint);
                    canvas.drawLine(x, y, x, y - sy * arm, paint);
                }
            }
        }

        private void drawContact(Canvas canvas, GestureEngine.Sample point, boolean gate, int index) {
            int color = laneColors[index];
            float radius = gate ? dp(4) + point.z * dp(6) : dp(4);
            float x = Math.max(radius, Math.min(getWidth() - radius, x(point)));
            float y = Math.max(radius, Math.min(getHeight() - radius, y(point)));
            if (gate) {
                paint.setColor(withAlpha(color, 55));
                canvas.drawCircle(x, y, dp(10) + point.z * dp(15), paint);
                paint.setColor(color);
                canvas.drawCircle(x, y, radius, paint);
            } else {
                paint.setColor(withAlpha(color, 190));
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(1.5f));
                canvas.drawCircle(x, y, radius, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            paint.setTypeface(mono);
            paint.setTextSize(dp(11));
            paint.setTextAlign(Paint.Align.CENTER);
            float labelY = y - radius - dp(8);
            if (labelY < dp(11)) labelY = y + radius + dp(15);
            canvas.drawText(RoutPercussion.pathName(index), x, labelY, paint);
        }

        private int withAlpha(int color, int alpha) {
            return (alpha << 24) | (color & 0x00ffffff);
        }

        private float x(GestureEngine.Sample point) { return point.x * getWidth(); }
        private float y(GestureEngine.Sample point) { return (1f - point.y) * getHeight(); }
        private float normalizedX(float x) { return GestureEngine.clamp(x / getWidth()); }
        private float normalizedY(float y) { return GestureEngine.clamp(1f - y / getHeight()); }

        @Override public boolean onTouchEvent(MotionEvent event) {
            int index = event.getActionIndex();
            int action = event.getActionMasked();
            long now = SystemClock.uptimeMillis();
            if (screenGesture != null || movingScreen && editingScreen && engine.synthMode()) {
                return moveScreen(event);
            }
            if (padControls()) return movePercussionPad(event);
            if (editingSynthCells()) return moveSynthCell(event);
            if (creatingPath()) {
                if (action == MotionEvent.ACTION_DOWN && pathPoints.size() < pathShape.max) {
                    pathPoints.add(new GestureEngine.Sample(0, normalizedX(event.getX(index)),
                            normalizedY(event.getY(index)), pathZ / 100f, 0, 0));
                    refreshPathBuilder();
                    invalidate();
                }
                return true;
            }
            boolean keyboard = engine.synthMode() && engine.synth.keyboard;
            if (action == MotionEvent.ACTION_DOWN) {
                transformingGroup = grouping;
                transforming = transformingGroup || editingSelectedPath();
                if (transforming || !keyboard && capture && !captureControls
                        && engine.freeLane() != null && takeoverLane < 0) {
                    rememberUndo();
                }
            }
            if (transforming) {
                return editPathTouch(event);
            }
            if (engine.synthMode()) synthField.touches(engine, event, getWidth(), getHeight());
            switch (action) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_POINTER_DOWN:
                    reportAxes(event);
                    float major = event.getTouchMajor(index);
                    float minor = event.getTouchMinor(index);
                    int pointer = event.getPointerId(index);
                    float x = normalizedX(event.getX(index));
                    float y = normalizedY(event.getY(index));
                    float contact = z(major, minor);
                    if (internalSound(engine)) percussionAudio.open(getSystemService(AudioManager.class));
                    if (engine.percussionMode()) {
                        RoutPercussion.Contact strike = new RoutPercussion.Contact();
                        drumTouches.put(pointer, strike);
                        strike.follow(engine.percussion, event.getEventTime(), x, y, contact,
                                -1, null, 0, true, strikeSinks[activeBank]);
                    }
                    GestureEngine.Lane added;
                    if (keyboard) {
                        takeoverLane = -1;
                        if (engine.synth.noteAt(x, y) == RoutSynth.REST) break;
                        boolean recording = capture && !captureControls;
                        if (recording && engine.freeLane() != null && !engine.capturingSynthKeys()) rememberUndo();
                        added = engine.beginSynthKey(selection, pointer, recording, event.getEventTime(), x, y, contact);
                        if (added == null && showHelpers) touchReadout.setText(recording
                                ? "Free a path to record notes" : "No key voice available");
                        else if (recording && added != null) {
                            selection = added.index;
                            if (thorBuild()) refreshSynthPage();
                        }
                    } else if (takeoverLane >= 0) {
                        int armed = takeoverLane;
                        takeoverLane = -1;
                        added = engine.beginTakeover(engine.lanes[armed], pointer,
                                event.getEventTime(), x, y, contact);
                    } else {
                        boolean recordingPath = capture && !captureControls;
                        GestureEngine.Lane target = recordingPath && selection >= 0
                                && engine.lanes[selection].duration == 0
                                && engine.lanes[selection].pointer < 0
                                ? engine.lanes[selection] : null;
                        added = target == null
                                ? engine.begin(pointer, recordingPath,
                                    event.getEventTime(), x, y, contact)
                                : engine.begin(target, pointer, true,
                                    event.getEventTime(), x, y, contact);
                        if (added != null && recordingPath) {
                            for (int laneIndex = 0; laneIndex < engine.lanes.length; laneIndex++) {
                                if (engine.lanes[laneIndex] == added) {
                                    selection = laneIndex;
                                    if (engine.synthMode() && thorBuild()) refreshSynthPage();
                                    break;
                                }
                            }
                        }
                    }
                    if (added != null) readTouch(event, index, major, minor, true);
                    else if (!keyboard && (!engine.percussionMode() || capture)) {
                        touchReadout.setText("All six lanes in use  ·  hold a loop to clear");
                    }
                    refreshLanes();
                    refreshEditor();
                    flushMidi(now);
                    break;
                case MotionEvent.ACTION_MOVE:
                    for (int history = 0; history < event.getHistorySize(); history++) {
                        updateTouches(event, history);
                    }
                    updateTouches(event, -1);
                    if (engine.synthMode()) updateSynthOutput(activeBank);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_POINTER_UP:
                    int liftedPointer = event.getPointerId(index);
                    RoutPercussion.Contact lifted = drumTouches.get(liftedPointer);
                    if (lifted != null) {
                        lifted.follow(engine.percussion, event.getEventTime(), normalizedX(event.getX(index)),
                                normalizedY(event.getY(index)), z(event.getTouchMajor(index), event.getTouchMinor(index)),
                                -1, null, 0, true, strikeSinks[activeBank]);
                        drumTouches.remove(liftedPointer);
                    }
                    GestureEngine.Lane lane = engine.laneForPointer(liftedPointer);
                    if (lane != null) {
                        engine.move(lane, event.getEventTime(), normalizedX(event.getX(index)),
                                normalizedY(event.getY(index)), lane.current.z);
                        engine.end(lane, event.getEventTime(), true);
                        refreshLanes();
                        refreshEditor();
                        flushMidi(now);
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    drumTouches.clear();
                    for (GestureEngine.Lane active : engine.lanes) {
                        if (active.pointer >= 0) engine.end(active, now, active.keyNote != RoutSynth.REST);
                    }
                    refreshLanes();
                    refreshEditor();
                    flushMidi(now);
                    break;
                default:
                    return false;
            }
            invalidate();
            nextFrame();
            return true;
        }

        private void endScreenGesture() {
            if (screenChanged) scheduleWorkingSession();
            screenChanged = false;
            screenGesture = null;
            screenFingers = 0;
        }

        private boolean moveScreen(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
                endScreenGesture();
                return true;
            }
            if (action == MotionEvent.ACTION_DOWN && editingScreen && movingScreen) {
                endScreenGesture();
                screenGesture = engine.synth.screen;
            }
            if (screenGesture == null || !editingScreen || !movingScreen || !engine.synthMode()
                    || screenGesture != engine.synth.screen) return true;
            int ignore = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
            int first = ignore == 0 ? 1 : 0;
            int second = first + 1;
            if (second == ignore) second++;
            boolean pair = second < event.getPointerCount();
            float x = normalizedX(event.getX(first)), y = normalizedY(event.getY(first));
            float aspect = engine.synth.aspect;
            float angle = 0;
            if (pair) {
                float x2 = normalizedX(event.getX(second)), y2 = normalizedY(event.getY(second));
                angle = (float) Math.atan2(y2-y, (x2-x)*aspect);
                x = (x+x2)*.5f;
                y = (y+y2)*.5f;
            }
            int fingers = pair ? 2 : 1;
            if (action == MotionEvent.ACTION_MOVE && screenFingers == fingers
                    && (x != grabX || y != grabY || angle != grabAngle)) {
                if (!screenChanged) rememberUndo();
                screenChanged = true;
                float turn = angle-grabAngle;
                float cos = (float)Math.cos(turn), sin = (float)Math.sin(turn);
                float dx = (screenGesture.centerX-grabX)*aspect, dy = screenGesture.centerY-grabY;
                screenGesture.place(x+(cos*dx-sin*dy)/aspect, y+sin*dx+cos*dy,
                        screenGesture.angle+(float)Math.toDegrees(turn));
                refreshScreenControls();
                invalidate();
                nextFrame();
            }
            screenFingers = fingers;
            grabX = x;
            grabY = y;
            grabAngle = angle;
            return true;
        }

        private boolean editPathTouch(MotionEvent event) {
            int action = event.getActionMasked();
            if (groupTouchCancelled && action != MotionEvent.ACTION_DOWN) return true;
            long time = event.getEventTime();
            GestureEngine.Lane lane = selectedLoop();
            if (action == MotionEvent.ACTION_DOWN) {
                groupTouchCancelled = false;
                recordingEdit = !transformingGroup && capture && captureControls;
                captureGroupEdit = transformingGroup && capture && captureControls;
                previousPointerCount = 0;
                if (transformingGroup) {
                    float[] center = engine.groupCenter();
                    groupX = center[0];
                    groupY = center[1];
                    if (captureGroupEdit && engine.groupSize() > 0) {
                        engine.activeGroupMotion().begin(groupX, groupY, time);
                        updateAutomationOutput(time);
                    }
                }
            }
            if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
                finishEditCapture(time, action == MotionEvent.ACTION_UP);
                if (captureGroupEdit) {
                    engine.activeGroupMotion().finish(time, action == MotionEvent.ACTION_UP);
                    engine.updateGroupPlayback(time);
                    updateAutomationOutput(time);
                }
                dragging = false;
                return true;
            }
            int lifted = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
            int count = 0;
            float x = 0, y = 0, distance = 0, angle = 0;
            for (int i = 0; i < event.getPointerCount() && count < 3; i++) {
                if (i == lifted) continue;
                float px = normalizedX(event.getX(i)), py = normalizedY(event.getY(i));
                if (count == 1) {
                    distance = (float) Math.hypot(px - x, py - y);
                    angle = (float) Math.atan2(py - y, px - x);
                }
                x += px;
                y += py;
                count++;
            }
            x /= count;
            y /= count;
            if (captureGroupEdit && previousPointerCount == 2 && count != 2) {
                engine.activeGroupMotion().releaseShape(time);
            }
            if (recordingEdit) {
                GestureAutomation track = null;
                if (lane != null && count >= 2) {
                    track = count >= 3 ? lane.translation : lane.controls;
                }
                if (track != editTrack || lane != editCaptureLane) {
                    finishEditCapture(time, lane != null && lane == editCaptureLane);
                }
                if (action == MotionEvent.ACTION_POINTER_DOWN && track != null
                        && editTrack == null && sliderLane != lane) {
                    editCaptureLane = lane;
                    editTrack = track;
                    track.begin(time, track.first, track.second);
                    nextFrame();
                }
            }
            if (dragging && action == MotionEvent.ACTION_MOVE) {
                boolean pinch = count == 2 && distance > .004f && previousDistance > .004f;
                float turn = pinch ? GestureEngine.angleDelta(angle - previousAngle) : 0f;
                float ratio = pinch ? distance / previousDistance : 1f;
                if (transformingGroup && grouping && engine.groupSize() > 0) {
                    float dx = x - previousX, dy = y - previousY;
                    if (captureGroupEdit) {
                        engine.activeGroupMotion().move(dx, dy, ratio, turn, time);
                        engine.updateGroupPlayback(time);
                    } else {
                        engine.transformGroup(groupX, groupY, dx, dy, ratio, turn, time);
                        groupX += dx;
                        groupY += dy;
                    }
                    updateAutomationOutput(time);
                } else if (!transformingGroup && editingSelectedPath() && lane != null) {
                    movePath(lane, count, pinch, ratio, turn, x, y, time);
                }
            }
            dragging = true;
            previousX = x;
            previousY = y;
            previousDistance = distance;
            previousAngle = angle;
            previousPointerCount = count;
            return true;
        }

        private void movePath(GestureEngine.Lane lane, int count, boolean pinch, float ratio,
                              float turn, float x, float y, long time) {
            if (!recordingEdit && lane.controls.playing && pinch) engine.editControls(lane, time, false);
            float oldScale = GestureEngine.controlScale(lane);
            float scale = Math.max(.125f, Math.min(4f, oldScale * ratio));
            float[] local = engine.localPoint(lane, x, y);
            float[] previous = engine.localPoint(lane, previousX, previousY);
            float localX = local[0], localY = local[1];
            float oldX = previous[0], oldY = previous[1];
            if (recordingEdit) {
                if (editTrack == null || !editTrack.recording()) return;
                if (count >= 3 && editTrack == lane.translation) {
                    float dx = Math.max(-2, Math.min(2, editTrack.first + localX - oldX));
                    float dy = Math.max(-2, Math.min(2, editTrack.second + localY - oldY));
                    editTrack.record(time, dx, dy, GestureAutomation.BOTH);
                    engine.updateLaneTransform(lane, time);
                } else if (pinch && editTrack == lane.controls) {
                    engine.setControls(lane, scale, GestureEngine.controlAngle(lane) + turn, time);
                }
                updateAutomationOutput(time);
                return;
            }
            GestureEngine.Placement p = lane.placement;
            ratio = scale / oldScale;
            float cos = (float) Math.cos(turn) * ratio;
            float sin = (float) Math.sin(turn) * ratio;
            float dx = lane.pivotX + p.dx - oldX;
            float dy = lane.pivotY + p.dy - oldY;
            changePlacement(new GestureEngine.Placement(
                    localX + cos * dx - sin * dy - lane.pivotX,
                    localY + sin * dx + cos * dy - lane.pivotY, p.scale * ratio,
                    p.angle + turn, p.zGain, p.zLow, p.zHigh), false);
        }

        private void finishEditCapture(long time, boolean keep) {
            if (editTrack == null) return;
            editTrack.finish(time, keep);
            engine.updateLaneTransform(editCaptureLane, time);
            editTrack = null;
            editCaptureLane = null;
            updateAutomationOutput(time);
        }

        private boolean moveSynthCell(MotionEvent event) {
            RoutSynth synth = engine.synth;
            RoutSynthGeometry geometry = synth.geometry;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                geometry.update(synth);
                float x = normalizedX(event.getX()), y = normalizedY(event.getY());
                int selected = geometry.cellAt(x, y);
                if (selected == RoutSynth.REST) return true;
                selectedSynthCell = selected;
                cellPointer = event.getPointerId(0);
                padOffsetX = geometry.siteX[selected] - x;
                padOffsetY = geometry.siteY[selected] - y;
                rememberUndo();
                refreshSynthCellControls();
                invalidate();
            } else if (action == MotionEvent.ACTION_MOVE && cellPointer >= 0) {
                int index = event.findPointerIndex(cellPointer);
                if (index < 0) return true;
                float x = normalizedX(event.getX(index)) + padOffsetX;
                float y = normalizedY(event.getY(index)) + padOffsetY;
                geometry.move(synth, selectedSynthCell, x, y);
                invalidate();
                nextFrame();
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == cellPointer) {
                cellPointer = -1;
            }
            return true;
        }

        private boolean movePercussionPad(MotionEvent event) {
            int action = event.getActionMasked();
            RoutPercussion kit = engine.percussion;
            if (action == MotionEvent.ACTION_DOWN) {
                float x = normalizedX(event.getX()), y = normalizedY(event.getY());
                selectedPad = kit.nearest(x, y);
                rememberUndo();
                padPointer = event.getPointerId(0);
                padOffsetX = kit.x[selectedPad] - x;
                padOffsetY = kit.y[selectedPad] - y;
                refreshPercussionPanel();
                invalidate();
                nextFrame();
            } else if (action == MotionEvent.ACTION_MOVE && padPointer >= 0) {
                int index = event.findPointerIndex(padPointer);
                if (index < 0) return true;
                float x = GestureEngine.bounded(normalizedX(event.getX(index)) + padOffsetX, .05f, .95f);
                float y = GestureEngine.bounded(normalizedY(event.getY(index)) + padOffsetY, .07f, .93f);
                for (int pad = 0; pad < RoutPercussion.PADS; pad++) {
                    if (pad != selectedPad && kit.distanceSquared(pad, x, y) < .0016f) return true;
                }
                kit.x[selectedPad] = x;
                kit.y[selectedPad] = y;
                invalidate();
                nextFrame();
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_POINTER_UP && event.getPointerId(event.getActionIndex()) == padPointer) {
                padPointer = -1;
                refreshPercussionPanel();
                nextFrame();
            }
            return true;
        }

        private void updateTouches(MotionEvent event, int history) {
            boolean live = history < 0;
            long time = live ? event.getEventTime() : event.getHistoricalEventTime(history);
            for (int index = 0; index < event.getPointerCount(); index++) {
                int pointer = event.getPointerId(index);
                GestureEngine.Lane lane = engine.laneForPointer(pointer);
                RoutPercussion.Contact strike = drumTouches.get(pointer);
                if (lane == null && strike == null) continue;
                float x = live ? event.getX(index) : event.getHistoricalX(index, history);
                float y = live ? event.getY(index) : event.getHistoricalY(index, history);
                float major = live ? event.getTouchMajor(index)
                        : event.getHistoricalTouchMajor(index, history);
                float minor = live ? event.getTouchMinor(index)
                        : event.getHistoricalTouchMinor(index, history);
                float px = normalizedX(x), py = normalizedY(y), size = z(major, minor);
                if (strike != null) strike.follow(engine.percussion, time, px, py, size,
                        -1, null, 0, true, strikeSinks[activeBank]);
                if (lane != null) {
                    engine.move(lane, time, px, py, size);
                    if (live) readTouch(event, index, major, minor, false);
                }
            }
        }
    }
}
