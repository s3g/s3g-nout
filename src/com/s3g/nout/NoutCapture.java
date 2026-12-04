package com.s3g.nout;

import android.content.res.AssetManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Opt-in, loopback-only USB file transfer over ADB. */
final class NoutCapture implements AutoCloseable {
    static final int PORT = 37353;
    private static final Pattern TAKE_NAME = Pattern.compile("NOUT-[0-9]{8}-[0-9]{6}-[0-9]{3}\\.(mp4|wav)");
    private static final long MAX_WAV_BYTES = NoutWave.MAX_FRAMES * 8L + 1024 * 1024;
    private static final String RECORDINGS = "/recordings", SAMPLES = "/library/samples";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final File recordings, cache;
    private final NoutStore store;
    private final Supplier<Map<String, ?>> draft;
    private final DeleteSample deleteSample;
    private final Semaphore upload = new Semaphore(1);
    private final ServerSocket server;
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(3, 3, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), task -> new Thread(task, "NOUT capture client"));
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final byte[] page, style, app, icon;
    private final String token = UUID.randomUUID().toString();
    final String code = String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100_000_000));
    private long pairAfter;
    private volatile boolean closed;

    static File recordingFolder(File files) { return new File(files, "recordings"); }

    interface DeleteSample { boolean run(String id) throws IOException; }

    NoutCapture(AssetManager assets, File recordings, File cache,
                NoutStore store, Supplier<Map<String, ?>> draft, DeleteSample deleteSample) throws IOException {
        this.recordings = recordings;
        this.cache = cache;
        this.store = store;
        this.draft = draft;
        this.deleteSample = deleteSample;
        page = asset(assets, "capture/index.html");
        style = asset(assets, "capture/style.css");
        app = asset(assets, "capture/capture.js");
        icon = asset(assets, "capture/nout-icon.svg");
        server = new ServerSocket();
        try {
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 4);
        } catch (IOException failure) {
            server.close();
            throw failure;
        }
        new Thread(this::accept, "NOUT capture listener").start();
    }

    private void accept() {
        while (!closed) {
            try {
                Socket socket = server.accept();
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
            } catch (IOException stopped) { break; }
        }
    }

    private void serve(Socket socket) {
        try (Socket client = socket; InputStream in = new BufferedInputStream(client.getInputStream());
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(client.getOutputStream()))) {
            client.setSoTimeout(2500);
            client.setTcpNoDelay(true);
            String[] request = line(in).split(" ");
            if (request.length != 3 || !request[2].startsWith("HTTP/")) return;
            Map<String, String> headers = new HashMap<>();
            for (int i = 0; ; i++) {
                String header = line(in);
                if (header.isEmpty()) break;
                int separator = header.indexOf(':');
                if (i == 24 || separator < 1) return;
                headers.put(header.substring(0, separator).toLowerCase(Locale.ROOT),
                        header.substring(separator + 1).trim());
            }
            String host = headers.getOrDefault("host", "");
            String origin = headers.get("origin");
            if (!host.matches("(127\\.0\\.0\\.1|localhost)(:[0-9]{1,5})?")
                    || (origin != null && !origin.equals("http://" + host))) {
                respond(out, "403 Forbidden", "", "text/plain");
                return;
            }
            String path = request[1];
            if (request[0].equals("GET")) {
                if (path.equals("/")) respond(out, "200 OK", page, "text/html; charset=utf-8");
                else if (path.equals("/style.css")) respond(out, "200 OK", style, "text/css; charset=utf-8");
                else if (path.equals("/capture.js")) respond(out, "200 OK", app, "text/javascript; charset=utf-8");
                else if (path.equals("/nout-icon.svg")) respond(out, "200 OK", icon, "image/svg+xml");
                else if (path.equals("/session") || path.equals(RECORDINGS) || path.equals(SAMPLES) ||
                        path.startsWith(RECORDINGS + "/")) {
                    if (!authorized(headers)) respond(out, "401 Unauthorized", "Pair with NOUT.", "text/plain");
                    else if (path.equals("/session")) respond(out, "200 OK", "", "text/plain");
                    else if (path.equals(RECORDINGS)) listTakes(out);
                    else if (path.equals(SAMPLES)) listSamples(out);
                    else sendTake(out, path.substring(RECORDINGS.length() + 1));
                } else respond(out, "404 Not Found", "", "text/plain");
            } else if (request[0].equals("POST") && path.equals("/pair") && origin != null) {
                if (pair(headers.get("x-nout-code"))) respond(out, "200 OK", token, "text/plain");
                else respond(out, "403 Forbidden", "Check the pairing code shown in NOUT.", "text/plain");
            } else if (request[0].equals("POST") && path.equals(SAMPLES) && origin != null) {
                if (!authorized(headers)) respond(out, "401 Unauthorized", "Pair with NOUT.", "text/plain");
                else receiveSample(client, in, out, headers);
            } else if (request[0].equals("DELETE") && (path.startsWith(RECORDINGS + "/") ||
                    path.startsWith(SAMPLES + "/"))) {
                if (!authorized(headers)) respond(out, "401 Unauthorized", "Pair with NOUT.", "text/plain");
                else if (origin == null) respond(out, "403 Forbidden", "Use the paired NOUT page.", "text/plain");
                else if (path.startsWith(RECORDINGS + "/")) deleteTake(out, path.substring(RECORDINGS.length() + 1));
                else removeSample(out, path.substring(SAMPLES.length() + 1));
            } else respond(out, "404 Not Found", "", "text/plain");
        } catch (IOException ignored) {
            // Browser navigation, stopping capture, or losing the USB link closes the request.
        }
    }

    private void listTakes(DataOutputStream out) throws IOException {
        JSONArray result = new JSONArray();
        File[] files = recordings.listFiles(file -> file.isFile() && TAKE_NAME.matcher(file.getName()).matches());
        if (files != null) {
            Arrays.sort(files, Comparator.comparing(File::getName).reversed());
            try {
                for (File file : files) result.put(new JSONObject().put("name", file.getName()).put("bytes", file.length()));
            } catch (JSONException failure) {
                throw new IOException("Recording list unavailable", failure);
            }
        }
        respond(out, "200 OK", result.toString(), "application/json; charset=utf-8");
    }

    private void sendTake(DataOutputStream out, String name) throws IOException {
        File file = new File(recordings, name);
        if (!TAKE_NAME.matcher(name).matches() || !file.isFile()) {
            respond(out, "404 Not Found", "", "text/plain");
            return;
        }
        try (FileInputStream source = new FileInputStream(file)) {
            headers(out, "200 OK", name.endsWith(".mp4") ? "video/mp4" : "audio/wav", source.getChannel().size());
            byte[] buffer = new byte[65_536];
            for (int count; (count = source.read(buffer)) != -1;) out.write(buffer, 0, count);
            out.flush();
        } catch (FileNotFoundException gone) {
            respond(out, "404 Not Found", "Recording not found.", "text/plain");
        }
    }

    private void deleteTake(DataOutputStream out, String name) throws IOException {
        if (!TAKE_NAME.matcher(name).matches()) {
            respond(out, "404 Not Found", "Recording not found.", "text/plain");
            return;
        }
        File file = new File(recordings, name);
        boolean deleted;
        try {
            deleted = file.isFile() && Files.deleteIfExists(file.toPath());
        } catch (IOException failure) {
            respond(out, "500 Internal Server Error", "NOUT could not delete this recording.", "text/plain");
            return;
        }
        if (deleted) respond(out, "200 OK", "", "text/plain");
        else respond(out, "404 Not Found", "Recording not found.", "text/plain");
    }

    private void listSamples(DataOutputStream out) throws IOException {
        JSONArray result = new JSONArray();
        try {
            Map<String, ?> values = draft.get();
            for (NoutStore.Entry entry : store.library()) {
                JSONArray rings = new JSONArray();
                for (int slot = 0; slot < NoutEngine.COUNT; slot++) {
                    if (entry.id.equals(values.get(NoutStore.ringKey(slot)))) rings.put(NoutActivity.slotName(slot));
                }
                result.put(new JSONObject().put("id", entry.id).put("name", entry.name)
                        .put("seconds", entry.frames / (double) entry.rate)
                        .put("channels", entry.channels).put("rings", rings));
            }
        } catch (IOException | JSONException failure) {
            respond(out, "500 Internal Server Error", "NOUT could not read the sample library.", "text/plain");
            return;
        }
        respond(out, "200 OK", result.toString(), "application/json; charset=utf-8");
    }

    private void removeSample(DataOutputStream out, String id) throws IOException {
        if (!NoutStore.validId(id)) {
            respond(out, "404 Not Found", "Sample not found.", "text/plain");
            return;
        }
        boolean deleted;
        try {
            deleted = deleteSample.run(id);
        } catch (NoutStore.SampleInUse assigned) {
            respond(out, "409 Conflict", assigned.getMessage(), "text/plain");
            return;
        } catch (FileNotFoundException gone) {
            respond(out, "404 Not Found", "Sample not found.", "text/plain");
            return;
        } catch (IOException failure) {
            respond(out, "500 Internal Server Error", "NOUT could not delete this sample.", "text/plain");
            return;
        }
        if (deleted) respond(out, "200 OK", "", "text/plain");
        else respond(out, "409 Conflict", "NOUT is busy. Try again when the tablet finishes.", "text/plain");
    }

    private void receiveSample(Socket client, InputStream in, DataOutputStream out,
                               Map<String, String> headers) throws IOException {
        long length;
        try {
            length = Long.parseLong(headers.getOrDefault("content-length", ""));
        } catch (NumberFormatException invalid) {
            respond(out, "411 Length Required", "Choose a WAV file to send.", "text/plain");
            return;
        }
        if (length > MAX_WAV_BYTES) {
            respond(out, "413 Content Too Large", "The WAV exceeds NOUT's sample size limit.", "text/plain");
            return;
        }
        String name;
        try {
            name = URLDecoder.decode(headers.getOrDefault("x-nout-name", ""), "UTF-8").trim();
        } catch (IllegalArgumentException invalid) {
            name = "";
        }
        if (length < 12 || name.length() > 255 || !name.toLowerCase(Locale.ROOT).endsWith(".wav") ||
                name.contains("/") || name.contains("\\") || name.chars().anyMatch(Character::isISOControl)) {
            respond(out, "400 Bad Request", "Choose a WAV file with a valid filename.", "text/plain");
            return;
        }
        if (!upload.tryAcquire()) {
            respond(out, "409 Conflict", "A sample is already uploading.", "text/plain");
            return;
        }
        File temp = null;
        try {
            client.setSoTimeout(10_000);
            temp = File.createTempFile("nout-usb-", ".wav", cache);
            byte[] buffer = new byte[32_768];
            try (FileOutputStream file = new FileOutputStream(temp)) {
                for (long remaining = length; remaining > 0;) {
                    int count = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (count < 0) throw new EOFException("The upload ended early.");
                    file.write(buffer, 0, count);
                    remaining -= count;
                }
            }
            NoutWave.Sample sample;
            try (InputStream file = new FileInputStream(temp)) {
                sample = NoutWave.readImport(file);
            } catch (IOException invalid) {
                String message = invalid.getMessage();
                respond(out, "422 Unprocessable Content", message == null ? "Invalid WAV file." : message, "text/plain");
                return;
            }
            if (closed) return;
            store.addSample(NoutStore.newId(), name, sample, false);
            respond(out, "201 Created", name, "text/plain; charset=utf-8");
        } catch (IOException failure) {
            if (!closed) respond(out, "500 Internal Server Error", "NOUT could not save this sample.", "text/plain");
        } finally {
            if (temp != null) temp.delete();
            upload.release();
        }
    }

    private boolean authorized(Map<String, String> headers) {
        return !closed && equal(token, headers.get("x-nout-token"));
    }

    private synchronized boolean pair(String supplied) {
        if (closed || SystemClock.elapsedRealtime() < pairAfter) return false;
        if (equal(code, supplied)) return true;
        pairAfter = SystemClock.elapsedRealtime() + 750;
        return false;
    }

    private static boolean equal(String expected, String supplied) {
        return supplied != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                supplied.getBytes(StandardCharsets.US_ASCII));
    }

    private static void headers(DataOutputStream out, String status, String type, long count) throws IOException {
        out.writeBytes("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\n");
        if (count >= 0) out.writeBytes("Content-Length: " + count + "\r\n");
        out.writeBytes("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + "Content-Security-Policy: default-src 'self'; frame-ancestors 'none'\r\n"
                + "Connection: close\r\n\r\n");
    }

    private static void respond(DataOutputStream out, String status, String text, String type) throws IOException {
        respond(out, status, text.getBytes(StandardCharsets.UTF_8), type);
    }

    private static void respond(DataOutputStream out, String status, byte[] body, String type) throws IOException {
        headers(out, status, type, body.length);
        out.write(body);
        out.flush();
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder value = new StringBuilder();
        while (value.length() < 1024) {
            int c = in.read();
            if (c < 0) throw new IOException("Incomplete HTTP request");
            if (c == '\n') return value.toString();
            if (c != '\r') value.append((char) c);
        }
        throw new IOException("HTTP header too long");
    }

    private static byte[] asset(AssetManager assets, String name) throws IOException {
        try (InputStream in = assets.open(name)) {
            byte[] buffer = new byte[4096];
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int n; (n = in.read(buffer)) != -1;) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    @Override public synchronized void close() {
        closed = true;
        try { server.close(); } catch (IOException ignored) { }
        clients.shutdownNow();
        for (Socket socket : sockets) closeSocket(socket);
        sockets.clear();
    }

    private static void closeSocket(Socket socket) {
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) { }
        }
    }
}
