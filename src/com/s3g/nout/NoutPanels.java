package com.s3g.nout;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Pages in the right-hand square. The deck and transport remain mounted. */
final class NoutPanels extends LinearLayout {
    private static final String[] TABS = {"Deck", "Mixer", "Sound", "FX", "Cues", "Field"};
    private static final int CUES = 4, FIELD = 5;
    static final String[] ENGINES = {"Tape", "Grains", "Wavesets", "Formant", "Pulsar", "Feedback", "Fissure"};
    private static final String[] MATERIALS = {"Plate", "Spring", "Rattle"};
    private static final String[] EFFECTS = {"Layers", "Delay", "Reverb", "Sends"};
    private static final int LAYERS = 0, DELAY = 1, REVERB = 2, SENDS = 3;
    // ID 2 belonged to Cutups in older drafts.
    private static final int WAVESETS_ID = 3, FORMANT_ID = 4, PULSAR_ID = 5, FEEDBACK_ID = 6, FISSURE_ID = 7;
    private static final String[] NOTES = {"C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B"};
    private final NoutActivity owner;
    private final SharedPreferences prefs;
    private final View[] pages = new View[TABS.length];
    private final Button[] tabs = new Button[TABS.length];
    private final Button[] engineChoices = new Button[ENGINES.length];
    private final NoutPlayback.Settings[] settings = new NoutPlayback.Settings[NoutEngine.COUNT];
    private final NoutPlayback.Mode[] sentMode = new NoutPlayback.Mode[NoutEngine.COUNT];
    private final boolean[] aboveThreshold = new boolean[NoutEngine.COUNT];
    private final NoutPlayback.Settings preview = new NoutPlayback.Settings();
    private final NoutControlPanel automation;
    private final Control[] levelFaders = new Control[NoutEngine.COUNT], panFaders = new Control[NoutEngine.COUNT];
    private final Control[] engineFaders = new Control[NoutControlTarget.ALL.length];
    private final Button[] headSelect = new Button[NoutEngine.COUNT];
    private final Button[] muteButtons = new Button[NoutEngine.COUNT], soloButtons = new Button[NoutEngine.COUNT];
    private final int[] levels = new int[NoutEngine.COUNT], pans = new int[NoutEngine.COUNT];
    private final int[] zoneSends = new int[NoutEngine.COUNT];
    private final Control[][] sendFaders = new Control[3][NoutEngine.COUNT];
    private final boolean[] muted = new boolean[NoutEngine.COUNT], solo = new boolean[NoutEngine.COUNT];
    private final LinearLayout loopPage, grainsPage, wavesPage, formantPage, pulsarPage;
    private final LinearLayout[] engineDetails = new LinearLayout[ENGINES.length];
    private final LinearLayout engineSettings;
    private final PanelTabs engineSettingsTabs;
    private final NoutCues cues;
    private AlertDialog engineDialog;
    private TextView engineDialogTitle;
    private Button soundEngineButton;
    private final Button pitchLock, fitRings;
    private final Button freeze;
    private final NoutDropdown grainWindow;
    private final NoutDropdown waveAdvance, waveOrder, waveProcess, waveDetail;
    private final Button formantFreeze;
    private final NoutDropdown pulseWindow, pulseBurst;
    private final Button pulseHold;
    private final Button feedbackInject, feedbackCut;
    private final LinearLayout feedbackPage;
    private final Control feedbackTime, feedbackRegen, feedbackDrive, feedbackDamp;
    private final NoutDropdown feedbackSource, fissureMaterial;
    private final LinearLayout fissurePage;
    private final Button fissureStrike, fissureBreak, fissureDamp;
    private int joinMs, seamDuck;
    private int activeTab;
    private final NoutInspector inspector;
    private final NoutEffects.Settings effectSettings = new NoutEffects.Settings();
    private final LinearLayout[] effectPages = new LinearLayout[EFFECTS.length];
    private final Button[] effectTabs = new Button[EFFECTS.length];
    private NoutDropdown delayType, reverbType;
    private LinearLayout fieldControls;
    private NoutLayersPanel layersPanel;
    private boolean legacyLayers;
    private Button xyEnable;
    private int selectedCorner;
    private TextView delayMeter, reverbMeter;
    private int effectTab;

