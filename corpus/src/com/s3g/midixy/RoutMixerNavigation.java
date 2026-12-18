package com.s3g.midixy;

import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Keeps focus by strip and parameter so it can be restored on a rebuilt mixer. */
final class RoutMixerNavigation {
    static final class Position {
        final int strip;
        final String parameter;

        Position(int strip, String parameter) {
            this.strip = strip;
            this.parameter = parameter;
        }
    }

    private final List<Map<String, View>> strips = new ArrayList<>();
    private Position position;
    private View focused;
    private boolean adjusting;

    RoutMixerNavigation(int count) {
        for (int i = 0; i < count; i++) strips.add(new LinkedHashMap<>());
    }

    void add(int strip, String parameter, View view) {
        strips.get(strip).put(parameter, view);
        view.setOnTouchListener((target, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) focus(strip, parameter);
            return false;
        });
    }

    void restore(Position previous, int defaultStrip) {
        focus(previous == null ? Math.max(0, defaultStrip) : previous.strip,
                previous == null ? null : previous.parameter);
    }

    Position position() { return position; }

    void showModulation(int bank, boolean synth, RoutModulationMixer mixer) {
        for (int i = 0; i < Math.min(GestureEngine.LANES, strips.size()); i++) {
            Map<String, View> strip = strips.get(i);
            showModulation(strip.get("LEVEL"), bank, synth, i, RoutModulation.Parameter.LEVEL, mixer);
            showModulation(strip.get("PAN"), bank, synth, i, RoutModulation.Parameter.PAN, mixer);
            showModulation(strip.get("DELAY"), bank, synth, i, RoutModulation.Parameter.DELAY, mixer);
            View ensemble = strip.get("ENSEMBLE");
            if (ensemble instanceof RoutMixerControl) {
                float playback = mixer.mixerReadback(bank, i, NoutParameterClip.ENSEMBLE);
                ((RoutMixerControl) ensemble).showModulation(playback, !Float.isNaN(playback));
            }
            showModulation(strip.get("REVERB"), bank, synth, i, RoutModulation.Parameter.REVERB, mixer);
        }
    }

    private void showModulation(View view, int bank, boolean synth, int strip,
                                RoutModulation.Parameter parameter, RoutModulationMixer mixer) {
        if (!(view instanceof RoutMixerControl)) return;
        RoutMixerControl control = (RoutMixerControl) view;
        float playback = synth ? mixer.mixerReadback(bank, strip, parameter.ordinal()) : Float.NaN;
        if (Float.isNaN(playback))
            control.showModulation(mixer.effective(bank, synth, strip, parameter, control.basePosition()), false);
        else control.showModulation(playback, true);
    }

    void move(int horizontal, int vertical) {
        if (position == null) return;
        if (adjusting && horizontal != 0) {
            ((RoutMixerControl) focused).adjustFromController(horizontal);
            return;
        }
        int strip = Math.max(0, Math.min(strips.size() - 1, position.strip + horizontal));
        String parameter = position.parameter;
        if (vertical != 0) {
            List<String> names = new ArrayList<>(strips.get(strip).keySet());
            int index = names.indexOf(parameter);
            parameter = names.get(Math.max(0, Math.min(names.size() - 1, index + vertical)));
        }
        focus(strip, parameter);
    }

    void stepStrip(int direction) {
        if (position == null) return;
        int strip = Math.floorMod(position.strip + direction, strips.size());
        focus(strip, position.parameter);
    }

    void activate() {
        if (focused instanceof RoutMixerControl) {
            adjusting = !adjusting;
            ((RoutMixerControl) focused).finishControllerAdjustment();
            drawFocus();
        } else if (focused != null) {
            focused.performClick();
        }
    }

    void clear() {
        if (focused instanceof RoutMixerControl) ((RoutMixerControl) focused).finishControllerAdjustment();
        if (focused != null) focused.setForeground(null);
        focused = null;
        adjusting = false;
    }

    private void focus(int strip, String parameter) {
        Map<String, View> controls = strips.get(strip);
        if (!controls.containsKey(parameter)) parameter = controls.keySet().iterator().next();
        View next = controls.get(parameter);
        if (focused == next && !adjusting) return;
        clear();
        focused = next;
        position = new Position(strip, parameter);
        drawFocus();
    }

    private void drawFocus() {
        float density = focused.getResources().getDisplayMetrics().density;
        GradientDrawable outline = new GradientDrawable();
        int accent = PanelStyle.ACCENT & 0x00ffffff;
        outline.setColor(accent | (adjusting ? 0x20000000 : 0x0c000000));
        outline.setStroke(Math.max(1, Math.round((adjusting ? 1.6f : 1f) * density)), PanelStyle.ACCENT);
        focused.setForeground(outline);
    }
}
