package dev.t1m3.qplayer.library;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Extracts embedded unsynced lyrics from a local audio stream — the text that
 * Android's {@code MediaMetadataRetriever} can't reach (it has no lyrics API).
 *
 * <p>Handles the two formats that actually carry lyrics in the wild for local
 * libraries: MP3 {@code ID3v2 USLT} frames and FLAC {@code VORBIS_COMMENT}
 * {@code LYRICS}/{@code UNSYNCEDLYRICS} fields. Both keep their metadata at the
 * front of the file, so a bounded streaming scan off the head inspects only the
 * 4-byte magic and frame/block headers, skipping cover art and unsupported
 * containers without buffering megabytes of audio.</p>
 */
public final class EmbeddedLyrics {

    /** Cap how far into the file we scan — tags live up front; bounds work on malformed files. */
    private static final int MAX_HEAD = 4 * 1024 * 1024;
    /** Cap an individual lyric frame/comment block read. */
    private static final int MAX_LYRIC_BLOCK = 2 * 1024 * 1024;

    private EmbeddedLyrics() {}

    /** Returns the embedded lyric text, or null if none / unsupported. Never throws. */
    public static String extract(InputStream in) {
        if (in == null) return null;
        try {
            InputStream stream = in instanceof BufferedInputStream ? in : new BufferedInputStream(in, 8192);
            byte[] magic = new byte[4];
            if (!readFully(stream, magic, 0, 4)) return null;
            if (magic[0] == 'I' && magic[1] == 'D' && magic[2] == '3') {
                return fromId3Stream(stream, magic[3] & 0xff);
            }
            if (magic[0] == 'f' && magic[1] == 'L' && magic[2] == 'a' && magic[3] == 'C') {
                return fromFlacStream(stream);
            }
        } catch (Throwable ignored) {
            // Malformed / truncated tag — treat as "no embedded lyrics".
        }
        return null;
    }

    // ---- ID3v2 (MP3) ----

    private static String fromId3Stream(InputStream in, int major) throws IOException {
        byte[] rest = new byte[6];
        if (!readFully(in, rest, 0, 6)) return null;
        int flags = rest[1] & 0xff;
        boolean tagUnsync = (flags & 0x80) != 0;
        boolean hasExtendedHeader = (flags & 0x40) != 0;
        int tagSize = synchsafe(rest, 2);
        int remaining = Math.min(tagSize, MAX_HEAD - 10);
        if (remaining <= 0) return null;
        if (major == 2) {
            return scanFramesV22Stream(in, remaining, tagUnsync);
        }
        if (hasExtendedHeader && major >= 3) {
            if (remaining < 4) return null;
            byte[] extHdr = new byte[4];
            if (!readFully(in, extHdr, 0, 4)) return null;
            remaining -= 4;
            int skip = major >= 4 ? synchsafe(extHdr, 0) - 4 : be32(extHdr, 0);
            if (skip < 0 || skip > remaining) return null;
            if (skip > 0 && !skipFully(in, skip)) return null;
            remaining -= skip;
        }
        boolean synchsafeFrames = major >= 4;
        byte[] frameHdr = new byte[10];
        while (remaining >= 10) {
            if (!readFully(in, frameHdr, 0, 10)) break;
            remaining -= 10;
            if (frameHdr[0] == 0) break;
            int size = synchsafeFrames ? synchsafe(frameHdr, 4) : be32(frameHdr, 4);
            if (size <= 0 || size > remaining) break;
            remaining -= size;
            if (frameHdr[0] == 'U' && frameHdr[1] == 'S' && frameHdr[2] == 'L' && frameHdr[3] == 'T') {
                int fmtFlags = frameHdr[9] & 0xff;
                boolean compressedOrEncrypted = major >= 4
                        ? (fmtFlags & 0x0C) != 0
                        : (fmtFlags & 0xC0) != 0;
                if (compressedOrEncrypted || size > MAX_LYRIC_BLOCK) {
                    if (!skipFully(in, size)) break;
                    continue;
                }
                byte[] data = new byte[size];
                if (!readFully(in, data, 0, size)) return null;
                boolean frameUnsync = tagUnsync || (major >= 4 && (fmtFlags & 0x02) != 0);
                if (frameUnsync) data = deUnsync(data);
                int startOff = (major >= 4 && (fmtFlags & 0x01) != 0) ? 4 : 0;
                if (startOff < data.length) {
                    String decoded = decodeUslt(data, startOff, data.length - startOff);
                    if (decoded != null) return decoded;
                }
                continue;
            }
            if (!skipFully(in, size)) break;
        }
        return null;
    }

    private static String scanFramesV22Stream(InputStream in, int remaining, boolean tagUnsync)
            throws IOException {
        byte[] frameHdr = new byte[6];
        while (remaining >= 6) {
            if (!readFully(in, frameHdr, 0, 6)) break;
            remaining -= 6;
            if (frameHdr[0] == 0) break;
            int size = ((frameHdr[3] & 0xff) << 16) | ((frameHdr[4] & 0xff) << 8) | (frameHdr[5] & 0xff);
            if (size <= 0 || size > remaining) break;
            remaining -= size;
            if (frameHdr[0] == 'U' && frameHdr[1] == 'L' && frameHdr[2] == 'T') {
                if (size > MAX_LYRIC_BLOCK) {
                    if (!skipFully(in, size)) break;
                    continue;
                }
                byte[] data = new byte[size];
                if (!readFully(in, data, 0, size)) return null;
                if (tagUnsync) data = deUnsync(data);
                String decoded = decodeUslt(data, 0, data.length);
                if (decoded != null) return decoded;
                continue;
            }
            if (!skipFully(in, size)) break;
        }
        return null;
    }

