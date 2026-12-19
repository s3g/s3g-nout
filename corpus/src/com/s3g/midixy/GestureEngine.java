package com.s3g.midixy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Six independently timed gestures on one continuous surface. */
final class GestureEngine {
    static final int LANES = 6, MIDI_BANKS = 8;
    static final int GROUPS = 4, NO_GROUP = -1;
    static final int NO_LANE = -1;
    static final int MIDI_BUFFER_BYTES = LANES * 36 + 33;
    static final int MAX_CAPTURE_MS = 20_000;
    static final int LOOP_GAP_MS = 70;
    private static final int MIN_CAPTURE_MS = 80;
    private static final int SAMPLE_INTERVAL_MS = 8;
    private static final int LIVE_TRAIL_SAMPLES = 100;
    private static final int PRESSURE_SMOOTHING_STEP_MS = 16;
    private static final float VELOCITY_FULL_SCALE = 2f;
    private static final float LIVE_OFFSET_LIMIT = .25f;
    private static final float LIVE_OFFSET_SETTLE = .0004f;
    private static final float LIVE_OFFSET_TIME_MS = 32f;

    enum Direction {
        FORWARD("Forward"), REVERSE("Reverse"), PING_PONG("Ping-pong");
        final String label;
        Direction(String label) { this.label = label; }
    }

    static final class Placement {
        static final Placement IDENTITY = new Placement(0, 0, 1, 0, 1);
        final float dx, dy, scale, angle, zGain, zLow, zHigh;
        private final float cos, sin;

        Placement(float dx, float dy, float scale, float angle, float zGain) {
            this(dx, dy, scale, angle, zGain, 0, 1);
        }

        Placement(float dx, float dy, float scale, float angle, float zGain,
                  float zLow, float zHigh) {
            this.dx = bounded(dx, -2, 2);
            this.dy = bounded(dy, -2, 2);
            this.scale = bounded(scale, .125f, 4);
            this.angle = Math.abs(angle) <= (float) Math.PI ? angle
                    : (float) Math.IEEEremainder(angle, 2 * Math.PI);
            this.zGain = bounded(zGain, 0, 4);
            this.zLow = bounded(zLow, 0, .999f);
            this.zHigh = bounded(zHigh, this.zLow + .001f, 1);
            cos = (float) Math.cos(this.angle) * this.scale;
            sin = (float) Math.sin(this.angle) * this.scale;
        }

        float x(float x, float y, float pivotX, float pivotY) {
            return pivotX + dx + cos * (x - pivotX) - sin * (y - pivotY);
        }

        float y(float x, float y, float pivotX, float pivotY) {
            return pivotY + dy + sin * (x - pivotX) + cos * (y - pivotY);
        }

        float localX(float x, float y) {
            return localX(x, y, .5f, .5f);
        }

        float localY(float x, float y) {
            return localY(x, y, .5f, .5f);
        }

        float localX(float x, float y, float pivotX, float pivotY) {
            return pivotX + (cos * (x - pivotX - dx) + sin * (y - pivotY - dy)) / (scale * scale);
        }

        float localY(float x, float y, float pivotX, float pivotY) {
            return pivotY + (cos * (y - pivotY - dy) - sin * (x - pivotX - dx)) / (scale * scale);
        }

        Sample apply(Sample s, float pivotX, float pivotY, float rate, boolean limit) {
            float x = x(s.x, s.y, pivotX, pivotY);
            float y = y(s.x, s.y, pivotX, pivotY);
            float vx = rate * (cos * s.vx - sin * s.vy);
            float vy = rate * (sin * s.vx + cos * s.vy);
            float z = clamp((s.z - zLow) / (zHigh - zLow));
            return sample(s.time, x, y, clamp(z * zGain), vx, vy, limit);
        }
    }

    static final class Take {
        final ArrayList<Sample> path;
        final int duration, recordedBpm;
        final List<RoutSynth.Key> keys;
        final float speed, pivotX, pivotY;
        final Direction direction;
        final boolean retrigger, playing;
        final Placement placement;
        final GestureAutomation.Take controls;
        final GestureAutomation.Take translation;
        final Placement groupPose;
        final int group;

        Take(ArrayList<Sample> path, int duration, float speed, Direction direction,
             boolean retrigger, Placement placement, boolean playing) {
            this(path, duration, speed, direction, retrigger, placement, playing, null);
        }

        Take(ArrayList<Sample> path, int duration, float speed, Direction direction,
             boolean retrigger, Placement placement, boolean playing, GestureAutomation.Take controls) {
            this(path, duration, speed, direction, retrigger, placement, playing, controls,
                    null, Placement.IDENTITY, NO_GROUP);
        }

        Take(ArrayList<Sample> path, int duration, float speed, Direction direction, boolean retrigger,
             Placement placement, boolean playing, GestureAutomation.Take controls,
             GestureAutomation.Take translation, Placement groupPose, int group) {
            this(path, duration, speed, direction, retrigger, placement, playing, controls,
                    translation, groupPose, group, RoutPercussion.DEFAULT_BPM);
        }

        Take(ArrayList<Sample> path, int duration, float speed, Direction direction, boolean retrigger,
             Placement placement, boolean playing, GestureAutomation.Take controls,
             GestureAutomation.Take translation, Placement groupPose, int group, int recordedBpm) {
            this(path, duration, speed, direction, retrigger, placement, playing, controls,
                    translation, groupPose, group, recordedBpm, null);
        }

        Take(ArrayList<Sample> path, int duration, float speed, Direction direction, boolean retrigger,
             Placement placement, boolean playing, GestureAutomation.Take controls,
             GestureAutomation.Take translation, Placement groupPose, int group, int recordedBpm,
             List<RoutSynth.Key> keys) {
            this.path = new ArrayList<>(path);
            this.keys = keys == null ? null : new ArrayList<>(keys);
            this.recordedBpm = recordedBpm;
            this.duration = duration;
            this.speed = speed;
            this.direction = direction;
            this.retrigger = retrigger;
            this.placement = placement;
            this.playing = playing;
            this.controls = controls;
            this.translation = translation;
            this.groupPose = groupPose;
            this.group = group;
            pivotX = pivot(path, true);
            pivotY = pivot(path, false);
        }
        boolean sameRecording(Take other) {
            return other != null && duration == other.duration && path.equals(other.path)
                    && java.util.Objects.equals(keys, other.keys);
        }

        static boolean sameEdit(Take a, Take b) {
            return a == b || a != null && a.sameRecording(b) && a.speed == b.speed
                    && a.direction == b.direction && a.retrigger == b.retrigger
                    && a.recordedBpm == b.recordedBpm && a.placement == b.placement
                    && a.group == b.group && a.groupPose == b.groupPose
                    && GestureAutomation.Take.sameEdit(a.controls, b.controls)
                    && GestureAutomation.Take.sameEdit(a.translation, b.translation);
        }
    }

    static final class Sample {
        final int time;
        final float x, y, z, vx, vy;

        Sample(int time, float x, float y, float z, float vx, float vy) {
            this.time = time;
            this.x = x;
            this.y = y;
            this.z = z;
            this.vx = vx;
            this.vy = vy;
        }

        Sample released() {
            return new Sample(time, x, y, 0f, 0f, 0f);
        }
    }

    static final class GroupBlend {
        final int from, to;
        final float amount;

        GroupBlend(int from, int to, float amount) {
            this.from = from;
            this.to = to;
            this.amount = amount;
        }
    }

    static final class Lane {
        final int index;
        final ArrayList<Sample> path = new ArrayList<>();
        final GestureAutomation controls = new GestureAutomation(true);
        final GestureAutomation translation = new GestureAutomation(false);
        final int[] sent = new int[7];
        Sample current = new Sample(0, .5f, .5f, 0f, 0f, 0f);
        int pointer = -1;
        int scrubPointer = -1;
        float scrubPosition, scrubRate;
        long scrubTime;
        boolean scrubBackward, scrubAudition;
        boolean capturing;
        boolean overriding;
        boolean playing;
        boolean transportHeld; // Enabled for this scene, temporarily stopped by transport.
        boolean gate;
        long touchStart;
        long playStart;
        long lastContact;
        int duration;
        int recordedBpm = RoutPercussion.DEFAULT_BPM;
        long synthPulse = Long.MIN_VALUE;
        int gridNote = RoutSynth.REST, gridVelocity;
        int entryNote = RoutSynth.REST, entryVelocity;
        int keyNote = RoutSynth.REST, keyVelocity, keyPress;
        Sample keyStrike;
        List<RoutSynth.Key> keys;
        ArrayList<RoutSynth.Key> recordedKeys;
        RoutSynth.Key playingKey;
        long keyCycle, pathCycle;
        int pathArticulation;
        NoutCorpus crossingCorpus;
        int crossingHome, crossingEdit, crossingContact;
        float crossingX, crossingY;

        int articulation() { return keyNote == RoutSynth.REST && playingKey == null ? 0 : keyPress; }
        void articulateKey() { keyPress = keyPress % 1023 + 1; }
        final RoutPercussion.Contact percussionContact = new RoutPercussion.Contact();
        int phase;
        int startPhase;
        float speed = 1f;
        Direction direction = Direction.FORWARD;
        boolean retrigger = true;
        Placement placement = Placement.IDENTITY;
        Placement groupPose = Placement.IDENTITY;
        int group = NO_GROUP;
        float pivotX = .5f, pivotY = .5f;
        Placement controlPose;
        long outputTime = -1;
        float outputX, outputY;
        float liveX, liveY, liveTargetX, liveTargetY, liveVx, liveVy;
        long liveOffsetTime = -1;

        void clearLiveOffset() {
            liveX = liveY = liveTargetX = liveTargetY = liveVx = liveVy = 0;
            liveOffsetTime = -1;
        }

        Lane(int index) {
            this.index = index;
            Arrays.fill(sent, -1);
        }
    }

    final Lane[] lanes = new Lane[LANES];
    final GestureGroupMotion[] groupMotions = new GestureGroupMotion[GROUPS];
    private final GroupBlend[] groupBlends = new GroupBlend[GROUPS];
    int activeGroup;
    RoutPercussion percussion;
    RoutSynth synth;
    private long keyCaptureStart = -1;
    private int keyCaptureBpm;
    final RoutPercussion.Clock percussionClock;
    private final int laneStatus, spatialStatus;
    private boolean analysisEnabled;
    private boolean muteAnalysis;
    private final int[] sentAnalysis = new int[6];
    private GestureMidiMap midiMap = GestureMidiMap.fromPreference(true, null);

