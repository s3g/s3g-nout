package com.s3g.nout;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Arrays;
import java.util.Locale;
import java.util.function.IntConsumer;

final class NoutControlPanel extends LinearLayout {
    private static final int DISPLAY_MS = 16;
    private static final int PARAMETERS = NoutControlTarget.ALL.length;
    private static final int TARGETS = NoutEngine.COUNT * PARAMETERS;
    private static final String[] HEADS = {"H1", "H2", "H3", "H4", "H5", "H6"};
    private static final String[] SHAPES = {"Sine", "Triangle", "Ramp", "Square"};

    interface Listener {
        void midi(int head, NoutControlTarget parameter, int value);
        void displayLfos();
    }

    private final NoutActivity owner;
    private final SharedPreferences project, mappings;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final NoutMidiInput midi;
    private final int[] targetsForCc = new int[NoutMidiInput.CC_KEYS], ccForTarget = new int[TARGETS];
    private final Lfo[] lfos = new Lfo[NoutLfo.COUNT];
    private final Button[] lfoButtons = new Button[NoutLfo.COUNT];
    private final Button midiTarget, learn, unbind, lfoTarget, enable;
    private final TextView midiStatus;
    private final Fader rate, depth;
    private final NoutDropdown shape, offsetMode;
    private int ports, selectedTarget, selectedLfo;
    private boolean started, learning;
    private boolean displayPosted, installed;
    private final Runnable tick = this::updateDisplay;

    NoutControlPanel(NoutActivity owner, SharedPreferences project, Listener listener) {
        super(owner);
        this.owner = owner;
        this.project = project;
        this.listener = listener;
        mappings = owner.getSharedPreferences("nout-midi", Context.MODE_PRIVATE);
        Arrays.fill(ccForTarget, -1);
        Arrays.fill(targetsForCc, -1);
        for (int target = 0; target < TARGETS; target++) {
            int cc = mappings.getInt(key(target), -1);
            if (cc >= 0 && cc < targetsForCc.length) bind(target, cc, false);
        }
        for (int index = 0; index < lfos.length; index++) {
            Lfo lfo = lfos[index] = new Lfo();
            String key = lfoKey(index);
            lfo.target = targetForKey(project.getString(key + "target", ""));
            lfo.rate = clamp(project.getInt(key + "rate", 520), NoutLfo.RATE_STEPS);
            lfo.depth = clamp(project.getInt(key + "depth", 25), 100);
            lfo.shape = clamp(project.getInt(key + "shape", 0), SHAPES.length - 1);
            lfo.automatic = project.getBoolean(key + "auto", false);
            lfo.enabled = lfo.target >= 0 && project.getBoolean(key + "on", false);
        }

        setOrientation(VERTICAL);
        owner.addSectionHeading(this, "MIDI MAP");
        LinearLayout midiRow = owner.row();
        midiTarget = owner.button("", () -> selectTarget("MIDI target", selectedTarget, target -> {
            selectedTarget = target;
            learning = false;
            refreshMidi();
        }));
        learn = owner.button("Learn", () -> {
            learning = !learning;
            refreshMidi();
        });
        unbind = owner.button("Clear", () -> {
            int cc = ccForTarget[selectedTarget];
            if (cc >= 0) targetsForCc[cc] = -1;
            ccForTarget[selectedTarget] = -1;
            mappings.edit().remove(key(selectedTarget)).apply();
            learning = false;
            refreshMidi();
        });
        Button mappingsButton = owner.button("Mappings", this::showMappings);
        for (Button button : new Button[]{midiTarget, learn, unbind, mappingsButton}) owner.distribute(midiRow, button);
        addView(midiRow);
        midiStatus = owner.label("", 13, NoutActivity.MUTED);
        addView(midiStatus, new LayoutParams(-1, owner.dp(31)));

        owner.addSectionHeading(this, "LFO");
        LinearLayout slots = owner.row();
        for (int index = 0; index < lfos.length; index++) {
            final int slot = index;
            lfoButtons[index] = owner.selectionButton("", () -> {
                selectedLfo = slot;
                refreshLfo();
            });
            owner.distribute(slots, lfoButtons[index]);
        }
        LayoutParams slotRow = new LayoutParams(-1, -2);
        slotRow.bottomMargin = owner.dp(6);
        addView(slots, slotRow);

        LinearLayout assignment = owner.row();
        lfoTarget = owner.button("", () -> {
            int slot = selectedLfo;
            selectTarget("LFO " + (slot + 1) + " target", lfos[slot].target, target -> {
                lfos[slot].target = target;
                updateLfo(slot);
            });
        });
        shape = new NoutDropdown(owner, "LFO shape", SHAPES, choice -> {
            lfos[selectedLfo].shape = choice;
            updateLfo(selectedLfo);
        });
        offsetMode = new NoutDropdown(owner, "LFO offset", new String[]{"Offset · BASE", "Offset · AUTO"}, choice -> {
            lfos[selectedLfo].automatic = choice == 1;
            updateLfo(selectedLfo);
        });
        enable = owner.button("", () -> {
            Lfo lfo = lfos[selectedLfo];
            lfo.enabled = !lfo.enabled;
            updateLfo(selectedLfo);
        });
        for (Button button : new Button[]{lfoTarget, shape.button, offsetMode.button, enable}) {
            owner.distribute(assignment, button);
        }
        ((LayoutParams) lfoTarget.getLayoutParams()).weight = 2;
        LayoutParams assignmentRow = new LayoutParams(-1, -2);
        assignmentRow.bottomMargin = owner.dp(6);
        addView(assignment, assignmentRow);

        LinearLayout faders = owner.row();
        rate = new Fader(faders, "Rate", NoutLfo.RATE_STEPS, value -> {
            lfos[selectedLfo].rate = value;
            updateLfo(selectedLfo);
        });
        depth = new Fader(faders, "Depth", 100, value -> {
            lfos[selectedLfo].depth = value;
            updateLfo(selectedLfo);
        });
        addView(faders);

        midi = new NoutMidiInput(owner, this::receiveCc, count -> {
            ports = count;
            refreshMidi();
        });
        refreshMidi();
        refreshLfo();
    }

