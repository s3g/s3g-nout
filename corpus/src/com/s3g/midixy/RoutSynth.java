package com.s3g.midixy;

import java.util.Arrays;

/** Scale and editable pitch cells for one melodic bank. */
final class RoutSynth {
    static final int REST = -1, FIRST_CELL = 36;
    private static final String[] MATERIAL_LABELS = new String[NoutCorpus.ZONES];
    static {
        for (int i = 0; i < MATERIAL_LABELS.length; i++) {
            MATERIAL_LABELS[i] = String.format(java.util.Locale.ROOT, "S%02d", i + 1);
        }
    }
    static final String[] ROOTS = {"C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"};
    // Keep names, order and pitch classes in step with s3g TRKR's Pattern.
    static final String[] SCALES = {
        "MINOR", "MAJOR", "MINOR PENTATONIC", "CHROMATIC", "MAJOR PENTATONIC",
        "DORIAN", "PHRYGIAN", "LYDIAN", "MIXOLYDIAN", "LOCRIAN",
        "HARMONIC MINOR", "MELODIC MINOR", "WHOLE TONE", "BLUES"
    };
    private static final int[][] INTERVALS = {
        {0, 2, 3, 5, 7, 8, 10}, {0, 2, 4, 5, 7, 9, 11}, {0, 3, 5, 7, 10},
        {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11}, {0, 2, 4, 7, 9},
        {0, 2, 3, 5, 7, 9, 10}, {0, 1, 3, 5, 7, 8, 10}, {0, 2, 4, 6, 7, 9, 11},
        {0, 2, 4, 5, 7, 9, 10}, {0, 1, 3, 5, 6, 8, 10},
        {0, 2, 3, 5, 7, 8, 11}, {0, 2, 3, 5, 7, 9, 11}, {0, 2, 4, 6, 8, 10},
        {0, 3, 5, 6, 7, 10}
    };
    static final int MIN_OCTAVES = 2, MAX_OCTAVES = 4, CELLS = MAX_OCTAVES * 12;
    static final int LEGACY_FIELD_CELLS = CELLS + 4 + 2 * (MAX_OCTAVES - 1);
    static final int FIRST_REST = NoutCorpus.ZONES, FIELD_CELLS = FIRST_REST + 4;
    static final float DEFAULT_SITE = -1;
    static final int MAX_KEY_NOTES = GestureEngine.MAX_CAPTURE_MS / 8;

    static final class Key {
        final GestureEngine.Sample strike;
        final int end, note, velocity;

        Key(GestureEngine.Sample strike, int end, int note, int velocity) {
            this.strike = strike;
            this.end = end;
            this.note = note;
            this.velocity = velocity;
        }
    }

    enum Mix { LEVEL, PAN, DELAY, REVERB }
    static final Mix[] MIX = Mix.values();
    final SlabDrift drift = new SlabDrift();
    final SlabScreen screen = new SlabScreen();
    final RoutSynthGeometry geometry = new RoutSynthGeometry();
    final float[] cellX = new float[FIELD_CELLS], cellY = new float[FIELD_CELLS];
    final int[] cellSize = new int[FIELD_CELLS];
    int geometryRevision;
    final int[][] mix = new int[GestureEngine.LANES][MIX.length];
    final int[] ensembleSends = new int[GestureEngine.LANES];
    RoutSynthBankFx.Settings effects = RoutSynthBankFx.Settings.DEFAULT;
    final RoutPercussion.Route[] routes = new RoutPercussion.Route[GestureEngine.LANES];
    final RoutMixerEq.Settings[] equalizers = new RoutMixerEq.Settings[GestureEngine.LANES];
    final RoutDrumPatch[] patches = new RoutDrumPatch[GestureEngine.LANES];
    final String[] soundNames = new String[GestureEngine.LANES];
    final int[] lastNote = new int[GestureEngine.LANES];
    final int[] lastArticulation = new int[GestureEngine.LANES];
    final double[] noteStart = new double[GestureEngine.LANES];
    int bankLevel = 100, muteMask, soloMask;
    private boolean bankMuted;

