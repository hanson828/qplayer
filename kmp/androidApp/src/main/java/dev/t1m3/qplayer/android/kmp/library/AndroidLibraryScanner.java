package dev.t1m3.qplayer.android.kmp.library;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import dev.t1m3.qplayer.audio.MetadataReader;
import dev.t1m3.qplayer.library.EmbeddedLyrics;
import dev.t1m3.qplayer.library.LibraryCache;
import dev.t1m3.qplayer.model.Track;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Android 11+ (Scoped Storage) compatible library scanner using MediaStore.
 *
 * <p>MediaStore enumeration is cheap, but the per-file tag/duration/embedded-art/
 * lyric extraction is not, so results are cached by {@link LibraryCache}: any file
 * whose size + modification time are unchanged since the last scan reuses its
 * cached metadata and skips the expensive read. Embedded covers and embedded
 * lyrics are extracted once to cache files (a path on the {@link Track}, not bytes
 * held for the whole library) so list rows lazy-load art and large libraries don't
 * OOM.
 */
public final class AndroidLibraryScanner {

    public static final String DOWNLOAD_SUBFOLDER = "QPlayer";

    private final ContentResolver resolver;
    private final MetadataReader reader;
    private final LibraryCache cache = new LibraryCache();

    public AndroidLibraryScanner(ContentResolver resolver, MetadataReader reader) {
        this.resolver = resolver;
        this.reader = reader;
    }

    /** Query all audio from MediaStore, reusing cached metadata for unchanged files.
     *  Runs on the caller's thread (keep it off the render thread). */
    public List<Track> scan() {
        List<Track> out = new ArrayList<>();
        Map<String, Track> cached = cache.load();
        Map<String, Uri> downloadSidecars = null;
        Map<Path, DirListing> dirFiles = new HashMap<>();
        Map<Path, String[]> sharedCoverCache = new HashMap<>();
        int reused = 0;
        boolean contentUriChanged = false;
        boolean scanCompleted = false;
        Uri collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;

        String[] projection = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
        };
        String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0";
        String orderBy = MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC";

