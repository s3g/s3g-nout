package com.s3g.midixy;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;

import static com.s3g.midixy.PanelStyle.ACCENT;
import static com.s3g.midixy.PanelStyle.BACK;
import static com.s3g.midixy.PanelStyle.DIM;
import static com.s3g.midixy.PanelStyle.LINE;
import static com.s3g.midixy.PanelStyle.PANEL;
import static com.s3g.midixy.PanelStyle.TEXT;

final class RoutSoundBrowser extends LinearLayout {
    private static final int VISIBLE_ROWS = 4;
    private static final RoutDrumPatch.Engine[] DRUM_ENGINES = {
        RoutDrumPatch.Engine.FM_FULL, RoutDrumPatch.Engine.FM,
        RoutDrumPatch.Engine.NOISE_FULL, RoutDrumPatch.Engine.NOISE,
        RoutDrumPatch.Engine.RESON_FULL, RoutDrumPatch.Engine.RESON,
        RoutDrumPatch.Engine.WT_FULL, RoutDrumPatch.Engine.WT
    };
    private final GestureActivity owner;
    private final int pad;
    private final RoutDrumPatch current;
    private final boolean melodic;
    private final RoutDrumPatch.Engine[] engines;
    private final String[] engineNames;
    private final int engineRows;
    private final RoutSynth material;
    private final NoutSamplePatch corpusCurrent;
    private final NoutSamplePatch.Engine[] corpusEngines;
    private final BiConsumer<NoutSamplePatch, Boolean> corpusLoad;
    private final Runnable corpusBack;
    private List<NoutBrowserSounds.Sound> corpusOptions = Collections.emptyList();
    private final int[] categories;
    private final List<RoutDrumPresets.Preset> options = new ArrayList<>();
    private List<RoutDrumPresets.Preset> users = Collections.emptyList();
    private int engine, engineFocus = -1, selected, first;
    private boolean keepSettings, auto, reading;
    private final Button enginePicker, up, down, audition, autoButton, load, loadAll;
    private final Button[] engineButtons, categoryButtons;
    private final TextView[] rows = new TextView[VISIBLE_ROWS], details = new TextView[VISIBLE_ROWS];
    private final LinearLayout[] presetRows = new LinearLayout[VISIBLE_ROWS];
    private final LinearLayout engineChoices, browser;
    private final TextView count, help, source;

    RoutSoundBrowser(GestureActivity owner, String address, int pad, RoutDrumPatch current,
                     boolean auto, boolean melodic) {
        this(owner, address, pad, current, auto, melodic, null, null, null);
    }

    RoutSoundBrowser(GestureActivity owner, String address, int path, RoutSynth material, boolean auto,
                     BiConsumer<NoutSamplePatch, Boolean> load, Runnable back) {
        this(owner, address, path, null, auto, true, material, load, back);
    }

