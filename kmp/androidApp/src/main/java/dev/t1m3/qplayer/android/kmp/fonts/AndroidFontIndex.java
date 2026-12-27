package dev.t1m3.qplayer.android.kmp.fonts;

import android.os.Build;

import dev.t1m3.qplayer.store.AppDirs;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The font files this app can actually open, indexed by family name.
 *
 * <p>The platform only exposes what {@code /system/etc/fonts.xml} declares, so anything
 * an OEM skin or a theme engine installed elsewhere is invisible to it. This index is
 * the font picker's list of installed families and the host's family-to-file lookup:
 * Compose loads a family from its file, so following the font setting for the UI text
 * needs the file behind the family.
 *
 * <p>Scanning parses every candidate file to read its real family name (a file name says
 * nothing about it), so it runs once, on a background thread, and reports when it
 * finishes so the picker's list can be republished.
 */
public final class AndroidFontIndex {

    /** Every directory a normal app might be able to read fonts from. Ones that
     *  don't exist or aren't readable are skipped silently — this list is a
     *  superset across OEMs and Android versions, not a set of requirements. */
    private static final String[] FONT_DIRS = {
        "/system/fonts",
        "/system/font",
        "/system_ext/fonts",
        "/product/fonts",
        "/vendor/fonts",
        "/odm/fonts",
        // Updatable system fonts (API 31+).
        "/data/fonts",
        // MIUI/HyperOS extract an applied theme's fonts here. System-owned, so
        // whether an app can read them depends on the ROM's own permissions and
        // SELinux policy — worth trying, since the framework loads the very same
        // files from inside each app's process.
        "/data/system/theme/fonts",
        "/data/system/theme",
        "/data/theme/fonts",
        // The stock theme that ships on the system partition, always readable.
        "/system/media/theme/default/fonts",
    };

    private static final String[] EXTENSIONS = {".ttf", ".otf", ".ttc", ".otc"};
    /** Guard against a pathological directory; a device ships ~200 font files. */
    private static final int MAX_FILES = 600;

    private static final AndroidFontIndex INSTANCE = new AndroidFontIndex();

    public static AndroidFontIndex instance() {
        return INSTANCE;
    }

    private volatile FontTable table = new FontTable();
    private volatile String[] families = new String[0];
    private volatile boolean scanned;
    private boolean scanning;
    private final List<Runnable> pendingCallbacks = new ArrayList<>();

    private AndroidFontIndex() {
    }