    GestureEngine() { this(0); }

    GestureEngine(int bank) { this(bank, new RoutPercussion.Clock()); }

    GestureEngine(int bank, RoutPercussion.Clock clock) {
        percussionClock = clock;
        if (bank < 0 || bank >= MIDI_BANKS) throw new IllegalArgumentException("Invalid MIDI bank");
        laneStatus = 0xb0 + 2 * bank;
        spatialStatus = laneStatus + 1;
        for (int i = 0; i < lanes.length; i++) lanes[i] = new Lane(i);
        for (int i = 0; i < GROUPS; i++) {
            groupMotions[i] = new GestureGroupMotion();
            groupBlends[i] = new GroupBlend(NO_LANE, NO_LANE, 0);
        }
        Arrays.fill(sentAnalysis, -1);
    }

    Lane laneForPointer(int id) {
        for (Lane lane : lanes) {
            if (lane.pointer == id) return lane;
        }
        return null;
    }

    Lane begin(int id, boolean capture, long time, float x, float y, float z) {
        return begin(freeLane(), id, capture, time, x, y, z);
    }

    Lane begin(Lane lane, int id, boolean capture, long time, float x, float y, float z) {
        if (lane == null || lane.pointer >= 0 || lane.scrubPointer >= 0 || lane.duration > 0) {
            return null;
        }
        lane.path.clear();
        startContact(lane, id, capture, time, x, y, z);
        lane.recordedBpm = noteMode() ? percussionClock.bpm : RoutPercussion.DEFAULT_BPM;
        lane.path.add(lane.current);
        return lane;
    }

    boolean hasRecordedPaths() {
        for (Lane lane : lanes) if (lane.duration > 0) return true;
        return false;
    }

    static int adjacentBank(GestureEngine[] banks, int from, int direction, boolean skipEmpty) {
        int next = Math.floorMod(from + direction, banks.length);
        if (!skipEmpty) return next;
        while (next != from) {
            if (banks[next].noteMode() || banks[next].hasRecordedPaths()
                    || !banks[next].modulation.mappings.isEmpty()) return next;
            next = Math.floorMod(next + direction, banks.length);
        }
        return from;
    }

    Lane freeLane() {
        for (Lane lane : lanes) {
            if (lane.pointer < 0 && lane.duration == 0) return lane;
        }
        return null;
    }

    boolean canGeneratePath(Lane lane) {
        return lane != null && lane.pointer < 0 && lane.scrubPointer < 0 && lane.recordedKeys == null;
    }

    Lane generatePath(List<Sample> anchors, float wander, int seed, int duration, long time) {
        Lane lane = freeLane();
        if (!canGeneratePath(lane) || anchors.size() < 2 || duration < MIN_CAPTURE_MS
                || duration > MAX_CAPTURE_MS) return null;
        return putGeneratedPath(lane, GestureGenerator.path(anchors, clamp(wander), seed, duration),
                duration, time, false);
    }

    Lane putGeneratedPath(Lane lane, List<Sample> samples, int duration, long time, boolean replace) {
        if (!canGeneratePath(lane) || (!replace && lane.duration > 0) || samples.size() < 2
                || duration < MIN_CAPTURE_MS || duration > MAX_CAPTURE_MS) return null;
        if (lane.duration > 0) clear(lane);
        else lane.path.clear();
        lane.path.addAll(samples);
        lane.duration = duration;
        lane.recordedBpm = noteMode() ? percussionClock.bpm : RoutPercussion.DEFAULT_BPM;
        lane.pivotX = pivot(lane.path, true);
        lane.pivotY = pivot(lane.path, false);
        lane.retrigger = false;
        lane.playing = true;
        anchor(lane, time, 0);
        updatePlayback(lane, time);
        return lane;
    }

    int fillRandomPaths(int seed, float wander, long time) {
        int added = 0;
        for (int i = 0; i < lanes.length; i++) {
            Lane lane = lanes[i];
            if (!canGeneratePath(lane) || lane.duration > 0) continue;
            int pathSeed = seed + i * 1009;
            int duration = GestureGenerator.duration(pathSeed);
            List<Sample> samples = GestureGenerator.path(GestureGenerator.anchors(pathSeed, i),
                    clamp(wander), pathSeed, duration);
            if (putGeneratedPath(lane, samples, duration, time, false) != null) added++;
        }
        return added;
    }

    Lane beginSynthKey(int preferred, int id, boolean capture, long time, float x, float y, float z) {
        if (!synthMode() || !synth.keyboard || laneForPointer(id) != null) return null;
        int note = synth.noteAt(x, y);
        if (note == RoutSynth.REST) return null;
        Lane lane = keyboardLane(preferred, capture);
        if (lane == null) return null;
        if (capture && keyCaptureStart < 0) {
            keyCaptureStart = time;
            keyCaptureBpm = percussionClock.bpm;
        }
        lane.overriding = lane.duration > 0;
        if (!lane.overriding && !capture) lane.path.clear();
        startContact(lane, id, capture, time, x, y, z);
        lane.playingKey = null;
        lane.keyNote = note;
        lane.keyStrike = lane.current;
        lane.keyVelocity = synth.velocity(lane.current);
        lane.articulateKey();
        synth.nextKeyPath = (lane.index + 1) % lanes.length;
        return lane;
    }

    private Lane keyboardLane(int preferred, boolean capture) {
        Lane playing = null;
        int first = synth.nextKeyPath < 0 ? Math.max(0, preferred) : synth.nextKeyPath;
        for (int i = 0; i < lanes.length; i++) {
            Lane lane = lanes[(first + i) % lanes.length];
            if (lane.pointer >= 0 || lane.scrubPointer >= 0 || !capture && !synth.audible(lane.index)) continue;
            if (capture) {
                if (lane.duration == 0
                        && (lane.recordedKeys == null || lane.recordedKeys.size() < RoutSynth.MAX_KEY_NOTES)) return lane;
            } else if (!lane.playing) {
                return lane;
            } else if (playing == null) {
                playing = lane;
            }
        }
        return playing;
    }

    boolean capturingSynthKeys() { return keyCaptureStart >= 0; }

    boolean keyCaptureLimitReached(long time) {
        return capturingSynthKeys() && time - keyCaptureStart >= MAX_CAPTURE_MS;
    }

    /** Commit each used path on the same clock, including any silence after the final release. */
    int finishSynthKeys(long time, boolean play) {
        if (!capturingSynthKeys()) return 0;
        long end = Math.min(time, keyCaptureStart + MAX_CAPTURE_MS);
        int duration = (int) Math.max(MIN_CAPTURE_MS, end - keyCaptureStart);
        int committed = 0;
        for (Lane lane : lanes) {
            if (lane.capturing && lane.keyNote != RoutSynth.REST) end(lane, end, true);
            List<RoutSynth.Key> keys = lane.recordedKeys;
            if (keys != null && !keys.isEmpty()) duration = Math.max(duration, keys.get(keys.size() - 1).end);
        }
        for (Lane lane : lanes) {
            List<RoutSynth.Key> keys = lane.recordedKeys;
            lane.recordedKeys = null;
            if (keys == null || keys.isEmpty()) continue;
            lane.keys = keys;
            lane.path.clear();
            Sample first = keys.get(0).strike;
            if (first.time > 0) lane.path.add(new Sample(0, first.x, first.y, first.z, 0, 0));
            for (RoutSynth.Key key : keys) lane.path.add(key.strike);
            lane.duration = duration;
            lane.recordedBpm = keyCaptureBpm;
            lane.pivotX = pivot(lane.path, true);
            lane.pivotY = pivot(lane.path, false);
            lane.transportHeld = false;
            lane.playing = play;
            anchor(lane, time, 0);
            updatePlayback(lane, time);
            committed |= 1 << lane.index;
        }
        keyCaptureStart = -1;
        return committed;
    }

    private void endSynthKey(Lane lane, long time, boolean keepCapture) {
        if (lane.capturing && keepCapture) {
            int start = (int) Math.min(MAX_CAPTURE_MS, lane.touchStart - keyCaptureStart);
            int end = (int) Math.min(MAX_CAPTURE_MS, Math.max(start + 1L, time - keyCaptureStart));
            if (lane.recordedKeys == null) lane.recordedKeys = new ArrayList<>();
            List<RoutSynth.Key> keys = lane.recordedKeys;
            if (!keys.isEmpty()) start = Math.max(start, keys.get(keys.size() - 1).end);
            if (start < end) {
                Sample point = lane.keyStrike;
                keys.add(new RoutSynth.Key(new Sample(start, point.x, point.y, point.z, 0, 0),
                        end, lane.keyNote, lane.keyVelocity));
            }
        }
        lane.keyNote = RoutSynth.REST;
        lane.keyStrike = null;
        lane.capturing = false;
        lane.pointer = -1;
        lane.lastContact = time;
        lane.overriding = false;
        if (lane.playing) updatePlayback(lane, time);
        else release(lane);
    }

    Lane beginTakeover(Lane lane, int id, long time, float x, float y, float z) {
        if (lane.pointer >= 0 || lane.scrubPointer >= 0 || !lane.playing || lane.duration == 0) return null;
        lane.overriding = true;
        lane.percussionContact.cancel();
        startContact(lane, id, false, time, x, y, z);
        return lane;
    }

    private static void startContact(Lane lane, int id, boolean capture, long time,
                                     float x, float y, float z) {
        lane.pointer = id;
        lane.pathArticulation++;
        lane.capturing = capture;
        lane.touchStart = time;
        lane.lastContact = time;
        lane.gate = true;
        lane.current = new Sample(0, x, y, z, 0f, 0f);
    }

