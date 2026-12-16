package com.s3g.midixy;

import android.util.AtomicFile;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Named scene storage and the versioned .routproject bundle. */
final class RoutSceneLibrary {
    static final String PROJECT_EXTENSION = ".noutproject";
    static final int MAX_NAME = 72;
    private static final String SCENE_EXTENSION = ".noutscene";
    private static final String CHAIN_EXTENSION = ".noutchain";
    private static final int PROJECT_MAGIC = 0x4e54504a; // NTPJ
    private static final int PROJECT_VERSION = 4;
    private static final long MAX_MATERIAL_BYTES = 2L * 1024 * 1024 * 1024;
    private static final int MAX_SOURCE_BYTES = 52_000_000;
    private static final int WORKING_MAGIC = 0x52545731; // RTW1
    private final File files, library;
    private boolean initialized;

    static final class Entry {
        final File file;
        final String name;

        Entry(File file, String name) {
            this.file = file;
            this.name = name;
        }

        @Override public String toString() { return name; }
    }

    static final class Project {
        final GestureScenes.Scene working;
        final GestureMidiMap midi;
        final boolean spatialMidi;
        final List<RoutModulation.Mapping> midiLearn;
        final int scenes, chains;

        Project(GestureScenes.Scene working, GestureMidiMap midi, boolean spatialMidi,
                List<RoutModulation.Mapping> midiLearn, int scenes, int chains) {
            this.midiLearn = midiLearn;
            this.working = working;
            this.midi = midi;
            this.spatialMidi = spatialMidi;
            this.scenes = scenes;
            this.chains = chains;
        }
    }

    RoutSceneLibrary(File files) {
        this.files = files;
        library = new File(files, "scenes");
    }

    static final class Working {
        final GestureScenes.Scene scene;
        final Entry entry;
        final int path, node;

        Working(GestureScenes.Scene scene, Entry entry, int path, int node) {
            this.scene = scene;
            this.entry = entry;
            this.path = path;
            this.node = node;
        }
    }

    Working readWorking() throws IOException {
        try (DataInputStream in = open(new File(files, "working-session.nout"))) {
            if (in.readInt() != WORKING_MAGIC) throw new IOException("Unsupported working session");
            String name = in.readUTF();
            int path = in.readByte(), node = in.readByte();
            Entry entry = null;
            if (!name.isEmpty() && new File(name).getName().equals(name) && name.endsWith(SCENE_EXTENSION)) {
                File file = new File(library, name);
                try (DataInputStream header = open(file)) {
                    entry = new Entry(file, validateName(header.readUTF()));
                } catch (IOException ignored) {
                    // The source scene may have been removed since this checkpoint.
                }
            }
            return new Working(GestureScenes.read(in), entry,
                    path >= 0 && path < GestureEngine.LANES ? path : -1,
                    node >= 0 && node < RoutPercussion.PADS ? node : -1);
        } catch (java.io.FileNotFoundException missing) {
            return null;
        }
    }

    void writeWorking(Working working) throws IOException {
        AtomicFile atomic = new AtomicFile(new File(files, "working-session.nout"));
        FileOutputStream stream = atomic.startWrite();
        try {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
            out.writeInt(WORKING_MAGIC);
            out.writeUTF(working.entry == null ? "" : working.entry.file.getName());
            out.writeByte(working.path);
            out.writeByte(working.node);
            GestureScenes.write(out, working.scene);
            out.flush();
            atomic.finishWrite(stream);
        } catch (IOException | RuntimeException error) {
            atomic.failWrite(stream);
            throw error;
        }
    }

