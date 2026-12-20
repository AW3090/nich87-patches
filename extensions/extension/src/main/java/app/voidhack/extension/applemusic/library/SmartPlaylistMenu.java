package app.voidhack.extension.applemusic.library;

import android.app.Activity;
import android.app.Dialog;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.function.Consumer;

import app.voidhack.extension.applemusic.library.SmartPlaylistIcon.Symbol;
import app.voidhack.extension.applemusic.library.SmartPlaylistSheet.Action;

/** Use Apple Music's action sheet without sending local IDs to its library commands. */
final class SmartPlaylistMenu {
    private static final String LEGACY = "com.apple.android.music.common.actionsheet.v";
    private final Activity activity;
    private final Dialog dialog;
    private final LinearLayout items;

    static void show(Activity activity, SmartPlaylist rule, Consumer<Boolean> play,
                     Runnable edit, Runnable refresh, Runnable deleted) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Runnable changed = () -> {
            SmartPlaylistStore.artworkChanged();
            refresh.run();
        };
        ArrayList<Action> options = new ArrayList<>();
        options.add(new Action(Symbol.SHUFFLE, "smart_shuffle", () -> play.accept(true)));
        options.add(new Action(Symbol.EDIT, "smart_edit", edit));
        options.add(new Action(Symbol.PHOTO, "smart_artwork", () -> SmartPlaylistArtwork.pick(activity, rule, changed)));
        if (SmartPlaylistArtwork.file(activity, rule.id) != null) {
            options.add(new Action(Symbol.GEAR, "smart_artwork_reset", () -> {
                SmartPlaylistArtwork.remove(activity, rule.id);
                changed.run();
            }));
        }
        options.add(new Action(Symbol.HELP, "smart_help_title", () -> new SmartPlaylistHelp(activity)));
        options.add(new Action(Symbol.DELETE, "smart_delete", () -> SmartPlaylistList.confirmDelete(activity, rule, deleted)));
        Action[] actions = options.toArray(new Action[0]);
        try {
            new SmartPlaylistMenu(activity, rule, () -> play.accept(false), actions);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            Log.w("SmartPlaylists", "Apple Music action sheet unavailable", failure);
            Action[] fallback = new Action[actions.length + 1];
            fallback[0] = new Action(Symbol.PLAY, "playback_play", () -> play.accept(false));
            System.arraycopy(actions, 0, fallback, 1, actions.length);
            SmartPlaylistSheet.showActions(activity, rule, fallback);
        }
    }

    private SmartPlaylistMenu(Activity activity, SmartPlaylist rule, Runnable play, Action[] actions)
            throws ReflectiveOperationException {
        this.activity = activity;
        dialog = (Dialog) MusicReflection.create(MusicReflection.binding(LEGACY, LEGACY, "lh", "ih"),
                activity, resource("style", "BottomSheetDialogTheme"));
        LayoutInflater inflater = activity.getLayoutInflater();
        ViewGroup root = (ViewGroup) inflater.inflate(resource("layout", "action_sheet"), null);
        root.removeView(child(root, "action_sheet_bottom"));
        // Keep the app's CoordinatorLayout, sheet behavior and outside-tap target.
        // Its recycler adapter only knows Apple Music commands, so bind our rows directly.
        View list = child(root, "action_sheet_list");
        root.removeView(list);
        ScrollView scroll = new ScrollView(activity);
        scroll.setId(list.getId());
        scroll.setBackground(list.getBackground());
        scroll.setNestedScrollingEnabled(true);
        // The sheet extends behind the system bars. Keep the background there,
        // but reserve the navigation area outside the scrollable rows.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout());
                scroll.setPadding(bars.left, 0, bars.right, bars.bottom);
            } else {
                scroll.setPadding(insets.getSystemWindowInsetLeft(), 0,
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        root.addView(scroll, list.getLayoutParams());
        items = new LinearLayout(activity);
        items.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(items);
        bindHeader(inflater, rule, play);
        for (Action action : actions) bindRow(inflater, action);
        dialog.setContentView(root);
        dialog.getWindow().setNavigationBarColor(activity.getColor(resource("color", "background_color_layer1")));
        new SmartPlaylistDialog(activity, dialog, null, null);
        dialog.show();
    }

    private void bindHeader(LayoutInflater inflater, SmartPlaylist rule, Runnable play) {
        View header = inflater.inflate(resource("layout", "action_sheet_header"), items, false);
        ViewGroup art = (ViewGroup) child(header, "artwork_area");
        ImageView image = (ImageView) art.getChildAt(0);
        var file = SmartPlaylistArtwork.file(activity, rule.id);
        if (file != null) image.setImageURI(android.net.Uri.fromFile(file));
        if (image.getDrawable() == null) image.setImageResource(resource("drawable", "placeholder_smartplaylist"));
        art.getChildAt(1).setVisibility(View.GONE);
        child(header, "chevron").setVisibility(View.GONE);
        ViewGroup labels = (ViewGroup) child(header, "text_area");
        TextView title = (TextView) labels.getChildAt(0);
        title.setText(rule.name);
        title.setEllipsize(TextUtils.TruncateAt.END);
        labels.getChildAt(1).setVisibility(View.GONE);
        TextView subtitle = (TextView) labels.getChildAt(2);
        subtitle.setText(rule.ruleDetails((key, args) -> LibraryStrings.text(activity, "smart_" + key, args)));
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        activate(art, play);
        items.addView(header);
        View divider = new View(activity);
        divider.setBackgroundResource(resource("color", "translucent_separator_color"));
        items.addView(divider, new LinearLayout.LayoutParams(-1, 1));
    }

    private void bindRow(LayoutInflater inflater, Action action) {
        String layout = MusicReflection.binding("small_list_h_item", "ep_small_list_h_item");
        View row = inflater.inflate(resource("layout", layout), items, false);
        String icon = switch (action.icon) {
            case SHUFFLE -> "actionsheet_shuffle";
            case PHOTO -> "actionsheet_photo";
            case GEAR -> "actionsheet_remove_playlist";
            case EDIT -> "material_ic_edit_black_24dp";
            case HELP -> "actionsheet_info";
            case DELETE -> "ic_swipe_delete";
            default -> throw new IllegalArgumentException(action.key);
        };
        ImageView image = (ImageView) child(row, "list_left_icon");
        image.setImageResource(resource("drawable", icon));
        image.setColorFilter(activity.getColor(resource("color", "label_color")));
        TextView title = (TextView) child(row, "list_title");
        title.setText(LibraryStrings.text(activity, action.key) + (action.icon == Symbol.DELETE ? "…" : ""));
        for (String id : new String[]{"list_unique_submenu_item_title", "list_subtitle", "list_checkmark",
                "list_arrow_forward", "list_chevron_icon"}) child(row, id).setVisibility(View.GONE);
        activate(row, action.run);
        items.addView(row);
    }

    private void activate(View view, Runnable action) {
        view.setFocusable(true);
        view.setOnClickListener(v -> {
            if (!dialog.isShowing()) return;
            dialog.dismiss();
            if (!activity.isDestroyed() && !activity.isFinishing()) action.run();
        });
    }

    private int resource(String type, String name) {
        int id = activity.getResources().getIdentifier(name, type, activity.getPackageName());
        if (id == 0) throw new IllegalStateException(name);
        return id;
    }

    private View child(View parent, String name) {
        return parent.findViewById(resource("id", name));
    }
}