    void move(Lane lane, long time, float x, float y, float z) {
        Sample previous = lane.current;
        int elapsed = (int) Math.min(Integer.MAX_VALUE, time - lane.touchStart);
        if (elapsed <= previous.time) return;
        if (lane.keyNote != RoutSynth.REST) {
            lane.current = new Sample(elapsed, previous.x, previous.y, z, 0, 0);
            lane.lastContact = time;
            return;
        }
        float dt = (elapsed - previous.time) * .001f;
        if (synthMode()) dt = Math.min(dt, .024f);
        float blend = dt / (dt + .035f);
        float vx = lerp(previous.vx, (x - previous.x) / dt, blend);
        float vy = lerp(previous.vy, (y - previous.y) / dt, blend);
        lane.current = new Sample(elapsed, x, y, z, vx, vy);
        lane.lastContact = time;
        if (lane.overriding) return;
        if (lane.capturing && elapsed > MAX_CAPTURE_MS) return;
        Sample last = lane.path.get(lane.path.size() - 1);
        if (elapsed - last.time >= SAMPLE_INTERVAL_MS) {
            // A stationary finger emits few motion events. Keep a hold before its next move.
            int moveStart = elapsed - 24;
            if (synthMode() && lane.capturing && moveStart - last.time >= SAMPLE_INTERVAL_MS
                    && (x != last.x || y != last.y)) {
                lane.path.add(new Sample(moveStart, last.x, last.y, last.z, 0, 0));
            }
            lane.path.add(lane.current);
            if (!lane.capturing && lane.path.size() > LIVE_TRAIL_SAMPLES) {
                lane.path.remove(0);
            }
        }
    }

    void end(Lane lane, long time, boolean keepCapture) {
        if (lane.keyNote != RoutSynth.REST) {
            endSynthKey(lane, time, keepCapture);
            return;
        }
        if (lane.overriding) {
            lane.overriding = false;
            lane.pointer = -1;
            if (lane.playing) {
                if (percussionMode()) {
                    updateCursor(lane, time);
                    anchor(lane, time, lane.phase);
                }
                updatePlayback(lane, time);
            } else release(lane);
            return;
        }
        int duration = (int) Math.min(MAX_CAPTURE_MS, time - lane.touchStart);
        if (lane.capturing && keepCapture && duration >= MIN_CAPTURE_MS) {
            Sample last = lane.path.get(lane.path.size() - 1);
            if (lane.current.time > last.time && lane.current.time <= duration) {
                lane.path.add(lane.current);
            }
            lane.duration = duration;
            lane.pivotX = pivot(lane.path, true);
            lane.pivotY = pivot(lane.path, false);
            lane.pathArticulation++;
            anchor(lane, time, noteMode() ? 0 : duration);
            lane.playing = true;
        } else if (lane.capturing) {
            lane.path.clear();
        }
        lane.lastContact = time;
        lane.pointer = -1;
        lane.capturing = false;
        release(lane);
    }

    void toggle(Lane lane, long time) {
        if (lane.duration == 0) return;
        lane.transportHeld = false;
        if (lane.scrubPointer >= 0) {
            lane.playing = !lane.playing;
            return;
        }
        if (lane.playing) {
            if (!lane.overriding) advance(lane, time);
            else updateCursor(lane, time);
            lane.playing = false;
            lane.percussionContact.cancel();
            if (!lane.overriding) release(lane);
        } else {
            lane.pathArticulation++;
            anchor(lane, time, lane.phase);
            lane.playing = true;
            if (!lane.overriding) advance(lane, time);
        }
    }

    void clear(Lane lane) {
        if (lane.pointer >= 0 && !lane.overriding) return;
        boolean keepFinger = lane.overriding;
        lane.scrubPointer = -1;
        lane.transportHeld = false;
        lane.playing = false;
        lane.percussionContact.cancel();
        lane.duration = 0;
        lane.phase = 0;
        lane.keys = null;
        lane.playingKey = null;
        lane.path.clear();
        lane.speed = 1f;
        lane.direction = Direction.FORWARD;
        lane.retrigger = true;
        lane.placement = Placement.IDENTITY;
        lane.groupPose = Placement.IDENTITY;
        int oldGroup = lane.group;
        lane.group = NO_GROUP;
        if (oldGroup != NO_GROUP) refreshGroupBlend(oldGroup);
        lane.controls.clear();
        lane.translation.clear();
        updateControlTransform(lane);
        lane.outputTime = -1;
        lane.clearLiveOffset();
        lane.overriding = false;
        if (keepFinger) lane.path.add(lane.current);
        else release(lane);
    }

    void clearRecordedLoops() {
        for (Lane lane : lanes) {
            if (lane.duration > 0) clear(lane);
        }
        for (GestureGroupMotion motion : groupMotions) motion.load(null, 0);
    }

    private void holdPath(Lane lane, long time) {
        if (!lane.playing) return;
        toggle(lane, time);
        lane.transportHeld = true;
    }

    static boolean anyPathPlaying(GestureEngine[] banks) {
        for (GestureEngine bank : banks) {
            for (Lane lane : bank.lanes) if (lane.playing) return true;
        }
        return false;
    }

    static boolean anyPathHeld(GestureEngine[] banks) {
        for (GestureEngine bank : banks) {
            for (Lane lane : bank.lanes) if (lane.transportHeld) return true;
        }
        return false;
    }

    // An explicit Play from an idle instrument can start all paths. Resuming a
    // paused transport only starts the paths enabled in its current scene.
    static boolean togglePathTransport(GestureEngine[] banks, boolean wasPaused, long time) {
        boolean pause = anyPathPlaying(banks);
        boolean startAll = !pause && !wasPaused && !anyPathHeld(banks);
        for (GestureEngine bank : banks) {
            if (!pause) bank.resumeHeldMotion(time);
            for (Lane lane : bank.lanes) {
                if (pause) bank.holdPath(lane, time);
                else if (startAll || lane.transportHeld) bank.toggle(lane, time);
            }
        }
        return pause;
    }

    private void resumeHeldMotion(long time) {
        for (GestureGroupMotion motion : groupMotions) motion.resumeTransport(time);
        updateGroupPlayback(time);
        for (Lane lane : lanes) {
            lane.controls.resumeTransport(time);
            lane.translation.resumeTransport(time);
            updateLaneTransform(lane, time);
        }
    }

    static final class PausedLoops {
        private int paths, shape, xy, groups;
    }

    PausedLoops pauseForChain(long time) {
        PausedLoops paused = new PausedLoops();
        for (Lane lane : lanes) {
            int bit = 1 << lane.index;
            if (lane.playing) paused.paths |= bit;
            if (lane.controls.playing) paused.shape |= bit;
            if (lane.translation.playing) paused.xy |= bit;
        }
        for (int group = 0; group < groupMotions.length; group++) {
            if (groupMotions[group].playing()) paused.groups |= 1 << group;
        }
        pause(time);
        if (synth != null) synth.pauseClip(time);
        return paused;
    }

    void resumeForChain(PausedLoops paused, long time) {
        for (int group = 0; group < groupMotions.length; group++) {
            GestureGroupMotion motion = groupMotions[group];
            if ((paused.groups & 1 << group) != 0 && !motion.playing()) motion.toggle(time);
        }
        updateGroupPlayback(time);
        for (Lane lane : lanes) {
            int bit = 1 << lane.index;
            if ((paused.shape & bit) != 0 && !lane.controls.playing) lane.controls.toggle(time);
            if ((paused.xy & bit) != 0 && !lane.translation.playing) lane.translation.toggle(time);
            updateLaneTransform(lane, time);
            if ((paused.paths & bit) != 0 && lane.transportHeld) toggle(lane, time);
        }
        if (synth != null) synth.resumeClip(time);
    }

    void pause(long time) {
        keyCaptureStart = -1;
        for (Lane lane : lanes) lane.recordedKeys = null;
        if (percussionMode()) percussion.kitGeneration.cancel();
        for (GestureGroupMotion motion : groupMotions) motion.pause(time);
        for (Lane lane : lanes) {
            lane.controls.finish(time, false);
            lane.controls.holdTransport(time);
            lane.translation.finish(time, false);
            lane.translation.holdTransport(time);
            updateControlTransform(lane);
            endScrub(lane, time);
            if (lane.pointer >= 0) end(lane, time, false);
            holdPath(lane, time);
            lane.clearLiveOffset();
        }
    }

    boolean tick(long time) {
        boolean animate = false;
        for (GestureGroupMotion motion : groupMotions) animate |= motion.tick(time);
        for (Lane lane : lanes) {
            boolean playingControls = lane.controls.tick(time);
            boolean playingTranslation = lane.translation.tick(time);
            if (playingControls || playingTranslation) {
                updateControlTransform(lane);
                animate = true;
            }
        }
        for (Lane lane : lanes) {
            animate |= updateLiveOffset(lane, time);
            updatePlayback(lane, time);
            animate |= lane.playing || lane.pointer >= 0 || lane.scrubPointer >= 0
                    || (!lane.path.isEmpty() && lane.duration == 0
                        && time - lane.lastContact < 900);
        }
        return animate;
    }

    void setLiveOffset(Lane lane, float stickX, float stickY, long time) {
        float x = bounded(stickX, -1, 1) * LIVE_OFFSET_LIMIT;
        float y = bounded(stickY, -1, 1) * LIVE_OFFSET_LIMIT;
        if (lane.liveTargetX == x && lane.liveTargetY == y) return;
        lane.liveTargetX = x;
        lane.liveTargetY = y;
        if (lane.liveOffsetTime < 0) lane.liveOffsetTime = time;
    }

    private static boolean updateLiveOffset(Lane lane, long time) {
        if (lane.liveOffsetTime < 0) return false;
        long elapsed = Math.min(50, time - lane.liveOffsetTime);
        if (elapsed <= 0) return true;
        lane.liveOffsetTime = time;
        float amount = (float) -Math.expm1(-elapsed / LIVE_OFFSET_TIME_MS);
        float x = settleLiveOffset(lane.liveX, lane.liveTargetX, amount);
        float y = settleLiveOffset(lane.liveY, lane.liveTargetY, amount);
        lane.liveVx = (x - lane.liveX) * (1000f / elapsed);
        lane.liveVy = (y - lane.liveY) * (1000f / elapsed);
        lane.liveX = x;
        lane.liveY = y;
        if (x == lane.liveTargetX && y == lane.liveTargetY && lane.liveVx == 0 && lane.liveVy == 0) {
            lane.liveOffsetTime = -1;
            return false;
        }
        return true;
    }

