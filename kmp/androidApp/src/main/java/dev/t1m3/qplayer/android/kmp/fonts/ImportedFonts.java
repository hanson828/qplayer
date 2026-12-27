package dev.t1m3.qplayer.android.kmp.fonts;

import dev.t1m3.qplayer.store.AppDirs;
import dev.t1m3.qplayer.util.Logger;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Fonts the user handed to the app as a file, rather than ones the platform reports as
 * installed: the Android counterpart of the lyric renderer's {@code ImportedFonts}.
 *
 * <p>A phone's system-wide font change swaps the default typeface inside every app's
 * process, and the file behind it lives wherever that vendor's theme engine put it,
 * usually somewhere an ordinary app cannot read. Importing the file needs no permission
 * and works the same on every vendor. Imported files are copied into
 * {@link AppDirs#fontsDir()} (the directory the desktop uses too) and indexed by the
 * family name inside the file, so they appear in the picker next to the installed ones.
 */
final class ImportedFonts {

    /** TTC/OTC collections are accepted but only their first face is read. */
    private static final String[] EXTENSIONS = {"ttf", "otf", "ttc", "otc"};

    /** A sane cap for a single font file. CJK faces are genuinely large, so this is
     *  deliberately generous; it only exists to stop an obviously wrong file. */
    private static final long MAX_BYTES = 64L * 1024L * 1024L;

    private volatile FontTable table = new FontTable();
    private volatile boolean loaded;

    /** Read whatever is already in the font directory. Cheap — a user imports a
     *  handful of files, not a system font set — so it runs inline. */
    synchronized void reload() {
        FontTable fresh = new FontTable();
        Path dir = AppDirs.fontsDir();
        if (Files.isDirectory(dir)) {
            try (java.util.stream.Stream<Path> entries = Files.list(dir)) {
                for (Path path : (Iterable<Path>) entries::iterator) {
                    File file = path.toFile();
                    if (!file.isFile()) continue;
                    OpenTypeFace face = OpenTypeFace.read(file);
                    if (face != null) fresh.add(file, face);
                }
            } catch (Throwable t) {
                Logger.warn("reading imported fonts failed: {}", t.toString());
            }
        }
        table = fresh;
        loaded = true;
    }

    private void ensureLoaded() {
        if (!loaded) reload();
    }

    /**
     * Copy a picked font into the app's font directory and index it.
     *
     * @return the family name now available, or null when the bytes aren't a font this
     *         build can read (the caller reports that to the user)
     */
    synchronized String importFont(byte[] bytes, String suggestedName) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES) return null;
        // Parse before storing: an unreadable file must not end up in the
        // directory, where it would be re-parsed on every launch forever.
        OpenTypeFace face = OpenTypeFace.read(bytes);
        if (face == null) {
            Logger.warn("imported font could not be parsed: {}", suggestedName);
            return null;
        }
        try {
            Path dir = AppDirs.fontsDir();
            Files.createDirectories(dir);
            Path target = dir.resolve(fileName(face.family, face.weight, suggestedName));
            Files.write(target, bytes);
            ensureLoaded();
            table = table.copyWith(target.toFile(), face);
            Logger.info("imported font {} ({} KiB) as {}", face.family, bytes.length / 1024,
                    target.getFileName());
            return face.family;
        } catch (Throwable t) {
            Logger.warn("storing imported font failed: {}", t.toString());
            return null;
        }
    }

    /** A stable, filesystem-safe name distinguishing both CJK families (via hash)
     *  and multiple weights of the same family, so re-importing the same face overwrites
     *  while distinct weights/CJK families never clobber one another. */
    private static String fileName(String family, int weight, String suggestedName) {
        StringBuilder safe = new StringBuilder();
        for (int i = 0; i < family.length() && safe.length() < 36; i++) {
            char c = family.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (ok) safe.append(c);
        }
        if (safe.length() == 0) safe.append("font");
        return safe + "-" + weight + "-" + familyHashHex(family) + "." + extensionOf(suggestedName);
    }

    private static String familyHashHex(String family) {
        String normalized = family.toLowerCase(Locale.ROOT);
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < normalized.length(); i++) {
            h ^= normalized.charAt(i);
            h *= 0x100000001b3L;
        }
        return String.format(Locale.ROOT, "%08x", (int) (h ^ (h >>> 32)));
    }

    private static String extensionOf(String suggestedName) {
        String lower = suggestedName == null ? "" : suggestedName.toLowerCase(Locale.ROOT);
        for (String extension : EXTENSIONS) {
            if (lower.endsWith('.' + extension)) return extension;
        }
        return "ttf";
    }

    synchronized String[] families() {
        ensureLoaded();
        return table.families();
    }

    /** Returns already-loaded imported families without parsing disk files on startup. */
    String[] familiesIfLoaded() {
        return loaded ? table.families() : new String[0];
    }

    /** Lock-free lookup against already-loaded imported fonts; never blocks UI Frame 1 on I/O. */
    File fileIfLoaded(String family, int weight) {
        return loaded ? table.nearest(family, weight) : null;
    }

    synchronized File file(String family, int weight) {
        ensureLoaded();
        return table.nearest(family, weight);
    }
}