    private RoutSoundBrowser(GestureActivity owner, String address, int pad, RoutDrumPatch current, boolean auto,
                             boolean melodic, RoutSynth material, BiConsumer<NoutSamplePatch, Boolean> loadSound, Runnable back) {
        super(owner);
        this.owner = owner;
        this.pad = pad;
        this.current = current;
        this.auto = auto;
        this.melodic = melodic;
        this.material = material;
        corpusLoad = loadSound;
        corpusBack = back;
        corpusCurrent = corpus() ? material.samplePatch(pad) : null;
        corpusEngines = corpus() ? NoutBrowserSounds.engines(material.spectralMode, corpusCurrent.engine) : null;
        engines = corpus() ? null : melodic ? RoutSynthPresets.ENGINES : DRUM_ENGINES;
        engineNames = new String[corpus() ? corpusEngines.length : engines.length];
        engineRows = (engineNames.length + 1) / 2;
        categories = new int[engineNames.length];
        engineButtons = new Button[engineNames.length];
        categoryButtons = new Button[corpus() ? 0
                : melodic ? RoutSynthPresets.CATEGORIES.length : RoutPercussion.SOUNDS.length];
        if (corpus()) {
            for (int i = 0; i < corpusEngines.length; i++) {
                engineNames[i] = corpusEngines[i].label;
                if (corpusEngines[i] == corpusCurrent.engine) engine = i;
            }
        } else {
            RoutDrumPatch display = current == null ? RoutSynthPresets.DEFAULT : current;
            for (int i = 0; i < engines.length; i++) {
                engineNames[i] = engines[i].label;
                if (engines[i] == display.engine) engine = i;
                categories[i] = display.sound;
            }
        }
        setOrientation(VERTICAL);
        setBackgroundColor(BACK);
        setPadding(dp(18), dp(8), dp(18), dp(8));
        setClickable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        owner.addEditorHeader(this, "SOUND BROWSER  ·  " + address, this::back);
        enginePicker = button(this, "", -1, dp(44), 0, this::toggleEnginePicker);
        enginePicker.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        enginePicker.setPaddingRelative(dp(12), 0, dp(12), 0);

        browser = new LinearLayout(owner);
        browser.setOrientation(VERTICAL);
        addView(browser, new LayoutParams(-1, 0, 1));
        LinearLayout categoryRow = horizontal(browser, dp(44));
        source = corpus() ? text("", 13, TEXT) : null;
        if (source != null) {
            source.setPaddingRelative(dp(12), 0, dp(12), 0);
            source.setBackground(PanelStyle.menuSurface(owner, PANEL, LINE));
            categoryRow.addView(source, new LayoutParams(-1, -1));
        }
        for (int i = 0; i < categoryButtons.length; i++) {
            int category = i;
            String name = melodic ? RoutSynthPresets.CATEGORIES[i] : RoutPercussion.SOUNDS[i].label;
            categoryButtons[i] = button(categoryRow, name, 0, -1, 1,
                    () -> selectCategory(category));
        }
        count = text("", 12, DIM);
        browser.addView(count, new LayoutParams(-1, dp(24)));
        LinearLayout list = horizontal(browser, 0);
        list.setLayoutParams(new LayoutParams(-1, 0, 1));
        LinearLayout rowsArea = new PresetList();
        rowsArea.setOrientation(VERTICAL);
        list.addView(rowsArea, new LayoutParams(0, -1, 1));
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int slot = i;
            LinearLayout row = new LinearLayout(owner);
            row.setOrientation(VERTICAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(dp(12), 0, dp(12), 0);
            row.setOnClickListener(view -> select(first + slot, true));
            row.setFocusable(true);
            LayoutParams params = new LayoutParams(-1, 0, 1);
            params.bottomMargin = dp(2);
            rowsArea.addView(row, params);
            rows[i] = text("", 17, TEXT);
            details[i] = text("", 12, DIM);
            row.addView(rows[i], new LayoutParams(-1, -2));
            row.addView(details[i], new LayoutParams(-1, -2));
            presetRows[i] = row;
        }
        LinearLayout arrows = new LinearLayout(owner);
        arrows.setOrientation(VERTICAL);
        LayoutParams arrowParams = new LayoutParams(dp(44), -1);
        arrowParams.leftMargin = dp(6);
        list.addView(arrows, arrowParams);
        up = button(arrows, "↑", -1, 0, 1, () -> scrollPresets(first - 1));
        up.setContentDescription("Scroll presets up");
        down = button(arrows, "↓", -1, 0, 1, () -> scrollPresets(first + 1));
        down.setContentDescription("Scroll presets down");

        engineChoices = new LinearLayout(owner);
        engineChoices.setOrientation(VERTICAL);
        addView(engineChoices, new LayoutParams(-1, 0, 1));
        String domain = corpus() ? material.spectralMode ? "SPECTRAL" : "TIME" : "SYNTH";
        engineChoices.addView(text(domain, 12, DIM), new LayoutParams(-1, dp(26)));
        for (int row = 0; row < engineRows; row++) {
            LinearLayout choices = horizontal(engineChoices, dp(42));
            for (int column = 0; column < 2; column++) {
                int option = column * engineRows + row;
                if (option >= engineNames.length) {
                    choices.addView(new android.view.View(owner), new LayoutParams(0, -1, 1));
                    continue;
                }
                Button choice = button(choices, engineNames[option], 0, -1, 1,
                        () -> chooseEngine(option));
                choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                choice.setPaddingRelative(dp(12), 0, dp(12), 0);
                engineButtons[option] = choice;
            }
        }

        help = text("", 12, DIM);
        if (owner.soundBrowserHelpers()) addView(help, new LayoutParams(-1, dp(24)));
        LinearLayout footer = horizontal(this, dp(44));
        audition = button(footer, "Audition", 0, -1, 1, this::preview);
        autoButton = button(footer, "", 0, -1, 1, this::toggleAuto);
        load = button(footer, "Load", 0, -1, 1, () -> load(false));
        PanelStyle.menuButton(load, true, true);
        loadAll = corpus() ? button(footer, "Load all 6", 0, -1, 1, () -> load(true)) : null;
        refreshOptions();
    }

