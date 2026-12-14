package com.s3g.midixy;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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
    private final int engineRows;
    private final int[] categories;
    private final List<RoutDrumPresets.Preset> options = new ArrayList<>();
    private List<RoutDrumPresets.Preset> users = Collections.emptyList();
    private int engine, engineFocus = -1, selected, first;
    private boolean keepSettings, auto, reading;
    private final Button enginePicker, up, down, audition, autoButton, load;
    private final Button[] engineButtons, categoryButtons;
    private final TextView[] rows = new TextView[VISIBLE_ROWS], details = new TextView[VISIBLE_ROWS];
    private final LinearLayout[] presetRows = new LinearLayout[VISIBLE_ROWS];
    private final LinearLayout engineChoices, browser;
    private final TextView count, help;

    RoutSoundBrowser(GestureActivity owner, String address, int pad, RoutDrumPatch current,
                     boolean auto, boolean melodic) {
        super(owner);
        this.owner = owner;
        this.pad = pad;
        this.current = current;
        this.auto = auto;
        this.melodic = melodic;
        engines = melodic ? RoutSynthPresets.ENGINES : DRUM_ENGINES;
        engineRows = (engines.length + 1) / 2;
        categories = new int[engines.length];
        engineButtons = new Button[engines.length];
        categoryButtons = new Button[melodic ? RoutSynthPresets.CATEGORIES.length : RoutPercussion.SOUNDS.length];
        RoutDrumPatch display = current == null ? RoutSynthPresets.DEFAULT : current;
        for (int i = 0; i < engines.length; i++) {
            if (engines[i] == display.engine) engine = i;
            categories[i] = display.sound;
        }
        setOrientation(VERTICAL);
        setBackgroundColor(BACK);
        setPadding(dp(18), dp(10), dp(18), dp(10));
        setClickable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        addView(text("SOUND BROWSER  ·  " + address, 12, DIM), new LayoutParams(-1, dp(20)));
        enginePicker = button(this, "", -1, dp(44), 0, this::toggleEnginePicker);
        enginePicker.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        enginePicker.setPaddingRelative(dp(12), 0, dp(12), 0);

        browser = new LinearLayout(owner);
        browser.setOrientation(VERTICAL);
        addView(browser, new LayoutParams(-1, 0, 1));
        LinearLayout categoryRow = horizontal(browser, dp(44));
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
        engineChoices.addView(text("SYNTH", 12, DIM), new LayoutParams(-1, dp(26)));
        for (int row = 0; row < engineRows; row++) {
            LinearLayout choices = horizontal(engineChoices, dp(46));
            for (int column = 0; column < 2; column++) {
                int option = column * engineRows + row;
                if (option >= engines.length) {
                    choices.addView(new android.view.View(owner), new LayoutParams(0, -1, 1));
                    continue;
                }
                Button choice = button(choices, engines[option].label, 0, -1, 1,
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
        button(footer, "Cancel", 0, -1, 1, this::back);
        load = button(footer, "Load", 0, -1, 1, this::load);
        PanelStyle.menuButton(load, true, true);
        refreshOptions();
    }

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
        if (auto) preview();
    }

    private void refreshOptions() {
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
    private int lastScroll() { return Math.max(0, options.size() - VISIBLE_ROWS); }

    private void render() {
        boolean picker = choosingEngine();
        enginePicker.setText(engines[engine].label + (picker ? "  ▴" : "  ▾"));
        browser.setVisibility(picker ? GONE : VISIBLE);
        engineChoices.setVisibility(picker ? VISIBLE : GONE);
        audition.setVisibility(picker ? INVISIBLE : VISIBLE);
        autoButton.setVisibility(picker ? INVISIBLE : VISIBLE);
        load.setVisibility(picker ? INVISIBLE : VISIBLE);
        autoButton.setText(auto ? "Auto on" : "Auto off");
        PanelStyle.action(autoButton, auto ? PanelStyle.ACTIVE_PANEL : PANEL, auto ? ACCENT : TEXT);
        help.setText(picker ? "D-pad selects  ·  A chooses  ·  B goes back" : "X auditions  ·  Y toggles auto");
        for (int i = 0; i < engineButtons.length; i++) {
            PanelStyle.action(engineButtons[i], engineFocus == i ? PanelStyle.ACTIVE_PANEL : BACK,
                    i == engine ? ACCENT : TEXT);
            engineButtons[i].setSelected(i == engineFocus);
        }
        for (int i = 0; i < categoryButtons.length; i++) {
            PanelStyle.tab(categoryButtons[i], i == category(), ACCENT);
        }

        int end = Math.min(first + VISIBLE_ROWS, options.size());
        count.setText("PRESETS  " + (first + 1) + "–" + end + "/" + options.size()
                + (reading ? "   ·   LOADING USER PRESETS" : ""));
        for (int i = 0; i < VISIBLE_ROWS; i++) {
            int position = first + i;
            LinearLayout row = presetRows[i];
            row.setVisibility(position < end ? VISIBLE : INVISIBLE);
            if (position >= end) continue;
            RoutDrumPresets.Preset preset = options.get(position);
            boolean active = position == selected;
            boolean defaults = !melodic && position == (keepSettings ? 1 : 0);
            rows[i].setText(preset == null ? "KEEP SETTINGS" : defaults ? "Default" : preset.name);
            details[i].setText(preset == null ? melodic ? "Stored path sound" : "Stored node parameters"
                    : defaults ? "Factory settings"
                    : users.contains(preset) ? "User preset" : preset.detail.isEmpty() ? "Factory preset" : preset.detail);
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
        selected = Math.max(0, Math.min(index, options.size() - 1));
        first = Math.max(selected - VISIBLE_ROWS + 1, Math.min(first, selected));
        render();
        if (auditionSelection) startPreview();
    }

    private void scrollPresets(int index) {
        first = Math.max(0, Math.min(index, lastScroll()));
        render();
    }

    private void preview() {
        RoutDrumPresets.Preset preset = options.get(selected);
        RoutDrumPatch patch = preset == null ? current : preset.patch;
        if (melodic) owner.previewSynthPatch(patch, category());
        else owner.previewDrumPatch(patch);
    }

    private void load() {
        RoutDrumPresets.Preset preset = options.get(selected);
        if (melodic) owner.loadSynthBrowser(pad, preset);
        else owner.loadDrumBrowser(pad, preset == null ? current : preset.patch);
    }

    private void toggleAuto() {
        auto = !auto;
        owner.setSoundBrowserAuto(auto, melodic);
        render();
        startPreview();
    }

    private void toggleEnginePicker() {
        engineFocus = choosingEngine() ? -1 : engine;
        if (choosingEngine()) owner.stopSoundPreview();
        render();
    }

    private void back() {
        if (choosingEngine()) toggleEnginePicker();
        else owner.closeUpperPanel();
    }

    void move(int dx, int dy) {
        if (choosingEngine()) {
            int column = Math.max(0, Math.min(1, engineFocus / engineRows + dx));
            int row = Math.max(0, Math.min(engineRows - 1, engineFocus % engineRows + dy));
            engineFocus = Math.min(engines.length - 1, column * engineRows + row);
            render();
        } else if (dx != 0) {
            selectCategory(Math.floorMod(category() + dx, categoryButtons.length));
        } else {
            int next = selected + dy;
            if (next >= 0 && next < options.size()) select(next, true);
        }
    }

    boolean key(KeyEvent event) {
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
                        engineFocus = Math.floorMod(engineFocus + step, engines.length);
                        render();
                    } else chooseEngine(Math.floorMod(engine + step, engines.length));
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (firstPress) {
                    if (choosingEngine()) chooseEngine(engineFocus);
                    else load();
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
