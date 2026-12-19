package com.s3g.midixy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;

/** Versioned, bounded codec for a ROUT scene. */
final class GestureScenes {
    private static final int MAGIC = 0x4e4f5554;
    private static final int SINGLE_BANK_VERSION = 11, MULTI_BANK_VERSION = 12;
    private static final int LEGACY_PERCUSSION = 13, PERCUSSION_VERSION = 14, EFFECTS_VERSION = 15, MIXER_VERSION = 16;
    private static final int ADSR_VERSION = 17, FULL_DRUM_VERSION = 18, NOTE_BANK_VERSION = 19;
    private static final int SYNTH_TIMING_VERSION = 20, SYNTH_CELLS_VERSION = 21, SYNTH_PATCH_VERSION = 22;
    private static final int SYNTH_KEYS_VERSION = 23, TIMED_KEYS_VERSION = 24, FULL_FIELD_VERSION = 25;
    private static final int MIXER_EQ_VERSION = 26, EQ_FREQUENCY_VERSION = 27;
    private static final int MODULATION_VERSION = 28, SYNTH_EFFECT_VERSION = 29, ATTACK_CURVE_VERSION = 30;
    private static final int BANK_MUTE_VERSION = 31, MATERIAL_VERSION = 32, EXTENDED_MATERIAL = 33, DISTRIBUTED_RESTS = 34, CLIP_SLEW = 35;
    private static final int ENGINE_DOMAINS = 36, CELL_TRANSITIONS = 37, CORPUS_ENVELOPES = 38, PHRASE_VERSION = 39, PLATE_DRIFT = 40, TRAVELLING_PLATES = 41, FOUR_CLIPS = 42, SOUND_ASSIGNMENTS = 43, REGION_FIELDS = 44, ENGINE_TRAVEL = 45, PLATE_SCREEN = 46, SIEVE_LAYOUT = 47, VORONOI_SCREEN = 48, FILTER_SCREEN = 49, PLATE_ENGINES = 50, ENGINE_DETAIL = 51, STEREO_INSERTS = 52, FIELD_SPECTRA = 53, CONTACT_ENGINES = 54, POINT_ENGINES = 55, FIELD_GRAINS = 56, GRAIN_WINDOWS = 57, TIME_WINDOWS = 58, MUTATE = 59;
    private static final int MAX_SAMPLES = GestureEngine.MAX_CAPTURE_MS / 8 + 2;

    static final class Scene {
        final GestureEngine.Take[] takes;
        final RoutSceneChain.Phrase phrase;
        final int zRange;
        final GestureGroupMotion.State[] groupMotions;
        final GestureEngine.GroupBlend[] groupBlends;
        final int activeBank, bpm, master;
        final RoutPercussion percussion;
        final RoutSynth synth;
        final RoutPercussionMix.Settings effects;
        final RoutModulation.Config modulation;
        final boolean muted;
        private final Scene[] banks;

        Scene(GestureEngine.Take[] takes, int zRange, GestureGroupMotion.State[] groupMotions,
              GestureEngine.GroupBlend[] groupBlends) {
            this(takes, zRange, groupMotions, groupBlends, null);
        }

        Scene(GestureEngine.Take[] takes, int zRange, GestureGroupMotion.State[] groupMotions,
              GestureEngine.GroupBlend[] groupBlends, RoutPercussion percussion) {
            this(takes, zRange, groupMotions, groupBlends, percussion, null);
        }

        Scene(GestureEngine.Take[] takes, int zRange, GestureGroupMotion.State[] groupMotions,
              GestureEngine.GroupBlend[] groupBlends, RoutPercussion percussion, RoutSynth synth) {
            this(takes, zRange, groupMotions, groupBlends, percussion, synth, RoutModulation.Config.DEFAULT);
        }

        Scene(GestureEngine.Take[] takes, int zRange, GestureGroupMotion.State[] groupMotions,
              GestureEngine.GroupBlend[] groupBlends, RoutPercussion percussion, RoutSynth synth,
              RoutModulation.Config modulation) {
            this(takes, zRange, groupMotions, groupBlends, percussion, synth, modulation, false);
        }

        Scene(GestureEngine.Take[] takes, int zRange, GestureGroupMotion.State[] groupMotions,
              GestureEngine.GroupBlend[] groupBlends, RoutPercussion percussion, RoutSynth synth,
              RoutModulation.Config modulation, boolean muted) {
            this(takes, zRange, groupMotions, groupBlends, percussion, synth,
                    RoutPercussion.DEFAULT_BPM, 100, RoutPercussionMix.Settings.DEFAULT, modulation, muted);
        }

        private Scene(GestureEngine.Take[] takes, int zRange, GestureGroupMotion.State[] groupMotions,
                      GestureEngine.GroupBlend[] groupBlends, RoutPercussion percussion, RoutSynth synth,
                      int bpm, int master,
                      RoutPercussionMix.Settings effects, RoutModulation.Config modulation, boolean muted) {
            this.modulation = modulation;
            this.muted = muted;
            this.takes = takes;
            this.percussion = percussion == null ? null : percussion.copy();
            this.synth = synth == null ? null : synth.copy();
            this.phrase = RoutSceneChain.Phrase.AUTO;
            this.bpm = bpm;
            this.master = master;
            this.effects = effects;
            this.zRange = zRange;
            this.groupMotions = groupMotions;
            this.groupBlends = groupBlends;
            this.activeBank = 0;
            this.banks = null;
        }

        private Scene(Scene[] banks, int activeBank, int bpm, int master, RoutPercussionMix.Settings effects) {
            this.phrase = RoutSceneChain.Phrase.AUTO;
            this.bpm = bpm;
            this.master = master;
            this.effects = effects;
            Scene first = banks[0];
            this.takes = first.takes;
            this.percussion = first.percussion;
            this.synth = first.synth;
            this.modulation = first.modulation;
            this.muted = first.muted;
            this.zRange = first.zRange;
            this.groupMotions = first.groupMotions;
            this.groupBlends = first.groupBlends;
            this.banks = banks.clone();
            this.activeBank = activeBank;
        }

