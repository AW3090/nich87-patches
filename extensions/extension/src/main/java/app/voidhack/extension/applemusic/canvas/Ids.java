package app.voidhack.extension.applemusic.canvas;

import android.content.Context;
import java.util.HashMap;
import java.util.Map;

/** Caches resource IDs to avoid looking them up on every frame. */
final class Ids {
    private static final Map<String, Integer> CACHE = new HashMap<>();

    private Ids() {}

    static int of(Context context, String name) {
        Integer id = CACHE.get(name);
        if (id == null) {
            id = context.getResources().getIdentifier(name, "id", context.getPackageName());
            // Retry missing IDs because a later layout may supply them.
            if (id != 0) CACHE.put(name, id);
        }
        return id;
    }
}
