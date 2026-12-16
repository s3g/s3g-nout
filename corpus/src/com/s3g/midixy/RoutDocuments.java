package com.s3g.midixy;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME;
import static android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID;
import static android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE;
import static android.provider.DocumentsContract.Document.COLUMN_SIZE;
import static android.provider.DocumentsContract.Document.MIME_TYPE_DIR;

/** Backup destination in the Documents tree granted through Android Files. */
final class RoutDocuments {
    static final String NAME = "s3g SLAB";
    static final String SAMPLES = "Samples";
    private static final String RECORDINGS = "Recordings";
    static final Uri DOCUMENTS = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents", "primary:Documents");

    private final ContentResolver resolver;
    final Uri root;

    private RoutDocuments(ContentResolver resolver, Uri root) {
        this.resolver = resolver;
        this.root = root;
    }

    static RoutDocuments open(ContentResolver resolver, Uri tree) throws IOException {
        String id = DocumentsContract.getTreeDocumentId(tree);
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, id);
        try (Cursor details = resolver.query(parent, new String[] {COLUMN_DISPLAY_NAME, COLUMN_MIME_TYPE},
                null, null, null)) {
            if (details == null || !details.moveToFirst() || !MIME_TYPE_DIR.equals(details.getString(1))) {
                throw new IOException("The selected folder is unavailable");
            }
            if (NAME.equals(details.getString(0)) || "s3g NOUT".equals(details.getString(0))) return new RoutDocuments(resolver, parent);
        }
        RoutDocuments parentFolder = new RoutDocuments(resolver, parent);
        Uri existing = parentFolder.directory(NAME, false);
        if (existing == null) existing = parentFolder.directory("s3g NOUT", false);
        return new RoutDocuments(resolver, existing != null ? existing : parentFolder.directory(NAME, true));
    }

    private Uri directory(String name, boolean create) throws IOException {
        return directory(root, name, create);
    }

    private Uri directory(Uri parent, String name, boolean create) throws IOException {
        try (Cursor entries = children(parent)) {
            while (entries.moveToNext()) {
                if (name.equals(entries.getString(1)) && MIME_TYPE_DIR.equals(entries.getString(2))) {
                    return child(entries.getString(0));
                }
            }
        }
        if (!create) return null;
        Uri folder = DocumentsContract.createDocument(resolver, parent, MIME_TYPE_DIR, name);
        if (folder == null) throw new IOException("Cannot create " + name);
        return child(DocumentsContract.getDocumentId(folder));
    }

    static final class Entry {
        final Uri uri;
        final String name;
        final long bytes;

        Entry(Uri uri, String name, long bytes) {
            this.uri = uri;
            this.name = name;
            this.bytes = bytes;
        }
    }

    private Cursor children(Uri parent) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(root,
                DocumentsContract.getDocumentId(parent));
        Cursor cursor = resolver.query(children, new String[] {
                COLUMN_DOCUMENT_ID, COLUMN_DISPLAY_NAME, COLUMN_MIME_TYPE, COLUMN_SIZE
        }, null, null, null);
        if (cursor == null) throw new IOException("Cannot read the SLAB folder");
        return cursor;
    }

    private Uri child(String document) {
        return DocumentsContract.buildDocumentUriUsingTree(root, document);
    }

    List<Entry> list(boolean videos) throws IOException {
        Uri location = videos ? directory(RECORDINGS, false) : root;
        List<Entry> files = new ArrayList<>();
        if (location == null) return files;
        try (Cursor entries = children(location)) {
            while (entries.moveToNext()) {
                String name = entries.getString(1);
                if (name == null || MIME_TYPE_DIR.equals(entries.getString(2))
                        || !RoutWebShare.validName(name) || videos != RoutWebShare.isRecording(name)) continue;
                files.add(new Entry(child(entries.getString(0)), name, entries.isNull(3) ? -1 : entries.getLong(3)));
            }
        }
        files.sort((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name));
        return files;
    }

    void writeBackup(File source, String name) throws IOException {
        try (FileInputStream input = new FileInputStream(source)) {
            receive(name, source.length(), input, false);
        }
    }

    Uri samples() throws IOException { return directory(SAMPLES, true); }

    String receiveSample(String name, String folder, long length, InputStream input) throws IOException {
        Uri destination = samples();
        if (!folder.isEmpty()) {
            for (String component : folder.split("/")) destination = directory(destination, component, true);
        }
        String saved = receive(name, length, input, destination, "audio/wav");
        return SAMPLES + "/" + (folder.isEmpty() ? "" : folder + "/") + saved;
    }

    String receive(String name, long length, InputStream input, boolean recording) throws IOException {
        Uri destination = recording ? directory(RECORDINGS, true) : root;
        String mime = !recording ? "application/octet-stream"
                : RoutWebShare.isWav(name) ? "audio/wav" : "video/mp4";
        return receive(name, length, input, destination, mime);
    }

    private String receive(String name, long length, InputStream input, Uri destination, String mime)
            throws IOException {
        Uri partial = DocumentsContract.createDocument(resolver, destination,
                mime, ".nout-" + UUID.randomUUID() + ".partial");
        if (partial == null) throw new IOException("Cannot create the file");
        Uri complete;
        try {
            try (OutputStream output = resolver.openOutputStream(partial, "w")) {
                if (output == null) throw new IOException("Cannot write the file");
                RoutWebShare.copyExact(input, output, length);
            }
            complete = DocumentsContract.renameDocument(resolver, partial, name);
            if (complete == null) throw new IOException("Cannot finish the file");
        } catch (IOException | RuntimeException failure) {
            try {
                DocumentsContract.deleteDocument(resolver, partial);
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        try (Cursor details = resolver.query(complete, new String[] {COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (details != null && details.moveToFirst() && !details.isNull(0)) return details.getString(0);
        } catch (RuntimeException ignored) {
            // The rename completed. Some providers do not immediately expose the new metadata.
        }
        return name;
    }
}