    boolean corpus() { return material != null; }
    boolean melodic() { return melodic; }

    void setUserPresets(List<RoutDrumPresets.Preset> presets, boolean loading) {
        users = presets;
        reading = loading;
        refreshOptions();
    }

    void selectSaved(RoutDrumPresets.Preset preset) {
        int position = options.indexOf(preset);
        if (position >= 0) select(position, false);
    }

    void startPreview() {
        if (auto && (!corpus() || material.corpus != null)) preview();
    }

    private void refreshOptions() {
        if (corpus()) {
            corpusOptions = NoutBrowserSounds.sounds(corpusCurrent, corpusEngines[engine]);
            render();
            return;
        }
        RoutDrumPresets.Preset previous = options.isEmpty() ? null : options.get(selected);
        options.clear();
        RoutDrumPatch assigned = current == null ? RoutSynthPresets.DEFAULT : current;
        keepSettings = engines[engine] == assigned.engine && category() == assigned.sound;
        if (keepSettings) options.add(null);
        appendPresets(melodic ? RoutSynthPresets.FACTORY : RoutDrumPresets.FACTORY);
        appendPresets(users);
        int index = options.indexOf(previous);
        selected = index < 0 ? 0 : index;
        first = Math.max(0, Math.min(first, lastScroll()));
        render();
    }

    private void appendPresets(List<RoutDrumPresets.Preset> presets) {
        for (RoutDrumPresets.Preset preset : presets) {
            if (preset.patch.engine == engines[engine] && preset.patch.sound == category()) options.add(preset);
        }
    }

    private int category() { return categories[engine]; }
    private boolean choosingEngine() { return engineFocus >= 0; }
    private int optionCount() { return corpus() ? corpusOptions.size() : options.size(); }
    private int lastScroll() { return Math.max(0, optionCount() - VISIBLE_ROWS); }

    void refreshMaterial() {
        if (!corpus()) return;
        String name = material.materialName.isEmpty() ? "LOAD A WAV OR FOLDER TO AUDITION" : material.materialName;
        if (!TextUtils.equals(source.getText(), name)) source.setText(name);
        audition.setEnabled(material.corpus != null);
    }