    NoutPanels(NoutActivity owner, SharedPreferences prefs, LinearLayout deckControls) {
        super(owner);
        this.owner = owner;
        this.prefs = prefs;
        boolean thor = owner.thorBuild();
        automation = thor ? new NoutControlPanel(owner, prefs, new NoutControlPanel.Listener() {
            @Override public void midi(int head, NoutControlTarget parameter, int value) {
                applyMidi(head, parameter, value);
            }

            @Override public void displayLfos() { refreshAutomationValues(); }
        }) : null;
        setOrientation(VERTICAL);
        setBackgroundColor(thor ? PanelStyle.BACK : NoutActivity.PANEL);
        int inset = owner.panelInset();
        setPadding(inset, owner.dp(thor ? 0 : 6), inset, owner.dp(6));

        LinearLayout strip = owner.row();
        int tabCount = thor ? TABS.length : CUES;
        for (int tab = 0; tab < tabCount; tab++) {
            final int index = tab;
            tabs[tab] = owner.selectionButton(TABS[tab], () -> activate(index));
            owner.distribute(strip, tabs[tab]);
        }
        addView(strip);
        FrameLayout content = new FrameLayout(owner);
        LayoutParams contentParams = new LayoutParams(-1, 0, 1);
        contentParams.topMargin = owner.dp(6);
        addView(content, contentParams);
        LinearLayout mixer = owner.column();
        LinearLayout engines = owner.column();
        addPage(content, 0, deckControls);
        addPage(content, 1, mixer);
        addPage(content, 2, engines);
        LinearLayout effects = owner.column();
        addPage(content, 3, effects);
        cues = thor ? new NoutCues(owner, prefs) : null;
        if (thor) {
            addPage(content, CUES, cues);
            LinearLayout fieldPage = owner.column();
            ScrollView editor = new ScrollView(owner);
            editor.addView(owner.fieldScreen.editor());
            fieldPage.addView(editor, new LayoutParams(-1, 0, 1));
            addPage(content, FIELD, fieldPage);
        }

        LinearLayout mixerHeads = thor ? owner.column() : mixer;
        LinearLayout mixerOutput = thor ? owner.column() : mixer;
        if (thor) new PanelTabs(mixer, new String[]{"Heads", "Output", "Controls"}, mixerHeads, mixerOutput, automation);
        else owner.addSectionHeading(mixerHeads, "HEADS");
        LinearLayout strips = thor ? owner.row() : mixerHeads;
        if (thor) mixerHeads.addView(strips);
        for (int index = 0; index < NoutEngine.COUNT; index++) {
            load(index);
            addMixerStrip(strips, index);
        }
        owner.addSectionHeading(mixerOutput, "OUTPUT");
        owner.buildOutputControl(mixerOutput);
        owner.addSectionHeading(mixerOutput, "LOOP SEAM");
        addSeamControls(mixerOutput);

        owner.addSectionHeading(engines, "HEAD");
        LinearLayout heads = owner.row();
        for (int index = 0; index < headSelect.length; index++) {
            final int head = index;
            headSelect[head] = owner.selectionButton(headName(head), () -> owner.selectHead(head));
            owner.distribute(heads, headSelect[head]);
        }
        engines.addView(heads);
        owner.addSectionHeading(engines, "PLAYBACK ENGINE");
        LinearLayout choices = owner.row();
        LayoutParams choiceParams = new LayoutParams(-1, -2);
        choiceParams.bottomMargin = owner.dp(12);
        if (!thor) for (NoutPlayback.Mode mode : NoutPlayback.Mode.values()) {
            if (mode.isExciter() && !owner.audio.hasNativePlayback()) continue;
            int index = mode.ordinal();
            engineChoices[index] = owner.selectionButton(ENGINES[index], () -> {
                selectedSettings().mode = mode;
                updateEngine();
                refresh();
            });
            owner.distribute(choices, engineChoices[index]);
        }
        if (thor) {
            LinearLayout sound = owner.row();
            soundEngineButton = owner.button("ENGINE ▾", this::showEngineChoice);
            owner.distribute(sound, soundEngineButton);
            owner.distribute(sound, owner.button("BROWSE", owner::showLibrary));
            owner.distribute(sound, owner.button("EDIT", this::showEngineSettings));
            engines.addView(sound, choiceParams);
        } else engines.addView(choices, choiceParams);
        inspector = new NoutInspector(owner, this);
        engines.addView(inspector, new LayoutParams(-1, owner.dp(thor ? 128 : 104)));
        pulseWindow = engineChoice("Pulsar window", NoutPulsar.WINDOWS, value -> pulsarControls().window = value);
        LinearLayout engineControls = engines, engineMore = engines;
        if (thor) {
            LinearLayout engineActions = owner.row();
            grainWindow = engineChoice("Grain window", NoutPulsar.WINDOWS, value -> selectedSettings().grainWindow = value);
            owner.distribute(engineActions, grainWindow.button);
            owner.distribute(engineActions, pulseWindow.button);
            feedbackInject = owner.button("Inject", () ->
                    owner.triggerExciter(owner.selectedHead, NoutPlayback.Mode.FEEDBACK, NoutPlayback.STRIKE));
            feedbackCut = owner.button("Cut Feedback", () ->
                    owner.triggerExciter(owner.selectedHead, NoutPlayback.Mode.FEEDBACK, NoutPlayback.DAMP));
            fissureStrike = owner.button("Strike", () ->
                    owner.triggerExciter(owner.selectedHead, NoutPlayback.Mode.FISSURE, NoutPlayback.STRIKE));
            fissureBreak = owner.button("Fracture", () ->
                    owner.triggerExciter(owner.selectedHead, NoutPlayback.Mode.FISSURE, NoutPlayback.FRACTURE));
            fissureDamp = owner.button("Damp", () ->
                    owner.triggerExciter(owner.selectedHead, NoutPlayback.Mode.FISSURE, NoutPlayback.DAMP));
            owner.distribute(engineActions, feedbackInject);
            owner.distribute(engineActions, feedbackCut);
            owner.distribute(engineActions, fissureStrike);
            owner.distribute(engineActions, fissureBreak);
            owner.distribute(engineActions, fissureDamp);
            LayoutParams editPosition = new LayoutParams(-1, -2);
            editPosition.topMargin = owner.dp(6);
            engines.addView(engineActions, editPosition);
            engineSettings = owner.column();
            int insetSettings = owner.dp(16);
            engineSettings.setPadding(insetSettings, owner.dp(4), insetSettings, owner.dp(4));
            engineControls = owner.column();
            engineMore = owner.column();
            engineSettingsTabs = new PanelTabs(engineSettings, new String[]{"Controls", "Detail"},
                    engineControls, engineMore);
        } else {
            grainWindow = null;
            feedbackInject = feedbackCut = null;
            fissureStrike = fissureBreak = fissureDamp = null;
            engineSettings = null;
            engineSettingsTabs = null;
            owner.addSectionHeading(engines, "PARAMETERS");
        }
        loopPage = owner.row();
        pitchLock = owner.button("Pitch lock", () -> {
            NoutPlayback.Settings config = selectedSettings();
            config.pitchLock = !config.pitchLock;
            updateEngine();
            refresh();
        });
        fitRings = owner.button("Fit rings to A", () -> {
            NoutPlayback.Settings config = selectedSettings();
            config.fitRings = !config.fitRings;
            updateEngine();
            refresh();
        });
        owner.distribute(loopPage, pitchLock);
        owner.distribute(loopPage, fitRings);
        engineControls.addView(loopPage);
        grainsPage = owner.column();
        engineControls.addView(grainsPage);
        LinearLayout envelope = faderRow(grainsPage);
        engineFader(faderColumn(envelope), "Size", NoutControlTarget.GRAIN_SIZE,
                value -> value + " ms");
        engineFader(faderColumn(envelope), "Density", NoutControlTarget.GRAIN_DENSITY,
                value -> value + "/s");
        LinearLayout timing = faderRow(grainsPage);
        engineFader(faderColumn(timing), "Spray", NoutControlTarget.GRAIN_SPRAY,
                value -> value + "%");
        engineFader(faderColumn(timing), "Timing scatter", NoutControlTarget.GRAIN_SCATTER,
                value -> value + "%");
        LinearLayout grainTone = engineDetail(NoutPlayback.Mode.GRAINS, grainsPage, engineMore);
        LinearLayout tone = faderRow(grainTone);
        engineFader(faderColumn(tone), "Pitch", NoutControlTarget.GRAIN_PITCH,
                value -> value + " st");
        engineFader(faderColumn(tone), "Reverse chance", NoutControlTarget.GRAIN_REVERSE,
                value -> value + "%");
        engineFader(grainTone, "Stereo spread", NoutControlTarget.GRAIN_SPREAD,
                value -> value + "%");
        freeze = owner.button("Freeze", () -> {
            selectedSettings().freeze = !selectedSettings().freeze;
            updateEngine();
            refresh();
        });
        grainTone.addView(freeze, new LayoutParams(-1, owner.dp(44)));
        wavesPage = owner.column();
        engineControls.addView(wavesPage);
        LinearLayout group = faderRow(wavesPage);
        engineFader(faderColumn(group), "Group", NoutControlTarget.WAVE_GROUP,
                value -> (1 << value) + (value == 0 ? " cycle" : " cycles"));
        engineFader(faderColumn(group), "Repeats", NoutControlTarget.WAVE_REPEATS,
                String::valueOf);
        LinearLayout timingWaves = faderRow(wavesPage);
        engineFader(faderColumn(timingWaves), "Stride", NoutControlTarget.WAVE_STRIDE,
                String::valueOf);
        engineFader(faderColumn(timingWaves), "Depth", NoutControlTarget.WAVE_DEPTH,
                value -> value + "%");
        LinearLayout waveProcessing = engineDetail(NoutPlayback.Mode.WAVESETS, wavesPage, engineMore);
        LinearLayout timingChoices = faderRow(waveProcessing);
        waveAdvance = waveChoice(timingChoices, "Advance", NoutWavesets.ADVANCE,
                value -> selectedSettings().waveAdvance = value);
        waveOrder = waveChoice(timingChoices, "Order", NoutWavesets.ORDER,
                value -> selectedSettings().waveOrder = value);
        LinearLayout processChoices = faderRow(waveProcessing);
        waveProcess = waveChoice(processChoices, "Process", NoutWavesets.PROCESS,
                value -> selectedSettings().waveProcess = value);
        waveDetail = waveChoice(processChoices, "Detail", NoutWavesets.DETAIL,
                value -> selectedSettings().waveDetail = value);
        formantPage = owner.column();
        engineControls.addView(formantPage);
        LinearLayout transpose = faderRow(formantPage);
        engineFader(faderColumn(transpose), "Pitch", NoutControlTarget.FORMANT_PITCH,
                value -> value + " st");
        engineFader(faderColumn(transpose), "Formant shift", NoutControlTarget.FORMANT_SHIFT,
                value -> value + " st");
        LinearLayout lock = faderRow(formantPage);
        engineFader(faderColumn(lock), "Pitch lock", NoutControlTarget.FORMANT_TUNE,
                value -> value + "%");
        engineFader(faderColumn(lock), "Target note", NoutControlTarget.FORMANT_NOTE,
                value -> NOTES[value % 12] + (value / 12 - 1));
        LinearLayout formantTexture = engineDetail(NoutPlayback.Mode.FORMANT, formantPage, engineMore);
        LinearLayout articulation = faderRow(formantTexture);
        engineFader(faderColumn(articulation), "Roughness", NoutControlTarget.FORMANT_ROUGH,
                value -> value + "%");
        engineFader(faderColumn(articulation), "Subharmonic", NoutControlTarget.FORMANT_SUB,
                value -> value + "%");
        engineFader(formantTexture, "Smoothing", NoutControlTarget.FORMANT_SMOOTH,
                value -> value + " ms");
        formantFreeze = owner.button("Freeze", () -> {
            NoutPlayback.Settings config = selectedSettings();
            config.formantFreeze = !config.formantFreeze;
            if (config.formantFreeze) owner.captureHeadPosition();
            updateEngine();
            refresh();
        });
        formantFreeze.setContentDescription("Freeze Formant position");
        formantTexture.addView(formantFreeze, new LayoutParams(-1, owner.dp(44)));
        pulsarPage = owner.column();
        engineControls.addView(pulsarPage);
        LinearLayout clock = faderRow(pulsarPage);
        engineFader(faderColumn(clock), "Pulse rate", NoutControlTarget.PULSE_RATE,
                value -> pulseValue(NoutPulsar.rate(value), "Hz"));
        engineFader(faderColumn(clock), "Form", NoutControlTarget.PULSE_FORM,
                value -> pulseValue(NoutPulsar.form(value), "Hz"));
        LinearLayout shape = faderRow(pulsarPage);
        engineFader(faderColumn(shape), "Size", NoutControlTarget.PULSE_SIZE,
                value -> pulseValue(NoutPulsar.size(value), "ms"));
        engineFader(faderColumn(shape), "Skew", NoutControlTarget.PULSE_SKEW,
                value -> value + "%");
        LinearLayout pulseVariation = engineDetail(NoutPlayback.Mode.PULSAR, pulsarPage, engineMore);
        LinearLayout variation = faderRow(pulseVariation);
        engineFader(faderColumn(variation), "Omit", NoutControlTarget.PULSE_OMIT,
                value -> value + "%");
        engineFader(faderColumn(variation), "Jitter", NoutControlTarget.PULSE_JITTER,
                value -> value + "%");
        LinearLayout sources = faderRow(pulseVariation);
        engineFader(faderColumn(sources), "Spray", NoutControlTarget.PULSE_SPRAY,
                value -> value + "%");
        engineFader(faderColumn(sources), "Reverse", NoutControlTarget.PULSE_REVERSE,
                value -> value + "%");
        LinearLayout options = owner.row();
        pulseBurst = engineChoice("Pulsar burst", NoutPulsar.BURSTS, value -> pulsarControls().burst = value);
        pulseHold = owner.button("Source hold", () -> {
            NoutPulsar.Controls config = pulsarControls();
            config.hold = !config.hold;
            if (config.hold) owner.captureHeadPosition();
            updateEngine();
            refresh();
        });
        if (!thor) owner.distribute(options, pulseWindow.button);
        owner.distribute(options, pulseBurst.button);
        owner.distribute(options, pulseHold);
        pulsarPage.addView(options);
        feedbackPage = owner.column();
        engineControls.addView(feedbackPage);
        LinearLayout feedbackTiming = faderRow(feedbackPage);
        feedbackTime = feedbackFader(feedbackTiming, "Time",
                value -> Math.round(3 * Math.pow(800.0 / 3, value / 100.0)) + " ms",
                value -> selectedSettings().feedbackTime = value);
        feedbackRegen = feedbackFader(feedbackTiming, "Regen",
                value -> Math.round(value * 1.24) + "%",
                value -> selectedSettings().feedbackRegen = value);
        LinearLayout feedbackTone = faderRow(feedbackPage);
        feedbackDrive = feedbackFader(feedbackTone, "Drive", value -> value + "%",
                value -> selectedSettings().feedbackDrive = value);
        feedbackDamp = feedbackFader(feedbackTone, "Damp", value -> value + "%",
                value -> selectedSettings().feedbackDamp = value);
        feedbackSource = engineChoice("Feedback source", new String[]{"Impulse", "Ring", "Noise Burst", "Impact"},
                value -> selectedSettings().feedbackSource = value);
        LinearLayout seed = faderRow(feedbackPage);
        engineFader(faderColumn(seed), "Threshold", NoutControlTarget.FEEDBACK_THRESHOLD, NoutPanels::thresholdLabel);
        LinearLayout source = faderColumn(seed);
        source.addView(owner.label("SOURCE", 12, NoutActivity.MUTED), new LayoutParams(-1, owner.dp(22)));
        source.addView(feedbackSource.button, new LayoutParams(-1, owner.dp(38)));
        fissurePage = owner.column();
        engineControls.addView(fissurePage);
        LinearLayout fissureLoad = faderRow(fissurePage);
        engineFader(faderColumn(fissureLoad), "Pressure", NoutControlTarget.FISSURE_PRESSURE, value -> value + "%");
        engineFader(faderColumn(fissureLoad), "Threshold", NoutControlTarget.FISSURE_THRESHOLD, NoutPanels::thresholdLabel);
        LinearLayout fissureResponse = faderRow(fissurePage);
        engineFader(faderColumn(fissureResponse), "Mass", NoutControlTarget.FISSURE_MASS, value -> value + "%");
        engineFader(faderColumn(fissureResponse), "Edge", NoutControlTarget.FISSURE_EDGE, value -> value + "%");
        LinearLayout fissureHistory = faderRow(fissurePage);
        engineFader(faderColumn(fissureHistory), "Decay", NoutControlTarget.FISSURE_DECAY, value -> value + "%");
        engineFader(faderColumn(fissureHistory), "Memory", NoutControlTarget.FISSURE_MEMORY, value -> value + "%");
        fissureMaterial = engineChoice("Fissure material", MATERIALS, value -> selectedSettings().fissureMaterial = value);
        owner.distribute(faderRow(fissurePage), fissureMaterial.button);
        buildEffects(effects);
        activate(0);
        refresh();
    }

