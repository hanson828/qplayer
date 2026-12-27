package dev.t1m3.qplayer.kmp.audio;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;

/**
 * A growing disk-cache payload. A non-empty read waits at the pending tail;
 * only a committed payload can return EOF. Handles are short-lived so cache
 * promotion also works on Windows. The timed wait observes external writes
 * without spinning; close wakes it immediately.
 */
final class GrowingFileByteSource implements SeekableByteSource {
    private static final int READ_AHEAD_BYTES = 64 * 1024;
    private static final long DEFAULT_MISSING_GRACE_NS = 1_500_000_000L;
    private File file;
    private final File promoted;
    private final long missingGraceNs;
    private boolean complete;
    private boolean closed;
    private long pos;
    private RandomAccessFile committedRaf;
    private long cachedLength = -1L;
    private final byte[] readBuf = new byte[READ_AHEAD_BYTES];
    private long bufStart;
    private int bufLen;

    GrowingFileByteSource(String path, boolean complete) throws IOException {
        this(path, complete, null, DEFAULT_MISSING_GRACE_NS);
    }

    GrowingFileByteSource(String path, boolean complete, String completePath) throws IOException {
        this(path, complete, completePath, DEFAULT_MISSING_GRACE_NS);
    }

    GrowingFileByteSource(String path, boolean complete, String completePath, long missingGraceNs) throws IOException {
        this.file = new File(path);
        this.promoted = completePath == null ? null : new File(completePath);
        this.complete = complete;
        this.missingGraceNs = Math.max(25_000_000L, missingGraceNs);
        refreshPromotion();
        if (!this.file.isFile()) throw new IOException("missing growing cache: " + path);
    }

    synchronized void markComplete() {
        refreshPromotion();
        complete = true;
        notifyAll();
    }

    private void refreshPromotion() {
        if (promoted != null && file != promoted && promoted.isFile()) {
            file = promoted;
            complete = true;
        }
    }

    private RandomAccessFile openCommitted() throws IOException {
        if (committedRaf == null) {
            committedRaf = new RandomAccessFile(file, "r");
            cachedLength = committedRaf.length();
        }
        return committedRaf;
    }

    private int readFromRaf(RandomAccessFile raf, byte[] dst, int off, int len, long available) throws IOException {
        if (len >= READ_AHEAD_BYTES) {
            raf.seek(pos);
            int n = raf.read(dst, off, (int) Math.min(len, available));
            if (n > 0) pos += n;
            return n;
        }
        int toBuffer = (int) Math.min(READ_AHEAD_BYTES, available);
        raf.seek(pos);
        int filled = raf.read(readBuf, 0, toBuffer);
        if (filled <= 0) return filled;
        bufStart = pos;
        bufLen = filled;
        int copy = Math.min(len, filled);
        System.arraycopy(readBuf, 0, dst, off, copy);
        pos += copy;
        return copy;
    }

    @Override
    public synchronized int read(byte[] dst, int off, int len) throws IOException {
        if (len <= 0) return 0;
        long missingSinceNs = 0L;
        while (true) {
            if (closed) throw new InterruptedIOException("growing audio source closed");
            if (bufLen > 0 && pos >= bufStart && pos < bufStart + bufLen) {
                int bufOff = (int) (pos - bufStart);
                int copy = Math.min(len, bufLen - bufOff);
                System.arraycopy(readBuf, bufOff, dst, off, copy);
                pos += copy;
                return copy;
            }
            refreshPromotion();
            if (complete) {
                if (committedRaf == null && !file.isFile()) {
                    throw new IOException("completed audio cache is missing: " + file);
                }
                RandomAccessFile raf = openCommitted();
                long available = cachedLength - pos;
                if (available <= 0) return -1;
                int n = readFromRaf(raf, dst, off, len, available);
                if (n > 0) return n;
                return -1;
            }
            if (file.isFile()) {
                missingSinceNs = 0L;
                // Keep pending handle short-lived so Windows cache promotion (Files.move) succeeds.
                try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                    long available = raf.length() - pos;
                    if (available > 0) {
                        int n = readFromRaf(raf, dst, off, len, available);
                        if (n > 0) return n;
                    }
                    if (complete) return -1;
                } catch (FileNotFoundException e) {
                    if (file.isFile()) throw e;
                    // The pending path may have been renamed after isFile().
                    refreshPromotion();
                    if (file.isFile()) continue;
                }
            }
            if (complete) throw new IOException("completed audio cache is missing: " + file);
            if (!file.isFile()) {
                long now = System.nanoTime();
                if (missingSinceNs == 0L) {
                    missingSinceNs = now;
                } else if (now - missingSinceNs >= missingGraceNs) {
                    throw new IOException("growing audio cache disappeared: " + file);
                }
            }
            try { wait(25L); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted while buffering growing audio");
            }
        }
    }

    @Override public synchronized boolean hasBuffered(int n) {
        if (closed || complete) return true;
        if (bufLen > 0 && pos >= bufStart && (bufStart + bufLen) - pos >= n) return true;
        refreshPromotion();
        return complete || file.length() - pos >= n;
    }
    @Override public synchronized void seek(long newPos) { pos = Math.max(0L, newPos); }
    @Override public synchronized long position() { return pos; }
    @Override public synchronized long size() {
        refreshPromotion();
        if (!complete) return -1L;
        return cachedLength >= 0L ? cachedLength : file.length();
    }
    @Override public synchronized long downloadedBytes() {
        refreshPromotion();
        return (complete && cachedLength >= 0L) ? cachedLength : file.length();
    }
    @Override public synchronized File backingFile() { refreshPromotion(); return file; }
    @Override public synchronized void close() {
        closed = true;
        if (committedRaf != null) {
            try { committedRaf.close(); } catch (IOException ignored) { }
            committedRaf = null;
        }
        notifyAll();
    }
}
