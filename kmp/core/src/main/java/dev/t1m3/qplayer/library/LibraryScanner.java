package dev.t1m3.qplayer.library;

import dev.t1m3.qplayer.audio.MetadataReader;
import dev.t1m3.qplayer.model.Track;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Recursively scans a folder for supported audio files and builds {@link Track}
 * descriptors. Tag/duration/cover reading is delegated to a platform
 * {@link MetadataReader}; sidecar / embedded cover + lyric discovery and the
 * filename fallback are platform-neutral (java.nio only), so this dexes for
 * Android. Results are cached by {@link LibraryCache} so an unchanged file skips
 * the expensive re-read on the next scan.
 */
public final class LibraryScanner {

    private static final String[] DEFAULT_EXTS = {".wav", ".mp3", ".ogg", ".flac", ".m4a", ".mp4"};

    private final MetadataReader reader;
    private final String[] extensions;
    private final LibraryCache cache = new LibraryCache();

    public LibraryScanner(MetadataReader reader) {
        this.reader = reader;
        this.extensions = DEFAULT_EXTS;
    }

    /** Use the host's audio extensions, each including the leading dot and in lowercase. */
    public LibraryScanner(MetadataReader reader, String[] extensions) {
        this.reader = reader;
        this.extensions = extensions.clone();
    }

