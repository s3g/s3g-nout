package com.s3g.midixy;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.text.TextUtils;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

final class RoutModPatchView extends LinearLayout {
    private static final int POSITION_COLOR = 0xff8bcfc0;
    private static final int MOTION_COLOR = 0xffe2b288;
    private static final int SPATIAL_COLOR = 0xffbdb2ed;
    private final Activity owner;
    private final RoutModEditor.Host host;
    private final ListView routeList = new ListView(getContext());
    private final RouteAdapter routeAdapter = new RouteAdapter();
    private final Column sources = new Column();
    private final Column targets = new Column();
    private final WireView wires = new WireView();
    private final LinearLayout graph = row();
    private final LinearLayout dashboard = row();
    private final Button mapTab, routesTab, edit, remove, goTo, enableInternal;
    private final TextView detail;
    private final int[] coordinate = new int[2];
    private int fromBank, toBank = -1, source = -1;
    private Route selected;
    private boolean listOpen;
    private boolean dragging;
    private float dragX, dragY, activity = Float.NaN;

    RoutModPatchView(Activity owner, RoutModEditor.Host host, int bank) {
        super(owner);
        this.owner = owner;
        this.host = host;
        fromBank = bank;
        setOrientation(VERTICAL);
        setPadding(0, dp(5), 0, 0);

        LinearLayout tabs = row();
        mapTab = button("WIRES", () -> setListOpen(false));
        routesTab = button("ROUTES", () -> setListOpen(true));
        tabs.addView(mapTab, weighted(.24f));
        tabs.addView(routesTab, weighted(.24f));
        detail = text("", 13, PanelStyle.DIM);
        detail.setPadding(dp(12), 0, 0, 0);
        tabs.addView(detail, weighted(.52f));
        addView(tabs, new LayoutParams(-1, dp(40)));

        graph.addView(sources.body, new LayoutParams(0, -1, 1f));
        LinearLayout gutter = column();
        gutter.addView(new View(getContext()), new LayoutParams(-1, dp(104)));
        gutter.addView(wires, new LayoutParams(-1, 0, 1));
        graph.addView(gutter, new LayoutParams(0, -1, .65f));
        graph.addView(targets.body, new LayoutParams(0, -1, 1.18f));
        addView(graph, new LayoutParams(-1, 0, 1));
        PanelStyle.menuList(routeList);
        routeList.setAdapter(routeAdapter);
        addView(routeList, new LayoutParams(-1, 0, 1));
        edit = button("EDIT", this::editSelected);
        remove = button("REMOVE", () -> remove(selected));
        goTo = button("GO TO TARGET", () -> {
            if (selected != null) host.goToModTarget(selected.mapping.target);
        });
        enableInternal = button("ENABLE INTERNAL + USB", () -> {
            host.setCcOutput(fromBank, RoutModulation.Output.BOTH);
            refresh();
        });
        dashboard.addView(edit, weighted(1));
        dashboard.addView(remove, weighted(1));
        dashboard.addView(goTo, weighted(1));
        dashboard.addView(enableInternal, weighted(1));
        addView(dashboard, new LayoutParams(-1, dp(40)));

        for (int i = 0; i < host.banks().length; i++) {
            if (host.banks()[i].noteMode()) {
                toBank = i;
                break;
            }
        }
        updateColumns();
        setListOpen(false);
    }

    private void updateColumns() {
        makeBankButtons(sources, true);
        makeBankButtons(targets, false);
        fillSources();
        fillTargets();
    }

