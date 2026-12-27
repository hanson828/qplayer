package dev.t1m3.qplayer.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.t1m3.qplayer.library.LibraryScanner;
import dev.t1m3.qplayer.media.MediaId;
import dev.t1m3.qplayer.model.Track;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * Persistent local listening statistics (play counts and listened duration per track)
 * and asynchronous aggregation of Top Played / Top Artists / Source Breakdown summaries.
 */
public final class ListeningStatsStore {
    public static final int MAX_ENTRIES = 1000;
    private static final int SCHEMA = 1;
    private static final long MAX_SINGLE_LISTEN_MS = 30L * 60L * 1000L;
    private static final java.util.regex.Pattern ARTIST_SPLIT =
            java.util.regex.Pattern.compile("[/、,&]");

    private final Path file;
    private final Executor ioExecutor;
    private final Map<String, Record> entries = new LinkedHashMap<>();
    private CompletableFuture<Void> loading;
    private CompletableFuture<Void> pending = CompletableFuture.completedFuture(null);
    private boolean loaded;
    private boolean saveQueued;

    private static final class Record {
        Track track;
        int playCount;
        long totalListenedMs;
        long lastPlayedAtMs;
    }

    public static final class ArtistStat {
        public final String name;
        public final int playCount;
        public final int trackCount;

        ArtistStat(String name, int playCount, int trackCount) {
            this.name = name;
            this.playCount = playCount;
            this.trackCount = trackCount;
        }
    }

    public static final class SourceStat {
        public final String providerId;
        public final String label;
        public final int playCount;
        public final int trackCount;

        SourceStat(String providerId, String label, int playCount, int trackCount) {
            this.providerId = providerId;
            this.label = label;
            this.playCount = playCount;
            this.trackCount = trackCount;
        }
    }

    public static final class TrackStat {
        public final Track track;
        public final int playCount;
        public final long totalListenedMs;
        public final long lastPlayedAtMs;

        TrackStat(Track track, int playCount, long totalListenedMs, long lastPlayedAtMs) {
            this.track = track;
            this.playCount = playCount;
            this.totalListenedMs = totalListenedMs;
            this.lastPlayedAtMs = lastPlayedAtMs;
        }
    }

    public static final class Summary {
        public final int totalPlays;
        public final int uniqueTracks;
        public final long totalDurationMs;
        public final List<ArtistStat> topArtists;
        public final List<SourceStat> sourceStats;
        public final List<TrackStat> topPlayed;

        public Summary(int totalPlays, int uniqueTracks, long totalDurationMs,
                       List<ArtistStat> topArtists, List<SourceStat> sourceStats,
                       List<TrackStat> topPlayed) {
            this.totalPlays = totalPlays;
            this.uniqueTracks = uniqueTracks;
            this.totalDurationMs = totalDurationMs;
            this.topArtists = Collections.unmodifiableList(topArtists);
            this.sourceStats = Collections.unmodifiableList(sourceStats);
            this.topPlayed = Collections.unmodifiableList(topPlayed);
        }

        public static Summary empty() {
            return new Summary(0, 0, 0L,
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        }
    }

    public ListeningStatsStore(Path file, Executor ioExecutor) {
        this.file = Objects.requireNonNull(file, "file");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
    }

    public synchronized CompletableFuture<Void> load() {
        if (loading != null) return loading.thenApply(unused -> null);
        CompletableFuture<Void> result = new CompletableFuture<>();
        loading = result;
        ioExecutor.execute(() -> {
            try {
                Map<String, Record> restored = readDisk();
                synchronized (this) {
                    boolean changedDuringLoad = !entries.isEmpty();
                    for (Map.Entry<String, Record> item : restored.entrySet()) {
                        Record existing = entries.get(item.getKey());
                        if (existing == null) {
                            entries.put(item.getKey(), item.getValue());
                        } else {
                            existing.playCount += item.getValue().playCount;
                            existing.totalListenedMs += item.getValue().totalListenedMs;
                            existing.lastPlayedAtMs = Math.max(existing.lastPlayedAtMs, item.getValue().lastPlayedAtMs);
                        }
                    }
                    trimToLimit();
                    loaded = true;
                    if (changedDuringLoad) save();
                }
                result.complete(null);
            } catch (Exception error) {
                // Do not set loaded = true on a failed read: subsequent plays must not
                // overwrite an unreadable listening-stats.json with a partial session.
                Logger.warn("loadListeningStats failed: {}", error.getMessage());
                result.complete(null);
            }
        });
        return result.thenApply(unused -> null);
    }

