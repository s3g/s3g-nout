package com.s3g.nout;

import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Pages in the right-hand square. The deck and transport remain mounted. */
final class NoutPanels extends LinearLayout {
    private static final String[] TABS = {"Deck", "Mixer", "Engine", "FX"};
    private static final String[] ENGINES = {"Loop", "Grains", "Wavesets", "Formant"};
    // ID 2 belonged to Cutups in older drafts.
    private static final int WAVESETS_ID = 3, FORMANT_ID = 4;
    private static final String[] NOTES = {"C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B"};
    private final NoutActivity owner;
    private final SharedPreferences prefs;
    private final ScrollView[] pages = new ScrollView[TABS.length];
    private final Button[] tabs = new Button[TABS.length];
    private final Button[] engineChoices = new Button[ENGINES.length];
    private final NoutPlayback.Settings[] settings = new NoutPlayback.Settings[NoutEngine.COUNT];
    private final Button[] headSelect = new Button[NoutEngine.COUNT];
    private final Button[] muteButtons = new Button[NoutEngine.COUNT], soloButtons = new Button[NoutEngine.COUNT];
    private final int[] levels = new int[NoutEngine.COUNT], pans = new int[NoutEngine.COUNT];
    private final boolean[] muted = new boolean[NoutEngine.COUNT], solo = new boolean[NoutEngine.COUNT];
    private final LinearLayout grainsPage, wavesPage, formantPage;
    private final Button freeze;
    private final Control size, density, spray, pitch, spread, scatter, reverse;
    private final Control waveGroup, waveRepeats, waveStride, waveDepth;
    private final Button waveAdvance, waveOrder, waveProcess, waveDetail, formantFreeze;
    private final Control formantPitch, formantShift, formantLock, formantNote;
    private final Control formantSmooth, formantRough, formantSub;
    private int joinMs, seamDuck;
    private int activeTab;
    private final NoutInspector inspector;
    private final NoutEffects.Settings effectSettings = new NoutEffects.Settings();
    private final LinearLayout[] effectPages = new LinearLayout[4];
    private final Button[] effectTabs = new Button[4];
    private final Button[] colorHeads = new Button[NoutEngine.COUNT];
    private Control colorTone, colorDrive;
    private Button reverbType;
    private TextView delayMeter, reverbMeter;
    private int effectTab;

