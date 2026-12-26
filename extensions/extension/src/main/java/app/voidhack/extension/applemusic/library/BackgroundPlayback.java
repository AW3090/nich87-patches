package app.voidhack.extension.applemusic.library;

import android.content.Context;

/** Controls playback when the user swipes Apple Music away from Recents. */
public final class BackgroundPlayback {
    private BackgroundPlayback() {}

    public static boolean keepPlaying(Context c) {
        return c.getSharedPreferences("voidhack_background", Context.MODE_PRIVATE).getBoolean("keep", true);
    }

    static void set(Context c, boolean on) {
        c.getSharedPreferences("voidhack_background", Context.MODE_PRIVATE).edit().putBoolean("keep", on).apply();
    }

    static String title(Context context) {
        return LibraryStrings.isJapanese(context) ? "アプリ終了後も再生を続ける" : "Keep playing after closing";
    }

    static String summary(Context context) {
        return LibraryStrings.isJapanese(context)
                ? "最近のアプリからスワイプして閉じても音楽の再生を続けます"
                : "Keep music playing after swiping Apple Music away from recent apps.";
    }
}
