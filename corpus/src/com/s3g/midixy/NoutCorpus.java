package com.s3g.midixy;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** An immutable stereo corpus produced off the audio thread using Thru Material analysis. */
final class NoutCorpus {
    static final int ZONES = 128, RATE = 48_000, SPECTRAL_FRAMES = 512;
    static final String[] SORT = {"TIMBRE", "LEVEL", "LENGTH", "SOURCE", "SIMILARITY"};
    private static final int MAX_FILES = 32;
    static final long SOURCE_BYTES = 52_000_000;

    static { System.loadLibrary("nout_material"); }
    private static native Object[] analyse(String[] files, int sort, int cells, int single,
                                           int perFile, int total, int rests, boolean legacy, boolean requireAll, boolean regions) throws IOException;

    static final int MARKERS = 4;
    final short[] pcm, spectra;
    final int[] landmarks;
    final SlabPeriodMap[] periods;
    final java.nio.ByteBuffer frames, residual;
    private final float[] traits;
    private final int[] energyOrder, cellForFragment;
    final int[] index;
    final int count, cells;
    private final int playable;
    final boolean legacy, fixedEdgeRests, transformed;

    private NoutCorpus(Object[] pack, NoutAnalysis settings) {
        this(pack, settings.legacy, settings.rests < 0, false);
    }

    NoutCorpus(Object[] pack, boolean legacy, boolean edgeRests, boolean transformed) {
        this.legacy = legacy;
        this.fixedEdgeRests = edgeRests;
        this.transformed = transformed;
        pcm = (short[]) pack[0];
        index = (int[]) pack[1];
        count = index[0];
        cells = index[1];
        traits = (float[]) pack[2];
        spectra = (short[]) pack[3];
        cellForFragment = new int[count];
        java.util.Arrays.fill(cellForFragment, -1);
        for (int cell = 0; cell < cells; cell++) if (populated(cell)) cellForFragment[neighbor(cell, 0)] = cell;
        int occupied = 0;
        for (int cell = 0; cell < cells; cell++) if (populated(cell)) occupied++;
        playable = occupied;
        landmarks = new int[count * 2 * MARKERS];
        residual = java.nio.ByteBuffer.allocateDirect(Math.multiplyExact(pcm.length, 2));
        frames = NoutSpectral.prepare(this);
        periods = new SlabPeriodMap[count];
        for (int i=0;i<count;i++) periods[i]=new SlabPeriodMap(pcm,start(i),length(i));
        Integer[] order = new Integer[count];
        for (int fragment = 0; fragment < count; fragment++) order[fragment] = fragment;
        java.util.Arrays.sort(order, java.util.Comparator.comparingDouble(fragment -> traits[fragment * 5 + 2]));
        energyOrder = new int[count];
        for (int rank = 0; rank < count; rank++) energyOrder[rank] = order[rank];
    }

    int landmarkOrigin(int fragment, boolean body, int source, int length, int available, double phase, boolean reverse) {
        int first = (fragment*2 + (body ? 1 : 0))*MARKERS;
        int skip = source-start(fragment), count = 0;
        int fallback = (int)(available*phase), nearest = Integer.MAX_VALUE;
        for (int i=0;i<MARKERS && landmarks[first+i]>=0;i++) {
            int pos = landmarks[first+i]-skip;
            if (reverse) pos=length-1-pos;
            if (pos>=0 && pos<=available) count++;
            else {
                int clipped=Math.max(0,Math.min(available,pos)), gap=Math.abs(pos-clipped);
                if (gap<nearest) { nearest=gap; fallback=clipped; }
            }
        }
        int pick=Math.min(count-1,(int)(phase*count));
        for (int i=0;i<MARKERS && landmarks[first+i]>=0;i++) {
            int pos = landmarks[first+i]-skip;
            if (reverse) pos=length-1-pos;
            if (pos>=0 && pos<=available && pick--==0) return pos;
        }
        return fallback;
    }

    int anchorCell(int fragment) { return cellForFragment[fragment]; }
    int playableCells() { return playable; }
    int energyOrdered(int event) { return energyOrder[Math.floorMod(event, count)]; }

    int start(int fragment) { return index[2 + fragment * 2]; }
    int length(int fragment) { return index[3 + fragment * 2]; }
    int neighbor(int cell, int rank) { return index[2 + count * (2 + cell) + rank]; }
    boolean populated(int cell) { return cell >= 0 && cell < cells && neighbor(cell, 0) >= 0; }

    float trait(int cell, int descriptor) { return traits[neighbor(cell, 0) * 5 + descriptor]; }

