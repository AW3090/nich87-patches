package app.voidhack.extension.applemusic.quality;

import android.content.Context;

import app.voidhack.extension.applemusic.library.LibraryStrings;

final class DownsampleText {
    private DownsampleText() {}

    static String get(Context context, String key) {
        boolean ja = LibraryStrings.isJapanese(context);
        return switch (key) {
            case "title" -> ja ? "出力機器に合わせてサンプルレートを制限" : "Limit playback sample rate";
            case "desc" -> ja
                    ? "曲のサンプルレートが出力機器の対応上限を超える場合、対応範囲内のストリームを選択します。次の曲から適用されます。"
                    : "If a song’s sample rate exceeds what your output device supports, choose a stream "
                            + "within the supported range. Applies from the next song.";
            default -> key;
        };
    }
}
