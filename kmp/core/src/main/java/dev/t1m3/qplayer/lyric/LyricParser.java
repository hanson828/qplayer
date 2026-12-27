package dev.t1m3.qplayer.lyric;

import dev.t1m3.qplayer.media.LyricsPayload;
import dev.t1m3.qplayer.store.StorageFiles;
import dev.t1m3.qplayer.util.Logger;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Dispatcher: pick the right backend by file extension, read the file with
 * UTF-8 first and fall back to GBK (common encoding for LRC files of Chinese
 * songs). Translation / romaji sidecars are merged into the main line list.
 */
public final class LyricParser {

    private LyricParser() {}

    public static List<LyricLine> parse(String mainPath,
                                        String translationPath,
                                        String romajiPath) {
        List<LyricLine> lines = parseFile(mainPath);
        if (lines.isEmpty()) return lines;
        if (translationPath != null) attachSidecar(lines, translationPath, true);
        if (romajiPath != null) attachSidecar(lines, romajiPath, false);
        return lines;
    }

    /**
     * Compose lyrics from Netease's {@code /song/lyric/v1} text payloads.
     * Picks YRC over LRC when available (YRC is syllable-level → enables
     * AMLL-style per-syllable rendering), then attaches translation +
     * romanisation as sidecars.
     */
    public static List<LyricLine> fromNeteaseStrings(String yrc, String lrc,
                                                       String tlyric, String romalrc) {
        List<LyricLine> base = Collections.emptyList();
        if (yrc != null && !yrc.isEmpty()) {
            base = YrcParser.parse(yrc);
        }
        if (base.isEmpty() && lrc != null && !lrc.isEmpty()) {
            base = LrcParser.parse(lrc);
        }
        if (base.isEmpty()) return Collections.emptyList();
        if (tlyric != null && !tlyric.isEmpty()) attachSidecarContent(base, tlyric, true);
        if (romalrc != null && !romalrc.isEmpty()) attachSidecarContent(base, romalrc, false);
        return base;
    }

    /** True when at least one line carries word/syllable-level timing (YRC/QRC/TTML/LYS/etc.). */
    public static boolean hasWordTiming(List<LyricLine> lines) {
        if (lines == null || lines.isEmpty()) return false;
        for (LyricLine line : lines) {
            if (line != null && line.syllables.size() > 1) return true;
        }
        return false;
    }

    /** Parse the source-neutral lyric assets returned by a plugin. The plugin only
     * supplies text and format metadata; parsing, timing objects and rendering stay
     * entirely host-owned. */
    public static List<LyricLine> fromPluginAssets(LyricsPayload payload) {
        return fromPluginAssets(payload, false);
    }

    /**
     * Variant that ranks multiple {@code original} assets so word-timed formats
     * (TTML/LYS/QRC/YRC/ESLRC/word-time-lrc) win over plain LRC when {@code preferWordTiming}
     * is enabled.
     */
    public static List<LyricLine> fromPluginAssets(LyricsPayload payload, boolean preferWordTiming) {
        if (payload == null || payload.assets == null || payload.assets.isEmpty()) {
            return Collections.emptyList();
        }
        List<LyricsPayload.Asset> originals = new java.util.ArrayList<>();
        LyricsPayload.Asset translation = null;
        LyricsPayload.Asset romanization = null;
        for (LyricsPayload.Asset asset : payload.assets) {
            if (asset == null || asset.text == null || asset.text.isEmpty()) continue;
            String role = asset.role != null ? asset.role.toLowerCase(Locale.ROOT) : "original";
            if ("translation".equals(role) || "translated".equals(role)) {
                if (translation == null) translation = asset;
            } else if ("romanization".equals(role) || "romaji".equals(role)) {
                if (romanization == null) romanization = asset;
            } else {
                originals.add(asset);
            }
        }
        if (originals.isEmpty()) return Collections.emptyList();
        List<LyricLine> lines = Collections.emptyList();
        if (!preferWordTiming || originals.size() == 1) {
            lines = parseContent(originals.get(0).format, originals.get(0).text);
        } else {
            originals.sort((a, b) -> Integer.compare(formatWordTimingRank(b.format), formatWordTimingRank(a.format)));
            List<LyricLine> fallback = Collections.emptyList();
            for (LyricsPayload.Asset candidate : originals) {
                List<LyricLine> parsed = parseContent(candidate.format, candidate.text);
                if (parsed.isEmpty()) continue;
                if (hasWordTiming(parsed)) {
                    lines = parsed;
                    break;
                }
                if (fallback.isEmpty()) fallback = parsed;
            }
            if (lines.isEmpty()) lines = fallback;
        }
        if (lines.isEmpty()) return lines;
        if (translation != null) attachParsedSidecar(lines,
                parseContent(translation.format, translation.text), true);
        if (romanization != null) attachParsedSidecar(lines,
                parseContent(romanization.format, romanization.text), false);
        return lines;
    }