    void start() {
        if (started) return;
        started = true;
        midi.start();
        if (installed) owner.audio.enableLfos(true);
        else {
            NoutLfo.Route[] routes = new NoutLfo.Route[lfos.length];
            for (int slot = 0; slot < routes.length; slot++) routes[slot] = lfos[slot].route();
            owner.audio.installLfos(routes);
            installed = true;
        }
        scheduleDisplay();
    }

    void stop() {
        if (!started) return;
        started = false;
        learning = false;
        midi.stop();
        ui.removeCallbacks(tick);
        displayPosted = false;
        owner.audio.enableLfos(false);
    }

    private void receiveCc(int cc, int value) {
        if (learning) {
            learning = false;
            bind(selectedTarget, cc, true);
            refreshMidi();
            return;
        }
        int target = targetsForCc[cc];
        if (target < 0) return;
        NoutControlTarget parameter = parameter(target);
        listener.midi(target / PARAMETERS, parameter, parameter.fromCc(value));
    }

    private void bind(int target, int cc, boolean save) {
        int other = targetsForCc[cc], old = ccForTarget[target];
        if (old >= 0) targetsForCc[old] = -1;
        if (other >= 0) ccForTarget[other] = -1;
        targetsForCc[cc] = target;
        ccForTarget[target] = cc;
        if (save) {
            SharedPreferences.Editor editor = mappings.edit();
            if (other >= 0) editor.remove(key(other));
            editor.putInt(key(target), cc).apply();
        }
    }

