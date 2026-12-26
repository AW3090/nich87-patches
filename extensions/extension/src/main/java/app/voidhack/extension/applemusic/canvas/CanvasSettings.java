package app.voidhack.extension.applemusic.canvas;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import app.voidhack.extension.applemusic.appearance.SettingsPage;
import app.voidhack.extension.applemusic.library.PatchSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class CanvasSettings {
    static SharedPreferences preferences(Context c) {
        return c.getSharedPreferences("voidhack_canvas", Context.MODE_PRIVATE);
    }

    static boolean loggedIn(Context c) {
        return preferences(c).getBoolean("logged_in", false);
    }

    /** Whether Battery Saver should pause Canvas. */
    static boolean pausedBySaver(Context c) {
        android.os.PowerManager power = (android.os.PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return preferences(c).getBoolean("saver_off", false) && power.isPowerSaveMode();
    }

    static boolean networkAllowed(Context c) {
        ConnectivityManager manager = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) return false;
        Network active = manager.getActiveNetwork();
        if (active == null) return false;
        NetworkCapabilities network = manager.getNetworkCapabilities(active);
        if (network == null || !network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false;
        return !preferences(c).getBoolean("wifi_only", true)
                || network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !manager.isActiveNetworkMetered();
    }

    public static boolean lyricLine(Context c) {
        return preferences(c).getBoolean("lyric_line", false);
    }

    public static void setLyricLine(Context c, boolean on) {
        preferences(c).edit().putBoolean("lyric_line", on).apply();
        CanvasController.reload();
    }

    public static boolean holdSeek(Context c) {
        return preferences(c).getBoolean("hold_seek", true);
    }

    public static void setHoldSeek(Context c, boolean on) {
        preferences(c).edit().putBoolean("hold_seek", on).apply();
    }

    public static String text(Context c, String key) {
        return CanvasText.get(c, key);
    }

    public static void open(Activity activity) {
        SharedPreferences p = preferences(activity);
        SettingsPage page = new SettingsPage(activity, "Spotify Canvas", PatchSettings.label(activity, "back"));
        LinearLayout group = page.addListGroup(page.createScrollBody());
        List<View> needLogin = new ArrayList<>();
        ArrayList<View> accountStatus = new ArrayList<>();
        Runnable lock = () -> {
            boolean in = p.getBoolean("logged_in", false);
            for (View view : accountStatus) {
                if (view instanceof TextView) ((TextView) view).setText(CanvasText.get(activity, in ? "in" : "out"));
            }
            for (View row : needLogin) setRowEnabled(row, in);
        };
        Consumer<SpotifyToken.Failure> failed = reason -> {
            if (activity.isDestroyed() || activity.isFinishing()) return;
            lock.run();
            Toast.makeText(activity, CanvasText.loginFailure(activity, reason), Toast.LENGTH_SHORT).show();
        };
        toggle(page, group, p, "enabled", true, CanvasText.get(activity, "enable"), CanvasText.get(activity, "enable_d"));
        toggle(page, group, p, "lyric_line", false, CanvasText.get(activity, "lyric_line"),
                CanvasText.get(activity, "lyric_line_sub"));
        needLogin.add(toggle(page, group, p, "auto_hide", true, CanvasText.get(activity, "hide"), CanvasText.get(activity, "hide_d")));
        needLogin.add(toggle(page, group, p, "wifi_only", true, CanvasText.get(activity, "wifi"), CanvasText.get(activity, "wifi_d")));
        needLogin.add(toggle(page, group, p, "saver_off", false, CanvasText.get(activity, "saver"), CanvasText.get(activity, "saver_d")));
        needLogin.add(toggle(page, group, p, "wide_canvas", false, CanvasText.get(activity, "wide"), CanvasText.get(activity, "wide_d")));
        needLogin.add(toggle(page, group, p, "toasts", true, CanvasText.get(activity, "toasts"), CanvasText.get(activity, "toasts_d")));

        needLogin.add(toggle(page, group, p, "offline", true, CanvasText.get(activity, "offline"), CanvasText.get(activity, "offline_d")));

        page.addActionRow(group, CanvasText.get(activity, "delete_dl"), CanvasText.get(activity, "delete_dl_d"), () -> {
            // Manual sync resumes automatic downloads.
            p.edit().putBoolean("auto_sync", false).apply();
            clear(activity, true, null);
        });
        needLogin.add(group.getChildAt(group.getChildCount() - 1));
        lock.run();

        LinearLayout body = (LinearLayout) group.getParent();
        body.addView(page.sectionHeader(CanvasText.get(activity, "playback")), 0);
        TextView note = page.text(CanvasText.get(activity, "need_login"), 13, false, page.secondary);
        int side = page.dp(4);
        note.setPadding(side, side, side, side);
        body.addView(note, 0);
        body.addView(page.sectionHeader(CanvasText.get(activity, "offline_header")));
        LinearLayout saved = page.addListGroup(body);
        page.addActionRow(saved, CanvasText.get(activity, "sync"), CanvasText.get(activity, "sync_d"),
                () -> {
                    if (!networkAllowed(activity)) {
                        Toast.makeText(activity, CanvasText.network(activity), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    SpotifyToken.get(activity, true, session -> {
                        p.edit().putBoolean("auto_sync", true).apply();
                        lock.run();
                        Toast.makeText(activity, CanvasText.get(activity, "syncing"), Toast.LENGTH_SHORT).show();
                        CanvasSync.start(activity, session, true);
                    }, failed);
                });
        body.addView(page.sectionHeader(CanvasText.get(activity, "online")));
        cacheControls(page, page.addListGroup(body));
        View accountHeader = page.sectionHeader(CanvasText.get(activity, "account"));
        body.addView(accountHeader);
        LinearLayout account = page.addListGroup(body);
        String status = CanvasText.get(activity, p.getBoolean("logged_in", false) ? "in" : "out");
        page.addActionRow(account, CanvasText.get(activity, "login"), status,
                () -> SpotifyToken.get(activity, true, session -> {
                    lock.run();
                    CanvasController.reload();
                    Toast.makeText(activity, CanvasText.get(activity, "login_done"), Toast.LENGTH_SHORT).show();
                }, failed));
        account.findViewsWithText(accountStatus, status, View.FIND_VIEWS_WITH_TEXT);
        page.addActionRow(account, CanvasText.get(activity, "logout"), null, () -> {
            SpotifyToken.clear();
            p.edit().putBoolean("logged_in", false).apply();
            clearSpotifyCookies();
            lock.run();
            CanvasController.reload();
            Toast.makeText(activity, CanvasText.get(activity, "logout_done"), Toast.LENGTH_SHORT).show();
        });
        // Place the account section between the note and playback settings.
        body.removeView(accountHeader);
        body.removeView(account);
        body.addView(accountHeader, 1);
        body.addView(account, 2);
    }

    // Limit online videos to 50 MB through 1 GB and offer a clear action.
    private static void cacheControls(SettingsPage page, LinearLayout group) {
        Activity a = page.activity;
        TextView label = page.text("", 16, false, page.primary);
        int pad = Math.round(10 * a.getResources().getDisplayMetrics().density);
        label.setPadding(0, pad, 0, pad);
        group.addView(label);
        long[] used = {-1};
        SeekBar bar = new SeekBar(a);
        bar.setMax(19);
        bar.setProgress(Math.max(0, Math.min(19, CanvasCache.limitMb(a) / 50 - 1)));
        bar.setProgressTintList(ColorStateList.valueOf(page.accent));
        bar.setThumbTintList(ColorStateList.valueOf(page.accent));
        Runnable show = () -> {
            int mb = megabytes(bar.getProgress());
            label.setText(CanvasText.format(a, "limit", mb == 1024 ? "1 GB" : mb + " MB") + "\n"
                    + CanvasText.format(a, "used", used[0] < 0 ? "…" : Formatter.formatShortFileSize(a, used[0])));
        };
        Runnable refresh = () -> new Thread(() -> {
            try {
                long size = CanvasCache.onlineSize(a);
                a.runOnUiThread(() -> {
                    used[0] = size;
                    show.run();
                });
            } catch (Exception e) {
                android.util.Log.w("Canvas", "size failed", e);
            }
        }).start();
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int value, boolean fromUser) { show.run(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            // Apply on release to avoid deleting files while dragging past a lower value.
            @Override public void onStopTrackingTouch(SeekBar s) {
                preferences(a).edit().putInt("limit_mb", megabytes(s.getProgress())).apply();
                new Thread(() -> {
                    CanvasCache.trim(a);
                    refresh.run();
                }).start();
            }
        });
        group.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        page.addActionRow(group, CanvasText.get(a, "clear"), null, () -> clear(a, false, refresh));
        show.run();
        refresh.run();
    }

    private static int megabytes(int step) {
        return step >= 19 ? 1024 : (step + 1) * 50;
    }

    private static void clear(Activity a, boolean downloadedSongs, Runnable after) {
        new Thread(() -> {
            String message;
            try {
                long freed = CanvasCache.clear(a, downloadedSongs);
                message = CanvasText.format(a, "cleared", Formatter.formatShortFileSize(a, freed));
            } catch (Exception e) {
                android.util.Log.w("Canvas", "clear failed", e);
                message = CanvasText.get(a, "clear_failed");
            }
            String text = message;
            a.runOnUiThread(() -> Toast.makeText(a, text, Toast.LENGTH_SHORT).show());
            if (after != null) after.run();
        }).start();
    }

    // Enable or disable every control in the row.
    private static void setRowEnabled(View row, boolean on) {
        row.setEnabled(on);
        row.setAlpha(on ? 1f : 0.4f);
        if (row instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) row;
            for (int i = 0; i < group.getChildCount(); i++) setRowEnabled(group.getChildAt(i), on);
            // Apply opacity once to the outer row.
            for (int i = 0; i < group.getChildCount(); i++) group.getChildAt(i).setAlpha(1f);
        }
    }

    private static View toggle(SettingsPage page, LinearLayout group, SharedPreferences p,
            String key, boolean fallback, String title, String summary) {
        if (group.getChildCount() > 0) {
            View line = new View(page.activity);
            line.setBackgroundColor(page.separator);
            group.addView(line, new LinearLayout.LayoutParams(-1, 1));
        }
        Switch control = page.addSwitchRow(group, title, summary, p.getBoolean(key, fallback),
                value -> {
                    p.edit().putBoolean(key, value).apply();
                    if ("enabled".equals(key) || "lyric_line".equals(key) || "wifi_only".equals(key))
                        CanvasController.reload();
                });
        float density = page.activity.getResources().getDisplayMetrics().density;
        int vertical = Math.round(10 * density);
        View row = (View) control.getParent();
        row.setPadding(0, vertical, 0, vertical);
        row.setMinimumHeight(Math.round(52 * density));
        return row;
    }

    // Clear only Spotify cookies and leave Apple Music cookies intact.
    private static void clearSpotifyCookies() {
        CookieManager jar = CookieManager.getInstance();
        for (String site : new String[] {"https://open.spotify.com", "https://accounts.spotify.com"}) {
            String all = jar.getCookie(site);
            if (all == null) continue;
            for (String cookie : all.split(";")) {
                String gone = cookie.split("=")[0].trim() + "=; Max-Age=0; Path=/; Secure";
                jar.setCookie(site, gone);
                jar.setCookie(site, gone + "; Domain=.spotify.com");
            }
        }
        jar.flush();
    }
}
