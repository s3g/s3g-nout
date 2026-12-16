package com.s3g.midixy;

import android.content.ContentResolver;
import android.content.res.AssetFileDescriptor;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

final class RoutTransferLibrary implements RoutWebShare.Library {
    private final ContentResolver resolver;
    private final RoutDocuments folder;
    private final File pending;

    RoutTransferLibrary(ContentResolver resolver, RoutDocuments folder, File pending) {
        this.resolver = resolver;
        this.folder = folder;
        this.pending = pending;
    }

    @Override public boolean writable() { return folder != null; }

    @Override public List<RoutWebShare.Entry> list() throws IOException {
        List<RoutWebShare.Entry> entries = new ArrayList<>();
        if (folder != null) {
            listFolder(entries, "P", false);
            listFolder(entries, "R", true);
        }
        File[] takes = pending.listFiles();
        if (takes != null) {
            for (File take : takes) {
                if (!take.isFile() || !RoutWebShare.validName(take.getName())) continue;
                entries.add(new RoutWebShare.Entry("T", take.getName(), take.length(), () ->
                        new RoutWebShare.Download(new FileInputStream(take), take.length())));
            }
        }
        return entries;
    }

    private void listFolder(List<RoutWebShare.Entry> entries, String group, boolean video) throws IOException {
        for (RoutDocuments.Entry entry : folder.list(video)) {
            entries.add(new RoutWebShare.Entry(group, entry.name, entry.bytes, () -> open(entry)));
        }
    }

    private RoutWebShare.Download open(RoutDocuments.Entry entry) throws IOException {
        AssetFileDescriptor descriptor = resolver.openAssetFileDescriptor(entry.uri, "r");
        if (descriptor == null) throw new IOException("Could not open " + entry.name);
        try {
            long bytes = descriptor.getLength();
            return new RoutWebShare.Download(descriptor.createInputStream(), bytes);
        } catch (IOException | RuntimeException failure) {
            try { descriptor.close(); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    @Override public String receive(String name, String relativeFolder, long length, InputStream input) throws IOException {
        if (folder == null) throw new IOException("Choose a SLAB folder on the Thor.");
        if (RoutWebShare.isWav(name)) return folder.receiveSample(name, relativeFolder, length, input);
        // Transfer stores the archive. The existing Restore action validates and applies it.
        return folder.receive(name, length, input, RoutWebShare.isRecording(name));
    }
}
