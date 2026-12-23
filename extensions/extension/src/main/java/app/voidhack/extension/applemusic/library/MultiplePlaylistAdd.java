package app.voidhack.extension.applemusic.library;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Bridges the native playlist picker to a small, stateful multi-playlist selection mode. */
public final class MultiplePlaylistAdd {
    private static final String NATIVE_SELECT = "voidhackNativeSelectPlaylist";
    private static final Map<Object, State> STATES = new WeakHashMap<>();
    private static final Set<Object> CANCELLED_OPERATIONS =
            Collections.newSetFromMap(new WeakHashMap<>());
    private static WeakReference<Object> activeFragment = new WeakReference<>(null);

    private MultiplePlaylistAdd() {}

    public static synchronized void onViewCreated(Object fragment) {
        if (fragment == null) return;
        if (!supportsSingleSong(fragment)) return;
        State state = STATES.get(fragment);
        if (state == null) {
            state = new State();
            STATES.put(fragment, state);
        }
        activeFragment = new WeakReference<>(fragment);
        updateUi(fragment, state);
    }

    public static synchronized void onDestroyView(Object fragment) {
        if (fragment == null) return;
        State state = STATES.remove(fragment);
        if (state != null && state.processing) CANCELLED_OPERATIONS.add(fragment);
        if (activeFragment.get() == fragment) activeFragment = new WeakReference<>(null);
    }

    /** Called by the patched row callback. Unsupported add flows stay native. */
    public static synchronized void onPlaylistClicked(Object fragment, Object playlist) {
        if (fragment == null || playlist == null) return;
        if (!supportsSingleSong(fragment)) {
            invokeNativeSelect(fragment, playlist);
            return;
        }
        State state = stateFor(fragment);
        if (state.processing) return;
        if (isFolder(playlist)) {
            invokeNativeSelect(fragment, playlist);
            return;
        }
        Long pid = persistentId(playlist);
        if (pid == null) {
            invokeNativeSelect(fragment, playlist);
            return;
        }
        if (state.selected.containsKey(pid)) {
            state.selected.remove(pid);
        } else {
            state.selected.put(pid, playlist);
        }
        activeFragment = new WeakReference<>(fragment);
        updateUi(fragment, state);
    }

    /** Handles the dialog's normal check button when the action-mode toolbar is not used. */
    public static synchronized boolean onPositiveOptionClicked(Object fragment, Object menuItem) {
        if (fragment == null || menuItem == null) return false;
        Object itemId = invokeNoArg(menuItem, "getItemId");
        int positiveId = resourceId(fragment, "id", "menu_item_positive_option");
        if (!(itemId instanceof Number) || positiveId == 0
                || ((Number) itemId).intValue() != positiveId) {
            return false;
        }
        State state = STATES.get(fragment);
        if (state == null || state.selected.isEmpty()) return false;
        if (state.processing) return true;
        confirm(fragment);
        return true;
    }

    public static synchronized void confirm(Object fragment) {
        State state = STATES.get(fragment);
        if (fragment == null || state == null || state.processing || state.selected.isEmpty()) return;
        state.queue = new ArrayList<>(state.selected.values());
        state.next = 0;
        state.processing = true;
        updateUi(fragment, state);
        startNext(fragment, state);
    }

    public static synchronized void cancel(Object fragment) {
        State state = STATES.get(fragment);
        if (state == null || state.processing) return;
        state.selected.clear();
        state.queue.clear();
        state.next = 0;
        state.processing = false;
        updateUi(fragment, state);
    }

    /** Returns the result the native coroutine should use for its existing branch. */
    public static synchronized boolean onNativeAddResult(Object fragment, boolean success) {
        if (fragment != null && CANCELLED_OPERATIONS.remove(fragment)) return false;
        State state = STATES.get(fragment);
        if (state == null || !state.processing) return success;
        if (!success) {
            for (int index = 0; index < state.next && index < state.queue.size(); index++) {
                Long pid = persistentId(state.queue.get(index));
                if (pid != null) state.selected.remove(pid);
            }
            state.queue.clear();
            state.next = 0;
            state.processing = false;
            updateUi(fragment, state);
            return false;
        }
        state.next++;
        if (state.next < state.queue.size()) {
            startNext(fragment, state);
            return false;
        }
        state.selected.clear();
        state.queue.clear();
        state.next = 0;
        state.processing = false;
        updateUi(fragment, state);
        return true;
    }