        private Scene(Scene scene, RoutSceneChain.Phrase phrase) {
            this.phrase = phrase;
            this.takes = scene.takes;
            this.zRange = scene.zRange;
            this.groupMotions = scene.groupMotions;
            this.groupBlends = scene.groupBlends;
            this.activeBank = scene.activeBank;
            this.bpm = scene.bpm;
            this.master = scene.master;
            this.percussion = scene.percussion;
            this.synth = scene.synth;
            this.effects = scene.effects;
            this.modulation = scene.modulation;
            this.muted = scene.muted;
            this.banks = scene.banks;
        }

        Scene withPhrase(RoutSceneChain.Phrase setting) {
            return phrase.setting() == setting.setting() ? this : new Scene(this, setting);
        }

        static Scene withBanks(Scene[] banks, int activeBank) {
            return withBanks(banks, activeBank, RoutPercussion.DEFAULT_BPM, 100);
        }

        static Scene withBanks(Scene[] banks, int activeBank, int bpm, int master) {
            return withBanks(banks, activeBank, bpm, master, RoutPercussionMix.Settings.DEFAULT);
        }

        static Scene withBanks(Scene[] banks, int activeBank, int bpm, int master,
                               RoutPercussionMix.Settings effects) {
            if (activeBank == 0) {
                boolean single = true;
                for (int i = 1; i < banks.length; i++) single &= !banks[i].hasState();
                if (single) {
                    Scene first = banks[0];
                    return new Scene(first.takes, first.zRange, first.groupMotions,
                            first.groupBlends, first.percussion, first.synth, bpm, master, effects,
                            first.modulation, first.muted);
                }
            }
            return new Scene(banks, activeBank, bpm, master, effects);
        }

        Scene bank(int index) {
            return banks == null ? (index == 0 ? this : null) : banks[index];
        }

        static boolean sameBankEdit(Scene a, Scene b) {
            if (a == b) return true;
            if (a == null || b == null) return !(a == null ? b : a).hasState();
            if (a.percussion != b.percussion && (a.percussion == null || !a.percussion.sameSettings(b.percussion))) {
                return false;
            }
            if (a.muted != b.muted || !a.modulation.equals(b.modulation)) return false;
            if (a.synth != b.synth && (a.synth == null || !a.synth.sameSettings(b.synth))) return false;
            for (int i = 0; i < a.takes.length; i++) {
                if (!GestureEngine.Take.sameEdit(a.takes[i], b.takes[i])) return false;
            }
            for (int i = 0; i < a.groupMotions.length; i++) {
                if (!GestureEngine.sameMotion(a.groupMotions[i], b.groupMotions[i])
                        || !GestureEngine.sameBlend(a.groupBlends[i], b.groupBlends[i])) return false;
            }
            return true;
        }

        boolean sameEdit(Scene other) {
            if (zRange != other.zRange || bpm != other.bpm || master != other.master || !effects.same(other.effects)) {
                return false;
            }
            for (int bank = 0; bank < GestureEngine.MIDI_BANKS; bank++) {
                if (!sameBankEdit(bank(bank), other.bank(bank))) return false;
            }
            return true;
        }

        private boolean hasState() {
            if (muted || percussion != null || synth != null || !modulation.equals(RoutModulation.Config.DEFAULT)) return true;
            for (GestureEngine.Take take : takes) if (take != null) return true;
            for (GestureGroupMotion.State motion : groupMotions) if (motion != null) return true;
            return false;
        }
    }

    private static boolean usesEngineDetail(RoutSynth material) {
        for (NoutSamplePatch[] mode : material.samplePatches) for (NoutSamplePatch p : mode) {
            if (p.values[NoutSamplePatch.MOTION_PATH] > 3 || p.values[NoutSamplePatch.PACKET] > 1) return true;
            for (int i = NoutSamplePatch.PLATE_PARAMETERS; i < NoutSamplePatch.PARAMETERS; i++)
                if (p.values[i] != NoutSamplePatch.CONTROLS[i].initial) return true;
        }
        for (NoutParameterClip clip : material.clips.slots) for (int key : clip.lanes.keySet()) {
            if (key >= NoutParameterClip.MIX_BASE) continue;
            int id = NoutParameterClip.controlOf(key);
            if (id >= NoutSamplePatch.PLATE_PARAMETERS || id == NoutSamplePatch.MOTION_PATH || id == NoutSamplePatch.PACKET)
                return true;
        }
        return false;
    }

    private static boolean usesFieldSpectra(RoutSynth material) {
        for (NoutSamplePatch[] row : material.samplePatches) for (NoutSamplePatch patch : row) {
            if (patch.engine.points()) return true;
            for (int i=NoutSamplePatch.DETAIL_PARAMETERS;i<NoutSamplePatch.PARAMETERS;i++)
                if (patch.values[i]!=NoutSamplePatch.CONTROLS[i].initial) return true;
        }
        for (NoutParameterClip clip : material.clips.slots) for (int key : clip.lanes.keySet())
            if (key < NoutParameterClip.MIX_BASE && NoutParameterClip.controlOf(key) >= NoutSamplePatch.DETAIL_PARAMETERS) return true;
        return false;
    }

    private static int spectralControlVersion(int parameter) {
        if (parameter >= NoutSamplePatch.TIME_PARAMETERS) return MUTATE;
        if (parameter >= NoutSamplePatch.WINDOW_PARAMETERS) return TIME_WINDOWS;
        if (parameter >= NoutSamplePatch.FIGURE_PARAMETERS) return GRAIN_WINDOWS;
        if (parameter >= NoutSamplePatch.POINT_PARAMETERS) return FIELD_GRAINS;
        return parameter >= NoutSamplePatch.CONTACT_PARAMETERS ? POINT_ENGINES : CONTACT_ENGINES;
    }

    private static int plateStride(int version) {
        return version >= MUTATE ? NoutSamplePatch.PARAMETERS
                : version >= TIME_WINDOWS ? NoutSamplePatch.TIME_PARAMETERS
                : version >= GRAIN_WINDOWS ? NoutSamplePatch.WINDOW_PARAMETERS
                : version >= FIELD_GRAINS ? NoutSamplePatch.FIGURE_PARAMETERS
                : version >= POINT_ENGINES ? NoutSamplePatch.POINT_PARAMETERS
                : version >= CONTACT_ENGINES ? NoutSamplePatch.CONTACT_PARAMETERS
                : version >= FIELD_SPECTRA ? NoutSamplePatch.FIELD_PARAMETERS
                : version >= ENGINE_DETAIL ? NoutSamplePatch.DETAIL_PARAMETERS
                : version >= PLATE_ENGINES ? NoutSamplePatch.PLATE_PARAMETERS : NoutSamplePatch.TRAVEL_PARAMETERS;
    }

