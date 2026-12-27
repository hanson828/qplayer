package dev.t1m3.qplayer.android.kmp.fonts;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;

/**
 * The family name and weight a font file declares, read from its OpenType {@code name}
 * and {@code OS/2} tables.
 *
 * <p>The Skija-based Android host asked {@code FontMgr.makeFromFile(path).getFamilyName()}.
 * The Compose host has no Skia binding, and the platform font APIs do not report a
 * family name, so the two tables are read directly. Only the first face of a TTC/OTC
 * collection is read, as before. The family follows FreeType's choice (typographic
 * family, name ID 16, then family, name ID 1; Windows English first, then any Unicode
 * record, then Mac Roman).
 */
final class OpenTypeFace {

    private static final int TAG_TTCF = 0x74746366; // 'ttcf'
    private static final int TAG_NAME = 0x6e616d65; // 'name'
    private static final int TAG_OS2 = 0x4f532f32;  // 'OS/2'
    private static final int SFNT_TRUETYPE = 0x00010000;
    private static final int SFNT_OTTO = 0x4f54544f; // 'OTTO'
    private static final int SFNT_TRUE = 0x74727565; // 'true'
    private static final int SFNT_TYP1 = 0x74797031; // 'typ1'
    private static final int NAME_FAMILY = 1;
    private static final int NAME_TYPOGRAPHIC_FAMILY = 16;
    private static final int WEIGHT_NORMAL = 400;
    private static final int MAX_TABLES = 512;
    private static final int MAX_NAME_TABLE_BYTES = 2 * 1024 * 1024;

    final String family;
    final int weight;

    private OpenTypeFace(String family, int weight) {
        this.family = family;
        this.weight = weight;
    }

    static OpenTypeFace of(String family, int weight) {
        if (family == null || family.isEmpty()) return null;
        int clamped = (weight < 1 || weight > 1000) ? WEIGHT_NORMAL : weight;
        return new OpenTypeFace(family, clamped);
    }

    /**
     * Reads only the SFNT header, table directory, {@code name} table, and 6-byte
     * {@code OS/2} header via positional {@link FileChannel} reads instead of
     * {@code channel.map()}, avoiding retaining multi-megabyte mmap VMAs for every
     * scanned CJK system font.
     *
     * @return the face, or null when the file is not a font this parser can read
     */
    static OpenTypeFace read(File file) {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r");
             FileChannel channel = raf.getChannel()) {
            long size = channel.size();
            if (size < 12 || size > Integer.MAX_VALUE) return null;
            ByteBuffer head = readExact(channel, 0L, (int) Math.min(16L, size));
            if (head == null) return null;
            long fontOffset = 0L;
            if (head.getInt(0) == TAG_TTCF) {
                if (head.limit() < 16 || head.getInt(8) < 1) return null;
                fontOffset = head.getInt(12) & 0xFFFFFFFFL;
                if (fontOffset + 12L > size) return null;
                head = readExact(channel, fontOffset, 12);
                if (head == null) return null;
            }
            int version = head.getInt(0);
            if (version != SFNT_TRUETYPE && version != SFNT_OTTO
                    && version != SFNT_TRUE && version != SFNT_TYP1) {
                return null;
            }
            int numTables = head.getShort(4) & 0xFFFF;
            if (numTables == 0 || numTables > MAX_TABLES) return null;
            long dirBytes = numTables * 16L;
            if (fontOffset + 12L + dirBytes > size) return null;
            ByteBuffer dir = readExact(channel, fontOffset + 12L, (int) dirBytes);
            if (dir == null) return null;
            long nameOffset = -1L;
            int nameLength = 0;
            long os2Offset = -1L;
            int os2Length = 0;
            for (int i = 0; i < numTables; i++) {
                int record = i * 16;
                int tag = dir.getInt(record);
                long offset = dir.getInt(record + 8) & 0xFFFFFFFFL;
                long length = dir.getInt(record + 12) & 0xFFFFFFFFL;
                if (tag == TAG_NAME) {
                    nameOffset = offset;
                    nameLength = length > Integer.MAX_VALUE ? -1 : (int) length;
                } else if (tag == TAG_OS2) {
                    os2Offset = offset;
                    os2Length = length > Integer.MAX_VALUE ? -1 : (int) length;
                }
            }
            if (nameOffset < 0L || nameLength < 6 || nameLength > MAX_NAME_TABLE_BYTES
                    || nameOffset + nameLength > size) {
                return null;
            }
            ByteBuffer nameTable = readExact(channel, nameOffset, nameLength);
            if (nameTable == null) return null;
            String family = familyName(nameTable, 0, nameLength);
            if (family == null || family.isEmpty()) return null;
            int weight = WEIGHT_NORMAL;
            if (os2Offset >= 0L && os2Length >= 6 && os2Offset + 6L <= size) {
                ByteBuffer os2 = readExact(channel, os2Offset, 6);
                if (os2 != null) weight = os2.getShort(4) & 0xFFFF;
            }
            if (weight < 1 || weight > 1000) weight = WEIGHT_NORMAL;
            return new OpenTypeFace(family, weight);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static ByteBuffer readExact(FileChannel channel, long position, int length) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(length);
        long pos = position;
        while (buf.hasRemaining()) {
            int n = channel.read(buf, pos);
            if (n < 0) return null;
            pos += n;
        }
        buf.flip();
        buf.order(ByteOrder.BIG_ENDIAN);
        return buf;
    }