    void setBankMuted(boolean mute) {
        if (bankMuted == mute) return;
        bankMuted = mute;
        updateMix();
    }

    boolean enabled, keyboard, spectralMode;
    int migratedSpectralPaths;
    String materialId = "", materialName = "";
    int materialSort;
    boolean blendCrossings;
    NoutAnalysis analysis = NoutAnalysis.DEFAULT;
    NoutCorpus corpus;
    final NoutClipBank clips = new NoutClipBank();
    long clipStart;
    private long clipPause = -1;

    void pauseClip(long time) { clipPause = time; }

    void resumeClip(long time) {
        if (clipPause >= 0) clipStart += time - clipPause;
        clipPause = -1;
    }

    void restartClip(long time) {
        clipPause = -1;
        clipStart = time;
    }
    boolean clipPaused() { return clipPause >= 0; }

    int clipTick(long now) {
        return clips.current().tick(Math.max(0, (clipPause >= 0 ? clipPause : now) - clipStart));
    }

    void selectClip(int slot, long now) {
        if (clips.selected == slot) return;
        clips.selected = slot;
        clipStart = now;
        if (clipPause >= 0) clipPause = now;
    }

    float clipMix(int path, int control, int tick) {
        int base = control == NoutParameterClip.ENSEMBLE ? ensembleSends[path] : mix[path][control];
        return clips.playing ? clips.current().target(NoutParameterClip.mixKey(path, control), tick, base) : base;
    }

    final int[] assignedSounds = new int[2]; // One bit per path, separately for Time and Spectral.
    final NoutSamplePatch[][] samplePatches = new NoutSamplePatch[2][GestureEngine.LANES];
    private final NoutSamplePatch[] automated = new NoutSamplePatch[GestureEngine.LANES];
    private final NoutParameterClip[] activeClips = new NoutParameterClip[GestureEngine.LANES];
    private final long[] automationTime = new long[GestureEngine.LANES], automationStart = new long[GestureEngine.LANES];
    private final float[][] automationValues = new float[GestureEngine.LANES][NoutParameterClip.STRIDE];

    boolean spectralPath(int lane) {
        return spectralMode || (migratedSpectralPaths & 1 << lane) != 0;
    }

    NoutSamplePatch samplePatch(int lane) { return samplePatches[spectralPath(lane) ? 1 : 0][lane]; }

    void setSamplePatch(int lane, NoutSamplePatch patch) {
        int domain = patch.engine.spectral() ? 1 : 0;
        assignedSounds[domain] |= 1 << lane;
        samplePatches[domain][lane] = patch;
        if (!spectralMode && patch.engine.spectral()) migratedSpectralPaths |= 1 << lane;
        else migratedSpectralPaths &= ~(1 << lane);
    }

    boolean soundAssigned(int path) {
        return (assignedSounds[spectralPath(path) ? 1 : 0] & (1 << path)) != 0;
    }

    void inferLegacyAssignments() {
        for (int domain = 0; domain < 2; domain++) {
            NoutSamplePatch initial = domain == 0 ? NoutSamplePatch.SAMPLE : NoutSamplePatch.PRISM;
            for (int lane = 0; lane < GestureEngine.LANES; lane++)
                if (!initial.same(samplePatches[domain][lane])) assignedSounds[domain] |= 1 << lane;
        }
        assignedSounds[1] |= migratedSpectralPaths;
        for (NoutParameterClip clip : clips.slots)
            for (int key : clip.lanes.keySet()) {
                if (key >= NoutParameterClip.MIX_BASE) break;
                int lane = NoutParameterClip.pathOf(key);
                assignedSounds[spectralPath(lane) ? 1 : 0] |= 1 << lane;
            }
    }

