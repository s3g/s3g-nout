package com.s3g.midixy;

import android.app.Activity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class RoutModEditor {
    interface Host {
        List<RoutModulation.Mapping> mappings(int bank);
        void save(int bank, List<RoutModulation.Mapping> maps);
        void setCcOutput(int bank, RoutModulation.Output output);
        void goToModTarget(int target);
        GestureEngine[] banks();
        int midiPorts();
        void learn(Learn callback);
    }

    interface Learn { void gotCc(String port, int source); }

    private final Activity activity;
    private final Host host;
    RoutModEditor(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void show() {
        List<RoutModulation.Mapping> current = host.mappings(-1);
        RoutDialog.Builder menu = menu().setTitle("MIDI LEARN")
                .setNegativeButton("Close", null);
        if (!current.isEmpty()) {
            String[] labels = new String[current.size()];
            for (int i = 0; i < labels.length; i++) {
                RoutModulation.Mapping route = current.get(i);
                labels[i] = route.sourceLabel() + "   →   " + RoutModulation.targetLabel(route.target);
            }
            menu.setItems(labels, (d, index) -> edit(current, index));
        } else {
            int ports = host.midiPorts();
            menu.setMessage(ports == 0 ? "Connect a MIDI controller, then add an assignment."
                    : "MIDI input ports available: " + ports + ". Add an assignment and move a control to learn it.");
        }
        if (current.size() < RoutModulation.MAX_MAPPINGS) {
            menu.setPositiveButton("Add", (d, which) -> edit(current, -1));
        }
        menu.show();
    }

    private void edit(List<RoutModulation.Mapping> current, int index) {
        Draft draft = new Draft(index < 0 ? null : current.get(index));
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int inset = PanelStyle.dp(activity, 6);
        body.setPadding(0, inset, 0, inset);
        LinearLayout choices = new LinearLayout(activity);
        body.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        Button source = button(choices, "Learn CC");
        Button target = button(choices, "Target");
        Button mode = button(choices, "Range");
        LinearLayout values = new LinearLayout(activity);
        values.setOrientation(LinearLayout.VERTICAL);
        body.addView(values, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout range = new LinearLayout(activity);
        values.addView(range, new LinearLayout.LayoutParams(-1, -2));
        slider(range, "FROM", 0, 100, draft.low, 0, value -> draft.low = value);
        slider(range, "TO", 0, 100, draft.high, 100, value -> draft.high = value);
        LinearLayout offset = new LinearLayout(activity);
        values.addView(offset, new LinearLayout.LayoutParams(-1, -2));
        slider(offset, "DEPTH", -100, 100, draft.depth, 50, value -> draft.depth = value);

        RoutDialog.Builder builder = menu().setTitle(index < 0 ? "ADD MAPPING" : "EDIT MAPPING")
                .setView(body).setNegativeButton("Back", (d, which) -> show())
                .setPositiveButton("Save", (d, which) -> {
                    ArrayList<RoutModulation.Mapping> updated = new ArrayList<>(current);
                    RoutModulation.Mapping route = new RoutModulation.Mapping(draft.port, draft.source,
                            draft.target, draft.mode, draft.low, draft.high, draft.depth);
                    if (index >= 0) updated.set(index, route);
                    else updated.add(route);
                    host.save(-1, updated);
                    show();
                });
        if (index >= 0) {
            builder.setNeutralButton("Remove", (d, which) -> {
                ArrayList<RoutModulation.Mapping> updated = new ArrayList<>(current);
                updated.remove(index);
                host.save(-1, updated);
                show();
            });
        }
        RoutDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> host.learn(null));
        dialog.show();
        Runnable refresh = () -> {
            source.setText(draft.source < 0 ? "LEARN CC" : draft.port == null
                    ? RoutModulation.sourceLabel(draft.source)
                    : "CH " + (draft.source / 128 + 1) + " / CC " + (draft.source % 128));
            source.setContentDescription(draft.port == null ? null : draft.port.split(" / ")[0] + " " + source.getText());
            target.setText(draft.target < 0 ? "TARGET" : RoutModulation.targetLabel(draft.target));
            boolean isRange = draft.mode == RoutModulation.Mode.RANGE;
            mode.setText(draft.mode.name());
            range.setVisibility(isRange ? LinearLayout.VISIBLE : LinearLayout.GONE);
            offset.setVisibility(isRange ? LinearLayout.GONE : LinearLayout.VISIBLE);
            dialog.getButton(RoutDialog.BUTTON_POSITIVE).setEnabled(draft.source >= 0 && draft.target >= 0);
        };
        source.setOnClickListener(v -> {
            source.setText(host.midiPorts() == 0 ? "CONNECT MIDI" : "MOVE CONTROL");
            host.learn((port, signal) -> {
                draft.port = port;
                draft.source = signal;
                if (dialog.isShowing()) refresh.run();
            });
        });
        target.setOnClickListener(v -> pickTarget(value -> {
            draft.target = value;
            refresh.run();
        }));
        mode.setOnClickListener(v -> {
            draft.mode = draft.mode == RoutModulation.Mode.RANGE ? RoutModulation.Mode.OFFSET : RoutModulation.Mode.RANGE;
            refresh.run();
        });
        refresh.run();
    }

    void editWire(RoutModulation.Mapping mapping, Consumer<RoutModulation.Mapping> save) {
        Draft draft = new Draft(mapping);
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, PanelStyle.dp(activity, 6), 0, 0);
        LinearLayout choices = new LinearLayout(activity);
        LinearLayout range = new LinearLayout(activity);
        LinearLayout offset = new LinearLayout(activity);
        body.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        body.addView(range, new LinearLayout.LayoutParams(-1, -2));
        body.addView(offset, new LinearLayout.LayoutParams(-1, -2));
        slider(range, "FROM", 0, 100, draft.low, 0, value -> draft.low = value);
        slider(range, "TO", 0, 100, draft.high, 100, value -> draft.high = value);
        slider(offset, "DEPTH", -100, 100, draft.depth, 50, value -> draft.depth = value);
        Button[] modes = new Button[RoutModulation.Mode.values().length];
        Runnable refresh = () -> {
            boolean rangeMode = draft.mode == RoutModulation.Mode.RANGE;
            range.setVisibility(rangeMode ? LinearLayout.VISIBLE : LinearLayout.GONE);
            offset.setVisibility(rangeMode ? LinearLayout.GONE : LinearLayout.VISIBLE);
            for (RoutModulation.Mode mode : RoutModulation.Mode.values()) {
                PanelStyle.tab(modes[mode.ordinal()], mode == draft.mode, PanelStyle.ACCENT);
            }
        };
        for (RoutModulation.Mode mode : RoutModulation.Mode.values()) {
            modes[mode.ordinal()] = button(choices, mode.name());
            modes[mode.ordinal()].setOnClickListener(v -> {
                draft.mode = mode;
                refresh.run();
            });
        }
        refresh.run();
        menu().setTitle(RoutModulation.targetLabel(mapping.target)).setView(body)
                .setNegativeButton("Back", null)
                .setPositiveButton("Save", (d, which) -> save.accept(new RoutModulation.Mapping(
                        mapping.port, mapping.source, mapping.target, draft.mode, draft.low, draft.high, draft.depth)))
                .show();
    }

    private void pickTarget(IntConsumer use) {
        GestureEngine[] engines = host.banks();
        List<Integer> banks = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < engines.length; i++) {
            if (!engines[i].noteMode()) continue;
            banks.add(i);
            labels.add("BANK " + RoutPercussion.bankName(i) + "  /  " + GestureActivity.sampleMode(engines[i].synth));
        }
        if (banks.isEmpty()) {
            menu().setTitle("TARGET").setMessage("Set a bank to SLICE or GRAIN to make its parameters available.")
                    .setNegativeButton("Back", null).show();
            return;
        }
        select("TARGET BANK", labels.toArray(new String[0]), -1, choice -> {
            int index = banks.get(choice);
            boolean synth = engines[index].synthMode();
            String[] strips = new String[GestureEngine.LANES];
            for (int i = 0; i < strips.length; i++) {
                strips[i] = RoutPercussion.bankName(index) + ":" + (synth ? "P" : "N") + (i + 1);
            }
            select("TARGET STRIP", strips, -1, strip -> {
                RoutModulation.Parameter[] parameters = RoutModulation.Parameter.values();
                String[] names = new String[parameters.length - (synth ? 0 : 1)];
                for (int i = 0; i < names.length; i++) names[i] = parameters[i].label;
                select(strips[strip] + "  /  PARAMETER", names, -1,
                        parameter -> use.accept(RoutModulation.target(index, synth, strip, parameters[parameter])));
            });
        });
    }

    private void select(String title, String[] items, int selected, IntConsumer use) {
        RoutDialog.Builder dialog = menu().setTitle(title).setNegativeButton("Cancel", null);
        if (selected < 0) dialog.setItems(items, (d, i) -> use.accept(i));
        else dialog.setSingleChoiceItems(items, selected, (d, i) -> use.accept(i));
        dialog.show();
    }

    private void slider(LinearLayout row, String name, int min, int max, int value, int initial, IntConsumer change) {
        LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        TextView label = new TextView(activity);
        PanelStyle.menuText(label, true, true);
        label.setText(name + "  " + value + "%");
        column.addView(label);
        SeekBar slider = new SeekBar(activity);
        Runnable reset = () -> {
            if (slider.getProgress() == initial - min) return;
            slider.setProgress(initial - min);
            change.accept(initial);
        };
        BoxTouch.bind(column, reset, slider);
        slider.setContentDescription(name);
        slider.setMax(max - min);
        slider.setProgress(value - min);
        column.addView(slider, new LinearLayout.LayoutParams(-1, PanelStyle.dp(activity, 42)));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                int next = progress + min;
                label.setText(name + "  " + next + "%");
                if (user) change.accept(next);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
    }

    private Button button(LinearLayout row, String name) {
        Button button = new Button(activity);
        PanelStyle.menuButton(button, true, false);
        button.setText(name);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() != 0) place.setMarginStart(PanelStyle.dp(activity, 4));
        row.addView(button, place);
        return button;
    }

    private RoutDialog.Builder menu() { return new RoutDialog.Builder(activity, true); }

    private static final class Draft {
        String port;
        int source, target = -1, low = 0, high = 100, depth = 50;
        RoutModulation.Mode mode;

        Draft(RoutModulation.Mapping route) {
            source = -1;
            mode = RoutModulation.Mode.RANGE;
            if (route == null) return;
            port = route.port;
            source = route.source;
            target = route.target;
            low = route.low;
            high = route.high;
            depth = route.depth;
            mode = route.mode;
        }
    }
}