    /** @return the face, or null when the bytes are not a font this parser can read */
    static OpenTypeFace read(byte[] bytes) {
        if (bytes == null || bytes.length < 12) return null;
        try {
            return parse(ByteBuffer.wrap(bytes));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static OpenTypeFace parse(ByteBuffer data) {
        data.order(ByteOrder.BIG_ENDIAN);
        int font = 0;
        if (data.getInt(0) == TAG_TTCF) {
            if (data.getInt(8) < 1) return null;
            font = data.getInt(12);
        }
        int version = data.getInt(font);
        if (version != SFNT_TRUETYPE && version != SFNT_OTTO
                && version != SFNT_TRUE && version != SFNT_TYP1) {
            return null;
        }
        int numTables = data.getShort(font + 4) & 0xFFFF;
        int nameOffset = -1;
        int nameLength = 0;
        int os2Offset = -1;
        int os2Length = 0;
        for (int i = 0; i < numTables; i++) {
            int record = font + 12 + i * 16;
            int tag = data.getInt(record);
            int offset = data.getInt(record + 8);
            int length = data.getInt(record + 12);
            if (tag == TAG_NAME) {
                nameOffset = offset;
                nameLength = length;
            } else if (tag == TAG_OS2) {
                os2Offset = offset;
                os2Length = length;
            }
        }
        if (nameOffset < 0) return null;
        String family = familyName(data, nameOffset, nameLength);
        if (family == null || family.isEmpty()) return null;
        int weight = os2Offset >= 0 && os2Length >= 6
                ? data.getShort(os2Offset + 4) & 0xFFFF : WEIGHT_NORMAL;
        if (weight < 1 || weight > 1000) weight = WEIGHT_NORMAL;
        return new OpenTypeFace(family, weight);
    }

    private static String familyName(ByteBuffer data, int table, int tableLength) {
        String typographic = name(data, table, tableLength, NAME_TYPOGRAPHIC_FAMILY);
        if (typographic != null && !typographic.isEmpty()) return typographic;
        return name(data, table, tableLength, NAME_FAMILY);
    }

    /** The best record for {@code nameId}: Windows English, any Unicode, then Mac Roman. */
    private static String name(ByteBuffer data, int table, int tableLength, int nameId) {
        int count = data.getShort(table + 2) & 0xFFFF;
        int strings = table + (data.getShort(table + 4) & 0xFFFF);
        int bestRank = Integer.MAX_VALUE;
        int bestOffset = -1;
        int bestLength = 0;
        boolean bestUtf16 = false;
        for (int i = 0; i < count; i++) {
            int record = table + 6 + i * 12;
            if (record + 12 > table + tableLength) break;
            int platform = data.getShort(record) & 0xFFFF;
            int encoding = data.getShort(record + 2) & 0xFFFF;
            int language = data.getShort(record + 4) & 0xFFFF;
            int id = data.getShort(record + 6) & 0xFFFF;
            if (id != nameId) continue;
            int rank;
            boolean utf16;
            if (platform == 3 && (encoding == 1 || encoding == 10)) {
                rank = language == 0x0409 ? 0 : 1;
                utf16 = true;
            } else if (platform == 0) {
                rank = 2;
                utf16 = true;
            } else if (platform == 1 && encoding == 0) {
                rank = language == 0 ? 3 : 4;
                utf16 = false;
            } else {
                continue;
            }
            if (rank < bestRank) {
                bestRank = rank;
                bestLength = data.getShort(record + 8) & 0xFFFF;
                bestOffset = strings + (data.getShort(record + 10) & 0xFFFF);
                bestUtf16 = utf16;
            }
        }
        if (bestOffset < 0 || bestLength == 0) return null;
        byte[] raw = new byte[bestLength];
        for (int i = 0; i < bestLength; i++) raw[i] = data.get(bestOffset + i);
        String value = new String(raw, bestUtf16 ? StandardCharsets.UTF_16BE : StandardCharsets.ISO_8859_1);
        return value.trim();
    }
}