    private static boolean usesPlateControls(RoutSynth material) {
        for (NoutSamplePatch[] mode : material.samplePatches) for (NoutSamplePatch patch : mode) {
            if (patch.engine.ordinal() > NoutSamplePatch.Engine.MORPH.ordinal()) return true;
            for (int i = NoutSamplePatch.TRAVEL_PARAMETERS; i < NoutSamplePatch.PARAMETERS; i++)
                if (patch.values[i] != NoutSamplePatch.CONTROLS[i].initial) return true;
        }
        for (NoutParameterClip clip : material.clips.slots) for (int key : clip.lanes.keySet())
            if (key < NoutParameterClip.MIX_BASE && NoutParameterClip.controlOf(key) >= NoutSamplePatch.TRAVEL_PARAMETERS) return true;
        return false;
    }

    static void write(DataOutputStream out, Scene scene) throws IOException {
        out.writeInt(MAGIC);
        Scene[] banks = scene.banks == null ? new Scene[] {scene} : scene.banks;
        int version = scene.phrase.setting() == 0 ? CORPUS_ENVELOPES : PHRASE_VERSION;
        for (Scene bank : banks) {
            if (bank.synth == null) continue;
            SlabScreen screen = bank.synth.screen;
            if (usesEngineDetail(bank.synth)) {
                version = ENGINE_DETAIL;
                break;
            }
            if (usesPlateControls(bank.synth) || screen.extended()) {
                version = PLATE_ENGINES;
                continue;
            }
            if (screen.hasResponseSettings()) version = Math.max(version, FILTER_SCREEN);
            version = Math.max(version, screen.atDefault() ? ENGINE_TRAVEL : VORONOI_SCREEN);
        }

        if (scene.effects.usesStereoInserts()) version = STEREO_INSERTS;
        for (Scene bank : banks) if (bank.synth != null && usesFieldSpectra(bank.synth)) version = FIELD_SPECTRA;
        for (Scene bank : banks) if (bank.synth != null) {
            for (NoutSamplePatch[] patches : bank.synth.samplePatches) for (NoutSamplePatch p : patches) {
                if (p.values[NoutSamplePatch.LAYERS] > 4) version = Math.max(version, TIME_WINDOWS);
                if (p.values[NoutSamplePatch.WAVE_PROCESS] > 2) version = Math.max(version, FIELD_GRAINS);
                if (p.engine.points()) version = Math.max(version,
                        p.engine.ordinal() >= NoutSamplePatch.Engine.SEAM.ordinal() ? FIELD_GRAINS : POINT_ENGINES);
                for (int id = NoutSamplePatch.FIELD_PARAMETERS; id < NoutSamplePatch.PARAMETERS; id++)
                    if (p.values[id] != NoutSamplePatch.CONTROLS[id].initial) version = Math.max(version,spectralControlVersion(id));
            }
            for (NoutParameterClip clip : bank.synth.clips.slots) for (int key : clip.lanes.keySet()) {
                if (key >= NoutParameterClip.MIX_BASE) continue;
                int id = NoutParameterClip.controlOf(key);
                if (id >= NoutSamplePatch.FIELD_PARAMETERS) version = Math.max(version,spectralControlVersion(id));
                if (id == NoutSamplePatch.LAYERS && java.util.Collections.max(clip.lanes.get(key).values()) > 4)
                    version = Math.max(version, TIME_WINDOWS);
                if (id == NoutSamplePatch.WAVE_PROCESS && java.util.Collections.max(clip.lanes.get(key).values()) > 2)
                    version = Math.max(version, FIELD_GRAINS);
            }
        }
        out.writeInt(version);
        if (version >= LEGACY_PERCUSSION) {
            out.writeByte(banks.length);
            out.writeByte(scene.activeBank);
            out.writeShort(scene.bpm);
            out.writeByte(scene.master);
            scene.effects.write(out, version >= STEREO_INSERTS);
        } else if (version == MULTI_BANK_VERSION) {
            out.writeByte(scene.activeBank);
        }
        for (Scene bank : banks) writeBank(out, bank, version);
        if (version >= PHRASE_VERSION) out.writeShort(scene.phrase.setting());
    }

    private static boolean hasAttackCurves(RoutDrumPatch[] patches) {
        for (RoutDrumPatch patch : patches) if (patch != null && patch.hasAttackCurves()) return true;
        return false;
    }

