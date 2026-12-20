package app.voidhack.extension.applemusic.library;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.widget.Toast;

import java.util.List;

final class SmartPlaylistStore {
    private static volatile long revision;

    private SmartPlaylistStore() {}

    static long revision() { return revision; }

    static String artworkUrl(Context context, SmartPlaylist rule) {
        var file = SmartPlaylistArtwork.file(context, rule.id);
        return file == null ? null : android.net.Uri.fromFile(file).toString();
    }

    static void artworkChanged() { revision++; }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("voidhack_smart_playlists", Context.MODE_PRIVATE);
    }

    static List<SmartPlaylist> saved(Context context) {
        return SmartPlaylist.decode(preferences(context).getString("rules", "[]"));
    }

    // All editor and delete callbacks run on the main thread. Read the latest rules
    // before changing one so a stale editor cannot overwrite unrelated changes.
    static boolean update(Context context, SmartPlaylist current, SmartPlaylist replacement) {
        try {
            List<SmartPlaylist> rules = saved(context);
            if (current == null) {
                rules.add(replacement);
            } else {
                int i = 0;
                while (i < rules.size() && !rules.get(i).id.equals(current.id)) i++;
                if (i == rules.size()) return false;
                if (replacement == null) rules.remove(i);
                else rules.set(i, replacement);
            }
            preferences(context).edit().putString("rules", SmartPlaylist.encode(rules)).apply();
            revision++;
            if (replacement == null) SmartPlaylistArtwork.remove(context, current.id);
            return true;
        } catch (RuntimeException error) {
            Log.w("SmartPlaylists", "Cannot update saved rules", error);
            Toast.makeText(context, LibraryStrings.text(context, "smart_storage_failed"), Toast.LENGTH_LONG).show();
            return false;
        }
    }
}