    /**
     * Index the device's font files off the main thread, then run {@code onReady} so the
     * picker's list can be republished. Repeat calls after the first scan run
     * {@code onReady} immediately instead of rescanning — installed fonts don't change
     * while the process lives.
     */
    public void scanAsync(Runnable onReady) {
        boolean alreadyScanned;
        synchronized (this) {
            alreadyScanned = scanned;
            if (!alreadyScanned) {
                if (onReady != null) pendingCallbacks.add(onReady);
                if (scanning) return;
                scanning = true;
            }
        }
        if (alreadyScanned) {
            if (onReady != null) onReady.run();
            return;
        }
        Thread worker = new Thread(() -> {
            try {
                scan();
            } catch (Throwable t) {
                Logger.warn("font index scan failed: {}", t);
            } finally {
                List<Runnable> callbacks;
                synchronized (AndroidFontIndex.this) {
                    scanned = true;
                    scanning = false;
                    callbacks = new ArrayList<>(pendingCallbacks);
                    pendingCallbacks.clear();
                }
                for (Runnable callback : callbacks) {
                    try {
                        callback.run();
                    } catch (Throwable ignored) {
                        // The caller's republish failing must not kill this thread.
                    }
                }
            }
        }, "qplayer-font-index");
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY);
        worker.start();
    }

    private static final class CachedFace {
        final long size;
        final long mtime;
        final String family; // empty string => previously unparseable
        final int weight;

        CachedFace(long size, long mtime, String family, int weight) {
            this.size = size;
            this.mtime = mtime;
            this.family = family;
            this.weight = weight;
        }
    }

    private static Path cacheFile() {
        String base = AppDirs.base();
        if (base == null || base.isEmpty()) return null;
        return AppDirs.cacheDir().resolve("android-font-index-v1.tsv");
    }

    private static Map<String, CachedFace> loadCache() {
        Map<String, CachedFace> map = new HashMap<>();
        Path path = cacheFile();
        if (path == null || !Files.isRegularFile(path)) return map;
        try {
            String raw = StorageFiles.readUtf8(path);
            String[] lines = raw.split("\n");
            for (String line : lines) {
                if (line.isEmpty()) continue;
                int t1 = line.indexOf('\t');
                if (t1 <= 0) continue;
                int t2 = line.indexOf('\t', t1 + 1);
                if (t2 <= t1) continue;
                int t3 = line.indexOf('\t', t2 + 1);
                if (t3 <= t2) continue;
                int t4 = line.indexOf('\t', t3 + 1);
                if (t4 <= t3) continue;
                String filePath = line.substring(0, t1);
                long size = Long.parseLong(line.substring(t1 + 1, t2));
                long mtime = Long.parseLong(line.substring(t2 + 1, t3));
                int weight = Integer.parseInt(line.substring(t3 + 1, t4));
                String family = line.substring(t4 + 1);
                map.put(filePath, new CachedFace(size, mtime, family, weight));
            }
        } catch (Throwable ignored) {
            map.clear();
        }
        return map;
    }

    private static void saveCache(Map<String, CachedFace> entries) {
        Path path = cacheFile();
        if (path == null) return;
        StringBuilder sb = new StringBuilder(entries.size() * 96);
        for (Map.Entry<String, CachedFace> item : entries.entrySet()) {
            String p = item.getKey();
            CachedFace face = item.getValue();
            if (p.indexOf('\t') >= 0 || p.indexOf('\n') >= 0) continue;
            if (face.family.indexOf('\t') >= 0 || face.family.indexOf('\n') >= 0) continue;
            sb.append(p).append('\t')
                    .append(face.size).append('\t')
                    .append(face.mtime).append('\t')
                    .append(face.weight).append('\t')
                    .append(face.family).append('\n');
        }
        try {
            StorageFiles.writeUtf8Atomic(path, sb.toString());
        } catch (Throwable ignored) {
        }
    }

    private static final class Candidate {
        final File file;
        final String path;
        final long size;
        final long mtime;

        Candidate(File file, String path, long size, long mtime) {
            this.file = file;
            this.path = path;
            this.size = size;
            this.mtime = mtime;
        }
    }

    private void scan() {
        long startedAtNanos = System.nanoTime();
        Map<String, CachedFace> previous = loadCache();
        Map<String, CachedFace> updated = new LinkedHashMap<>();
        boolean cacheDirty = false;
        FontTable found = new FontTable();
        int parsed = 0;
        int cachedHits = 0;
        for (Candidate candidate : candidateFiles()) {
            if (parsed >= MAX_FILES) break;
            CachedFace hit = previous.get(candidate.path);
            OpenTypeFace face;
            if (hit != null && hit.size == candidate.size && hit.mtime == candidate.mtime) {
                cachedHits++;
                updated.put(candidate.path, hit);
                face = hit.family.isEmpty() ? null : OpenTypeFace.of(hit.family, hit.weight);
            } else {
                // Unparseable, truncated, or permission-denied — just not a font we can offer.
                face = OpenTypeFace.read(candidate.file);
                updated.put(candidate.path, face == null
                        ? new CachedFace(candidate.size, candidate.mtime, "", 0)
                        : new CachedFace(candidate.size, candidate.mtime, face.family, face.weight));
                cacheDirty = true;
            }
            if (face == null) continue;
            parsed++;
            found.add(candidate.file, face);
        }
        if (cacheDirty || updated.size() != previous.size()) {
            saveCache(updated);
        }
        String[] names = found.families();
        table = found;
        families = names;
        Logger.info("font index: {} families from {} files ({} cached) in {} ms",
                names.length, parsed, cachedHits, (System.nanoTime() - startedAtNanos) / 1_000_000L);
        // The picker shows family names, so a font that is present but listed
        // under an unexpected name is indistinguishable from a missing one
        // without this.
        Logger.info("font index: {}", String.join(", ", names));
    }

    /**
     * Font file paths to try, system-font-config entries first.
     *
     * <p>Logs one line per source. Which directories a given ROM actually lets an
     * app read is the whole question here — a theme engine's font directory is
     * system-owned, and whether that is reachable varies by OEM, Android version
     * and SELinux policy — so the log has to say what was found where rather than
     * just how many fonts turned up.
     */
    private static List<Candidate> candidateFiles() {
        Set<String> seen = new HashSet<>();
        List<Candidate> candidates = new ArrayList<>();
        // The platform's own font config knows about updatable and OEM fonts that
        // are not necessarily in /system/fonts.
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                int before = candidates.size();
                for (android.graphics.fonts.Font font
                        : android.graphics.fonts.SystemFonts.getAvailableFonts()) {
                    File file = font.getFile();
                    if (file == null) continue;
                    String abs = file.getAbsolutePath();
                    if (!seen.add(abs)) continue;
                    Candidate candidate = statCandidate(file, abs);
                    if (candidate != null) candidates.add(candidate);
                }
                Logger.info("font index: SystemFonts gave {} files", candidates.size() - before);
            } catch (Throwable t) {
                Logger.info("font index: SystemFonts unavailable ({})", t);
                // Not fatal: the directory walk below covers the same ground on
                // any device where this API misbehaves.
            }
        }
        for (String dir : FONT_DIRS) {
            File directory = new File(dir);
            File[] files;
            try {
                if (!directory.exists()) continue; // nothing to report
                files = directory.listFiles();
            } catch (Throwable t) {
                Logger.info("font index: {} not readable ({})", dir, t);
                continue;
            }
            if (files == null) {
                // Exists but listFiles() returned null: no read permission, which
                // is the expected answer for a theme engine's own directory.
                Logger.info("font index: {} exists but is not listable", dir);
                continue;
            }
            int added = 0;
            for (File f : files) {
                if (f == null || !hasFontExtension(f.getName())) continue;
                String abs = f.getAbsolutePath();
                if (!seen.add(abs)) continue;
                Candidate candidate = statCandidate(f, abs);
                if (candidate != null) {
                    candidates.add(candidate);
                    added++;
                }
            }
            Logger.info("font index: {} -> {} font files ({} entries)", dir, added, files.length);
        }
        return candidates;
    }

    private static Candidate statCandidate(File file, String abs) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
            if (!attrs.isRegularFile()) return null;
            return new Candidate(file, abs, attrs.size(), attrs.lastModifiedTime().toMillis());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean hasFontExtension(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String extension : EXTENSIONS) {
            if (lower.endsWith(extension)) return true;
        }
        return false;
    }

    /** The families found so far (empty until the scan finishes). */
    public String[] families() {
        return families.clone();
    }

    /** The file of {@code family}'s face nearest {@code weight}, or null when unknown. */
    public File file(String family, int weight) {
        return table.nearest(family, weight);
    }

    /** Whether the scan has finished. */
    public boolean isReady() {
        return scanned;
    }
}