    private static void writeBank(DataOutputStream out, Scene scene, int version) throws IOException {
        out.writeInt(scene.zRange);
        for (GestureEngine.Take take : scene.takes) {
            out.writeBoolean(take != null);
            if (take == null) continue;
            out.writeInt(take.duration);
            out.writeFloat(take.speed);
            out.writeByte(take.direction.ordinal());
            out.writeBoolean(take.retrigger);
            out.writeBoolean(take.playing);
            writePlacement(out, take.placement);
            out.writeInt(take.path.size());
            for (GestureEngine.Sample s : take.path) {
                out.writeInt(s.time);
                out.writeFloat(s.x);
                out.writeFloat(s.y);
                out.writeFloat(s.z);
                out.writeFloat(s.vx);
                out.writeFloat(s.vy);
            }
            writeControls(out, take.controls);
            writeControls(out, take.translation);
            out.writeByte(take.group);
            out.writeBoolean(take.groupPose != GestureEngine.Placement.IDENTITY);
            if (take.groupPose != GestureEngine.Placement.IDENTITY) writePlacement(out, take.groupPose);
            if (version >= LEGACY_PERCUSSION) out.writeShort(take.recordedBpm);
            if (version >= TIMED_KEYS_VERSION) writeKeys(out, take);
        }
        for (GestureGroupMotion.State motion : scene.groupMotions) writeGroupMotion(out, motion);
        for (GestureEngine.GroupBlend blend : scene.groupBlends) {
            out.writeByte(blend == null ? GestureEngine.NO_LANE : blend.from);
            out.writeByte(blend == null ? GestureEngine.NO_LANE : blend.to);
            out.writeFloat(blend == null ? 0 : blend.amount);
        }
        boolean noteBanks = version >= NOTE_BANK_VERSION;
        boolean attackCurves = version >= ATTACK_CURVE_VERSION;
        if (version >= LEGACY_PERCUSSION) writePercussion(out, scene.percussion, noteBanks, attackCurves);
        if (noteBanks) writeSynth(out, scene.synth, attackCurves);
        if (version >= MIXER_EQ_VERSION) {
            boolean eqFrequency = version >= EQ_FREQUENCY_VERSION;
            if (scene.percussion != null) writeEq(out, scene.percussion.equalizers, eqFrequency);
            if (scene.synth != null) writeEq(out, scene.synth.equalizers, eqFrequency);
        }
        if (version >= MODULATION_VERSION) scene.modulation.write(out);
        if (version >= SYNTH_EFFECT_VERSION && scene.synth != null) {
            scene.synth.effects.write(out);
            for (int send : scene.synth.ensembleSends) out.writeByte(send);
        }
        if (version >= BANK_MUTE_VERSION) out.writeBoolean(scene.muted);
        if (version >= MATERIAL_VERSION && scene.synth != null) {
            RoutSynth material = scene.synth;
            out.writeBoolean(material.spectralMode);
            out.writeByte(material.migratedSpectralPaths);
            if (version >= SOUND_ASSIGNMENTS) {
                out.writeByte(material.assignedSounds[0]);
                out.writeByte(material.assignedSounds[1]);
            }
            out.writeUTF(material.materialId);
            out.writeUTF(material.materialName);
            out.writeByte(material.materialSort);
            for (NoutSamplePatch[] mode : material.samplePatches) {
                for (NoutSamplePatch patch : mode) patch.write(out, plateStride(version));
            }
            material.clips.write(out, version >= FOUR_CLIPS, plateStride(version));
            if (version >= REGION_FIELDS) {
                out.writeBoolean(material.blendCrossings);
                out.writeBoolean(material.analysis.regions);
            }
            material.analysis.write(out);
            for (int cell = RoutSynth.LEGACY_FIELD_CELLS; cell < RoutSynth.FIELD_CELLS; cell++) {
                out.writeFloat(material.cellX[cell]);
                out.writeFloat(material.cellY[cell]);
                out.writeByte(material.cellSize[cell]);
            }
            if (version >= PLATE_DRIFT) material.drift.write(out);
            if (version >= PLATE_SCREEN) material.screen.write(out);
            if (version >= VORONOI_SCREEN) material.screen.writeLayout(out);
            if (version >= FILTER_SCREEN) material.screen.writeResponse(out);
            if (version >= PLATE_ENGINES) material.screen.writeShape(out);
        }
    }

    static Scene read(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("Unsupported scene format");
        int version = in.readInt();
        if (version < 1 || version > MUTATE) {
            throw new IOException("Unsupported scene format");
        }
        Scene result;
        if (version >= MULTI_BANK_VERSION) {
            int count = version >= LEGACY_PERCUSSION ? in.readUnsignedByte() : GestureEngine.MIDI_BANKS;
            if (count != 1 && count != GestureEngine.MIDI_BANKS) throw new IOException("Invalid scene bank count");
            int activeBank = bounded(in.readUnsignedByte(), 0, count - 1);
            int bpm = version >= PERCUSSION_VERSION ? readBpm(in) : RoutPercussion.DEFAULT_BPM;
            int master = version >= PERCUSSION_VERSION ? bounded(in.readUnsignedByte(), 0, 100) : 100;
            RoutPercussionMix.Settings effects = version >= EFFECTS_VERSION
                    ? RoutPercussionMix.Settings.read(in, version < MIXER_VERSION, version >= STEREO_INSERTS) : RoutPercussionMix.Settings.DEFAULT;
            Scene[] banks = new Scene[count];
            int[] oldTempos = new int[count];
            int bankVersion = version >= LEGACY_PERCUSSION ? version : SINGLE_BANK_VERSION;
            for (int i = 0; i < count; i++) banks[i] = readBank(in, bankVersion, oldTempos, i);
            if (version == LEGACY_PERCUSSION) {
                bpm = oldTempos[activeBank];
                if (bpm == 0) for (int tempo : oldTempos) if (tempo > 0) { bpm = tempo; break; }
                if (bpm == 0) bpm = RoutPercussion.DEFAULT_BPM;
            }
            result = Scene.withBanks(banks, activeBank, bpm, master, effects);
        } else {
            result = readBank(in, version, null, 0);
        }
        if (version >= PHRASE_VERSION) {
            int setting = in.readShort();
            try {
                result = result.withPhrase(RoutSceneChain.Phrase.fromSetting(setting));
            } catch (IllegalArgumentException invalid) {
                throw new IOException("Invalid scene phrase", invalid);
            }
        }
        if (in.read() != -1) throw new IOException("Unexpected scene data");
        return result;
    }