    private void makeBankButtons(Column column, boolean sourceSide) {
        column.banks.removeAllViews();
        for (int i = 0; i < host.banks().length; i++) {
            final int bank = i;
            if (sourceSide ? host.banks()[i].noteMode() && host.mappings(i).isEmpty()
                    : !host.banks()[i].noteMode() && !hasDestination(i)) continue;
            Button tab = button(RoutPercussion.bankName(i), () -> {
                if (sourceSide) {
                    if (fromBank == bank) return;
                    fromBank = bank;
                    source = -1;
                } else {
                    if (toBank == bank) return;
                    toBank = bank;
                }
                selected = null;
                if (sourceSide) {
                    updateColumns();
                } else {
                    makeBankButtons(targets, false);
                    fillTargets();
                }
                refresh();
            });
            tab.setContentDescription((sourceSide ? "Source bank " : "Destination bank ") + RoutPercussion.bankName(i));
            PanelStyle.tab(tab, i == (sourceSide ? fromBank : toBank), PanelStyle.ACCENT);
            column.banks.addView(tab, weighted(1));
        }
    }

    private boolean hasDestination(int bank) {
        for (int origin = 0; origin < host.banks().length; origin++) {
            for (RoutModulation.Mapping mapping : host.mappings(origin)) {
                if (RoutModulation.targetBank(mapping.target) == bank) return true;
            }
        }
        return false;
    }

    private void fillSources() {
        sources.clear("SOURCE  /  " + RoutPercussion.bankName(fromBank));
        String[] headers = {"POSITION", "MOTION", "SPATIAL"};
        String[] jumps = {"POS", "MOTION", "SPATIAL"};
        for (int group = 0; group < headers.length; group++) {
            View heading = sources.heading(headers[group]);
            sources.addJump(jumps[group], heading);
            for (int signal = 0; signal < RoutModulation.SOURCES; signal++) {
                if (group != group(signal)) continue;
                final int id = signal;
                LinearLayout line = row();
                TextView label = endpoint(RoutModulation.sourceLabel(signal), () -> chooseSource(id));
                line.addView(label, new LayoutParams(0, -1, 1));
                TextView jack = endpoint("●", () -> chooseSource(id));
                jack.setGravity(Gravity.CENTER);
                jack.setContentDescription("Connect " + RoutModulation.sourceLabel(signal));
                jack.setTextColor(color(signal));
                jack.setOnTouchListener((view, event) -> drag(id, event));
                line.addView(jack, new LayoutParams(dp(44), -1));
                sources.add(id, line);
            }
        }
    }

    private void fillTargets() {
        targets.clear(toBank < 0 ? "DESTINATION" : "DESTINATION  /  " + RoutPercussion.bankName(toBank));
        if (toBank < 0) {
            targets.heading("Choose a PERC or SYNTH bank");
            return;
        }
        GestureEngine bank = host.banks()[toBank];
        if (bank.noteMode()) addTargetRows(bank.synthMode());
        for (boolean synth : new boolean[] {false, true}) {
            if (bank.noteMode() && bank.synthMode() == synth) continue;
            boolean saved = false;
            for (RoutModulation.Mapping mapping : host.mappings(fromBank)) {
                if (RoutModulation.targetBank(mapping.target) == toBank
                        && RoutModulation.targetSynth(mapping.target) == synth) {
                    saved = true;
                    break;
                }
            }
            if (saved) addTargetRows(synth);
        }
    }

    private void addTargetRows(boolean synth) {
        boolean available = destinationAvailable(toBank, synth);
        for (int strip = 0; strip < GestureEngine.LANES; strip++) {
            String address = synth ? RoutPercussion.pathName(strip) : RoutPercussion.nodeName(strip);
            View heading = targets.heading(address + (available ? "" : "  /  INACTIVE"));
            if (available) targets.addJump(address, heading);
            for (RoutModulation.Parameter param : RoutModulation.Parameter.values()) {
                if (!synth && param == RoutModulation.Parameter.CUTOFF) continue;
                int id = RoutModulation.target(toBank, synth, strip, param);
                targets.add(id, endpoint("●  " + param.label, () -> connect(id)));
            }
        }
    }

    private boolean destinationAvailable(int bank, boolean synth) {
        return synth ? host.banks()[bank].synthMode() : host.banks()[bank].percussionMode();
    }

    private void chooseSource(int signal) {
        source = signal;
        selected = null;
        refresh();
    }