    private void render() {
        boolean picker = choosingEngine();
        enginePicker.setText(engineNames[engine] + (picker ? "  ▴" : "  ▾"));
        browser.setVisibility(picker ? GONE : VISIBLE);
        engineChoices.setVisibility(picker ? VISIBLE : GONE);
        audition.setVisibility(picker ? INVISIBLE : VISIBLE);
        autoButton.setVisibility(picker ? INVISIBLE : VISIBLE);
        load.setVisibility(picker ? INVISIBLE : VISIBLE);
        if (loadAll != null) loadAll.setVisibility(picker ? INVISIBLE : VISIBLE);
        autoButton.setText(auto ? "Auto on" : "Auto off");
        PanelStyle.action(autoButton, auto ? PanelStyle.ACTIVE_PANEL : PANEL, auto ? ACCENT : TEXT);
        help.setText(picker ? "D-pad selects  ·  A chooses  ·  B goes back"
                : "X auditions  ·  Y toggles auto" + (corpus() ? "  ·  R2 loads all 6" : ""));
        for (int i = 0; i < engineButtons.length; i++) {
            PanelStyle.action(engineButtons[i], engineFocus == i ? PanelStyle.ACTIVE_PANEL : BACK,
                    i == engine ? ACCENT : TEXT);
            engineButtons[i].setSelected(i == engineFocus);
        }
        for (int i = 0; i < categoryButtons.length; i++) {
            PanelStyle.tab(categoryButtons[i], i == category(), ACCENT);
        }

        refreshMaterial();
        int size = optionCount();
        int end = Math.min(first + VISIBLE_ROWS, size);
        String range = size == 0 ? "0" : (first + 1) + "–" + end + "/" + size;
        count.setText((corpus() ? "SOUNDS  " : "PRESETS  ") + range + (reading ? "   ·   LOADING USER PRESETS" : ""));
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int position = first + i;
            LinearLayout row = presetRows[i];
            row.setVisibility(position < end ? VISIBLE : INVISIBLE);
            if (position >= end) continue;
            boolean active = position == selected;
            if (corpus()) {
                NoutBrowserSounds.Sound sound = corpusOptions.get(position);
                rows[i].setText(sound.name);
                details[i].setText(sound.detail);
            } else {
                RoutDrumPresets.Preset preset = options.get(position);
                boolean defaults = !melodic && position == (keepSettings ? 1 : 0);
                rows[i].setText(preset == null ? "KEEP SETTINGS" : defaults ? "Default" : preset.name);
                details[i].setText(preset == null ? melodic ? "Stored path sound" : "Stored node parameters"
                        : defaults ? "Factory settings"
                        : users.contains(preset) ? "User preset" : preset.detail.isEmpty() ? "Factory preset" : preset.detail);
            }
            rows[i].setTextColor(active ? ACCENT : TEXT);
            row.setBackground(PanelStyle.menuSurface(owner, active ? PanelStyle.ACTIVE_PANEL : PANEL,
                    active ? ACCENT : LINE));
            row.setSelected(active);
            row.setContentDescription(rows[i].getText() + ", " + details[i].getText());
        }
        up.setEnabled(first > 0);
        down.setEnabled(first < lastScroll());
    }

    private void browseNewFilter() {
        options.clear();
        selected = first = 0;
        refreshOptions();
        startPreview();
    }

    private void chooseEngine(int option) {
        engineFocus = -1;
        if (engine == option) {
            render();
            if (corpus()) startPreview();
        } else {
            engine = option;
            browseNewFilter();
        }
    }

    private void selectCategory(int category) {
        if (category == category()) return;
        categories[engine] = category;
        browseNewFilter();
    }

    private void select(int index, boolean auditionSelection) {
        selected = Math.max(0, Math.min(index, optionCount() - 1));
        first = Math.max(selected - VISIBLE_ROWS + 1, Math.min(first, selected));
        render();
        if (auditionSelection) startPreview();
    }

    private void scrollPresets(int index) {
        first = Math.max(0, Math.min(index, lastScroll()));
        render();
    }

    private void preview() {
        if (optionCount() == 0) return;
        if (corpus()) {
            if (material.corpus != null) owner.auditionMaterial(corpusOptions.get(selected).patch);
            return;
        }
        RoutDrumPresets.Preset preset = options.get(selected);
        RoutDrumPatch patch = preset == null ? current : preset.patch;
        if (melodic) owner.previewSynthPatch(patch, category());
        else owner.previewDrumPatch(patch);
    }

    private void load(boolean allPaths) {
        if (optionCount() == 0) return;
        if (corpus()) {
            corpusLoad.accept(corpusOptions.get(selected).patch, allPaths);
            return;
        }
        RoutDrumPresets.Preset preset = options.get(selected);
        if (melodic) owner.loadSynthBrowser(pad, preset);
        else owner.loadDrumBrowser(pad, preset == null ? current : preset.patch);
    }

    private void toggleAuto() {
        auto = !auto;
        if (corpus()) owner.setCorpusBrowserAuto(auto);
        else owner.setSoundBrowserAuto(auto, melodic);
        render();
        startPreview();
    }

    private void toggleEnginePicker() {
        engineFocus = choosingEngine() ? -1 : engine;
        if (choosingEngine()) {
            if (corpus()) owner.stopMaterialPreview();
            else owner.stopSoundPreview();
        }
        render();
    }

    private void back() {
        if (choosingEngine()) toggleEnginePicker();
        else if (corpus()) corpusBack.run();
        else owner.closeUpperPanel();
    }

    void move(int dx, int dy) {
        if (choosingEngine()) {
            int column = Math.max(0, Math.min(1, engineFocus / engineRows + dx));
            int row = Math.max(0, Math.min(engineRows - 1, engineFocus % engineRows + dy));
            engineFocus = Math.min(engineNames.length - 1, column * engineRows + row);
            render();
        } else if (dx != 0) {
            if (corpus()) chooseEngine(Math.floorMod(engine + dx, engineNames.length));
            else selectCategory(Math.floorMod(category() + dx, categoryButtons.length));
        } else {
            int next = selected + dy;
            if (next >= 0 && next < optionCount()) select(next, true);
        }
    }

    boolean key(KeyEvent event) {
        int key = event.getKeyCode();
        if (corpus() && key >= KeyEvent.KEYCODE_DPAD_UP && key <= KeyEvent.KEYCODE_DPAD_RIGHT
                && !event.isFromSource(InputDevice.SOURCE_GAMEPAD) && !event.isFromSource(InputDevice.SOURCE_DPAD)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) move(
                    key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0,
                    key == KeyEvent.KEYCODE_DPAD_UP ? -1 : key == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : 0);
            return true;
        }
        boolean firstPress = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                if (firstPress) toggleEnginePicker();
                return true;
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_R1:
                if (firstPress) {
                    int step = event.getKeyCode() == KeyEvent.KEYCODE_BUTTON_L1 ? -1 : 1;
                    if (choosingEngine()) {
                        engineFocus = Math.floorMod(engineFocus + step, engineNames.length);
                        render();
                    } else chooseEngine(Math.floorMod(engine + step, engineNames.length));
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_R2:
                if (!corpus() || choosingEngine()) return false;
                if (firstPress) load(true);
                return true;
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (firstPress) {
                    if (choosingEngine()) chooseEngine(engineFocus);
                    else load(false);
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BACK:
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) back();
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                if (firstPress && !choosingEngine()) preview();
                return true;
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (firstPress && !choosingEngine()) toggleAuto();
                return true;
            default:
                return false;
        }
    }

    private int dp(int dp) { return PanelStyle.dp(owner, dp); }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(owner);
        PanelStyle.menuText(view, true, false);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setText(value);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        return view;
    }

    private LinearLayout horizontal(LinearLayout parent, int height) {
        LinearLayout row = new LinearLayout(owner);
        row.setBaselineAligned(false);
        parent.addView(row, new LayoutParams(-1, height));
        return row;
    }

    private Button button(LinearLayout parent, String title, int width, int height, float weight,
                          Runnable action) {
        Button button = new Button(owner);
        PanelStyle.menuButton(button, true, false);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setText(title);
        button.setOnClickListener(view -> action.run());
        LayoutParams params = new LayoutParams(width, height, weight);
        if (parent.getChildCount() > 0 && parent.getOrientation() == HORIZONTAL) params.leftMargin = dp(5);
        if (parent.getChildCount() > 0 && parent.getOrientation() == VERTICAL) params.topMargin = dp(3);
        parent.addView(button, params);
        return button;
    }

    private final class PresetList extends LinearLayout {
        private final int slop;
        private float downY;
        private int downFirst;

        PresetList() {
            super(owner);
            slop = ViewConfiguration.get(owner).getScaledTouchSlop();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downY = event.getY();
                downFirst = first;
            }
            if (event.getActionMasked() != MotionEvent.ACTION_MOVE
                    || Math.abs(downY - event.getY()) <= slop || lastScroll() == 0) return false;
            scrollForTouch(event);
            return true;
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE
                    || event.getActionMasked() == MotionEvent.ACTION_UP) scrollForTouch(event);
            return true;
        }

        private void scrollForTouch(MotionEvent event) {
            float rowHeight = getHeight() / (float) VISIBLE_ROWS;
            int next = Math.max(0, Math.min(lastScroll(), downFirst + Math.round((downY - event.getY()) / rowHeight)));
            if (next != first) scrollPresets(next);
        }
    }
}
