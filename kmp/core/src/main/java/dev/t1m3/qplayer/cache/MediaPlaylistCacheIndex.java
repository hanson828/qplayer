package dev.t1m3.qplayer.cache;

import com.google.gson.Gson;
import dev.t1m3.qplayer.media.MediaId;
import dev.t1m3.qplayer.media.MediaKind;
import dev.t1m3.qplayer.media.MediaRef;
import dev.t1m3.qplayer.media.Playlist;
import dev.t1m3.qplayer.media.Song;
import dev.t1m3.qplayer.store.AppDirs;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Bounded, source-qualified playlist snapshots for offline reopening. */
public final class MediaPlaylistCacheIndex {
    private static final int SCHEMA = 1;
    private static final int MAX_ENTRIES = 100;
    private final Path file = AppDirs.indexFile("playlists-v2.json");
    private final Gson gson = new Gson();
    private final Object saveLock = new Object();
    private final Map<String, Playlist> byId = Collections.synchronizedMap(
            new LinkedHashMap<String, Playlist>(32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Playlist> entry) {
                    return size() > MAX_ENTRIES;
                }
            });
    /** Tiny metadata summary retained across trimMemory() so displayName/artworkUrl never reload JSON on UI thread. */
    private final Map<String, Summary> summaries = new LinkedHashMap<>(32, 0.75f, true);
    private volatile boolean dirty;
    private volatile boolean memoryEvicted;
    private volatile boolean loadFailed;

    public void load() {
        synchronized (saveLock) {
            if (!Files.isRegularFile(file)) {
                synchronized (byId) {
                    summaries.clear();
                    memoryEvicted = false;
                    loadFailed = false;
                }
                return;
            }
            try {
                State state = gson.fromJson(StorageFiles.readUtf8(file), State.class);
                if (state == null || state.schemaVersion != SCHEMA || state.items == null) {
                    throw new java.io.IOException("unsupported playlist metadata index");
                }
                synchronized (byId) {
                    for (Playlist playlist : state.items) {
                        if (byId.size() >= MAX_ENTRIES) break;
                        if (valid(playlist)) {
                            if (byId.putIfAbsent(playlist.id, playlist) == null) {
                                putSummaryLocked(playlist);
                            }
                        }
                    }
                    memoryEvicted = false;
                    loadFailed = false;
                }
            } catch (Throwable error) {
                synchronized (byId) {
                    // Keep memoryEvicted/loadFailed set so a transient read failure does not
                    // let a later single upsert() overwrite existing entries on disk.
                    loadFailed = true;
                }
                Logger.warn("MediaPlaylistCacheIndex load failed: {}", error.getMessage());
            }
        }
    }

    private void ensureLoaded() {
        if (memoryEvicted) load();
    }

    public void upsert(Playlist playlist) {
        if (!valid(playlist)) return;
        Playlist copy = deepCopy(playlist);
        synchronized (saveLock) {
            if (memoryEvicted && !loadFailed) load();
            synchronized (byId) {
                byId.put(copy.id, copy);
                putSummaryLocked(copy);
                dirty = true;
            }
        }
    }

    public Playlist get(String id) {
        if (id == null || id.isEmpty()) return null;
        ensureLoaded();
        synchronized (byId) {
            Playlist value = byId.get(id);
            return value != null ? deepCopy(value) : null;
        }
    }

    /** Fast metadata read without reloading full song lists after trimMemory(). */
    public String displayName(String id) {
        if (id == null || id.isEmpty()) return "";
        if (memoryEvicted && !Files.isRegularFile(file)) {
            load();
            return "";
        }
        synchronized (byId) {
            Summary summary = summaries.get(id);
            if (summary != null) return summary.name;
            Playlist value = byId.get(id);
            if (value != null) return value.name != null ? value.name : "";
        }
        return "";
    }

    /** Fast cover URL read without reloading full song lists after trimMemory(). */
    public String artworkUrl(String id) {
        if (id == null || id.isEmpty()) return "";
        if (memoryEvicted && !Files.isRegularFile(file)) {
            load();
            return "";
        }
        synchronized (byId) {
            Summary summary = summaries.get(id);
            if (summary != null) return summary.artworkUrl;
            Playlist value = byId.get(id);
            if (value != null) return resolveArtwork(value);
        }
        return "";
    }

    /** Release clean in-memory cached playlists when backgrounded; reloads lazily on demand. */
    public void trimMemory() {
        synchronized (saveLock) {
            synchronized (byId) {
                if (dirty || byId.isEmpty()) return;
                byId.clear();
                memoryEvicted = true;
            }
        }
    }

    public void save() {
        synchronized (saveLock) {
            if (loadFailed) {
                Logger.warn("MediaPlaylistCacheIndex save skipped after previous load failure");
                return;
            }
            State state;
            synchronized (byId) {
                if (!dirty) return;
                state = new State();
                // Stored Playlist instances are isolated copies created by upsert()/load()
                // and never handed out without deepCopy(), so save() needs no second deep copy.
                state.items = new ArrayList<>(byId.values());
                dirty = false;
            }
            try {
                StorageFiles.writeUtf8Atomic(file, gson.toJson(state));
            } catch (Throwable error) {
                synchronized (byId) { dirty = true; }
                Logger.warn("MediaPlaylistCacheIndex save failed: {}", error.getMessage());
            }
        }
    }

    private static Playlist deepCopy(Playlist src) {
        Playlist out = new Playlist();
        out.id = src.id;
        out.name = src.name;
        out.description = src.description;
        out.artworkUrl = src.artworkUrl;
        out.coverUrl = src.coverUrl;
        out.coverThumbPath = src.coverThumbPath;
        out.sourceName = src.sourceName;
        out.owner = copyRef(src.owner);
        out.trackCount = src.trackCount;
        out.playCount = src.playCount;
        out.subscribed = src.subscribed;
        out.owned = src.owned;
        out.mutable = src.mutable;
        out.deletable = src.deletable;
        if (src.songs != null) {
            List<Song> songs = new ArrayList<>(src.songs.size());
            for (Song song : src.songs) {
                if (song != null) songs.add(copySong(song));
            }
            out.songs = songs;
        } else {
            out.songs = new ArrayList<>();
        }
        return out;
    }

    private static Song copySong(Song src) {
        Song out = new Song();
        out.id = src.id;
        out.title = src.title;
        out.name = src.name;
        if (src.artists != null) {
            List<MediaRef> artists = new ArrayList<>(src.artists.size());
            for (MediaRef ref : src.artists) artists.add(copyRef(ref));
            out.artists = artists;
        } else {
            out.artists = new ArrayList<>();
        }
        out.album = copyRef(src.album);
        out.durationMs = src.durationMs;
        out.artworkUrl = src.artworkUrl;
        out.coverUrl = src.coverUrl;
        out.coverThumbPath = src.coverThumbPath;
        out.artist = src.artist;
        out.artistMediaId = src.artistMediaId;
        out.artistIdsCsv = src.artistIdsCsv;
        out.artistNamesCsv = src.artistNamesCsv;
        out.isrc = src.isrc;
        out.playable = src.playable;
        out.trial = src.trial;
        out.restricted = src.restricted;
        out.cachedOffline = src.cachedOffline;
        return out;
    }

    private static MediaRef copyRef(MediaRef src) {
        if (src == null) return null;
        return new MediaRef(src.id, src.name);
    }

    private static boolean valid(Playlist playlist) {
        if (playlist == null || playlist.id == null || playlist.id.isEmpty()) return false;
        try { MediaId.parse(playlist.id).requireKind(MediaKind.PLAYLIST); return true; }
        catch (IllegalArgumentException ignored) { return false; }
    }

    private void putSummaryLocked(Playlist playlist) {
        summaries.put(playlist.id, new Summary(
                playlist.name != null ? playlist.name : "",
                resolveArtwork(playlist)));
        while (summaries.size() > MAX_ENTRIES) {
            java.util.Iterator<String> it = summaries.keySet().iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
    }

    private static String resolveArtwork(Playlist value) {
        if (value.artworkUrl != null && !value.artworkUrl.isEmpty()) return value.artworkUrl;
        return value.coverUrl != null ? value.coverUrl : "";
    }

    private static final class Summary {
        final String name;
        final String artworkUrl;

        Summary(String name, String artworkUrl) {
            this.name = name;
            this.artworkUrl = artworkUrl;
        }
    }

    private static final class State {
        int schemaVersion = SCHEMA;
        List<Playlist> items = new ArrayList<>();
    }
}