    private void connect(int target) {
        List<RoutModulation.Mapping> current = host.mappings(fromBank);
        for (RoutModulation.Mapping mapping : current) {
            if (mapping.target == target && (source < 0 || mapping.source == source)) {
                select(new Route(fromBank, mapping));
                return;
            }
        }
        if (source < 0 || host.banks()[fromBank].noteMode()
                || !destinationAvailable(toBank, RoutModulation.targetSynth(target))
                || current.size() >= RoutModulation.MAX_MAPPINGS) return;
        RoutModulation.Mapping mapping = new RoutModulation.Mapping(null, source, target,
                RoutModulation.Mode.OFFSET, 0, 100, 50);
        List<RoutModulation.Mapping> updated = new ArrayList<>(current);
        updated.add(mapping);
        host.save(fromBank, updated);
        select(new Route(fromBank, mapping));
    }

    private void select(Route route) {
        selected = route;
        activity = Float.NaN;
        source = route.mapping.source;
        refresh();
    }

    void reveal(int bank, RoutModulation.Mapping mapping) {
        reveal(new Route(bank, mapping));
    }

    private void reveal(Route route) {
        fromBank = route.bank;
        toBank = RoutModulation.targetBank(route.mapping.target);
        updateColumns();
        setListOpen(false);
        select(route);
        sources.reveal(source);
        targets.reveal(route.mapping.target);
    }

    private void remove(Route route) {
        if (route == null) return;
        List<RoutModulation.Mapping> updated = new ArrayList<>(host.mappings(route.bank));
        int index = route.indexIn(updated);
        if (index < 0) return;
        updated.remove(index);
        host.save(route.bank, updated);
        if (selected != null && selected.mapping == route.mapping) selected = null;
        if (listOpen) populateRoutes();
        refresh();
    }

    private void editSelected() {
        if (selected == null) return;
        Route route = selected;
        new RoutModEditor(owner, host).editWire(route.mapping, mapping -> {
            List<RoutModulation.Mapping> updated = new ArrayList<>(host.mappings(route.bank));
            int index = route.indexIn(updated);
            if (index < 0) return;
            updated.set(index, mapping);
            host.save(route.bank, updated);
            select(new Route(route.bank, mapping));
        });
    }

    private void setListOpen(boolean open) {
        listOpen = open;
        graph.setVisibility(open ? GONE : VISIBLE);
        dashboard.setVisibility(open ? GONE : VISIBLE);
        routeList.setVisibility(open ? VISIBLE : GONE);
        if (open) populateRoutes();
        refresh();
    }

    void restoreView(RoutModPatchView previous) {
        fromBank = previous.fromBank;
        toBank = previous.toBank;
        source = previous.source;
        if (previous.selected != null) {
            RoutModulation.Mapping before = previous.selected.mapping;
            for (RoutModulation.Mapping route : host.mappings(fromBank)) {
                if (route.source == before.source && route.target == before.target) {
                    selected = new Route(fromBank, route);
                    break;
                }
            }
        }
        updateColumns();
        setListOpen(previous.listOpen);
        int sourceY = previous.sources.scroll.getScrollY();
        int targetY = previous.targets.scroll.getScrollY();
        int listPosition = previous.routeList.getFirstVisiblePosition();
        View first = previous.routeList.getChildAt(0);
        int listOffset = first == null ? 0 : first.getTop();
        post(() -> {
            sources.scroll.scrollTo(0, sourceY);
            targets.scroll.scrollTo(0, targetY);
            if (listOpen) routeList.setSelectionFromTop(listPosition, listOffset);
        });
    }

    private void populateRoutes() {
        List<Route> all = routeAdapter.routes;
        all.clear();
        for (int bank = 0; bank < host.banks().length; bank++) {
            for (RoutModulation.Mapping mapping : host.mappings(bank)) all.add(new Route(bank, mapping));
        }
        routeAdapter.notifyDataSetChanged();
    }

