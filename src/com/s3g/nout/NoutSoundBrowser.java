package com.s3g.nout;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** ROUT-style engine selection and a sample list with audition and explicit load. */
final class NoutSoundBrowser {
    private final NoutActivity owner;
    private final Dialog dialog;
    private final List<NoutStore.Entry> entries;
    private final List<NoutStore.Entry> visible = new ArrayList<>();
    private final int head;
    private final Consumer<NoutStore.Entry> manage;
    private final Button engineButton, destination, factoryTab, libraryTab, allTab, audition, load, manageButton;
    private final LinearLayout engines, browser;
    private final Rows adapter = new Rows();
    private NoutStore.Entry selected;
    private boolean auto;
    private int engine, slot, category;
    private String query = "";

    NoutSoundBrowser(NoutActivity owner, List<NoutStore.Entry> entries, Consumer<NoutStore.Entry> manage) {
        this.owner = owner;
        this.entries = entries;
        this.manage = manage;
        head = owner.selectedHead;
        slot = owner.selectedSource;
        engine = owner.browserEngine(head);
        dialog = new Dialog(owner);
        LinearLayout content = owner.column();
        content.setBackgroundColor(PanelStyle.BACK);
        content.setPadding(owner.dp(14), owner.dp(8), owner.dp(14), owner.dp(8));
        owner.addSectionHeading(content, "SOUND BROWSER  ·  H" + (head + 1));

        LinearLayout strip = owner.row();
        content.addView(strip, new LinearLayout.LayoutParams(-1, owner.dp(42)));
        engineButton = button(strip, "", this::toggleEngines);
        destination = button(strip, "", () -> {
            slot = (slot + 1) % NoutEngine.COUNT;
            showSelection();
        });
        engines = owner.column();
        engines.setVisibility(View.GONE);
        content.addView(engines, new LinearLayout.LayoutParams(-1, 0, 1));
        String[] engineNames = java.util.Arrays.copyOf(NoutPanels.ENGINES, NoutEngine.FIELD_ENGINES);
        for (int row = 0; row < (engineNames.length + 1) / 2; row++) {
            LinearLayout pair = owner.row();
            engines.addView(pair, new LinearLayout.LayoutParams(-1, owner.dp(42)));
            for (int column = 0; column < 2; column++) {
                final int index = row * 2 + column;
                if (index >= engineNames.length) break;
                Button item = button(pair, engineNames[index], () -> { engine = index; toggleEngines(); });
                item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                item.setPadding(owner.dp(12), 0, owner.dp(6), 0);
                item.setEnabled(owner.audio.hasNativePlayback() || !NoutPlayback.Mode.values()[index].isExciter());
            }
        }
        browser = owner.column();
        content.addView(browser, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout categories = owner.row();
        browser.addView(categories, new LinearLayout.LayoutParams(-1, owner.dp(38)));
        allTab = button(categories, "ALL", () -> filter(0));
        factoryTab = button(categories, "FACTORY", () -> filter(1));
        libraryTab = button(categories, "LIBRARY", () -> filter(2));

        EditText search = new EditText(owner);
        search.setTypeface(PanelStyle.regular(owner));
        search.setSingleLine(true);
        search.setTextSize(13);
        search.setTextColor(PanelStyle.TEXT);
        search.setHintTextColor(PanelStyle.DIM);
        search.setHint("Search samples");
        search.setBackgroundColor(PanelStyle.PANEL);
        search.setPadding(owner.dp(9), 0, owner.dp(9), 0);
        browser.addView(search, new LinearLayout.LayoutParams(-1, owner.dp(34)));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                query = text.toString().trim().toLowerCase(Locale.ROOT);
                filter(category);
            }
            @Override public void afterTextChanged(Editable text) { }
        });

        ListView list = new ListView(owner);
        list.setDivider(new ColorDrawable(PanelStyle.LINE));
        list.setDividerHeight(owner.dp(1));
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, item, index, id) -> {
            selected = visible.get(index);
            adapter.notifyDataSetChanged();
            showSelection();
            if (auto) audition();
        });
        browser.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout footer = owner.row();
        content.addView(footer, new LinearLayout.LayoutParams(-1, owner.dp(44)));
        audition = button(footer, "AUDITION", this::audition);
        Button autoButton = button(footer, "AUTO", null);
        autoButton.setOnClickListener(v -> {
            auto = !auto;
            owner.shade(autoButton, auto, PanelStyle.ACCENT);
            if (auto) audition(); else owner.stopPreview();
        });
        manageButton = button(footer, "MANAGE", () -> { if (selected != null) { dialog.dismiss(); manage.accept(selected); } });
        button(footer, "IMPORT", () -> { dialog.dismiss(); owner.pickWav(true); });
        button(footer, "CANCEL", dialog::dismiss);
        load = button(footer, "LOAD", this::load);
        owner.shade(load, true, PanelStyle.ACCENT);
        dialog.setContentView(content);
        dialog.setOnKeyListener((window, key, event) -> {
            if (owner.handleThorTransport(event)) return true;
            if (key != android.view.KeyEvent.KEYCODE_BUTTON_SELECT) return false;
            View focus = dialog.getCurrentFocus();
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (focus == list) {
                    int position = list.getSelectedItemPosition();
                    if (position >= 0) list.performItemClick(list.getSelectedView(), position, position);
                } else if (focus != null) focus.performClick();
            }
            return true;
        });
        dialog.setOnDismissListener(value -> owner.stopPreview());
        content.setFocusableInTouchMode(true);
        content.requestFocus();
        filter(0);
    }

    void show() {
        dialog.show();
        Window window = dialog.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        android.graphics.Rect bounds = new android.graphics.Rect();
        owner.getWindow().getDecorView().getWindowVisibleDisplayFrame(bounds);
        window.setLayout(Math.min(bounds.width() - owner.dp(20), owner.dp(690)),
                Math.min(bounds.height() - owner.dp(16), owner.dp(420)));
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private Button button(LinearLayout row, String title, Runnable action) {
        Button button = owner.button(title, action);
        button.setTextSize(12);
        row.addView(button, new LinearLayout.LayoutParams(0, -1, 1));
        return button;
    }

    private void toggleEngines() {
        boolean show = engines.getVisibility() != View.VISIBLE;
        engines.setVisibility(show ? View.VISIBLE : View.GONE);
        browser.setVisibility(show ? View.GONE : View.VISIBLE);
        showSelection();
    }

    private void filter(int filter) {
        category = filter;
        visible.clear();
        for (NoutStore.Entry entry : entries) {
            boolean demo = NoutActivity.isDemo(entry.id);
            if ((category == 1 && !demo) || (category == 2 && demo)) continue;
            if (entry.name.toLowerCase(Locale.ROOT).contains(query)) visible.add(entry);
        }
        if (!visible.contains(selected)) selected = visible.isEmpty() ? null : visible.get(0);
        owner.tab(allTab, category == 0, PanelStyle.ACCENT);
        owner.tab(factoryTab, category == 1, PanelStyle.ACCENT);
        owner.tab(libraryTab, category == 2, PanelStyle.ACCENT);
        adapter.notifyDataSetChanged();
        showSelection();
    }

    private void showSelection() {
        engineButton.setText(NoutPanels.ENGINES[engine] + " ▾");
        destination.setText("LANE " + NoutActivity.slotName(slot) + "  ›");
        boolean inList = browser.getVisibility() == View.VISIBLE;
        audition.setEnabled(inList && selected != null);
        load.setEnabled(inList && selected != null);
        manageButton.setEnabled(inList && selected != null && !NoutActivity.isDemo(selected.id));
    }

    private void audition() {
        if (selected != null && browser.getVisibility() == View.VISIBLE) owner.preview(selected);
    }

    private void load() {
        if (selected == null) return;
        NoutStore.Entry entry = selected;
        dialog.dismiss();
        owner.assignSample(slot, entry, message -> owner.loadSoundMode(head, slot, engine));
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return visible.size(); }
        @Override public NoutStore.Entry getItem(int position) { return visible.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int index, View reusable, ViewGroup parent) {
            NoutStore.Entry entry = getItem(index);
            TextView label = reusable instanceof TextView ? (TextView) reusable : owner.label("", 14, PanelStyle.TEXT);
            label.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            label.setPadding(owner.dp(12), 0, owner.dp(8), 0);
            label.setMinimumHeight(owner.dp(45));
            label.setText(String.format(Locale.US, "%s\n%.1f s · %s", entry.name, entry.frames / (float) entry.rate,
                    entry.channels == 1 ? "MONO" : "STEREO"));
            label.setBackgroundColor(entry == selected ? 0xff303c2e : PanelStyle.PANEL);
            label.setTextColor(entry == selected ? PanelStyle.ACCENT : PanelStyle.TEXT);
            return label;
        }
    }
}