        try (Cursor cursor = resolver.query(collection, projection, selection, null, orderBy)) {
            if (cursor == null) {
                Logger.warn("AndroidLibraryScanner: MediaStore query returned null");
                return out;
            }
            int idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
            int titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
            int artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
            int albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
            int durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
            int dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);
            int sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE);
            int mtimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED);

            while (cursor.moveToNext()) {
                String filePath = cursor.getString(dataCol);
                if (filePath == null) continue;
                long id = cursor.getLong(idCol);
                long size = cursor.getLong(sizeCol);
                long mtime = cursor.getLong(mtimeCol);
                String contentUri = Uri.withAppendedPath(collection, String.valueOf(id)).toString();

                Track prev = cached.get(filePath);
                if (LibraryCache.isFresh(prev, size, mtime)) {
                    if (!contentUri.equals(prev.contentUri)) {
                        prev.contentUri = contentUri; // ids can change across reboots
                        contentUriChanged = true;
                    }
                    out.add(prev);
                    reused++;
                    continue;
                }
                if (downloadSidecars == null) downloadSidecars = downloadSidecars();
                out.add(buildTrack(cursor, filePath, contentUri, size, mtime,
                        titleCol, artistCol, albumCol, durationCol, downloadSidecars,
                        dirFiles, sharedCoverCache));
            }
            scanCompleted = true;
        } catch (Throwable e) {
            Logger.exception(e);
        }

        if (scanCompleted && (contentUriChanged || reused != out.size() || out.size() != cached.size())) {
            cache.save(out);
        }
        Logger.info("AndroidLibraryScanner: scan done, {} tracks ({} reused from cache)", out.size(), reused);
        return out;
    }

    /** Full (expensive) build for a new or changed file. */
    private Track buildTrack(Cursor cursor, String filePath, String contentUri, long size, long mtime,
            int titleCol, int artistCol, int albumCol, int durationCol, Map<String, Uri> downloadSidecars,
            Map<Path, DirListing> dirFiles, Map<Path, String[]> sharedCoverCache) {
        Track t = new Track();
        t.source = Track.Source.LOCAL;
        t.filePath = filePath;
        t.contentUri = contentUri;
        t.fileSize = size;
        t.fileMtime = mtime;

        String title = cursor.getString(titleCol);
        String artist = cursor.getString(artistCol);
        String album = cursor.getString(albumCol);
        long duration = cursor.getLong(durationCol);
        t.title = title != null ? title : "";
        t.artist = artist != null ? artist : "";
        t.album = album != null ? album : "";
        t.durationMs = duration > 0 ? duration : 0L;

        try {
            reader.read(t); // tags / duration / embedded cover bytes
        } catch (Throwable e) {
            Logger.warn("AndroidLibraryScanner: tag read failed for {}: {}", filePath, e.getMessage());
        }

        // Embedded cover -> downscaled cache files (paths on the Track, not bytes held
        // in memory).
        if (t.coverBytes != null) {
            cache.writeCovers(t, filePath, t.coverBytes);
            t.coverBytes = null;
        }

        File parentFile = new File(filePath).getParentFile();
        Path parent = parentFile != null ? parentFile.toPath() : null;
        String baseName = baseName(filePath);
        if (parent != null) {
            DirListing listing = listDir(parent, dirFiles);
            if (t.coverThumbPath == null) {
                Path coverFile = findSidecarCover(parent, baseName, listing);
                if (coverFile != null) {
                    String[] cachedPaths = sharedCoverCache.get(coverFile);
                    if (cachedPaths != null) {
                        t.coverThumbPath = cachedPaths[0];
                        t.coverLocalPath = cachedPaths[1];
                    } else {
                        try {
                            byte[] sidecar = StorageFiles.readBytes(coverFile);
                            if (sidecar != null && sidecar.length > 0) {
                                cache.writeCovers(t, coverFile.toString(), sidecar);
                                sharedCoverCache.put(coverFile, new String[]{t.coverThumbPath, t.coverLocalPath});
                            }
                        } catch (Throwable ignored) { }
                    }
                }
            }
            t.lyricFilePath = pickLyric(parent, baseName, listing, downloadSidecars,
                    ".ttml", ".lys", ".qrc", ".yrc", ".eslrc", ".wordtime.lrc", ".lrc");
            t.translationFilePath = pickLyric(parent, baseName, listing, downloadSidecars, ".tlrc", ".translation.lrc");
            t.romajiFilePath = pickLyric(parent, baseName, listing, downloadSidecars, ".romaji.lrc", ".romaji.lys");
        }

        // No sidecar lyric -> try the file's embedded lyrics (via content URI so it
        // works under Scoped Storage), skipping container formats EmbeddedLyrics cannot parse.
        if (t.lyricFilePath == null && mayContainEmbeddedLyrics(filePath)) {
            String embedded = extractEmbeddedLyric(contentUri);
            if (embedded != null) t.lyricFilePath = cache.writeLyric(filePath, embedded);
        }
        return t;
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

    private static DirListing listDir(Path dir, Map<Path, DirListing> cache) {
        DirListing existing = cache.get(dir);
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
        cache.put(dir, listing);
        return listing;
    }

    /** Scoped storage may allow a song path while restricting its non-audio sidecars. */
    private Map<String, Uri> downloadSidecars() {
        if (Build.VERSION.SDK_INT < 29) return Collections.emptyMap();
        Uri downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Map<String, Uri> sidecars = new HashMap<>();
        String relativePath = Environment.DIRECTORY_DOWNLOADS + "/" + DOWNLOAD_SUBFOLDER + "/";
        try (Cursor cursor = resolver.query(downloads,
                new String[] {MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA},
                MediaStore.MediaColumns.RELATIVE_PATH + " = ?", new String[] {relativePath}, null)) {
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String path = cursor.getString(1);
                    if (path != null) sidecars.put(path, ContentUris.withAppendedId(downloads, cursor.getLong(0)));
                }
            }
        } catch (RuntimeException error) {
            Logger.warn("AndroidLibraryScanner: download sidecar query failed: {}", error.toString());
        }
        return sidecars;
    }

    private String pickLyric(Path dir, String baseName, DirListing listing,
                             Map<String, Uri> downloadSidecars, String... extensions) {
        for (String extension : extensions) {
            String fileName = baseName + extension;
            String actual = listing.resolve(fileName);
            if (actual != null) {
                Path candidate = dir.resolve(actual);
                if (Files.isRegularFile(candidate) && Files.isReadable(candidate)) {
                    return candidate.toString();
                }
            }
            if (downloadSidecars.isEmpty()) continue;
            Path expected = dir.resolve(fileName);
            Uri uri = downloadSidecars.get(expected.toString());
            if (uri == null) continue;
            try (InputStream stream = resolver.openInputStream(uri)) {
                if (stream != null) return cache.writeLyricSidecar(dir.resolve(baseName).toString(), extension, stream);
            } catch (IOException | SecurityException error) {
                Logger.warn("AndroidLibraryScanner: cannot read download lyric {}: {}", expected, error.toString());
            }
        }
        return null;
    }

    private static boolean mayContainEmbeddedLyrics(String filePath) {
        if (filePath == null) return false;
        int dot = filePath.lastIndexOf('.');
        if (dot < 0) return true;
        String ext = filePath.substring(dot).toLowerCase(Locale.ROOT);
        switch (ext) {
            case ".m4a":
            case ".mp4":
            case ".ogg":
            case ".opus":
            case ".wav":
            case ".wma":
            case ".webm":
            case ".amr":
            case ".aac":
            case ".aiff":
                return false;
            default:
                return true;
        }
    }

    private String extractEmbeddedLyric(String contentUri) {
        try (InputStream in = resolver.openInputStream(Uri.parse(contentUri))) {
            return in == null ? null : EmbeddedLyrics.extract(in);
        } catch (Throwable e) {
            return null;
        }
    }

    private static String baseName(String filePath) {
        String name = new File(filePath).getName();
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(0, dot) : name;
    }

    private static Path findSidecarCover(Path dir, String baseName, DirListing listing) {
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
                if (Files.isRegularFile(p)) return p;
            }
        }
        return null;
    }
}