    private void refresh() {
        int count = 0;
        for (int i = 0; i < host.banks().length; i++) count += host.mappings(i).size();
        routesTab.setText("ROUTES " + count);
        PanelStyle.tab(routesTab, listOpen, PanelStyle.ACCENT);
        PanelStyle.tab(mapTab, !listOpen, PanelStyle.ACCENT);
        edit.setEnabled(selected != null);
        remove.setEnabled(selected != null);
        goTo.setEnabled(selected != null && destinationAvailable(
                RoutModulation.targetBank(selected.mapping.target), RoutModulation.targetSynth(selected.mapping.target)));
        GestureEngine bank = host.banks()[fromBank];
        boolean usbOnly = !bank.noteMode() && !bank.modulation.output.internal();
        enableInternal.setVisibility(usbOnly ? VISIBLE : GONE);
        sources.title.setText("SOURCE  /  " + RoutPercussion.bankName(fromBank)
                + (usbOnly ? "  /  USB ONLY" : ""));
        detail.setText(listOpen ? count == 0 ? "No modulation routes yet" : "ALL BANKS" : selected != null ? selected.label() + "  /  " + setting(selected.mapping)
                : source < 0 ? "Select a source or drag its jack" : RoutPercussion.bankName(fromBank)
                + ":" + RoutModulation.sourceLabel(source) + "  →  choose a destination");
        sources.highlight(source);
        targets.highlight(selected == null ? -1 : selected.mapping.target);
        wires.invalidate();
    }

    void showActivity(RoutModulationMixer mixer) {
        float value = selected != null && enabled(selected)
                ? mixer.source(selected.bank, selected.mapping.source) : Float.NaN;
        if (Float.compare(value, activity) == 0) return;
        activity = value;
        wires.invalidate();
    }

    private boolean enabled(Route route) {
        return enabled(route.bank, route.mapping);
    }

    private boolean enabled(int bank, RoutModulation.Mapping mapping) {
        GestureEngine origin = host.banks()[bank];
        return !origin.noteMode() && origin.modulation.output.internal()
                && destinationAvailable(RoutModulation.targetBank(mapping.target), RoutModulation.targetSynth(mapping.target));
    }