    /** Marks a visible native row after Epoxy/DataBinding has rebound it. */
    public static synchronized void onRowBound(Object playlist, Object binding) {
        if (playlist == null || binding == null) return;
        Long pid = persistentId(playlist);
        Object fragment = activeFragment.get();
        State state = fragment == null ? null : STATES.get(fragment);
        if (pid == null || state == null) return;
        View root = bindingRoot(binding);
        if (root == null) return;
        View icon = findStatusIcon(root);
        if (icon == null) return;
        if (!(icon instanceof ImageView)) return;
        ImageView image = (ImageView) icon;
        Row row = state.rows.get(root);
        if (row == null || row.pid != pid) {
            // Data binding does not restore the favorite drawable because it only binds
            // the visibility flag. Restore any overlay before this root is reused.
            if (row != null) row.reset(root);
            row = new Row(pid, image);
            state.rows.put(root, row);
        }
        row.render(state.selected.containsKey(pid), root);
    }

    private static State stateFor(Object fragment) {
        State state = STATES.get(fragment);
        if (state == null) {
            state = new State();
            STATES.put(fragment, state);
        }
        return state;
    }

    private static void startNext(Object fragment, State state) {
        if (state.next >= state.queue.size()) return;
        if (!invokeNativeSelect(fragment, state.queue.get(state.next))) {
            for (int index = 0; index < state.next && index < state.queue.size(); index++) {
                Long pid = persistentId(state.queue.get(index));
                if (pid != null) state.selected.remove(pid);
            }
            state.processing = false;
            state.queue.clear();
            state.next = 0;
            updateUi(fragment, state);
        }
    }