    void migrateSamplePatches(boolean legacyGrain, NoutSamplePatch[] slices, NoutSamplePatch[] grains) {
        spectralMode = legacyGrain && Arrays.stream(grains).allMatch(patch -> patch.engine.spectral());
        for (int path = 0; path < GestureEngine.LANES; path++) {
            if (grains[path].engine.spectral()) {
                samplePatches[1][path] = grains[path];
                if (legacyGrain && !spectralMode) migratedSpectralPaths |= 1 << path;
            }
            samplePatches[0][path] = legacyGrain && !grains[path].engine.spectral() ? grains[path] : slices[path];
        }
    }

    int adjacentPartner(int cell, NoutSamplePatch patch) {
        if (corpus == null || !corpus.populated(cell) || !patch.usesPartner() || patch.values[NoutSamplePatch.PARTNER] >= 0) return -1;
        geometry.updateSites(this);
        int best = cell;
        float nearest = Float.MAX_VALUE;
        for (int i = 0; i < geometry.size; i++) {
            int other = geometry.cells[i];
            if (cell == other || !corpus.populated(other)) continue;
            float dx = aspect * (geometry.siteX[cell] - geometry.siteX[other]);
            float dy = geometry.siteY[cell] - geometry.siteY[other];
            float distance = dx * dx + dy * dy;
            if (distance < nearest) { nearest = distance; best = other; }
        }
        return best;
    }

    NoutSamplePatch playingPatch(int path, long now, boolean monitoring) {
        NoutSamplePatch patch = samplePatch(path);
        NoutParameterClip clip = clips.current();
        if (!clips.playing || !clip.playsPath(path)) {
            activeClips[path] = null;
            return patch;
        }
        if (clipPause >= 0) now = clipPause;
        int tick = clipTick(now);
        NoutSamplePatch previous = automated[path];
        boolean fresh = activeClips[path] != clip || automationStart[path] != clipStart
                || previous == null || previous.engine != patch.engine || now < automationTime[path];
        boolean smooth = !monitoring && clip.slewMs > 0;
        float coefficient = !smooth || fresh ? 1
                : (float) -Math.expm1(-(now - automationTime[path]) / (double) clip.slewMs);
        activeClips[path] = clip;
        automationTime[path] = now;
        automationStart[path] = clipStart;
        float[] values = automationValues[path];
        int first = path * NoutParameterClip.STRIDE;
        for (int p = 0; p < values.length; p++) {
            int key = first + p;
            boolean continuous = !NoutSamplePatch.CONTROLS[p].discrete();
            float target = clip.target(key, tick, patch.values[p]);
            float difference = target - values[p];
            values[p] = !continuous || coefficient == 1 || !clip.lanes.containsKey(key) || Math.abs(difference) < .0001f
                    ? target : values[p] + difference * coefficient;
        }
        boolean glide = smooth && clip.lanes.containsKey(first + NoutSamplePatch.PITCH);
        return automated[path] = patch.forPlayback(values, glide, previous);
    }

    float effectiveClipValue(int path, int parameter, float fallback) {
        NoutSamplePatch patch = automated[path];
        return clips.playing && activeClips[path] == clips.current() && patch != null ? patch.value(parameter) : fallback;
    }

    private boolean sameMaterial(RoutSynth other) {
        if (!Arrays.equals(assignedSounds, other.assignedSounds) || !screen.same(other.screen) || !drift.same(other.drift) || spectralMode != other.spectralMode || migratedSpectralPaths != other.migratedSpectralPaths
                || !analysis.same(other.analysis) || blendCrossings != other.blendCrossings || materialSort != other.materialSort || !materialId.equals(other.materialId)
                || !materialName.equals(other.materialName) || !clips.same(other.clips)) return false;
        for (int mode = 0; mode < samplePatches.length; mode++) {
            for (int lane = 0; lane < GestureEngine.LANES; lane++) {
                if (!samplePatches[mode][lane].same(other.samplePatches[mode][lane])) return false;
            }
        }
        return true;
    }
    int nextKeyPath = -1;
    final int[] grids = new int[GestureEngine.LANES];
    int root, scale = 2, octave = 3, octaves = MAX_OCTAVES;
    float aspect = 16f / 9;
    RoutMidiNotes.Output output = RoutMidiNotes.Output.INTERNAL;

