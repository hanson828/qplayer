package dev.t1m3.qplayer.lyric;

import java.util.Arrays;

/** Builds a soft white halo from glyph coverage, using three separable box passes. */
public final class LyricHaloBlur {
    private static final int MAX_CACHED_SCRATCH = 262_144;
    private static final int MAX_CACHED_COLS = 4_096;
    private static final ThreadLocal<Buffers> BUFFERS = ThreadLocal.withInitial(Buffers::new);

    private static final class Buffers {
        int[] scratch = new int[0];
        int[] colSums = new int[0];

        int[] scratch(int length) {
            if (length <= scratch.length) return scratch;
            int[] buf = new int[length];
            if (length <= MAX_CACHED_SCRATCH) scratch = buf;
            return buf;
        }

        int[] colSums(int width) {
            if (width <= colSums.length) return colSums;
            int[] buf = new int[width];
            if (width <= MAX_CACHED_COLS) colSums = buf;
            return buf;
        }
    }

    private LyricHaloBlur() {}

    /** Replaces ARGB pixels with white pixels whose alpha approximates Gaussian blur. */
    public static void blur(int[] pixels, int width, int height, float sigma) {
        if (pixels == null || width <= 0 || height <= 0 || pixels.length < width * height) return;
        double variance = (double) sigma * sigma;
        int narrow = (int) Math.sqrt(4.0 * variance + 1.0);
        if ((narrow & 1) == 0) narrow--;
        int narrowPasses = (int) Math.round((12.0 * variance - 3.0 * narrow * narrow
                - 12.0 * narrow - 9.0) / (-4.0 * narrow - 4.0));

        // Carry fractional coverage between passes to avoid quantizing soft tails early.
        for (int i = 0; i < pixels.length; i++) pixels[i] = (pixels[i] >>> 24) << 8;
        Buffers buffers = BUFFERS.get();
        int[] scratch = buffers.scratch(pixels.length);
        int[] colSums = buffers.colSums(width);
        for (int pass = 0; pass < 3; pass++) {
            int radius = (narrow >> 1) + (pass < narrowPasses ? 0 : 1);
            if (radius <= 0) continue;
            boxHorizontal(pixels, scratch, width, height, radius);
            boxVertical(scratch, pixels, width, height, radius, colSums);
        }
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = (((pixels[i] + 128) >> 8) << 24) | 0x00ffffff;
        }
    }

    private static void boxHorizontal(int[] src, int[] dst, int width, int height, int radius) {
        int diameter = radius * 2 + 1;
        int half = diameter >> 1;
        boolean fastDiv = diameter <= 255;
        long inv = fastDiv ? ((1L << 32) + diameter - 1) / diameter : 0L;
        int initEnd = Math.min(radius, width - 1);
        for (int y = 0, row = 0; y < height; y++, row += width) {
            int sum = 0;
            for (int x = 0; x <= initEnd; x++) sum += src[row + x];
            for (int x = 0; x < width; x++) {
                dst[row + x] = fastDiv
                        ? (int) ((((long) (sum + half)) * inv) >>> 32)
                        : (sum + half) / diameter;
                if (x >= radius) sum -= src[row + x - radius];
                if (x + radius + 1 < width) sum += src[row + x + radius + 1];
            }
        }
    }

    private static void boxVertical(int[] src, int[] dst, int width, int height, int radius, int[] colSums) {
        int diameter = radius * 2 + 1;
        int half = diameter >> 1;
        boolean fastDiv = diameter <= 255;
        long inv = fastDiv ? ((1L << 32) + diameter - 1) / diameter : 0L;
        Arrays.fill(colSums, 0, width, 0);
        int initEnd = Math.min(radius, height - 1);
        for (int y = 0, row = 0; y <= initEnd; y++, row += width) {
            for (int x = 0; x < width; x++) colSums[x] += src[row + x];
        }
        for (int y = 0, row = 0; y < height; y++, row += width) {
            if (fastDiv) {
                for (int x = 0; x < width; x++) {
                    dst[row + x] = (int) ((((long) (colSums[x] + half)) * inv) >>> 32);
                }
            } else {
                for (int x = 0; x < width; x++) {
                    dst[row + x] = (colSums[x] + half) / diameter;
                }
            }
            if (y >= radius) {
                int removeRow = (y - radius) * width;
                for (int x = 0; x < width; x++) colSums[x] -= src[removeRow + x];
            }
            int addY = y + radius + 1;
            if (addY < height) {
                int addRow = addY * width;
                for (int x = 0; x < width; x++) colSums[x] += src[addRow + x];
            }
        }
    }
}