    NoutPanels(NoutActivity owner, SharedPreferences prefs, LinearLayout deckControls) {
        super(owner);
        this.owner = owner;
        this.prefs = prefs;
        setOrientation(VERTICAL);
        setBackgroundColor(NoutActivity.PANEL);
        setPadding(owner.dp(14), owner.dp(9), owner.dp(14), owner.dp(9));

        LinearLayout strip = owner.row();
        for (int tab = 0; tab < TABS.length; tab++) {
            final int index = tab;
            tabs[tab] = owner.button(TABS[tab], () -> activate(index));
            owner.distribute(strip, tabs[tab]);
        }
        addView(strip);
        FrameLayout content = new FrameLayout(owner);
        LayoutParams contentParams = new LayoutParams(-1, 0, 1);
        contentParams.topMargin = owner.dp(8);
        addView(content, contentParams);
        LinearLayout mixer = owner.column();
        LinearLayout engines = owner.column();
        addPage(content, 0, deckControls);
        addPage(content, 1, mixer);
        addPage(content, 2, engines);
        LinearLayout effects = owner.column();
        addPage(content, 3, effects);

        for (int index = 0; index < NoutEngine.COUNT; index++) {
            load(index);
            addMixerRow(mixer, index);
        }
        owner.buildOutputControl(mixer);
        addSeamControls(mixer);

        LinearLayout heads = owner.row();
        for (int index = 0; index < headSelect.length; index++) {
            final int head = index;
            headSelect[head] = owner.button(headName(head), () -> owner.selectHead(head));
            owner.distribute(heads, headSelect[head]);
        }
        engines.addView(heads);
        LinearLayout choices = owner.row();
        LayoutParams choiceParams = new LayoutParams(-1, -2);
        choiceParams.topMargin = owner.dp(8);
        choiceParams.bottomMargin = owner.dp(12);
        for (NoutPlayback.Mode mode : NoutPlayback.Mode.values()) {
            int index = mode.ordinal();
            engineChoices[index] = owner.button(ENGINES[index], () -> {
                selectedSettings().mode = mode;
                updateEngine();
                refresh();
            });
            owner.distribute(choices, engineChoices[index]);
        }
        engines.addView(choices, choiceParams);
        inspector = new NoutInspector(owner, this);
        LayoutParams inspectParams = new LayoutParams(-1, owner.dp(104));
        inspectParams.bottomMargin = owner.dp(10);
        engines.addView(inspector, inspectParams);
        grainsPage = owner.column();
        engines.addView(grainsPage);
        LinearLayout envelope = faderRow(grainsPage);
        size = new Control(faderColumn(envelope), "Size", "Grain size", 24, 120, value -> value + " ms", value -> {
            selectedSettings().size = value;
            updateEngine();
        });
        density = new Control(faderColumn(envelope), "Density", "Grain density", 4, 32, value -> value + "/s", value -> {
            selectedSettings().density = value;
            updateEngine();
        });
        LinearLayout timing = faderRow(grainsPage);
        spray = new Control(faderColumn(timing), "Spray", "Grain position spray", 0, 20, value -> value + "%", value -> {
            selectedSettings().spray = value;
            updateEngine();
        });
        scatter = new Control(faderColumn(timing), "Timing scatter", "Grain timing scatter", 0, 100, value -> value + "%", value -> {
            selectedSettings().scatter = value;
            updateEngine();
        });
        LinearLayout tone = faderRow(grainsPage);
        pitch = new Control(faderColumn(tone), "Pitch", "Grain pitch", -24, 24, value -> value + " st", value -> {
            selectedSettings().pitch = value;
            updateEngine();
        });
        reverse = new Control(faderColumn(tone), "Reverse chance", "Grain reverse chance", 0, 100, value -> value + "%", value -> {
            selectedSettings().reverse = value;
            updateEngine();
        });
        spread = new Control(grainsPage, "Stereo spread", "Grain stereo spread", 0, 100, value -> value + "%", value -> {
            selectedSettings().spread = value;
            updateEngine();
        });
        freeze = owner.button("Freeze", () -> {
            selectedSettings().freeze = !selectedSettings().freeze;
            updateEngine();
            refresh();
        });
        grainsPage.addView(freeze, new LayoutParams(-1, owner.dp(44)));
        wavesPage = owner.column();
        engines.addView(wavesPage);
        LinearLayout group = faderRow(wavesPage);
        waveGroup = new Control(faderColumn(group), "Group", "Waveset group", 0, 5,
                value -> (1 << value) + (value == 0 ? " cycle" : " cycles"), value -> {
                    selectedSettings().waveGroup = value;
                    updateEngine();
                });
        waveRepeats = new Control(faderColumn(group), "Repeats", "Waveset repeats", 1, 16, String::valueOf,
                value -> { selectedSettings().waveRepeats = value; updateEngine(); });
        LinearLayout timingWaves = faderRow(wavesPage);
        waveStride = new Control(faderColumn(timingWaves), "Stride", "Waveset stride", 1, 16, String::valueOf,
                value -> { selectedSettings().waveStride = value; updateEngine(); });
        waveDepth = new Control(faderColumn(timingWaves), "Depth", "Waveset process depth", 0, 100,
                value -> value + "%", value -> { selectedSettings().waveDepth = value; updateEngine(); });
        LinearLayout timingChoices = faderRow(wavesPage);
        waveAdvance = waveChoice(timingChoices, "Advance", NoutWavesets.ADVANCE,
                value -> selectedSettings().waveAdvance = value);
        waveOrder = waveChoice(timingChoices, "Order", NoutWavesets.ORDER,
                value -> selectedSettings().waveOrder = value);
        LinearLayout processChoices = faderRow(wavesPage);
        waveProcess = waveChoice(processChoices, "Process", NoutWavesets.PROCESS,
                value -> selectedSettings().waveProcess = value);
        waveDetail = waveChoice(processChoices, "Detail", NoutWavesets.DETAIL,
                value -> selectedSettings().waveDetail = value);
        formantPage = owner.column();
        engines.addView(formantPage);
        LinearLayout transpose = faderRow(formantPage);
        formantPitch = new Control(faderColumn(transpose), "Pitch", "Formant pitch", -24, 24,
                value -> value + " st", value -> { selectedSettings().formantPitch = value; updateEngine(); });
        formantShift = new Control(faderColumn(transpose), "Formant shift", "Formant shift", -24, 24,
                value -> value + " st", value -> { selectedSettings().formantShift = value; updateEngine(); });
        LinearLayout lock = faderRow(formantPage);
        formantLock = new Control(faderColumn(lock), "Pitch lock", "Formant pitch lock", 0, 100,
                value -> value + "%", value -> { selectedSettings().formantTune = value; updateEngine(); });
        formantNote = new Control(faderColumn(lock), "Target note", "Formant target note", 36, 84,
                value -> NOTES[value % 12] + (value / 12 - 1),
                value -> { selectedSettings().formantNote = value; updateEngine(); });
        LinearLayout articulation = faderRow(formantPage);
        formantRough = new Control(faderColumn(articulation), "Roughness", "Formant roughness", 0, 100,
                value -> value + "%", value -> { selectedSettings().formantRough = value; updateEngine(); });
        formantSub = new Control(faderColumn(articulation), "Subharmonic", "Formant subharmonic", 0, 100,
                value -> value + "%", value -> { selectedSettings().formantSub = value; updateEngine(); });
        formantSmooth = new Control(formantPage, "Smoothing", "Formant smoothing", 5, 200,
                value -> value + " ms", value -> { selectedSettings().formantSmooth = value; updateEngine(); });
        formantFreeze = owner.button("Freeze", () -> {
            NoutPlayback.Settings config = selectedSettings();
            config.formantFreeze = !config.formantFreeze;
            if (config.formantFreeze) owner.captureFormantPosition();
            updateEngine();
            refresh();
        });
        formantFreeze.setContentDescription("Freeze Formant position");
        formantPage.addView(formantFreeze, new LayoutParams(-1, owner.dp(44)));
        buildEffects(effects);
        activate(0);
        refresh();
    }