    public synchronized void recordPlay(Track track) {
        if (track == null) return;
        Track copy = QueuePersistence.copyPersistent(track);
        String id = copy.canonicalId();
        if (id.isEmpty()) return;
        copy.mediaId = id;
        long now = System.currentTimeMillis();
        Record existing = entries.get(id);
        if (existing == null) {
            existing = new Record();
            existing.track = copy;
            existing.playCount = 1;
            existing.lastPlayedAtMs = now;
            entries.put(id, existing);
        } else {
            existing.track = copy;
            existing.playCount++;
            existing.lastPlayedAtMs = now;
        }
        trimToLimit();
        if (loaded) save();
        else load();
    }

    public synchronized void recordListenedDuration(Track track, long listenedMs) {
        if (track == null || listenedMs <= 0L) return;
        String id = track.canonicalId();
        if (id.isEmpty()) return;
        long cap = track.durationMs > 0L ? Math.max(track.durationMs, MAX_SINGLE_LISTEN_MS) : MAX_SINGLE_LISTEN_MS;
        long bounded = Math.min(listenedMs, cap);
        if (bounded <= 0L) return;
        Record existing = entries.get(id);
        if (existing == null) {
            Track copy = QueuePersistence.copyPersistent(track);
            copy.mediaId = id;
            existing = new Record();
            existing.track = copy;
            existing.playCount = 1;
            existing.totalListenedMs = bounded;
            existing.lastPlayedAtMs = System.currentTimeMillis();
            entries.put(id, existing);
            trimToLimit();
        } else {
            existing.totalListenedMs += bounded;
        }
        if (loaded) save();
        else load();
    }

    public synchronized CompletableFuture<Void> pendingWrites() {
        return load().handle((unused, error) -> null).thenCompose(unused -> {
            synchronized (this) {
                return pending.thenApply(ignored -> null);
            }
        });
    }

    /**
     * Compute a complete summary asynchronously off the UI thread, incorporating any
     * legacy playback history rows that predate {@code listening-stats.json}.
     */
    public CompletableFuture<Summary> computeSummaryAsync(
            List<Track> historyTracks,
            Function<String, String> sourceLabelResolver) {
        final List<Track> historyCopy = new ArrayList<>(historyTracks != null ? historyTracks.size() : 0);
        if (historyTracks != null) {
            for (Track track : historyTracks) {
                if (track != null) historyCopy.add(QueuePersistence.copyPersistent(track));
            }
        }
        return load().handle((unused, error) -> null)
                .thenApplyAsync(unused -> computeSummaryInternal(historyCopy, sourceLabelResolver), ioExecutor);
    }

