package dev.t1m3.qplayer.lyric;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.t1m3.qplayer.store.AppDirs;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent disk + in-memory LRU cache for translated lyrics, keyed by
 * {@code (targetLang, lyricsSignature)} so provider-independent lyric texts stay
 * cached across sessions.
 */
public final class LyricTranslationCache {

    private static final int SCHEMA_VERSION = 1;
    private static final int MAX_MEM_ENTRIES = 64;
    private static final int MAX_DISK_FILES = 500;
    private static final Gson GSON = new Gson();

    private final Path dirOverride;
    private volatile int cachedCount = -1;
    private final Map<String, Map<String, String>> memCache =
            new LinkedHashMap<String, Map<String, String>>(MAX_MEM_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Map<String, String>> eldest) {
                    return size() > MAX_MEM_ENTRIES;
                }
            };

    public LyricTranslationCache() {
        this(null);
    }

    /** Test-friendly constructor backed by a specific directory. */
    public LyricTranslationCache(Path dirOverride) {
        this.dirOverride = dirOverride;
    }

    private Path dir() {
        return dirOverride != null ? dirOverride : AppDirs.cacheDir().resolve("lyric-translations");
    }

    private static String cacheKey(String lyricsSignature, String targetLang) {
        String lang = targetLang != null ? targetLang.trim() : "zh-CN";
        String sig = lyricsSignature != null ? lyricsSignature.trim() : "";
        return LyricTranslator.sha256Hex("v" + SCHEMA_VERSION + "|" + lang + "|" + sig).substring(0, 32);
    }

    /** Lock-free-to-disk lookup for immediate UI restore on track switch. */
    public synchronized Map<String, String> peekMemory(String lyricsSignature, String targetLang) {
        if (lyricsSignature == null || lyricsSignature.isEmpty()) return null;
        return memCache.get(cacheKey(lyricsSignature, targetLang));
    }

    /** Check memory first, then read from disk cache. Returns null on cache miss. */
    public Map<String, String> get(String lyricsSignature, String targetLang) {
        if (lyricsSignature == null || lyricsSignature.isEmpty()) return null;
        String key = cacheKey(lyricsSignature, targetLang);
        synchronized (this) {
            Map<String, String> hit = memCache.get(key);
            if (hit != null) return hit;
        }
        Path file = dir().resolve(key + ".json");
        if (!Files.isRegularFile(file)) return null;
        try {
            String raw = StorageFiles.readUtf8(file);
            JsonObject root = new JsonParser().parse(raw).getAsJsonObject();
            JsonElement linesEl = root.get("lines");
            if (linesEl == null || !linesEl.isJsonObject()) return null;
            JsonObject linesObj = linesEl.getAsJsonObject();
            Map<String, String> loaded = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : linesObj.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isJsonNull()) {
                    String val = entry.getValue().getAsString().trim();
                    if (!val.isEmpty()) loaded.put(entry.getKey(), val);
                }
            }
            if (loaded.isEmpty()) return null;
            Map<String, String> immutable = Collections.unmodifiableMap(loaded);
            synchronized (this) {
                memCache.put(key, immutable);
            }
            return immutable;
        } catch (Throwable e) {
            Logger.warn("LyricTranslationCache read failed for {}: {}", file.getFileName(), e.toString());
            return null;
        }
    }

    /** Persist translations to both memory and atomic JSON disk storage. */
    public void put(String lyricsSignature, String targetLang, String engineTag, Map<String, String> translations) {
        if (lyricsSignature == null || lyricsSignature.isEmpty()
                || translations == null || translations.isEmpty()) {
            return;
        }
        String key = cacheKey(lyricsSignature, targetLang);
        Map<String, String> clean = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : translations.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            String k = entry.getKey().trim();
            String v = entry.getValue().trim();
            if (!k.isEmpty() && !v.isEmpty()) clean.put(k, v);
        }
        if (clean.isEmpty()) return;

        Map<String, String> immutable = Collections.unmodifiableMap(clean);
        synchronized (this) {
            memCache.put(key, immutable);
        }

        Path cacheDir = dir();
        try {
            Files.createDirectories(cacheDir);
            JsonObject root = new JsonObject();
            root.addProperty("version", SCHEMA_VERSION);
            root.addProperty("targetLang", targetLang != null ? targetLang.trim() : "zh-CN");
            root.addProperty("engine", engineTag != null ? engineTag : "online");
            root.addProperty("updatedAt", System.currentTimeMillis());
            JsonObject linesObj = new JsonObject();
            for (Map.Entry<String, String> entry : clean.entrySet()) {
                linesObj.addProperty(entry.getKey(), entry.getValue());
            }
            root.add("lines", linesObj);
            StorageFiles.writeUtf8Atomic(cacheDir.resolve(key + ".json"), GSON.toJson(root));
            pruneOldFilesIfNeeded(cacheDir);
            cachedCount = countOnDisk(cacheDir);
        } catch (IOException e) {
            Logger.warn("LyricTranslationCache write failed: {}", e.toString());
        }
    }

    public void remove(String lyricsSignature, String targetLang) {
        if (lyricsSignature == null || lyricsSignature.isEmpty()) return;
        String key = cacheKey(lyricsSignature, targetLang);
        synchronized (this) {
            memCache.remove(key);
        }
        try {
            if (Files.deleteIfExists(dir().resolve(key + ".json")) && cachedCount > 0) {
                cachedCount--;
            }
        } catch (IOException e) {
            Logger.warn("LyricTranslationCache delete failed: {}", e.toString());
        }
    }

    public void clearAll() {
        synchronized (this) {
            memCache.clear();
        }
        Path cacheDir = dir();
        if (!Files.isDirectory(cacheDir)) {
            cachedCount = 0;
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir, "*.json")) {
            for (Path file : stream) {
                try {
                    Files.deleteIfExists(file);
                } catch (IOException ignored) {
                }
            }
            cachedCount = 0;
        } catch (IOException e) {
            Logger.warn("LyricTranslationCache clear failed: {}", e.toString());
        }
    }

    public int count() {
        int current = cachedCount;
        if (current >= 0) return current;
        return refreshCount();
    }

    /** Non-blocking cached file count for UI reads (0 until {@link #refreshCount()} runs). */
    public int peekCount() {
        return Math.max(0, cachedCount);
    }

    /** Scan the cache directory and update the cached file count. Call off the UI/lock thread. */
    public int refreshCount() {
        int counted = countOnDisk(dir());
        cachedCount = counted;
        return counted;
    }

    private static int countOnDisk(Path cacheDir) {
        if (!Files.isDirectory(cacheDir)) return 0;
        int n = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir, "*.json")) {
            for (Path ignored : stream) n++;
        } catch (IOException e) {
            return 0;
        }
        return n;
    }

    private static void pruneOldFilesIfNeeded(Path cacheDir) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(cacheDir, "*.json")) {
            for (Path p : stream) {
                if (Files.isRegularFile(p)) files.add(p);
            }
        } catch (IOException ignored) {
            return;
        }
        if (files.size() <= MAX_DISK_FILES) return;
        files.sort(Comparator.comparingLong(LyricTranslationCache::lastModifiedSafe));
        int toDelete = files.size() - MAX_DISK_FILES;
        for (int i = 0; i < toDelete; i++) {
            try {
                Files.deleteIfExists(files.get(i));
            } catch (IOException ignored) {
            }
        }
    }

    private static long lastModifiedSafe(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }
}