    NoutPlayback.Mode engineMode(int head) { return settings[head].mode; }
    int loopJoin() { return joinMs; }
    int seamDuck() { return seamDuck; }

    void refreshInspector() {
        if (activeTab == 2) inspector.invalidate();
        if (activeTab == 3 && effectTab < 2) {
            boolean reverb = effectTab == 1;
            TextView meter = reverb ? reverbMeter : delayMeter;
            float peak = owner.audio.playing ? owner.audio.engine.fxPeak(reverb) : 0;
            String value = peak < .000031f ? "Return —"
                    : "Return " + Math.round(20 * Math.log10(peak)) + " dBFS";
            if (!value.contentEquals(meter.getText())) meter.setText(value);
        }
    }

    private void buildEffects(LinearLayout root) {
        final String[] names = {"Delay", "Reverb", "Color", "Tape"};
        LinearLayout strips = owner.row();
        root.addView(strips);
        for (int i = 0; i < names.length; i++) {
            final int page = i;
            effectTabs[i] = owner.button(names[i], () -> activateEffect(page));
            owner.distribute(strips, effectTabs[i]);
        }
        for (int i = 0; i < names.length; i++) {
            effectPages[i] = owner.column();
            LayoutParams page = new LayoutParams(-1, -2);
            page.topMargin = owner.dp(12);
            root.addView(effectPages[i], page);
        }
        LinearLayout delay = effectPages[0], room = effectPages[1], color = effectPages[2], tape = effectPages[3];
        addSends(delay, "Delay", "fxDelaySend", effectSettings.delay);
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
        delayMeter = owner.label("Return —", 12, NoutActivity.MUTED);
        delay.addView(delayMeter, new LayoutParams(-1, owner.dp(25)));

        addSends(room, "Reverb", "fxReverbSend", effectSettings.reverb);
        effectSettings.algorithm = Math.min(1, Math.max(0, prefs.getInt("fxReverbType", NoutEffects.ROOM)));
        reverbType = owner.button("", () -> {
            effectSettings.algorithm = 1 - effectSettings.algorithm;
            saveEffect("fxReverbType", effectSettings.algorithm);
            refreshEffect();
        });
        room.addView(reverbType, new LayoutParams(-1, owner.dp(39)));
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

        LinearLayout heads = faderRow(color);
        for (int i = 0; i < colorHeads.length; i++) {
            final int index = i;
            effectSettings.tone[i] = bounded("fxTone", i, 0, -100, 100);
            effectSettings.drive[i] = bounded("fxDrive", i, 0, 0, 100);
            colorHeads[i] = owner.button(headName(i), () -> owner.selectHead(index));
            owner.distribute(heads, colorHeads[i]);
        }
        LinearLayout shaping = faderRow(color);
        colorTone = new Control(faderColumn(shaping), "Tone", "Head tone", -100, 100,
                value -> value == 0 ? "Flat" : value + "%", value -> {
                    effectSettings.tone[owner.selectedHead] = value;
                    saveEffect("fxTone" + owner.selectedHead, value);
                });
        colorDrive = new Control(faderColumn(shaping), "Drive", "Head drive", 0, 100,
                value -> value + "%", value -> {
                    effectSettings.drive[owner.selectedHead] = value;
                    saveEffect("fxDrive" + owner.selectedHead, value);
                });

        LinearLayout wear = faderRow(tape);
        percent(faderColumn(wear), "Age", "Tape age", "fxTapeAge", 100, effectSettings.tapeAge,
                value -> effectSettings.tapeAge = value);
        percent(faderColumn(wear), "Wow", "Tape wow", "fxTapeWow", 100, effectSettings.tapeWow,
                value -> effectSettings.tapeWow = value);
        percent(tape, "Mix", "Tape mix", "fxTapeMix", 100, effectSettings.tapeMix,
                value -> effectSettings.tapeMix = value);
        activateEffect(0);
        sendEffects();
    }