    private Summary computeSummaryInternal(List<Track> historyTracks, Function<String, String> sourceLabelResolver) {
        Map<String, Record> merged = new LinkedHashMap<>();
        synchronized (this) {
            for (Map.Entry<String, Record> entry : entries.entrySet()) {
                Record src = entry.getValue();
                Record copy = new Record();
                // Entries already own detached persistent Track descriptors that are never mutated in place.
                copy.track = src.track;
                copy.playCount = Math.max(1, src.playCount);
                copy.totalListenedMs = Math.max(0L, src.totalListenedMs);
                copy.lastPlayedAtMs = src.lastPlayedAtMs;
                merged.put(entry.getKey(), copy);
            }
        }
        for (int i = 0; i < historyTracks.size(); i++) {
            Track track = historyTracks.get(i);
            String id = track.canonicalId();
            if (id.isEmpty() || merged.containsKey(id)) continue;
            Record seeded = new Record();
            seeded.track = track;
            seeded.playCount = 1;
            seeded.totalListenedMs = Math.max(0L, track.durationMs);
            // Preserve relative recency from MRU list when timestamps are absent.
            seeded.lastPlayedAtMs = Math.max(1L, historyTracks.size() - i);
            merged.put(id, seeded);
        }
        if (merged.isEmpty()) return Summary.empty();

        int totalPlays = 0;
        long totalDurationMs = 0L;
        Map<String, int[]> artistCounts = new HashMap<>(); // [playCount, trackCount]
        Map<String, String> artistDisplay = new HashMap<>();
        Map<String, int[]> sourceCounts = new HashMap<>(); // [playCount, trackCount]
        List<TrackStat> ranked = new ArrayList<>(merged.size());

        for (Record rec : merged.values()) {
            totalPlays += rec.playCount;
            long effectiveMs = rec.totalListenedMs > 0L
                    ? rec.totalListenedMs
                    : Math.max(0L, rec.track.durationMs) * rec.playCount;
            totalDurationMs += effectiveMs;
            ranked.add(new TrackStat(rec.track, rec.playCount, effectiveMs, rec.lastPlayedAtMs));

            String artistLine = rec.track.artist != null ? rec.track.artist.trim() : "";
            if (!artistLine.isEmpty()) {
                Set<String> seenTrackArtists = new HashSet<>();
                for (String rawPart : ARTIST_SPLIT.split(artistLine)) {
                    String part = rawPart.trim();
                    if (part.isEmpty()) continue;
                    String key = part.toLowerCase(java.util.Locale.ROOT);
                    if (!seenTrackArtists.add(key)) continue;
                    artistDisplay.putIfAbsent(key, part);
                    int[] acc = artistCounts.computeIfAbsent(key, k -> new int[2]);
                    acc[0] += rec.playCount;
                    acc[1] += 1;
                }
            }

            String providerId = providerOf(rec.track);
            int[] srcAcc = sourceCounts.computeIfAbsent(providerId, k -> new int[2]);
            srcAcc[0] += rec.playCount;
            srcAcc[1] += 1;
        }

        ranked.sort((a, b) -> {
            int byPlays = Integer.compare(b.playCount, a.playCount);
            if (byPlays != 0) return byPlays;
            int byTime = Long.compare(b.totalListenedMs, a.totalListenedMs);
            if (byTime != 0) return byTime;
            return Long.compare(b.lastPlayedAtMs, a.lastPlayedAtMs);
        });
        if (ranked.size() > 20) ranked = new ArrayList<>(ranked.subList(0, 20));
        List<TrackStat> topPlayed = new ArrayList<>(ranked.size());
        for (TrackStat stat : ranked) {
            topPlayed.add(new TrackStat(QueuePersistence.copyPersistent(stat.track),
                    stat.playCount, stat.totalListenedMs, stat.lastPlayedAtMs));
        }

        List<ArtistStat> topArtists = new ArrayList<>(artistCounts.size());
        for (Map.Entry<String, int[]> entry : artistCounts.entrySet()) {
            topArtists.add(new ArtistStat(
                    artistDisplay.get(entry.getKey()),
                    entry.getValue()[0],
                    entry.getValue()[1]));
        }
        topArtists.sort((a, b) -> {
            int byPlays = Integer.compare(b.playCount, a.playCount);
            if (byPlays != 0) return byPlays;
            return Integer.compare(b.trackCount, a.trackCount);
        });
        if (topArtists.size() > 5) topArtists = new ArrayList<>(topArtists.subList(0, 5));

        List<SourceStat> sourceStats = new ArrayList<>(sourceCounts.size());
        for (Map.Entry<String, int[]> entry : sourceCounts.entrySet()) {
            String pid = entry.getKey();
            String label = sourceLabelResolver != null ? sourceLabelResolver.apply(pid) : pid;
            sourceStats.add(new SourceStat(pid, label != null && !label.isEmpty() ? label : pid,
                    entry.getValue()[0], entry.getValue()[1]));
        }
        sourceStats.sort(Comparator.comparingInt((SourceStat s) -> s.playCount).reversed());

        return new Summary(totalPlays, merged.size(), totalDurationMs, topArtists, sourceStats, topPlayed);
    }