    /** Synchronous recursive scan. Callers thread it; order is filesystem walk order. */
    public List<Track> scan(String folder) {
        List<Track> out = new ArrayList<>();
        Path root = Paths.get(folder);
        if (!Files.isDirectory(root)) {
            Logger.warn("LibraryScanner: folder not found: {}", folder);
            return out;
        }
        Map<String, Track> cached = cache.load();
        Map<Path, DirListing> dirFiles = new HashMap<>();
        Map<Path, String[]> sharedCoverCache = new HashMap<>();
        Map<Path, String> coverVersionCache = new HashMap<>();
        Map<String, Boolean> readableCache = new HashMap<>();
        int[] reused = {0};
        boolean[] dirty = {false};
        try {
            Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE,
                    new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (attrs.isRegularFile() && isAudio(file)) {
                        Track t = resolve(file, attrs.size(), attrs.lastModifiedTime().toMillis(),
                                cached, dirFiles, sharedCoverCache, coverVersionCache,
                                readableCache, reused, dirty);
                        if (t != null) out.add(t);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            Logger.exception(e);
        }
        if (dirty[0] || out.size() != cached.size()) {
            cache.save(out);
        }
        Logger.info("LibraryScanner: scan done, {} tracks ({} reused from cache)", out.size(), reused[0]);
        return out;
    }

    /** Cache hit (unchanged file) reuses metadata; otherwise a full build. */
    private Track resolve(Path audio, long size, long mtime, Map<String, Track> cached,
                          Map<Path, DirListing> dirFiles, Map<Path, String[]> sharedCoverCache,
                          Map<Path, String> coverVersionCache, Map<String, Boolean> readableCache,
                          int[] reused, boolean[] dirty) {
        String filePath = audio.toString();
        Track prev = cached.get(filePath);
        if (LibraryCache.isFresh(prev, size, mtime)) {
            LibraryCache.Resources resources = cache.resources(filePath);
            if (resources == null
                    || (resources.embeddedCover
                            && (!readable(prev.coverThumbPath, readableCache)
                                    || !readable(prev.coverLocalPath, readableCache)))
                    || (resources.embeddedLyric != null
                            && !readable(resources.embeddedLyric, readableCache))) {
                dirty[0] = true;
                return buildTrack(audio, size, mtime, dirFiles, sharedCoverCache,
                        coverVersionCache, readableCache);
            }
            if (refreshResources(prev, audio, resources, dirFiles, sharedCoverCache,
                    coverVersionCache, readableCache)) {
                dirty[0] = true;
            }
            reused[0]++;
            return prev;
        }
        dirty[0] = true;
        return buildTrack(audio, size, mtime, dirFiles, sharedCoverCache,
                coverVersionCache, readableCache);
    }

    private Track buildTrack(Path audio, long size, long mtime,
                             Map<Path, DirListing> dirFiles, Map<Path, String[]> sharedCoverCache,
                             Map<Path, String> coverVersionCache, Map<String, Boolean> readableCache) {
        Track t = new Track();
        t.source = Track.Source.LOCAL;
        t.filePath = audio.toString();
        t.fileSize = size;
        t.fileMtime = mtime;
        String fileName = audio.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String base = dot >= 0 ? fileName.substring(0, dot) : fileName;

        // Filename defaults — the MetadataReader overwrites what it can read.
        t.title = base;
        t.artist = "";
        t.album = "";
        t.durationMs = 0L;

        try {
            reader.read(t);
        } catch (Throwable e) {
            Logger.warn("LibraryScanner: tag read failed for {}: {}", audio, e.getMessage());
        }

        LibraryCache.Resources resources = new LibraryCache.Resources();
        resources.embeddedCover = t.coverBytes != null;
        if (resources.embeddedCover) cache.writeCovers(t, t.filePath, t.coverBytes);
        t.coverBytes = null;
        String embedded = t.embeddedLyricText != null ? t.embeddedLyricText : extractEmbeddedLyric(audio);
        t.embeddedLyricText = null;
        if (embedded != null) resources.embeddedLyric = cache.writeLyric(t.filePath, embedded);
        cache.resources(t.filePath, resources);
        refreshResources(t, audio, resources, dirFiles, sharedCoverCache,
                coverVersionCache, readableCache);
        return t;
    }

    private boolean refreshResources(Track track, Path audio, LibraryCache.Resources resources,
                                     Map<Path, DirListing> dirFiles, Map<Path, String[]> sharedCoverCache,
                                     Map<Path, String> coverVersionCache,
                                     Map<String, Boolean> readableCache) {
        boolean changed = false;
        String base = baseName(audio);
        Path parent = audio.getParent();
        DirListing listing = listDir(parent, dirFiles);
        if (!resources.embeddedCover) {
            Path cover = sidecarCover(parent, base, listing);
            String version = cover == null ? null : coverVersion(cover, coverVersionCache);
            if (!java.util.Objects.equals(resources.coverSource, version)
                    || (cover != null && (!readable(track.coverThumbPath, readableCache)
                            || !readable(track.coverLocalPath, readableCache)))) {
                String prevThumb = track.coverThumbPath;
                String prevLocal = track.coverLocalPath;
                track.coverThumbPath = null;
                track.coverLocalPath = null;
                if (cover != null) {
                    String[] shared = sharedCoverCache.get(cover);
                    if (shared != null) {
                        track.coverThumbPath = shared[0];
                        track.coverLocalPath = shared[1];
                    } else {
                        try {
                            cache.writeCovers(track, cover.toString(), StorageFiles.readBytes(cover));
                            sharedCoverCache.put(cover, new String[]{track.coverThumbPath, track.coverLocalPath});
                            if (track.coverThumbPath != null) readableCache.put(track.coverThumbPath, Boolean.TRUE);
                            if (track.coverLocalPath != null) readableCache.put(track.coverLocalPath, Boolean.TRUE);
                        } catch (IOException e) {
                            Logger.warn("LibraryScanner: cover read failed for {}: {}", cover, e.getMessage());
                        }
                    }
                }
                if (!java.util.Objects.equals(resources.coverSource, version)
                        || !java.util.Objects.equals(prevThumb, track.coverThumbPath)
                        || !java.util.Objects.equals(prevLocal, track.coverLocalPath)) {
                    changed = true;
                }
                resources.coverSource = version;
            }
            if (cover == null && (track.coverThumbPath != null || track.coverLocalPath != null)) {
                track.coverThumbPath = null;
                track.coverLocalPath = null;
                changed = true;
            }
        }
        String nextLyric = pickSidecar(parent, base, listing,
                ".ttml", ".lys", ".qrc", ".yrc", ".eslrc", ".wordtime.lrc", ".lrc");
        if (nextLyric == null) nextLyric = resources.embeddedLyric;
        String nextTrans = pickSidecar(parent, base, listing, ".tlrc", ".translation.lrc");
        String nextRomaji = pickSidecar(parent, base, listing, ".romaji.lrc", ".romaji.lys");
        if (!java.util.Objects.equals(track.lyricFilePath, nextLyric)
                || !java.util.Objects.equals(track.translationFilePath, nextTrans)
                || !java.util.Objects.equals(track.romajiFilePath, nextRomaji)) {
            changed = true;
        }
        track.lyricFilePath = nextLyric;
        track.translationFilePath = nextTrans;
        track.romajiFilePath = nextRomaji;
        return changed;
    }

    private static final class DirListing {
        static final DirListing EMPTY = new DirListing(Collections.emptySet(), Collections.emptyMap());
        final Set<String> exact;
        final Map<String, String> lowerToActual;

        DirListing(Set<String> exact, Map<String, String> lowerToActual) {
            this.exact = exact;
            this.lowerToActual = lowerToActual;
        }

        boolean isEmpty() {
            return exact.isEmpty();
        }

        String resolve(String name) {
            if (exact.contains(name)) return name;
            return lowerToActual.get(name.toLowerCase(Locale.ROOT));
        }
    }

    private static DirListing listDir(Path dir, Map<Path, DirListing> dirFiles) {
        if (dir == null) return DirListing.EMPTY;
        DirListing existing = dirFiles.get(dir);
        if (existing != null) return existing;
        String[] names = dir.toFile().list();
        DirListing listing;
        if (names == null || names.length == 0) {
            listing = DirListing.EMPTY;
        } else {
            Set<String> exact = new HashSet<>(names.length * 2);
            Map<String, String> lower = new HashMap<>(names.length * 2);
            for (String n : names) {
                exact.add(n);
                lower.putIfAbsent(n.toLowerCase(Locale.ROOT), n);
            }
            listing = new DirListing(exact, lower);
        }
        dirFiles.put(dir, listing);
        return listing;
    }

    /** Reusable per-batch directory listing cache for {@link #discoverSidecars(Track, SidecarCache)}. */
    public static final class SidecarCache {
        final Map<Path, DirListing> dirs = new HashMap<>();
        final Map<String, Boolean> readable = new HashMap<>();
    }

    /** Restore queue-side local resource paths without reading tags or lyrics. */
    public static void discoverSidecars(Track track) {
        discoverSidecars(track, null);
    }

    /** Restore queue-side local resource paths using an optional batch directory cache. */
    public static void discoverSidecars(Track track, SidecarCache cache) {
        if (track == null || track.filePath == null || track.filePath.isEmpty()) return;
        Path audio = Paths.get(track.filePath);
        String base = baseName(audio);
        Path parent = audio.getParent();
        DirListing listing = cache != null
                ? listDir(parent, cache.dirs)
                : listDirOnce(parent);
        Map<String, Boolean> readableCache = cache != null ? cache.readable : null;
        track.lyricFilePath = discoveredOrExisting(track.lyricFilePath, pickSidecar(parent, base, listing,
                ".ttml", ".lys", ".qrc", ".yrc", ".eslrc", ".wordtime.lrc", ".lrc"), readableCache);
        track.translationFilePath = discoveredOrExisting(track.translationFilePath,
                pickSidecar(parent, base, listing, ".tlrc", ".translation.lrc"), readableCache);
        track.romajiFilePath = discoveredOrExisting(track.romajiFilePath,
                pickSidecar(parent, base, listing, ".romaji.lrc", ".romaji.lys"), readableCache);
    }

    private static DirListing listDirOnce(Path dir) {
        if (dir == null) return DirListing.EMPTY;
        String[] names = dir.toFile().list();
        if (names == null || names.length == 0) return DirListing.EMPTY;
        Set<String> exact = new HashSet<>(names.length * 2);
        Map<String, String> lower = new HashMap<>(names.length * 2);
        for (String n : names) {
            exact.add(n);
            lower.putIfAbsent(n.toLowerCase(Locale.ROOT), n);
        }
        return new DirListing(exact, lower);
    }

    private static String discoveredOrExisting(String existing, String discovered,
                                               Map<String, Boolean> readableCache) {
        return discovered != null ? discovered : readable(existing, readableCache) ? existing : null;
    }

    private static boolean readable(String value, Map<String, Boolean> cache) {
        if (value == null) return false;
        if (cache != null) {
            Boolean cached = cache.get(value);
            if (cached != null) return cached;
        }
        boolean ok;
        try {
            Path path = Paths.get(value);
            ok = Files.isRegularFile(path) && Files.isReadable(path);
        } catch (RuntimeException e) {
            ok = false;
        }
        if (cache != null) cache.put(value, ok);
        return ok;
    }

    private static String baseName(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(0, dot) : name;
    }

    private static String coverVersion(Path path, Map<Path, String> cache) {
        if (path == null) return null;
        String existing = cache.get(path);
        if (existing != null) return existing;
        String version;
        try {
            version = path + ":" + Files.size(path) + ":" + Files.getLastModifiedTime(path);
        } catch (IOException e) {
            version = path.toString();
        }
        cache.put(path, version);
        return version;
    }

    private static String extractEmbeddedLyric(Path audio) {
        try (InputStream in = Files.newInputStream(audio)) {
            return EmbeddedLyrics.extract(in);
        } catch (Throwable e) {
            return null;
        }
    }

    private boolean isAudio(Path p) {
        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot < 0) return false;
        int extensionLength = name.length() - dot;
        for (String ext : extensions) {
            if (ext.length() == extensionLength && name.endsWith(ext)) return true;
        }
        return false;
    }

    private static Path sidecarCover(Path dir, String baseName, DirListing listing) {
        if (dir == null || listing.isEmpty()) return null;
        String[] candidates = {
                baseName + ".jpg", baseName + ".jpeg", baseName + ".png",
                "cover.jpg", "cover.jpeg", "cover.png",
                "folder.jpg", "folder.jpeg", "folder.png",
                "album.jpg", "album.jpeg", "album.png",
        };
        for (String name : candidates) {
            String actual = listing.resolve(name);
            if (actual != null) {
                Path p = dir.resolve(actual);
                if (Files.isRegularFile(p) && Files.isReadable(p)) return p;
            }
        }
        return null;
    }

    private static String pickSidecar(Path dir, String base, DirListing listing, String... exts) {
        if (dir == null || listing.isEmpty()) return null;
        for (String ext : exts) {
            String actual = listing.resolve(base + ext);
            if (actual != null) {
                Path candidate = dir.resolve(actual);
                if (Files.isRegularFile(candidate) && Files.isReadable(candidate)) return candidate.toString();
            }
        }
        return null;
    }
}