    NoutPlayback.Mode engineMode(int head) { return settings[head].mode; }
    String fissureMaterialName(int head) { return MATERIALS[settings[head].fissureMaterial]; }
    int loopJoin() { return joinMs; }
    int seamDuck() { return seamDuck; }
    View thorLayersPad(android.content.Context context, boolean tilted) { return layersPanel.thorPad(context, tilted); }
    void setThorLayersTilt(boolean tilted) { layersPanel.setTilt(tilted); }
    View controllerTab() { return tabs[activeTab]; }
    void markCue(int cue) { cues.mark(cue); }
    void triggerCue(int cue, long time) { cues.trigger(cue, time); }
    void controllerBeginLayersMove() { layersPanel.controllerBeginMove(); }
    void selectLayersHead(int head) { layersPanel.selectHead(head); }
    void controllerMoveLayers(float dx, float dy, long time) { layersPanel.controllerMove(dx, dy, time); }
    void controllerCommitLayers() { layersPanel.controllerCommit(); }
    boolean controllerCenterLayers() { return layersPanel.controllerCenter(); }
    void cancelControllerLayerRecording(long time) { layersPanel.cancelControllerRecording(time); }

    void refreshInspector() {
        if (activeTab == 2) inspector.invalidate();
        if (activeTab == 3 && effectTab == LAYERS) layersPanel.refreshPosition();
        if (activeTab == 3 && (effectTab == DELAY || effectTab == REVERB)) {
            boolean reverb = effectTab == REVERB;
            TextView meter = reverb ? reverbMeter : delayMeter;
            float peak = owner.audio.playing ? owner.audio.engine.fxPeak(reverb) : 0;
            String value = peak < .000031f ? "Return —"
                    : "Return " + Math.round(20 * Math.log10(peak)) + " dBFS";
            if (!value.contentEquals(meter.getText())) meter.setText(value);
        }
    }

    private void buildEffects(LinearLayout root) {
        boolean thor = owner.thorBuild();
        int count = thor ? EFFECTS.length : SENDS;
        String zoneLabel = thor ? "XY ZONES" : EFFECTS[LAYERS];
        LinearLayout strips = owner.row();
        root.addView(strips);
        for (int i = 0; i < count; i++) {
            final int page = i;
            effectTabs[i] = owner.selectionButton(i == LAYERS ? zoneLabel : EFFECTS[i], () -> activateEffect(page));
            owner.distribute(strips, effectTabs[i]);
        }
        LinearLayout layerSends = buildSends(zoneLabel, NoutControlTarget.ZONE_SEND, 100);
        for (int head = 0; head < NoutEngine.COUNT; head++) sendZoneAmount(head);
        layersPanel = new NoutLayersPanel(owner, prefs, thor ? null : layerSends,
                this::showLayerSettings, this::reloadLayerSettings);
        loadLayerSettings();
        for (int i = 0; i < count; i++) {
            effectPages[i] = i == LAYERS && !thor ? layersPanel : owner.column();
            if (thor && i == LAYERS) {
                LinearLayout pageRoot = effectPages[i];
                LinearLayout choice = owner.row();
                owner.distribute(choice, owner.button("OPEN XY", this::openLegacyLayers));
                xyEnable = owner.button("", () -> setLegacyFx(!legacyLayers));
                owner.distribute(choice, xyEnable);
                pageRoot.addView(choice, new LayoutParams(-1, owner.dp(38)));
                pageRoot.addView(layersPanel, new LayoutParams(-1, 0, 1));
                setLegacyFx(prefs.getBoolean("legacyXYEnabled", false));
            }
            LayoutParams page = i == LAYERS ? new LayoutParams(-1, 0, 1) : new LayoutParams(-1, -2);
            page.topMargin = owner.dp(6);
            root.addView(effectPages[i], page);
        }
        LinearLayout delay = effectPages[DELAY], room = effectPages[REVERB];
        LinearLayout delaySends = buildSends("Delay", NoutControlTarget.DELAY_SEND, 0);
        LinearLayout reverbSends = buildSends("Reverb", NoutControlTarget.REVERB_SEND, 0);
        if (thor) {
            LinearLayout sends = effectPages[SENDS];
            owner.addSectionHeading(sends, zoneLabel.toUpperCase(Locale.ROOT));
            sends.addView(layerSends);
            owner.addSectionHeading(sends, "DELAY");
            sends.addView(delaySends);
            owner.addSectionHeading(sends, "REVERB");
            sends.addView(reverbSends);
        } else {
            owner.addSectionHeading(delay, "SENDS");
            delay.addView(delaySends);
            owner.addSectionHeading(room, "SENDS");
            room.addView(reverbSends);
        }
        owner.addSectionHeading(delay, "DELAY SETTINGS");
        effectSettings.delayField = prefs.getBoolean("fxDelayField", false);
        delayType = new NoutDropdown(owner, "Delay algorithm", new String[]{"Stereo", "Delay Field"}, value -> {
            effectSettings.delayField = value == 1;
            prefs.edit().putBoolean("fxDelayField", effectSettings.delayField).apply();
            sendEffects();
            refreshEffect();
        });
        delay.addView(delayType.button, new LayoutParams(-1, owner.dp(39)));
        LinearLayout timing = faderRow(delay);
        effect(faderColumn(timing), "Time", "Delay time", "fxDelayTime", 1, 750, effectSettings.delayTime,
                value -> value + " ms", value -> effectSettings.delayTime = value);
        percent(faderColumn(timing), "Feedback", "Delay feedback", "fxFeedback", 90, effectSettings.feedback,
                value -> effectSettings.feedback = value);
        LinearLayout echo = faderRow(delay);
        percent(faderColumn(echo), "Ping-pong", "Delay ping-pong", "fxPingPong", 100, effectSettings.pingPong,
                value -> effectSettings.pingPong = value);
        percent(faderColumn(echo), "Return", "Delay return", "fxDelayReturn", 100, effectSettings.delayReturn,
                value -> effectSettings.delayReturn = value);
        fieldControls = faderRow(delay);
        percent(faderColumn(fieldControls), "Spread", "Delay Field tap spread", "fxDelaySpread", 100,
                effectSettings.delaySpread, value -> effectSettings.delaySpread = value);
        percent(faderColumn(fieldControls), "Motion", "Delay Field stereo motion", "fxDelayMotion", 100,
                effectSettings.delayMotion, value -> effectSettings.delayMotion = value);
        delayMeter = owner.label("Return —", 12, NoutActivity.MUTED);
        delay.addView(delayMeter, new LayoutParams(-1, owner.dp(25)));

        owner.addSectionHeading(room, "REVERB SETTINGS");
        effectSettings.algorithm = Math.min(1, Math.max(0, prefs.getInt("fxReverbType", NoutEffects.ROOM)));
        reverbType = new NoutDropdown(owner, "Reverb algorithm", new String[]{"Room", "Plate"}, value -> {
            effectSettings.algorithm = value;
            saveEffect("fxReverbType", value);
            refreshEffect();
        });
        room.addView(reverbType.button, new LayoutParams(-1, owner.dp(39)));
        LinearLayout tail = faderRow(room);
        effect(faderColumn(tail), "Decay", "Reverb decay", "fxDecay", 2, 200, effectSettings.decay,
                value -> (value / 10) + "." + (value % 10) + " s", value -> effectSettings.decay = value);
        effect(faderColumn(tail), "Predelay", "Reverb predelay", "fxPredelay", 0, 200, effectSettings.predelay,
                value -> value + " ms", value -> effectSettings.predelay = value);
        LinearLayout damp = faderRow(room);
        effect(faderColumn(damp), "Damping", "Reverb damping", "fxDamp", 500, 12000, effectSettings.damping,
                value -> value + " Hz", value -> effectSettings.damping = value);
        percent(faderColumn(damp), "Return", "Reverb return", "fxReverbReturn", 100,
                effectSettings.reverbReturn, value -> effectSettings.reverbReturn = value);
        reverbMeter = owner.label("Return —", 12, NoutActivity.MUTED);
        room.addView(reverbMeter, new LayoutParams(-1, owner.dp(25)));

        activateEffect(0);
        sendEffects();
    }

