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
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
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
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Opt-in, loopback-only capture. ADB supplies the wired transport to the browser. */
final class NoutCapture implements AutoCloseable {
    static final int PORT = 37353;
    static final int AUDIO_ONLY = 0, PREVIEW = 1, RECORD = 2, MOTION = 3;
    private static final Pattern TAKE_NAME = Pattern.compile("NOUT-[0-9]{8}-[0-9]{6}-[0-9]{3}\\.(mp4|wav)");
    private static final int QUEUE = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final class AudioBlock {
        final short[] pcm = new short[NoutEngine.BLOCK * 2];
        long time;
        int rate;
    }

    private static final class Frame {
        final byte[] data;
        final long time;
        final int info;
        Frame(byte[] data, long time, int info) {
            this.data = data;
            this.time = time;
            this.info = info;
        }
    }

    static final class MotionStream {
        final ArrayBlockingQueue<Frame> frames = new ArrayBlockingQueue<>(24);
        volatile String error;
        private boolean needsKeyframe = true;

        void add(byte[] data, long time, boolean keyframe) {
            if (needsKeyframe && !keyframe) return;
            Frame frame = new Frame(data, time, keyframe ? 1 : 0);
            if (frames.offer(frame)) {
                needsKeyframe = false;
            } else {
                // A dropped interframe invalidates its dependents until the next keyframe.
                frames.clear();
                needsKeyframe = !keyframe;
                if (keyframe) frames.offer(frame);
            }
        }
    }