    private void addSends(LinearLayout page, String bus, String key, int[] values) {
        for (int head = 0; head < NoutEngine.COUNT; head += 2) {
            LinearLayout row = faderRow(page);
            for (int i = head; i < head + 2; i++) {
                final int index = i;
                percent(faderColumn(row), headName(i) + " send", headName(i) + " " + bus + " send",
                        key + i, 100, 0, value -> values[index] = value);
            }
        }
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
        NoutEffects.Settings settings = new NoutEffects.Settings(effectSettings);
        owner.audio.command(() -> owner.audio.engine.setEffects(settings));
    }

    private void activateEffect(int index) {
        effectTab = index;
        for (int i = 0; i < effectPages.length; i++) {
            effectPages[i].setVisibility(i == effectTab ? VISIBLE : GONE);
            owner.shade(effectTabs[i], i == effectTab, NoutActivity.ACTIVE);
        }
        refreshEffect();
    }

    private void refreshEffect() {
        for (int i = 0; i < colorHeads.length; i++) {
            owner.shade(colorHeads[i], i == owner.selectedHead, NoutActivity.ACTIVE);
        }
        colorTone.set(effectSettings.tone[owner.selectedHead]);
        colorDrive.set(effectSettings.drive[owner.selectedHead]);
        boolean plate = effectSettings.algorithm == NoutEffects.PLATE;
        reverbType.setText(plate ? "Plate" : "Room");
        reverbType.setContentDescription(plate ? "Reverb algorithm Plate" : "Reverb algorithm Room");
    }

    private Button waveChoice(LinearLayout row, String label, String[] choices, IntConsumer update) {
        LinearLayout column = faderColumn(row);
        column.addView(owner.label(label, 13, NoutActivity.INK), new LayoutParams(-1, owner.dp(24)));
        Button button = owner.button("", () -> new android.app.AlertDialog.Builder(owner)
                .setTitle(label).setItems(choices, (dialog, value) -> {
                    update.accept(value);
                    updateEngine();
                    refresh();
                }).setNegativeButton("Cancel", null).show());
        column.addView(button, new LayoutParams(-1, owner.dp(44)));
        return button;
    }

