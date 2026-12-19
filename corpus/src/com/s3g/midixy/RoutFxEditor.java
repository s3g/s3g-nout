package com.s3g.midixy;

import android.view.KeyEvent;
import android.widget.LinearLayout;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleToIntFunction;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.IntToDoubleFunction;

/** Shared effect parameter pages for the stereo returns and the SYNTH bank processors. */
final class RoutFxEditor {
    private static final int COLUMNS = 4, TRAVEL = 2048;

    static final class Control {
        final RoutPercussionMix.Parameter parameter;
        final IntSupplier read;
        final IntConsumer write;
        final IntFunction<String> format;
        final BooleanSupplier available;
        final int[] choiceOrder;
        final IntToDoubleFunction position;
        final DoubleToIntFunction valueAt;
        final boolean sceneSetting;

        Control(RoutPercussionMix.Parameter parameter, IntSupplier read, IntConsumer write,
                IntFunction<String> format, BooleanSupplier available, int[] choiceOrder) {
            this(parameter, read, write, format, available, choiceOrder,
                    value -> (value - parameter.min) / (double) (parameter.max - parameter.min),
                    fraction -> parameter.min + (int) Math.round((parameter.max - parameter.min) * fraction), true);
        }

        Control(RoutPercussionMix.Parameter parameter, IntSupplier read, IntConsumer write,
                IntFunction<String> format, BooleanSupplier available, int[] choiceOrder,
                IntToDoubleFunction position, DoubleToIntFunction valueAt, boolean sceneSetting) {
            this.parameter = parameter;
            this.read = read;
            this.write = write;
            this.format = format;
            this.available = available;
            this.choiceOrder = choiceOrder;
            this.position = position;
            this.valueAt = valueAt;
            this.sceneSetting = sceneSetting;
        }
    }

    private final GestureActivity owner;
    private final String title;
    private final Field[] fields;
    private int focus;
    private boolean adjusting, adjusted;

    RoutFxEditor(GestureActivity owner, LinearLayout panel, String title, List<Control> controls) {
        this.owner = owner;
        this.title = title;
        fields = new Field[controls.size()];
        for (int i = 0; i < fields.length; i++) fields[i] = new Field(i, controls.get(i));
        RoutParameterField.addGrid(panel, fields, COLUMNS, 94);
        refresh();
    }

    void reset() { fields[focus].restoreDefault(); }

    void refresh() {
        for (Field field : fields) {
            boolean selected = field.index == focus;
            field.showFocus(selected, selected && adjusting, field.control.available.getAsBoolean());
            field.display();
        }
    }

    private void select(int index) {
        focus = index;
        adjusting = adjusted = false;
        refresh();
    }

    void move(int dx, int dy) {
        if (adjusting) {
            int step = dx != 0 ? dx : -dy * 10;
            Field field = fields[focus];
            if (field.change(field.control.read.getAsInt() + step, !adjusted)) adjusted = true;
        } else {
            int next = RoutParameterField.neighbor(fields, COLUMNS, focus, dx, dy);
            if (next != focus) select(next);
        }
    }

    boolean key(KeyEvent event) {
        boolean press = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (press && fields[focus].available()) {
                    if (fields[focus].parameter.choices != null) fields[focus].choose();
                    else {
                        adjusting = !adjusting;
                        adjusted = false;
                        refresh();
                    }
                }
                return true;
            case KeyEvent.KEYCODE_BUTTON_X:
                return owner.handleTapeBrake(press);
            case KeyEvent.KEYCODE_BUTTON_Y:
                if (press) reset();
                return true;
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BACK:
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) owner.closeUpperPanel();
                return true;
            default:
                return false;
        }
    }

    private final class Field extends RoutParameterField {
        final int index;
        final Control control;
        final RoutPercussionMix.Parameter parameter;

        Field(int index, Control control) {
            super(owner, control.parameter.label, control.parameter.choices == null ? TRAVEL : 0);
            this.index = index;
            this.control = control;
            parameter = control.parameter;
        }

        @Override void focusField() { select(index); }

        @Override boolean adjustPosition(int position, boolean undo) {
            return change(control.valueAt.applyAsInt(position / (double) TRAVEL), undo);
        }

        @Override void finishChange() { refresh(); }

        @Override void restoreDefault() {
            clearTap();
            adjusted = false;
            change(parameter.initial, true);
        }

        boolean change(int value, boolean undo) {
            value = Math.max(parameter.min, Math.min(parameter.max, value));
            if (!available() || control.read.getAsInt() == value) return false;
            if (undo && control.sceneSetting) owner.rememberUndo();
            control.write.accept(value);
            if (control.sceneSetting) owner.scheduleWorkingSession();
            refresh();
            return true;
        }

        @Override void choose() {
            select(index);
            String[] choices = parameter.choices;
            int[] order = control.choiceOrder;
            int selected = control.read.getAsInt();
            if (order != null) {
                choices = new String[order.length];
                for (int i = 0; i < order.length; i++) {
                    choices[i] = parameter.choices[order[i]];
                    if (order[i] == control.read.getAsInt()) selected = i;
                }
            }
            owner.chooseParameter(title, parameter.label, choices, selected,
                    choice -> change(order == null ? choice : order[choice], true));
        }

        void display() {
            int value = control.read.getAsInt();
            int position = (int) Math.round(control.position.applyAsDouble(value) * TRAVEL);
            String text = parameter.choices == null ? control.format.apply(value) : parameter.choices[value];
            showValue(text, position, false, Float.NaN);
        }
    }
}
