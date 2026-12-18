package com.s3g.finder;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** A single HTTP request on an ADB-forwarded stream. The connection closes after the response. */
final class DavHttp {
    static final class Error extends IOException {
        final int status;
        Error(int status, String message) { super(message); this.status = status; }
    }
    static final long MAX_UPLOAD = 4L << 30;
    final String app;
    final OutputStream out;
    final Map<String, String> headers = new HashMap<>();
    final String method, target;
    final InputStream body;
    boolean responded;

    DavHttp(InputStream in, OutputStream out, String app) throws IOException {
        this.out = out;
        this.app = app;
        String[] first = line(in).split(" ", -1);
        if (first.length != 3 || !(first[2].equals("HTTP/1.1") || first[2].equals("HTTP/1.0")))
            throw new Error(400, "Invalid request");
        method = first[0];
        target = first[1];
        int total = 0;
        for (String h; !(h = line(in)).isEmpty();) {
            total += h.length();
            int colon = h.indexOf(':');
            if (colon <= 0 || total > 32768) throw new Error(400, "Invalid headers");
            String key = h.substring(0, colon).toLowerCase(Locale.ROOT);
            if (headers.put(key, h.substring(colon + 1).trim()) != null)
                throw new Error(400, "Duplicate header");
        }
        if (!header("host").matches("127\\.0\\.0\\.1(:[0-9]{1,5})?")
            || headers.containsKey("origin") || headers.containsKey("referer"))
            throw new Error(403, "USB Finder connection required");
        String encoding = header("transfer-encoding");
        boolean chunked = !encoding.isEmpty();
        if (chunked && (!encoding.equalsIgnoreCase("chunked") || headers.containsKey("content-length")))
            throw new Error(400, "Unsupported body framing");
        long size = number(header("content-length").isEmpty() ? "0" : header("content-length"), 10);
        if (size > MAX_UPLOAD) throw new Error(413, "File too large");
        body = new Body(in, size, chunked);
        if (header("expect").equalsIgnoreCase("100-continue")) {
            bytes(out, "HTTP/1.1 100 Continue\r\n\r\n");
            out.flush();
        }
    }
    String header(String key) { return headers.getOrDefault(key, ""); }

    static List<String> path(String raw) throws Error {
        if (!raw.startsWith("/") || raw.indexOf('?') >= 0 || raw.indexOf('#') >= 0) throw new Error(400, "Invalid resource");
        List<String> parts = new ArrayList<>();
        String[] segments = raw.split("/", -1);
        if (segments.length > 100) throw new Error(400, "Path too deep");
        for (int i = 1; i < segments.length; i++) {
            if (i == segments.length - 1 && segments[i].isEmpty()) break;
            String name;
            try { name = URI.create("/" + segments[i]).getPath().substring(1); }
            catch (RuntimeException ex) { throw new Error(400, "Invalid resource"); }
            if (name.isEmpty() || name.equals(".") || name.equals("..") || name.length() > 255
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.chars().anyMatch(c -> c < 32 || c == 127)
                || !available(name))
                throw new Error(403, "Unavailable resource");
            parts.add(name);
        }
        return parts;
    }
    static boolean available(String name) {
        return !name.startsWith(".s3g-dav-") && !name.matches("(?:\\.(?:rout|nout)-[a-fA-F0-9-]{36}\\.partial|FIZR-[a-fA-F0-9-]{36}\\.pending)");
    }
    String destination() throws Error {
        try {
            URI uri = URI.create(header("destination"));
            if (uri.isAbsolute() && (!"http".equalsIgnoreCase(uri.getScheme())
                || !header("host").equalsIgnoreCase(uri.getRawAuthority())))
                throw new Error(403, "Destination outside this volume");
            if ((!uri.isAbsolute() && uri.getRawAuthority() != null) || uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new Error(400, "Invalid destination");
            return uri.getRawPath() == null ? "" : uri.getRawPath();
        } catch (IllegalArgumentException ex) { throw new Error(400, "Invalid destination"); }
    }
    byte[] xmlBody() throws IOException {
        ByteArrayOutputStream xml = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        for (int n; (n = body.read(buf)) != -1;) {
            if (xml.size() + n > 32768) throw new Error(413, "XML body too large");
            xml.write(buf, 0, n);
        }
        return xml.toByteArray();
    }
    void reply(int code, String headers, long length) throws IOException {
        responded = true;
        String head = "HTTP/1.1 " + code + " " + reason(code) + "\r\nConnection: close\r\n"
            + "X-" + app + "-Share: 1\r\nContent-Length: " + length + "\r\n" + headers + "\r\n";
        bytes(out, head);
    }
    void empty(int code) throws IOException { reply(code, "", 0); }
    void xml(int code, String headers, String value) throws IOException {
        byte[] data = value.getBytes(StandardCharsets.UTF_8);
        reply(code, "Content-Type: application/xml; charset=utf-8\r\n" + headers, data.length);
        out.write(data);
    }
    static void bytes(OutputStream out, String value) throws IOException {
        out.write(value.getBytes(StandardCharsets.US_ASCII));
    }
    static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 201: return "Created";
            case 204: return "No Content";
            case 206: return "Partial Content";
            case 207: return "Multi-Status";
            case 400: return "Bad Request";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 412: return "Precondition Failed";
            case 413: return "Content Too Large";
            case 416: return "Range Not Satisfiable";
            case 423: return "Locked";
            case 501: return "Not Implemented";
            default: return "Internal Server Error";
        }
    }
    static long number(String s, int radix) throws Error {
        try {
            if (s.isEmpty() || !s.chars().allMatch(c -> Character.digit(c, radix) >= 0))
                throw new NumberFormatException();
            return Long.parseLong(s, radix);
        } catch (NumberFormatException ex) { throw new Error(400, "Invalid length"); }
    }
    private static String line(InputStream in) throws IOException {
        StringBuilder s = new StringBuilder();
        while (s.length() <= 8192) {
            int c = in.read();
            if (c < 0) throw new EOFException();
            if (c == '\r') {
                if (in.read() == '\n') return s.toString();
                break;
            }
            if (c < 32 && c != '\t') break;
            s.append((char) c);
        }
        throw new Error(400, "Invalid line");
    }
    private static final class Body extends InputStream {
        final InputStream in;
        long left, total;
        final boolean chunked;
        boolean delimiter, done;
        Body(InputStream in, long left, boolean chunked) { this.in = in; this.left = left; this.chunked = chunked; }
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
        }
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (left == 0 && chunked && !done) {
                if (delimiter && !line(in).isEmpty()) throw new Error(400, "Invalid chunk delimiter");
                String line = line(in);
                left = number(line.split(";", 2)[0], 16);
                if (left > MAX_UPLOAD - total) throw new Error(413, "File too large");
                delimiter = true;
                if (left == 0) {
                    int n = 0;
                    while (!line(in).isEmpty()) if (++n > 64) throw new Error(400, "Invalid trailers");
                    done = true;
                }
            }
            if (left == 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n < 0) throw new EOFException("Incomplete upload");
            left -= n;
            total += n;
            return n;
        }
    }
}