    private boolean drag(int signal, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                chooseSource(signal);
                sources.scroll.requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                wires.getLocationOnScreen(coordinate);
                dragX = event.getRawX() - coordinate[0];
                dragY = event.getRawY() - coordinate[1];
                dragging = true;
                wires.invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                int target = targets.hit(event.getRawX(), event.getRawY());
                if (target >= 0) connect(target);
                // Fall through.
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                sources.scroll.requestDisallowInterceptTouchEvent(false);
                wires.invalidate();
                return true;
            default: return true;
        }
    }

    private static int group(int signal) {
        if (signal >= RoutModulation.SPATIAL_START) return 2;
        return signal % RoutModulation.PATH_SIZE < 3 ? 0 : 1;
    }

    private static int color(int signal) {
        return group(signal) == 0 ? POSITION_COLOR : group(signal) == 1 ? MOTION_COLOR : SPATIAL_COLOR;
    }

    private static String setting(RoutModulation.Mapping mapping) {
        return mapping.mode == RoutModulation.Mode.RANGE ? "RANGE " + mapping.low + "–" + mapping.high + "%"
                : "OFFSET " + (mapping.depth > 0 ? "+" : "") + mapping.depth + "%";
    }

    private int dp(int value) { return PanelStyle.dp(getContext(), value); }

    private TextView text(String label, int size, int color) {
        TextView view = new TextView(getContext());
        PanelStyle.menuText(view, true, false);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setText(label);
        return view;
    }

    private TextView endpoint(String label, Runnable action) {
        TextView view = new TextView(getContext());
        PanelStyle.menuRow(view, true);
        view.setText(label);
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private Button button(String label, Runnable action) {
        Button button = new Button(getContext());
        PanelStyle.menuButton(button, true, false);
        PanelStyle.typography(button);
        button.setText(label);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private LinearLayout row() { return new LinearLayout(getContext()); }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(getContext());
        column.setOrientation(VERTICAL);
        return column;
    }

    private static LayoutParams weighted(float weight) { return new LayoutParams(0, -1, weight); }

    private final class Column {
        final LinearLayout body = column(), banks = row(), jumps = row(), items = column();
        final ScrollView scroll = new ScrollView(getContext());
        final SparseArray<View> endpoints = new SparseArray<>();
        final TextView title = text("", 13, PanelStyle.ACCENT);

        Column() {
            body.addView(title, new LayoutParams(-1, dp(30)));
            body.addView(banks, new LayoutParams(-1, dp(40)));
            body.addView(jumps, new LayoutParams(-1, dp(34)));
            scroll.addView(items);
            scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
                if (wires != null) wires.invalidate();
            });
            body.addView(scroll, new LayoutParams(-1, 0, 1));
        }

        void clear(String label) {
            title.setText(label);
            items.removeAllViews();
            jumps.removeAllViews();
            endpoints.clear();
            scroll.scrollTo(0, 0);
        }

        View heading(String label) {
            TextView heading = text(label, 12, PanelStyle.DIM);
            heading.setPadding(dp(8), 0, 0, 0);
            items.addView(heading, new LayoutParams(-1, dp(27)));
            return heading;
        }

        void addJump(String label, View heading) {
            Button jump = button(label, () -> scroll.smoothScrollTo(0, heading.getTop()));
            PanelStyle.tab(jump, false, PanelStyle.ACCENT);
            jumps.addView(jump, weighted(1));
        }

        void add(int id, View item) {
            endpoints.put(id, item);
            items.addView(item, new LayoutParams(-1, dp(43)));
        }

        void highlight(int selectedId) {
            for (int i = 0; i < endpoints.size(); i++) {
                View endpoint = endpoints.valueAt(i);
                endpoint.setSelected(endpoints.keyAt(i) == selectedId);
            }
        }

        void reveal(int id) {
            View view = endpoints.get(id);
            if (view != null) scroll.post(() -> scroll.scrollTo(0,
                    view.getTop() - (scroll.getHeight() - view.getHeight()) / 2));
        }

        float center(int id) {
            View view = endpoints.get(id);
            return view == null ? Float.NaN : view.getTop() + view.getHeight() * .5f - scroll.getScrollY();
        }

        int hit(float x, float y) {
            scroll.getLocationOnScreen(coordinate);
            if (x < coordinate[0] || x >= coordinate[0] + scroll.getWidth()
                    || y < coordinate[1] || y >= coordinate[1] + scroll.getHeight()) return -1;
            float local = y - coordinate[1] + scroll.getScrollY();
            for (int i = 0; i < endpoints.size(); i++) {
                View item = endpoints.valueAt(i);
                if (local >= item.getTop() && local < item.getBottom()) return endpoints.keyAt(i);
            }
            return -1;
        }
    }

    private final class RouteAdapter extends BaseAdapter {
        final List<Route> routes = new ArrayList<>();

        @Override public int getCount() { return routes.size(); }
        @Override public Route getItem(int index) { return routes.get(index); }
        @Override public long getItemId(int index) { return index; }

        @Override public View getView(int index, View recycled, ViewGroup parent) {
            LinearLayout line = recycled instanceof LinearLayout ? (LinearLayout) recycled : row();
            if (line.getChildCount() == 0) {
                line.addView(endpoint("", () -> { }), new LayoutParams(0, dp(46), 1));
                line.addView(button("REMOVE", () -> { }), new LayoutParams(dp(98), dp(46)));
            }
            Route route = getItem(index);
            TextView label = (TextView) line.getChildAt(0);
            GestureEngine bank = host.banks()[route.bank];
            String status = !bank.noteMode() && !bank.modulation.output.internal() ? "   /   USB ONLY" : "";
            label.setText(route.label() + "   /   " + setting(route.mapping) + status);
            label.setTextColor(enabled(route) ? PanelStyle.TEXT : PanelStyle.DIM);
            label.setOnClickListener(v -> reveal(route));
            line.getChildAt(1).setOnClickListener(v -> remove(route));
            return line;
        }
    }

    private final class WireView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        WireView() {
            super(RoutModPatchView.this.getContext());
            setContentDescription("Modulation connections");
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override protected void onDraw(Canvas canvas) {
            for (RoutModulation.Mapping mapping : host.mappings(fromBank)) {
                if (selected == null || selected.mapping != mapping) drawMapping(canvas, mapping, false);
            }
            if (selected != null) drawMapping(canvas, selected.mapping, true);
            if (dragging && source >= 0) {
                drawLine(canvas, clampY(sources.center(source)), dragY,
                        Math.max(0, Math.min(getWidth(), dragX)), color(source), 255, dp(3));
            }
        }

        private void drawMapping(Canvas canvas, RoutModulation.Mapping mapping, boolean highlight) {
            float from = sources.center(mapping.source), to = targets.center(mapping.target);
            if (!visible(from, to)) return;
            boolean endpointsVisible = onScreen(from) && onScreen(to);
            boolean on = enabled(fromBank, mapping);
            int alpha = on ? (highlight ? 255 : 185) : (highlight ? 155 : 85);
            drawLine(canvas, clampY(from), clampY(to), getWidth(), color(mapping.source),
                    endpointsVisible ? alpha : alpha / 2, dp(highlight ? 4 : 2));
            if (highlight && on && !Float.isNaN(activity)) {
                float fraction = .07f + .86f * activity;
                float weight = fraction * fraction * (3 - 2 * fraction);
                paint.setColor(PanelStyle.TEXT);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(getWidth() * fraction, clampY(from) + weight * (clampY(to) - clampY(from)),
                        dp(4), paint);
                paint.setStyle(Paint.Style.STROKE);
            }
        }

        private void drawLine(Canvas canvas, float from, float to, float end, int color, int alpha, float width) {
            path.rewind();
            path.moveTo(0, from);
            path.cubicTo(end / 3f, from, end * 2f / 3f, to, end, to);
            paint.setColor(color);
            paint.setAlpha(alpha);
            paint.setStrokeWidth(width);
            canvas.drawPath(path, paint);
        }

        private boolean onScreen(float y) { return y >= 0 && y <= getHeight(); }
        private boolean visible(float from, float to) {
            return !Float.isNaN(from) && !Float.isNaN(to) && (onScreen(from) || onScreen(to));
        }
        private float clampY(float y) { return Math.max(0, Math.min(getHeight(), y)); }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() != MotionEvent.ACTION_UP) return true;
            float x = event.getX() / getWidth();
            float blend = x * x * (3 - 2 * x);
            float distance = dp(19);
            RoutModulation.Mapping best = null;
            for (RoutModulation.Mapping mapping : host.mappings(fromBank)) {
                float from = sources.center(mapping.source), to = targets.center(mapping.target);
                if (!visible(from, to)) continue;
                from = clampY(from);
                float gap = Math.abs(event.getY() - from - blend * (clampY(to) - from));
                if (gap < distance) {
                    best = mapping;
                    distance = gap;
                }
            }
            if (best != null) select(new Route(fromBank, best));
            performClick();
            return true;
        }

        @Override public boolean performClick() { return super.performClick(); }
    }

    private static final class Route {
        final int bank;
        final RoutModulation.Mapping mapping;
        Route(int bank, RoutModulation.Mapping mapping) {
            this.bank = bank;
            this.mapping = mapping;
        }
        int indexIn(List<RoutModulation.Mapping> mappings) {
            for (int i = 0; i < mappings.size(); i++) if (mappings.get(i) == mapping) return i;
            return -1;
        }
        String label() {
            return RoutPercussion.bankName(bank) + ":" + mapping.sourceLabel() + "  →  "
                    + RoutModulation.targetLabel(mapping.target);
        }
    }
}