    private static String providerOf(Track track) {
        if (track.source == Track.Source.LOCAL) return "local";
        String id = track.canonicalId();
        if (!id.isEmpty()) {
            try {
                return MediaId.parse(id).provider();
            } catch (IllegalArgumentException ignored) {
            }
        }
        return track.source == Track.Source.NETEASE ? "netease" : "other";
    }

    private void trimToLimit() {
        int excess = entries.size() - MAX_ENTRIES;
        if (excess <= 0) return;
        if (excess == 1) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<String, Record> e : entries.entrySet()) {
                long ts = e.getValue().lastPlayedAtMs;
                if (oldestKey == null || ts < oldestTs) {
                    oldestKey = e.getKey();
                    oldestTs = ts;
                }
            }
            if (oldestKey != null) entries.remove(oldestKey);
            return;
        }
        List<Map.Entry<String, Record>> ordered = new ArrayList<>(entries.entrySet());
        ordered.sort(Comparator.comparingLong(e -> e.getValue().lastPlayedAtMs));
        for (int i = 0; i < excess; i++) {
            entries.remove(ordered.get(i).getKey());
        }
    }

    private Map<String, Record> readDisk() throws IOException {
        Map<String, Record> out = new LinkedHashMap<>();
        if (!Files.exists(file)) return out;
        JsonObject root = JsonParser.parseString(StorageFiles.readUtf8(file)).getAsJsonObject();
        if (!root.has("entries") || !root.get("entries").isJsonArray()) return out;
        JsonArray arr = root.getAsJsonArray("entries");
        LibraryScanner.SidecarCache sidecarCache = new LibraryScanner.SidecarCache();
        for (JsonElement element : arr) {
            if (!element.isJsonObject()) continue;
            JsonObject obj = element.getAsJsonObject();
            if (!obj.has("track") || !obj.get("track").isJsonObject()) continue;
            Track track = QueuePersistence.readTrack(obj.getAsJsonObject("track"), sidecarCache);
            String id = track.canonicalId();
            if (id.isEmpty()) continue;
            Record rec = new Record();
            rec.track = track;
            rec.playCount = Math.max(1, obj.has("playCount") ? obj.get("playCount").getAsInt() : 1);
            rec.totalListenedMs = Math.max(0L, obj.has("totalListenedMs") ? obj.get("totalListenedMs").getAsLong() : 0L);
            rec.lastPlayedAtMs = obj.has("lastPlayedAtMs") ? obj.get("lastPlayedAtMs").getAsLong() : 0L;
            out.put(id, rec);
        }
        return out;
    }

    private void save() {
        if (saveQueued) return;
        saveQueued = true;
        pending = pending.handle((unused, error) -> null).thenRunAsync(() -> {
            List<Record> snapshot;
            synchronized (this) {
                saveQueued = false;
                snapshot = new ArrayList<>(entries.size());
                for (Record rec : entries.values()) {
                    Record copy = new Record();
                    copy.track = rec.track;
                    copy.playCount = rec.playCount;
                    copy.totalListenedMs = rec.totalListenedMs;
                    copy.lastPlayedAtMs = rec.lastPlayedAtMs;
                    snapshot.add(copy);
                }
            }
            try {
                JsonObject root = new JsonObject();
                root.addProperty("schemaVersion", SCHEMA);
                JsonArray arr = new JsonArray();
                for (Record rec : snapshot) {
                    JsonObject obj = new JsonObject();
                    obj.add("track", QueuePersistence.toTrackJson(rec.track));
                    obj.addProperty("playCount", rec.playCount);
                    obj.addProperty("totalListenedMs", rec.totalListenedMs);
                    obj.addProperty("lastPlayedAtMs", rec.lastPlayedAtMs);
                    arr.add(obj);
                }
                root.add("entries", arr);
                StorageFiles.writeUtf8Atomic(file, root.toString());
            } catch (IOException error) {
                Logger.warn("saveListeningStats failed: {}", error.getMessage());
            }
        }, ioExecutor);
    }
}
