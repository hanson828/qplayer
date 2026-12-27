package dev.t1m3.qplayer.store;

import dev.t1m3.qplayer.util.Logger;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Common persistence primitives for QPlayer's state, configuration and cache files.
 * Writes always land in a sibling pending file first and then replace the target,
 * so a process kill cannot leave half a JSON document behind.
 */
public final class StorageFiles {

    private static final Map<Path, PathLock> PATH_LOCKS = new HashMap<>();

    private static final class PathLock {
        int refs;
    }

    private StorageFiles() {
    }

    private static Path normalizeKey(Path path) {
        return path == null ? Paths.get("") : path.toAbsolutePath().normalize();
    }

    private static PathLock acquireLock(Path key) {
        synchronized (PATH_LOCKS) {
            PathLock lock = PATH_LOCKS.get(key);
            if (lock == null) {
                lock = new PathLock();
                PATH_LOCKS.put(key, lock);
            }
            lock.refs++;
            return lock;
        }
    }

    private static void releaseLock(Path key, PathLock lock) {
        synchronized (PATH_LOCKS) {
            if (--lock.refs <= 0) {
                PATH_LOCKS.remove(key, lock);
            }
        }
    }

    public static String readUtf8(Path file) throws IOException {
        return new String(readBytes(file), StandardCharsets.UTF_8);
    }

    /**
     * Read a whole file into one array without an NIO channel.
     *
     * <p>{@code Files.readAllBytes} and {@code Files.newInputStream} read through a
     * channel. A large single read there allocates a temporary direct buffer of the
     * same size, and the JDK keeps it in a per-thread cache for the lifetime of the
     * thread. On Android that buffer is a non-movable Java heap array, so every
     * worker that once read a font, image or index kept an equally large copy.
     * {@link FileInputStream} reads straight into the destination array.</p>
     */
    public static byte[] readBytes(Path file) throws IOException {
        try (FileInputStream input = new FileInputStream(file.toFile())) {
            long expected = file.toFile().length();
            if (expected > Integer.MAX_VALUE - 8) throw new IOException("file is too large: " + file);
            byte[] data = new byte[(int) expected];
            int filled = 0;
            while (filled < data.length) {
                int read = input.read(data, filled, data.length - filled);
                if (read < 0) return Arrays.copyOf(data, filled);
                filled += read;
            }
            int next = input.read();
            if (next < 0) return data;
            // The file grew after its length was read; keep everything it now has.
            ByteArrayOutputStream grown = new ByteArrayOutputStream(data.length + 8192);
            grown.write(data, 0, data.length);
            grown.write(next);
            byte[] chunk = new byte[8192];
            for (int read; (read = input.read(chunk)) >= 0; ) grown.write(chunk, 0, read);
            return grown.toByteArray();
        }
    }

    public static void writeUtf8Atomic(Path target, String content) throws IOException {
        writeUtf8Atomic(target, content, false);
    }

    /** Write UTF-8 atomically, optionally restricting the final file to its owner. */
    public static void writeUtf8Atomic(
            Path target, String content, boolean ownerOnly) throws IOException {
        writeBytesAtomic(target, content.getBytes(StandardCharsets.UTF_8), ownerOnly);
    }

    public static void writeBytesAtomic(Path target, byte[] content) throws IOException {
        writeBytesAtomic(target, content, false);
    }

    /** Atomic write for encrypted credentials and key material. The pending and
     * final files are both restricted before they become observable. */
    public static void writeCredentialBytesAtomic(Path target, byte[] content)
            throws IOException {
        writeBytesAtomic(target, content, true);
    }

    static void writeBytesAtomic(Path target, byte[] content, boolean ownerOnly)
            throws IOException {
        Path key = normalizeKey(target);
        PathLock lock = acquireLock(key);
        try {
            synchronized (lock) {
                Path parent = target.getParent();
                if (parent != null) Files.createDirectories(parent);
                Path pending = pendingPath(target);
                try {
                    // Credential writes must never expose their pending file with default umask
                    // permissions, even while bytes are being written before rename.
                    if (ownerOnly) {
                        Files.deleteIfExists(pending);
                        Files.createFile(pending);
                        restrictToOwner(pending);
                    }
                    // FileOutputStream avoids JDK NIO's per-thread cached direct write buffers on Android.
                    try (FileOutputStream out = new FileOutputStream(pending.toFile())) {
                        out.write(content);
                    }
                    if (ownerOnly) restrictToOwner(pending);
                    replaceLocked(pending, target);
                    if (ownerOnly) restrictToOwner(target);
                } finally {
                    Files.deleteIfExists(pending);
                }
            }
        } finally {
            releaseLock(key, lock);
        }
    }

    public static Path pendingPath(Path target) {
        return target.resolveSibling(target.getFileName().toString() + ".pending");
    }

    /** Replace a completed sibling pending file with its final destination. */
    public static void replace(Path source, Path target) throws IOException {
        Path key = normalizeKey(target);
        PathLock lock = acquireLock(key);
        try {
            synchronized (lock) {
                replaceLocked(source, target);
            }
        } finally {
            releaseLock(key, lock);
        }
    }

    private static void replaceLocked(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Move an old file/directory into the new layout only when the target is absent. */
    static boolean moveIfAbsent(Path legacy, Path target) {
        if (legacy == null || target == null) return false;
        Path key = normalizeKey(target);
        PathLock lock = acquireLock(key);
        try {
            synchronized (lock) {
                if (!Files.exists(legacy) || Files.exists(target)) {
                    return false;
                }
                try {
                    Path parent = target.getParent();
                    if (parent != null) Files.createDirectories(parent);
                    try {
                        Files.move(legacy, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
                        Files.move(legacy, target);
                    }
                    return true;
                } catch (IOException e) {
                    Logger.warn("storage migration failed ({} -> {}): {}",
                            legacy.getFileName(), target, e.getMessage());
                    return false;
                }
            }
        } finally {
            releaseLock(key, lock);
        }
    }

    public static void restrictOwnerOnly(Path file) {
        if (file != null && Files.exists(file)) restrictToOwner(file);
    }

    private static void restrictToOwner(Path file) {
        // File's owner-only flags work on Android, Unix and Windows without making
        // the core depend on a platform-specific PosixFilePermission API.
        try {
            java.io.File f = file.toFile();
            f.setReadable(false, false);
            f.setWritable(false, false);
            f.setReadable(true, true);
            f.setWritable(true, true);
        } catch (Throwable ignored) {
        }
    }
}
