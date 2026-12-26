package app.voidhack.extension.applemusic.library;

import static app.voidhack.extension.applemusic.library.MusicReflection.call;
import static app.voidhack.extension.applemusic.library.MusicReflection.text;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Each downloaded song has a title, artist, duration in milliseconds and catalog ID. */
public final class CanvasDownloads {
    public static List<String[]> downloaded() throws Exception {
        List<String[]> result = new ArrayList<>();
        for (Object song : MusicLibrary.readSongs(new AtomicBoolean())) {
            if (!(Boolean) call(song, "isDownloaded")) continue;
            long duration = ((Number) call(song, "getPlaybackDuration")).longValue();
            if (duration > 0 && duration < 10000) duration *= 1000; // Some sources report seconds.
            result.add(new String[] {text(song, "getTitle"), text(song, "getArtistName"), Long.toString(duration),
                    text(song, "getSubscriptionStoreId").trim()});
        }
        return result;
    }

    private CanvasDownloads() {}
}
