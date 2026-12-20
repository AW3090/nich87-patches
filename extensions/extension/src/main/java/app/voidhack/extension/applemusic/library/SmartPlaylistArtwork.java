package app.voidhack.extension.applemusic.library;

import android.app.Activity;
import android.app.Fragment;
import android.app.FragmentManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class SmartPlaylistArtwork extends Fragment {
    private static final String TAG = "VoidhackSmartPlaylistArtwork";
    private static final String STORAGE = "voidhack_smart_artwork";
    private static final int PICK = 0x5643;
    private static final int MAX_BYTES = 32 * 1024 * 1024;
    private static final int SIZE = 1024;
    private static final Executor WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Main thread only. A reset or newer selection invalidates an unfinished import.
    private static final Map<String, Object> imports = new HashMap<>();

    private String pendingId;
    private Runnable pendingChanged;

    static void pick(Activity activity, SmartPlaylist rule, Runnable changed) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        FragmentManager manager = activity.getFragmentManager();
        SmartPlaylistArtwork picker = (SmartPlaylistArtwork) manager.findFragmentByTag(TAG);
        if (picker == null) picker = new SmartPlaylistArtwork();
        if (picker.pendingId != null) return;
        try {
            if (!picker.isAdded()) manager.beginTransaction().add(picker, TAG).commitNow();
            picker.pendingId = rule.id;
            picker.pendingChanged = changed;
            picker.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK);
        } catch (RuntimeException error) {
            picker.pendingId = null;
            picker.pendingChanged = null;
            failed(activity, error);
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) pendingId = state.getString("id");
    }

    @Override public void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("id", pendingId);
    }

    @Override public void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK) return;
        String id = pendingId;
        Runnable changed = pendingChanged;
        pendingId = null;
        pendingChanged = null;
        Activity activity = getActivity();
        if (activity == null || id == null || result != Activity.RESULT_OK) return;
        Context context = activity.getApplicationContext();
        Uri uri = data == null ? null : data.getData();
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            failed(context, new IOException("Missing image document"));
            return;
        }
        Object token = new Object();
        imports.put(id, token);
        WORKER.execute(() -> {
            try {
                File staged = prepare(context, uri);
                MAIN.post(() -> {
                    try {
                        if (!imports.remove(id, token) || !publish(context, id, staged)) return;
                    } catch (IOException | RuntimeException error) {
                        failed(context, error);
                        return;
                    } finally {
                        staged.delete();
                    }
                    if (changed != null && !activity.isDestroyed() && !activity.isFinishing()) {
                        changed.run();
                    } else {
                        // A restored picker has the rule ID but no callback to the original screen.
                        SmartPlaylistStore.artworkChanged();
                    }
                });
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                MAIN.post(() -> {
                    if (imports.remove(id, token)) failed(context, error);
                });
            }
        });
    }

    private static SharedPreferences artwork(Context context) {
        return context.getSharedPreferences(STORAGE, Context.MODE_PRIVATE);
    }

    static File file(Context context, String id) {
        String name = artwork(context).getString(id, null);
        if (name == null || name.contains("/") || !name.endsWith(".jpg")) return null;
        File image = new File(new File(context.getFilesDir(), STORAGE), name);
        return image.isFile() ? image : null;
    }

    static void remove(Context context, String id) {
        imports.remove(id);
        File previous = file(context, id);
        artwork(context).edit().remove(id).apply();
        if (previous != null) previous.delete();
    }

    // Check and publish on the same thread as rule edits and deletions.
    private static boolean publish(Context context, String id, File staged) throws IOException {
        for (SmartPlaylist rule : SmartPlaylistStore.saved(context)) {
            if (!rule.id.equals(id)) continue;
            File previous = file(context, id);
            // Apple Music caches by URL, so every replacement needs a fresh path.
            File image = new File(staged.getParentFile(), staged.getName().replace(".tmp", ".jpg"));
            if (!staged.renameTo(image)) throw new IOException("Cannot save artwork");
            artwork(context).edit().putString(id, image.getName()).apply();
            if (previous != null) previous.delete();
            return true;
        }
        return false;
    }

    private static File prepare(Context context, Uri uri) throws IOException {
        // Snapshot even a non-seekable provider stream before inspecting the image.
        File source = File.createTempFile("artwork", ".tmp", context.getCacheDir());
        Bitmap bitmap;
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(source)) {
                if (input == null) throw new IOException("Cannot open artwork");
                byte[] buffer = new byte[16384];
                int total = 0;
                for (int count; (count = input.read(buffer)) != -1;) {
                    total += count;
                    if (total > MAX_BYTES) throw new IOException("Artwork exceeds 32 MB");
                    output.write(buffer, 0, count);
                }
            }
            bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source),
                    (decoder, info, src) -> crop(decoder, info.getSize().getWidth(), info.getSize().getHeight()));
        } finally {
            source.delete();
        }
        try {
            File directory = new File(context.getFilesDir(), STORAGE);
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("No artwork directory");
            File staged = File.createTempFile("cover", ".tmp", directory);
            try (FileOutputStream out = new FileOutputStream(staged)) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw new IOException("JPEG failed");
                return staged;
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                staged.delete();
                throw error;
            }
        } finally {
            bitmap.recycle();
        }
    }

    private static void crop(ImageDecoder decoder, int width, int height) {
        if (width <= 0 || height <= 0 || Math.max(width, height) > 16384
                || (long) width * height > 128_000_000L) {
            throw new IllegalArgumentException("Invalid artwork dimensions");
        }
        // ImageDecoder applies EXIF orientation. Crop in scaled, oriented coordinates.
        float scale = Math.min(1f, Math.min((float) SIZE / Math.min(width, height),
                2f * SIZE / Math.max(width, height)));
        int w = Math.max(1, Math.round(width * scale)), h = Math.max(1, Math.round(height * scale));
        int side = Math.min(w, h), x = (w - side) / 2, y = (h - side) / 2;
        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        decoder.setTargetSize(w, h);
        decoder.setCrop(new Rect(x, y, x + side, y + side));
    }

    private static void failed(Context context, Throwable error) {
        Log.w("SmartPlaylists", "Cannot import artwork", error);
        Toast.makeText(context, LibraryStrings.text(context, "smart_artwork_failed"), Toast.LENGTH_LONG).show();
    }
}