    private static int formatWordTimingRank(String format) {
        if (format == null) return 0;
        switch (format.toLowerCase(Locale.ROOT)) {
            case "ttml": return 5;
            case "lys":
            case "qrc":
            case "yrc": return 4;
            case "eslrc":
            case "word-time-lrc":
            case "wordtimelrc": return 3;
            default: return 1;
        }
    }

    static List<LyricLine> parseContent(String format, String content) {
        String lower = format != null ? format.toLowerCase(Locale.ROOT) : "lrc";
        if ("ttml".equals(lower)) return TtmlParser.parse(content);
        if ("lys".equals(lower)) return LysParser.parse(content);
        if ("qrc".equals(lower)) return QrcParser.parse(content);
        if ("yrc".equals(lower)) return YrcParser.parse(content);
        if ("eslrc".equals(lower)) return EsLrcParser.parse(content);
        if ("word-time-lrc".equals(lower) || "wordtimelrc".equals(lower)) {
            return WordTimeLrcParser.parse(content);
        }
        if (WordTimeLrcParser.looksLikeWordTimeLrc(content)) {
            return WordTimeLrcParser.parse(content);
        }
        return LrcParser.parse(content);
    }

    private static final long CROSS_SOURCE_SIDECAR_TOLERANCE_MS = 2500L;

    static boolean isBlankSidecarText(String text) {
        if (text == null) return true;
        String trimmed = text.trim();
        return trimmed.isEmpty() || "//".equals(trimmed);
    }

    /**
     * Fill missing {@code translation} / {@code romaji} fields on {@code primary}
     * from {@code fallback} matched by nearest line timestamp within 2500 ms.
     * Returns {@code primary} directly when no missing sidecar can be filled.
     */
    public static List<LyricLine> mergeMissingSidecars(List<LyricLine> primary, List<LyricLine> fallback) {
        if (primary == null || primary.isEmpty() || fallback == null || fallback.isEmpty()) {
            return primary;
        }
        boolean needTranslation = !LyricTranslator.hasTranslations(primary) && hasUsableSidecar(fallback, true);
        boolean needRomaji = !hasUsableSidecar(primary, false) && hasUsableSidecar(fallback, false);
        if (!needTranslation && !needRomaji) return primary;

        List<LyricLine> copied = copyLines(primary);
        if (copied.isEmpty()) return primary;
        int n = copied.size();
        boolean monotonic = true;
        for (int i = 1; i < n; i++) {
            if (copied.get(i).startMs() < copied.get(i - 1).startMs()) {
                monotonic = false;
                break;
            }
        }
        Integer[] order = null;
        if (!monotonic) {
            order = new Integer[n];
            for (int i = 0; i < n; i++) order[i] = i;
            Arrays.sort(order, (a, b) -> {
                int cmp = Long.compare(copied.get(a).startMs(), copied.get(b).startMs());
                return cmp != 0 ? cmp : Integer.compare(a, b);
            });
        }
        boolean mergedAny = false;
        for (LyricLine src : fallback) {
            if (src == null) continue;
            boolean hasTrans = needTranslation && !isBlankSidecarText(src.translation);
            boolean hasRomaji = needRomaji && !isBlankSidecarText(src.romaji);
            if (!hasTrans && !hasRomaji) continue;
            int best = monotonic
                    ? nearestMonotonicIndex(copied, src.startMs())
                    : nearestIndexedOrder(copied, order, src.startMs());
            LyricLine dst = copied.get(best);
            if (Math.abs(dst.startMs() - src.startMs()) > CROSS_SOURCE_SIDECAR_TOLERANCE_MS) continue;
            if (hasTrans && isBlankSidecarText(dst.translation)) {
                dst.translation = src.translation.trim();
                mergedAny = true;
            }
            if (hasRomaji && isBlankSidecarText(dst.romaji)) {
                dst.romaji = src.romaji.trim();
                mergedAny = true;
            }
        }
        return mergedAny ? Collections.unmodifiableList(copied) : primary;
    }

    private static boolean hasUsableSidecar(List<LyricLine> lines, boolean isTranslation) {
        if (lines == null || lines.isEmpty()) return false;
        for (LyricLine line : lines) {
            if (line == null) continue;
            String value = isTranslation ? line.translation : line.romaji;
            if (!isBlankSidecarText(value)) return true;
        }
        return false;
    }

    private static List<LyricLine> copyLines(List<LyricLine> lines) {
        List<LyricLine> out = new ArrayList<>(lines.size());
        for (LyricLine src : lines) {
            if (src == null) continue;
            LyricLine dst = new LyricLine();
            dst.vocalChannel = src.vocalChannel;
            dst.translation = isBlankSidecarText(src.translation) ? null : src.translation;
            dst.romaji = isBlankSidecarText(src.romaji) ? null : src.romaji;
            for (Syllable s : src.syllables) {
                dst.syllables.add(new Syllable(s.text, s.startMs, s.durationMs));
            }
            out.add(dst);
        }
        return out;
    }