    private static Scene readBank(DataInputStream in, int version, int[] oldTempos, int bank) throws IOException {
        int zRange = bounded(in.readInt(), 8, 120);
        GestureEngine.Take[] takes = new GestureEngine.Take[GestureEngine.LANES];
        for (int i = 0; i < takes.length; i++) {
            if (!in.readBoolean()) continue;
            int duration = bounded(in.readInt(), 80, GestureEngine.MAX_CAPTURE_MS);
            float speed = bounded(in.readFloat(), .25f, 4f);
            GestureEngine.Direction[] directions = GestureEngine.Direction.values();
            GestureEngine.Direction direction = directions[bounded(in.readUnsignedByte(),
                    0, directions.length - 1)];
            boolean retrigger = in.readBoolean();
            boolean playing = in.readBoolean();
            GestureEngine.Placement pose = readPlacement(in, version);
            int count = bounded(in.readInt(), 1, MAX_SAMPLES);
            ArrayList<GestureEngine.Sample> path = new ArrayList<>(count);
            int lastTime = -1;
            for (int point = 0; point < count; point++) {
                int time = bounded(in.readInt(), lastTime + 1, point == 0 ? 0 : duration);
                path.add(new GestureEngine.Sample(time, bounded(in.readFloat(), 0, 1),
                        bounded(in.readFloat(), 0, 1), bounded(in.readFloat(), 0, 1),
                        bounded(in.readFloat(), -4096, 4096), bounded(in.readFloat(), -4096, 4096)));
                lastTime = time;
            }
            GestureAutomation.Take controls = version >= 2 ? readControls(in, version) : null;
            if (version == 4 && in.readBoolean()) {
                // Version 4 stored the live Scale/Angle randomizer before XY automation.
                bounded(in.readUnsignedByte(), 0, 2);
                bounded(in.readUnsignedByte(), 0, 2);
                bounded(in.readFloat(), 0, 1);
                bounded(in.readFloat(), 0, 1);
                bounded(in.readFloat(), 0, 1);
                in.readInt();
                in.readBoolean();
                readControls(in, version);
            }
            GestureAutomation.Take translation = version >= 4 ? readControls(in, version) : null;
            int group = GestureEngine.NO_GROUP;
            GestureEngine.Placement groupPose = GestureEngine.Placement.IDENTITY;
            if (version >= 5) {
                if (version <= 10) {
                    in.readFloat();
                    in.readInt();
                }
                if (version >= 10) {
                    group = bounded(in.readByte(), GestureEngine.NO_GROUP, GestureEngine.GROUPS - 1);
                } else if (in.readBoolean()) {
                    group = 0;
                }
                if (in.readBoolean()) groupPose = readPlacement(in, version);
            }
            int bpm = version >= LEGACY_PERCUSSION ? readBpm(in) : RoutPercussion.DEFAULT_BPM;
            ArrayList<RoutSynth.Key> keys = version >= TIMED_KEYS_VERSION ? readKeys(in, duration, version) : null;
            takes[i] = new GestureEngine.Take(path, duration, speed, direction,
                    retrigger, pose, playing, controls, translation, groupPose, group, bpm, keys);
        }
        GestureGroupMotion.State[] groupMotions = new GestureGroupMotion.State[GestureEngine.GROUPS];
        int groupCount = version >= 10 ? GestureEngine.GROUPS : version >= 6 ? 1 : 0;
        for (int i = 0; i < groupCount; i++) groupMotions[i] = readGroupMotion(in, version);
        GestureEngine.GroupBlend[] groupBlends = new GestureEngine.GroupBlend[GestureEngine.GROUPS];
        if (version >= 11) {
            for (int i = 0; i < groupBlends.length; i++) {
                int from = bounded(in.readByte(), GestureEngine.NO_LANE, GestureEngine.LANES - 1);
                int to = bounded(in.readByte(), GestureEngine.NO_LANE, GestureEngine.LANES - 1);
                groupBlends[i] = new GestureEngine.GroupBlend(from, to, bounded(in.readFloat(), 0, 1));
            }
        }
        RoutPercussion percussion = version >= LEGACY_PERCUSSION ? readPercussion(in, version, oldTempos, bank) : null;
        RoutSynth synth = version >= NOTE_BANK_VERSION ? readSynth(in, version) : null;
        if (synth != null && synth.enabled && percussion != null && percussion.enabled) {
            throw new IOException("Conflicting bank instruments");
        }
        if (version >= MIXER_EQ_VERSION) {
            boolean eqFrequency = version >= EQ_FREQUENCY_VERSION;
            if (percussion != null) {
                readEq(in, percussion.equalizers, eqFrequency);
                percussion.updateMix();
            }
            if (synth != null) {
                readEq(in, synth.equalizers, eqFrequency);
                synth.updateMix();
            }
        }
        RoutModulation.Config modulation = version >= MODULATION_VERSION
                ? RoutModulation.Config.read(in) : RoutModulation.Config.DEFAULT;
        if (version >= SYNTH_EFFECT_VERSION && synth != null) {
            synth.effects = RoutSynthBankFx.Settings.read(in);
            for (int i = 0; i < synth.ensembleSends.length; i++) {
                synth.ensembleSends[i] = bounded(in.readUnsignedByte(), 0, 100);
            }
            synth.updateMix();
        }
        boolean muted = version >= BANK_MUTE_VERSION && in.readBoolean();
        if (synth != null && version < PLATE_DRIFT) synth.drift.amount = 0;
        if (version >= MATERIAL_VERSION && synth != null) {
            boolean mode = in.readBoolean();
            if (version >= ENGINE_DOMAINS) {
                synth.spectralMode = mode;
                synth.migratedSpectralPaths = bounded(in.readUnsignedByte(), 0, (1 << GestureEngine.LANES) - 1);
            }
            if (version >= SOUND_ASSIGNMENTS)
                for (int i = 0; i < 2; i++) synth.assignedSounds[i] = bounded(in.readUnsignedByte(), 0, (1 << GestureEngine.LANES) - 1);
            synth.materialId = in.readUTF();
            synth.materialName = in.readUTF();
            synth.materialSort = bounded(in.readUnsignedByte(), 0, version >= REGION_FIELDS ? NoutCorpus.SORT.length - 1 : 3);
            int parameters = version >= PLATE_ENGINES ? plateStride(version)
                    : version >= ENGINE_TRAVEL ? NoutSamplePatch.TRAVEL_PARAMETERS
                    : version >= CORPUS_ENVELOPES ? NoutSamplePatch.ENVELOPE_PARAMETERS
                    : version >= CELL_TRANSITIONS ? NoutSamplePatch.CELL_FADE_PARAMETERS
                    : version >= ENGINE_DOMAINS ? NoutSamplePatch.DOMAIN_PARAMETERS
                    : version >= EXTENDED_MATERIAL ? NoutSamplePatch.EXTENDED_PARAMETERS : NoutSamplePatch.LEGACY_PARAMETERS;
            NoutSamplePatch[][] patches = version >= ENGINE_DOMAINS ? synth.samplePatches
                    : new NoutSamplePatch[2][GestureEngine.LANES];
            for (NoutSamplePatch[] row : patches) {
                for (int path = 0; path < row.length; path++) row[path] = NoutSamplePatch.read(in, parameters);
            }
            if (version < ENGINE_DOMAINS) synth.migrateSamplePatches(mode, patches[0], patches[1]);
            synth.clips.read(in, parameters, version >= CLIP_SLEW, version >= ENGINE_DOMAINS, version >= FOUR_CLIPS);
            if (version < SOUND_ASSIGNMENTS) synth.inferLegacyAssignments();
            if (version >= EXTENDED_MATERIAL) {
                synth.blendCrossings = version >= REGION_FIELDS && in.readBoolean();
                boolean regions = version >= REGION_FIELDS && in.readBoolean();
                synth.analysis = NoutAnalysis.read(in, version >= DISTRIBUTED_RESTS, regions);
                for (int cell = RoutSynth.LEGACY_FIELD_CELLS; cell < RoutSynth.FIELD_CELLS; cell++) {
                    readSite(in, synth, cell);
                }
                if (version >= PLATE_DRIFT) synth.drift.read(in);
                if (version >= PLATE_SCREEN) synth.screen.read(in);
                if (version >= VORONOI_SCREEN) synth.screen.readLayout(in);
                else if (version == SIEVE_LAYOUT) synth.screen.readLegacyLayout(in);
                if (version >= FILTER_SCREEN) synth.screen.readResponse(in);
                if (version >= PLATE_ENGINES) synth.screen.readShape(in);
            } else {
                synth.analysis = NoutAnalysis.LEGACY;
                for (int i = 0; i < 4; i++) {
                    int from = RoutSynth.CELLS + i, to = RoutSynth.FIRST_REST + i;
                    synth.cellX[to] = synth.cellX[from];
                    synth.cellY[to] = synth.cellY[from];
                    synth.cellSize[to] = synth.cellSize[from];
                    synth.resetCell(from);
                }
            }
        }
        return new Scene(takes, zRange, groupMotions, groupBlends, percussion, synth, modulation, muted);
    }