    RoutSynth() {
        Arrays.fill(samplePatches[0], NoutSamplePatch.SAMPLE);
        Arrays.fill(samplePatches[1], NoutSamplePatch.PRISM);
        java.util.Arrays.fill(cellX, DEFAULT_SITE);
        java.util.Arrays.fill(cellY, DEFAULT_SITE);
        java.util.Arrays.fill(lastNote, REST);
        java.util.Arrays.fill(equalizers, RoutMixerEq.Settings.FLAT);
        for (int path = 0; path < mix.length; path++) setMix(path, Mix.LEVEL, 100);
    }

    RoutSynth copy() {
        RoutSynth result = new RoutSynth();
        result.applySettings(this);
        return result;
    }

    boolean sameSettings(RoutSynth other) {
        return other != null && sameMaterial(other) && enabled == other.enabled && keyboard == other.keyboard
                && root == other.root && scale == other.scale && octave == other.octave && octaves == other.octaves
                && output == other.output && bankLevel == other.bankLevel && muteMask == other.muteMask
                && soloMask == other.soloMask && Arrays.equals(grids, other.grids)
                && Arrays.equals(cellX, other.cellX) && Arrays.equals(cellY, other.cellY)
                && Arrays.equals(cellSize, other.cellSize) && Arrays.deepEquals(mix, other.mix)
                && effects.equals(other.effects) && Arrays.equals(ensembleSends, other.ensembleSends)
                && Arrays.equals(equalizers, other.equalizers) && Arrays.equals(patches, other.patches)
                && Arrays.equals(soundNames, other.soundNames);
    }

    void applySettings(RoutSynth source) {
        if (keyboard != source.keyboard) nextKeyPath = -1;
        drift.copyFrom(source.drift);
        screen.copyFrom(source.screen);
        enabled = source.enabled;
        spectralMode = source.spectralMode;
        migratedSpectralPaths = source.migratedSpectralPaths;
        System.arraycopy(source.assignedSounds, 0, assignedSounds, 0, assignedSounds.length);
        materialId = source.materialId;
        materialName = source.materialName;
        materialSort = source.materialSort;
        blendCrossings = source.blendCrossings;
        analysis = source.analysis;
        corpus = source.corpus;
        clips.copyFrom(source.clips);
        for (int mode = 0; mode < samplePatches.length; mode++) {
            System.arraycopy(source.samplePatches[mode], 0, samplePatches[mode], 0, GestureEngine.LANES);
        }
        keyboard = source.keyboard;
        bankLevel = source.bankLevel;
        effects = source.effects;
        System.arraycopy(source.ensembleSends, 0, ensembleSends, 0, ensembleSends.length);
        System.arraycopy(source.grids, 0, grids, 0, grids.length);
        root = source.root;
        scale = source.scale;
        octave = source.octave;
        octaves = source.octaves;
        System.arraycopy(source.cellX, 0, cellX, 0, FIELD_CELLS);
        System.arraycopy(source.cellY, 0, cellY, 0, FIELD_CELLS);
        System.arraycopy(source.cellSize, 0, cellSize, 0, FIELD_CELLS);
        geometryRevision++;
        aspect = source.aspect;
        output = source.output;
        muteMask = source.muteMask;
        soloMask = source.soloMask;
        System.arraycopy(source.patches, 0, patches, 0, patches.length);
        System.arraycopy(source.soundNames, 0, soundNames, 0, soundNames.length);
        System.arraycopy(source.equalizers, 0, equalizers, 0, equalizers.length);
        for (int path = 0; path < mix.length; path++) {
            System.arraycopy(source.mix[path], 0, mix[path], 0, MIX.length);
        }
        updateMix();
    }

    void setMix(int path, Mix parameter, int value) {
        int[] strip = mix[path];
        strip[parameter.ordinal()] = value;
        updateMix(path);
    }

    void setEnsembleSend(int path, int value) {
        ensembleSends[path] = value;
        updateMix(path);
    }