    private static void attachParsedSidecar(List<LyricLine> mainLines,
                                             List<LyricLine> sidecar,
                                             boolean isTranslation) {
        if (mainLines.isEmpty() || sidecar == null || sidecar.isEmpty()) return;
        int n = mainLines.size();
        boolean monotonic = true;
        for (int i = 1; i < n; i++) {
            if (mainLines.get(i).startMs() < mainLines.get(i - 1).startMs()) {
                monotonic = false;
                break;
            }
        }
        if (monotonic) {
            for (LyricLine line : sidecar) {
                String text = line.text();
                if (isBlankSidecarText(text)) continue;
                int best = nearestMonotonicIndex(mainLines, line.startMs());
                if (isTranslation) mainLines.get(best).translation = text;
                else mainLines.get(best).romaji = text;
            }
            return;
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> {
            int cmp = Long.compare(mainLines.get(a).startMs(), mainLines.get(b).startMs());
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });
        for (LyricLine line : sidecar) {
            String text = line.text();
            if (isBlankSidecarText(text)) continue;
            int best = nearestIndexedOrder(mainLines, order, line.startMs());
            if (isTranslation) mainLines.get(best).translation = text;
            else mainLines.get(best).romaji = text;
        }
    }

    private static int nearestMonotonicIndex(List<LyricLine> mainLines, long start) {
        int n = mainLines.size();
        int lo = 0;
        int hi = n;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (mainLines.get(mid).startMs() < start) lo = mid + 1;
            else hi = mid;
        }
        int best;
        if (lo == 0) {
            best = 0;
        } else if (lo >= n) {
            best = n - 1;
        } else {
            long distBefore = Math.abs(mainLines.get(lo - 1).startMs() - start);
            long distAfter = Math.abs(mainLines.get(lo).startMs() - start);
            best = distBefore <= distAfter ? lo - 1 : lo;
        }
        long targetStart = mainLines.get(best).startMs();
        while (best > 0 && mainLines.get(best - 1).startMs() == targetStart) {
            best--;
        }
        return best;
    }

    private static int nearestIndexedOrder(List<LyricLine> mainLines, Integer[] order, long start) {
        int n = order.length;
        int lo = 0;
        int hi = n;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (mainLines.get(order[mid]).startMs() < start) lo = mid + 1;
            else hi = mid;
        }
        int bestPos;
        if (lo == 0) {
            bestPos = 0;
        } else if (lo >= n) {
            bestPos = n - 1;
        } else {
            long distBefore = Math.abs(mainLines.get(order[lo - 1]).startMs() - start);
            long distAfter = Math.abs(mainLines.get(order[lo]).startMs() - start);
            bestPos = distBefore <= distAfter ? lo - 1 : lo;
        }
        long targetStart = mainLines.get(order[bestPos]).startMs();
        while (bestPos > 0 && mainLines.get(order[bestPos - 1]).startMs() == targetStart) {
            bestPos--;
        }
        return order[bestPos];
    }

    /** Same logic as {@link #attachSidecar} but from a raw content string. */
    private static void attachSidecarContent(List<LyricLine> mainLines, String content, boolean isTranslation) {
        attachParsedSidecar(mainLines, LrcParser.parse(content), isTranslation);
    }

    public static List<LyricLine> parseFile(String path) {
        if (path == null) return Collections.emptyList();
        String content = readWithEncodingFallback(path);
        if (content == null) return Collections.emptyList();
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ttml")) return TtmlParser.parse(content);
        if (lower.endsWith(".lys")) return LysParser.parse(content);
        if (lower.endsWith(".qrc")) return QrcParser.parse(content);
        if (lower.endsWith(".yrc")) return YrcParser.parse(content);
        if (lower.endsWith(".eslrc")) return EsLrcParser.parse(content);
        if (lower.endsWith(".wordtime.lrc")) return WordTimeLrcParser.parse(content);
        return LrcParser.parse(content);
    }

    /**
     * Parse by sidecar extension, then match each entry to the nearest main line
     * by start time. Raw provider strings retain their LRC-only parsing boundary.
     */
    private static void attachSidecar(List<LyricLine> mainLines, String path, boolean isTranslation) {
        attachParsedSidecar(mainLines, parseFile(path), isTranslation);
    }

    private static String readWithEncodingFallback(String path) {
        try {
            byte[] bytes = StorageFiles.readBytes(Paths.get(path));
            // UTF-8 first; fall back to GBK if it produces replacement chars in
            // the result (a quick heuristic that catches mis-decoded CJK).
            String utf8 = new String(bytes, StandardCharsets.UTF_8);
            if (utf8.indexOf('�') < 0) return utf8;
            try {
                return new String(bytes, Charset.forName("GBK"));
            } catch (Exception e) {
                return utf8;
            }
        } catch (IOException e) {
            Logger.warn("LyricParser: failed to read {}: {}", path, e.getMessage());
            return null;
        }
    }
}