    private static float settleLiveOffset(float from, float target, float amount) {
        float next = lerp(from, target, amount);
        return Math.abs(next - target) < LIVE_OFFSET_SETTLE ? target : next;
    }

    private static Sample withLiveOffset(Lane lane, Sample sample) {
        if (lane.liveX == 0 && lane.liveY == 0 && lane.liveVx == 0 && lane.liveVy == 0) return sample;
        return sample(sample.time, sample.x + lane.liveX, sample.y + lane.liveY, sample.z,
                sample.vx + lane.liveVx, sample.vy + lane.liveVy, true);
    }

    void updatePlayback(Lane lane, long time) {
        if (lane.scrubPointer >= 0) renderScrub(lane, time);
        else if (lane.playing && !lane.overriding) advance(lane, time);
        if (synthMode()) advanceSynthGrid(lane, time);
    }

    boolean beginScrub(Lane lane, int pointer, long time) {
        if (lane.duration == 0 || lane.pointer >= 0 || lane.scrubPointer >= 0) {
            return false;
        }
        if (lane.playing) updateCursor(lane, time);
        lane.scrubPosition = pathTime(lane, lane.phase);
        lane.scrubBackward = backward(lane, lane.phase);
        lane.scrubPointer = pointer;
        lane.percussionContact.cancel();
        lane.scrubAudition = lane.playing;
        lane.scrubTime = time;
        lane.scrubRate = 0;
        lane.outputTime = -1;
        renderScrub(lane, time);
        return true;
    }

    void scrubTo(Lane lane, float phase, long time, boolean moving) {
        if (lane.scrubPointer < 0) return;
        float position = (phase - (float) Math.floor(phase)) * lane.duration;
        float delta = position - lane.scrubPosition;
        if (Math.abs(delta) > lane.duration * .5f) delta -= Math.copySign(lane.duration, delta);
        lane.scrubRate = moving && time > lane.scrubTime ? delta / (time - lane.scrubTime) : 0;
        lane.scrubPosition = position;
        lane.scrubTime = time;
        lane.scrubAudition |= moving;
        renderScrub(lane, time);
    }

    void endScrub(Lane lane, long time) {
        if (lane.scrubPointer < 0) return;
        lane.scrubPointer = -1;
        int phase = Math.round(lane.scrubPosition);
        if (lane.direction == Direction.REVERSE) phase = lane.duration - phase;
        else if (lane.direction == Direction.PING_PONG && lane.scrubBackward) {
            phase = 2 * lane.duration - phase;
        }
        anchor(lane, time, Math.min(motionLength(lane) - 1, phase));
        if (lane.playing) advance(lane, time);
        else release(lane);
    }

    private void renderScrub(Lane lane, long time) {
        if (!lane.scrubAudition) {
            release(lane);
            return;
        }
        if (synthMode() && lane.keys != null) {
            renderKeyLoop(lane, (int) lane.scrubPosition, 0);
            return;
        }
        float rate = time - lane.scrubTime < 45 ? lane.scrubRate : 0;
        lane.current = withLiveOffset(lane, loopSample(lane, lane.scrubPosition, rate));
        lane.gate = true;
    }

    void rewind(Lane lane, long time) {
        if (lane.duration == 0 || lane.pointer >= 0 || lane.scrubPointer >= 0) return;
        lane.pathArticulation++;
        anchor(lane, time, 0);
        lane.outputTime = -1;
        if (lane.playing) advance(lane, time);
    }

    void restartPhrase(long time) {
        for (GestureGroupMotion motion : groupMotions) motion.rewindPlaying(time);
        for (Lane lane : lanes) {
            lane.controls.rewindPlaying(time);
            lane.translation.rewindPlaying(time);
            updateControlTransform(lane);
            if (lane.playing && lane.pointer < 0 && lane.scrubPointer < 0) {
                if (synthMode()) release(lane);
                rewind(lane, time);
            }
        }
        if (synth != null) synth.restartClip(time);
    }

    void setTransport(Lane lane, float speed, Direction direction, boolean retrigger, long time) {
        if (lane.duration == 0) return;
        if (lane.playing && lane.scrubPointer < 0) updateCursor(lane, time);
        int position = pathTime(lane, lane.phase);
        boolean back = backward(lane, lane.phase);
        lane.speed = bounded(speed, .25f, 4f);
        lane.direction = direction;
        lane.retrigger = retrigger;
        int next = position;
        if (direction == Direction.REVERSE) next = lane.duration - position;
        else if (direction == Direction.PING_PONG && back) next = 2 * lane.duration - position;
        anchor(lane, time, Math.min(motionLength(lane) - 1, next));
        updatePlayback(lane, time);
    }

    private static void anchor(Lane lane, long time, int phase) {
        lane.percussionContact.cancel();
        lane.phase = phase;
        lane.startPhase = phase;
        lane.pathCycle = 0;
        lane.playStart = time;
    }

    private static int motionLength(Lane lane) {
        return motionLength(lane.duration, lane.direction);
    }

    private static int motionLength(int duration, Direction direction) {
        return duration * (direction == Direction.PING_PONG ? 2 : 1);
    }

    private static int cycleLength(int duration, Direction direction, boolean retrigger, float speed, boolean notes) {
        int seam = !notes && (retrigger || direction != Direction.PING_PONG) ? Math.round(LOOP_GAP_MS * speed) : 0;
        return motionLength(duration, direction) + seam;
    }

    static double takeCycleBeats(Take take, boolean notes, int grid, int bpm) {
        int length = cycleLength(take.duration, take.direction, take.retrigger, take.speed, notes);
        float speed = notes ? RoutPercussion.loopSpeed(take.speed, take.recordedBpm, take.duration, grid, bpm) : take.speed;
        return (length / (double) speed) * bpm / 60000d;
    }

    private int cycleLength(Lane lane) {
        if (noteMode()) return motionLength(lane);
        int seam = lane.retrigger || lane.direction != Direction.PING_PONG
                ? Math.round(LOOP_GAP_MS * lane.speed) : 0;
        return motionLength(lane) + seam;
    }

    private long elapsedPosition(Lane lane, long time) {
        return lane.startPhase + (long) (Math.max(0L, time - lane.playStart) * (double) playbackSpeed(lane));
    }

    private void updateCursor(Lane lane, long time) {
        lane.phase = (int) (elapsedPosition(lane, time) % cycleLength(lane));
    }

    boolean percussionMode() { return percussion != null && percussion.enabled; }
    boolean synthMode() { return synth != null && synth.enabled; }
    boolean noteMode() { return percussionMode() || synthMode(); }

    void setSynth(boolean enabled, long now) {
        if (synth == null) {
            synth = new RoutSynth();
            synth.setBankMuted(bankMuted);
        }
        if (synth.enabled == enabled) return;
        capturePlaybackPhases(now);
        synth.enabled = enabled;
        for (Lane lane : lanes) {
            resetSynthGrid(lane);
            rebaseLane(lane, now);
        }
    }

    int synthNote(Lane lane) {
        if (!synthMode() || !lane.gate) {
            synth.drift.release(lane.index);
            return RoutSynth.REST;
        }
        if (lane.keyNote != RoutSynth.REST) return lane.keyNote;
        if (lane.playingKey != null) return lane.playingKey.note;
        return gridPlaysSynth(lane) ? lane.gridNote : synth.drift.noteAt(lane.index, lane.current.x, lane.current.y, synth);
    }

    int drawCrossing(Lane lane, int cell) {
        return drawCrossing(lane, cell, false);
    }

    boolean drawsMaterial(Lane lane) {
        return lane.gate && lane.keyNote == RoutSynth.REST && lane.playingKey == null
                && (lane.pointer >= 0 || lane.keys == null) && !gridPlaysSynth(lane);
    }

    int drawCrossing(Lane lane, int cell, boolean measureEdge) {
        if ((!synth.blendCrossings && !measureEdge) || !drawsMaterial(lane) || synth.corpus == null || !synth.corpus.populated(cell)) {
            lane.crossingCorpus = null;
            return 0;
        }
        // Drift pins a stationary contact. Its mix should stay pinned with it until the drawing moves again.
        float x = lane.current.x, y = lane.current.y;
        if (lane.crossingCorpus != synth.corpus || lane.crossingHome != cell || lane.crossingX != x
                || lane.crossingY != y || lane.crossingEdit != synth.geometryRevision) {
            synth.geometry.updateSites(synth);
            lane.crossingCorpus = synth.corpus;
            lane.crossingX = x;
            lane.crossingY = y;
            lane.crossingHome = cell;
            lane.crossingEdit = synth.geometryRevision;
            lane.crossingContact = synth.geometry.crossing(cell, x, y);
        }
        return lane.crossingContact;
    }

    int synthVelocity(Lane lane) {
        if (lane.keyNote != RoutSynth.REST) return lane.keyVelocity;
        if (lane.playingKey != null) return lane.playingKey.velocity;
        return gridPlaysSynth(lane) ? lane.gridVelocity : synth.velocity(lane.current);
    }

    private boolean gridPlaysSynth(Lane lane) {
        return synthMode() && lane.keys == null && synth.grids[lane.index] != 0 && lane.playing
                && lane.pointer < 0 && lane.scrubPointer < 0;
    }

    private static void resetSynthGrid(Lane lane) {
        lane.synthPulse = Long.MIN_VALUE;
        lane.gridNote = lane.entryNote = RoutSynth.REST;
        lane.gridVelocity = lane.entryVelocity = 0;
    }

    private void advanceSynthGrid(Lane lane, long time) {
        if (!gridPlaysSynth(lane)) {
            resetSynthGrid(lane);
            return;
        }
        int pitch = synth.drift.noteAt(lane.index, lane.current.x, lane.current.y, synth);
        if (pitch != lane.entryNote) {
            lane.entryNote = pitch;
            lane.entryVelocity = pitch < 0 ? 0 : synth.velocity(lane.current);
        }
        int divisions = RoutPercussion.divisions(synth.grids[lane.index]);
        long pulse = synthPulseAt(percussionClock.beat(time) * divisions);
        if (pulse == lane.synthPulse) return;
        double boundary = percussionClock.time(pulse / (double) divisions);
        if (boundary < lane.playStart - 1e-6) return;
        lane.synthPulse = pulse;
        float rate = playbackSpeed(lane);
        // Read the recorded path at the beat, even when the UI frame arrives after it.
        Sample point = synthPhaseSample(lane, synthPhaseAt(lane, Math.max(lane.playStart, boundary), rate), rate);
        lane.gridNote = point.x == lane.current.x && point.y == lane.current.y ? pitch : synth.noteAt(point.x, point.y);
        lane.gridVelocity = lane.gridNote == lane.entryNote ? lane.entryVelocity : synth.velocity(point);
    }

