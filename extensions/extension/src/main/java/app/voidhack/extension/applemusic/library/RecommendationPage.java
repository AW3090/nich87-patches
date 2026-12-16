package app.voidhack.extension.applemusic.library;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import app.voidhack.extension.applemusic.appearance.SettingsPage;
import app.voidhack.extension.applemusic.recommendations.AppleMusicSearch.Song;
import app.voidhack.extension.applemusic.recommendations.ListeningProfile;
import app.voidhack.extension.applemusic.recommendations.RecommendationFeedback;
import app.voidhack.extension.applemusic.recommendations.SongFeed;
import app.voidhack.extension.applemusic.recommendations.SongFeed.Mix;
import app.voidhack.extension.applemusic.recommendations.SongFeed.Pick;

final class RecommendationPage extends SettingsPage implements Application.ActivityLifecycleCallbacks {
    private final LinearLayout selectors = column();
    private final LinearLayout body;
    private final LinearLayout profile = column();
    private final LinearLayout tracks = column();
    private final TextView status = text("", 15, false, secondary);
    private final TextView discogs = button("connect", this::configureDiscogs);
    private final TextView resetRatings = button("reset_ratings", this::confirmReset);
    private final List<SongRow> rows = new ArrayList<>();
    private final RecommendationPlayback playback = new RecommendationPlayback(activity, this::updatePlayback);
    private final LinearLayout player = new LinearLayout(activity);
    private final TextView nowTitle = line("", 15, primary);
    private final TextView nowArtist = line("", 13, secondary);
    private final ImageButton playPause = iconButton("play", "play", playback::toggle);
    private final SharedPreferences mixes = activity.getSharedPreferences("voidhack_recommendations", Activity.MODE_PRIVATE);
    private final ExecutorService artwork = Executors.newFixedThreadPool(3);
    private ExecutorService worker;
    private AtomicBoolean cancelled = new AtomicBoolean();
    private String token = "";
    private String store;
    private RecommendationFeedback feedback;
    private ListeningProfile history;
    private boolean showingPause;
    private int round;
    private int pending;
    private AlertDialog prompt;

