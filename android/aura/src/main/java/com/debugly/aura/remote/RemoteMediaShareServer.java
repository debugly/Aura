package com.debugly.aura.remote;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;

import com.debugly.aura.tv.server.AuraConfigHttpServer;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight LAN HTTP media server running on the phone so paired TV / macOS
 * receivers can stream the phone's offline downloaded episodes (including HLS
 * {@code .m3u8} + sibling {@code .ts/.m4s} segments), gallery photos/videos
 * ({@code content://}), and local storage media files with full HTTP Range support.
 */
public final class RemoteMediaShareServer {

    private static final String TAG = "AuraMediaShare";
    private static final int START_PORT = 9191;
    private static final int PORT_TRIES = 20;

    private static final class SharedEntry {
        final File file;
        final File directory;
        final Uri uri;
        final String displayName;
        final String mimeType;
        final long knownLength;

        SharedEntry(File file, File directory, Uri uri, String displayName, String mimeType, long knownLength) {
            this.file = file;
            this.directory = directory;
            this.uri = uri;
            this.displayName = displayName;
            this.mimeType = mimeType;
            this.knownLength = knownLength;
        }
    }

    private static volatile RemoteMediaShareServer sInstance;

    private final Context mAppContext;
    private final ExecutorService mClientPool = Executors.newCachedThreadPool();
    private final Map<String, SharedEntry> mEntries = new ConcurrentHashMap<>();

    private ServerSocket mServerSocket;
    private volatile boolean mRunning = false;
    private volatile int mBoundPort = 0;
    private volatile long mLastActivityElapsedMs = 0L;

    public void touchActivity() {
        mLastActivityElapsedMs = SystemClock.elapsedRealtime();
    }

    public long getLastActivityElapsedMs() {
        return mLastActivityElapsedMs;
    }

    public static RemoteMediaShareServer getInstance(Context context) {
        if (sInstance == null) {
            synchronized (RemoteMediaShareServer.class) {
                if (sInstance == null) {
                    sInstance = new RemoteMediaShareServer(context.getApplicationContext());
                }
            }
        }
        return sInstance;
    }

    private RemoteMediaShareServer(Context appContext) {
        mAppContext = appContext;
    }

    /** Synchronously binds a port if not already running and returns the bound port (0 on failure). */
    public synchronized int ensureStarted() {
        if (mRunning && mServerSocket != null && !mServerSocket.isClosed() && mBoundPort > 0) {
            return mBoundPort;
        }
        mServerSocket = null;
        mBoundPort = 0;
        for (int port = START_PORT; port < START_PORT + PORT_TRIES; port++) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(port));
                mServerSocket = ss;
                mBoundPort = port;
                break;
            } catch (Exception ignored) {
            }
        }
        if (mServerSocket == null) {
            Log.e(TAG, "Failed to bind share server port");
            return 0;
        }
        mRunning = true;
        touchActivity();
        final ServerSocket ss = mServerSocket;
        new Thread(new Runnable() {
            @Override
            public void run() {
                Log.i(TAG, "RemoteMediaShareServer listening on port " + mBoundPort);
                while (mRunning && !ss.isClosed()) {
                    try {
                        final Socket client = ss.accept();
                        mClientPool.execute(new Runnable() {
                            @Override
                            public void run() {
                                handleClient(client);
                            }
                        });
                    } catch (Exception e) {
                        if (mRunning) {
                            Log.w(TAG, "accept error: " + e.getMessage());
                        }
                    }
                }
            }
        }, "Aura-MediaShareServer").start();
        return mBoundPort;
    }

    /**
     * Shares a local file. If the file is an {@code .m3u8} playlist (such as an offline
     * downloaded episode), its parent directory is shared so sibling {@code .ts}/{@code .m4s}
     * segments resolve naturally relative to the playlist URL.
     */
    public String registerLocalFile(File file) {
        if (file == null || !file.exists() || !file.isFile()) return null;
        int port = ensureStarted();
        if (port <= 0) return null;
        String ip = AuraConfigHttpServer.getLocalIpv4Address();
        String id = shortId();
        String name = file.getName();
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".m3u8")) {
            File dir = file.getParentFile();
            if (dir == null || !dir.isDirectory()) return null;
            mEntries.put(id, new SharedEntry(null, dir, null, name, guessMimeType(name), -1L));
            return "http://" + ip + ":" + port + "/aura-share/dir/" + id + "/" + encodeSegment(name);
        }
        mEntries.put(id, new SharedEntry(file, null, null, name, guessMimeType(name), file.length()));
        touchActivity();
        return "http://" + ip + ":" + port + "/aura-share/file/" + id + "/" + encodeSegment(name);
    }

    /** Shares a {@code content://} URI from the Android Photo Picker or system file picker. */
    public String registerContentUri(Uri uri, String displayName, String mimeType) {
        if (uri == null) return null;
        int port = ensureStarted();
        if (port <= 0) return null;
        String resolvedName = !TextUtils.isEmpty(displayName) ? displayName : queryDisplayName(uri);
        String resolvedMime = !TextUtils.isEmpty(mimeType) ? mimeType : mAppContext.getContentResolver().getType(uri);
        if (TextUtils.isEmpty(resolvedName)) {
            resolvedName = "media" + extForMime(resolvedMime);
        } else if (!resolvedName.contains(".") && !TextUtils.isEmpty(resolvedMime)) {
            resolvedName = resolvedName + extForMime(resolvedMime);
        }
        if (TextUtils.isEmpty(resolvedMime)) {
            resolvedMime = guessMimeType(resolvedName);
        }
        long size = queryContentLength(uri);
        String id = shortId();
        mEntries.put(id, new SharedEntry(null, null, uri, resolvedName, resolvedMime, size));
        touchActivity();
        String ip = AuraConfigHttpServer.getLocalIpv4Address();
        return "http://" + ip + ":" + port + "/aura-share/uri/" + id + "/" + encodeSegment(resolvedName);
    }

    private void handleClient(Socket socket) {
        touchActivity();
        try {
            socket.setSoTimeout(60000);
            socket.setTcpNoDelay(true);
            InputStream rawIn = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            ByteArrayOutputStream headerBos = new ByteArrayOutputStream();
            int p3 = -1, p2 = -1, p1 = -1, c;
            while ((c = rawIn.read()) != -1) {
                headerBos.write(c);
                if (p3 == '\r' && p2 == '\n' && p1 == '\r' && c == '\n') break;
                p3 = p2;
                p2 = p1;
                p1 = c;
                if (headerBos.size() > 32768) break;
            }
            String headerStr = new String(headerBos.toByteArray(), StandardCharsets.UTF_8);
            if (headerStr.isEmpty()) return;

            String[] lines = headerStr.split("\\r?\\n");
            String[] req = lines[0].split(" ");
            String method = req.length > 0 ? req[0].toUpperCase(Locale.US) : "GET";
            String path = req.length > 1 ? req[1] : "/";
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);

            String rangeHeader = null;
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.US);
                    if ("range".equals(k)) {
                        rangeHeader = lines[i].substring(colon + 1).trim();
                    }
                }
            }

            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                sendSimple(out, 405, "Method Not Allowed");
                return;
            }
            boolean headOnly = "HEAD".equals(method);

            if (!path.startsWith("/aura-share/")) {
                sendSimple(out, 404, "Not Found");
                return;
            }
            // /aura-share/<kind>/<id>/<filename>
            String rest = path.substring("/aura-share/".length());
            String[] parts = rest.split("/", 3);
            if (parts.length < 2) {
                sendSimple(out, 404, "Not Found");
                return;
            }
            String kind = parts[0];
            String id = parts[1];
            String tail = parts.length >= 3 ? decodeSegment(parts[2]) : "";

            SharedEntry entry = mEntries.get(id);
            if (entry == null) {
                sendSimple(out, 404, "Not Found");
                return;
            }

            if ("dir".equals(kind) && entry.directory != null) {
                if (TextUtils.isEmpty(tail) || tail.contains("..") || tail.contains("/") || tail.contains("\\")) {
                    sendSimple(out, 403, "Forbidden");
                    return;
                }
                File target = new File(entry.directory, tail);
                if (!target.exists() || !target.isFile()) {
                    sendSimple(out, 404, "Not Found");
                    return;
                }
                serveFile(out, target, guessMimeType(target.getName()), rangeHeader, headOnly);
            } else if ("file".equals(kind) && entry.file != null) {
                if (!entry.file.exists() || !entry.file.isFile()) {
                    sendSimple(out, 404, "Not Found");
                    return;
                }
                serveFile(out, entry.file, entry.mimeType, rangeHeader, headOnly);
            } else if ("uri".equals(kind) && entry.uri != null) {
                serveContentUri(out, entry, rangeHeader, headOnly);
            } else {
                sendSimple(out, 404, "Not Found");
            }
        } catch (Exception ignored) {
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void serveFile(OutputStream out, File file, String mime, String rangeHeader, boolean headOnly)
            throws Exception {
        long totalLen = file.length();
        long[] range = parseRange(rangeHeader, totalLen);
        if (range == null) {
            sendRangeNotSatisfiable(out, totalLen);
            return;
        }
        boolean partial = rangeHeader != null && range[2] == 1L;
        long start = range[0];
        long end = range[1];
        long contentLen = end - start + 1L;

        writeMediaHeaders(out, partial, mime, totalLen, start, end, contentLen);
        if (headOnly) return;

        try (FileInputStream fis = new FileInputStream(file)) {
            if (start > 0L) {
                fis.getChannel().position(start);
            }
            streamCopy(fis, out, contentLen);
        }
    }

    private void serveContentUri(OutputStream out, SharedEntry entry, String rangeHeader, boolean headOnly)
            throws Exception {
        ContentResolver cr = mAppContext.getContentResolver();
        long totalLen = entry.knownLength;
        AssetFileDescriptor afd = null;
        try {
            afd = cr.openAssetFileDescriptor(entry.uri, "r");
            if (afd != null && afd.getLength() >= 0L) {
                totalLen = afd.getLength();
            }
        } catch (Exception ignored) {
        }

        if (totalLen <= 0L) {
            // Unknown length fallback (no range)
            if (afd != null) {
                try { afd.close(); } catch (Exception ignored) {}
                afd = null;
            }
            String headers = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: " + entry.mimeType + "\r\n"
                    + "Access-Control-Allow-Origin: *\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (headOnly) return;
            try (InputStream in = cr.openInputStream(entry.uri)) {
                if (in != null) streamCopy(in, out, Long.MAX_VALUE);
            }
            return;
        }

        long[] range = parseRange(rangeHeader, totalLen);
        if (range == null) {
            if (afd != null) {
                try { afd.close(); } catch (Exception ignored) {}
            }
            sendRangeNotSatisfiable(out, totalLen);
            return;
        }
        boolean partial = rangeHeader != null && range[2] == 1L;
        long start = range[0];
        long end = range[1];
        long contentLen = end - start + 1L;

        writeMediaHeaders(out, partial, entry.mimeType, totalLen, start, end, contentLen);
        if (headOnly) {
            if (afd != null) {
                try { afd.close(); } catch (Exception ignored) {}
            }
            return;
        }

        if (afd != null) {
            try (AssetFileDescriptor closeableAfd = afd;
                 FileInputStream fis = closeableAfd.createInputStream()) {
                skipFully(fis, start);
                streamCopy(fis, out, contentLen);
            }
        } else {
            try (InputStream in = cr.openInputStream(entry.uri)) {
                if (in != null) {
                    skipFully(in, start);
                    streamCopy(in, out, contentLen);
                }
            }
        }
    }

    private static void skipFully(InputStream in, long bytes) throws Exception {
        if (bytes <= 0L) return;
        if (in instanceof FileInputStream) {
            try {
                FileInputStream fis = (FileInputStream) in;
                long cur = fis.getChannel().position();
                fis.getChannel().position(cur + bytes);
                return;
            } catch (Exception ignored) {
            }
        }
        long remaining = bytes;
        byte[] skipBuf = new byte[16384];
        while (remaining > 0L) {
            long skipped = in.skip(remaining);
            if (skipped > 0L) {
                remaining -= skipped;
            } else {
                int r = in.read(skipBuf, 0, (int) Math.min(skipBuf.length, remaining));
                if (r < 0) break;
                remaining -= r;
            }
        }
    }

    private static void streamCopy(InputStream in, OutputStream out, long maxBytes) throws Exception {
        byte[] buf = new byte[64 * 1024];
        long remaining = maxBytes;
        while (remaining > 0L) {
            int toRead = (int) Math.min(buf.length, remaining);
            int n = in.read(buf, 0, toRead);
            if (n <= 0) break;
            out.write(buf, 0, n);
            if (maxBytes != Long.MAX_VALUE) {
                remaining -= n;
            }
        }
        out.flush();
    }

    /** Returns {@code [start, end, isPartial(0|1)]}, or {@code null} if invalid range. */
    private static long[] parseRange(String rangeHeader, long totalLen) {
        if (totalLen <= 0L) return new long[]{0L, 0L, 0L};
        if (TextUtils.isEmpty(rangeHeader) || !rangeHeader.toLowerCase(Locale.US).startsWith("bytes=")) {
            return new long[]{0L, totalLen - 1L, 0L};
        }
        String spec = rangeHeader.substring("bytes=".length()).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) spec = spec.substring(0, comma).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String sStart = spec.substring(0, dash).trim();
        String sEnd = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (sStart.isEmpty()) {
                long suffix = Long.parseLong(sEnd);
                if (suffix <= 0L) return null;
                start = Math.max(0L, totalLen - suffix);
                end = totalLen - 1L;
            } else {
                start = Long.parseLong(sStart);
                end = sEnd.isEmpty() ? (totalLen - 1L) : Math.min(totalLen - 1L, Long.parseLong(sEnd));
            }
            if (start < 0L || start >= totalLen || end < start) return null;
            return new long[]{start, end, 1L};
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeMediaHeaders(OutputStream out, boolean partial, String mime,
                                          long totalLen, long start, long end, long contentLen) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        sb.append("Content-Type: ").append(mime).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Content-Length: ").append(contentLen).append("\r\n");
        if (partial) {
            sb.append("Content-Range: bytes ").append(start).append('-').append(end)
                    .append('/').append(totalLen).append("\r\n");
        }
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static void sendSimple(OutputStream out, int code, String text) throws Exception {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        String h = "HTTP/1.1 " + code + " " + text + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.UTF_8));
        out.write(body);
        out.flush();
    }

    private static void sendRangeNotSatisfiable(OutputStream out, long totalLen) throws Exception {
        String h = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                + "Content-Range: bytes */" + totalLen + "\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(h.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = mAppContext.getContentResolver().query(
                uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        return last != null ? last : "";
    }

    private long queryContentLength(Uri uri) {
        try (Cursor c = mAppContext.getContentResolver().query(
                uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) {
        }
        try (AssetFileDescriptor afd = mAppContext.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            if (afd != null && afd.getLength() >= 0L) return afd.getLength();
        } catch (Exception ignored) {
        }
        return -1L;
    }

    public static String guessMimeType(String name) {
        if (TextUtils.isEmpty(name)) return "application/octet-stream";
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
        if (lower.endsWith(".ts")) return "video/mp2t";
        if (lower.endsWith(".mp4") || lower.endsWith(".m4s") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".avi")) return "video/x-msvideo";
        if (lower.endsWith(".flv")) return "video/x-flv";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".aac")) return "audio/aac";
        if (lower.endsWith(".flac")) return "audio/flac";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".ogg") || lower.endsWith(".opus")) return "audio/ogg";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".bmp")) return "image/bmp";
        if (lower.endsWith(".heic") || lower.endsWith(".heif")) return "image/heic";
        if (lower.endsWith(".apk")) return "application/vnd.android.package-archive";
        return "application/octet-stream";
    }

    private static String extForMime(String mime) {
        if (TextUtils.isEmpty(mime)) return "";
        String lower = mime.toLowerCase(Locale.US);
        if (lower.contains("jpeg") || lower.contains("jpg")) return ".jpg";
        if (lower.contains("png")) return ".png";
        if (lower.contains("webp")) return ".webp";
        if (lower.contains("gif")) return ".gif";
        if (lower.contains("heic")) return ".heic";
        if (lower.contains("mp4")) return lower.startsWith("audio/") ? ".m4a" : ".mp4";
        if (lower.contains("matroska")) return ".mkv";
        if (lower.contains("quicktime")) return ".mov";
        if (lower.contains("mpeg")) return ".mp3";
        if (lower.contains("flac")) return ".flac";
        if (lower.contains("wav")) return ".wav";
        if (lower.contains("aac")) return ".aac";
        if (lower.contains("ogg")) return ".ogg";
        if (lower.contains("android.package-archive")) return ".apk";
        return "";
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static String encodeSegment(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return "media";
        }
    }

    private static String decodeSegment(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }
}
