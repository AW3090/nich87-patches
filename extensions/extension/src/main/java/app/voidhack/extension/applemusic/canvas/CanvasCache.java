package app.voidhack.extension.applemusic.canvas;

import android.content.Context;
import android.net.Uri;
import app.voidhack.extension.applemusic.library.AppleLyricsSource;
import app.voidhack.extension.applemusic.library.CanvasDownloads;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;

/** Stores Canvas videos in private app storage. */
public final class CanvasCache {
    private static final long RETRY_MISS_MS = 14L * 24 * 60 * 60 * 1000;

    private static File folder(Context c) {
        File folder = new File(c.getFilesDir(), "voidhack_canvas");
        folder.mkdirs();
        return folder;
    }

    static final class Track {
        final String mediaId, title, artist, key, cacheName;
        final long duration;

        Track(String mediaId, String title, String artist, long duration) {
            this.mediaId = mediaId;
            this.title = title;
            this.artist = artist;
            this.duration = duration;
            key = AppleLyricsSource.recordingKey(mediaId, title, artist, duration);
            cacheName = AppleLyricsSource.isCatalogId(mediaId)
                    ? hash("song:" + mediaId) : fallbackName(title, artist, duration);
        }
    }

    private static String fallbackName(String title, String artist, long duration) {
        String key = (title.trim() + "\n" + artist.trim()).toLowerCase(Locale.ROOT);
        return hash(duration > 0 ? key + "\n" + duration / 1000 : key);
    }

    private static String hash(String key) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-1").digest(key.getBytes(StandardCharsets.UTF_8));
            return new java.math.BigInteger(1, hash).toString(16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String get(Context c, Track track) {
        File saved = new File(folder(c), track.cacheName + ".mp4");
        if (saved.length() == 0) return null;
        saved.setLastModified(System.currentTimeMillis());
        return Uri.fromFile(saved).toString();
    }

    // Run off the main thread. Deleting downloaded Canvases must also stop playback and queue saves.
    static boolean canSave(Context c, Track track, boolean manual) throws Exception {
        if (!manual && !CanvasSettings.preferences(c).getBoolean("offline", true)) return false;
        if (CanvasSettings.preferences(c).getBoolean("auto_sync", true)) return true;
        return !manual && !downloaded().contains(track.cacheName);
    }

    static void save(Context c, SpotifyToken.Session session, Track track, String url, boolean manual) throws Exception {
        if (!session.current(c)) return;
        File target = new File(folder(c), track.cacheName + ".mp4");
        if (target.length() > 0 || !canSave(c, track, manual) || !CanvasSettings.networkAllowed(c)) return;
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(15000);
        File part = File.createTempFile("canvas", ".part", folder(c));
        try {
            if (!session.current(c) || !CanvasSettings.networkAllowed(c)) return;
            int status = connection.getResponseCode();
            if (status != 200) throw new CanvasFailure("download_http", status);
            if (!session.current(c)) return;
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[16384];
                long checkAt = 0;
                for (int n; (n = in.read(buffer)) > 0; ) {
                    if (!session.current(c)) return;
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now >= checkAt) {
                        if (!CanvasSettings.networkAllowed(c)) return;
                        checkAt = now + 250;
                    }
                    out.write(buffer, 0, n);
                }
            }
            // Deletion can race an in-flight download. Recheck before publishing the file.
            synchronized (CanvasCache.class) {
                if (!canSave(c, track, manual) || !CanvasSettings.networkAllowed(c)) return;
                synchronized (SpotifyToken.class) {
                    if (!session.current(c)) return;
                    if (!part.renameTo(target)) throw new CanvasFailure("save_failed");
                }
            }
            trim(c);
        } finally {
            part.delete();
            connection.disconnect();
        }
    }

    /** Look up and save one song off the main thread. */
    static void fetch(Context c, SpotifyToken.Session session, Track track, boolean manual) throws Exception {
        if (!session.current(c)) return;
        File miss = new File(folder(c), track.cacheName + ".none");
        if (get(c, track) != null || System.currentTimeMillis() - miss.lastModified() < RETRY_MISS_MS) return;
        if (!canSave(c, track, manual) || !CanvasSettings.networkAllowed(c)) return;
        if (!session.current(c)) return;
        String url = SpotifyCanvasClient.find(c, session.token, track.title, track.artist, track.duration);
        if (!session.current(c) || !CanvasSettings.networkAllowed(c)) return;
        if (url != null) save(c, session, track, url, manual);
        else synchronized (CanvasCache.class) {
            if (!canSave(c, track, manual)) return;
            synchronized (SpotifyToken.class) {
                if (!session.current(c)) return;
                try (OutputStream out = new FileOutputStream(miss)) { out.write(1); }
            }
        }
        if (session.current(c)) Thread.sleep(2000); // Pace requests to avoid rate limiting.
    }

    static int limitMb(Context c) {
        return CanvasSettings.preferences(c).getInt("limit_mb", 500);
    }

    // Always read a fresh snapshot before selecting files for deletion. The queue may omit IDs or durations.
    private static Set<String> downloaded() throws Exception {
        Set<String> names = new HashSet<>();
        for (String[] song : CanvasDownloads.downloaded()) {
            if (AppleLyricsSource.isCatalogId(song[3])) names.add(hash("song:" + song[3]));
            names.add(fallbackName(song[0], song[1], Long.parseLong(song[2])));
            names.add(fallbackName(song[0], song[1], 0));
        }
        return names;
    }

    private static List<File> files(Context c, Set<String> downloaded, boolean wantDownloaded) {
        List<File> result = new ArrayList<>();
        File[] all = folder(c).listFiles();
        if (all != null) for (File f : all) {
            String name = f.getName();
            if (!name.endsWith(".mp4") && !name.endsWith(".none")) continue;
            if (downloaded.contains(name.substring(0, name.lastIndexOf('.'))) == wantDownloaded) result.add(f);
        }
        return result;
    }

    private static long total(List<File> files) {
        long total = 0;
        for (File f : files) total += f.length();
        return total;
    }

    /** Bytes used by songs that are only streamed. */
    static synchronized long onlineSize(Context c) throws Exception {
        return total(files(c, downloaded(), false));
    }

    /** Deletes one group and returns the number of bytes freed. */
    static synchronized long clear(Context c, boolean downloadedSongs) throws Exception {
        long freed = 0;
        for (File f : files(c, downloaded(), downloadedSongs)) {
            long length = f.length();
            if (f.delete()) freed += length;
        }
        return freed;
    }

    /** Evict the least recently viewed online videos first. Keep downloaded songs. */
    static synchronized void trim(Context c) {
        long limit = limitMb(c) * 1024L * 1024L;
        File[] all = folder(c).listFiles();
        if (all == null || total(Arrays.asList(all)) <= limit) return;
        try {
            List<File> online = files(c, downloaded(), false);
            online.sort(Comparator.comparingLong(File::lastModified));
            long used = total(online);
            for (File f : online) {
                if (used <= limit) break;
                long length = f.length();
                // Keep .none markers so we remember missing videos.
                if (f.getName().endsWith(".mp4") && f.delete()) used -= length;
            }
        } catch (Exception e) {
            // Leave all files intact when the library is unavailable.
            android.util.Log.w("Canvas", "trim failed", e);
        }
    }
}
