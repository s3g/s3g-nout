package com.s3g.finder;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;
import static android.provider.DocumentsContract.Document.*;

final class FinderFolder {
    final File cacheDir;
    final ContentResolver resolver;
    final Uri root;
    final String name;
    final SharedPreferences usbTransactions;
    private static final String[] COLUMNS = {COLUMN_DOCUMENT_ID, COLUMN_DISPLAY_NAME, COLUMN_MIME_TYPE,
        COLUMN_SIZE, COLUMN_LAST_MODIFIED};
    static final class Entry {
        final Uri uri;
        final String path;
        final boolean directory;
        final long size, modified;
        Entry(Uri uri, String path, boolean directory, long size, long modified) {
            this.uri = uri;
            this.path = path;
            this.directory = directory;
            this.size = size;
            this.modified = modified;
        }
    }

    FinderFolder(Context context, Uri root, String app) {
        this.root = root;
        this.name = "s3g " + app;
        resolver = context.getContentResolver();
        cacheDir = context.getCacheDir();
        usbTransactions = context.getSharedPreferences("usb-transfers", Context.MODE_PRIVATE);
    }
    Uri doc(String id) { return DocumentsContract.buildDocumentUriUsingTree(root, id); }
    String displayName(Uri uri) throws IOException {
        try (Cursor c = resolver.query(uri, new String[]{COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c == null || !c.moveToFirst()) throw new IOException("Folder or file unavailable");
            return c.getString(0);
        }
    }
    List<Entry> children(Uri dir, String prefix) throws IOException {
        Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(root, DocumentsContract.getDocumentId(dir));
        List<Entry> out = new ArrayList<>();
        try (Cursor c = resolver.query(uri, COLUMNS, null, null, null)) {
            if (c == null) throw new IOException("Cannot read " + prefix);
            while (c.moveToNext()) {
                String name = c.getString(1);
                if (name != null)
                    out.add(new Entry(doc(c.getString(0)), prefix + name, MIME_TYPE_DIR.equals(c.getString(2)),
                        c.isNull(3) ? -1 : c.getLong(3), c.getLong(4)));
            }
        }
        return out;
    }
    Uri directory(Uri parent, String name) throws IOException {
        for (Entry f : children(parent, ""))
            if (name.equalsIgnoreCase(f.path)) {
                if (!f.directory) throw new IOException(name + " is a file");
                return f.uri;
            }
        Uri created = DocumentsContract.createDocument(resolver, parent, MIME_TYPE_DIR, name);
        if (created == null || !name.equals(displayName(created)))
            throw new IOException("Cannot create folder " + name);
        return created;
    }
    void discard(Uri file) {
        try { DocumentsContract.deleteDocument(resolver, file); }
        catch (IOException | RuntimeException e) { android.util.Log.w("USB Finder", "Could not clean up " + file, e); }
    }
}