    private static long synthPulseAt(double pulse) { return (long) Math.floor(pulse + 1e-9); }

    private static double synthPhaseAt(Lane lane, double time, float rate) {
        int length = motionLength(lane);
        double phase = (lane.startPhase + (time - lane.playStart) * rate) % length;
        return phase < 0 ? phase + length : phase;
    }

    private Sample synthPhaseSample(Lane lane, double phase, float rate) {
        double position = lane.direction == Direction.REVERSE ? lane.duration - phase
                : phase > lane.duration ? 2 * lane.duration - phase : phase;
        return withLiveOffset(lane, loopSample(lane, (float) position,
                backward(lane, (int) phase) ? -rate : rate));
    }

    /** Read-only traversal of a DRAW loop, with the same clock and sample lookup as the sequencer. */
    final class SynthCycle {
        final int length, divisions;
        final double firstPulse, pulsesPerPhase;
        private final Lane lane;
        private final float rate;
        private long lastPulse = Long.MIN_VALUE;
        private int pitch = RoutSynth.REST, velocity;

        SynthCycle(Lane lane, long now) {
            this.lane = lane;
            length = motionLength(lane);
            rate = playbackSpeed(lane);
            divisions = RoutPercussion.divisions(synth.grids[lane.index]);
            long cycle = lane.playing ? elapsedPosition(lane, now) / length : 0;
            double start = lane.playStart + (cycle * length - (double) lane.startPhase) / rate;
            firstPulse = percussionClock.beat(start) * divisions;
            pulsesPerPhase = divisions * percussionClock.bpm / (60000d * rate);
        }

        Sample point(double phase) {
            Sample point = synthPhaseSample(lane, phase, rate);
            if (divisions == 0) {
                int next = synth.noteAt(point.x, point.y);
                if (next != pitch) velocity = synth.velocity(point);
                pitch = next;
            } else {
                long pulse = synthPulseAt(firstPulse + phase * pulsesPerPhase);
                if (lastPulse != pulse) {
                    double boundary = percussionClock.time(pulse / (double) divisions);
                    Sample strike = synthPhaseSample(lane, synthPhaseAt(lane, boundary, rate), rate);
                    pitch = synth.noteAt(strike.x, strike.y);
                    velocity = synth.velocity(strike);
                    lastPulse = pulse;
                }
            }
            return point;
        }

        int note() { return pitch; }
        int velocity() { return velocity; }

        double nextBoundary(double phase, int stride) {
            if (divisions == 0) return Double.POSITIVE_INFINITY;
            long pulse = synthPulseAt(firstPulse + phase * pulsesPerPhase);
            long next = (Math.floorDiv(pulse, stride) + 1) * stride;
            return (next - firstPulse) / pulsesPerPhase;
        }
    }

    int laneGrid(Lane lane) {
        if (synthMode()) return synth.grids[lane.index];
        return percussionMode() ? percussion.grids[lane.index] : 0;
    }

    private float playbackSpeed(Lane lane) {
        return !noteMode() ? lane.speed : RoutPercussion.loopSpeed(lane.speed, lane.recordedBpm,
                lane.duration, synthMode() && lane.keys != null ? 0 : laneGrid(lane), percussionClock);
    }

    void setPercussion(boolean enabled, long now) {
        if (percussion == null) {
            percussion = new RoutPercussion();
            percussion.setBankMuted(bankMuted);
        }
        if (percussion.enabled == enabled) return;
        capturePlaybackPhases(now);
        percussion.enabled = enabled;
        rebaseNoteClock(now);
    }

    void capturePlaybackPhases(long now) {
        for (Lane lane : lanes) {
            if (lane.playing && lane.scrubPointer < 0 && (!lane.overriding || lane.keyNote != RoutSynth.REST)) {
                updateCursor(lane, now);
            }
        }
    }

    void rebaseNoteClock(long now) {
        if (percussion != null) percussion.kitGeneration.cancel();
        for (Lane lane : lanes) rebaseLane(lane, now);
    }

    void setLaneGrid(Lane lane, int grid, long now) {
        if (!noteMode() || laneGrid(lane) == grid) return;
        if (lane.playing && !lane.overriding && lane.scrubPointer < 0) updateCursor(lane, now);
        if (synthMode()) {
            synth.grids[lane.index] = grid;
            resetSynthGrid(lane);
        } else {
            percussion.grids[lane.index] = grid;
        }
        rebaseLane(lane, now);
    }

    private void rebaseLane(Lane lane, long now) {
        if (lane.duration == 0) return;
        anchor(lane, now, Math.min(lane.phase, motionLength(lane) - 1));
        updatePlayback(lane, now);
    }

    void playPercussion(long now, RoutPercussion.HitSink output) {
        if (!percussionMode()) return;
        for (Lane lane : lanes) {
            if (lane.playing && !lane.overriding && lane.scrubPointer < 0) {
                playPercussion(lane, now, output);
            }
        }
    }

    private void playPercussion(Lane lane, long now, RoutPercussion.HitSink output) {
        RoutPercussion.Contact contact = lane.percussionContact;
        double start = Math.max(lane.playStart, now - 64);
        double speed = playbackSpeed(lane);
        int length = motionLength(lane);
        if (!contact.tracking() || contact.time() < start) {
            contact.lift();
            double position = (lane.startPhase + (start - lane.playStart) * speed) % length;
            percussionPoint(lane, contact, start, position, position == 0, output);
        }
        double time = contact.time();
        double absolute = lane.startPhase + (time - lane.playStart) * speed;
        double cycleStart = Math.floor(absolute / length + 1e-10) * length;
        // Include the original path's sample resolution even when the lane is sped up.
        double step = Math.min(4, 8 / speed);
        while (time < now - 1e-8) {
            double next = Math.min(now, time + step);
            double nextAbsolute = lane.startPhase + (next - lane.playStart) * speed;
            double boundary = cycleStart + length;
            if (nextAbsolute >= boundary - 1e-8) {
                time = lane.playStart + (boundary - lane.startPhase) / speed;
                percussionPoint(lane, contact, time, length, true, output);
                contact.lift();
                percussionPoint(lane, contact, time, 0, true, output);
                cycleStart = boundary;
            } else {
                time = next;
                percussionPoint(lane, contact, time, nextAbsolute - cycleStart, true, output);
            }
        }
    }

    private void percussionPoint(Lane lane, RoutPercussion.Contact contact, double at,
                                 double phase, boolean audition, RoutPercussion.HitSink output) {
        double position = lane.direction == Direction.REVERSE ? lane.duration - phase
                : phase > lane.duration ? 2 * lane.duration - phase : phase;
        Sample point = withLiveOffset(lane, loopSample(lane, (float) position, 1));
        float vx = point.vx * percussion.aspect;
        float speed = (float) Math.sqrt(vx * vx + point.vy * point.vy);
        contact.follow(percussion, at, point.x, point.y, point.z, speed, percussionClock,
                percussion.grids[lane.index], audition, output);
    }

    private static boolean backward(Lane lane, int phase) {
        return lane.direction == Direction.REVERSE
                || (lane.direction == Direction.PING_PONG && phase >= lane.duration);
    }

    private static int pathTime(Lane lane, int phase) {
        int time = Math.min(phase, motionLength(lane));
        if (lane.direction == Direction.REVERSE) return lane.duration - time;
        if (time > lane.duration) return 2 * lane.duration - time;
        return time;
    }

    float playhead(Lane lane) {
        if (lane.scrubPointer >= 0) return lane.scrubPosition / lane.duration;
        return lane.duration == 0 ? 0 : (float) pathTime(lane, lane.phase) / lane.duration;
    }

    Sample visibleCursor(Lane lane) {
        if (lane.gate) return lane.current;
        if (lane.duration == 0) return null;
        return withLiveOffset(lane, loopSample(lane, pathTime(lane, lane.phase), 0));
    }

    GroupBlend activeGroupBlend() {
        return groupBlends[activeGroup];
    }

    void assignGroup(Lane lane, int group, long time) {
        int oldGroup = lane.group;
        if (oldGroup == group || lane.duration == 0) return;
        lane.group = group;
        if (oldGroup != NO_GROUP) refreshGroupBlend(oldGroup);
        if (group != NO_GROUP) refreshGroupBlend(group);
        for (Lane member : lanes) {
            if (member == lane || member.group == oldGroup || member.group == group) {
                updatePlayback(member, time);
            }
        }
    }

    private boolean canBlendLane(int group, int index) {
        return index >= 0 && index < lanes.length && lanes[index].group == group
                && lanes[index].duration > 0;
    }

    private int nextBlendLane(int group, int index) {
        for (int step = 1; step <= lanes.length; step++) {
            int next = (index + step) % lanes.length;
            if (canBlendLane(group, next)) return next;
        }
        return NO_LANE;
    }

    private void refreshGroupBlend(int group) {
        GroupBlend current = groupBlends[group];
        if (canBlendLane(group, current.from) && canBlendLane(group, current.to)) return;
        int from = nextBlendLane(group, NO_LANE);
        int to = nextBlendLane(group, from);
        groupBlends[group] = new GroupBlend(from, from == to ? NO_LANE : to, 0);
    }

    void setBlendLane(boolean changeFrom, int lane, long time) {
        GroupBlend current = activeGroupBlend();
        if (current.to == NO_LANE || !canBlendLane(activeGroup, lane)) return;
        if (changeFrom ? lane == current.from : lane == current.to) return;
        int from = changeFrom ? lane : current.from;
        int to = changeFrom ? current.to : lane;
        if (from == to) {
            from = current.to;
            to = current.from;
        }
        groupBlends[activeGroup] = new GroupBlend(from, to, 0);
        updateGroupPlayback(time);
    }

