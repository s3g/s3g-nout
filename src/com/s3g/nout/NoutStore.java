package com.s3g.nout;

import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/** WAVs are shared by immutable ID. Projects store settings and IDs in one atomic snapshot. */
final class NoutStore {
    static final String ACTIVE = "activeProject", MIGRATED = "libraryMigrated";
    private static final Pattern FILE_ID = Pattern.compile("[a-z0-9-]{1,48}");

    static final class SampleInUse extends IOException {
        SampleInUse(String message) { super(message); }
    }

    static final class Entry {
        final String id, name;
        final int frames, rate, channels;
        final boolean match;

        Entry(String id, String name, int frames, int rate, int channels, boolean match) {
            this.id = id;
            this.name = name;
            this.frames = frames;
            this.rate = rate;
            this.channels = channels;
            this.match = match;
        }
    }

    static final class Project {
        final String id, name;
        final Map<String, Object> values;

        Project(String id, String name, Map<String, Object> values) {
            this.id = id;
            this.name = name;
            this.values = values;
        }
    }

    private final File root, library, projects;

    NoutStore(File root) {
        this.root = root;
        library = new File(root, "library");
        projects = new File(root, "projects");
    }

    static String newId() { return UUID.randomUUID().toString(); }

    static String ringKey(int slot) { return "sample" + slot; }

    static Map<String, Object> snapshot(Map<String, ?> preferences) {
        Map<String, Object> values = new HashMap<>(preferences);
        values.remove(ACTIVE);
        values.remove(MIGRATED);
        return values;
    }

    void addSample(String id, String name, NoutWave.Sample sample, boolean match) throws IOException {
        Entry entry = new Entry(id, name, sample.frames, sample.rate, sample.channels, match);
        AtomicFile audio = waveFile(id);
        write(audio, output -> NoutWave.write(sample, output));
        try {
            saveEntry(entry);
        } catch (IOException failure) {
            audio.delete();
            throw failure;
        }
    }

    boolean hasSample(String id) throws IOException { return file(library, id, ".json").exists(); }

    Entry sample(String id) throws IOException {
        JSONObject json = read(file(library, id, ".json"));
        try {
            return new Entry(id, json.getString("name"), json.getInt("frames"), json.getInt("rate"),
                    json.getInt("channels"), json.optBoolean("match"));
        } catch (JSONException invalid) {
            throw new IOException("Invalid library entry", invalid);
        }
    }

    NoutWave.Sample loadWave(String id) throws IOException {
        try (InputStream input = waveFile(id).openRead()) {
            return NoutWave.read(input);
        }
    }

    NoutWave.Sample loadLegacy(int slot) throws IOException {
        try (InputStream input = new AtomicFile(new File(root, "ring-" + slot + ".wav")).openRead()) {
            return NoutWave.read(input);
        }
    }

    File previewFile(String id) throws IOException { return waveFile(id).getBaseFile(); }

    synchronized List<Entry> library() throws IOException {
        List<Entry> entries = new ArrayList<>();
        for (String id : ids(library)) entries.add(sample(id));
        entries.sort(Comparator.comparing(entry -> entry.name, String.CASE_INSENSITIVE_ORDER));
        return entries;
    }

    synchronized void rename(String id, String name) throws IOException {
        Entry entry = sample(id);
        saveEntry(new Entry(entry.id, name, entry.frames, entry.rate, entry.channels, entry.match));
    }

    synchronized void removeSample(String id, Map<String, Object> draft) throws IOException {
        File entry = file(library, id, ".json");
        if (!entry.isFile()) throw new FileNotFoundException("Sample not found");
        if (usesSample(draft, id)) throw new SampleInUse("This sample is assigned to a ring in the current draft.");
        for (String project : ids(projects)) {
            Project item = project(project);
            if (usesSample(item.values, id)) throw new SampleInUse("This sample is used by " + item.name + ".");
        }
        delete(entry);
        waveFile(id).delete();
    }

    private static boolean usesSample(Map<String, Object> values, String id) {
        for (int slot = 0; slot < NoutEngine.COUNT; slot++) {
            if (id.equals(values.get(ringKey(slot)))) return true;
        }
        return false;
    }

