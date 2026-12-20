package app.voidhack.extension.applemusic.library;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static app.voidhack.extension.applemusic.library.MusicReflection.call;
import static app.voidhack.extension.applemusic.library.MusicReflection.create;

/** One in-memory response for Apple's normal playlist data source. No library writes or catalog query. */
final class SmartPlaylistMedia {
    private static final String MODELS = "com.apple.android.music.mediaapi.models.";
    private static final String REPOSITORY = "com.apple.android.music.mediaapi.repository.";
    private final Object response, command;
    final Object playlist;

    SmartPlaylistMedia(SmartPlaylist rule, List<SmartPlaylistLibrary.Track> tracks, AtomicBoolean stop, String cover)
            throws ReflectiveOperationException {
        Class<?> entity = Class.forName(MODELS + "MediaEntity");
        Class<?> song = Class.forName("com.apple.android.music.model.Song");
        Constructor<?> convertSong = Class.forName(MODELS + "Song").getConstructor(song);
        Constructor<?> convertVideo = Class.forName(MODELS + "MusicVideo")
                .getConstructor(Class.forName("com.apple.android.music.model.MusicVideo"));
        Method setId = entity.getMethod("setId", String.class);
        Method attributes = entity.getMethod("getLibraryAttributes");
        Method position = Class.forName(MODELS + "internals.ItemLibraryAttributes")
                .getMethod("setPositionInPlaylist", int.class);
        Object[] songs = (Object[]) Array.newInstance(entity, tracks.size());
        Map<String, Set<Integer>> indices = new HashMap<>();
        for (int i = 0; i < tracks.size(); i++) {
            if (stop.get()) throw new CancellationException();
            SmartPlaylistLibrary.Track track = tracks.get(i);
            Object item = (song.isInstance(track.song) ? convertSong : convertVideo).newInstance(track.song);
            setId.invoke(item, track.key);
            position.invoke(attributes.invoke(item), i);
            songs[i] = item;
            indices.put(track.key, Collections.singleton(i));
        }
        Object relationship = create(MODELS + "internals.Relationship");
        call(relationship, "setEntities", (Object) songs);
        call(relationship, "setIdsToIndex", indices);

        Object source = create("com.apple.android.music.model.Playlist");
        call(source, "setSmart", true);
        if (cover != null) call(source, "setImageUrl", cover);
        call(source, "setInLibrary", true);
        call(source, "setLibraryTrackCount", songs.length);
        playlist = create(MODELS + "Playlist", source);
        // The native toolbar offers sharing for a nonempty catalog ID.
        call(playlist, "setId", "");
        // Set the literal name after conversion. The legacy Playlist.getTitle() parses HTML.
        call(call(playlist, "getAttributes"), "setName", rule.name);
        call(call(playlist, "getLibraryAttributes"), "setItemCount", songs.length);
        call(playlist, "setRelationships", Collections.singletonMap("tracks", relationship));
        Object[] data = (Object[]) Array.newInstance(entity, 1);
        data[0] = playlist;
        response = create(REPOSITORY + "MediaApiResponse");
        call(response, "setData", (Object) data);
        call(response, "setSources", Collections.singleton(2)); // Media library
        call(response, "setRelationshipName", "tracks");
        Object builder = create(REPOSITORY + "cmd.MediaApiQueryCmd$Builder");
        call(builder, "forEntity", playlist);
        call(builder, "withSources", Collections.singleton(2));
        command = call(builder, "build");
    }

    void submit(Object model) throws ReflectiveOperationException {
        Method submit = model.getClass().getDeclaredMethod("submitPlaylistResponse",
                response.getClass(), command.getClass());
        submit.setAccessible(true);
        submit.invoke(model, response, command);
    }
}
