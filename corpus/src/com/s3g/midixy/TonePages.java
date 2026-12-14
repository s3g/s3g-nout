package com.s3g.midixy;

import java.util.Arrays;
import java.util.Locale;
import java.util.function.IntUnaryOperator;

/** Parameter metadata shared by the engine pages, trig locks, and Collision editor. */
final class TonePages {
    final int first;
    final int[] fields;
    final String[] names;
    private final int[][] pages;
    private final Parameter[] parameters;
    private final Applicability applicability;
    private final int[] dependencies;

    interface Applicability {
        boolean includes(int field, IntUnaryOperator values);
    }

    TonePages(int first, String[] names, int[][] pages, Parameter[] parameters,
              Applicability applicability, int... dependencies) {
        this.first = first;
        this.names = names;
        this.pages = pages;
        this.parameters = parameters;
        this.applicability = applicability;
        this.dependencies = dependencies;
        fields = new int[parameters.length];
        for (int i = 0; i < fields.length; ++i) fields[i] = first + i;
    }

    Parameter parameter(int field) { return parameters[field - first]; }

    /** The available pages and controls for the patch currently being edited. */
    static final class Selection {
        private TonePages tone;
        private int[] watched;
        private int[] pages;
        private int[][] fields;

        Selection update(TonePages next, IntUnaryOperator values) {
            boolean changed = next != tone;
            if (changed) {
                tone = next;
                watched = new int[tone.dependencies.length];
            }
            for (int i = 0; i < watched.length; ++i) {
                int value = values.applyAsInt(tone.dependencies[i]);
                changed |= value != watched[i];
                watched[i] = value;
            }
            if (!changed) return this;
            int[] available = new int[tone.pages.length];
            fields = new int[tone.pages.length][];
            int count = 0;
            for (int page = 0; page < tone.pages.length; ++page) {
                int[] all = tone.pages[page], visible = new int[all.length];
                int n = 0;
                for (int field : all)
                    if (tone.applicability.includes(field, values)) visible[n++] = field;
                fields[page] = n == all.length ? all : Arrays.copyOf(visible, n);
                if (n > 0) available[count++] = page;
            }
            pages = Arrays.copyOf(available, count);
            return this;
        }

        int page(int preferred) {
            return preferred >= 0 && preferred < fields.length && fields[preferred].length > 0 ? preferred : pages[0];
        }
        int position(int page) { return Arrays.binarySearch(pages, page(page)); }
        int count() { return pages.length; }
        String name(int page) { return tone.names[page(page)]; }
        int[] fields(int page) { return fields[page(page)]; }

        int advance(int page, int delta) {
            return pages[Math.max(0, Math.min(pages.length - 1, position(page) + delta))];
        }
    }

    static final class Parameter {
        final String label, shortLabel, unit;
        final int min, max, initial, step, scale;
        final boolean logarithmic;
        final String[] choices;

        Parameter(String label, String shortLabel, int min, int max, int initial, int step, int scale,
                  String unit, boolean logarithmic, String... choices) {
            this.label = label;
            this.shortLabel = shortLabel;
            this.min = min;
            this.max = max;
            this.initial = initial;
            this.step = step;
            this.scale = scale;
            this.unit = unit;
            this.logarithmic = logarithmic;
            this.choices = choices;
        }

        double sliderPosition(int value) {
            if (logarithmic) return Math.log(value / (double) min) / Math.log(max / (double) min);
            return (value - min) / (double) (max - min);
        }

        int sliderValue(double position) {
            if (position <= 0) return min;
            if (position >= 1) return max;
            double raw = logarithmic ? min * Math.pow(max / (double) min, position) : min + (max - min) * position;
            return Math.min(max, min + step * (int) Math.round((raw - min) / step));
        }

        String display(int value) {
            if (choices.length != 0) return choices[value];
            String number;
            if (scale == 1) number = Integer.toString(value);
            else {
                int decimals = scale == 10000 ? 4 : scale == 100 ? 2 : 1;
                number = String.format(Locale.ROOT, "%." + decimals + "f", value / (double) scale);
                while (number.endsWith("0")) number = number.substring(0, number.length() - 1);
                if (number.endsWith(".")) number = number.substring(0, number.length() - 1);
            }
            return unit.isEmpty() ? number : number + " " + unit;
        }
    }
}