    private void saveEntry(Entry entry) throws IOException {
        try {
            JSONObject json = new JSONObject().put("name", entry.name).put("frames", entry.frames)
                    .put("rate", entry.rate).put("channels", entry.channels).put("match", entry.match);
            writeJson(file(library, entry.id, ".json"), json);
        } catch (JSONException invalid) {
            throw new IOException("Invalid library entry", invalid);
        }
    }

    List<Project> projects() throws IOException {
        List<Project> entries = new ArrayList<>();
        for (String id : ids(projects)) {
            JSONObject json = read(file(projects, id, ".json"));
            entries.add(new Project(id, json.optString("name", "Untitled"), null));
        }
        entries.sort(Comparator.comparing(entry -> entry.name, String.CASE_INSENSITIVE_ORDER));
        return entries;
    }

    Project project(String id) throws IOException {
        JSONObject json = read(file(projects, id, ".json"));
        try {
            if (json.getInt("version") != 1) throw new IOException("Unsupported project format");
            JSONObject settings = json.getJSONObject("settings");
            JSONObject floats = json.getJSONObject("floats");
            Map<String, Object> values = new HashMap<>();
            for (Iterator<String> keys = settings.keys(); keys.hasNext();) {
                String key = keys.next();
                values.put(key, settings.get(key));
            }
            for (Iterator<String> keys = floats.keys(); keys.hasNext();) {
                String key = keys.next();
                values.put(key, (float) floats.getDouble(key));
            }
            return new Project(id, json.getString("name"), values);
        } catch (JSONException invalid) {
            throw new IOException("Invalid project file", invalid);
        }
    }

    void save(Project project) throws IOException {
        try {
            JSONObject settings = new JSONObject(), floats = new JSONObject();
            for (Map.Entry<String, Object> entry : project.values.entrySet()) {
                if (entry.getValue() instanceof Float) floats.put(entry.getKey(), ((Float) entry.getValue()).doubleValue());
                else settings.put(entry.getKey(), entry.getValue());
            }
            writeJson(file(projects, project.id, ".json"), new JSONObject().put("version", 1)
                    .put("name", project.name).put("settings", settings).put("floats", floats));
        } catch (JSONException invalid) {
            throw new IOException("Invalid project settings", invalid);
        }
    }

    void removeProject(String id) throws IOException { delete(file(projects, id, ".json")); }

    private AtomicFile waveFile(String id) throws IOException { return new AtomicFile(file(library, id, ".wav")); }

    static boolean validId(String id) { return id != null && FILE_ID.matcher(id).matches(); }

    private static File file(File directory, String id, String suffix) throws IOException {
        if (!validId(id)) throw new IOException("Invalid file ID");
        return new File(directory, id + suffix);
    }

    private static List<String> ids(File directory) throws IOException {
        List<String> result = new ArrayList<>();
        if (!directory.exists()) return result;
        File[] files = directory.listFiles((ignored, name) -> name.endsWith(".json"));
        if (files == null) throw new IOException("Could not list project or library files");
        for (File file : files) {
            String name = file.getName();
            result.add(name.substring(0, name.length() - 5));
        }
        return result;
    }

    private static JSONObject read(File file) throws IOException {
        try {
            return new JSONObject(new String(new AtomicFile(file).readFully(), StandardCharsets.UTF_8));
        } catch (JSONException invalid) {
            throw new IOException("Invalid NOUT file", invalid);
        }
    }

    private static void writeJson(File file, JSONObject json) throws IOException {
        write(new AtomicFile(file), output -> output.write(json.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static void delete(File file) throws IOException {
        new AtomicFile(file).delete();
        if (file.exists()) throw new IOException("Could not delete " + file.getName());
    }

    private interface Write { void run(FileOutputStream output) throws IOException; }

    private static void write(AtomicFile file, Write writer) throws IOException {
        FileOutputStream output = file.startWrite();
        try {
            writer.run(output);
            file.finishWrite(output);
        } catch (IOException | RuntimeException failure) {
            file.failWrite(output);
            throw failure;
        }
    }
}