    float height(int cell, int sort) {
        return !populated(cell) ? 0 : .12f + .72f * trait(cell, sort == 0 || sort == 4 ? 0 : sort + 1);
    }

    int shade(int cell, int sort, boolean spectral) {
        if (!populated(cell)) return 0xff171d20;
        float t = trait(cell, sort == 0 || sort == 4 ? 0 : sort + 1);
        float noise = sort == 0 || sort == 4 ? trait(cell, 1) : .4f;
        if (spectral) return 0xff000000 | Math.round(39 + 55 * t + 12 * noise) << 16
                | Math.round(32 + 33 * t) << 8 | Math.round(61 + 61 * t + 10 * noise);
        return 0xff000000 | Math.round(26 + 39 * t + 16 * noise) << 16
                | Math.round(36 + 55 * t - 9 * noise) << 8 | Math.round(35 + 42 * t + 13 * noise);
    }

    static final class Source {
        final String id, name;
        final NoutCorpus corpus;
        Source(String id, String name, NoutCorpus corpus) {
            this.id = id;
            this.name = name;
            this.corpus = corpus;
        }
    }

    private static final class Document {
        final Uri uri;
        final String name;
        Document(Uri uri, String name) { this.uri = uri; this.name = name; }
    }

    static Source importSource(ContentResolver resolver, List<Uri> selection, boolean folder, File library,
                               int sort, NoutAnalysis settings)
            throws IOException {
        if (selection.isEmpty() || selection.size() > MAX_FILES)
            throw new IOException("Select between 1 and " + MAX_FILES + " WAVs");
        ArrayList<Document> documents = new ArrayList<>();
        String name = null;
        if (folder) {
            Uri uri = selection.get(0);
            String id = DocumentsContract.getTreeDocumentId(uri);
            Uri root = DocumentsContract.buildDocumentUriUsingTree(uri, id);
            name = name(resolver, root, "Sample folder");
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, id);
            try (Cursor cursor = resolver.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
                if (cursor != null) while (cursor.moveToNext()) {
                    String childName = cursor.getString(1);
                    if (!DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))
                            && childName != null && childName.toLowerCase(Locale.ROOT).endsWith(".wav")) {
                        documents.add(new Document(DocumentsContract.buildDocumentUriUsingTree(uri, cursor.getString(0)),
                                childName));
                    }
                }
            }
        } else {
            for (Uri uri : selection) documents.add(new Document(uri, name(resolver, uri, "Sample")));
        }
        if (documents.isEmpty()) throw new IOException("Choose a folder containing WAV files");
        documents.sort(Comparator.comparing((Document file) -> file.name).thenComparing(file -> file.uri.toString()));
        if (!folder) name = documents.size() == 1 ? documents.get(0).name
                : documents.size() + " WAVs · " + documents.get(0).name;
        String id = UUID.randomUUID().toString();
        File target = new File(library, id);
        if (!target.mkdirs()) throw new IOException("Could not create corpus folder");
        boolean committed = false;
        try {
            int copied = 0;
            for (Document file : documents) {
                if (copied == MAX_FILES) break;
                File copy = new File(target, String.format(Locale.ROOT, "%02d.wav", copied));
                try {
                    copy(resolver, file.uri, copy);
                    copied++;
                } catch (IOException error) {
                    if (!folder) throw new IOException(file.name + ": " + error.getMessage(), error);
                    Files.deleteIfExists(copy.toPath());
                }
            }
            NoutCorpus corpus = read(library, id, sort, settings, !folder && selection.size() > 1);
            committed = true;
            return new Source(id, name, corpus);
        } finally {
            if (!committed) {
                File[] files = target.listFiles();
                if (files != null) for (File file : files) file.delete();
                target.delete();
            }
        }
    }

    static NoutCorpus read(File library, String id, int sort, NoutAnalysis settings) throws IOException {
        return read(library, id, sort, settings, false);
    }

    private static NoutCorpus read(File library, String id, int sort, NoutAnalysis settings, boolean requireAll)
            throws IOException {
        if (!id.matches("[a-f0-9-]{36}")) throw new IOException("Invalid material ID");
        File directory = new File(library, id);
        File[] files = directory.listFiles((dir, name) -> name.matches("[0-9]{2}\\.wav"));
        if (files == null || files.length == 0) throw new IOException("Material files are missing");
        if (files.length == 1) {
            NoutCorpus rendered = NoutPlateFile.read(files[0]);
            if (rendered != null) return rendered;
        }
        java.util.Arrays.sort(files);
        String[] paths = new String[files.length];
        for (int i = 0; i < paths.length; i++) paths[i] = files[i].getAbsolutePath();
        String key = "freeze-headroom/" + sort + "/" + settings.key();
        File cached = new File(directory, "analysis-v1.bin");
        NoutCorpus reused = readCache(cached, key, settings);
        if (reused != null) return reused;
        Object[] pack = analyse(paths, sort, settings.cells, settings.single, settings.perFile, settings.total, settings.rests, settings.legacy, requireAll, settings.regions);
        if (pack == null) throw new IOException("No audible slices found in supported WAV files");
        NoutCorpus corpus = new NoutCorpus(pack, settings);
        corpus.writeCache(cached, key);
        return corpus;
    }

    private static NoutCorpus readCache(File file, String key, NoutAnalysis settings) {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file), 64 * 1024))) {
            if (!key.equals(in.readUTF())) return null;
            int count = in.readInt(), cells = in.readInt(), length = in.readInt();
            if (count < 1 || count > ZONES || cells < 1 || cells > ZONES
                    || length < 4 || length > ZONES * 4 * RATE) return null;
            int[] index = new int[2 + (2 + cells) * count];
            index[0] = count;
            index[1] = cells;
            for (int i = 2; i < index.length; i++) index[i] = in.readInt();
            for (int i = 0; i < count; i++) {
                int start = index[2 + i * 2], frames = index[3 + i * 2];
                if (start < 0 || frames < 2 || frames > length / 2 - start) return null;
            }
            for (int i = 2 + 2 * count; i < index.length; i++) {
                if (index[i] < -1 || index[i] >= count) return null;
            }
            float[] traits = new float[count * 5];
            for (int i = 0; i < traits.length; i++) {
                traits[i] = in.readFloat();
                if (!(traits[i] >= 0 && traits[i] <= 1)) return null;
            }
            short[] pcm = new short[length], spectra = new short[count * SPECTRAL_FRAMES * 2];
            readSamples(in, pcm);
            readSamples(in, spectra);
            return new NoutCorpus(new Object[]{pcm, index, traits, spectra}, settings);
        } catch (IOException badCache) { return null; }
    }

    private void writeCache(File destination, String key) {
        File staged = new File(destination.getParentFile(), destination.getName() + ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(staged), 64 * 1024))) {
                out.writeUTF(key);
                out.writeInt(count);
                out.writeInt(cells);
                out.writeInt(pcm.length);
                for (int i = 2; i < index.length; i++) out.writeInt(index[i]);
                for (float value : traits) out.writeFloat(value);
                writeSamples(out, pcm);
                writeSamples(out, spectra);
            }
            Files.move(staged.toPath(), destination.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException cacheUnavailable) {
            staged.delete();
        }
    }

    // Reuse the existing big-endian cache format and transfer long stereo regions in blocks.
    private static void readSamples(DataInputStream in, short[] samples) throws IOException {
        byte[] bytes = new byte[32768];
        java.nio.ShortBuffer view = java.nio.ByteBuffer.wrap(bytes).asShortBuffer();
        for (int offset = 0; offset < samples.length; offset += view.capacity()) {
            int count = Math.min(view.capacity(), samples.length - offset);
            in.readFully(bytes, 0, count * 2);
            view.position(0);
            view.get(samples, offset, count);
        }
    }

    private static void writeSamples(DataOutputStream out, short[] samples) throws IOException {
        byte[] bytes = new byte[32768];
        java.nio.ShortBuffer view = java.nio.ByteBuffer.wrap(bytes).asShortBuffer();
        for (int offset = 0; offset < samples.length; offset += view.capacity()) {
            int count = Math.min(view.capacity(), samples.length - offset);
            view.position(0);
            view.put(samples, offset, count);
            out.write(bytes, 0, count * 2);
        }
    }

    static String name(ContentResolver resolver, Uri uri, String fallback) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            return cursor != null && cursor.moveToFirst() && cursor.getString(0) != null
                    ? cursor.getString(0) : fallback;
        }
    }

    static void copy(ContentResolver resolver, Uri uri, File target) throws IOException {
        try (InputStream in = resolver.openInputStream(uri); FileOutputStream out = new FileOutputStream(target)) {
            if (in == null) throw new IOException("Cannot read selected file");
            byte[] block = new byte[32_768];
            long total = 0;
            for (int count; (count = in.read(block)) != -1;) {
                total += count;
                if (total > SOURCE_BYTES) throw new IOException("WAV is too large for the corpus importer");
                out.write(block, 0, count);
            }
        }
    }
}