    private LinearLayout buildSends(String bus, NoutControlTarget parameter, int fallback) {
        LinearLayout sends = owner.row();
        int[] values = baseSends(parameter);
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            final int index = head;
            String name = headName(head);
            values[head] = parameter.limit(prefs.getInt(sendKey(parameter, head), fallback));
            Control control = new Control(faderColumn(sends), name, name + " " + bus + " send", 0, 100,
                    value -> value + "%", value -> setSend(index, parameter, value));
            sendFaders[parameter.sendIndex()][head] = control;
            control.set(values[head]);
        }
        return sends;
    }

    private int[] baseSends(NoutControlTarget parameter) {
        switch (parameter) {
            case ZONE_SEND: return zoneSends;
            case DELAY_SEND: return effectSettings.delay;
            case REVERB_SEND: return effectSettings.reverb;
            default: throw new IllegalArgumentException("Not an FX send");
        }
    }

    private static String sendKey(NoutControlTarget parameter, int head) {
        switch (parameter) {
            case ZONE_SEND: return "layersSend" + head;
            case DELAY_SEND: return "fxDelaySend" + head;
            case REVERB_SEND: return "fxReverbSend" + head;
            default: throw new IllegalArgumentException("Not an FX send");
        }
    }

    void openTerrainControls() {
        owner.fieldScreen.returnToTerrain();
        activate(FIELD);
        owner.fieldScreen.refreshEditor();
    }

    private void openLegacyLayers() {
        setLegacyFx(true);
        owner.fieldScreen.showLegacy(thorLayersPad(owner, false));
        activateEffect(LAYERS);
    }

    private void setLegacyFx(boolean enabled) {
        legacyLayers = enabled;
        prefs.edit().putBoolean("legacyXYEnabled", enabled).apply();
        owner.audio.command(() -> owner.audio.engine.layers().enable(enabled));
        xyEnable.setText(enabled ? "XY ON" : "XY BYPASS");
        owner.shade(xyEnable, enabled, PanelStyle.ACCENT);
    }

    private void setSend(int head, NoutControlTarget parameter, int value) {
        int[] values = baseSends(parameter);
        if (values[head] == value) return;
        values[head] = value;
        prefs.edit().putInt(sendKey(parameter, head), value).apply();
        if (parameter == NoutControlTarget.ZONE_SEND) sendZoneAmount(head);
        else sendEffects();
    }

    private void sendZoneAmount(int head) {
        owner.audio.setZoneSend(head, zoneSends[head]);
        showSend(head, NoutControlTarget.ZONE_SEND, zoneSends[head]);
    }

    private void showSend(int head, NoutControlTarget parameter, int base) {
        sendFaders[parameter.sendIndex()][head].show(base, displayedValue(head, parameter, base));
    }

    private NoutLayerPatch.Corner readLayerCorner(int index, NoutLayerPatch.Effect effect) {
        NoutLayerPatch.Corner corner = new NoutLayerPatch.Corner(effect);
        for (int i = 0; i < corner.values.length; i++) {
            NoutLayerPatch.Parameter parameter = effect.parameters[i];
            int initial = parameter.defaultValue;
            if (!layersPanel.volume() && effect == NoutLayerPatch.DEFAULTS[index] && parameter.key.startsWith("fx")) {
                initial = prefs.getInt(parameter.key, initial);
            }
            String key = layerParameterKey(index, effect, parameter);
            corner.values[i] = parameter.bound(prefs.getInt(key, initial));
        }
        return corner;
    }

    private void showLayerSettings() {
        LayerEditor editor = new LayerEditor();
        ScrollView scroll = new ScrollView(owner);
        scroll.addView(editor.body);
        AlertDialog dialog = owner.alert()
                .setTitle(owner.thorBuild() ? NoutLayersPanel.FX_ZONES : "Layer corners")
                .setView(scroll).setPositiveButton("Done", null).create();
        owner.routeThorEditorKeys(dialog);
        dialog.show();
    }

    private LinearLayout engineDetail(NoutPlayback.Mode mode, LinearLayout main, LinearLayout detail) {
        if (!owner.thorBuild()) return main;
        LinearLayout page = owner.column();
        engineDetails[mode.ordinal()] = page;
        detail.addView(page);
        return page;
    }

    void setSoundEngine(int head, int mode) {
        settings[head].mode = NoutPlayback.Mode.values()[Math.max(0, Math.min(mode, NoutEngine.FIELD_ENGINES - 1))];
        updateEngine(head);
        refresh();
    }

    private void showEngineChoice() {
        LinearLayout body = owner.column();
        body.setBackgroundColor(PanelStyle.BACK);
        body.setPadding(owner.dp(12), owner.dp(8), owner.dp(12), owner.dp(8));
        AlertDialog dialog = owner.alert().setTitle("ENGINE  ·  " + headName(owner.selectedHead))
                .setView(body).setNegativeButton("Close", null).create();
        for (int i = 0; i < NoutEngine.FIELD_ENGINES; i++) {
            final int index = i;
            if (NoutPlayback.Mode.values()[index].isExciter() && !owner.audio.hasNativePlayback()) continue;
            Button button = owner.button(ENGINES[i], () -> {
                setSoundEngine(owner.selectedHead, index);
                dialog.dismiss();
            });
            button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            button.setPadding(owner.dp(12), 0, owner.dp(6), 0);
            owner.shade(button, i == selectedSettings().mode.ordinal(), PanelStyle.ACCENT);
            body.addView(button, new LayoutParams(-1, owner.dp(41)));
        }
        owner.routeThorEditorKeys(dialog);
        dialog.show();
    }

    private void showEngineSettings() {
        if (engineDialog != null) return;
        engineSettingsTabs.show(0);
        LinearLayout body = owner.column();
        body.setBackgroundColor(PanelStyle.BACK);
        engineDialogTitle = owner.label(engineSettingsTitle().toUpperCase(Locale.ROOT), 13, PanelStyle.DIM);
        engineDialogTitle.setPadding(owner.dp(16), 0, 0, 0);
        body.addView(engineDialogTitle, new LayoutParams(-1, owner.dp(30)));
        body.addView(engineSettings);
        LinearLayout footer = owner.row();
        body.addView(footer, new LayoutParams(-1, owner.dp(44)));
        AlertDialog dialog = owner.alert().setView(body).create();
        owner.distribute(footer, owner.button("AUDITION", owner::auditionSound));
        owner.distribute(footer, owner.button("DONE", dialog::dismiss));
        owner.routeThorEditorKeys(dialog);
        dialog.setOnDismissListener(dismissed -> {
            body.removeView(engineSettings);
            engineDialogTitle = null;
            engineDialog = null;
        });
        engineDialog = dialog;
        dialog.show();
    }

    private String engineSettingsTitle() {
        return headName(owner.selectedHead) + " · " + ENGINES[selectedSettings().mode.ordinal()];
    }

    private void reloadLayerSettings() {
        selectedCorner = 0;
        loadLayerSettings();
        sendEffects();
    }

    private void loadLayerSettings() {
        boolean volume = layersPanel.volume();
        for (int i = 0; i < NoutLayerPatch.COUNT; i++) {
            NoutLayerPatch.Effect fallback = volume ? NoutLayerPatch.VOLUME_DEFAULTS[i] : NoutLayerPatch.DEFAULTS[i];
            NoutLayerPatch.Effect saved = NoutLayerPatch.Effect.fromId(prefs.getString(layerTypeKey(i), ""), fallback);
            effectSettings.layers.corners[i] = readLayerCorner(i, saved);
        }
        layersPanel.updateCorners(effectSettings.layers.corners);
    }

    private String layerTypeKey(int corner) {
        return (layersPanel.volume() ? "volume" : "") + NoutLayerPatch.typeKey(corner);
    }

    private String layerParameterKey(int corner, NoutLayerPatch.Effect effect, NoutLayerPatch.Parameter parameter) {
        return (layersPanel.volume() ? "volume" : "") + NoutLayerPatch.parameterKey(corner, effect, parameter);
    }

    private final class LayerEditor {
        final LinearLayout body = owner.column();
        final LinearLayout parameters = owner.column();
        final NoutDropdown corner, effect;
        final Button[] regions;
        final NoutLayerPatch.Effect[] effects = NoutLayerPatch.Effect.values();

        LayerEditor() {
            int inset = owner.dp(16);
            body.setPadding(inset, owner.dp(4), inset, owner.dp(4));
            LinearLayout choices = owner.row();
            boolean thor = owner.thorBuild();
            if (thor) {
                corner = null;
                regions = new Button[layersPanel.volume() ? NoutLayerVolume.COUNT : NoutLayerField.COUNT];
                LinearLayout regionChoices = owner.row();
                for (int i = 0; i < regions.length; i++) {
                    final int site = i;
                    regions[i] = owner.selectionButton(NoutActivity.slotName(site), () -> selectCorner(site));
                    owner.distribute(regionChoices, regions[i]);
                }
                LayoutParams regionRow = new LayoutParams(-1, -2);
                regionRow.bottomMargin = owner.dp(6);
                body.addView(regionChoices, regionRow);
            } else {
                regions = null;
                corner = new NoutDropdown(owner, "Layer corner", NoutLayerPatch.CORNERS, this::selectCorner);
                owner.distribute(choices, corner.button);
            }
            String[] names = new String[effects.length];
            for (int i = 0; i < names.length; i++) names[i] = effects[i].label;
            effect = new NoutDropdown(owner, thor ? "Zone effect" : "Corner effect", names, this::selectEffect);
            owner.distribute(choices, effect.button);
            body.addView(choices);
            body.addView(parameters);
            populate();
        }

        private void selectCorner(int index) {
            selectedCorner = index;
            populate();
        }

        private void refreshRegionChoices() {
            for (int site = 0; site < regions.length; site++) {
                Button button = regions[site];
                int marker = layersPanel.fieldMarkerColor(site);
                int ink = Color.luminance(marker) > .179f ? Color.BLACK : Color.WHITE;
                boolean selected = site == selectedCorner;
                GradientDrawable surface = new GradientDrawable();
                surface.setColor(marker);
                if (selected) surface.setStroke(owner.dp(2), ink);
                int ripple = (ink & 0x00ffffff) | 0x33000000;
                button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), surface, null));
                button.setTextColor(ink);
                button.setSelected(selected);
                button.setContentDescription("Zone " + NoutActivity.slotName(site) + ", "
                        + effectSettings.layers.corners[site].effect.label);
            }
        }

        private void selectEffect(int index) {
            NoutLayerPatch.Effect kind = effects[index];
            effectSettings.layers.corners[selectedCorner] = readLayerCorner(selectedCorner, kind);
            prefs.edit().putString(layerTypeKey(selectedCorner), kind.name()).apply();
            layersPanel.updateCorners(effectSettings.layers.corners);
            sendEffects();
            populate();
        }

        private void populate() {
            if (corner != null) corner.set(selectedCorner);
            else refreshRegionChoices();
            int slot = selectedCorner;
            NoutLayerPatch.Corner current = effectSettings.layers.corners[slot];
            effect.set(current.effect.ordinal());
            parameters.removeAllViews();
            LinearLayout row = null;
            for (int i = 0; i < current.values.length; i++) {
                if (i % 2 == 0) row = faderRow(parameters);
                final int index = i;
                NoutLayerPatch.Parameter parameter = current.effect.parameters[index];
                LinearLayout column = faderColumn(row);
                String description = current.effect.label + " " + parameter.title.toLowerCase(Locale.ROOT);
                String key = layerParameterKey(slot, current.effect, parameter);
                if (parameter.unit.equals("response")) {
                    NoutDropdown response = new NoutDropdown(owner, description, NoutLayerPatch.FILTER_RESPONSES, value -> {
                        current.values[index] = value;
                        saveEffect(key, value);
                        populate();
                    });
                    column.addView(response.button, new LayoutParams(-1, owner.dp(43)));
                    response.set(current.values[index]);
                } else {
                    Control control = new Control(column, parameter.title, description, parameter.minimum,
                            parameter.maximum, value -> formatLayerValue(parameter, value), value -> {
                                current.values[index] = value;
                                saveEffect(key, value);
                            });
                    control.set(current.values[index]);
                }
            }
        }
    }

    private static String formatLayerValue(NoutLayerPatch.Parameter parameter, int value) {
        if (parameter.unit.equals("Hz")) return Math.round(NoutLayerPatch.cutoff(value)) + " Hz";
        if (parameter.unit.equals("Hz/100")) return String.format(Locale.US, "%.2f Hz", value * .01f);
        return value + parameter.unit;
    }

    private void percent(LinearLayout page, String name, String description, String key, int max,
                         int fallback, IntConsumer change) {
        effect(page, name, description, key, 0, max, fallback, value -> value + "%", change);
    }

    private void effect(LinearLayout page, String name, String description, String key, int min, int max,
                        int fallback, IntFunction<String> format, IntConsumer change) {
        int value = Math.max(min, Math.min(max, prefs.getInt(key, fallback)));
        change.accept(value);
        Control control = new Control(page, name, description, min, max, format, next -> {
            change.accept(next);
            saveEffect(key, next);
        });
        control.set(value);
    }

    private void saveEffect(String key, int value) {
        prefs.edit().putInt(key, value).apply();
        sendEffects();
    }

    private void sendEffects() {
        owner.audio.setEffects(new NoutEffects.Settings(effectSettings));
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            showSend(head, NoutControlTarget.DELAY_SEND, effectSettings.delay[head]);
            showSend(head, NoutControlTarget.REVERB_SEND, effectSettings.reverb[head]);
        }
    }

    void refreshAutomationValues() {
        for (int head = 0; head < NoutEngine.COUNT; head++) {
            showMixer(head);
            showSend(head, NoutControlTarget.ZONE_SEND, zoneSends[head]);
            showSend(head, NoutControlTarget.DELAY_SEND, effectSettings.delay[head]);
            showSend(head, NoutControlTarget.REVERB_SEND, effectSettings.reverb[head]);
        }
        refreshEngineFaders();
        owner.refreshRate();
        refreshInspector();
    }

    private void activateEffect(int index) {
        effectTab = index;
        for (int i = 0; i < effectPages.length; i++) {
            if (effectPages[i] == null) continue;
            effectPages[i].setVisibility(i == effectTab ? VISIBLE : GONE);
            owner.tab(effectTabs[i], i == effectTab, NoutActivity.ACTIVE);
        }
        layersPanel.show(activeTab == 3 && effectTab == LAYERS && (!owner.thorBuild() || legacyLayers));
        refreshEffect();
    }

    private void refreshEffect() {
        delayType.set(effectSettings.delayField ? 1 : 0);
        fieldControls.setVisibility(effectSettings.delayField ? VISIBLE : GONE);
        reverbType.set(effectSettings.algorithm);
    }

    void startAutomation() { if (automation != null) automation.start(); }
    void stopAutomation() { if (automation != null) automation.stop(); }

    private void applyMidi(int head, NoutControlTarget parameter, int value) {
        if (!owner.controllerPositionReady()) return;
        if (parameter == NoutControlTarget.RATE) {
            owner.setMidiRate(head, value);
        } else if (parameter.isSend()) {
            setSend(head, parameter, value);
        } else if (parameter == NoutControlTarget.LEVEL) {
            if (levels[head] == value) return;
            levels[head] = value;
            updateMixer(head);
        } else if (parameter == NoutControlTarget.PAN) {
            if (pans[head] == value) return;
            pans[head] = value;
            updateMixer(head);
        } else {
            NoutPlayback.Settings config = settings[head];
            if (parameter.get.applyAsInt(config) == value) return;
            parameter.set.accept(config, value);
            updateEngine(head);
            if (head == owner.selectedHead) {
                refreshInspector();
            }
        }
    }

    private void engineFader(LinearLayout parent, String label, NoutControlTarget parameter,
                                IntFunction<String> format) {
        int max = parameter == NoutControlTarget.GRAIN_DENSITY ? owner.maxGrainDensity() : parameter.max;
        Control control = new Control(parent, label, parameter.label, parameter.min, max, format, value -> {
            parameter.set.accept(selectedSettings(), value);
            updateEngine();
        });
        engineFaders[parameter.ordinal()] = control;
    }

    private Control feedbackFader(LinearLayout row, String label, IntFunction<String> format, IntConsumer update) {
        return new Control(faderColumn(row), label, "Feedback " + label, 0, 100, format, value -> {
            update.accept(value);
            updateEngine();
        });
    }

    private NoutDropdown engineChoice(String label, String[] choices, IntConsumer update) {
        return new NoutDropdown(owner, label, choices, value -> {
            update.accept(value);
            updateEngine();
            refresh();
        });
    }

    private NoutDropdown waveChoice(LinearLayout row, String label, String[] choices, IntConsumer update) {
        LinearLayout column = faderColumn(row);
        column.addView(owner.label(label, 13, NoutActivity.INK), new LayoutParams(-1, owner.dp(24)));
        NoutDropdown dropdown = engineChoice("Wavesets " + label, choices, update);
        column.addView(dropdown.button, new LayoutParams(-1, owner.dp(44)));
        return dropdown;
    }

    private void addPage(FrameLayout content, int index, LinearLayout page) {
        if (owner.thorBuild()) {
            pages[index] = page;
            content.addView(page, new FrameLayout.LayoutParams(-1, -1));
            return;
        }
        ScrollView scroll = new ScrollView(owner);
        scroll.setFillViewport(true);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(page, new ScrollView.LayoutParams(-1, -2));
        pages[index] = scroll;
        content.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    }

    private void activate(int index) {
        activeTab = index;
        for (int page = 0; page < pages.length; page++) {
            if (pages[page] == null) continue;
            pages[page].setVisibility(page == activeTab ? View.VISIBLE : View.GONE);
            owner.tab(tabs[page], page == activeTab, NoutActivity.ACTIVE);
        }
        layersPanel.show(activeTab == 3 && effectTab == LAYERS && (!owner.thorBuild() || legacyLayers));
        refreshInspector();
    }

    @Override protected void onDetachedFromWindow() {
        if (engineDialog != null) engineDialog.dismiss();
        super.onDetachedFromWindow();
    }

    private final class PanelTabs {
        private final LinearLayout tabs;
        private final Button[] buttons;
        private final LinearLayout[] screens;

        PanelTabs(LinearLayout container, String[] labels, LinearLayout... screens) {
            this.screens = screens;
            tabs = owner.row();
            buttons = new Button[labels.length];
            for (int i = 0; i < buttons.length; i++) {
                final int index = i;
                buttons[i] = owner.selectionButton(labels[i], () -> show(index));
                owner.distribute(tabs, buttons[i]);
            }
            LayoutParams row = new LayoutParams(-1, -2);
            row.bottomMargin = owner.dp(6);
            container.addView(tabs, row);
            for (LinearLayout screen : screens) container.addView(screen, new LayoutParams(-1, -2));
            show(0);
        }

        void show(int index) {
            for (int i = 0; i < buttons.length; i++) {
                screens[i].setVisibility(i == index ? VISIBLE : GONE);
                owner.tab(buttons[i], i == index, NoutActivity.ACTIVE);
            }
        }

        void label(int index, String text) { buttons[index].setText(text); }

        void showTabs(boolean visible) {
            tabs.setVisibility(visible ? VISIBLE : GONE);
            if (!visible) show(0);
        }
    }

    private void addMixerStrip(LinearLayout mixer, int head) {
        boolean thor = owner.thorBuild();
        String name = headName(head);
        LinearLayout strip = thor ? owner.column() : owner.row();
        TextView nameLabel = owner.label(name, 15, thor ? NoutDeck.COLORS[head] : NoutActivity.INK);
        strip.addView(nameLabel, thor ? new LayoutParams(-1, owner.dp(36)) : new LayoutParams(owner.dp(28), -1));
        LinearLayout faders = thor ? strip : owner.row();
        if (!thor) strip.addView(faders, new LayoutParams(0, -2, 1));
        Control level = levelFaders[head] = new Control(thor ? faders : faderColumn(faders),
                "Level", name + " level", NoutEngine.HEAD_MIN_DB, NoutEngine.HEAD_MAX_DB,
                NoutActivity::outputText, value -> {
            levels[head] = value;
            updateMixer(head);
        });
        level.set(levels[head]);
        Control pan = panFaders[head] = new Control(thor ? faders : faderColumn(faders),
                "Pan", name + " pan", -100, 100, NoutPanels::panText, value -> {
            pans[head] = value;
            updateMixer(head);
        });
        pan.set(pans[head]);
        muteButtons[head] = owner.button("Mute", () -> {
            muted[head] = !muted[head];
            updateMixer(head);
            refreshMixer();
        });
        soloButtons[head] = owner.button("Solo", () -> {
            solo[head] = !solo[head];
            updateMixer(head);
            refreshMixer();
        });
        muteButtons[head].setContentDescription(name + " Mute");
        soloButtons[head].setContentDescription(name + " Solo");
        if (thor) {
            LinearLayout switches = owner.row();
            owner.distribute(switches, muteButtons[head]);
            owner.distribute(switches, soloButtons[head]);
            strip.addView(switches);
            LayoutParams params = new LayoutParams(0, -2, 1);
            if (head > 0) params.leftMargin = owner.dp(9);
            mixer.addView(strip, params);
        } else {
            for (Button button : new Button[] {muteButtons[head], soloButtons[head]}) {
                LayoutParams params = new LayoutParams(owner.dp(52), owner.dp(44));
                params.leftMargin = owner.dp(4);
                strip.addView(button, params);
            }
            LayoutParams params = new LayoutParams(-1, -2);
            params.bottomMargin = owner.dp(6);
            mixer.addView(strip, params);
        }
    }

    private void addSeamControls(LinearLayout mixer) {
        joinMs = Math.max(0, Math.min(NoutEngine.MAX_JOIN_MS, prefs.getInt("loopJoinMs", NoutEngine.DEFAULT_JOIN_MS)));
        seamDuck = Math.max(0, Math.min(NoutEngine.MAX_SEAM_DUCK, prefs.getInt("seamDuck", 0)));
        LinearLayout row = faderRow(mixer);
        Control join = new Control(faderColumn(row), "Loop join", "Loop join", 0, NoutEngine.MAX_JOIN_MS,
                value -> value == 0 ? "Off" : value + " ms", value -> { joinMs = value; updateSeamControls(); });
        Control duck = new Control(faderColumn(row), "Seam duck", "Seam duck", 0, NoutEngine.MAX_SEAM_DUCK,
                value -> value + "%", value -> { seamDuck = value; updateSeamControls(); });
        join.set(joinMs);
        duck.set(seamDuck);
        sendSeamControls();
    }

    private void updateSeamControls() {
        prefs.edit().putInt("loopJoinMs", joinMs).putInt("seamDuck", seamDuck).apply();
        sendSeamControls();
        owner.invalidateDeck();
    }

    private void sendSeamControls() {
        int width = joinMs, amount = seamDuck;
        owner.audio.setLoopSeam(width, amount);
    }

    private void load(int head) {
        levels[head] = bounded("level", head, NoutEngine.defaultHeadDb(head), NoutEngine.HEAD_MIN_DB, NoutEngine.HEAD_MAX_DB);
        pans[head] = bounded("pan", head, 0, -100, 100);
        muted[head] = prefs.getBoolean("mute" + head, false);
        solo[head] = prefs.getBoolean("solo" + head, false);
        sendMixer(head);
        NoutPlayback.Settings config = new NoutPlayback.Settings();
        int savedEngine = prefs.getInt("engine" + head, 0);
        if (savedEngine == WAVESETS_ID) config.mode = NoutPlayback.Mode.WAVESETS;
        else if (savedEngine == FORMANT_ID) config.mode = NoutPlayback.Mode.FORMANT;
        else if (savedEngine == PULSAR_ID) config.mode = NoutPlayback.Mode.PULSAR;
        else if (savedEngine == 1) config.mode = NoutPlayback.Mode.GRAINS;
        config.pitchLock = prefs.getBoolean("pitchLock" + head, false);
        config.fitRings = prefs.getBoolean("fitRings" + head, false);
        config.size = bounded("grainSize", head, config.size, 24, 120);
        config.density = bounded("grainDensity", head, config.density, 4, owner.maxGrainDensity());
        config.spray = bounded("grainSpray", head, config.spray, 0, 20);
        config.freeze = prefs.getBoolean("grainFreeze" + head, false);
        config.pitch = bounded("grainPitch", head, 0, -24, 24);
        config.spread = bounded("grainSpread", head, 0, 0, 100);
        config.scatter = bounded("grainScatter", head, 0, 0, 100);
        config.reverse = bounded("grainReverse", head, 0, 0, 100);
        if (owner.thorBuild()) config.grainWindow = bounded("grainWindow", head, 0, 0, NoutPulsar.WINDOWS.length - 1);
        config.waveGroup = bounded("waveGroup", head, config.waveGroup, 0, 5);
        config.waveRepeats = bounded("waveRepeats", head, config.waveRepeats, 1, 16);
        config.waveStride = bounded("waveStride", head, config.waveStride, 1, 16);
        config.waveAdvance = bounded("waveAdvance", head, 0, 0, NoutWavesets.ADVANCE.length - 1);
        config.waveOrder = bounded("waveOrder", head, 0, 0, NoutWavesets.ORDER.length - 1);
        config.waveProcess = bounded("waveProcess", head, 0, 0, NoutWavesets.PROCESS.length - 1);
        config.waveDetail = bounded("waveDetail", head, 0, 0, NoutWavesets.DETAIL.length - 1);
        config.waveDepth = bounded("waveDepth", head, 0, 0, 100);
        config.formantPitch = bounded("formantPitch", head, 0, -24, 24);
        config.formantShift = bounded("formantShift", head, 0, -24, 24);
        config.formantTune = bounded("formantTune", head, 0, 0, 100);
        config.formantNote = bounded("formantNote", head, config.formantNote, 36, 84);
        config.formantSmooth = bounded("formantSmooth", head, config.formantSmooth, 5, 200);
        config.formantRough = bounded("formantRough", head, 0, 0, 100);
        config.formantSub = bounded("formantSub", head, 0, 0, 100);
        config.formantFreeze = prefs.getBoolean("formantFreeze" + head, false);
        NoutPulsar.Controls pulsar = config.pulsar;
        pulsar.rate = bounded("pulseRate", head, pulsar.rate, 0, NoutPulsar.SLIDER_STEPS);
        pulsar.form = bounded("pulseForm", head, pulsar.form, 0, NoutPulsar.SLIDER_STEPS);
        pulsar.size = bounded("pulseSize", head, pulsar.size, 0, NoutPulsar.SLIDER_STEPS);
        pulsar.window = bounded("pulseWindow", head, 0, 0, NoutPulsar.WINDOWS.length - 1);
        pulsar.burst = bounded("pulseBurst", head, 0, 0, NoutPulsar.BURSTS.length - 1);
        pulsar.skew = bounded("pulseSkew", head, 50, 0, 100);
        pulsar.omit = bounded("pulseOmit", head, 0, 0, 100);
        pulsar.jitter = bounded("pulseJitter", head, 0, 0, 100);
        pulsar.spray = bounded("pulseSpray", head, 0, 0, 100);
        pulsar.reverse = bounded("pulseReverse", head, 0, 0, 100);
        pulsar.hold = prefs.getBoolean("pulseHold" + head, false);
        config.feedbackSource = bounded("feedbackSource", head, 0, 0, 3);
        config.fissureMaterial = bounded("fissureMaterial", head, 0, 0, MATERIALS.length - 1);
        config.fissurePressure = bounded("fissurePressure", head, config.fissurePressure, 0, 100);
        config.fissureMass = bounded("fissureMass", head, config.fissureMass, 0, 100);
        config.fissureEdge = bounded("fissureEdge", head, config.fissureEdge, 0, 100);
        config.fissureDecay = bounded("fissureDecay", head, config.fissureDecay, 0, 100);
        config.fissureMemory = bounded("fissureMemory", head, config.fissureMemory, 0, 100);
        config.fissureThreshold = bounded("fissureThreshold", head, config.fissureThreshold, 0, 100);
        config.feedbackThreshold = bounded("feedbackThreshold", head, config.feedbackThreshold, 0, NoutPlayback.MAX_REGEN_PERCENT);
        config.feedbackTime = bounded("feedbackTime", head, config.feedbackTime, 0, 100);
        config.feedbackRegen = bounded("feedbackRegen", head, config.feedbackRegen, 0, 100);
        config.feedbackDrive = bounded("feedbackDrive", head, config.feedbackDrive, 0, 100);
        config.feedbackDamp = bounded("feedbackDamp", head, config.feedbackDamp, 0, 100);
        settings[head] = config;
        sendEngine(head, false);
    }

    private int bounded(String key, int head, int fallback, int lo, int hi) {
        return Math.max(lo, Math.min(hi, prefs.getInt(key + head, fallback)));
    }

    private int displayedValue(int head, NoutControlTarget target, int base) {
        return Math.round(owner.audio.liveControl(head, target, base));
    }

    float effectiveRate(int head, float base) {
        return owner.audio.liveControl(head, NoutControlTarget.RATE, base * 40f) / 40f;
    }

    private void showMixer(int head) {
        if (levelFaders[head] != null) {
            int level = levels[head];
            levelFaders[head].show(level, displayedValue(head, NoutControlTarget.LEVEL, level));
        }
        if (panFaders[head] != null) {
            int pan = pans[head];
            panFaders[head].show(pan, displayedValue(head, NoutControlTarget.PAN, pan));
        }
    }

    private void sendMixer(int head) {
        owner.audio.setMixer(head, levels[head], pans[head], muted[head], solo[head]);
        showMixer(head);
    }

    private void updateMixer(int head) {
        prefs.edit().putInt("level" + head, levels[head]).putInt("pan" + head, pans[head]).putBoolean("mute" + head, muted[head])
                .putBoolean("solo" + head, solo[head]).apply();
        sendMixer(head);
    }

    private void sendEngine(int head, boolean auditionCrossing) {
        NoutPlayback.Settings config = settings[head];
        NoutPlayback.Mode mode = config.mode;
        int threshold = config.exciterThreshold(mode);
        boolean above = mode.isExciter() && threshold > 0 && config.exciterBase(mode) >= threshold;
        boolean crossed = above && (sentMode[head] != mode || !aboveThreshold[head]);
        sentMode[head] = mode;
        aboveThreshold[head] = above;
        owner.audio.setPlayback(head, new NoutPlayback.Settings(config));
        if (auditionCrossing && crossed && audible(head)) owner.previewExciter(head);
        if (head == owner.selectedHead) refreshEngineFaders();
    }

    private static String thresholdLabel(int value) { return value == 0 ? "Off" : value + "%"; }

    private void refreshEngineFaders() {
        int head = owner.selectedHead;
        NoutPlayback.Settings base = selectedSettings();
        if (base == null) return;
        for (NoutControlTarget parameter : NoutControlTarget.ALL) {
            Control control = engineFaders[parameter.ordinal()];
            if (control == null) continue;
            int position = parameter.get.applyAsInt(base);
            int live = displayedValue(head, parameter, position);
            control.show(position, live);
            parameter.set.accept(preview, live);
        }
        preview.pulsar.window = base.pulsar.window;
        preview.pulsar.burst = base.pulsar.burst;
        preview.pulsar.hold = base.pulsar.hold;
    }

    private NoutPlayback.Settings selectedSettings() { return settings[owner.selectedHead]; }
    NoutPulsar.Controls pulsarControls() { return selectedSettings().pulsar; }
    int grainWindow() { return selectedSettings().grainWindow; }
    int grainSize() { return preview.size; }
    NoutPulsar.Controls pulsarPreview() { return preview.pulsar; }

    static String pulseValue(double value, String unit) {
        return String.format(Locale.US, value < 10 ? "%.2f %s" : value < 1000 ? "%.1f %s" : "%.0f %s", value, unit);
    }

    private void updateEngine() { updateEngine(owner.selectedHead); }

    private void updateEngine(int head) {
        NoutPlayback.Settings config = settings[head];
        int savedEngine = config.mode.ordinal();
        if (config.mode == NoutPlayback.Mode.WAVESETS) savedEngine = WAVESETS_ID;
        if (config.mode == NoutPlayback.Mode.FORMANT) savedEngine = FORMANT_ID;
        if (config.mode == NoutPlayback.Mode.PULSAR) savedEngine = PULSAR_ID;
        if (config.mode == NoutPlayback.Mode.FEEDBACK) savedEngine = FEEDBACK_ID;
        if (config.mode == NoutPlayback.Mode.FISSURE) savedEngine = FISSURE_ID;
        NoutPulsar.Controls pulsar = config.pulsar;
        prefs.edit().putInt("engine" + head, savedEngine)
                .putBoolean("pitchLock" + head, config.pitchLock).putBoolean("fitRings" + head, config.fitRings)
                .putInt("grainSize" + head, config.size)
                .putInt("grainDensity" + head, config.density).putInt("grainSpray" + head, config.spray)
                .putBoolean("grainFreeze" + head, config.freeze).putInt("grainPitch" + head, config.pitch)
                .putInt("grainSpread" + head, config.spread).putInt("grainScatter" + head, config.scatter)
                .putInt("grainReverse" + head, config.reverse)
                .putInt("grainWindow" + head, config.grainWindow)
                .putInt("waveGroup" + head, config.waveGroup).putInt("waveRepeats" + head, config.waveRepeats)
                .putInt("waveStride" + head, config.waveStride).putInt("waveAdvance" + head, config.waveAdvance)
                .putInt("waveOrder" + head, config.waveOrder).putInt("waveProcess" + head, config.waveProcess)
                .putInt("waveDepth" + head, config.waveDepth).putInt("waveDetail" + head, config.waveDetail)
                .putInt("formantPitch" + head, config.formantPitch).putInt("formantShift" + head, config.formantShift)
                .putInt("formantTune" + head, config.formantTune).putInt("formantNote" + head, config.formantNote)
                .putInt("formantSmooth" + head, config.formantSmooth).putInt("formantRough" + head, config.formantRough)
                .putInt("formantSub" + head, config.formantSub).putBoolean("formantFreeze" + head, config.formantFreeze)
                .putInt("pulseRate" + head, pulsar.rate).putInt("pulseForm" + head, pulsar.form)
                .putInt("pulseSize" + head, pulsar.size).putInt("pulseWindow" + head, pulsar.window)
                .putInt("pulseBurst" + head, pulsar.burst).putInt("pulseSkew" + head, pulsar.skew)
                .putInt("pulseOmit" + head, pulsar.omit).putInt("pulseJitter" + head, pulsar.jitter)
                .putInt("pulseSpray" + head, pulsar.spray).putInt("pulseReverse" + head, pulsar.reverse)
                .putBoolean("pulseHold" + head, pulsar.hold)
                .putInt("feedbackTime" + head, config.feedbackTime).putInt("feedbackRegen" + head, config.feedbackRegen)
                .putInt("feedbackDrive" + head, config.feedbackDrive).putInt("feedbackDamp" + head, config.feedbackDamp)
                .putInt("feedbackSource" + head, config.feedbackSource)
                .putInt("fissureMaterial" + head, config.fissureMaterial)
                .putInt("fissurePressure" + head, config.fissurePressure)
                .putInt("fissureMass" + head, config.fissureMass)
                .putInt("fissureEdge" + head, config.fissureEdge)
                .putInt("fissureDecay" + head, config.fissureDecay)
                .putInt("fissureMemory" + head, config.fissureMemory)
                .putInt("fissureThreshold" + head, config.fissureThreshold)
                .putInt("feedbackThreshold" + head, config.feedbackThreshold).apply();
        sendEngine(head, true);
    }

    void refresh() {
        refreshMixer();
        refreshEngineFaders();
        NoutPlayback.Settings config = selectedSettings();
        if (engineSettingsTabs != null) {
            int mode = config.mode.ordinal();
            for (int i = 0; i < engineDetails.length; i++) {
                if (engineDetails[i] != null) engineDetails[i].setVisibility(i == mode ? VISIBLE : GONE);
            }
            switch (config.mode) {
                case GRAINS: engineSettingsTabs.label(0, "Grains"); engineSettingsTabs.label(1, "Tone"); break;
                case WAVESETS: engineSettingsTabs.label(0, "Wavesets"); engineSettingsTabs.label(1, "Process"); break;
                case FORMANT: engineSettingsTabs.label(0, "Pitch"); engineSettingsTabs.label(1, "Texture"); break;
                case PULSAR: engineSettingsTabs.label(0, "Pulse"); engineSettingsTabs.label(1, "Variation"); break;
                default: break;
            }
            engineSettingsTabs.showTabs(config.mode != NoutPlayback.Mode.LOOP
                    && !config.mode.isExciter());
            if (engineDialogTitle != null) engineDialogTitle.setText(engineSettingsTitle().toUpperCase(Locale.ROOT));
        }
        for (int head = 0; head < headSelect.length; head++) {
            owner.tab(headSelect[head], head == owner.selectedHead,
                    owner.thorBuild() ? NoutDeck.COLORS[head] : NoutActivity.ACTIVE);
        }
        if (soundEngineButton != null) soundEngineButton.setText(ENGINES[config.mode.ordinal()] + " ▾");
        for (int engine = 0; engine < engineChoices.length; engine++) {
            if (engineChoices[engine] != null) owner.tab(engineChoices[engine], engine == config.mode.ordinal(), NoutActivity.ACTIVE);
        }
        loopPage.setVisibility(config.mode == NoutPlayback.Mode.LOOP ? View.VISIBLE : View.GONE);
        owner.shade(pitchLock, config.pitchLock, NoutActivity.ACTIVE);
        owner.shade(fitRings, config.fitRings, NoutActivity.ACTIVE);
        pitchLock.setContentDescription(config.pitchLock ? "Pitch lock on" : "Pitch lock off");
        fitRings.setContentDescription(config.fitRings ? "Fit rings to A on" : "Fit rings to A off");
        grainsPage.setVisibility(config.mode == NoutPlayback.Mode.GRAINS ? View.VISIBLE : View.GONE);
        owner.shade(freeze, config.freeze, NoutActivity.ACTIVE);
        if (grainWindow != null) {
            grainWindow.set(config.grainWindow);
            grainWindow.button.setVisibility(config.mode == NoutPlayback.Mode.GRAINS ? VISIBLE : GONE);
            pulseWindow.button.setVisibility(config.mode == NoutPlayback.Mode.PULSAR ? VISIBLE : GONE);
        }
        wavesPage.setVisibility(config.mode == NoutPlayback.Mode.WAVESETS ? View.VISIBLE : View.GONE);
        waveAdvance.set(config.waveAdvance);
        waveOrder.set(config.waveOrder);
        waveProcess.set(config.waveProcess);
        waveDetail.set(config.waveDetail);
        formantPage.setVisibility(config.mode == NoutPlayback.Mode.FORMANT ? View.VISIBLE : View.GONE);
        owner.shade(formantFreeze, config.formantFreeze, NoutActivity.ACTIVE);
        pulsarPage.setVisibility(config.mode == NoutPlayback.Mode.PULSAR ? View.VISIBLE : View.GONE);
        NoutPulsar.Controls pulsar = config.pulsar;
        pulseWindow.set(pulsar.window);
        pulseBurst.set(pulsar.burst);
        owner.shade(pulseHold, pulsar.hold, NoutActivity.ACTIVE);
        pulseHold.setContentDescription(pulsar.hold ? "Pulsar source hold on" : "Pulsar source hold off");
        boolean fissure = config.mode == NoutPlayback.Mode.FISSURE;
        fissurePage.setVisibility(fissure ? VISIBLE : GONE);
        if (fissureStrike != null) {
            fissureStrike.setVisibility(fissure ? VISIBLE : GONE);
            fissureBreak.setVisibility(fissure ? VISIBLE : GONE);
            fissureDamp.setVisibility(fissure ? VISIBLE : GONE);
        }
        if (fissure) fissureMaterial.set(config.fissureMaterial);
        boolean feedback = config.mode == NoutPlayback.Mode.FEEDBACK;
        feedbackPage.setVisibility(feedback ? VISIBLE : GONE);
        if (feedbackInject != null) {
            feedbackInject.setVisibility(feedback ? VISIBLE : GONE);
            feedbackCut.setVisibility(feedback ? VISIBLE : GONE);
        }
        if (feedback) {
            feedbackSource.set(config.feedbackSource);
            feedbackTime.set(config.feedbackTime);
            feedbackRegen.set(config.feedbackRegen);
            feedbackDrive.set(config.feedbackDrive);
            feedbackDamp.set(config.feedbackDamp);
        }
        refreshEffect();
        refreshInspector();
    }

    private void refreshMixer() {
        for (int head = 0; head < muted.length; head++) {
            owner.shade(muteButtons[head], muted[head], NoutActivity.RECORD);
            owner.shade(soloButtons[head], solo[head], NoutActivity.ACTIVE);
        }
        owner.invalidateDeck();
    }

    boolean audible(int head) {
        boolean anySolo = false;
        for (boolean enabled : solo) anySolo |= enabled;
        return !muted[head] && (!anySolo || solo[head]);
    }

    private static String headName(int head) { return "H" + (head + 1); }

    private static String panText(int pan) {
        if (pan == 0) return "C";
        return (pan < 0 ? "L" : "R") + Math.abs(pan);
    }

    private LinearLayout faderRow(LinearLayout page) {
        LinearLayout row = owner.row();
        page.addView(row);
        return row;
    }

    private LinearLayout faderColumn(LinearLayout row) {
        LinearLayout column = owner.column();
        LayoutParams params = new LayoutParams(0, -2, 1);
        if (row.getChildCount() != 0) params.leftMargin = owner.dp(8);
        row.addView(column, params);
        return column;
    }

    private final class Control {
        final NoutSlider slider;
        final TextView value;
        final IntFunction<String> format;
        final int minimum;
        private int shown = Integer.MIN_VALUE;

        Control(LinearLayout page, String name, String description, int min, int max,
                IntFunction<String> format, IntConsumer update) {
            minimum = min;
            this.format = format;
            LinearLayout label = owner.row();
            boolean thor = owner.thorBuild();
            if (thor) owner.panelRule(page, 0, owner.dp(2));
            TextView caption = owner.label(name, thor ? 12 : 13, thor ? NoutActivity.MUTED : NoutActivity.INK);
            caption.setAllCaps(thor);
            label.addView(caption);
            value = owner.label("", 13, NoutActivity.ACTIVE);
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            label.addView(value, new LayoutParams(0, -1, 1));
            page.addView(label, new LayoutParams(-1, owner.dp(22)));
            slider = new NoutSlider(owner);
            slider.setContentDescription(description);
            slider.setMax(max - min);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (!fromUser) return;
                    int position = progress + minimum;
                    show(position, position);
                    update.accept(position);
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
            page.addView(slider, new LayoutParams(-1, owner.dp(thor ? 36 : 39)));
        }

        void set(int position) { show(position, position); }

        void show(int base, int live) {
            slider.showValue(base - minimum, live - minimum);
            if (shown != live) {
                shown = live;
                value.setText(format.apply(live));
            }
        }
    }
}