    private void addPage(FrameLayout content, int index, LinearLayout page) {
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
            pages[page].setVisibility(page == activeTab ? View.VISIBLE : View.GONE);
            owner.shade(tabs[page], page == activeTab, NoutActivity.ACTIVE);
        }
        refreshInspector();
    }

    private void addMixerRow(LinearLayout mixer, int head) {
        String name = headName(head);
        LinearLayout row = owner.row();
        TextView nameLabel = owner.label(name, 14, NoutActivity.INK);
        row.addView(nameLabel, new LayoutParams(owner.dp(28), -1));
        LinearLayout faders = owner.row();
        row.addView(faders, new LayoutParams(0, -2, 1));
        Control level = new Control(faderColumn(faders), "Level", name + " level", NoutEngine.HEAD_MIN_DB, NoutEngine.HEAD_MAX_DB,
                NoutActivity::outputText, value -> {
            levels[head] = value;
            updateMixer(head);
        });
        level.set(levels[head]);
        Control pan = new Control(faderColumn(faders), "Pan", name + " pan", -100, 100, NoutPanels::panText, value -> {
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
        for (Button button : new Button[] {muteButtons[head], soloButtons[head]}) {
            LayoutParams params = new LayoutParams(owner.dp(52), owner.dp(44));
            params.leftMargin = owner.dp(4);
            row.addView(button, params);
        }
        LayoutParams params = new LayoutParams(-1, -2);
        params.bottomMargin = owner.dp(6);
        mixer.addView(row, params);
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
        owner.audio.command(() -> owner.audio.engine.setLoopSeam(width, amount));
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
        else if (savedEngine == 1) config.mode = NoutPlayback.Mode.GRAINS;
        config.size = bounded("grainSize", head, config.size, 24, 120);
        config.density = bounded("grainDensity", head, config.density, 4, 32);
        config.spray = bounded("grainSpray", head, config.spray, 0, 20);
        config.freeze = prefs.getBoolean("grainFreeze" + head, false);
        config.pitch = bounded("grainPitch", head, 0, -24, 24);
        config.spread = bounded("grainSpread", head, 0, 0, 100);
        config.scatter = bounded("grainScatter", head, 0, 0, 100);
        config.reverse = bounded("grainReverse", head, 0, 0, 100);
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
        settings[head] = config;
        sendEngine(head);
    }

    private int bounded(String key, int head, int fallback, int lo, int hi) {
        return Math.max(lo, Math.min(hi, prefs.getInt(key + head, fallback)));
    }

    private void sendMixer(int head) {
        int level = levels[head], pan = pans[head];
        boolean mute = muted[head], isSolo = solo[head];
        owner.audio.command(() -> owner.audio.engine.setMixer(head, level, pan, mute, isSolo));
    }

    private void updateMixer(int head) {
        prefs.edit().putInt("level" + head, levels[head]).putInt("pan" + head, pans[head]).putBoolean("mute" + head, muted[head])
                .putBoolean("solo" + head, solo[head]).apply();
        sendMixer(head);
    }

    private void sendEngine(int head) {
        NoutPlayback.Settings config = new NoutPlayback.Settings(settings[head]);
        owner.audio.command(() -> owner.audio.engine.setPlayback(head, config));
    }

    private NoutPlayback.Settings selectedSettings() { return settings[owner.selectedHead]; }

    private void updateEngine() {
        int head = owner.selectedHead;
        NoutPlayback.Settings config = settings[head];
        int savedEngine = config.mode.ordinal();
        if (config.mode == NoutPlayback.Mode.WAVESETS) savedEngine = WAVESETS_ID;
        if (config.mode == NoutPlayback.Mode.FORMANT) savedEngine = FORMANT_ID;
        prefs.edit().putInt("engine" + head, savedEngine).putInt("grainSize" + head, config.size)
                .putInt("grainDensity" + head, config.density).putInt("grainSpray" + head, config.spray)
                .putBoolean("grainFreeze" + head, config.freeze).putInt("grainPitch" + head, config.pitch)
                .putInt("grainSpread" + head, config.spread).putInt("grainScatter" + head, config.scatter)
                .putInt("grainReverse" + head, config.reverse)
                .putInt("waveGroup" + head, config.waveGroup).putInt("waveRepeats" + head, config.waveRepeats)
                .putInt("waveStride" + head, config.waveStride).putInt("waveAdvance" + head, config.waveAdvance)
                .putInt("waveOrder" + head, config.waveOrder).putInt("waveProcess" + head, config.waveProcess)
                .putInt("waveDepth" + head, config.waveDepth).putInt("waveDetail" + head, config.waveDetail)
                .putInt("formantPitch" + head, config.formantPitch).putInt("formantShift" + head, config.formantShift)
                .putInt("formantTune" + head, config.formantTune).putInt("formantNote" + head, config.formantNote)
                .putInt("formantSmooth" + head, config.formantSmooth).putInt("formantRough" + head, config.formantRough)
                .putInt("formantSub" + head, config.formantSub).putBoolean("formantFreeze" + head, config.formantFreeze)
                .apply();
        sendEngine(head);
    }

    void refresh() {
        refreshMixer();
        NoutPlayback.Settings config = selectedSettings();
        for (int head = 0; head < headSelect.length; head++) {
            owner.shade(headSelect[head], head == owner.selectedHead, NoutActivity.ACTIVE);
        }
        for (int engine = 0; engine < engineChoices.length; engine++) {
            owner.shade(engineChoices[engine], engine == config.mode.ordinal(), NoutActivity.ACTIVE);
        }
        grainsPage.setVisibility(config.mode == NoutPlayback.Mode.GRAINS ? View.VISIBLE : View.GONE);
        size.set(config.size);
        density.set(config.density);
        spray.set(config.spray);
        pitch.set(config.pitch);
        spread.set(config.spread);
        scatter.set(config.scatter);
        reverse.set(config.reverse);
        owner.shade(freeze, config.freeze, NoutActivity.ACTIVE);
        wavesPage.setVisibility(config.mode == NoutPlayback.Mode.WAVESETS ? View.VISIBLE : View.GONE);
        waveGroup.set(config.waveGroup);
        waveRepeats.set(config.waveRepeats);
        waveStride.set(config.waveStride);
        waveDepth.set(config.waveDepth);
        waveAdvance.setText(NoutWavesets.ADVANCE[config.waveAdvance]);
        waveOrder.setText(NoutWavesets.ORDER[config.waveOrder]);
        waveProcess.setText(NoutWavesets.PROCESS[config.waveProcess]);
        waveDetail.setText(NoutWavesets.DETAIL[config.waveDetail]);
        formantPage.setVisibility(config.mode == NoutPlayback.Mode.FORMANT ? View.VISIBLE : View.GONE);
        formantPitch.set(config.formantPitch);
        formantShift.set(config.formantShift);
        formantLock.set(config.formantTune);
        formantNote.set(config.formantNote);
        formantSmooth.set(config.formantSmooth);
        formantRough.set(config.formantRough);
        formantSub.set(config.formantSub);
        owner.shade(formantFreeze, config.formantFreeze, NoutActivity.ACTIVE);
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
        final SeekBar slider;
        final TextView value;
        final IntFunction<String> format;
        final int minimum;

        Control(LinearLayout page, String name, String description, int min, int max,
                IntFunction<String> format, IntConsumer update) {
            minimum = min;
            this.format = format;
            LinearLayout label = owner.row();
            label.addView(owner.label(name, 13, NoutActivity.INK));
            value = owner.label("", 13, NoutActivity.ACTIVE);
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            label.addView(value, new LayoutParams(0, -1, 1));
            page.addView(label, new LayoutParams(-1, owner.dp(22)));
            slider = new SeekBar(owner);
            slider.setContentDescription(description);
            slider.setMax(max - min);
            slider.setProgressTintList(ColorStateList.valueOf(NoutActivity.ACTIVE));
            slider.setThumbTintList(ColorStateList.valueOf(NoutActivity.ACTIVE));
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (!fromUser) return;
                    int position = progress + minimum;
                    value.setText(format.apply(position));
                    update.accept(position);
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
            page.addView(slider, new LayoutParams(-1, owner.dp(39)));
        }

        void set(int position) {
            slider.setProgress(position - minimum);
            value.setText(format.apply(position));
        }
    }
}
