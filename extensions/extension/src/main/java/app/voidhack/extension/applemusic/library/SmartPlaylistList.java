package app.voidhack.extension.applemusic.library;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;
import android.util.Log;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;

import app.voidhack.extension.applemusic.library.SmartPlaylistIcon.Symbol;
import app.voidhack.extension.applemusic.library.SmartPlaylistSheet.Action;

import static app.voidhack.extension.applemusic.library.MusicReflection.call;

/** A prefix on the native Playlists data source, shared by ordinary and search results. */
public final class SmartPlaylistList {
    private static final String TAG = "SmartPlaylists";
    private static final Map<Object, SmartPlaylistList> sources = new WeakHashMap<>();
    private static final Map<Object, Long> loaded = new WeakHashMap<>();
    private static final Map<Object, Boolean> nativeCreation = new WeakHashMap<>();
    private static Object bypass;

    private final WeakReference<Object> model;
    private final String search;
    private final long revision = SmartPlaylistStore.revision();
    private final List<SmartPlaylist> rules = new ArrayList<>();
    private final List<Object> items = new ArrayList<>();

    private SmartPlaylistList(Object model, String search) {
        this.search = search;
        this.model = new WeakReference<>(model);
    }

    private static boolean eligible(Object model) throws ReflectiveOperationException {
        if (model == null || !Integer.valueOf(4).equals(call(model, "getPageContentType"))) return false;
        Enum<?> section = (Enum<?>) call(model, "getDetailTypeSection");
        return section != null && "PLAYLISTS".equals(section.name())
                && Long.valueOf(0).equals(call(model, "getParentPidForNewPlaylists"))
                && !(Boolean) call(model, "isAddItemToPlaylistMode")
                && !(Boolean) call(model, "isAddMusicToPlaylistMode")
                && !(Boolean) call(model, "isDownloadedMusicMode")
                && !(Boolean) call(model, "isOnlyFavoriteFilterActive");
    }

