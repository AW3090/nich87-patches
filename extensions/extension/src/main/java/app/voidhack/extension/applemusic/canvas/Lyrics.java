package app.voidhack.extension.applemusic.canvas;

import android.content.Context;
import app.voidhack.extension.applemusic.library.AppleLyricsSource;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Caches timed lyrics from Apple Music, with LRCLIB as a fallback. */
final class Lyrics {
    static final class Line {
        final long time;
        final String text;
        /** Null for sources with line timing only. */
        final List<long[]> words;
        Line(long time, String text) { this(time, text, null); }
        Line(long time, String text, List<long[]> words) { this.time = time; this.text = text; this.words = words; }
    }

    private static final Pattern LINE = Pattern.compile("\\[(\\d+):(\\d+(?:\\.\\d+)?)\\](.*)");
    static volatile List<Line> current = new ArrayList<>();
    private static volatile CanvasCache.Track wanted;

    static synchronized void clear() {
        wanted = null;
        current = new ArrayList<>();
    }

    private static synchronized void publish(CanvasCache.Track track, List<Line> parsed) {
        if (track == wanted) current = parsed;
    }

    static synchronized void load(Context context, CanvasCache.Track track) {
        wanted = track;
        current = new ArrayList<>();
        Context app = context.getApplicationContext();
        if (!CanvasSettings.lyricLine(app)) return;
        new Thread(() -> {
            try {
                if (track != wanted) return;
                File folder = new File(app.getFilesDir(), "voidhack_lyrics");
                folder.mkdirs();
                File saved = new File(folder, java.util.UUID.nameUUIDFromBytes(track.key.getBytes(StandardCharsets.UTF_8)) + ".lrc");
                File official = new File(folder, saved.getName().replace(".lrc", ".ttml"));
                List<Line> apple = apple(official, track.mediaId, track.title, track.artist, track.duration);
                if (!apple.isEmpty()) {
                    publish(track, apple);
                    return;
                }
                if (track != wanted || !CanvasSettings.lyricLine(app)) return;
                String lrc;
                if (saved.exists() && (saved.length() > 0
                        || System.currentTimeMillis() - saved.lastModified() < 14L * 86400000)) {
                    try (InputStream in = new FileInputStream(saved)) { lrc = read(in); }
                } else {
                    lrc = fetch(track.title, track.artist, track.duration);
                    publish(track, parse(lrc));
                    cache(saved, lrc);
                    return;
                }
                publish(track, parse(lrc));
            } catch (Exception e) {
                android.util.Log.w("Canvas", "lyrics failed", e);
            }
        }, "canvas-lyrics").start();
    }

    private static void cache(File file, String text) {
        try {
            File partial = File.createTempFile("lyrics", ".part", file.getParentFile());
            try {
                try (OutputStream out = new FileOutputStream(partial)) {
                    out.write(text.getBytes(StandardCharsets.UTF_8));
                }
                if (!partial.renameTo(file)) throw new IOException("Cannot save lyrics");
            } finally {
                partial.delete();
            }
        } catch (IOException | SecurityException e) {
            android.util.Log.w("Canvas", "Could not cache lyrics", e);
        }
    }

    // An Apple failure must still allow the fallback.
    private static List<Line> apple(File saved, String mediaId, String title, String artist, long durationMs) {
        try {
            if (saved.length() > 0) {
                try (InputStream in = new FileInputStream(saved)) { return AppleTtml.parse(read(in)); }
            }
            String ttml = AppleLyricsSource.fetch(mediaId, title, artist, durationMs);
            List<Line> lines = AppleTtml.parse(ttml);
            if (!lines.isEmpty()) cache(saved, ttml);
            return lines;
        } catch (Exception e) {
            android.util.Log.w("Canvas", "Apple lyrics failed", e);
            return new ArrayList<>();
        }
    }

    // An empty string means LRCLIB has no timed lyrics for this song.
    private static String fetch(String title, String artist, long durationMs) throws Exception {
        String url = "https://lrclib.net/api/get?track_name=" + URLEncoder.encode(title, "UTF-8")
            + "&artist_name=" + URLEncoder.encode(artist, "UTF-8")
            + (durationMs > 0 ? "&duration=" + durationMs / 1000 : "");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "nich87-patches-canvas");
        try {
            if (c.getResponseCode() == 404) return "";
            if (c.getResponseCode() != 200) throw new IOException("lyrics HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                JSONObject result = new JSONObject(read(in));
                return result.isNull("syncedLyrics") ? "" : result.optString("syncedLyrics");
            }
        } finally {
            c.disconnect();
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static List<Line> parse(String lrc) {
        List<Line> lines = new ArrayList<>();
        for (String raw : lrc.split("\n")) {
            Matcher m = LINE.matcher(raw.trim());
            if (m.matches()) lines.add(new Line(
                Long.parseLong(m.group(1)) * 60000 + (long) (Double.parseDouble(m.group(2)) * 1000), m.group(3).trim()));
        }
        return lines;
    }
}
