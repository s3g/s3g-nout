package com.s3g.midixy;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Local paired transfer. The library decides which files may be opened or written. */
final class RoutWebShare implements AutoCloseable {
    static final int PORT = 37356;
    private static final long PROJECT_LIMIT = 128L * 1024 * 1024;
    private static final long RECORDING_LIMIT = 8L * 1024 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    interface Source { InputStream open(String name) throws IOException; }
    interface OpenFile { Download open() throws IOException; }

    interface Library {
        boolean writable();
        List<Entry> list() throws IOException;
        String receive(String name, String relativeFolder, long length, InputStream source) throws IOException;
    }

    static final class Entry {
        final String group, name;
        final long bytes;
        final OpenFile source;

        Entry(String group, String name, long bytes, OpenFile source) {
            this.group = group;
            this.name = name;
            this.bytes = bytes;
            this.source = source;
        }

        String id() throws IOException { return group + ":" + encode(name); }
    }

    static final class Download {
        final InputStream source;
        final long bytes;

        Download(InputStream source, long bytes) {
            this.source = source;
            this.bytes = bytes;
        }
    }

    private static final class Ticket {
        final Entry entry;
        final long expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);

        Ticket(Entry entry) { this.entry = entry; }
    }

    final boolean wifi;
    final String code = String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100_000_000));
    private final String token = UUID.randomUUID().toString();
    private final String authority;
    private final Library library;
    private final Map<String, byte[]> assets = new HashMap<>();
    private final Map<String, Ticket> tickets = new HashMap<>();
    private final Map<String, String> uploaded = new LinkedHashMap<>();
    private final Semaphore upload = new Semaphore(1), download = new Semaphore(1);
    private final ServerSocket server;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(3, 3, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), task -> new Thread(task, "SLAB transfer client"));
    private volatile boolean closed;
    private long pairAfter;

    RoutWebShare(Source source, InetAddress address, int port, Library library) throws IOException {
        this.library = library;
        wifi = !address.isLoopbackAddress();
        assets.put("/", asset(source, "index.html"));
        assets.put("/style.css", asset(source, "style.css"));
        assets.put("/share.js", asset(source, "share.js"));
        server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(address, port), 4);
        } catch (IOException failure) {
            server.close();
            throw failure;
        }
        authority = address.getHostAddress() + ":" + server.getLocalPort();
        new Thread(this::listen, "SLAB transfer listener").start();
    }

    String url() { return "http://" + authority + "/"; }

    private void listen() {
        while (!closed) {
            try {
                Socket socket = server.accept();
                synchronized (this) {
                    if (closed) {
                        closeSocket(socket);
                        return;
                    }
                    sockets.add(socket);
                    try {
                        clients.execute(() -> {
                            try { serve(socket); }
                            finally { sockets.remove(socket); }
                        });
                    } catch (RejectedExecutionException busy) {
                        sockets.remove(socket);
                        closeSocket(socket);
                    }
                }
            } catch (IOException stopped) { break; }
        }
    }

    private void serve(Socket socket) {
        try (Socket client = socket; InputStream in = new BufferedInputStream(client.getInputStream());
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(client.getOutputStream()))) {
            client.setSoTimeout(2500);
            String[] request = line(in).split(" ");
            if (request.length != 3 || !request[2].equals("HTTP/1.1")) return;
            Map<String, String> headers = new HashMap<>();
            for (int i = 0; ; ++i) {
                String field = line(in);
                if (field.isEmpty()) break;
                int colon = field.indexOf(':');
                if (i == 32 || colon < 1) return;
                String key = field.substring(0, colon).toLowerCase(Locale.ROOT);
                if (headers.putIfAbsent(key, field.substring(colon + 1).trim()) != null) return;
            }
            String host = headers.getOrDefault("host", "");
            String origin = headers.get("origin");
            boolean allowedHost = wifi ? authority.equals(host) : host.matches("(127\\.0\\.0\\.1|localhost)(:[0-9]{1,5})?");
            if (!allowedHost || (origin != null && !origin.equals("http://" + host))) {
                respond(out, "403 Forbidden", "Open the web transfer address shown on the Thor.");
                return;
            }

            String method = request[0], path = request[1];
            if (method.equals("GET") && assets.containsKey(path)) {
                String type = path.equals("/") ? "text/html" : path.endsWith(".css") ? "text/css" : "text/javascript";
                byte[] body = assets.get(path);
                headers(out, "200 OK", type + "; charset=utf-8", body.length, null);
                out.write(body);
                out.flush();
            } else if (method.equals("POST") && path.equals("/pair") && origin != null) {
                if (pair(headers.get("x-rout-code"))) respond(out, "200 OK", token);
                else respond(out, "403 Forbidden", "Enter the pairing code shown on the Thor.");
            } else if (method.equals("GET") && path.startsWith("/file/")) {
                sendFile(out, path.substring("/file/".length()));
            } else if (closed || !equal(token, headers.get("x-rout-token"))) {
                respond(out, "401 Unauthorized", "Pair with SLAB to transfer files.");
            } else if (method.equals("GET") && path.equals("/files")) {
                listFiles(out, null);
            } else if (method.equals("POST") && path.equals("/download") && origin != null) {
                listFiles(out, headers.getOrDefault("x-rout-file", ""));
            } else if (method.equals("POST") && path.equals("/upload") && origin != null) {
                receiveFile(client, in, out, headers);
            } else respond(out, "404 Not Found", "");
        } catch (IOException disconnected) {
            // Stopping sharing or losing the connection interrupts open transfers.
        }
    }

    private void listFiles(DataOutputStream out, String requested) throws IOException {
        List<Entry> entries;
        try { entries = library.list(); }
        catch (IOException | RuntimeException failure) {
            respond(out, "500 Internal Server Error", "Could not read the SLAB folder. Check it on the Thor.");
            return;
        }
        StringBuilder list = new StringBuilder(library.writable() ? "1" : "0");
        for (Entry entry : entries) {
            if (requested == null) list.append('\n').append(entry.id()).append('\t').append(entry.bytes);
            else if (entry.id().equals(requested)) {
                String ticket = grant(entry);
                if (ticket == null) respond(out, "409 Conflict", "A download could not be prepared. Try again.");
                else respond(out, "200 OK", "/file/" + ticket);
                return;
            }
        }
        if (requested == null) respond(out, "200 OK", list.toString());
        else respond(out, "404 Not Found", "File unavailable. Refresh the list and try again.");
    }

    private synchronized String grant(Entry entry) {
        long now = System.nanoTime();
        tickets.values().removeIf(ticket -> now - ticket.expires >= 0);
        if (closed || tickets.size() >= 16) return null;
        String key = UUID.randomUUID().toString();
        tickets.put(key, new Ticket(entry));
        return key;
    }

    private void sendFile(DataOutputStream out, String key) throws IOException {
        if (!download.tryAcquire()) {
            respond(out, "409 Conflict", "A download is already running.");
            return;
        }
        try {
            Ticket ticket;
            synchronized (this) { ticket = tickets.remove(key); }
            if (closed || ticket == null || System.nanoTime() - ticket.expires >= 0) {
                respond(out, "404 Not Found", "This download link expired. Start a new download.");
                return;
            }
            Entry entry = ticket.entry;
            Download file;
            try { file = entry.source.open(); }
            catch (IOException | RuntimeException failure) { file = null; }
            if (file == null) {
                respond(out, "404 Not Found", "File unavailable. Refresh the list and try again.");
                return;
            }
            try (InputStream source = file.source) {
                headers(out, "200 OK", "application/octet-stream", file.bytes, entry.name);
                if (file.bytes >= 0) copyExact(source, out, file.bytes);
                else {
                    byte[] buffer = new byte[32768];
                    for (int count; (count = source.read(buffer)) != -1;) out.write(buffer, 0, count);
                }
                out.flush();
            }
        } finally { download.release(); }
    }

    private void receiveFile(Socket client, InputStream in, DataOutputStream out, Map<String, String> headers)
            throws IOException {
        if (!library.writable()) {
            respond(out, "409 Conflict", "Choose a SLAB folder on the Thor before sending files.");
            return;
        }
        String name, relativeFolder;
        long length;
        try {
            name = URLDecoder.decode(headers.getOrDefault("x-rout-name", ""), "UTF-8");
            relativeFolder = URLDecoder.decode(headers.getOrDefault("x-rout-folder", ""), "UTF-8");
            length = Long.parseLong(headers.getOrDefault("content-length", ""));
        } catch (IllegalArgumentException invalid) {
            respond(out, "400 Bad Request", "Choose a file with a valid name and length.");
            return;
        }
        String uploadId = headers.getOrDefault("x-rout-upload", "");
        if (!validName(name) || !uploadId.matches("[0-9a-f]{32}") || length <= 0 || headers.containsKey("transfer-encoding")) {
            respond(out, "400 Bad Request", "Choose a .noutproject, .wav or .mp4 file with a valid filename.");
            return;
        }
        boolean sample = isWav(name);
        if (!validFolder(relativeFolder) || !relativeFolder.isEmpty() && !sample) {
            respond(out, "400 Bad Request", "Choose a WAV folder with valid folder names.");
            return;
        }
        long limit = sample ? NoutCorpus.SOURCE_BYTES : isProject(name) ? PROJECT_LIMIT : RECORDING_LIMIT;
        if (length > limit) {
            respond(out, "413 Content Too Large", sample ? "WAVs must be 52 MB or smaller."
                    : "This file is too large to transfer.");
            return;
        }
        if (!upload.tryAcquire()) {
            respond(out, "409 Conflict", "An upload is already running.");
            return;
        }
        try {
            client.setSoTimeout(15_000);
            String saved = uploaded.get(uploadId);
            if (saved != null) copyExact(in, null, length);
            else {
                try { saved = library.receive(name, relativeFolder, length, in); }
                catch (EOFException interrupted) { throw interrupted; }
                catch (IOException | RuntimeException failure) {
                    respond(out, "422 Unprocessable Content", "Could not save the file. Check its format and the SLAB folder.");
                    return;
                }
                if (uploaded.size() >= 512) uploaded.remove(uploaded.keySet().iterator().next());
                uploaded.put(uploadId, saved);
            }
            respond(out, "201 Created", saved);
        } finally { upload.release(); }
    }

    static boolean isProject(String name) { return name.toLowerCase(Locale.ROOT).endsWith(RoutSceneLibrary.PROJECT_EXTENSION); }

    static boolean isWav(String name) { return name.toLowerCase(Locale.ROOT).endsWith(".wav"); }

    static boolean isRecording(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".mp4") || isWav(name);
    }

    static boolean validName(String name) {
        return validComponent(name, 220) && (isProject(name) || isRecording(name));
    }

    static boolean validFolder(String folder) {
        if (folder.isEmpty()) return true;
        String[] parts = folder.split("/", -1);
        if (parts.length > 8) return false;
        for (String part : parts) if (!validComponent(part, 120)) return false;
        return true;
    }

    private static boolean validComponent(String name, int bytes) {
        return !name.isEmpty() && !name.startsWith(".") && !name.endsWith(" ")
                && name.getBytes(StandardCharsets.UTF_8).length <= bytes
                && !name.chars().anyMatch(c -> Character.isISOControl(c) || "\\/:*?\"<>|".indexOf(c) >= 0);
    }

    static void copyExact(InputStream input, OutputStream output, long length) throws IOException {
        byte[] buffer = new byte[32768];
        while (length > 0) {
            int count = input.read(buffer, 0, (int) Math.min(length, buffer.length));
            if (count < 0) throw new EOFException("Transfer ended early.");
            if (output != null) output.write(buffer, 0, count);
            length -= count;
        }
    }

    private synchronized boolean pair(String supplied) {
        long now = System.nanoTime();
        if (closed || (pairAfter != 0 && now - pairAfter < 0)) return false;
        if (equal(code, supplied)) return true;
        pairAfter = now + TimeUnit.MILLISECONDS.toNanos(750);
        return false;
    }

    private static boolean equal(String expected, String supplied) {
        return supplied != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static String encode(String text) throws IOException {
        return URLEncoder.encode(text, "UTF-8").replace("+", "%20").replace("*", "%2A");
    }

    private static void headers(DataOutputStream out, String status, String type, long length, String name)
            throws IOException {
        out.writeBytes("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\n");
        if (length >= 0) out.writeBytes("Content-Length: " + length + "\r\n");
        if (name != null) {
            String ascii = name.replaceAll("[^a-zA-Z0-9_.() -]", "_");
            out.writeBytes("Content-Disposition: attachment; filename=\"" + ascii + "\"; filename*=UTF-8''"
                    + encode(name) + "\r\n");
        }
        out.writeBytes("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n"
                + "Content-Security-Policy: default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'\r\n"
                + "Connection: close\r\n\r\n");
    }

    private static void respond(DataOutputStream out, String status, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        headers(out, status, "text/plain; charset=utf-8", body.length, null);
        out.write(body);
        out.flush();
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        while (text.length() < 4096) {
            int c = in.read();
            if (c < 0) throw new EOFException("Incomplete HTTP request");
            if (c == '\n') return text.toString();
            if (c != '\r') text.append((char) c);
        }
        throw new IOException("HTTP header too long");
    }

    private static byte[] asset(Source assets, String name) throws IOException {
        try (InputStream input = assets.open("share/" + name); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int count; (count = input.read(buffer)) != -1;) out.write(buffer, 0, count);
            return out.toByteArray();
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        tickets.clear();
        try { server.close(); } catch (IOException ignored) {}
        clients.shutdownNow();
        for (Socket socket : sockets) closeSocket(socket);
        sockets.clear();
    }

    private static void closeSocket(Socket socket) {
        try { socket.close(); } catch (IOException ignored) {}
    }
}