    public static void attach(Object model, Object source, String search) {
        try {
            if (source == null || !eligible(model)) {
                release(source);
                return;
            }
            Context context = (Context) call(model, "getContext");
            SmartPlaylistList list = new SmartPlaylistList(model, search);
            for (SmartPlaylist rule : SmartPlaylistStore.saved(context)) {
                if (!rule.matches(search)) continue;
                list.items.add(playlist(context, rule));
                list.rules.add(rule);
            }
            synchronized (sources) {
                sources.put(source, list);
                loaded.put(model, list.revision);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            release(source);
            Log.w(TAG, "Cannot add local playlists", error);
        }
    }

    private static Object playlist(Context context, SmartPlaylist rule) throws ReflectiveOperationException {
        Object item = MusicReflection.create("com.apple.android.music.model.Playlist");
        call(item, "setId", rule.itemId());
        call(item, "setPersistentId", 0L);
        call(item, "setTitle", rule.htmlTitle());
        call(item, "setSubTitle", rule.subtitle((key, args) -> LibraryStrings.text(context, "smart_" + key, args)));
        call(item, "setSmart", true);
        call(item, "setIsFolder", false);
        call(item, "setInLibrary", true);
        call(item, "setEditable", false);
        call(item, "setShareable", false);
        call(item, "setImageUrl", SmartPlaylistStore.artworkUrl(context, rule));
        return item;
    }

    public static void release(Object source) {
        synchronized (sources) {
            sources.remove(source);
        }
    }

    public static int size(Object source) {
        synchronized (sources) {
            SmartPlaylistList list = sources.get(source);
            return list == null ? 0 : list.items.size();
        }
    }

    public static Object item(Object source, int index) {
        synchronized (sources) {
            SmartPlaylistList list = sources.get(source);
            return list == null || index >= list.items.size() ? null : list.items.get(index);
        }
    }

    public static boolean shouldSuppressEmptyError(Object model, Object source, String search) {
        try {
            if (!eligible(model)) return false;
            boolean hadRows;
            synchronized (sources) {
                SmartPlaylistList list = sources.get(source);
                boolean attached = list != null && list.model.get() == model;
                hadRows = attached && !list.items.isEmpty();
                if (attached && Objects.equals(list.search, search)
                        && list.revision == SmartPlaylistStore.revision()) return hadRows;
            }
            Context context = (Context) call(model, "getContext");
            // A signed-out load can report an empty page without emitting a source.
            // Replace stale rows too, even after the last deletion. The adapter needs a
            // new source to discard its previous rows before Apple shows the empty view.
            if (!hadRows) {
                boolean matches = false;
                for (SmartPlaylist rule : SmartPlaylistStore.saved(context)) {
                    if (rule.matches(search)) {
                        matches = true;
                        break;
                    }
                }
                if (!matches) return false;
            }
            for (Method publish : model.getClass().getDeclaredMethods()) {
                if (!publish.getName().equals("invalidateStructureController")
                        || publish.getParameterCount() != 1) continue;
                Object empty = publish.getParameterTypes()[0]
                        .getConstructor(int.class, Context.class, String.class, List.class)
                        .newInstance(4, context.getApplicationContext(), "", Collections.emptyList());
                publish.setAccessible(true);
                publish.invoke(model, empty);
                return size(empty) > 0;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot check empty state", error);
        }
        return false;
    }

    public static void beforeLoad(Object model) {
        Long revision;
        synchronized (sources) {
            revision = loaded.get(model);
        }
        if (revision != null && revision != SmartPlaylistStore.revision()) reload(model, false);
    }

    private static void reload(Object model, boolean now) {
        try {
            if (!eligible(model)) return;
            call(model, "setForceReloadData", true);
            if (now) call(model, "loadData");
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot refresh playlists", error);
        }
    }

    private static int newPlaylist(Context context) {
        return LibraryStrings.id(context, "id", "new_playlist");
    }

    public static void prepare(Object fragment, Object model, Menu menu) {
        nativeCreation.remove(fragment);
        try {
            if (!eligible(model)) return;
            MenuItem item = menu.findItem(newPlaylist((Context) call(model, "getContext")));
            if (item == null) return;
            nativeCreation.put(fragment, item.isVisible());
            if (item.isVisible()) return;
            Object library = MusicLibrary.sharedLibrary();
            if (library != null && (Boolean) call(library, "isReady")) item.setVisible(true);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot prepare playlist menu", error);
        }
    }

    public static boolean choose(Object fragment, Object model, MenuItem item) {
        if (bypass == item) return false;
        try {
            Activity activity = (Activity) call(fragment, "requireActivity");
            if (item.getItemId() != newPlaylist(activity) || !eligible(model)) return false;
            Boolean available = nativeCreation.get(fragment);
            if (available == null) return false;
            if (available) {
                chooser(activity, fragment, model, item, () -> call(fragment, "onOptionsItemSelected", item));
            } else {
                create(activity, model, (View) call(fragment, "requireView"));
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot open playlist menu", error);
            return false;
        }
    }

    public static boolean chooseEmpty(Object fragment, Object model, View.OnClickListener listener, View view) {
        if (bypass == listener || !(view instanceof TextView)) return false;
        try {
            Activity activity = (Activity) call(fragment, "requireActivity");
            String label = activity.getString(LibraryStrings.id(activity, "string", "new_playlist_button"));
            if (!label.contentEquals(((TextView) view).getText()) || !eligible(model)) return false;
            chooser(activity, fragment, model, listener, () -> listener.onClick(view));
            return true;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Cannot open empty playlist menu", error);
            return false;
        }
    }

    private static void chooser(Activity activity, Object fragment, Object model, Object action,
                                MusicReflection.Action original) throws ReflectiveOperationException {
        View root = (View) call(fragment, "requireView");
        SmartPlaylistSheet.showActions(activity, null, new Action(Symbol.ADD, "smart_new_regular", () -> {
            bypass = action;
            try {
                original.run();
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "Cannot start playlist creation", error);
            } finally {
                bypass = null;
            }
        }), new Action(Symbol.SMART, "smart_create", () -> create(activity, model, root)));
    }

    private static void create(Activity activity, Object model, View root) {
        new SmartPlaylistEditor(activity, null, rule -> {
            if (!SmartPlaylistStore.update(activity, null, rule)) return;
            reload(model, true);
            open(root, rule.id);
        });
    }

    private static String ruleId(Object item) {
        if (item == null) return null;
        try {
            return SmartPlaylist.ruleId((String) item.getClass().getMethod("getId").invoke(item));
        } catch (ReflectiveOperationException | RuntimeException error) {
            return null;
        }
    }

    public static boolean onItemClick(View view, Object item) {
        String id = ruleId(item);
        if (id == null) return false;
        open(view, id);
        return true;
    }

    private static void open(View view, String id) {
        try {
            Bundle args = new Bundle();
            args.putString(SmartPlaylistResults.ARGUMENT, id);
            args.putInt("launchMode", 1);
            args.putBoolean("query_collaboration_data", false);
            int destination = LibraryStrings.id(view.getContext(), "id", "action_playlist");
            MusicReflection.invoke(MusicReflection.binding("M9.p", "M9.p", "vge", "wge"),
                    MusicReflection.binding("o", "n"), view, destination, args);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Log.w(TAG, "Cannot open Apple Music playlist", error);
            Toast.makeText(view.getContext(), LibraryStrings.text(view.getContext(), "smart_failed"), Toast.LENGTH_LONG).show();
        }
    }

    public static boolean onItemLongClick(View view, Object item) {
        String id = ruleId(item);
        if (id == null) return false;
        Context context = view.getContext();
        while (context instanceof ContextWrapper && !(context instanceof Activity)) {
            context = ((ContextWrapper) context).getBaseContext();
        }
        if (!(context instanceof Activity)) return true;
        SmartPlaylistList list = ownerOf(item);
        if (list != null) {
            for (SmartPlaylist rule : list.rules) {
                if (rule.id.equals(id)) {
                    list.manage((Activity) context, rule);
                    break;
                }
            }
        }
        return true;
    }

    private static SmartPlaylistList ownerOf(Object item) {
        synchronized (sources) {
            for (SmartPlaylistList list : sources.values()) {
                for (Object row : list.items) if (row == item) return list;
            }
        }
        return null;
    }

    private void manage(Activity activity, SmartPlaylist rule) {
        Runnable refresh = () -> reload(model.get(), true);
        SmartPlaylistMenu.show(activity, rule, shuffle -> SmartPlaylistResults.play(activity, rule, shuffle),
                () -> new SmartPlaylistEditor(activity, rule, updated -> {
            if (SmartPlaylistStore.update(activity, rule, updated)) refresh.run();
        }), refresh, refresh);
    }

    static void confirmDelete(Activity activity, SmartPlaylist rule, Runnable deleted) {
        if (activity == null || activity.isDestroyed() || activity.isFinishing()) return;
        SmartPlaylistSheet.showConfirm(activity, LibraryStrings.text(activity, "smart_delete_title", rule.name),
                LibraryStrings.text(activity, "smart_delete_message"), true, () -> {
                    if (SmartPlaylistStore.update(activity, rule, null)) deleted.run();
                }, () -> {}, null);
    }
}