    boolean hasBankEffects() {
        if (!effects.equals(RoutSynthBankFx.Settings.DEFAULT)) return true;
        for (int send : ensembleSends) if (send != 0) return true;
        return false;
    }

    void setEq(int path, RoutMixerEq.Settings settings) {
        equalizers[path] = settings;
        updateMix(path);
    }

    void setBankLevel(int level) {
        bankLevel = level;
        updateMix();
    }

    boolean audible(int path) {
        int bit = 1 << path;
        return (muteMask & bit) == 0 && (soloMask == 0 || (soloMask & bit) != 0);
    }

    void updateMix() {
        for (int path = 0; path < mix.length; path++) updateMix(path);
    }

    private void updateMix(int path) {
        int[] strip = mix[path];
        routes[path] = mixRoute(path, strip[Mix.LEVEL.ordinal()] * .01f, strip[Mix.PAN.ordinal()] * .01f,
                strip[Mix.DELAY.ordinal()] * .01f, strip[Mix.REVERB.ordinal()] * .01f, Float.NaN, ensembleSends[path] * .01f);
    }

    RoutPercussion.Route mixRoute(int path, float level, float pan, float delay, float reverb, float cutoff, float ensemble) {
        level = !bankMuted && audible(path) ? level * bankLevel * .01f : 0f;
        return new RoutPercussion.Route(level * (float) Math.sqrt(.5f - .5f * pan),
                level * (float) Math.sqrt(.5f + .5f * pan), 0, 0, delay, reverb, equalizers[path], cutoff, ensemble);
    }

    int baseCutoff(int path) {
        RoutDrumPatch patch = patches[path];
        return (int) RoutModulation.MAX_CUTOFF;
    }

    RoutDrumPatch editPatch(int path) {
        return patches[path] == null ? RoutSynthPresets.DEFAULT : patches[path];
    }

    String soundName(int path) {
        if (patches[path] == null) return "BASIC";
        return soundNames[path] == null ? patches[path].engine.label : soundNames[path];
    }

    boolean updateNote(int path, int note, int articulation, long now) {
        boolean samePitch = lastNote[path] == note;
        if (samePitch && lastArticulation[path] == articulation) return false;
        lastNote[path] = note;
        lastArticulation[path] = articulation;
        if (note != REST) noteStart[path] = now;
        return samePitch && note != REST;
    }

    int regionCount() { return corpus == null ? 32 : corpus.cells; }
    boolean legacyField() { return corpus == null || corpus.legacy; }
    int rows() { return legacyField() ? 4 : Math.max(1, Math.round((float) Math.sqrt(regionCount() * .55))); }
    int note(int cell) {
        return cell >= 0 && cell < regionCount() && (corpus == null || corpus.populated(cell)) ? FIRST_CELL + cell : REST;
    }
    String cellLabel(int cell) {
        if (cell >= FIRST_REST || corpus != null && !corpus.fixedEdgeRests && !corpus.populated(cell))
            return "REST";
        return corpus != null && corpus.populated(cell)
                ? MATERIAL_LABELS[cell] : "—";
    }
    int maxOctave() { return 8 - octaves; }

    int noteAt(float x, float y) {
        geometry.updateSites(this);
        int cell = geometry.cellAt(x, y);
        return note(cell);
    }

    void resizeCell(int cell, int size) {
        if (cellSize[cell] == size) return;
        cellSize[cell] = size;
        geometryRevision++;
    }

    void resetCell(int cell) {
        cellX[cell] = cellY[cell] = DEFAULT_SITE;
        cellSize[cell] = 0;
        geometryRevision++;
    }

    static String name(int note) { return ROOTS[note % 12] + (note / 12 - 1); }

    int velocity(GestureEngine.Sample point) {
        float vx = point.vx * aspect;
        float speed = (float) Math.sqrt(vx * vx + point.vy * point.vy);
        return Math.max(1, Math.round(127 * RoutPercussion.strikeVelocity(speed, point.z)));
    }
}