    private final File recordings;
    private final ServerSocket server;
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(3, 3, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), task -> new Thread(task, "NOUT capture client"));
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final byte[] page, style, app;
    private final BooleanSupplier playing;
    private final Consumer<Boolean> transport;
    private final AudioBlock[] audio = new AudioBlock[QUEUE];
    private final String token = UUID.randomUUID().toString();
    final String code = String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100_000_000));
    private long pairAfter;
    private volatile Socket viewer;
    private volatile boolean closed;
    private volatile long produced, consumed;
    private volatile int drops;
    private volatile Frame frame;
    private volatile int videoProfile;
    volatile MotionStream motion;

    static File recordingFolder(File files) { return new File(files, "recordings"); }

    NoutCapture(AssetManager assets, File recordings, BooleanSupplier playing,
                Consumer<Boolean> transport) throws IOException {
        this.recordings = recordings;
        this.playing = playing;
        this.transport = transport;
        page = asset(assets, "capture/index.html");
        style = asset(assets, "capture/style.css");
        app = asset(assets, "capture/capture.js");
        for (int i = 0; i < audio.length; i++) audio[i] = new AudioBlock();
        server = new ServerSocket();
        try {
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 4);
        } catch (IOException failure) {
            server.close();
            throw failure;
        }
        new Thread(this::accept, "NOUT capture listener").start();
    }

    int videoProfile() { return viewer == null || closed ? AUDIO_ONLY : videoProfile; }

    void video(byte[] jpeg, long time, int profile) {
        if (profile != AUDIO_ONLY && videoProfile() == profile) frame = new Frame(jpeg, time, profile);
    }

    private synchronized boolean selectVideo(int profile) {
        if (viewer == null || closed) return false;
        motion = profile == MOTION ? new MotionStream() : null;
        videoProfile = profile;
        frame = null;
        return true;
    }

    // Producer on NOUT's audio thread. Congested or disconnected clients can never wait on it.
    void audio(short[] pcm, int rate, long time) {
        if (viewer == null) return;
        long next = produced;
        if (next - consumed >= QUEUE) { drops++; return; }
        AudioBlock block = audio[(int) (next & (QUEUE - 1))];
        System.arraycopy(pcm, 0, block.pcm, 0, pcm.length);
        block.time = time;
        block.rate = rate;
        produced = next + 1;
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
                else if (path.equals("/stream") && authorized(headers)) stream(client, out);
                else if (path.equals("/recordings") && authorized(headers)) listTakes(out);
                else if (path.startsWith("/recordings/") && authorized(headers))
                    sendTake(out, path.substring("/recordings/".length()));
                else respond(out, "404 Not Found", "", "text/plain");
            } else if (request[0].equals("POST") && path.equals("/pair") && origin != null) {
                if (pair(headers.get("x-nout-code"))) respond(out, "200 OK", token, "text/plain");
                else respond(out, "403 Forbidden", "Check the pairing code shown in NOUT.", "text/plain");
            } else if (request[0].equals("POST") && path.equals("/video") && origin != null && authorized(headers)) {
                String mode = headers.getOrDefault("x-nout-video", "");
                if (!mode.equals("0") && !mode.equals("1") && !mode.equals("2") && !mode.equals("3")) {
                    respond(out, "400 Bad Request", "", "text/plain");
                } else if (mode.equals("3") && NoutTake.videoActive()) {
                    respond(out, "409 Conflict", "Stop the tablet MP4 recording first.", "text/plain");
                } else if (selectVideo(mode.charAt(0) - '0')) {
                    respond(out, "200 OK", "", "text/plain");
                } else respond(out, "409 Conflict", "", "text/plain");
            } else if (request[0].equals("POST") && path.equals("/transport") && origin != null && authorized(headers)) {
                String action = headers.getOrDefault("x-nout-play", "");
                if (!action.equals("0") && !action.equals("1")) respond(out, "400 Bad Request", "", "text/plain");
                else {
                    transport.accept(action.equals("1"));
                    respond(out, "200 OK", "", "text/plain");
                }
            } else respond(out, "403 Forbidden", "", "text/plain");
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
        try (InputStream source = new FileInputStream(file)) {
            headers(out, "200 OK", name.endsWith(".mp4") ? "video/mp4" : "audio/wav", file.length());
            byte[] buffer = new byte[65_536];
            for (int count; (count = source.read(buffer)) != -1;) out.write(buffer, 0, count);
            out.flush();
        }
    }

    private boolean authorized(Map<String, String> headers) {
        return equal(token, headers.get("x-nout-token"));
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

    private synchronized boolean start(Socket client) {
        if (closed || viewer != null) return false;
        consumed = produced;
        drops = 0;
        frame = null;
        videoProfile = AUDIO_ONLY;
        motion = null;
        viewer = client;
        return true;
    }

    private void stream(Socket client, DataOutputStream out) throws IOException {
        if (!start(client)) {
            respond(out, "409 Conflict", "Close the other capture page first.", "text/plain");
            return;
        }
        try {
            headers(out, "200 OK", "application/octet-stream", -1);
            out.flush();
            byte[] pcm = new byte[NoutEngine.BLOCK * 4];
            Frame sent = null;
            long statusAt = -1000;
            while (!closed && viewer == client) {
                boolean sentData = false;
                for (int batch = 0; batch < 8 && consumed < produced; batch++) {
                    long index = consumed;
                    AudioBlock block = audio[(int) (index & (QUEUE - 1))];
                    for (int i = 0; i < block.pcm.length; i++) {
                        short value = block.pcm[i];
                        pcm[2 * i] = (byte) value;
                        pcm[2 * i + 1] = (byte) (value >>> 8);
                    }
                    int rate = block.rate;
                    long time = block.time;
                    consumed = index + 1;
                    packet(out, 'A', rate, time, pcm);
                    sentData = true;
                }
                Frame latest = frame;
                if (latest != null && sent != latest && latest.info == videoProfile) {
                    packet(out, 'V', latest.info, latest.time, latest.data);
                    sent = latest;
                    sentData = true;
                }
                MotionStream video = motion;
                if (video != null) {
                    Frame next = video.frames.poll();
                    if (next != null) {
                        packet(out, 'H', next.info, next.time, next.data);
                        sentData = true;
                    }
                    String error = video.error;
                    if (error != null) {
                        video.error = null;
                        packet(out, 'E', MOTION, 0, error.getBytes(StandardCharsets.UTF_8));
                        sentData = true;
                    }
                }
                long now = SystemClock.elapsedRealtime();
                if (now - statusAt >= 500) {
                    packet(out, 'S', playing.getAsBoolean() ? 1 : 0, now,
                            Integer.toString(drops).getBytes(StandardCharsets.US_ASCII));
                    statusAt = now;
                    sentData = true;
                }
                if (sentData) out.flush();
                else LockSupport.parkNanos(3_000_000);
            }
        } finally {
            synchronized (this) {
                viewer = null;
                frame = null;
                videoProfile = AUDIO_ONLY;
                motion = null;
            }
        }
    }

    private static void packet(DataOutputStream out, int type, int aux, long time, byte[] body) throws IOException {
        out.writeByte(type);
        out.writeInt(body.length);
        out.writeInt(aux);
        out.writeLong(time);
        out.write(body);
    }

    private static void headers(DataOutputStream out, String status, String type, long count) throws IOException {
        out.writeBytes("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\n");
        if (count >= 0) out.writeBytes("Content-Length: " + count + "\r\n");
        out.writeBytes("Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + "Content-Security-Policy: default-src 'self'; img-src 'self' blob:; frame-ancestors 'none'\r\n"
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