    private static boolean invokeNativeSelect(Object fragment, Object playlist) {
        if (fragment == null || playlist == null) return false;
        Method method = findMethod(fragment.getClass(), NATIVE_SELECT, 1);
        if (method == null) return false;
        try {
            method.setAccessible(true);
            method.invoke(fragment, playlist);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean supportsSingleSong(Object fragment) {
        Object vm = selectViewModel(fragment);
        if (vm == null) return false;
        Object multiple = invokeNoArg(vm, "getIsAddingMultipleItems");
        if (!(multiple instanceof Boolean)) multiple = invokeNoArg(vm, "isAddingMultipleItems");
        if (Boolean.TRUE.equals(multiple)) return false;
        Object item = invokeNoArg(vm, "getItemToAddToPlaylist");
        if (item == null) return false;
        Object contentType = invokeNoArg(item, "getContentType");
        return contentType instanceof Number && ((Number) contentType).intValue() == 1;
    }

    private static Object selectViewModel(Object fragment) {
        for (Method method : allMethods(fragment.getClass())) {
            if (method.getParameterTypes().length != 0) continue;
            if (!method.getReturnType().getName().endsWith("SelectPlaylistViewModel")) continue;
            Object value = invoke(fragment, method);
            if (value != null) return value;
        }
        return null;
    }

    private static Long persistentId(Object object) {
        Object value = invokeNoArg(object, "getPersistentId");
        if (value instanceof Number) return ((Number) value).longValue();
        return null;
    }

    private static boolean isFolder(Object playlist) {
        Object value = invokeNoArg(playlist, "isFolder");
        if (value instanceof Boolean) return (Boolean) value;
        Object attributes = invokeNoArg(playlist, "getLibraryAttributes");
        value = invokeNoArg(attributes, "getIsFolder");
        return value instanceof Boolean && (Boolean) value;
    }

    private static void updateUi(Object fragment, State state) {
        Object dialogHostViewModel = dialogHostViewModel(fragment);
        if (dialogHostViewModel != null) {
            boolean active = !state.selected.isEmpty();
            invoke(dialogHostViewModel, "notifyActionModeActive", boolean.class, active);
            // Keep the native disabled check button visible until the first playlist is
            // selected. The action-mode toolbar then owns the confirm action and title.
            invoke(dialogHostViewModel, "notifyPositiveOptionVisible", boolean.class, !active);
            invoke(dialogHostViewModel, "notifyPositiveOptionEnabled", boolean.class,
                    active && !state.processing);
            if (active) {
                String title = "Add to " + state.selected.size() +
                        (state.selected.size() == 1 ? " playlist" : " playlists");
                invoke(dialogHostViewModel, "notifyActionModeTitle", String.class, title);
                setActionModeIcon(fragment, dialogHostViewModel);
            }
        }
        renderRows(state);
    }

    private static Object dialogHostViewModel(Object fragment) {
        Object parent = invokeNoArg(fragment, "getParentFragment");
        if (parent == null) return null;
        for (Method method : allMethods(parent.getClass())) {
            if (method.getParameterTypes().length != 0) continue;
            if (!method.getReturnType().getName().equals("com.apple.android.music.collection.DialogHostViewModel")) continue;
            Object value = invoke(parent, method);
            if (value != null) return value;
        }
        return null;
    }

    private static void setActionModeIcon(Object fragment, Object dialogHostViewModel) {
        Drawable drawable = actionModeDrawable(fragment);
        invoke(dialogHostViewModel, "notifyPositiveOptionDrawable", Drawable.class, drawable);
    }

    /** Supplies the action-mode check icon before the child fragment is attached. */
    public static Drawable actionModeDrawable(Object fragment) {
        Resources resources = resources(fragment);
        if (resources != null) {
            String packageName = packageName(fragment);
            int id = drawableResourceId(resources, packageName,
                    "actionitem_check", "ic_checkmark", "list_checkmark");
            if (id != 0) {
                try {
                    return resources.getDrawable(id).mutate();
                } catch (Throwable ignored) {
                    // Fall through to a small self-contained checkmark.
                }
            }
            return new CheckmarkDrawable(resources.getDisplayMetrics().density);
        }
        return new CheckmarkDrawable(Resources.getSystem().getDisplayMetrics().density);
    }

    private static int resourceId(Object fragment, String type, String name) {
        Resources resources = resources(fragment);
        return resources == null ? 0 : resources.getIdentifier(name, type, packageName(fragment));
    }

    private static Resources resources(Object fragment) {
        Object value = invokeNoArg(fragment, "getResources");
        return value instanceof Resources ? (Resources) value : null;
    }

    private static String packageName(Object fragment) {
        if (fragment instanceof Context) return ((Context) fragment).getPackageName();
        Object contextObject = invokeNoArg(fragment, "getContext");
        return contextObject instanceof Context
                ? ((Context) contextObject).getPackageName() : "com.apple.android.music";
    }

    private static int drawableResourceId(Resources resources, String packageName, String... names) {
        for (String name : names) {
            int id = resources.getIdentifier(name, "drawable", packageName);
            if (id != 0) return id;
        }
        return 0;
    }

    private static View bindingRoot(Object binding) {
        if (binding instanceof View) return (View) binding;
        Object root = invokeNoArg(binding, "getRoot");
        if (root instanceof View) return (View) root;
        Field field = findField(binding.getClass(), "d");
        if (field == null) return null;
        try {
            field.setAccessible(true);
            Object value = field.get(binding);
            return value instanceof View ? (View) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View findStatusIcon(View root) {
        int id = root.getResources().getIdentifier(
                "list_favorite_icon_status", "id", root.getContext().getPackageName());
        if (id != 0) {
            View found = root.findViewById(id);
            if (found != null) return found;
        }
        return null;
    }

    private static void renderRows(State state) {
        for (Map.Entry<View, Row> entry : state.rows.entrySet()) {
            Row row = entry.getValue();
            row.render(state.selected.containsKey(row.pid), entry.getKey());
        }
    }

    private static Object invokeNoArg(Object target, String name) {
        if (target == null) return null;
        Method method = findMethod(target.getClass(), name, 0);
        return method == null ? null : invoke(target, method);
    }

    private static Object invoke(Object target, Method method, Object... args) {
        try {
            method.setAccessible(true);
            return method.invoke(target, args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invoke(Object target, String name, Class<?> parameterType, Object value) {
        Method method = findMethod(target.getClass(), name, parameterType);
        if (method == null) return null;
        return invoke(target, method, value);
    }

    private static Method findMethod(Class<?> type, String name, Class<?> parameterType) {
        for (Method method : allMethods(type)) {
            Class<?>[] parameters = method.getParameterTypes();
            if (method.getName().equals(name) && parameters.length == 1
                    && (parameterType == null || parameters[0].equals(parameterType)
                    || (!parameters[0].isPrimitive() && parameters[0].isAssignableFrom(parameterType)))) {
                return method;
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> type, String name, int parameterCount) {
        for (Method method : allMethods(type)) {
            if (method.getName().equals(name) && method.getParameterTypes().length == parameterCount) return method;
        }
        return null;
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Continue through the binding hierarchy.
            }
        }
        return null;
    }

    private static List<Method> allMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) methods.add(method);
        }
        return methods;
    }

    private static final class State {
        final LinkedHashMap<Long, Object> selected = new LinkedHashMap<>();
        final WeakHashMap<View, Row> rows = new WeakHashMap<>();
        List<Object> queue = new ArrayList<>();
        int next;
        boolean processing;
    }

    private static final class Row {
        final long pid;
        final ImageView icon;
        final int originalVisibility;
        final CharSequence originalDescription;
        ImageView checkOverlay;
        boolean customized;

        Row(long pid, ImageView icon) {
            this.pid = pid;
            this.icon = icon;
            this.originalVisibility = icon.getVisibility();
            this.originalDescription = icon.getContentDescription();
        }

        void render(boolean selected, View root) {
            if (selected) {
                checkOverlay = ensureOverlay(root, checkOverlay, icon);
                if (checkOverlay != null) {
                    icon.setVisibility(View.INVISIBLE);
                    checkOverlay.setVisibility(View.VISIBLE);
                }
                icon.setContentDescription("Selected");
                customized = true;
            } else {
                reset(root);
            }
            root.setActivated(selected);
        }

        void reset(View root) {
            if (!customized) return;
            icon.setVisibility(originalVisibility);
            icon.setContentDescription(originalDescription);
            if (checkOverlay != null) {
                checkOverlay.setVisibility(View.GONE);
            }
            customized = false;
        }

        private static ImageView ensureOverlay(View root, ImageView overlay, ImageView source) {
            if (overlay != null) return overlay;
            if (!(root instanceof ViewGroup)) return null;
            ImageView created = new ImageView(root.getContext());
            created.setTag("voidhack.multiple_playlist_check");
            created.setImageDrawable(actionModeDrawable(root.getContext()));
            created.setContentDescription("Selected");
            created.setClickable(false);
            created.setFocusable(false);
            ViewGroup.LayoutParams sourceParams = source.getLayoutParams();
            ViewGroup.LayoutParams params = copyLayoutParams(sourceParams);
            created.setLayoutParams(params);
            created.setPadding(source.getPaddingLeft(), source.getPaddingTop(),
                    source.getPaddingRight(), source.getPaddingBottom());
            created.setScaleType(source.getScaleType());
            ((ViewGroup) root).addView(created);
            return created;
        }

        private static ViewGroup.LayoutParams copyLayoutParams(ViewGroup.LayoutParams source) {
            if (source == null) return new ViewGroup.LayoutParams(-2, -2);
            try {
                Constructor<?> constructor = source.getClass().getConstructor(ViewGroup.LayoutParams.class);
                Object copy = constructor.newInstance(source);
                if (copy instanceof ViewGroup.LayoutParams) {
                    return (ViewGroup.LayoutParams) copy;
                }
            } catch (Throwable ignored) {
                // Reusing the native parameters is safer than linking an optional host class.
            }
            return source;
        }
    }

    private static final class CheckmarkDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float density;

        CheckmarkDrawable(float density) {
            this.density = density;
            paint.setColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(2.25f * density);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            float left = bounds.left + bounds.width() * 0.22f;
            float middle = bounds.top + bounds.height() * 0.53f;
            path.reset();
            path.moveTo(left, middle);
            path.lineTo(bounds.left + bounds.width() * 0.43f,
                    bounds.top + bounds.height() * 0.72f);
            path.lineTo(bounds.left + bounds.width() * 0.80f,
                    bounds.top + bounds.height() * 0.29f);
            canvas.drawPath(path, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        @Override public int getIntrinsicWidth() { return Math.round(24f * density); }
        @Override public int getIntrinsicHeight() { return Math.round(24f * density); }
    }
}
