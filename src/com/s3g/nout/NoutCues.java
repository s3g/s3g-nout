package com.s3g.nout;

import android.content.SharedPreferences;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** Two independent cues, with a retained position for each head assignment. */
final class NoutCues extends LinearLayout {
    private static final String[] HEADS = {"H1", "H2", "H3", "H4", "H5", "H6"};
    static final int COUNT = 2;
    private final NoutActivity owner;
    private final SharedPreferences prefs;
    private final int[] heads = new int[COUNT];
    private final TextView[] positions = new TextView[COUNT];
    private final Button[] triggers = new Button[COUNT];
    private final NoutDropdown[] assignments = new NoutDropdown[COUNT];

    NoutCues(NoutActivity owner, SharedPreferences prefs) {
        super(owner);
        this.owner = owner;
        this.prefs = prefs;
        setOrientation(VERTICAL);
        for (int i = 0; i < heads.length; i++) {
            final int cue = i;
            String name = "Cue " + (cue + 1);
            heads[cue] = Math.max(0, Math.min(HEADS.length - 1, prefs.getInt("cueHead" + cue, cue)));
            String pair = cue == 0 ? "L1 / L2" : "R1 / R2";
            owner.addSectionHeading(this, name.toUpperCase(Locale.ROOT) + " · " + pair);
            LinearLayout controls = owner.row();
            NoutDropdown assignment = new NoutDropdown(owner, name + " head", HEADS, head -> assign(cue, head));
            assignments[cue] = assignment;
            owner.distribute(controls, assignment.button);
            Button mark = owner.button("Mark", () -> mark(cue));
            mark.setContentDescription("Mark " + name);
            owner.distribute(controls, mark);
            triggers[cue] = owner.button("Trigger", () -> trigger(cue, SystemClock.uptimeMillis()));
            triggers[cue].setContentDescription("Trigger " + name);
            owner.distribute(controls, triggers[cue]);
            addView(controls);
            positions[cue] = owner.label("", 12, NoutActivity.MUTED);
            addView(positions[cue], new LayoutParams(-1, owner.dp(27)));
            refresh(cue);
        }
    }

    private void assign(int cue, int head) {
        heads[cue] = head;
        prefs.edit().putInt("cueHead" + cue, head).apply();
        refresh(cue);
    }

    void mark(int cue) {
        if (!owner.controllerPositionReady()) return;
        NoutEngine.Head head = owner.audio.engine.heads[heads[cue]];
        float radius = head.radius;
        float phase = NoutDeck.headAngle(head, radius);
        String key = cueKey(cue);
        prefs.edit().putFloat(key + "Radius", radius).putFloat(key + "Phase", phase).apply();
        refresh(cue);
    }

    void trigger(int cue, long time) {
        String key = cueKey(cue);
        float radius = prefs.getFloat(key + "Radius", -1);
        float phase = prefs.getFloat(key + "Phase", -1);
        if (valid(radius, phase)) owner.controllerSeekHead(heads[cue], radius, phase, time);
    }

    private void refresh(int cue) {
        String key = cueKey(cue);
        float radius = prefs.getFloat(key + "Radius", -1);
        float phase = prefs.getFloat(key + "Phase", -1);
        boolean marked = valid(radius, phase);
        assignments[cue].set(heads[cue]);
        positions[cue].setText(marked ? Math.round(phase * 360) % 360 + "° · Ring "
                + NoutActivity.slotName(Math.round(radius)) : "Unset");
        triggers[cue].setEnabled(marked);
        owner.shade(triggers[cue], false, NoutActivity.ACTIVE);
    }

    private String cueKey(int cue) { return "cue" + cue + "Head" + heads[cue]; }

    private static boolean valid(float radius, float phase) {
        return radius >= 0 && radius <= HEADS.length - 1 && phase >= 0 && phase < 1;
    }
}