    List<Entry> list() throws IOException {
        initialize();
        List<Entry> entries = new ArrayList<>();
        listDirectory(library, entries, SCENE_EXTENSION, true);
        entries.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name));
        return entries;
    }

    Entry save(String requested, GestureScenes.Scene scene) throws IOException {
        String name = availableName(validateName(requested), names(list(), null));
        Entry entry = new Entry(new File(library, UUID.randomUUID() + SCENE_EXTENSION), name);
        write(entry, scene);
        return entry;
    }

    void update(Entry entry, GestureScenes.Scene scene) throws IOException {
        write(entry, scene);
    }

    Entry rename(Entry entry, String requested) throws IOException {
        String name = availableName(validateName(requested), names(list(), entry.file));
        Entry renamed = new Entry(entry.file, name);
        write(renamed, read(entry));
        return renamed;
    }

    void delete(Entry entry) throws IOException {
        AtomicFile file = new AtomicFile(entry.file);
        file.delete();
        if (entry.file.exists() || new File(entry.file + ".bak").exists()) {
            throw new IOException("Could not delete the scene");
        }
    }

    GestureScenes.Scene read(Entry entry) throws IOException {
        try (DataInputStream in = open(entry.file)) {
            validateName(in.readUTF());
            return GestureScenes.read(in);
        }
    }

    List<Entry> listChains() throws IOException {
        initialize();
        List<Entry> entries = new ArrayList<>();
        listDirectory(library, entries, CHAIN_EXTENSION, true);
        Collections.sort(entries, (a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name));
        return entries;
    }

    Entry saveChain(Entry old, String requested, RoutSceneChain chain) throws IOException {
        File path = old == null ? new File(library, UUID.randomUUID() + CHAIN_EXTENSION) : old.file;
        String name = availableName(validateName(requested), names(listChains(), path));
        Entry entry = new Entry(path, name);
        writeChain(entry, chain);
        return entry;
    }

    RoutSceneChain readChain(Entry entry) throws IOException {
        try (DataInputStream in = open(entry.file)) {
            validateName(in.readUTF());
            return RoutSceneChain.read(in);
        }
    }

    Entry findScene(String fileName) throws IOException {
        for (Entry entry : list()) {
            if (entry.file.getName().equals(fileName)) return entry;
        }
        throw new IOException("Missing scene");
    }

    List<GestureScenes.Scene> prepareChain(RoutSceneChain chain) throws IOException {
        Map<String, Entry> available = new HashMap<>();
        for (Entry entry : list()) available.put(entry.file.getName(), entry);
        Map<String, GestureScenes.Scene> loaded = new HashMap<>();
        List<GestureScenes.Scene> result = new ArrayList<>(chain.steps.size());
        for (RoutSceneChain.Step step : chain.steps) {
            if (step.isRest()) { result.add(null); continue; }
            Entry entry = available.get(step.scene);
            if (entry == null) throw new IOException("Missing scene " + step.label);
            GestureScenes.Scene scene = loaded.get(step.scene);
            if (scene == null) {
                scene = read(entry);
                loaded.put(step.scene, scene);
            }
            result.add(scene);
        }
        return result;
    }

    void exportProject(File target, GestureScenes.Scene working, GestureMidiMap midi,
                       boolean spatialMidi, List<RoutModulation.Mapping> midiLearn) throws IOException {
        List<Entry> entries = list();
        List<Entry> chains = listChains();
        int version = PROJECT_VERSION;
        Set<String> materials = new java.util.TreeSet<>();
        collectMaterials(working, materials);
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(target)))) {
            DataOutputStream out = new DataOutputStream(zip);
            zip.putNextEntry(new ZipEntry("project.bin"));
            out.writeInt(PROJECT_MAGIC);
            out.writeInt(version);
            out.writeInt(entries.size());
            if (version >= 2) out.writeInt(chains.size());
            out.writeBoolean(midi.paired);
            out.writeBoolean(spatialMidi);
            for (int cc : midi.standardCopy()) out.writeByte(cc);
            if (version >= 3) RoutModulation.writeMappings(out, midiLearn, true);
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("working.rout"));
            GestureScenes.write(out, working);
            zip.closeEntry();
            for (int i = 0; i < entries.size(); i++) {
                Entry entry = entries.get(i);
                zip.putNextEntry(new ZipEntry(scenePath(i)));
                if (version >= 2) out.writeUTF(entry.file.getName());
                out.writeUTF(entry.name);
                GestureScenes.Scene scene = read(entry);
                collectMaterials(scene, materials);
                GestureScenes.write(out, scene);
                zip.closeEntry();
            }
            for (int i = 0; i < chains.size(); i++) {
                Entry entry = chains.get(i);
                zip.putNextEntry(new ZipEntry(chainPath(i)));
                out.writeUTF(entry.name);
                readChain(entry).write(out);
                zip.closeEntry();
            }
            long total = 0;
            for (String id : materials) {
                File[] source = new File(new File(files, "material"), id)
                        .listFiles((parent, name) -> name.matches("[0-9]{2}\\.wav"));
                if (source == null || source.length == 0) throw new IOException("Missing corpus audio");
                java.util.Arrays.sort(source);
                for (File file : source) {
                    long size = file.length();
                    total += size;
                    if (size > MAX_SOURCE_BYTES || total > MAX_MATERIAL_BYTES) throw new IOException("Project material is too large");
                    zip.putNextEntry(new ZipEntry("material/" + id + "/" + file.getName()));
                    java.nio.file.Files.copy(file.toPath(), zip);
                    zip.closeEntry();
                }
            }
        }
    }

    Project importProject(InputStream input) throws IOException {
        Set<String> used = names(list(), null);
        Set<String> usedChains = names(listChains(), null);
        String id = UUID.randomUUID().toString();
        File staging = new File(library, ".import-" + id);
        ensureDirectory(staging);
        File materialStage = new File(files, ".material-" + id);
        Project project;
        Set<String> materials = new HashSet<>();
        try {
            try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(input))) {
                DataInputStream in = new DataInputStream(zip);
                requireEntry(zip, "project.bin");
                if (in.readInt() != PROJECT_MAGIC) throw new IOException("Unsupported SLAB project format");
                int version = in.readInt();
                if (version < 1 || version > PROJECT_VERSION) throw new IOException("Unsupported SLAB project format");
                int count = in.readInt(), chainCount = version >= 2 ? in.readInt() : 0;
                if (count < 0 || count > 4096 || chainCount < 0 || chainCount > 4096) {
                    throw new IOException("Invalid project entry count");
                }
                boolean paired = in.readBoolean();
                boolean spatialMidi = in.readBoolean();
                int[] ccs = new int[GestureEngine.LANES * GestureMidiMap.SIGNALS];
                for (int i = 0; i < ccs.length; i++) ccs[i] = in.readByte();
                List<RoutModulation.Mapping> midiLearn = version >= 3 ? RoutModulation.readMappings(in, true)
                        : java.util.Collections.emptyList();
                if (in.read() != -1 || GestureMidiMap.validate(ccs) != null) {
                    throw new IOException("Invalid project MIDI settings");
                }
                requireEntry(zip, "working.rout");
                GestureScenes.Scene working = GestureScenes.read(in);
                collectMaterials(working, materials);
                Map<String, String> remap = new HashMap<>();
                for (int i = 0; i < count; i++) {
                    requireEntry(zip, scenePath(i));
                    String source = version >= 2 ? in.readUTF() : "";
                    String name = availableName(validateName(in.readUTF()), used);
                    GestureScenes.Scene scene = GestureScenes.read(in);
                    collectMaterials(scene, materials);
                    String target = UUID.randomUUID() + SCENE_EXTENSION;
                    if (version >= 2 && remap.put(source, target) != null) {
                        throw new IOException("Duplicate scene identifier");
                    }
                    write(new Entry(new File(staging, target), name), scene);
                }
                for (int i = 0; i < chainCount; i++) {
                    requireEntry(zip, chainPath(i));
                    String name = availableName(validateName(in.readUTF()), usedChains);
                    RoutSceneChain chain = RoutSceneChain.read(in).remap(remap);
                    writeChain(new Entry(new File(staging, UUID.randomUUID() + CHAIN_EXTENSION), name), chain);
                }
                restoreMaterial(zip, materialStage, materials);
                project = new Project(working, new GestureMidiMap(paired, ccs), spatialMidi, midiLearn, count, chainCount);
            }

            File destination = new File(files, "material");
            if (!materials.isEmpty()) {
                ensureDirectory(destination);
                for (String corpus : materials) {
                    File existing = new File(destination, corpus);
                    File prepared = new File(materialStage, corpus);
                    if (!existing.exists() && !prepared.renameTo(existing)) throw new IOException("Cannot restore corpus");
                }
            }
            // All entries and their ZIP checksums are read before exposing the imported library.
            if ((project.scenes > 0 || project.chains > 0) && !staging.renameTo(new File(library, "import-" + id))) {
                throw new IOException("Could not add the restored scenes");
            }
        } finally {
            discardStaging(staging);
            File[] staged = materialStage.listFiles();
            if (staged != null) for (File directory : staged) discardStaging(directory);
            materialStage.delete();
        }
        return project;
    }

    private static void collectMaterials(GestureScenes.Scene scene, Set<String> ids) throws IOException {
        for (int bank = 0; bank < GestureEngine.MIDI_BANKS; bank++) {
            GestureScenes.Scene state = scene.bank(bank);
            if (state == null || state.synth == null || state.synth.materialId.isEmpty()) continue;
            String id = state.synth.materialId;
            if (!id.matches("[a-f0-9-]{36}")) throw new IOException("Invalid corpus ID");
            ids.add(id);
        }
    }

    private static void restoreMaterial(ZipInputStream zip, File stage, Set<String> ids) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        Set<String> supplied = new HashSet<>(), entries = new HashSet<>();
        for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
            String name = entry.getName();
            String[] parts = name.split("/", -1);
            if (entry.isDirectory() || parts.length != 3 || !parts[0].equals("material")
                    || !ids.contains(parts[1]) || !parts[2].matches("[0-9]{2}\\.wav")
                    || !entries.add(name)) throw new IOException("Invalid corpus entry");
            supplied.add(parts[1]);
            File directory = new File(stage, parts[1]);
            ensureDirectory(directory);
            try (FileOutputStream out = new FileOutputStream(new File(directory, parts[2]))) {
                long size = 0;
                for (int count; (count = zip.read(buffer)) != -1;) {
                    size += count;
                    total += count;
                    if (size > MAX_SOURCE_BYTES || total > MAX_MATERIAL_BYTES) throw new IOException("Project material is too large");
                    out.write(buffer, 0, count);
                }
                if (size < 44) throw new IOException("Incomplete corpus sample");
            }
        }
        if (!supplied.equals(ids)) throw new IOException("Project is missing corpus audio");
    }

    private void initialize() throws IOException {
        if (initialized) return;
        ensureDirectory(library);
        File[] children = library.listFiles();
        if (children == null) throw new IOException("Cannot open the scene library");
        for (File child : children) {
            if (child.isDirectory() && child.getName().startsWith(".import-")) discardStaging(child);
        }
        for (int i = 0; i < 4; i++) {
            File old = new File(files, "rout-scene-" + i + ".bin");
            File marker = new File(library, ".migrated-" + i);
            if (marker.exists() || (!old.exists() && !new File(old + ".bak").exists())) continue;
            GestureScenes.Scene scene;
            try (DataInputStream in = open(old)) {
                scene = GestureScenes.read(in);
            } catch (IOException error) {
                Log.w("S3GNOUT", "Unreadable legacy scene " + (i + 1), error);
                continue;
            }
            File destination = new File(library, "legacy-" + i + SCENE_EXTENSION);
            if (!destination.exists() && !new File(destination + ".bak").exists()) {
                write(new Entry(destination, "Scene " + (i + 1)), scene);
            }
            if (!marker.createNewFile() && !marker.exists()) throw new IOException("Could not mark scene migration");
        }
        initialized = true;
    }

    private static void listDirectory(File directory, List<Entry> entries, String extension, boolean includeImports)
            throws IOException {
        File[] files = directory.listFiles();
        if (files == null) throw new IOException("Cannot list scenes");
        Set<File> found = new HashSet<>();
        for (File file : files) {
            String name = file.getName();
            if (file.isDirectory()) {
                if (includeImports && name.startsWith("import-")) listDirectory(file, entries, extension, false);
                continue;
            }
            if (name.endsWith(extension + ".bak")) {
                file = new File(directory, name.substring(0, name.length() - 4));
            } else if (!name.endsWith(extension)) {
                continue;
            }
            if (found.add(file)) {
                try (DataInputStream in = open(file)) {
                    entries.add(new Entry(file, validateName(in.readUTF())));
                } catch (IOException badHeader) {
                    Log.w("S3GNOUT", "Unreadable scene name", badHeader);
                    entries.add(new Entry(file, "Unreadable scene " + file.getName()));
                }
            }
        }
    }

    private static DataInputStream open(File file) throws IOException {
        FileInputStream input = new AtomicFile(file).openRead();
        return new DataInputStream(new BufferedInputStream(input));
    }

    private static void write(Entry entry, GestureScenes.Scene scene) throws IOException {
        AtomicFile atomic = new AtomicFile(entry.file);
        FileOutputStream stream = atomic.startWrite();
        try {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
            out.writeUTF(entry.name);
            GestureScenes.write(out, scene);
            out.flush();
            atomic.finishWrite(stream);
        } catch (IOException | RuntimeException error) {
            atomic.failWrite(stream);
            throw error;
        }
    }

    private static void writeChain(Entry entry, RoutSceneChain chain) throws IOException {
        AtomicFile atomic = new AtomicFile(entry.file);
        FileOutputStream stream = atomic.startWrite();
        try {
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
            out.writeUTF(entry.name);
            chain.write(out);
            out.flush();
            atomic.finishWrite(stream);
        } catch (IOException | RuntimeException error) {
            atomic.failWrite(stream);
            throw error;
        }
    }

    private static String chainPath(int index) { return "chains/" + index + ".rout"; }

    private static void ensureDirectory(File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create scene storage");
    }

    private static void discardStaging(File directory) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File file : files) file.delete();
        directory.delete();
    }

    private static void requireEntry(ZipInputStream zip, String name) throws IOException {
        ZipEntry entry = zip.getNextEntry();
        if (entry == null || entry.isDirectory() || !name.equals(entry.getName())) {
            throw new IOException("Incomplete or invalid SLAB project");
        }
    }

    private static String scenePath(int index) {
        return "scenes/" + (index + 1) + SCENE_EXTENSION;
    }

    private static String validateName(String name) throws IOException {
        String clean = name.trim();
        if (clean.isEmpty() || clean.length() > MAX_NAME) throw new IOException("Enter a scene name");
        for (int i = 0; i < clean.length(); i++) {
            if (Character.isISOControl(clean.charAt(i))) throw new IOException("Invalid scene name");
        }
        return clean;
    }

    private static Set<String> names(List<Entry> entries, File except) {
        Set<String> result = new HashSet<>();
        for (Entry entry : entries) {
            if (!entry.file.equals(except)) result.add(entry.name.toLowerCase(Locale.ROOT));
        }
        return result;
    }

    private static String availableName(String name, Set<String> used) {
        String candidate = name;
        for (int copy = 2; !used.add(candidate.toLowerCase(Locale.ROOT)); copy++) {
            String suffix = " (" + copy + ")";
            int end = Math.min(name.length(), MAX_NAME - suffix.length());
            if (end < name.length() && Character.isHighSurrogate(name.charAt(end - 1))) end--;
            candidate = name.substring(0, end) + suffix;
        }
        return candidate;
    }
}