    RecommendationPage(Activity activity) {
        super(activity, LibraryStrings.text(activity, "rec_title"), LibraryStrings.text(activity, "rec_back"));
        selectors.setPadding(dp(20), 0, dp(20), dp(8));
        root.addView(selectors);
        body = createScrollBody();
        activity.registerActivityLifecycleCallbacks(this);
        dialog.setOnDismissListener(ignored -> {
            activity.unregisterActivityLifecycleCallbacks(this);
            token = "";
            cancelled.set(true);
            worker.shutdownNow();
            artwork.shutdownNow();
            playback.close();
        });
        body.addView(profile);
        body.addView(tracks);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(22), 0, dp(12));
        body.addView(status);
        body.addView(button("refresh", this::refresh));
        body.addView(discogs);
        body.addView(text(label("feedback_hint"), 13, false, secondary));
        resetRatings.setVisibility(View.GONE);
        body.addView(resetRatings);
        body.addView(text(label("privacy"), 13, false, secondary));
        addPlayer();
        playback.connect();
        refresh();
    }

    @Override public void onActivityDestroyed(Activity owner) {
        if (prompt != null) prompt.dismiss();
        dialog.dismiss();
    }

    @Override public void onActivityCreated(Activity owner, Bundle state) {}
    @Override public void onActivityStarted(Activity owner) {}
    @Override public void onActivityResumed(Activity owner) {}
    @Override public void onActivityPaused(Activity owner) {}
    @Override public void onActivityStopped(Activity owner) {}
    @Override public void onActivitySaveInstanceState(Activity owner, Bundle state) {}

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private String label(String key, Object... args) {
        return LibraryStrings.text(activity, "rec_" + key, args);
    }

    private TextView button(String key, Runnable action) {
        TextView view = text(label(key), 16, true, accent);
        view.setGravity(Gravity.CENTER);
        view.setMinimumHeight(dp(48));
        view.setBackground(ripple(null));
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void post(AtomicBoolean stop, Runnable action) {
        activity.runOnUiThread(() -> {
            if (!stop.get() && dialog.isShowing() && !activity.isDestroyed() && !activity.isFinishing()) action.run();
        });
    }

    private AtomicBoolean beginLoad() {
        if (worker != null) {
            cancelled.set(true);
            worker.shutdownNow();
        }
        worker = Executors.newFixedThreadPool(2);
        tracks.removeAllViews();
        rows.clear();
        ((View) body.getParent()).scrollTo(0, 0);
        status.setVisibility(View.VISIBLE);
        cancelled = new AtomicBoolean();
        return cancelled;
    }

    private void refresh() {
        AtomicBoolean stop = beginLoad();
        profile.removeAllViews();
        selectors.removeAllViews();
        resetRatings.setVisibility(View.GONE);
        status.setText(label("loading"));
        worker.execute(() -> {
            ListeningProfile history = new ListeningProfile();
            try {
                String region = RecommendationHistory.load(stop, history);
                post(stop, () -> populate(history, region, stop));
            } catch (ReflectiveOperationException | IOException | RuntimeException failure) {
                post(stop, () -> status.setText(label("unavailable")));
            }
        });
    }

    private void populate(ListeningProfile history, String region, AtomicBoolean stop) {
        this.history = history;
        store = region.toLowerCase(Locale.ROOT);
        feedback = new RecommendationFeedback(mixes.getString(store + "_feedback", ""));
        resetRatings.setVisibility(feedback.isEmpty() ? View.GONE : View.VISIBLE);
        if (history.isEmpty()) {
            status.setText(label("empty"));
            return;
        }
        List<String> genres = history.frequentGenres();
        if (!genres.isEmpty()) {
            profile.addView(sectionHeader(label("genres")));
            for (String genre : genres) addGenre(genre, history.genreShare(genre));
        }
        if (!history.artists().isEmpty()) {
            profile.addView(sectionHeader(label("artists")));
            profile.addView(text(String.join("  ·  ", history.artists()), 16, false, primary));
        }
        showMix(mixes.getInt(store + "_round", 0), stop);
    }

    private void showMix(int selected, AtomicBoolean stop) {
        round = selected;
        status.setText(label("finding"));
        String credential = token;
        int next = round >= Integer.MAX_VALUE - Mix.values().length ? 0 : round + 1;
        mixes.edit().putInt(store + "_round", next).apply();
        Set<String> previous = mixes.getStringSet(store + "_last", Collections.emptySet());
        Set<String> older = mixes.getStringSet(store + "_older", Collections.emptySet());
        Set<String> shown = new HashSet<>();
        SongFeed feed = new SongFeed(history, store, activity.getCacheDir(), round, previous, older, feedback,
                picks -> post(stop, () -> {
                    append(picks, stop);
                    for (Pick pick : picks) pick.song.rememberIn(shown);
                    // Ignore cancelled batches and record partial lists if the listener leaves early.
                    mixes.edit().putStringSet(store + "_older", previous)
                            .putStringSet(store + "_last", new HashSet<>(shown)).apply();
                }));
        selectors.removeAllViews();
        addSegments(selectors, new int[]{Mix.GENRES.ordinal(), Mix.ARTISTS.ordinal(), Mix.DISCOVERY.ordinal()},
                new String[]{label("tab_genres"), label("tab_artists"), label("tab_discovery")},
                feed.mix.ordinal(), target -> {
                    if (feed.mix.ordinal() == target) return;
                    int distance = Math.floorMod(target - next, Mix.values().length);
                    showMix(next + distance, beginLoad());
                });
        LinearLayout heading = new LinearLayout(activity);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = sectionHeader(label("mix_" + feed.mix.name().toLowerCase(Locale.ROOT)));
        title.setPaddingRelative(dp(4), 0, dp(4), 0);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(button("next_mix", () -> showMix(next, beginLoad())));
        tracks.addView(heading);
        pending = 2;
        for (boolean related : new boolean[]{false, true}) {
            worker.execute(() -> {
                try {
                    if (!related) feed.fromHistory();
                    else if (feed.fromRelatedArtists(credential)) {
                        post(stop, () -> Toast.makeText(activity, label("discogs_failed"), Toast.LENGTH_LONG).show());
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    post(stop, () -> {
                        if (--pending != 0) return;
                        if (rows.isEmpty()) status.setText(label("no_matches"));
                        else status.setVisibility(View.GONE);
                    });
                }
            });
        }
    }

    private void addGenre(String genre, double share) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(32));
        row.addView(line(genre, 15, primary), new LinearLayout.LayoutParams(0, -2, 0.4f));
        LinearLayout bar = new LinearLayout(activity);
        bar.setBackground(round(cardFill, 3));
        bar.setWeightSum(1);
        View fill = new View(activity);
        fill.setBackground(round(accent, 3));
        bar.addView(fill, new LinearLayout.LayoutParams(0, -1, (float) share));
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(6), 0.6f));
        TextView percent = text(NumberFormat.getPercentInstance().format(share), 14, false, secondary);
        percent.setGravity(Gravity.END);
        percent.setMinWidth(dp(54));
        row.addView(percent);
        profile.addView(row);
    }

    private int icon(String name) {
        return LibraryStrings.id(activity, "drawable", "media3_icon_" + name);
    }

    private ImageButton iconButton(String name, String description, Runnable action) {
        ImageButton button = new ImageButton(activity);
        button.setImageResource(icon(name));
        button.setImageTintList(ColorStateList.valueOf(primary));
        button.setContentDescription(label(description));
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setPadding(dp(12), dp(12), dp(12), dp(12));
        button.setBackground(ripple(null));
        button.setOnClickListener(v -> action.run());
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        return button;
    }

    private void addPlayer() {
        player.setVisibility(View.GONE);
        player.setGravity(Gravity.CENTER_VERTICAL);
        player.setBackground(round(cardFill, 12));
        player.setPaddingRelative(dp(14), dp(6), dp(6), dp(6));
        LinearLayout info = column();
        info.addView(nowTitle);
        info.addView(nowArtist);
        player.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
        player.addView(iconButton("previous", "previous", () -> playback.skip(false)));
        player.addView(playPause);
        player.addView(iconButton("next", "next", () -> playback.skip(true)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(12), dp(4), dp(12), dp(8));
        root.addView(player, params);
    }

    private void updatePlayback() {
        String title = playback.title();
        player.setVisibility(TextUtils.isEmpty(title) ? View.GONE : View.VISIBLE);
        nowTitle.setText(title);
        nowArtist.setText(playback.artist());
        if (showingPause != playback.playing()) {
            showingPause = playback.playing();
            String action = showingPause ? "pause" : "play";
            playPause.setImageResource(icon(action));
            playPause.setContentDescription(label(action));
        }
        for (SongRow row : rows) row.updatePlayback();
    }

    private void play(Song selected) {
        List<String> ids = new ArrayList<>();
        for (SongRow row : rows) {
            if (row.song == selected || (!ids.isEmpty() && feedback.rating(row.song) >= 0)) ids.add(row.song.id);
        }
        if (!playback.play(ids)) Toast.makeText(activity, label("play_failed"), Toast.LENGTH_LONG).show();
    }

    private void confirmReset() {
        prompt = new AlertDialog.Builder(activity).setTitle(label("reset_ratings")).setMessage(label("reset_message"))
                .setOnDismissListener(ignored -> prompt = null)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(label("reset"), (d, i) -> {
                    mixes.edit().remove(store + "_feedback").apply();
                    feedback = new RecommendationFeedback("");
                    resetRatings.setVisibility(View.GONE);
                    if (!history.isEmpty()) showMix(round, beginLoad());
                }).show();
    }

    private final class SongRow {
        final Song song;
        final LinearLayout row = new LinearLayout(activity);
        final LinearLayout target = new LinearLayout(activity);
        final TextView title;
        final ImageView action = new ImageView(activity);
        boolean showingPause;
        final ImageButton like = iconButton("thumb_up_unfilled", "like", () -> rate(1));
        final ImageButton dislike = iconButton("thumb_down_unfilled", "dislike", () -> rate(-1));

        SongRow(Pick pick, AtomicBoolean stop) {
            song = pick.song;
            row.setGravity(Gravity.CENTER_VERTICAL);
            target.setGravity(Gravity.CENTER_VERTICAL);
            target.setPadding(0, dp(9), 0, dp(9));
            target.setBackground(ripple(null));
            target.setFocusable(true);
            target.setOnClickListener(v -> play(song));
            FrameLayout sleeve = new FrameLayout(activity);
            sleeve.setBackground(round(cardFill, 6));
            sleeve.setClipToOutline(true);
            ImageView cover = new ImageView(activity);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            sleeve.addView(cover, new FrameLayout.LayoutParams(-1, -1));
            action.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            action.setBackgroundColor(0x40000000);
            action.setPadding(dp(15), dp(15), dp(15), dp(15));
            sleeve.addView(action, new FrameLayout.LayoutParams(-1, -1));
            target.addView(sleeve, new LinearLayout.LayoutParams(dp(56), dp(56)));
            if (UnavailableCatalog.isAllowedArtworkUrl(song.artwork)) {
                artwork.execute(() -> {
                    if (stop.get()) return;
                    Bitmap image = UnavailableRepairPage.downloadBitmap(song.artwork);
                    if (image != null) post(stop, () -> cover.setImageBitmap(image));
                });
            }
            LinearLayout info = column();
            info.setPaddingRelative(dp(12), 0, dp(4), 0);
            title = line(song.title, 16, primary);
            info.addView(title);
            info.addView(line(song.artist, 14, secondary));
            info.addView(line(reason(pick), 12, secondary));
            target.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(target, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(like);
            row.addView(dislike);
            updatePlayback();
            updateRating();
        }

        void updatePlayback() {
            boolean current = song.id.equals(playback.currentId());
            title.setTextColor(current ? accent : primary);
            boolean pause = current && playback.playing();
            if (action.getDrawable() == null || showingPause != pause) {
                showingPause = pause;
                String control = pause ? "pause" : "play";
                action.setImageResource(icon(control));
                action.setContentDescription(label(control));
            }
        }

        private void rate(int value) {
            feedback.rate(song, feedback.rating(song) == value ? 0 : value);
            mixes.edit().putString(store + "_feedback", feedback.encode()).apply();
            resetRatings.setVisibility(feedback.isEmpty() ? View.GONE : View.VISIBLE);
            updateRating();
        }

        private void updateRating() {
            int rating = feedback.rating(song);
            target.setAlpha(rating < 0 ? 0.55f : 1f);
            setVote(like, "thumb_up", "like", rating > 0);
            setVote(dislike, "thumb_down", "dislike", rating < 0);
        }

        private void setVote(ImageButton button, String image, String description, boolean selected) {
            button.setSelected(selected);
            button.setImageResource(icon(image + (selected ? "_filled" : "_unfilled")));
            button.setImageTintList(ColorStateList.valueOf(selected ? accent : secondary));
            button.setContentDescription(label(description) + " " + song.title);
        }
    }

    private void append(List<Pick> picks, AtomicBoolean stop) {
        for (Pick pick : picks) {
            SongRow row = new SongRow(pick, stop);
            rows.add(row);
            tracks.addView(row.row);
            if (pick.relation != null && !pick.relation.album.isEmpty()) {
                TextView link = text("Data provided by Discogs.", 13, false, accent);
                link.setMinimumHeight(dp(48));
                link.setGravity(Gravity.CENTER_VERTICAL);
                link.setOnClickListener(view -> open(pick.relation.url));
                tracks.addView(link);
            }
            tracks.addView(separator(), new LinearLayout.LayoutParams(-1, 1));
        }
    }

    private TextView line(String value, int size, int color) {
        TextView view = text(value, size, false, color);
        view.setSingleLine();
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private String reason(Pick pick) {
        if (pick.genre) return label("genre", pick.seed);
        if (pick.relation == null) return label(pick.likedArtist ? "liked_artist" : "artist", pick.seed);
        if (!pick.relation.album.isEmpty()) return label("credit", pick.seed, pick.relation.reason);
        String reason = pick.relation.reason;
        if (reason.equals("member of band") || reason.equals("subgroup")
                || reason.equals("collaboration") || reason.endsWith("supporting musician")) {
            return label("related", pick.seed);
        }
        return label("tags", pick.seed, reason);
    }

    private void configureDiscogs() {
        if (!token.isEmpty()) {
            token = "";
            discogs.setText(label("connect"));
            refresh();
            return;
        }
        EditText input = new EditText(activity);
        input.setHint(label("token"));
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        prompt = new AlertDialog.Builder(activity).setTitle("Discogs").setMessage(label("session"))
                .setOnDismissListener(ignored -> prompt = null)
                .setView(input)
                .setPositiveButton(android.R.string.ok, (d, i) -> {
                    token = input.getText().toString().trim();
                    if (token.isEmpty()) return;
                    discogs.setText(label("disconnect"));
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(label("get_token"), (d, i) -> open("https://www.discogs.com/settings/developers"))
                .show();
    }

    private void open(String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(activity, url, Toast.LENGTH_LONG).show();
        }
    }
}
