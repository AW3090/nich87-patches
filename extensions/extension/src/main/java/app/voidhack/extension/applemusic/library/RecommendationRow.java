package app.voidhack.extension.applemusic.library;

import android.app.Activity;
import android.util.Log;

import java.lang.ref.WeakReference;

public final class RecommendationRow {
    private static WeakReference<Activity> owner = new WeakReference<>(null);
    private static Object callback;
    private static int title;

    private RecommendationRow() {}

    public static void attach(Object fragment) {
        try {
            Activity activity = (Activity) MusicReflection.call(fragment, "getActivity");
            if (activity == null || owner.get() == activity) return;
            WeakReference<Activity> reference = new WeakReference<>(activity);
            title = LibraryStrings.id(activity, "string", "voidhack_library_rec_title");
            callback = MusicReflection.action(() -> {
                Activity current = reference.get();
                if (current != null && !current.isFinishing() && !current.isDestroyed()) {
                    new RecommendationPage(current);
                }
            });
            owner = reference;
        } catch (ReflectiveOperationException | RuntimeException e) {
            title = 0;
            Log.w("MusicRecommendations", "Library section unavailable", e);
        }
    }

    public static int titleId() { return title; }
    public static Object action() { return callback; }
}