    private void showMappings() {
        java.util.ArrayList<String> labels = new java.util.ArrayList<>();
        java.util.ArrayList<Integer> targets = new java.util.ArrayList<>();
        for (int target = 0; target < TARGETS; target++) {
            if (ccForTarget[target] < 0) continue;
            labels.add(label(target) + " · " + describeCc(ccForTarget[target]));
            targets.add(target);
        }
        if (targets.isEmpty()) {
            owner.alert().setTitle("MIDI mappings").setMessage("Choose a target and tap Learn, then move a MIDI control.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        owner.alert().setTitle("MIDI mappings")
                .setItems(labels.toArray(new String[0]), (dialog, choice) -> {
                    selectedTarget = targets.get(choice);
                    learning = false;
                    refreshMidi();
                }).setNegativeButton("Close", null).show();
    }

    private void selectTarget(String title, int target, IntConsumer choose) {
        int currentHead = target < 0 ? owner.selectedHead : target / PARAMETERS;
        owner.alert().setTitle(title + " · head").setSingleChoiceItems(HEADS, currentHead, (dialog, head) -> {
            dialog.dismiss();
            String[] names = new String[PARAMETERS];
            for (int i = 0; i < names.length; i++) names[i] = NoutControlTarget.ALL[i].label;
            owner.alert().setTitle(title + " · " + HEADS[head])
                    .setSingleChoiceItems(names, target >= 0 && target / PARAMETERS == head
                            ? target % PARAMETERS : -1, (itemDialog, choice) -> {
                        itemDialog.dismiss();
                        choose.accept(head * PARAMETERS + choice);
                    }).setNegativeButton("Cancel", null).show();
        }).setNegativeButton("Cancel", null).show();
    }

    private void refreshMidi() {
        int cc = ccForTarget[selectedTarget];
        midiTarget.setText(label(selectedTarget));
        learn.setText(learning ? "Cancel learn" : "Learn");
        owner.shade(learn, learning, NoutActivity.ACTIVE);
        unbind.setEnabled(cc >= 0);
        String input = ports < 0 ? "MIDI unavailable" : ports == 0 ? "Waiting for MIDI controller"
                : ports + " MIDI " + (ports == 1 ? "port" : "ports");
        midiStatus.setText(input + " · " + (learning ? "Move a CC control" : cc < 0 ? "Unmapped" : describeCc(cc)));
    }

    private void refreshLfo() {
        Lfo lfo = lfos[selectedLfo];
        for (int i = 0; i < lfos.length; i++) {
            lfoButtons[i].setText((i + 1) + (lfos[i].enabled ? " ·" : ""));
            lfoButtons[i].setContentDescription("LFO " + (i + 1) + (lfos[i].enabled ? " on" : " off"));
            owner.shade(lfoButtons[i], i == selectedLfo, NoutActivity.ACTIVE);
        }
        lfoTarget.setText(lfo.target < 0 ? "Choose target" : label(lfo.target));
        shape.set(lfo.shape);
        offsetMode.set(lfo.automatic ? 1 : 0);
        enable.setText(lfo.enabled ? "On" : "Off");
        enable.setContentDescription(lfo.enabled ? "Turn LFO off" : "Turn LFO on");
        enable.setEnabled(lfo.target >= 0);
        owner.shade(enable, lfo.enabled, NoutActivity.ACTIVE);
        rate.set(lfo.rate, String.format(Locale.US, "%.2f Hz", NoutLfo.frequency(lfo.rate)));
        depth.set(lfo.depth, lfo.depth + "%");
    }

    private void updateLfo(int index) {
        Lfo lfo = lfos[index];
        String key = lfoKey(index);
        project.edit().putString(key + "target", lfo.target < 0 ? "" : key(lfo.target))
                .putInt(key + "rate", lfo.rate).putInt(key + "depth", lfo.depth)
                .putInt(key + "shape", lfo.shape).putBoolean(key + "auto", lfo.automatic)
                .putBoolean(key + "on", lfo.enabled).apply();
        refreshLfo();
        if (started) {
            owner.audio.setLfo(index, lfo.route());
            scheduleDisplay();
        }
    }

    private void scheduleDisplay() {
        if (displayPosted) return;
        displayPosted = true;
        ui.postDelayed(tick, DISPLAY_MS);
    }

    private void updateDisplay() {
        displayPosted = false;
        if (!started) return;
        listener.displayLfos();
        for (Lfo lfo : lfos) if (lfo.enabled && lfo.depth > 0) {
            scheduleDisplay();
            return;
        }
    }

    private static int clamp(int value, int max) { return Math.max(0, Math.min(max, value)); }
    private static NoutControlTarget parameter(int target) { return NoutControlTarget.ALL[target % PARAMETERS]; }
    private static String key(int target) { return NoutControlTarget.key(target / PARAMETERS, parameter(target)); }
    private static String label(int target) { return parameter(target).label(target / PARAMETERS); }
    private static String lfoKey(int index) { return "lfo" + index + "."; }
    private static String describeCc(int cc) { return "Ch " + (cc / 128 + 1) + " · CC " + cc % 128; }

    private static int targetForKey(String key) {
        for (int target = 0; target < TARGETS; target++) if (key(target).equals(key)) return target;
        return -1;
    }

    private static final class Lfo {
        int target, rate, depth, shape;
        boolean enabled, automatic;

        NoutLfo.Route route() {
            return enabled ? new NoutLfo.Route(target / PARAMETERS, parameter(target), rate, depth, shape, automatic) : null;
        }
    }

    private final class Fader {
        private final SeekBar slider;
        private final TextView text;

        Fader(LinearLayout row, String label, int maximum, IntConsumer change) {
            LinearLayout column = owner.column(), captions = owner.row();
            captions.addView(owner.label(label, 13, NoutActivity.INK), new LayoutParams(0, -2, 1));
            text = owner.label("", 13, NoutActivity.ACTIVE);
            captions.addView(text);
            column.addView(captions, new LayoutParams(-1, owner.dp(23)));
            slider = new NoutSlider(owner);
            slider.setMax(maximum);
            slider.setContentDescription("LFO " + label);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    if (fromUser) change.accept(progress);
                }
                @Override public void onStartTrackingTouch(SeekBar bar) { }
                @Override public void onStopTrackingTouch(SeekBar bar) { }
            });
            column.addView(slider, new LayoutParams(-1, owner.dp(42)));
            LayoutParams cell = new LayoutParams(0, -2, 1);
            if (row.getChildCount() != 0) cell.leftMargin = owner.dp(8);
            row.addView(column, cell);
        }

        void set(int value, String label) {
            slider.setProgress(value);
            text.setText(label);
        }
    }
}