    private static boolean hasEq(RoutMixerEq.Settings[] equalizers) {
        for (RoutMixerEq.Settings eq : equalizers) if (eq != RoutMixerEq.Settings.FLAT) return true;
        return false;
    }

    private static boolean hasEqFrequency(RoutMixerEq.Settings[] equalizers) {
        for (RoutMixerEq.Settings eq : equalizers) if (eq.midStep != 0) return true;
        return false;
    }

    private static void writeEq(DataOutputStream out, RoutMixerEq.Settings[] equalizers, boolean frequency)
            throws IOException {
        for (RoutMixerEq.Settings eq : equalizers) {
            for (RoutMixerEq.Band band : RoutMixerEq.BANDS) out.writeByte(eq.gain(band));
            if (frequency) out.writeByte(eq.midStep);
        }
    }

    private static void readEq(DataInputStream in, RoutMixerEq.Settings[] equalizers, boolean frequency)
            throws IOException {
        int max = RoutMixerEq.MAX_GAIN;
        for (int channel = 0; channel < equalizers.length; channel++) {
            int low = bounded(in.readByte(), -max, max);
            int mid = bounded(in.readByte(), -max, max);
            int high = bounded(in.readByte(), -max, max);
            int step = frequency ? bounded(in.readByte(), RoutMixerEq.MIN_MID_STEP, RoutMixerEq.MAX_MID_STEP) : 0;
            equalizers[channel] = RoutMixerEq.Settings.of(low, mid, high, step);
        }
    }

    private static int readBpm(DataInputStream in) throws IOException {
        return bounded(in.readUnsignedShort(), RoutPercussion.MIN_BPM, RoutPercussion.MAX_BPM);
    }

    private static void writePercussion(DataOutputStream out, RoutPercussion kit, boolean noteBanks,
                                        boolean attackCurves) throws IOException {
        out.writeBoolean(kit != null);
        if (kit == null) return;
        out.writeBoolean(kit.enabled);
        out.writeByte(kit.bankLevel);
        out.writeByte(kit.muteMask);
        out.writeByte(kit.soloMask);
        for (int grid : kit.grids) out.writeByte(grid);
        for (int i = 0; i < RoutPercussion.PADS; i++) {
            out.writeFloat(kit.x[i]);
            out.writeFloat(kit.y[i]);
            out.writeByte(kit.levels[i]);
            out.writeByte(kit.pans[i]);
            kit.patches[i].write(out, attackCurves);
            for (int send : kit.sends[i]) out.writeByte(send);
        }
        if (noteBanks) {
            out.writeByte(kit.output.ordinal());
            for (int note : kit.midiNotes) out.writeByte(note);
        }
    }

    private static RoutPercussion readPercussion(DataInputStream in, int version, int[] oldTempos, int bank)
            throws IOException {
        if (!in.readBoolean()) return null;
        RoutPercussion kit = new RoutPercussion();
        kit.enabled = in.readBoolean();
        boolean legacy = version == LEGACY_PERCUSSION;
        if (legacy) {
            oldTempos[bank] = readBpm(in);
            java.util.Arrays.fill(kit.grids, readGrid(in));
        } else {
            kit.bankLevel = bounded(in.readUnsignedByte(), 0, 100);
            kit.muteMask = bounded(in.readUnsignedByte(), 0, (1 << RoutPercussion.PADS) - 1);
            kit.soloMask = bounded(in.readUnsignedByte(), 0, (1 << RoutPercussion.PADS) - 1);
            for (int i = 0; i < kit.grids.length; i++) kit.grids[i] = readGrid(in);
        }
        for (int i = 0; i < RoutPercussion.PADS; i++) {
            kit.x[i] = bounded(in.readFloat(), 0, 1);
            kit.y[i] = bounded(in.readFloat(), 0, 1);
            if (!legacy) {
                kit.levels[i] = bounded(in.readUnsignedByte(), 0, 100);
                kit.pans[i] = bounded(in.readByte(), -100, 100);
            }
            if (legacy) {
                int sound = bounded(in.readUnsignedByte(), 0, RoutPercussion.SOUNDS.length - 1);
                kit.patches[i] = RoutDrumPatch.preset(sound);
            } else {
                kit.patches[i] = RoutDrumPatch.read(in, version >= ADSR_VERSION, version >= FULL_DRUM_VERSION,
                        false, version >= ATTACK_CURVE_VERSION);
                if (version >= EFFECTS_VERSION) {
                    for (int send = 0; send < kit.sends[i].length; send++) {
                        kit.sends[i][send] = bounded(in.readUnsignedByte(), 0, 100);
                    }
                }
                if (version < MIXER_VERSION) readControls(in, version);
            }
        }
        if (version >= NOTE_BANK_VERSION) {
            kit.output = readNoteOutput(in);
            for (int i = 0; i < kit.midiNotes.length; i++) {
                kit.midiNotes[i] = bounded(in.readByte(), RoutPercussion.AUTO_GM, 127);
            }
        }
        kit.updateMix();
        return kit;
    }