    void setGroupBlend(float amount, long time) {
        GroupBlend current = activeGroupBlend();
        if (current.to == NO_LANE) return;
        groupBlends[activeGroup] = new GroupBlend(current.from, current.to, clamp(amount));
        updatePlayback(lanes[current.from], time);
    }

    private GroupBlend blendForLane(Lane lane) {
        if (lane.group == NO_GROUP) return null;
        GroupBlend blend = groupBlends[lane.group];
        return blend.amount > 0 && lane == lanes[blend.from] ? blend : null;
    }

    GestureGroupMotion activeGroupMotion() {
        return groupMotions[activeGroup];
    }

    private GestureGroupMotion groupMotion(Lane lane) {
        return lane.group == NO_GROUP ? null : groupMotions[lane.group];
    }

    int groupSize() {
        int count = 0;
        for (Lane lane : lanes) {
            if (lane.group == activeGroup) count++;
        }
        return count;
    }

    float[] groupCenter() {
        float left = Float.POSITIVE_INFINITY, right = Float.NEGATIVE_INFINITY;
        float bottom = Float.POSITIVE_INFINITY, top = Float.NEGATIVE_INFINITY;
        for (Lane lane : lanes) {
            if (lane.group != activeGroup) continue;
            for (int i = 0; i <= 16; i++) {
                Sample sample = loopSample(lane, lane.duration * i / 16f, 0);
                left = Math.min(left, sample.x);
                right = Math.max(right, sample.x);
                bottom = Math.min(bottom, sample.y);
                top = Math.max(top, sample.y);
            }
        }
        return left == Float.POSITIVE_INFINITY
                ? new float[] {.5f, .5f} : new float[] {(left + right) * .5f, (bottom + top) * .5f};
    }

    void transformGroup(float px, float py, float dx, float dy, float ratio, float turn, long time) {
        GestureGroupMotion groupMotion = activeGroupMotion();
        if (groupMotion.pose != Placement.IDENTITY) {
            float localX = groupMotion.localX(px, py);
            float localY = groupMotion.localY(px, py);
            float endX = groupMotion.localX(px + dx, py + dy);
            float endY = groupMotion.localY(px + dx, py + dy);
            dx = endX - localX;
            dy = endY - localY;
            px = localX;
            py = localY;
        }
        float minimum = 0, maximum = Float.POSITIVE_INFINITY;
        for (Lane lane : lanes) {
            if (lane.group != activeGroup) continue;
            minimum = Math.max(minimum, .125f / lane.groupPose.scale);
            maximum = Math.min(maximum, 4f / lane.groupPose.scale);
        }
        ratio = bounded(ratio, minimum, maximum);
        float cos = (float) Math.cos(turn) * ratio, sin = (float) Math.sin(turn) * ratio;
        for (Lane lane : lanes) {
            if (lane.group != activeGroup) continue;
            Placement old = lane.groupPose;
            float x = .5f + old.dx - px, y = .5f + old.dy - py;
            lane.groupPose = new Placement(px + dx + cos * x - sin * y - .5f,
                    py + dy + sin * x + cos * y - .5f, old.scale * ratio, old.angle + turn, 1);
            updatePlayback(lane, time);
        }
    }

    float[] localPoint(Lane lane, float x, float y) {
        GestureGroupMotion groupMotion = groupMotion(lane);
        if (groupMotion != null && groupMotion.pose != Placement.IDENTITY) {
            float localX = groupMotion.localX(x, y);
            y = groupMotion.localY(x, y);
            x = localX;
        }
        return new float[] {lane.groupPose.localX(x, y), lane.groupPose.localY(x, y)};
    }

    void updateGroupPlayback(long time) {
        for (Lane lane : lanes) {
            if (lane.group == activeGroup) updatePlayback(lane, time);
        }
    }

    private void advance(Lane lane, long time) {
        if (synthMode() && lane.keys != null) {
            int length = motionLength(lane);
            long elapsed = elapsedPosition(lane, time);
            lane.phase = (int) (elapsed % length);
            int position = pathTime(lane, lane.phase);
            if (backward(lane, lane.phase)) position--;
            renderKeyLoop(lane, position, elapsed / length);
            return;
        }
        lane.playingKey = null;
        if (synthMode()) {
            long elapsed = elapsedPosition(lane, time);
            int length = motionLength(lane);
            long cycle = elapsed / length;
            if (lane.retrigger && cycle != lane.pathCycle) lane.pathArticulation++;
            lane.pathCycle = cycle;
            lane.phase = (int) (elapsed % length);
        } else updateCursor(lane, time);
        boolean inSeam = lane.phase >= motionLength(lane);
        if (inSeam && lane.retrigger) {
            release(lane);
            lane.outputTime = -1;
        } else if (inSeam) {
            float mix = (float) (lane.phase - motionLength(lane))
                    / Math.round(LOOP_GAP_MS * lane.speed);
            Sample from = loopSample(lane, pathTime(lane, motionLength(lane)), 0f);
            Sample to = loopSample(lane, pathTime(lane, 0), 0f);
            Sample stitch = blend(from, to, mix);
            float seconds = LOOP_GAP_MS * .001f;
            lane.current = new Sample(stitch.time, stitch.x, stitch.y, stitch.z,
                    (to.x - from.x) / seconds, (to.y - from.y) / seconds);
            lane.gate = true;
        } else {
            lane.current = loopSample(lane, pathTime(lane, lane.phase),
                    playbackSpeed(lane) * (backward(lane, lane.phase) ? -1 : 1));
            lane.gate = true;
        }
        if (lane.gate) lane.current = withLiveOffset(lane, lane.current);
        GestureGroupMotion groupMotion = groupMotion(lane);
        if (lane.gate && (lane.controls.playing || lane.controls.recording()
                || lane.translation.playing || lane.translation.recording()
                || groupMotion != null && (groupMotion.playing() || groupMotion.recording())
                || blendForLane(lane) != null)) {
            Sample s = lane.current;
            long elapsed = time - lane.outputTime;
            if (lane.outputTime >= 0 && elapsed > 0 && elapsed <= 100) {
                float rate = 1000f / elapsed;
                lane.current = new Sample(s.time, s.x, s.y, s.z,
                        (s.x - lane.outputX) * rate, (s.y - lane.outputY) * rate);
            }
            if (time > lane.outputTime) {
                lane.outputTime = time;
                lane.outputX = s.x;
                lane.outputY = s.y;
            }
        } else {
            lane.outputTime = -1;
        }
    }