    /** Reverse ID3v2 unsynchronisation: collapse {@code 0xFF 0x00} pairs back to {@code 0xFF}. */
    private static byte[] deUnsync(byte[] data) {
        int outLen = 0;
        for (int i = 0; i < data.length; i++) {
            if (i + 1 < data.length && (data[i] & 0xff) == 0xff && data[i + 1] == 0) {
                outLen++;
                i++;
            } else {
                outLen++;
            }
        }
        if (outLen == data.length) return data;
        byte[] out = new byte[outLen];
        int p = 0;
        for (int i = 0; i < data.length; i++) {
            out[p++] = data[i];
            if (i + 1 < data.length && (data[i] & 0xff) == 0xff && data[i + 1] == 0) {
                i++;
            }
        }
        return out;
    }

    /** USLT data: encoding(1) + language(3) + content-descriptor(\0) + text. */
    private static String decodeUslt(byte[] b, int start, int size) {
        if (size < 5) return null;
        int enc = b[start] & 0xff;
        Charset cs = enc == 1 ? StandardCharsets.UTF_16
                : enc == 2 ? StandardCharsets.UTF_16BE
                : enc == 3 ? StandardCharsets.UTF_8
                : StandardCharsets.ISO_8859_1;
        int p = start + 4; // skip encoding + 3-byte language
        int textStart = skipDescriptor(b, p, start + size, enc);
        if (textStart < 0 || textStart >= start + size) return null;
        String text = new String(b, textStart, start + size - textStart, cs).trim();
        return text.isEmpty() ? null : text;
    }

    /** Advance past the null-terminated descriptor; UTF-16 terminators are 2 bytes. */
    private static int skipDescriptor(byte[] b, int p, int end, int enc) {
        boolean wide = enc == 1 || enc == 2;
        while (p < end) {
            if (wide) {
                if (p + 1 < end && b[p] == 0 && b[p + 1] == 0) return p + 2;
                p += 2;
            } else {
                if (b[p] == 0) return p + 1;
                p++;
            }
        }
        return -1;
    }

    private static int synchsafe(byte[] b, int off) {
        return ((b[off] & 0x7f) << 21) | ((b[off + 1] & 0x7f) << 14)
                | ((b[off + 2] & 0x7f) << 7) | (b[off + 3] & 0x7f);
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16)
                | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
    }

    // ---- FLAC ----

    private static String fromFlacStream(InputStream in) throws IOException {
        int remaining = MAX_HEAD - 4;
        byte[] blockHdr = new byte[4];
        while (remaining >= 4) {
            if (!readFully(in, blockHdr, 0, 4)) break;
            remaining -= 4;
            int header = blockHdr[0] & 0xff;
            boolean last = (header & 0x80) != 0;
            int type = header & 0x7f;
            int len = ((blockHdr[1] & 0xff) << 16) | ((blockHdr[2] & 0xff) << 8) | (blockHdr[3] & 0xff);
            if (len < 0 || len > remaining) break;
            remaining -= len;
            if (type == 4 && len <= MAX_LYRIC_BLOCK) { // VORBIS_COMMENT
                byte[] data = new byte[len];
                if (!readFully(in, data, 0, len)) break;
                String l = fromVorbisComment(data, 0, len);
                if (l != null) return l;
            } else if (!last) {
                if (!skipFully(in, len)) break;
            }
            if (last) break;
        }
        return null;
    }

    /** Vorbis comment block: vendor + count + "KEY=value" entries, all little-endian lengths. */
    private static String fromVorbisComment(byte[] b, int start, int len) {
        int p = start;
        int end = start + len;
        if (p + 4 > end) return null;
        int vendorLen = le32(b, p);
        if (vendorLen < 0 || p + 4L + vendorLen > end) return null;
        p += 4 + vendorLen;
        if (p + 4 > end) return null;
        int count = le32(b, p); p += 4;
        for (int i = 0; i < count && p + 4 <= end; i++) {
            int clen = le32(b, p); p += 4;
            if (clen < 0 || p + (long) clen > end) break;
            String comment = new String(b, p, clen, StandardCharsets.UTF_8);
            p += clen;
            int eq = comment.indexOf('=');
            if (eq <= 0) continue;
            String key = comment.substring(0, eq).toUpperCase(java.util.Locale.ROOT);
            if (key.equals("LYRICS") || key.equals("UNSYNCEDLYRICS")) {
                String v = comment.substring(eq + 1).trim();
                if (!v.isEmpty()) return v;
            }
        }
        return null;
    }

    private static int le32(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16) | ((b[off + 3] & 0xff) << 24);
    }

    private static boolean readFully(InputStream in, byte[] dst, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(dst, off + total, len - total);
            if (n < 0) return false;
            total += n;
        }
        return true;
    }

    private static boolean skipFully(InputStream in, long count) throws IOException {
        long remaining = count;
        byte[] discard = null;
        while (remaining > 0) {
            long skipped = in.skip(remaining);
            if (skipped > 0) {
                remaining -= skipped;
                continue;
            }
            if (discard == null) discard = new byte[4096];
            int n = in.read(discard, 0, (int) Math.min(discard.length, remaining));
            if (n < 0) return false;
            remaining -= n;
        }
        return true;
    }
}
