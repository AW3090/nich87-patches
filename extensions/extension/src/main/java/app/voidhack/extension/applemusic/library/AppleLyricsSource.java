package app.voidhack.extension.applemusic.library;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Looks up official TTML and song metadata through Apple Music. */
public final class AppleLyricsSource {
    private static final String BASE = "https://amp-api.music.apple.com/v1/catalog/";
    private static volatile String storefront;

    private static final Pattern CATALOG_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern CREDIT_SEPARATOR = Pattern.compile(
            "\\s*(?:[&,;]|\\s+(?:feat(?:uring)?|ft|with|x)\\.?\\s+|\\((?:feat(?:uring)?|ft|with)\\.?\\s+)\\s*");

    private AppleLyricsSource() {}

    public static boolean isCatalogId(String mediaId) {
        return mediaId != null && CATALOG_ID.matcher(mediaId).matches();
    }

    public static String recordingKey(String mediaId, String title, String artist, long durationMs) {
        return (mediaId == null ? "" : mediaId) + "\n" + title + "\n" + artist + "\n" + durationMs;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).trim()
                .toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    public static boolean sameTitle(String expected, String candidate) {
        String title = normalize(expected);
        return !title.isEmpty() && title.equals(normalize(candidate));
    }

    // Compare whole artist names. A shared word in two unrelated names is insufficient.
    public static boolean sameArtist(String expected, String candidate) {
        String left = normalize(expected), right = normalize(candidate);
        if (left.isEmpty() || right.isEmpty()) return false;
        if (left.equals(right)) return true;
        String[] a = CREDIT_SEPARATOR.split(left);
        String[] b = CREDIT_SEPARATOR.split(right);
        if (a.length == 0 || b.length == 0 || a[0].isEmpty() || !a[0].equals(b[0])) return false;
        if (a.length == 1 || b.length == 1) return true;
        if (a.length != b.length) return false;
        for (int i = 1; i < a.length; i++) {
            if (!a[i].replaceFirst("\\)$", "").equals(b[i].replaceFirst("\\)$", ""))) return false;
        }
        return true;
    }

    /** Returns an empty string if Apple Music has no lyrics for the song. */
    public static String fetch(String mediaId, String title, String artist, long durationMs)
            throws IOException, JSONException {
        UnavailableCatalog catalog = new UnavailableCatalog(new AtomicBoolean());
        if (storefront == null) storefront = catalog.resolveStorefront().storefront;
        String id = isCatalogId(mediaId)
            ? mediaId : search(catalog, title, artist, durationMs);
        if (id == null) return "";
        // Prefer word timing and fall back to line timing.
        for (String kind : new String[]{"syllable-lyrics", "lyrics"}) {
            try {
                JSONArray data = get(catalog, BASE + storefront + "/songs/" + id + "/" + kind).optJSONArray("data");
                JSONObject first = data == null ? null : data.optJSONObject(0);
                JSONObject attributes = first == null ? null : first.optJSONObject("attributes");
                String ttml = attributes == null ? "" : attributes.optString("ttml", "");
                if (!ttml.isEmpty()) return ttml;
            } catch (LibraryDaap.Failure failure) {
                if (failure.kind != LibraryDaap.Kind.HTTP || failure.status != 404) throw failure;
            }
        }
        return "";
    }

    /** Returns null if the song cannot be identified. */
    public static Boolean hasAnimatedArt(String mediaId, String title, String artist, long durationMs)
            throws IOException, JSONException {
        UnavailableCatalog catalog = new UnavailableCatalog(new AtomicBoolean());
        if (storefront == null) storefront = catalog.resolveStorefront().storefront;
        String id = isCatalogId(mediaId)
            ? mediaId : search(catalog, title, artist, durationMs);
        if (id == null) return null;
        JSONObject root = get(catalog, BASE + storefront + "/songs/" + id + "?include=albums&extend=editorialVideo");
        JSONObject albums = root.getJSONArray("data").getJSONObject(0)
            .getJSONObject("relationships").getJSONObject("albums");
        JSONObject attributes = albums.getJSONArray("data").getJSONObject(0).optJSONObject("attributes");
        JSONObject video = attributes == null ? null : attributes.optJSONObject("editorialVideo");
        if (video == null) return false;
        for (String key : new String[] {"motionDetailTall", "motionDetailSquare",
                "motionTallVideo3x4", "motionSquareVideo1x1"})
            if (video.has(key)) return true;
        return false;
    }

    /** Returns Apple's BPM, key and beat data, or null if unavailable. */
    public static JSONObject analysis(String mediaId, String title, String artist, long durationMs)
            throws IOException, JSONException {
        UnavailableCatalog catalog = new UnavailableCatalog(new AtomicBoolean());
        if (storefront == null) storefront = catalog.resolveStorefront().storefront;
        String id = isCatalogId(mediaId)
            ? mediaId : search(catalog, title, artist, durationMs);
        if (id == null) return null;
        JSONObject root;
        try {
            root = get(catalog, BASE + storefront + "/songs/" + id + "?include=audio-analysis");
        } catch (LibraryDaap.Failure failure) {
            if (failure.kind != LibraryDaap.Kind.HTTP || failure.status != 404) throw failure;
            return null;
        }
        JSONObject song = first(root);
        JSONObject relationships = song == null ? null : song.optJSONObject("relationships");
        JSONObject analysis = first(relationships == null ? null : relationships.optJSONObject("audio-analysis"));
        return analysis == null ? null : analysis.optJSONObject("attributes");
    }

    private static JSONObject first(JSONObject parent) {
        JSONArray data = parent == null ? null : parent.optJSONArray("data");
        return data == null ? null : data.optJSONObject(0);
    }

    // Require matching credits and a duration within three seconds.
    private static String search(UnavailableCatalog catalog, String title, String artist, long durationMs)
            throws IOException, JSONException {
        if (durationMs <= 0) return null;
        JSONObject root = get(catalog, BASE + storefront + "/search?types=songs&limit=10&term="
            + URLEncoder.encode(title + " " + artist, "UTF-8"));
        for (UnavailableModels.ReplacementOption option : UnavailableCatalog.parseSearchResponse(root, false)) {
            JSONObject item = find(root, option.catalogId);
            JSONObject a = item == null ? null : item.optJSONObject("attributes");
            if (a != null && sameTitle(title, a.optString("name"))
                    && sameArtist(artist, a.optString("artistName"))
                    && a.optLong("durationInMillis") > 0
                    && Math.abs(a.optLong("durationInMillis") - durationMs) <= 3000) return option.catalogId;
        }
        return null;
    }

    private static JSONObject find(JSONObject root, String id) throws JSONException {
        JSONArray data = root.getJSONObject("results").getJSONObject("songs").getJSONArray("data");
        for (int i = 0; i < data.length(); i++)
            if (id.equals(data.getJSONObject(i).optString("id"))) return data.getJSONObject(i);
        return null;
    }

    private static JSONObject get(UnavailableCatalog catalog, String url) throws IOException, JSONException {
        return new JSONObject(new String(catalog.ampGet("lyrics", url), StandardCharsets.UTF_8));
    }
}
