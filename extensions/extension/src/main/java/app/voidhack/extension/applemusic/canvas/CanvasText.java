package app.voidhack.extension.applemusic.canvas;

import android.content.Context;

import app.voidhack.extension.applemusic.library.LibraryStrings;

import java.net.SocketTimeoutException;
import java.util.Locale;

final class CanvasText {
    private CanvasText() {}

    static String get(Context context, String key) {
        boolean ja = LibraryStrings.isJapanese(context);
        return switch (key) {
            case "enable" -> ja ? "Canvasを有効にする" : "Enable Canvas";
            case "enable_d" -> ja
                    ? "「再生中」画面でSpotifyの短い動画を繰り返し再生します。Apple Musicのアニメーションアートワークがある場合は、そちらを優先します。"
                    : "Show short loops from Spotify in Now Playing. Apple Music animated artwork takes priority.";
            case "hide" -> ja ? "再生コントロールを自動的に隠す" : "Auto-hide controls";
            case "hide_d" -> ja
                    ? "5秒後に再生コントロールを隠します。画面をタップすると再び表示されます。"
                    : "Hide the controls after 5 seconds. Tap to show them again.";
            case "status" -> ja ? "ステータスバーを隠す" : "Hide status bar";
            case "status_d" -> ja
                    ? "Canvasの再生中はステータスバーを隠します。"
                    : "Hide the status bar while Canvas is playing.";
            case "need_login" -> ja
                    ? "新しいCanvasを読み込むにはSpotifyにログインしてください。"
                    : "Log in to Spotify to load new Canvases.";
            case "saver" -> ja ? "バッテリーセーバー使用中は一時停止" : "Pause in Battery Saver";
            case "saver_d" -> ja
                    ? "バッテリーセーバーがオンの間は、Canvasのダウンロードと再生を一時停止します。"
                    : "Pause Canvas downloads and playback while Battery Saver is on.";
            case "wide" -> ja
                    ? "タブレットや横向きの画面でもCanvasを表示"
                    : "Show Canvas on tablets and in landscape";
            case "wide_d" -> ja ? "アートワークの枠内でCanvasを再生します。" : "Play Canvas inside the artwork frame.";
            case "seek" -> ja ? "画面の端を長押しして早送り・巻き戻し" : "Hold an edge to seek";
            case "seek_d" -> ja
                    ? "画面の左端を長押しすると巻き戻し、右端を長押しすると早送りします。"
                    : "Hold the left edge to rewind or the right edge to fast-forward.";
            case "delete_dl" -> ja
                    ? "ダウンロード済みの曲のCanvasを削除"
                    : "Delete Canvases for downloaded songs";
            case "delete_dl_d" -> ja
                    ? "手動でダウンロードを開始するまで、自動ダウンロードを一時停止します。"
                    : "Automatic downloads will pause until you start a manual download.";
            case "online" -> ja ? "ストリーミング再生した曲のCanvas" : "Canvases for streamed songs";
            case "limit" -> ja ? "保存容量の上限：%s" : "Storage limit: %s";
            case "used" -> ja ? "使用中の容量：%s" : "Space used: %s";
            case "swipe" -> ja ? "スワイプで曲を切り替える" : "Swipe to change songs";
            case "swipe_d" -> ja ? "アートワークを左右にスワイプします。" : "Swipe left or right on the artwork.";
            case "wifi" -> ja ? "Wi-Fiのみ" : "Wi-Fi only";
            case "wifi_d" -> ja
                    ? "Canvasの再生とダウンロードにはWi-Fiのみを使用します。手動ダウンロードにも適用されます。"
                    : "Use Wi-Fi for Canvas playback and downloads, including manual downloads.";
            case "network" -> ja
                    ? "Canvasをダウンロードするにはインターネットに接続してください。"
                    : "Connect to the internet to download Canvases.";
            case "wifi_required" -> ja
                    ? "「Wi-Fiのみ」がオンです。従量制ではないWi-Fiに接続してください。"
                    : "Wi-Fi only is on. Connect to an unmetered Wi-Fi network.";
            case "toasts" -> ja ? "ステータスメッセージを表示" : "Show status messages";
            case "toasts_d" -> ja
                    ? "問題の原因を調べられるように、検索結果やエラーを表示します。"
                    : "Show lookup results and errors for troubleshooting.";
            case "playback" -> ja ? "再生" : "Playback";
            case "account" -> ja ? "Spotifyアカウント" : "Spotify account";
            case "login" -> ja ? "Spotifyにログイン" : "Log in to Spotify";
            case "in" -> ja ? "ログイン済み" : "Logged in";
            case "out" -> ja ? "未ログイン" : "Not logged in";
            case "logout" -> ja ? "Spotifyからログアウト" : "Log out of Spotify";
            case "login_done" -> ja ? "Spotifyにログインしました" : "Logged in to Spotify";
            case "logout_done" -> ja ? "Spotifyからログアウトしました" : "Logged out of Spotify";
            case "login_failed" -> ja
                    ? "Spotifyにログインできませんでした。もう一度お試しください。"
                    : "Could not log in to Spotify. Please try again.";
            case "login_cancelled" -> ja ? "Spotifyへのログインをキャンセルしました" : "Spotify login cancelled";
            case "login_timeout" -> ja
                    ? "Spotifyへのログインがタイムアウトしました。もう一度お試しください。"
                    : "Spotify login timed out. Please try again.";
            case "found" -> ja ? "Canvasが見つかりました" : "Canvas found";
            case "missing" -> ja ? "この曲のCanvasはありません" : "No Canvas for this song";
            case "error" -> ja ? "Canvasを読み込めませんでした。" : "Could not load Canvas.";
            case "timeout" -> ja
                    ? "Canvasの読み込みがタイムアウトしました。もう一度お試しください。"
                    : "Loading Canvas timed out. Please try again.";
            case "session_ended" -> ja ? "Spotifyのセッションが終了しました。" : "Your Spotify session has ended.";
            case "rate_limit" -> ja
                    ? "Spotifyのリクエスト上限に達しました。%d秒後にもう一度お試しください。"
                    : "Spotify request limit reached. Try again in %d s.";
            case "search_failed" -> ja ? "Spotifyで曲を検索できませんでした。" : "Could not search Spotify.";
            case "search_http" -> ja ? "Spotifyで曲を検索できませんでした（HTTP %d）。" : "Spotify search failed (HTTP %d).";
            case "canvas_http" -> ja ? "Canvasを取得できませんでした（HTTP %d）。" : "Canvas lookup failed (HTTP %d).";
            case "download_http" -> ja ? "Canvasをダウンロードできませんでした（HTTP %d）。" : "Canvas download failed (HTTP %d).";
            case "save_failed" -> ja ? "Canvasを保存できませんでした。" : "Could not save Canvas.";
            case "offline_header" -> ja ? "オフライン" : "Offline";
            case "offline" -> ja ? "オフライン再生用に保存" : "Save for offline playback";
            case "offline_d" -> ja
                    ? "再生した曲やダウンロードした曲のCanvasを保存します。"
                    : "Save Canvases for songs you play or download.";
            case "sync" -> ja
                    ? "ダウンロード済みの曲のCanvasを一括保存"
                    : "Download Canvases for downloaded songs";
            case "sync_d" -> ja
                    ? "自動ダウンロードを再開し、ダウンロード済みの曲を確認します。"
                    : "Resume automatic downloads and check your downloaded songs.";
            case "syncing" -> ja ? "Canvasをダウンロード中…" : "Downloading Canvases…";
            case "synced" -> ja ? "%2$d曲中%1$d曲を確認しました" : "Songs checked: %1$d/%2$d";
            case "sync_failed" -> ja
                    ? "オフライン再生用のCanvasをダウンロードできませんでした。"
                    : "Could not download Canvases for offline playback.";
            case "clear" -> ja ? "Canvasのキャッシュを削除" : "Clear cached Canvases";
            case "cleared" -> ja ? "%sを削除しました" : "Deleted %s";
            case "clear_failed" -> ja ? "Canvasを削除できませんでした。" : "Could not delete Canvases.";
            case "lyric", "lyric_line" -> ja ? "曲に合わせて歌詞を表示" : "Show timed lyrics";
            case "lyric_d", "lyric_line_sub" -> ja
                    ? "アーティスト名の下に歌詞を表示します。Apple Musicに同期歌詞がない場合は、曲名、アーティスト名、曲の長さをLRCLIBに送信します。"
                    : "Show lyrics below the artist. If Apple Music has no timed lyrics, send the song title, artist and duration to LRCLIB.";
            case "lyrics_unavailable" -> ja ? "歌詞ボタンが見つかりません。" : "Could not find the lyrics button.";
            case "lyrics_failed" -> ja ? "歌詞を開けませんでした。" : "Could not open lyrics.";
            case "handle" -> ja ? "ドラッグハンドルを隠す" : "Hide the drag handle";
            case "handle_d" -> ja
                    ? "「再生中」画面の上部にあるハンドルを隠します。"
                    : "Hide the handle at the top of Now Playing.";
            default -> throw new IllegalArgumentException(key);
        };
    }

    static String format(Context context, String key, Object... arguments) {
        return String.format(Locale.ROOT, get(context, key), arguments);
    }

    static String network(Context context) {
        return get(context, CanvasSettings.preferences(context).getBoolean("wifi_only", true) ? "wifi_required" : "network");
    }

    static String loginFailure(Context context, SpotifyToken.Failure reason) {
        return get(context, switch (reason) {
            case CANCELLED -> "login_cancelled";
            case TIMEOUT -> "login_timeout";
            default -> "login_failed";
        });
    }

    static String error(Context context, Exception error, String fallback) {
        if (error instanceof SocketTimeoutException) return get(context, "timeout");
        if (error instanceof CanvasFailure failure) {
            if ("network".equals(failure.key)) return network(context);
            return format(context, failure.key, failure.arguments);
        }
        return get(context, fallback);
    }
}