    private void renderKeyLoop(Lane lane, int position, long cycle) {
        double step = synthKeyStep(lane);
        List<RoutSynth.Key> keys = lane.keys;
        int low = 0, high = keys.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (keyStart(keys.get(mid), step, lane.duration) <= position) low = mid + 1;
            else high = mid;
        }
        if (low == 0) {
            release(lane);
            return;
        }
        RoutSynth.Key key = keys.get(low - 1);
        if (position >= keyEnd(key, step, lane.duration)) {
            release(lane);
            return;
        }
        if (key != lane.playingKey || cycle != lane.keyCycle) lane.articulateKey();
        lane.playingKey = key;
        lane.keyCycle = cycle;
        lane.current = key.strike;
        lane.gate = true;
    }

    double synthKeyStep(Lane lane) {
        int divisions = RoutPercussion.divisions(synth.grids[lane.index]);
        return divisions == 0 ? 0 : 60000d / lane.recordedBpm / divisions;
    }

    static int keyEnd(RoutSynth.Key key, double step, int duration) {
        if (step == 0) return key.end;
        int start = keyStart(key, step, duration);
        return (int) Math.round(Math.max(start + step, Math.round(key.end / step) * step));
    }

    static int keyStart(RoutSynth.Key key, double step, int duration) {
        if (step == 0) return key.strike.time;
        long subdivision = Math.min(Math.round(key.strike.time / step), (long) Math.floor((duration - 1) / step));
        return (int) Math.round(subdivision * step);
    }

    Sample loopSample(Lane lane, float position, float rate) {
        GestureGroupMotion motion = groupMotion(lane);
        boolean moving = motion != null && motion.pose != Placement.IDENTITY;
        Sample sample = placedLoopSample(lane, position, rate, !moving);
        GroupBlend blend = blendForLane(lane);
        if (blend != null) {
            Lane target = lanes[blend.to];
            float ratio = (float) target.duration / lane.duration;
            Sample other = placedLoopSample(target, position * ratio, rate * ratio, !moving);
            sample = blend(sample, other, blend.amount);
        }
        return moving ? motion.apply(sample) : sample;
    }

    private Sample placedLoopSample(Lane lane, float position, float rate, boolean limit) {
        Placement pose = lane.controlPose == null ? lane.placement : lane.controlPose;
        boolean placed = lane.groupPose != Placement.IDENTITY;
        Sample sample = pose.apply(pressureSample(lane.path, position, pose),
                lane.pivotX, lane.pivotY, rate, limit && !placed);
        return placed ? lane.groupPose.apply(sample, .5f, .5f, 1, limit) : sample;
    }

    private static Sample sample(int time, float x, float y, float z, float vx, float vy, boolean limit) {
        if (!limit) return new Sample(time, x, y, z, vx, vy);
        return new Sample(time, clamp(x), clamp(y), z,
                x < 0 || x > 1 ? 0 : vx, y < 0 || y > 1 ? 0 : vy);
    }

    Take[] snapshot() {
        Take[] takes = new Take[LANES];
        for (Lane lane : lanes) takes[lane.index] = snapshot(lane);
        return takes;
    }

    Take snapshot(Lane lane) {
        if (lane.duration == 0) return null;
        return new Take(lane.path, lane.duration, lane.speed, lane.direction, lane.retrigger,
                lane.placement, lane.playing || lane.transportHeld, lane.controls.snapshot(), lane.translation.snapshot(),
                lane.groupPose, lane.group, lane.recordedBpm, lane.keys);
    }

    void pastePath(Lane lane, Take take, long time) {
        int group = lane.group;
        GroupBlend blend = group == NO_GROUP ? null : groupBlends[group];
        boolean playing = lane.duration > 0 ? lane.playing : take.playing;
        boolean held = lane.duration > 0 && lane.transportHeld;
        clear(lane);
        restoreTake(lane, take, time, 0, playing, group);
        lane.transportHeld = held;
        if (group != NO_GROUP) setLoadedBlend(group, blend);
        updatePlayback(lane, time);
    }

    static boolean sameMotion(GestureGroupMotion.State a, GestureGroupMotion.State b) {
        return a == b || a != null && b != null && a.pivotX == b.pivotX && a.pivotY == b.pivotY
                && GestureAutomation.Take.sameEdit(a.translation, b.translation)
                && GestureAutomation.Take.sameEdit(a.shape, b.shape);
    }

    static boolean sameBlend(GroupBlend a, GroupBlend b) {
        return a == b || a != null && b != null && a.from == b.from && a.to == b.to && a.amount == b.amount;
    }

    /** Changes recorded material without resetting the playheads of untouched lanes. */
    void applyEdits(Take[] takes, GestureGroupMotion.State[] motions, GroupBlend[] blends, long time) {
        for (Lane lane : lanes) {
            Take current = snapshot(lane);
            Take saved = takes[lane.index];
            if (Take.sameEdit(current, saved)) continue;
            if (lane.pointer >= 0) end(lane, time, false);
            endScrub(lane, time);
            if (saved == null) {
                clear(lane);
            } else if (saved.sameRecording(current)) {
                boolean sameDirection = lane.direction == saved.direction;
                int position = pathTime(lane, lane.phase);
                int phase = sameDirection ? lane.phase
                        : saved.direction == Direction.REVERSE ? saved.duration - position : position;
                restoreTake(lane, saved, time, phase, lane.playing, saved.group);
            } else {
                clear(lane);
                restoreTake(lane, saved, time, 0, saved.playing, saved.group);
            }
        }
        for (int group = 0; group < GROUPS; group++) {
            if (!sameMotion(groupMotions[group].snapshot(), motions[group])) {
                groupMotions[group].load(motions[group], time);
            }
            setLoadedBlend(group, blends[group]);
        }
        for (Lane lane : lanes) updatePlayback(lane, time);
    }

    GroupBlend[] snapshotGroupBlends() {
        return groupBlends.clone();
    }

    GestureGroupMotion.State[] snapshotGroupMotions() {
        GestureGroupMotion.State[] states = new GestureGroupMotion.State[GROUPS];
        for (int i = 0; i < states.length; i++) states[i] = groupMotions[i].snapshot();
        return states;
    }

    void load(Take[] takes, long time) {
        load(takes, null, null, time);
    }

    void load(Take[] takes, GestureGroupMotion.State[] motions, GroupBlend[] blends, long time) {
        pause(time);
        clearRecordedLoops();
        if (motions != null) {
            for (int i = 0; i < groupMotions.length; i++) groupMotions[i].load(motions[i], time);
        }
        for (Lane lane : lanes) {
            Take take = takes[lane.index];
            if (take != null) restoreTake(lane, take, time, 0, take.playing, take.group);
        }
        for (int group = 0; group < GROUPS; group++) {
            setLoadedBlend(group, blends == null ? null : blends[group]);
        }
        for (Lane lane : lanes) updatePlayback(lane, time);
    }

    private void restoreTake(Lane lane, Take take, long time, int phase, boolean playing, int group) {
        if (!lane.path.equals(take.path)) {
            lane.path.clear();
            lane.path.addAll(take.path);
        }
        lane.duration = take.duration;
        lane.keys = take.keys;
        lane.speed = take.speed;
        lane.recordedBpm = take.recordedBpm;
        lane.direction = take.direction;
        lane.retrigger = take.retrigger;
        lane.placement = take.placement;
        if (!GestureAutomation.Take.sameEdit(lane.controls.snapshot(), take.controls)) {
            lane.controls.load(take.controls, time);
        }
        if (!GestureAutomation.Take.sameEdit(lane.translation.snapshot(), take.translation)) {
            lane.translation.load(take.translation, time);
        }
        lane.groupPose = take.groupPose;
        lane.group = group;
        updateControlTransform(lane);
        lane.pivotX = take.pivotX;
        lane.pivotY = take.pivotY;
        lane.playing = playing;
        anchor(lane, time, Math.min(phase, cycleLength(lane) - 1));
    }

    private void setLoadedBlend(int group, GroupBlend saved) {
        if (saved != null && saved.from != saved.to
                && canBlendLane(group, saved.from) && canBlendLane(group, saved.to)) {
            groupBlends[group] = saved;
        } else {
            refreshGroupBlend(group);
        }
    }

    static float controlScale(Lane lane) {
        return bounded(lane.placement.scale * (float) Math.exp(lane.controls.first), .125f, 4f);
    }

    static float controlAngle(Lane lane) {
        return angleDelta(lane.placement.angle + lane.controls.second);
    }

    void beginControls(Lane lane, long time) {
        if (lane.duration > 0) lane.controls.begin(time, lane.controls.first, lane.controls.second);
    }

    void setControls(Lane lane, float scale, float angle, long time) {
        setControls(lane, scale, angle, time, GestureAutomation.BOTH);
    }

    void setControls(Lane lane, float scale, float angle, long time, int axes) {
        Placement base = lane.placement;
        if (lane.controls.recording()) {
            lane.controls.record(time, (float) Math.log(scale / base.scale), angle - base.angle, axes);
        } else {
            setPlacement(lane, new Placement(base.dx, base.dy,
                    scale / (float) Math.exp(lane.controls.first),
                    angle - lane.controls.second, base.zGain, base.zLow, base.zHigh), time);
            return;
        }
        updateControlTransform(lane);
        updatePlayback(lane, time);
    }

    void setPlacement(Lane lane, Placement placement, long time) {
        lane.placement = placement;
        updateLaneTransform(lane, time);
    }

    boolean normalizeZ(Lane lane, long time) {
        if (lane == null || lane.duration == 0 || lane.path.isEmpty()) return false;
        float low = 1, high = 0;
        for (Sample sample : lane.path) {
            for (int offset = -2; offset <= 2; offset++) {
                float z = smoothedPressure(lane.path,
                        sample.time + offset * PRESSURE_SMOOTHING_STEP_MS);
                low = Math.min(low, z);
                high = Math.max(high, z);
            }
        }
        if (high - low < .01f) return false;
        Placement base = lane.placement;
        setPlacement(lane, new Placement(base.dx, base.dy, base.scale, base.angle,
                1, low, high), time);
        return true;
    }

    void updateLaneTransform(Lane lane, long time) {
        updateControlTransform(lane);
        updatePlayback(lane, time);
    }

    void finishControls(Lane lane, long time, boolean keep) {
        lane.controls.finish(time, keep);
        updateControlTransform(lane);
        updatePlayback(lane, time);
    }

    void releaseControl(Lane lane, long time, int axis) {
        lane.controls.release(time, axis);
        updateControlTransform(lane);
        updatePlayback(lane, time);
    }

    void editControls(Lane lane, long time, boolean clear) {
        if (clear) lane.controls.clear();
        else lane.controls.toggle(time);
        updateControlTransform(lane);
        updatePlayback(lane, time);
    }

    private static void updateControlTransform(Lane lane) {
        float logScale = lane.controls.first;
        float rotation = lane.controls.second;
        float x = lane.translation.first, y = lane.translation.second;
        if (logScale == 0 && rotation == 0 && x == 0 && y == 0) {
            lane.controlPose = null;
            return;
        }
        Placement base = lane.placement;
        float scale = bounded(base.scale * (float) Math.exp(logScale), .125f, 4);
        lane.controlPose = new Placement(base.dx + x, base.dy + y, scale,
                base.angle + rotation, base.zGain, base.zLow, base.zHigh);
    }

    static float angleDelta(float angle) {
        return Math.abs(angle) <= (float) Math.PI ? angle
                : (float) Math.IEEEremainder(angle, 2 * Math.PI);
    }

    private static float pivot(ArrayList<Sample> path, boolean xAxis) {
        float min = 1, max = 0;
        for (Sample s : path) {
            float pos = xAxis ? s.x : s.y;
            min = Math.min(min, pos);
            max = Math.max(max, pos);
        }
        return (min + max) * .5f;
    }

    private static Sample interpolate(ArrayList<Sample> path, float time) {
        int low = 0;
        int high = path.size() - 1;
        while (high - low > 1) {
            int mid = (low + high) >>> 1;
            if (path.get(mid).time <= time) low = mid;
            else high = mid;
        }
        Sample a = path.get(low);
        Sample b = path.get(high);
        if (time <= a.time) return a;
        if (time >= b.time) return b;
        float mix = (time - a.time) / (b.time - a.time);
        Sample before = path.get(Math.max(0, low - 1));
        Sample after = path.get(Math.min(path.size() - 1, high + 1));
        return new Sample(Math.round(lerp(a.time, b.time, mix)),
                boundedCatmull(before.x, a.x, b.x, after.x,
                        before.time, a.time, b.time, after.time, mix),
                boundedCatmull(before.y, a.y, b.y, after.y,
                        before.time, a.time, b.time, after.time, mix),
                boundedCatmull(before.z, a.z, b.z, after.z,
                        before.time, a.time, b.time, after.time, mix),
                lerp(a.vx, b.vx, mix), lerp(a.vy, b.vy, mix));
    }

    private static float boundedCatmull(float before, float start, float end, float after,
                                        int beforeTime, int startTime, int endTime, int afterTime,
                                        float mix) {
        float segment = Math.max(1, endTime - startTime);
        float startSpan = Math.max(1, endTime - beforeTime);
        float endSpan = Math.max(1, afterTime - startTime);
        float startTangent = (end - before) * segment / startSpan;
        float endTangent = (after - start) * segment / endSpan;
        float squared = mix * mix;
        float cubed = squared * mix;
        float value = (2 * cubed - 3 * squared + 1) * start
                + (cubed - 2 * squared + mix) * startTangent
                + (-2 * cubed + 3 * squared) * end
                + (cubed - squared) * endTangent;
        // Keep the curve inside each recorded segment. This retains Catmull's
        // softened direction changes without letting sparse points drift past
        // the positions the performer actually recorded.
        return bounded(value, Math.min(start, end), Math.max(start, end));
    }

    private static Sample pressureSample(ArrayList<Sample> path, float time, Placement placement) {
        Sample center = interpolate(path, time);
        if (placement.zLow <= .0005f && placement.zHigh >= .9995f) return center;
        return new Sample(center.time, center.x, center.y, smoothedPressure(path, time),
                center.vx, center.vy);
    }

    private static float smoothedPressure(ArrayList<Sample> path, float time) {
        float step = PRESSURE_SMOOTHING_STEP_MS;
        return (interpolate(path, time - 2 * step).z
                + 2 * interpolate(path, time - step).z
                + 3 * interpolate(path, time).z
                + 2 * interpolate(path, time + step).z
                + interpolate(path, time + 2 * step).z) / 9f;
    }

    private static Sample blend(Sample a, Sample b, float mix) {
        return new Sample(Math.round(lerp(a.time, b.time, mix)),
                lerp(a.x, b.x, mix), lerp(a.y, b.y, mix),
                lerp(a.z, b.z, mix), lerp(a.vx, b.vx, mix), lerp(a.vy, b.vy, mix));
    }

    private static void release(Lane lane) {
        if (lane.gate) lane.current = lane.current.released();
        lane.gate = false;
        lane.playingKey = null;
        resetSynthGrid(lane);
    }

    void resetMidi() {
        resetLaneMidi();
        Arrays.fill(sentAnalysis, -1);
    }

    private void resetLaneMidi() {
        for (Lane lane : lanes) Arrays.fill(lane.sent, -1);
    }

    int changeMidiMap(GestureMidiMap next, byte[] buffer) {
        GestureMidiMap previous = midiMap;
        if (previous.sameOutput(next)) {
            midiMap = next;
            return 0;
        }
        int size = clearMidiLanes(buffer, previous);
        if (previous.paired != next.paired) size = clearMidiAnalysis(buffer, previous, size);
        midiMap = next;
        return size;
    }

    int silenceMidi(byte[] buffer) {
        return clearMidiAnalysis(buffer, midiMap, clearMidiLanes(buffer, midiMap));
    }

    private int clearMidiLanes(byte[] buffer, GestureMidiMap previous) {
        int size = 0;
        for (int i = 0; i < lanes.length; i++) {
            int[] sent = lanes[i].sent;
            if (sent[GestureMidiMap.GATE] == 127) {
                size = cc(buffer, size, laneStatus, previous.cc(i, GestureMidiMap.GATE), 0);
            }
            int mid = previous.quantize(8192);
            for (int axis = 2; axis < GestureMidiMap.GATE; axis++) {
                int neutral = axis == 2 ? 0 : mid;
                if (sent[axis] >= 0 && sent[axis] != neutral) {
                    size = analog(buffer, size, laneStatus, previous.cc(i, axis), neutral);
                }
            }
            if (sent[GestureMidiMap.READY] == 127) {
                size = cc(buffer, size, laneStatus, previous.cc(i, GestureMidiMap.READY), 0);
            }
        }
        resetLaneMidi();
        return size;
    }

    private int clearMidiAnalysis(byte[] buffer, GestureMidiMap previous, int size) {
        for (int axis = 0; axis < GestureMidiMap.GATE; axis++) {
            int neutral = axis < 2 ? previous.quantize(8192) : 0;
            if (sentAnalysis[axis] >= 0 && sentAnalysis[axis] != neutral) {
                size = analog(buffer, size, spatialStatus, axis, neutral);
            }
        }
        if (sentAnalysis[5] > 0) size = cc(buffer, size, spatialStatus, 80, 0);
        Arrays.fill(sentAnalysis, -1);
        return size;
    }

    void setAnalysisEnabled(boolean enabled) {
        if (analysisEnabled == enabled) return;
        muteAnalysis = analysisEnabled && !enabled;
        analysisEnabled = enabled;
        Arrays.fill(sentAnalysis, -1);
    }

    RoutModulation.Config modulation = RoutModulation.Config.DEFAULT;
    boolean bankMuted;

    void setBankMuted(boolean muted) {
        bankMuted = muted;
        if (synth != null) synth.setBankMuted(muted);
        if (percussion != null) percussion.setBankMuted(muted);
    }
    private final float[] midiSpatial = new float[RoutModulation.SPATIAL_SIGNALS.length];

    void readModulation(float[] values, long time) {
        for (Lane lane : lanes) {
            int first = lane.index * RoutModulation.PATH_SIZE;
            Sample s = lane.current;
            if (!lane.gate) {
                Arrays.fill(values, first, first + RoutModulation.PATH_SIZE, Float.NaN);
                continue;
            }
            boolean moving = lane.pointer < 0 || time - lane.lastContact < 45;
            values[first] = s.x;
            values[first + 1] = s.y;
            values[first + 2] = s.z;
            values[first + 3] = velocityModulation(moving ? s.vx : 0f);
            values[first + 4] = velocityModulation(moving ? s.vy : 0f);
        }
        if (measureSpatial(values, RoutModulation.SPATIAL_START, time, true) == 0) {
            Arrays.fill(values, RoutModulation.SPATIAL_START, values.length, Float.NaN);
        }
    }

    private static float velocityModulation(float velocity) {
        float signed = 2f * clamp(.5f + .5f * velocity / VELOCITY_FULL_SCALE) - 1f;
        float magnitude = Math.max(0f, (Math.abs(signed) - .035f) / .965f);
        return .5f + .5f * Math.copySign(magnitude, signed);
    }

    int encodeMidi(byte[] buffer, long time) {
        if (noteMode()) return 0;
        int size = 0;
        for (int i = 0; i < lanes.length; i++) {
            Lane lane = lanes[i];
            Sample s = lane.current;
            boolean moving = lane.pointer < 0 || time - lane.lastContact < 45;
            boolean rise = lane.gate && lane.sent[GestureMidiMap.GATE] != 127;
            if (lane.gate) {
                size = axis(buffer, size, lane, i, 0, to14(s.x), rise);
                size = axis(buffer, size, lane, i, 1, to14(s.y), rise);
            }
            size = axis(buffer, size, lane, i, 2, to14(s.z), rise);
            size = axis(buffer, size, lane, i, 3, velocity14(moving ? s.vx : 0f), rise);
            size = axis(buffer, size, lane, i, 4, velocity14(moving ? s.vy : 0f), rise);
            int gate = lane.gate ? 127 : 0;
            if (rise || lane.sent[GestureMidiMap.READY] < 0) {
                size = cc(buffer, size, laneStatus, midiMap.cc(i, GestureMidiMap.READY), 127);
                lane.sent[GestureMidiMap.READY] = 127;
            }
            if (lane.sent[GestureMidiMap.GATE] != gate) {
                size = cc(buffer, size, laneStatus, midiMap.cc(i, GestureMidiMap.GATE), gate);
                lane.sent[GestureMidiMap.GATE] = gate;
            }
        }
        return analysisEnabled || muteAnalysis ? encodeAnalysis(buffer, size, time) : size;
    }

    private int encodeAnalysis(byte[] buffer, int size, long time) {
        int count = measureSpatial(midiSpatial, 0, time, analysisEnabled);
        for (int axis = 0; axis < midiSpatial.length; axis++) {
            size = analysisAxis(buffer, size, axis, to14(midiSpatial[axis]));
        }
        if (sentAnalysis[5] != count) {
            size = cc(buffer, size, spatialStatus, 80, count);
            sentAnalysis[5] = count;
        }
        muteAnalysis = false;
        return size;
    }

    private int measureSpatial(float[] values, int start, long time, boolean enabled) {
        float x = 0, y = 0, squares = 0, energy = 0, peakZ = 0;
        int count = 0;
        if (enabled) {
            for (Lane lane : lanes) {
                if (!lane.gate) continue;
                Sample s = lane.current;
                x += s.x;
                y += s.y;
                squares += s.x * s.x + s.y * s.y;
                if (lane.pointer < 0 || time - lane.lastContact < 45) {
                    energy += (float) Math.hypot(s.vx, s.vy) / VELOCITY_FULL_SCALE;
                }
                peakZ = Math.max(peakZ, s.z);
                count++;
            }
        }
        float cx = count == 0 ? .5f : x / count;
        float cy = count == 0 ? .5f : y / count;
        float spread = count < 2 ? 0 : (float) Math.sqrt(
                2 * Math.max(0f, squares / count - cx * cx - cy * cy));
        values[start] = cx;
        values[start + 1] = cy;
        values[start + 2] = spread;
        values[start + 3] = clamp(count == 0 ? 0 : energy / count);
        values[start + 4] = peakZ;
        return count;
    }

    private int analysisAxis(byte[] buffer, int size, int axis, int value) {
        value = midiMap.quantize(value);
        if (sentAnalysis[axis] == value) return size;
        sentAnalysis[axis] = value;
        return analog(buffer, size, spatialStatus, axis, value);
    }

    private int axis(byte[] buffer, int offset, Lane lane, int index, int axis,
                     int value, boolean force) {
        value = midiMap.quantize(value);
        if (!force && lane.sent[axis] == value) return offset;
        lane.sent[axis] = value;
        return analog(buffer, offset, laneStatus, midiMap.cc(index, axis), value);
    }

    private int analog(byte[] buffer, int offset, int status, int controller, int value) {
        if (controller == GestureMidiMap.OFF) return offset;
        if (!midiMap.paired) return cc(buffer, offset, status, controller, value);
        offset = cc(buffer, offset, status, controller, value >> 7);
        return cc(buffer, offset, status, controller + GestureMidiMap.LSB_OFFSET, value & 127);
    }

    private static int cc(byte[] buffer, int offset, int status, int controller, int value) {
        if (controller == GestureMidiMap.OFF) return offset;
        buffer[offset++] = (byte) status;
        buffer[offset++] = (byte) controller;
        buffer[offset++] = (byte) value;
        return offset;
    }

    private static int velocity14(float velocity) {
        return to14(.5f + .5f * velocity / VELOCITY_FULL_SCALE);
    }

    static int to14(float value) {
        return Math.round(clamp(value) * 16383f);
    }

    static float clamp(float value) {
        return bounded(value, 0f, 1f);
    }

    static float bounded(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }
}
