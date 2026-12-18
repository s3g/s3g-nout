package com.s3g.finder;

import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.util.Xml;
import org.json.JSONArray;
import org.json.JSONException;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import static com.s3g.finder.DavHttp.Error;

/** A Finder volume rooted at the document selected in Setup. All children are resolved via SAF. */
final class DavVolume {
    private static final String DAV = "DAV:", ALLOW =
        "OPTIONS, PROPFIND, PROPPATCH, GET, HEAD, PUT, MKCOL, MOVE, COPY, DELETE, LOCK, UNLOCK";
    private static final Object FILES = new Object();
    private final FinderFolder folder;
    private final FinderFolder.Entry root;
    private final Map<String, Lease> locks = new HashMap<>();

    DavVolume(FinderFolder folder) {
        this.folder = folder;
        root = new FinderFolder.Entry(folder.root, folder.name, true, 0, 0);
    }
    // Serialize changes to a namespace shared by several Finder HTTP connections. All I/O is off the UI.
    void handle(DavHttp r) throws IOException {
        // Finder can leave a chunked PUT open while issuing metadata requests or opening
        // the next file. Never hold the namespace lock while waiting for its next chunk.
        if ("PUT".equals(r.method)) {
            DavHttp.path(r.target);
            try (java.nio.channels.FileChannel cache = java.nio.channels.FileChannel.open(
                    java.nio.file.Files.createTempFile(folder.cacheDir.toPath(), "finder-", ".upload"),
                    java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE,
                    java.nio.file.StandardOpenOption.DELETE_ON_CLOSE)) {
                long copied = transfer(r.body, java.nio.channels.Channels.newOutputStream(cache), -1);
                String expected = r.header("x-expected-entity-length");
                if (!expected.isEmpty() && copied != DavHttp.number(expected, 10))
                    throw new DavHttp.Error(400, "Incomplete Finder upload");
                cache.position(0);
                synchronized (FILES) {
                    recover(false);
                    dispatch(r, java.nio.channels.Channels.newInputStream(cache));
                }
            }
        } else {
            synchronized (FILES) {
                recover(false);
                dispatch(r, null);
            }
        }
    }
    private void dispatch(DavHttp r, InputStream upload) throws IOException {
        if (r.method.equals("OPTIONS")) {
            r.reply(200, "DAV: 1, 2\r\nAllow: " + ALLOW + "\r\nMS-Author-Via: DAV\r\n", 0);
            return;
        }
        List<String> path = DavHttp.path(r.target);
        FinderFolder.Entry parent = path.isEmpty() ? null : require(parent(path));
        FinderFolder.Entry file = path.isEmpty() ? root : child(parent, last(path));
        String key = href(path, false);
        locks.values().removeIf(lease -> lease.expires <= android.os.SystemClock.elapsedRealtime());
        if (file == null && !Arrays.asList("PUT","MKCOL","LOCK").contains(r.method)) throw new Error(404,"Missing file");
        switch (r.method) {
        case "HEAD": case "GET": read(r, file); break;
        case "PROPFIND": properties(r, path, file); break;
        case "LOCK": lock(r, path, parent, file); break;
        case "UNLOCK":
            Lease lease = locks.get(key);
            if (lease == null || !r.header("lock-token").equals("<" + lease.token + ">"))
                throw new Error(409, "Unknown lock");
            locks.remove(key);
            r.empty(204);
            break;
        case "PROPPATCH":
            checkLocks(r, key, false);
            List<Property> props = propertyNames(r.xmlBody());
            r.xml(207, "", multi(response(path, file, props, true)));
            break;
        case "PUT":
            checkLocks(r, key, false);
            if (file != null && file.directory) throw new Error(405, "Collection");
            if (r.header("if-none-match").equals("*") && file != null) throw new Error(412, "Already exists");
            if (!r.header("if-match").isEmpty() && (file == null ||
                !(r.header("if-match").equals("*") || r.header("if-match").equals(etag(file)))))
                throw new Error(412, "File changed");
            change(null, parent.uri, parent.uri, file, last(path), false, pending -> {
                try (OutputStream out = output(pending)) {
                    transfer(upload, out, -1);
                }
            });
            r.empty(file == null ? 201 : 204);
            break;
        case "MKCOL":
            checkLocks(r, key, false);
            if (file != null) throw new Error(405, "Already exists");
            folder.directory(parent.uri, last(path));
            r.empty(201);
            break;
        case "DELETE":
            if (path.isEmpty()) throw new Error(403, "Volume root");
            checkLocks(r, key, true);
            if (!DocumentsContract.deleteDocument(folder.resolver, file.uri)) throw new IOException("Delete failed");
            dropLocks(key);
            r.empty(204);
            break;
        case "COPY": case "MOVE":
            boolean moving = r.method.equals("MOVE");
            List<String> dest = DavHttp.path(r.destination());
            String destKey = href(dest, false);
            if (path.isEmpty() || dest.isEmpty() || within(destKey, key) || within(key, destKey))
                throw new Error(403, "Overlapping paths");
            if (moving) checkLocks(r, key, true);
            checkLocks(r, destKey, true);
            FinderFolder.Entry toParent = require(parent(dest)), existing = child(toParent, last(dest));
            if (existing != null && r.header("overwrite").equalsIgnoreCase("F")) throw new Error(412,"Already exists");
            if (existing != null && existing.uri.equals(file.uri)) throw new Error(403, "Same document");
            if (moving) {
                change(file, parent.uri, toParent.uri, existing, last(dest), file.directory, null);
                dropLocks(key);
            } else
                change(null, toParent.uri, toParent.uri, existing, last(dest), file.directory,
                    pending -> duplicate(file, pending, !r.header("depth").equals("0")));
            r.empty(existing == null ? 201 : 204);
            break;
        default: r.reply(405, "Allow: " + ALLOW + "\r\n", 0);
        }
    }
    private static boolean within(String path, String ancestor) {
        return path.equals(ancestor) || ancestor.equals("/") || path.startsWith(ancestor + "/");
    }
    private static List<String> parent(List<String> p) { return p.subList(0, p.size() - 1); }
    private static String last(List<String> p) { return p.get(p.size() - 1); }
    private FinderFolder.Entry child(FinderFolder.Entry parent, String name) throws IOException {
        if (!parent.directory) throw new Error(409, "Parent is a file");
        for (FinderFolder.Entry entry : folder.children(parent.uri, ""))
            if (entry.path.equals(name)) return entry;
        return null;
    }
    private FinderFolder.Entry require(List<String> path) throws IOException {
        FinderFolder.Entry entry = root;
        for (String name : path) {
            entry = child(entry, name);
            if (entry == null) throw new Error(404, "Missing parent");
        }
        return entry;
    }
    private static boolean visible(String name) {
        return DavHttp.available(name);
    }
    private String temporary() { return ".s3g-dav-" + UUID.randomUUID(); }
    private Uri rename(Uri from, String name) throws IOException {
        Uri moved = DocumentsContract.renameDocument(folder.resolver, from, name);
        if (moved == null) throw new IOException("Rename failed");
        return moved;
    }
    private Uri move(Uri doc, Uri from, Uri to) throws IOException {
        Uri moved = DocumentsContract.moveDocument(folder.resolver, doc, from, to);
        if (moved == null) throw new IOException("Move failed");
        return moved;
    }
    private interface Fill { void write(Uri target) throws IOException; }
    private OutputStream output(Uri doc) throws IOException {
        OutputStream out = folder.resolver.openOutputStream(doc, "w");
        if (out == null) throw new IOException("Cannot write document");
        return new BufferedOutputStream(out);
    }
    private Uri create(Uri parent, String name, boolean dir) throws IOException {
        Uri doc = DocumentsContract.createDocument(folder.resolver, parent,
            dir ? DocumentsContract.Document.MIME_TYPE_DIR : "application/octet-stream", name);
        if (doc == null) throw new IOException("Cannot create document");
        if (!name.equals(folder.displayName(doc))) {
            folder.discard(doc);
            throw new Error(409, "Name unavailable");
        }
        return doc;
    }
    private Uri named(Uri parent, String name) throws IOException {
        for (FinderFolder.Entry e : folder.children(parent, ""))
            if (name.equals(e.path)) return e.uri;
        return null;
    }
    private void remove(Uri doc) throws IOException {
        if (!DocumentsContract.deleteDocument(folder.resolver, doc)) throw new IOException("Cannot remove staging document");
    }
    // SAF moves and renames are separate operations. Journal the two temporary names before
    // writing, so a disconnect or process restart can restore the old file or finish the publish.
    private void change(FinderFolder.Entry source, Uri from, Uri to, FinderFolder.Entry old, String name,
        boolean directory, Fill fill) throws IOException {
        String pending = temporary(), backup = temporary();
        String key = folder.root.toString();
        JSONArray journal = new JSONArray().put(from.toString()).put(to.toString())
            .put(source == null ? "" : source.path).put(name).put(pending).put(backup);
        if (!folder.usbTransactions.edit().putString(key, journal.toString()).commit())
            throw new IOException("Cannot start file transaction");
        boolean installedCleanly = false;
        try {
            Uri doc;
            if (source == null) {
                doc = create(to, pending, directory);
                fill.write(doc);
            } else {
                doc = rename(source.uri, pending);
                if (!from.equals(to)) doc = move(doc, from, to);
            }
            if (old != null) rename(old.uri, backup);
            Uri installed = rename(doc, name);
            if (!name.equals(folder.displayName(installed))) {
                rename(installed, pending);
                throw new Error(409, "Name unavailable");
            }
            installedCleanly = true;
        } finally {
            recover(installedCleanly);
        }
    }
    private void recover(boolean installedCleanly) throws IOException {
        String key = folder.root.toString();
        String value = folder.usbTransactions.getString(key, null);
        if (value == null) return;
        try {
            JSONArray info = new JSONArray(value);
            Uri from = Uri.parse(info.getString(0)), to = Uri.parse(info.getString(1));
            String source = info.getString(2), name = info.getString(3);
            String pending = info.getString(4), backup = info.getString(5);
            Uri staged = named(to, pending);
            if (source.isEmpty()) {
                if (staged != null) remove(staged);
            } else {
                if (staged != null && !from.equals(to)) staged = move(staged, to, from);
                if (staged == null && !from.equals(to)) staged = named(from, pending);
                if (staged != null) restore(staged, from, source);
            }
            Uri previous = named(to, backup);
            if (previous != null) {
                if (named(to, name) == null) rename(previous, name);
                else if (installedCleanly) remove(previous);
                else restore(previous, to, name); // preserve both when a restart leaves the outcome ambiguous
            }
            if (!folder.usbTransactions.edit().remove(key).commit()) throw new IOException("Cannot finish file transaction");
        } catch (JSONException e) { throw new IOException("Cannot recover USB transfer journal", e); }
    }
    private void restore(Uri file, Uri parent, String name) throws IOException {
        if (named(parent, name) != null) {
            int dot = name.lastIndexOf('.');
            String ext = dot >= 0 && name.length() - dot <= 12 ? name.substring(dot) : "";
            name = folder.name + " recovered " + UUID.randomUUID() + ext;
        }
        rename(file, name);
    }
    private void duplicate(FinderFolder.Entry src, Uri target, boolean deep) throws IOException {
        if (!src.directory) {
            try (InputStream in = input(src); OutputStream out = output(target)) {
                transfer(in, out, -1);
            }
        } else if (deep) {
            for (FinderFolder.Entry e : folder.children(src.uri, ""))
                if (visible(e.path)) duplicate(e, create(target, e.path, e.directory), true);
        }
    }
    private InputStream input(FinderFolder.Entry file) throws IOException {
        InputStream stream = folder.resolver.openInputStream(file.uri);
        if (stream == null) throw new IOException("Document unavailable");
        return stream;
    }
    private static long transfer(InputStream in, OutputStream out, long length) throws IOException {
        byte[] buf = new byte[65536];
        long copied = 0;
        while (length < 0 || copied < length) {
            int n = in.read(buf, 0, length < 0 ? buf.length : (int)Math.min(buf.length, length - copied));
            if (n < 0) {
                if (length >= 0) throw new EOFException();
                break;
            }
            out.write(buf, 0, n);
            copied += n;
        }
        return copied;
    }
    private static String etag(FinderFolder.Entry f) { return "\"" + f.modified + "-" + f.size + "\""; }
    private void read(DavHttp r, FinderFolder.Entry file) throws IOException {
        if (file.directory) { r.empty(r.method.equals("HEAD") ? 200 : 405); return; }
        long size = file.size;
        if (size < 0) throw new IOException("Unknown file size");
        long from = 0, end = size;
        String h = "Accept-Ranges: bytes\r\nETag: " + etag(file) + "\r\nLast-Modified: " + date(file.modified)
            + "\r\nContent-Type: " + type(file) + "\r\n";
        String range = r.header("range");
        boolean partial = !range.isEmpty() && (r.header("if-range").isEmpty() || r.header("if-range").equals(etag(file)));
        if (partial) {
            if (!range.matches("bytes=[0-9]*-[0-9]*")) throw new Error(416, "Unsupported range");
            String[] bounds = range.substring(6).split("-", -1);
            if (bounds[0].isEmpty()) from = size - Math.min(size, DavHttp.number(bounds[1], 10));
            else {
                from = DavHttp.number(bounds[0], 10);
                if (!bounds[1].isEmpty()) end = Math.min(size - 1, DavHttp.number(bounds[1], 10)) + 1;
            }
            if (from >= end) { r.reply(416, "Content-Range: bytes */" + size + "\r\n", 0); return; }
            h += "Content-Range: bytes " + from + "-" + (end - 1) + "/" + size + "\r\n";
        }
        if (r.method.equals("HEAD")) { r.reply(partial ? 206 : 200, h, end - from); return; }
        try (InputStream in = input(file)) {
            for (long pos = 0; pos < from;) {
                long n = in.skip(from - pos);
                if (n == 0) { if (in.read() < 0) throw new EOFException(); n = 1; }
                pos += n;
            }
            r.reply(partial ? 206 : 200, h, end - from);
            transfer(in, r.out, end - from);
        }
    }
    private static String type(FinderFolder.Entry f) {
        return f.directory ? "httpd/unix-directory" : f.path.toLowerCase(Locale.ROOT).endsWith(".wav")
            ? "audio/wav" : "application/octet-stream";
    }
    private static String date(long ms) {
        SimpleDateFormat fmt = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("GMT"));
        return fmt.format(new Date(ms));
    }
    private static String href(List<String> path, boolean directory) {
        StringBuilder b = new StringBuilder("/");
        for (String part : path) {
            if (b.length() > 1) b.append('/');
            b.append(Uri.encode(part));
        }
        if (directory && !path.isEmpty()) b.append('/');
        return b.toString();
    }
    private static String escape(String s) {
        return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");
    }
    private static final class Property {
        final String ns, name;
        Property(String ns, String name) { this.ns = ns; this.name = name; }
        String element(String contents) {
            return "<" + name + " xmlns=\"" + escape(ns) + "\">" + contents + "</" + name + ">";
        }
    }
    private static List<Property> propertyNames(byte[] data) throws IOException {
        List<Property> names = new ArrayList<>();
        if (data.length == 0) return names;
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
            p.setInput(new ByteArrayInputStream(data), null);
            int prop = -1;
            for (int ev; (ev = p.nextToken()) != XmlPullParser.END_DOCUMENT;) {
                if (ev == XmlPullParser.DOCDECL) throw new Error(400, "Unexpected document type");
                if (ev == XmlPullParser.END_TAG && p.getDepth() == prop) prop = -1;
                if (ev != XmlPullParser.START_TAG) continue;
                if (prop > 0 && p.getDepth() == prop + 1) names.add(new Property(p.getNamespace(), p.getName()));
                else if (DAV.equals(p.getNamespace()) && p.getName().equals("prop")) prop = p.getDepth();
            }
        } catch (XmlPullParserException ex) { throw new Error(400, "Invalid DAV XML"); }
        return names;
    }
    private void properties(DavHttp r, List<String> path, FinderFolder.Entry f) throws IOException {
        if (r.header("depth").equalsIgnoreCase("infinity")) throw new Error(403, "Finite depth required");
        List<Property> names = propertyNames(r.xmlBody());
        if (names.isEmpty()) for (String n : new String[]{"displayname","resourcetype","getcontentlength",
            "getcontenttype","getlastmodified","getetag","supportedlock","lockdiscovery"})
            names.add(new Property(DAV,n));
        StringBuilder responses = new StringBuilder(response(path, f, names, false));
        if (f.directory && !r.header("depth").equals("0"))
            for (FinderFolder.Entry child : folder.children(f.uri, "")) {
                if (!visible(child.path)) continue;
                List<String> childPath = new ArrayList<>(path);
                childPath.add(child.path);
                responses.append(response(childPath, child, names, false));
            }
        r.xml(207, "", multi(responses.toString()));
    }
    private static String multi(String data) {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?><D:multistatus xmlns:D=\"DAV:\">" + data + "</D:multistatus>";
    }
    private static String stat(StringBuilder props, String status) {
        return props.length() == 0 ? "" : "<D:propstat><D:prop>" + props + "</D:prop><D:status>HTTP/1.1 "
            + status + "</D:status></D:propstat>";
    }
    private String response(List<String> path, FinderFolder.Entry f, List<Property> names, boolean patch) {
        StringBuilder ok = new StringBuilder(), missing = new StringBuilder();
        for (Property prop : names) {
            String value = patch || !DAV.equals(prop.ns) ? null : property(prop.name, path, f);
            if (value == null) missing.append(prop.element(""));
            else ok.append(prop.element(value));
        }
        return "<D:response><D:href>" + escape(href(path, f.directory)) + "</D:href>" + stat(ok,"200 OK")
            + stat(missing,patch ? "403 Forbidden" : "404 Not Found") + "</D:response>";
    }
    private static final String EXCLUSIVE = "<D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype>";
    private String property(String name, List<String> path, FinderFolder.Entry f) {
        switch (name) {
        case "displayname": return escape(f.path);
        case "resourcetype": return f.directory ? "<D:collection/>" : "";
        case "getcontentlength": return Long.toString(Math.max(0, f.size));
        case "getcontenttype": return type(f);
        case "getlastmodified": return date(f.modified);
        case "getetag": return escape(etag(f));
        case "supportedlock": return "<D:lockentry>" + EXCLUSIVE + "</D:lockentry>";
        case "lockdiscovery":
            String key = href(path,false);
            StringBuilder active = new StringBuilder();
            for (Lease l : locks.values()) if (l.covers(key)) active.append(l.xml());
            return active.toString();
        case "quota-available-bytes": case "quota-used-bytes":
            StatFs fs = new StatFs(Environment.getExternalStorageDirectory().getPath());
            return Long.toString(name.equals("quota-available-bytes") ? fs.getAvailableBytes() : fs.getTotalBytes()-fs.getFreeBytes());
        default: return null;
        }
    }
    private static final class Lease {
        final String path, token = "urn:uuid:" + UUID.randomUUID();
        final boolean deep;
        long expires;
        Lease(String path, boolean deep) { this.path = path; this.deep = deep; }
        boolean covers(String key) { return path.equals(key) || deep && within(key, path); }
        String xml() {
            return "<D:activelock>" + EXCLUSIVE + "<D:depth>" + (deep ? "infinity" : "0")
                + "</D:depth><D:timeout>Second-600</D:timeout><D:locktoken><D:href>" + token
                + "</D:href></D:locktoken><D:lockroot><D:href>" + escape(path) + "</D:href></D:lockroot></D:activelock>";
        }
    }
    private static boolean tokenSent(DavHttp r, Lease l) {
        return r.header("if").contains("<" + l.token + ">") && !r.header("if").contains("Not");
    }
    private void checkLocks(DavHttp r, String key, boolean descendants) throws Error {
        for (Lease l : locks.values())
            if ((l.covers(key) || descendants && within(l.path,key)) && !tokenSent(r,l))
                throw new Error(423, "Resource locked");
    }
    private void dropLocks(String key) { locks.values().removeIf(l -> within(l.path, key)); }
    private boolean exclusiveWrite(byte[] body) throws IOException {
        boolean exclusive = false, write = false;
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
            p.setInput(new ByteArrayInputStream(body), null);
            for (int ev; (ev = p.nextToken()) != XmlPullParser.END_DOCUMENT;) {
                if (ev == XmlPullParser.DOCDECL) throw new Error(400, "Unexpected document type");
                if (ev == XmlPullParser.START_TAG && p.getDepth() == 3 && DAV.equals(p.getNamespace())) {
                    exclusive |= p.getName().equals("exclusive");
                    write |= p.getName().equals("write");
                }
            }
        } catch (XmlPullParserException e) { throw new Error(400, "Invalid lock request"); }
        return exclusive && write;
    }
    private void lock(DavHttp r, List<String> path, FinderFolder.Entry parent, FinderFolder.Entry f) throws IOException {
        String key = href(path,false);
        byte[] body = r.xmlBody();
        Lease l = locks.get(key);
        if (body.length == 0) {
            if (l == null || !tokenSent(r,l)) throw new Error(412, "Unknown lock");
        } else {
            if (!exclusiveWrite(body)) throw new Error(400, "Only exclusive write locks are supported");
            boolean deep = !r.header("depth").equals("0");
            for (Lease held : locks.values())
                if (held.covers(key) || deep && within(held.path,key)) throw new Error(423, "Resource locked");
            if (f == null) create(parent.uri, last(path), false);
            l = new Lease(key, deep);
            locks.put(key,l);
        }
        l.expires = android.os.SystemClock.elapsedRealtime() + 600000;
        r.xml(f == null ? 201 : 200, "Lock-Token: <" + l.token + ">\r\n",
            "<D:prop xmlns:D=\"DAV:\"><D:lockdiscovery>" + l.xml() + "</D:lockdiscovery></D:prop>");
    }
}