    private static void writeKeys(DataOutputStream out, GestureEngine.Take take) throws IOException {
        out.writeShort(take.keys == null ? 0 : take.keys.size());
        if (take.keys == null) return;
        for (RoutSynth.Key key : take.keys) {
            out.writeShort(key.strike.time);
            out.writeShort(key.end);
            out.writeByte(key.note);
            out.writeByte(key.velocity);
            out.writeFloat(key.strike.x);
            out.writeFloat(key.strike.y);
            out.writeFloat(key.strike.z);
        }
    }

    private static ArrayList<RoutSynth.Key> readKeys(DataInputStream in, int duration, int version) throws IOException {
        int count = bounded(in.readUnsignedShort(), 0, RoutSynth.MAX_KEY_NOTES);
        if (count == 0) return null;
        ArrayList<RoutSynth.Key> keys = new ArrayList<>(count);
        int end = 0;
        for (int i = 0; i < count; i++) {
            int start = bounded(in.readUnsignedShort(), end, duration - 1);
            end = bounded(in.readUnsignedShort(), start + 1, duration);
            int pitch = bounded(in.readUnsignedByte(), 0, version >= EXTENDED_MATERIAL
                    ? RoutSynth.FIRST_CELL + NoutCorpus.ZONES - 1 : 127);
            int velocity = bounded(in.readUnsignedByte(), 1, 127);
            GestureEngine.Sample strike = new GestureEngine.Sample(start, bounded(in.readFloat(), 0, 1),
                    bounded(in.readFloat(), 0, 1), bounded(in.readFloat(), 0, 1), 0, 0);
            keys.add(new RoutSynth.Key(strike, end, pitch, velocity));
        }
        return keys;
    }

    private static void writeSynth(DataOutputStream out, RoutSynth synth, boolean attackCurves) throws IOException {
        out.writeBoolean(synth != null);
        if (synth == null) return;
        out.writeBoolean(synth.enabled);
        out.writeByte(synth.output.ordinal());
        out.writeByte(synth.root);
        out.writeByte(synth.scale);
        out.writeByte(synth.octave);
        for (int grid : synth.grids) out.writeByte(grid);
        out.writeByte(synth.octaves);
        for (int cell = 0; cell < RoutSynth.CELLS; cell++) {
            out.writeFloat(synth.cellX[cell]);
            out.writeFloat(synth.cellY[cell]);
            out.writeByte(synth.cellSize[cell]);
        }
        for (int[] strip : synth.mix) {
            for (int level : strip) out.writeByte(level);
        }
        out.writeByte(synth.muteMask);
        out.writeByte(synth.soloMask);
        for (int path = 0; path < synth.patches.length; path++) {
            RoutDrumPatch patch = synth.patches[path];
            out.writeBoolean(patch != null);
            if (patch == null) continue;
            out.writeUTF(synth.soundName(path));
            patch.write(out, attackCurves);
        }
        out.writeByte(synth.bankLevel);
        out.writeBoolean(synth.keyboard);
        for (int cell = RoutSynth.CELLS; cell < RoutSynth.LEGACY_FIELD_CELLS; cell++) {
            out.writeFloat(synth.cellX[cell]);
            out.writeFloat(synth.cellY[cell]);
            out.writeByte(synth.cellSize[cell]);
        }
    }

    private static void readSite(DataInputStream in, RoutSynth synth, int cell) throws IOException {
        synth.cellX[cell] = bounded(in.readFloat(), RoutSynth.DEFAULT_SITE, 1);
        synth.cellY[cell] = bounded(in.readFloat(), RoutSynth.DEFAULT_SITE, 1);
        synth.cellSize[cell] = bounded(in.readByte(), -100, 100);
    }

    private static RoutSynth readSynth(DataInputStream in, int version) throws IOException {
        if (!in.readBoolean()) return null;
        RoutSynth synth = new RoutSynth();
        synth.enabled = in.readBoolean();
        synth.output = readNoteOutput(in);
        synth.root = bounded(in.readUnsignedByte(), 0, RoutSynth.ROOTS.length - 1);
        synth.scale = bounded(in.readUnsignedByte(), 0, RoutSynth.SCALES.length - 1);
        synth.octave = bounded(in.readUnsignedByte(), 0, 8 - RoutSynth.MIN_OCTAVES);
        if (version >= SYNTH_TIMING_VERSION) {
            for (int i = 0; i < synth.grids.length; i++) synth.grids[i] = readGrid(in);
        }
        synth.octaves = version >= SYNTH_CELLS_VERSION
                ? bounded(in.readUnsignedByte(), RoutSynth.MIN_OCTAVES, RoutSynth.MAX_OCTAVES)
                : RoutSynth.MIN_OCTAVES;
        synth.octave = bounded(synth.octave, 0, synth.maxOctave());
        if (version >= SYNTH_CELLS_VERSION) {
            for (int cell = 0; cell < RoutSynth.CELLS; cell++) {
                synth.cellX[cell] = bounded(in.readFloat(), RoutSynth.DEFAULT_SITE, 1);
                synth.cellY[cell] = bounded(in.readFloat(), RoutSynth.DEFAULT_SITE, 1);
                synth.cellSize[cell] = bounded(in.readByte(), -100, 100);
            }
            for (int path = 0; path < synth.mix.length; path++) {
                for (RoutSynth.Mix parameter : RoutSynth.MIX) {
                    int min = parameter == RoutSynth.Mix.PAN ? -100 : 0;
                    synth.setMix(path, parameter, bounded(in.readByte(), min, 100));
                }
            }
        }
        if (version >= SYNTH_PATCH_VERSION) {
            int mask = (1 << GestureEngine.LANES) - 1;
            synth.muteMask = bounded(in.readUnsignedByte(), 0, mask);
            synth.soloMask = bounded(in.readUnsignedByte(), 0, mask);
            for (int path = 0; path < synth.patches.length; path++) {
                if (!in.readBoolean()) continue;
                String name = in.readUTF();
                RoutDrumPatch patch = RoutDrumPatch.read(in, true, true, true, version >= ATTACK_CURVE_VERSION);
                if (name.trim().isEmpty() || name.length() > RoutDrumPresets.MAX_NAME
                        || patch.engine.pages == null || patch.sound >= RoutSynthPresets.CATEGORIES.length) {
                    throw new IOException("Invalid SYNTH patch");
                }
                synth.patches[path] = patch;
                synth.soundNames[path] = name;
            }
        }
        if (version >= SYNTH_KEYS_VERSION) {
            synth.bankLevel = bounded(in.readUnsignedByte(), 0, 100);
            synth.keyboard = in.readBoolean();
        }
        if (version >= FULL_FIELD_VERSION) {
            for (int cell = RoutSynth.CELLS; cell < RoutSynth.LEGACY_FIELD_CELLS; cell++) {
                readSite(in, synth, cell);
            }
        } else {
            // Older pitch sites were relative to one of two inset rectangles.
            int leftOctaves = (synth.octaves + 1) / 2;
            for (int cell = 0; cell < RoutSynth.CELLS; cell++) {
                if (synth.cellX[cell] < 0 || synth.cellY[cell] < 0) continue;
                synth.cellX[cell] = (cell / 12 < leftOctaves ? .08f : .55f) + .37f * synth.cellX[cell];
                synth.cellY[cell] = .085f + .83f * synth.cellY[cell];
            }
        }
        synth.updateMix();
        return synth;
    }

    private static RoutMidiNotes.Output readNoteOutput(DataInputStream in) throws IOException {
        RoutMidiNotes.Output[] values = RoutMidiNotes.Output.values();
        return values[bounded(in.readUnsignedByte(), 0, values.length - 1)];
    }

    private static int readGrid(DataInputStream in) throws IOException {
        return bounded(in.readUnsignedByte(), 0, RoutPercussion.GRIDS.length - 1);
    }

    private static void writeGroupMotion(DataOutputStream out, GestureGroupMotion.State motion)
            throws IOException {
        out.writeBoolean(motion != null);
        if (motion == null) return;
        out.writeFloat(motion.pivotX);
        out.writeFloat(motion.pivotY);
        writeControls(out, motion.translation);
        writeControls(out, motion.shape);
    }

    private static GestureGroupMotion.State readGroupMotion(DataInputStream in, int version)
            throws IOException {
        if (!in.readBoolean()) return null;
        float x = bounded(in.readFloat(), 0, 1), y = bounded(in.readFloat(), 0, 1);
        GestureAutomation.Take translation = readControls(in, version);
        GestureAutomation.Take shape = readControls(in, version);
        if (translation == null || shape == null || translation.duration != shape.duration
                || translation.playing != shape.playing || translation.speed != shape.speed
                || translation.direction != shape.direction) {
            throw new IOException("Invalid group motion");
        }
        return new GestureGroupMotion.State(x, y, translation, shape);
    }

    private static void writePlacement(DataOutputStream out, GestureEngine.Placement p) throws IOException {
        out.writeFloat(p.dx);
        out.writeFloat(p.dy);
        out.writeFloat(p.scale);
        out.writeFloat(p.angle);
        out.writeFloat(p.zGain);
        out.writeFloat(p.zLow);
        out.writeFloat(p.zHigh);
    }

    private static GestureEngine.Placement readPlacement(DataInputStream in, int version)
            throws IOException {
        float dx = bounded(in.readFloat(), -2, 2), dy = bounded(in.readFloat(), -2, 2);
        float scale = bounded(in.readFloat(), .125f, 4), angle = bounded(in.readFloat(), -4, 4);
        float gain = bounded(in.readFloat(), 0, 4);
        float low = 0, high = 1;
        if (version >= 7) {
            low = bounded(in.readFloat(), 0, .999f);
            high = bounded(in.readFloat(), low + .001f, 1);
        }
        return new GestureEngine.Placement(dx, dy, scale, angle, gain, low, high);
    }

    private static void writeControls(DataOutputStream out, GestureAutomation.Take take)
            throws IOException {
        out.writeBoolean(take != null);
        if (take == null) return;
        out.writeBoolean(take.playing);
        out.writeFloat(take.speed);
        out.writeByte(take.direction.ordinal());
        out.writeInt(take.duration);
        out.writeInt(take.points.size());
        for (GestureAutomation.Point point : take.points) {
            out.writeInt(point.time);
            out.writeFloat(point.first);
            out.writeFloat(point.second);
        }
    }

    private static GestureAutomation.Take readControls(DataInputStream in, int version) throws IOException {
        if (!in.readBoolean()) return null;
        boolean playing = in.readBoolean();
        float speed = version >= 8 ? bounded(in.readFloat(), .25f, 4) : 1;
        GestureEngine.Direction direction = GestureEngine.Direction.FORWARD;
        if (version >= 9) {
            GestureEngine.Direction[] directions = GestureEngine.Direction.values();
            direction = directions[bounded(in.readUnsignedByte(), 0, directions.length - 1)];
        }
        int duration = bounded(in.readInt(), GestureAutomation.MIN_MS, GestureAutomation.MAX_MS);
        int lastPhase = version >= 3 ? duration + GestureAutomation.SEAM_MS - 1 : duration;
        int count = bounded(in.readInt(), 2, lastPhase + 1);
        ArrayList<GestureAutomation.Point> points = new ArrayList<>(count);
        int lastTime = -1;
        for (int i = 0; i < count; i++) {
            int time = bounded(in.readInt(), lastTime + 1, i == 0 ? 0 : lastPhase);
            points.add(new GestureAutomation.Point(time, bounded(in.readFloat(), -4, 4),
                    bounded(in.readFloat(), -1_000_000, 1_000_000)));
            lastTime = time;
        }
        if (lastTime < duration) throw new IOException("Invalid control loop duration");
        return new GestureAutomation.Take(points, duration, playing, speed, direction);
    }

    private static int bounded(int value, int min, int max) throws IOException {
        if (value < min || value > max) throw new IOException("Invalid scene value");
        return value;
    }

    private static float bounded(float value, float min, float max) throws IOException {
        if (!(value >= min && value <= max)) throw new IOException("Invalid scene value");
        return value;
    }
}
