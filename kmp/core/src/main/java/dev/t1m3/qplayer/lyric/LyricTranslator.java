package dev.t1m3.qplayer.lyric;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.t1m3.qplayer.i18n.I18n;
import dev.t1m3.qplayer.util.Logger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;

import java.io.IOException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * High-speed lyrics translator supporting parallel free online translation (Youdao
 * Mobile / Bing Web / Google GTX smart routing with binary-split mismatch recovery)
 * and custom OpenAI-compatible AI endpoints.
 */
public final class LyricTranslator {

    public static final int ENGINE_ONLINE = 0;
    public static final int ENGINE_AI = 1;

    private static final String BING_TRANSLATOR_URL = "https://www.bing.com/translator";
    private static final String YOUDAO_MOBILE_URL = "https://m.youdao.com/translate";
    private static final String GOOGLE_GTX_URL =
            "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&dt=t&tl=";
    private static final String DEFAULT_AI_BASE_URL = "https://api.openai.com/v1";
    private static final String DEFAULT_AI_MODEL = "gpt-4o-mini";
    private static final String BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36";
    private static final String MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Xiaomi Pad) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36";
    private static final String CONTENT_TYPE_JSON = "application/json; charset=utf-8";
    private static final String CONTENT_TYPE_FORM = "application/x-www-form-urlencoded; charset=UTF-8";
    private static final long BING_SESSION_TTL_MS = 8 * 60_000L;
    private static final Gson GSON = new Gson();
    private static final ThreadPoolExecutor CHUNK_POOL = createChunkPool();

    private static final Pattern BING_IG_PATTERN = Pattern.compile("IG:\"([^\"]+)\"");
    private static final Pattern BING_IID_PATTERN = Pattern.compile("data-iid=\"([^\"]+)\"");
    private static final Pattern BING_ABUSE_PATTERN =
            Pattern.compile("params_AbusePreventionHelper\\s*=\\s*\\[(\\d+),\\s*\"([^\"]+)\"");
    private static final Pattern YOUDAO_RESULT_UL =
            Pattern.compile("<ul[^>]*id=\"translateResult\"[^>]*>(.*?)</ul>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_LI_PATTERN =
            Pattern.compile("<li[^>]*>(.*?)</li>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_BR_PATTERN =
            Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");
    private static final Pattern NUMERIC_ENTITY_PATTERN = Pattern.compile("&#(x?[0-9A-Fa-f]+);");
    private static final Pattern THINK_BLOCK_PATTERN =
            Pattern.compile("(?is)<think>.*?</think>");
    private static final Pattern FENCED_BLOCK_PATTERN =
            Pattern.compile("(?s)```(?:json)?\\s*\\n?(.*?)```");

    private static ThreadPoolExecutor createChunkPool() {
        final AtomicInteger id = new AtomicInteger(1);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                4, 4, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(),
                r -> {
                    Thread t = new Thread(r, "qplayer-translate-" + id.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    public static final class Config {
        public final int engine;
        public final String targetLang;
        public final String aiBaseUrl;
        public final String aiApiKey;
        public final String aiModel;

        public Config(int engine, String targetLang, String aiBaseUrl, String aiApiKey, String aiModel) {
            this.engine = engine == ENGINE_AI ? ENGINE_AI : ENGINE_ONLINE;
            this.targetLang = targetLang != null && !targetLang.trim().isEmpty() ? targetLang.trim() : "zh-CN";
            this.aiBaseUrl = aiBaseUrl != null ? aiBaseUrl.trim() : "";
            this.aiApiKey = aiApiKey != null ? aiApiKey.trim() : "";
            this.aiModel = aiModel != null ? aiModel.trim() : "";
        }
    }

    public static final class TranslationException extends Exception {
        public enum Code {
            MISSING_API_KEY,
            INVALID_BASE_URL,
            NETWORK,
            CANCELLED
        }

        public final Code code;

        public TranslationException(Code code, String message) {
            super(message);
            this.code = code;
        }

        public TranslationException(Code code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
    }

    public static final class RequestSpec {
        public final String method;
        public final String url;
        public final Map<String, String> headers;
        public final String jsonBody;
        public final String contentType;
        public final boolean extendedTimeout;

        public RequestSpec(String method, String url, Map<String, String> headers, String jsonBody) {
            this(method, url, headers, jsonBody, CONTENT_TYPE_JSON, false);
        }

        public RequestSpec(String method, String url, Map<String, String> headers,
                           String body, String contentType) {
            this(method, url, headers, body, contentType, false);
        }

        public RequestSpec(String method, String url, Map<String, String> headers,
                           String body, String contentType, boolean extendedTimeout) {
            this.method = method;
            this.url = url;
            this.headers = headers != null ? Collections.unmodifiableMap(new LinkedHashMap<>(headers)) : Collections.emptyMap();
            this.jsonBody = body;
            this.contentType = contentType != null && !contentType.isEmpty() ? contentType : CONTENT_TYPE_JSON;
            this.extendedTimeout = extendedTimeout;
        }
    }

    public static final class HttpResponse {
        public final int code;
        public final String body;
        public final String finalUrl;
        public final List<String> setCookies;

        public HttpResponse(int code, String body) {
            this(code, body, null, Collections.emptyList());
        }

        public HttpResponse(int code, String body, String finalUrl, List<String> setCookies) {
            this.code = code;
            this.body = body != null ? body : "";
            this.finalUrl = finalUrl != null ? finalUrl : "";
            this.setCookies = setCookies != null
                    ? Collections.unmodifiableList(new ArrayList<>(setCookies))
                    : Collections.emptyList();
        }
    }

    public interface HttpTransport {
        HttpResponse execute(RequestSpec request) throws IOException;
    }

    private interface ChunkTranslator {
        Map<String, String> translateChunk(List<String> chunk) throws TranslationException;
    }

    private interface OnlineTier {
        String name();
        Map<String, String> run(
                List<String> lines,
                String targetLang,
                Supplier<Boolean> isCancelled,
                Consumer<Map<String, String>> onBatchReady) throws TranslationException;
    }

    private static final class BingSession {
        final String origin;
        final String referer;
        final String ig;
        final String iid;
        final String key;
        final String token;
        final String cookieHeader;
        final long fetchedAtMs;
        final AtomicInteger counter = new AtomicInteger(1);

        BingSession(String origin, String referer, String ig, String iid,
                    String key, String token, String cookieHeader, long fetchedAtMs) {
            this.origin = origin;
            this.referer = referer;
            this.ig = ig;
            this.iid = iid;
            this.key = key;
            this.token = token;
            this.cookieHeader = cookieHeader;
            this.fetchedAtMs = fetchedAtMs;
        }
    }

    private final HttpTransport transport;
    private final Object tokenLock = new Object();
    private BingSession cachedBingSession;

    public LyricTranslator() {
        this(defaultTransport());
    }

    public LyricTranslator(HttpTransport transport) {
        this.transport = transport != null ? transport : defaultTransport();
    }

    private static HttpTransport defaultTransport() {
        final OkHttpClient onlineClient = new OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .build();
        final OkHttpClient extendedClient = onlineClient.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build();
        return spec -> {
            Request.Builder builder = new Request.Builder().url(spec.url);
            for (Map.Entry<String, String> entry : spec.headers.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    builder.header(entry.getKey(), entry.getValue());
                }
            }
            if ("POST".equalsIgnoreCase(spec.method)) {
                String payload = spec.jsonBody != null ? spec.jsonBody : "";
                MediaType mediaType = MediaType.parse(spec.contentType);
                builder.post(RequestBody.create(payload, mediaType));
            } else {
                builder.get();
            }
            OkHttpClient client = spec.extendedTimeout ? extendedClient : onlineClient;
            try (okhttp3.Response res = client.newCall(builder.build()).execute()) {
                ResponseBody body = res.body();
                String finalUrl = res.request() != null && res.request().url() != null
                        ? res.request().url().toString()
                        : spec.url;
                return new HttpResponse(
                        res.code(),
                        body != null ? body.string() : "",
                        finalUrl,
                        res.headers("Set-Cookie"));
            }
        };
    }

    /**
     * Format a translation line with a leading badge prefix (e.g. {@code "译："})
     * while avoiding duplicate prefixes if the translation already starts with one.
     */
    public static String formatTranslationLine(String raw, String prefix) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "//".equals(trimmed)) return "";
        String p = prefix != null ? prefix : "";
        if (p.trim().isEmpty()) return trimmed;
        if (trimmed.startsWith(p) || trimmed.startsWith(p.trim())
                || trimmed.startsWith("译：") || trimmed.startsWith("译:")
                || trimmed.startsWith("譯：") || trimmed.startsWith("譯:")
                || trimmed.startsWith("訳：") || trimmed.startsWith("訳:")
                || trimmed.startsWith("Tr:")) {
            return trimmed;
        }
        return p + trimmed;
    }

    /** Map SettingsCatalog target index (0 = auto with UI language) to a BCP-47 language code. */
    public static String resolveTargetLanguage(int option) {
        switch (option) {
            case 1:
                return "zh-CN";
            case 2:
                return "zh-TW";
            case 3:
                return "en";
            case 4:
                return "ja";
            case 5:
                return "ko";
            case 6:
                return "es";
            case 0:
            default:
                String uiLang = I18n.instance().language();
                if ("zh_TW".equals(uiLang)) return "zh-TW";
                if ("en_US".equals(uiLang)) return "en";
                if ("ja_JP".equals(uiLang)) return "ja";
                if ("es_ES".equals(uiLang)) return "es";
                return "zh-CN";
        }
    }

    public static String targetLanguageName(String code) {
        if ("zh-TW".equalsIgnoreCase(code)) return "Traditional Chinese";
        if ("en".equalsIgnoreCase(code)) return "English";
        if ("ja".equalsIgnoreCase(code)) return "Japanese";
        if ("ko".equalsIgnoreCase(code)) return "Korean";
        if ("es".equalsIgnoreCase(code)) return "Spanish";
        return "Simplified Chinese";
    }

    /**
     * True when the lyric payload already carries usable sidecar translations
     * (covering at least 30% of non-blank lines or at least 2 lines on short songs).
     */
    public static boolean hasTranslations(List<LyricLine> lines) {
        if (lines == null || lines.isEmpty()) return false;
        int nonBlank = 0;
        int translated = 0;
        for (LyricLine line : lines) {
            if (line == null) continue;
            String text = line.text().trim();
            if (text.isEmpty()) continue;
            nonBlank++;
            if (line.translation != null) {
                String transTrimmed = line.translation.trim();
                if (!transTrimmed.isEmpty() && !"//".equals(transTrimmed)) {
                    translated++;
                }
            }
        }
        if (nonBlank == 0) return false;
        return translated >= Math.min(2, nonBlank) || (double) translated / nonBlank >= 0.30;
    }

    /**
     * Heuristic check for auto-translate: false when lyrics already have translations,
     * are empty/instrumental, or appear predominantly written in {@code targetLang}.
     */
    public static boolean needsAutoTranslation(List<LyricLine> lines, String targetLang) {
        if (lines == null || lines.isEmpty() || hasTranslations(lines)) return false;
        List<String> unique = extractUniqueLines(lines);
        if (unique.isEmpty()) return false;

        int cjkHan = 0;
        int kana = 0;
        int hangul = 0;
        int asciiLatin = 0;
        int nonAsciiLatin = 0;
        int otherLetters = 0;

        for (String line : unique) {
            int i = 0;
            while (i < line.length()) {
                int cp = line.codePointAt(i);
                i += Character.charCount(cp);
                if (!Character.isLetter(cp)) continue;
                if (isHanCodePoint(cp)) {
                    cjkHan++;
                } else if (isKanaCodePoint(cp)) {
                    kana++;
                } else if (isHangulCodePoint(cp)) {
                    hangul++;
                } else if ((cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z')) {
                    asciiLatin++;
                } else if (cp >= 0x00C0 && cp <= 0x024F) {
                    nonAsciiLatin++;
                } else {
                    otherLetters++;
                }
            }
        }

        int totalLetters = cjkHan + kana + hangul + asciiLatin + nonAsciiLatin + otherLetters;
        if (totalLetters == 0) return false;

        String norm = targetLang != null ? targetLang.trim().toLowerCase(Locale.ROOT) : "zh-cn";
        if ("zh-cn".equals(norm) || "zh-tw".equals(norm)) {
            if (kana > 0 || hangul > 0) return true;
            return ((double) cjkHan / totalLetters) < 0.45;
        }
        if ("ja".equals(norm)) {
            return !(kana >= 3 && ((double) (kana + cjkHan) / totalLetters) >= 0.50);
        }
        if ("ko".equals(norm)) {
            return ((double) hangul / totalLetters) < 0.40;
        }
        if ("en".equals(norm)) {
            return (cjkHan + kana + hangul + otherLetters) > 0 || nonAsciiLatin > 0;
        }
        if ("es".equals(norm)) {
            return (cjkHan + kana + hangul + otherLetters) > 0;
        }
        return (cjkHan + kana + hangul + otherLetters) > 0;
    }

    static boolean isLineAlreadyChinese(String line) {
        if (line == null || line.isEmpty()) return false;
        int han = 0;
        int kana = 0;
        int hangul = 0;
        int totalLetters = 0;
        int i = 0;
        while (i < line.length()) {
            int cp = line.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) continue;
            totalLetters++;
            if (isHanCodePoint(cp)) han++;
            else if (isKanaCodePoint(cp)) kana++;
            else if (isHangulCodePoint(cp)) hangul++;
        }
        return totalLetters > 0 && kana == 0 && hangul == 0 && ((double) han / totalLetters) >= 0.60;
    }

    private static boolean hasAnyKana(List<String> lines) {
        if (lines == null || lines.isEmpty()) return false;
        for (String line : lines) {
            if (line == null) continue;
            int i = 0;
            while (i < line.length()) {
                int cp = line.codePointAt(i);
                i += Character.charCount(cp);
                if (isKanaCodePoint(cp)) return true;
            }
        }
        return false;
    }

    public static int countTranslatableLines(List<LyricLine> lines, String targetLang) {
        List<String> unique = extractUniqueLines(lines);
        if (unique.isEmpty()) return 0;
        if (!"zh-CN".equalsIgnoreCase(targetLang) || hasAnyKana(unique)) return unique.size();
        int count = 0;
        for (String line : unique) {
            if (!isLineAlreadyChinese(line)) count++;
        }
        return count;
    }

    static boolean isPredominantlyChinese(List<String> lines) {
        if (lines == null || lines.isEmpty()) return false;
        int cjkHan = 0;
        int kana = 0;
        int hangul = 0;
        int totalLetters = 0;
        for (String line : lines) {
            if (line == null) continue;
            int i = 0;
            while (i < line.length()) {
                int cp = line.codePointAt(i);
                i += Character.charCount(cp);
                if (!Character.isLetter(cp)) continue;
                totalLetters++;
                if (isHanCodePoint(cp)) cjkHan++;
                else if (isKanaCodePoint(cp)) kana++;
                else if (isHangulCodePoint(cp)) hangul++;
            }
        }
        return totalLetters > 0 && kana == 0 && hangul == 0 && ((double) cjkHan / totalLetters) >= 0.45;
    }

    /** Collect unique trimmed lyric lines eligible for translation in display order. */
    public static List<String> extractUniqueLines(List<LyricLine> lines) {
        return extractUniqueLinesPrioritized(lines, 0);
    }

    /**
     * Collect unique trimmed lyric lines ordered so the active window starting at
     * {@code priorityLineIndex} is translated first, followed by earlier lines.
     */
    public static List<String> extractUniqueLinesPrioritized(List<LyricLine> lines, int priorityLineIndex) {
        if (lines == null || lines.isEmpty()) return Collections.emptyList();
        int size = lines.size();
        int start = priorityLineIndex > 0 && priorityLineIndex < size ? priorityLineIndex : 0;
        Set<String> unique = new LinkedHashSet<>();
        for (int i = start; i < size; i++) addEligibleLine(lines.get(i), unique);
        for (int i = 0; i < start; i++) addEligibleLine(lines.get(i), unique);
        return new ArrayList<>(unique);
    }

    private static void addEligibleLine(LyricLine line, Set<String> out) {
        if (line == null) return;
        String trimmed = line.text().trim();
        if (trimmed.isEmpty() || trimmed.contains("纯音乐")) return;
        if (!hasLetterOrDigit(trimmed)) return;
        out.add(trimmed);
    }

    /** Deterministic SHA-256 signature of normalized lyric lines for disk cache keys. */
    public static String lyricsSignature(List<LyricLine> lines) {
        List<String> unique = extractUniqueLines(lines);
        if (unique.isEmpty()) return "";
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < unique.size(); i++) {
            if (i > 0) joined.append('\n');
            joined.append(unique.get(i));
        }
        return sha256Hex(joined.toString());
    }

    /** Deep-copy lyric lines and apply translations without filling lines that already have one. */
    public static List<LyricLine> copyLinesWithTranslations(
            List<LyricLine> source, Map<String, String> translations) {
        return copyLinesWithTranslations(source, translations, false);
    }

    /**
     * Deep-copy lyric lines and populate {@link LyricLine#translation} from {@code translations}.
     * Never mutates the source list or its {@link LyricLine} instances.
     */
    public static List<LyricLine> copyLinesWithTranslations(
            List<LyricLine> source, Map<String, String> translations, boolean overwriteExisting) {
        if (source == null || source.isEmpty()) return Collections.emptyList();
        Map<String, String> map = translations != null ? translations : Collections.emptyMap();
        List<LyricLine> copied = new ArrayList<>(source.size());
        for (LyricLine src : source) {
            if (src == null) continue;
            LyricLine dst = new LyricLine();
            dst.vocalChannel = src.vocalChannel;
            dst.romaji = src.romaji;
            dst.translation = LyricParser.isBlankSidecarText(src.translation) ? null : src.translation;
            for (Syllable s : src.syllables) {
                dst.syllables.add(new Syllable(s.text, s.startMs, s.durationMs));
            }
            String key = dst.text().trim();
            boolean hasExisting = !LyricParser.isBlankSidecarText(dst.translation);
            if ((overwriteExisting || !hasExisting) && !key.isEmpty()) {
                String translated = map.get(key);
                if (translated != null) {
                    String trimmedTrans = translated.trim();
                    if (!trimmedTrans.isEmpty() && (overwriteExisting || !sameNormalizedText(key, trimmedTrans))) {
                        dst.translation = trimmedTrans;
                    }
                }
            }
            copied.add(dst);
        }
        return Collections.unmodifiableList(copied);
    }

    public Map<String, String> translate(
            List<LyricLine> lines,
            String trackTitle,
            String trackArtist,
            Config config,
            Supplier<Boolean> isCancelled) throws TranslationException {
        return translate(lines, trackTitle, trackArtist, config, isCancelled, 0, null);
    }

    /**
     * Translate all unique lines of {@code lines} according to {@code config}.
     * Lines starting at {@code priorityLineIndex} are processed first and streamed
     * incrementally through {@code onPartialReady} as each chunk finishes.
     */
    public Map<String, String> translate(
            List<LyricLine> lines,
            String trackTitle,
            String trackArtist,
            Config config,
            Supplier<Boolean> isCancelled,
            int priorityLineIndex,
            Consumer<Map<String, String>> onPartialReady) throws TranslationException {
        checkCancelled(isCancelled);
        Config effective = config != null
                ? config
                : new Config(ENGINE_ONLINE, "zh-CN", "", "", "");
        List<String> uniqueLines = extractUniqueLinesPrioritized(lines, priorityLineIndex);
        if (uniqueLines.isEmpty()) return Collections.emptyMap();

        if (effective.engine == ENGINE_AI) {
            return translateWithAi(uniqueLines, trackTitle, trackArtist, effective, isCancelled, onPartialReady);
        }
        return translateOnline(uniqueLines, effective.targetLang, isCancelled, onPartialReady);
    }

    private Map<String, String> translateOnline(
            List<String> lines,
            String targetLang,
            Supplier<Boolean> isCancelled,
            Consumer<Map<String, String>> onPartialReady) throws TranslationException {
        final boolean isZhCn = "zh-CN".equalsIgnoreCase(targetLang);
        final boolean skipChineseLines = isZhCn && !hasAnyKana(lines);
        boolean youdaoZhSource = ("en".equalsIgnoreCase(targetLang)
                || "ja".equalsIgnoreCase(targetLang)
                || "ko".equalsIgnoreCase(targetLang)
                || "es".equalsIgnoreCase(targetLang)) && isPredominantlyChinese(lines);

        List<OnlineTier> tiers = new ArrayList<>(3);
        if (isZhCn || youdaoZhSource) {
            tiers.add(youdaoTier());
            tiers.add(bingTier());
            tiers.add(googleTier());
        } else {
            tiers.add(bingTier());
            tiers.add(googleTier());
        }

        final Map<String, String> collected = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>(3);
        TranslationException lastException = null;

        for (OnlineTier tier : tiers) {
            checkCancelled(isCancelled);
            List<String> remaining = filterMissing(lines, collected);
            if (skipChineseLines) {
                remaining = filterOutChineseLines(remaining);
            }
            if (remaining.isEmpty()) break;
            try {
                Map<String, String> part = tier.run(remaining, targetLang, isCancelled, chunkMap -> {
                    synchronized (collected) {
                        collected.putAll(chunkMap);
                        if (onPartialReady != null && !collected.isEmpty()) {
                            onPartialReady.accept(Collections.unmodifiableMap(new LinkedHashMap<>(collected)));
                        }
                    }
                });
                synchronized (collected) {
                    collected.putAll(part);
                }
                List<String> postMissing = filterMissing(lines, collected);
                if (skipChineseLines) postMissing = filterOutChineseLines(postMissing);
                if (postMissing.isEmpty()) {
                    return collected;
                }
            } catch (TranslationException e) {
                if (e.code == TranslationException.Code.CANCELLED) throw e;
                lastException = e;
                errors.add(tier.name() + ": " + safeErrMsg(e));
                Logger.warn("{} lyric translation incomplete/unavailable, falling back: {}", tier.name(), safeErrMsg(e));
            }
        }

        if (!collected.isEmpty()) {
            return collected;
        }
        if (errors.isEmpty()) {
            return Collections.emptyMap();
        }
        throw new TranslationException(
                TranslationException.Code.NETWORK,
                joinErrors(errors),
                lastException);
    }

    private static List<String> filterOutChineseLines(List<String> lines) {
        if (lines.isEmpty()) return lines;
        List<String> filtered = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (!isLineAlreadyChinese(line)) filtered.add(line);
        }
        return filtered;
    }

    private OnlineTier bingTier() {
        return new OnlineTier() {
            @Override public String name() { return "Bing"; }
            @Override
            public Map<String, String> run(List<String> lines, String targetLang,
                                           Supplier<Boolean> isCancelled, Consumer<Map<String, String>> onBatchReady)
                    throws TranslationException {
                return translateWithBing(lines, targetLang, isCancelled, onBatchReady);
            }
        };
    }

    private OnlineTier youdaoTier() {
        return new OnlineTier() {
            @Override public String name() { return "Youdao"; }
            @Override
            public Map<String, String> run(List<String> lines, String targetLang,
                                           Supplier<Boolean> isCancelled, Consumer<Map<String, String>> onBatchReady)
                    throws TranslationException {
                return translateWithYoudao(lines, targetLang, isCancelled, onBatchReady);
            }
        };
    }

    private OnlineTier googleTier() {
        return new OnlineTier() {
            @Override public String name() { return "Google"; }
            @Override
            public Map<String, String> run(List<String> lines, String targetLang,
                                           Supplier<Boolean> isCancelled, Consumer<Map<String, String>> onBatchReady)
                    throws TranslationException {
                return translateWithGoogleGtx(lines, targetLang, isCancelled, onBatchReady);
            }
        };
    }

    private Map<String, String> translateWithBing(
            List<String> lines,
            String targetLang,
            Supplier<Boolean> isCancelled,
            Consumer<Map<String, String>> onBatchReady) throws TranslationException {
        final String bingLang = toBingLang(targetLang);
        getBingSession(false); // Warm session once so parallel workers share the token & cookies.
        List<List<String>> chunks = partitionChunks(lines, 18, 900);
        return runParallelChunks(chunks, isCancelled,
                chunk -> translateBlockWithBinarySplit(chunk, block -> callBingText(block, bingLang, false), isCancelled),
                onBatchReady);
    }

    private Map<String, String> translateWithYoudao(
            List<String> lines,
            String targetLang,
            Supplier<Boolean> isCancelled,
            Consumer<Map<String, String>> onBatchReady) throws TranslationException {
        final String youdaoType = toYoudaoType(targetLang);
        List<List<String>> chunks = partitionChunks(lines, 10, 450);
        return runParallelChunks(chunks, isCancelled,
                chunk -> translateBlockWithBinarySplit(chunk, block -> callYoudaoText(block, youdaoType), isCancelled),
                onBatchReady);
    }

    private Map<String, String> translateWithGoogleGtx(
            List<String> lines,
            String targetLang,
            Supplier<Boolean> isCancelled,
            Consumer<Map<String, String>> onBatchReady) throws TranslationException {
        final String googleLang = toGoogleLang(targetLang);
        List<List<String>> chunks = partitionChunks(lines, 18, 1200);
        return runParallelChunks(chunks, isCancelled,
                chunk -> translateBlockWithBinarySplit(chunk, block -> callGoogleGtxText(block, googleLang), isCancelled),
                onBatchReady);
    }

    private Map<String, String> translateWithAi(
            List<String> lines,
            String trackTitle,
            String trackArtist,
            Config config,
            Supplier<Boolean> isCancelled,
            Consumer<Map<String, String>> onPartialReady) throws TranslationException {
        final String apiKey = config.aiApiKey;
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new TranslationException(TranslationException.Code.MISSING_API_KEY, "AI API key is missing");
        }
        final String endpoint = normalizeAiEndpoint(config.aiBaseUrl);
        final String model = config.aiModel != null && !config.aiModel.trim().isEmpty()
                ? config.aiModel.trim()
                : DEFAULT_AI_MODEL;
        final String targetName = targetLanguageName(config.targetLang);

        List<List<String>> chunks = partitionChunks(lines, 36, 3200);
        final Map<String, String> accumulated = new LinkedHashMap<>();
        return runParallelChunks(chunks, isCancelled,
                chunk -> callAiChunk(endpoint, apiKey, model, targetName, trackTitle, trackArtist, chunk),
                chunkMap -> {
                    synchronized (accumulated) {
                        accumulated.putAll(chunkMap);
                        if (onPartialReady != null && !accumulated.isEmpty()) {
                            onPartialReady.accept(Collections.unmodifiableMap(new LinkedHashMap<>(accumulated)));
                        }
                    }
                });
    }

    private interface BlockCaller {
        String translateBlock(String block) throws TranslationException;
    }

    private Map<String, String> translateBlockWithBinarySplit(
            List<String> chunk,
            BlockCaller caller,
            Supplier<Boolean> isCancelled) throws TranslationException {
        checkCancelled(isCancelled);
        if (chunk.isEmpty()) return Collections.emptyMap();
        String blockResult = caller.translateBlock(joinLines(chunk));
        if (chunk.size() == 1) {
            Map<String, String> single = new LinkedHashMap<>();
            String t = blockResult.trim();
            if (!t.isEmpty()) single.put(chunk.get(0), t);
            return single;
        }
        String[] rawSplit = blockResult.split("\\r?\\n", -1);
        if (rawSplit.length == chunk.size()) {
            return mapAligned(chunk, rawSplit);
        }
        List<String> nonEmpty = new ArrayList<>(rawSplit.length);
        for (String line : rawSplit) {
            String t = line.trim();
            if (!t.isEmpty()) nonEmpty.add(t);
        }
        if (nonEmpty.size() == chunk.size()) {
            return mapAlignedList(chunk, nonEmpty);
        }
        int mid = chunk.size() / 2;
        Map<String, String> merged = new LinkedHashMap<>();
        merged.putAll(translateBlockWithBinarySplit(chunk.subList(0, mid), caller, isCancelled));
        merged.putAll(translateBlockWithBinarySplit(chunk.subList(mid, chunk.size()), caller, isCancelled));
        return merged;
    }

    private static Map<String, String> mapAligned(List<String> chunk, String[] lines) {
        Map<String, String> out = new LinkedHashMap<>(chunk.size());
        for (int i = 0; i < chunk.size(); i++) {
            String t = lines[i].trim();
            if (!t.isEmpty()) out.put(chunk.get(i), t);
        }
        return out;
    }

    private static Map<String, String> mapAlignedList(List<String> chunk, List<String> lines) {
        Map<String, String> out = new LinkedHashMap<>(chunk.size());
        for (int i = 0; i < chunk.size(); i++) {
            String t = lines.get(i).trim();
            if (!t.isEmpty()) out.put(chunk.get(i), t);
        }
        return out;
    }

    private Map<String, String> runParallelChunks(
            List<List<String>> chunks,
            Supplier<Boolean> isCancelled,
            ChunkTranslator translator,
            Consumer<Map<String, String>> onBatchReady) throws TranslationException {
        if (chunks.isEmpty()) return Collections.emptyMap();
        if (chunks.size() == 1) {
            checkCancelled(isCancelled);
            Map<String, String> only = translator.translateChunk(chunks.get(0));
            if (onBatchReady != null && !only.isEmpty()) onBatchReady.accept(only);
            return only;
        }

        CompletionService<Map<String, String>> service = new ExecutorCompletionService<>(CHUNK_POOL);
        List<Future<Map<String, String>>> futures = new ArrayList<>(chunks.size());
        for (final List<String> chunk : chunks) {
            futures.add(service.submit(() -> {
                checkCancelled(isCancelled);
                return translator.translateChunk(chunk);
            }));
        }

        Map<String, String> merged = new LinkedHashMap<>();
        try {
            for (int i = 0; i < futures.size(); i++) {
                Future<Map<String, String>> done = null;
                while (done == null) {
                    checkCancelled(isCancelled);
                    done = service.poll(200L, TimeUnit.MILLISECONDS);
                }
                Map<String, String> part = done.get();
                if (part != null && !part.isEmpty()) {
                    merged.putAll(part);
                    if (onBatchReady != null) onBatchReady.accept(part);
                }
            }
            return merged;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancelAll(futures);
            throw new TranslationException(TranslationException.Code.CANCELLED, "Translation interrupted", e);
        } catch (ExecutionException e) {
            cancelAll(futures);
            Throwable cause = e.getCause();
            if (cause instanceof TranslationException) {
                throw (TranslationException) cause;
            }
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Parallel translation failed: " + safeErrMsg(cause), cause);
        } catch (TranslationException cancelledOrFatal) {
            cancelAll(futures);
            throw cancelledOrFatal;
        }
    }

    private static void cancelAll(List<Future<Map<String, String>>> futures) {
        for (Future<Map<String, String>> f : futures) {
            f.cancel(true);
        }
    }

    private static List<List<String>> partitionChunks(List<String> lines, int maxLines, int maxChars) {
        List<List<String>> chunks = new ArrayList<>();
        int index = 0;
        while (index < lines.size()) {
            List<String> chunk = new ArrayList<>(maxLines);
            int chars = 0;
            while (index < lines.size() && chunk.size() < maxLines) {
                String line = lines.get(index);
                if (!chunk.isEmpty() && chars + line.length() > maxChars) break;
                chunk.add(line);
                chars += line.length() + 1;
                index++;
            }
            chunks.add(chunk);
        }
        return chunks;
    }

    private static List<String> filterMissing(List<String> all, Map<String, String> collected) {
        if (collected.isEmpty()) return all;
        List<String> missing = new ArrayList<>();
        for (String line : all) {
            if (!collected.containsKey(line)) missing.add(line);
        }
        return missing;
    }

    private static String joinErrors(List<String> errors) {
        if (errors.isEmpty()) return "Online translation failed";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < errors.size(); i++) {
            if (i > 0) sb.append("; ");
            sb.append(errors.get(i));
        }
        return sb.toString();
    }

    private String callBingText(String text, String bingLang, boolean forceSessionRefresh)
            throws TranslationException {
        BingSession session = getBingSession(forceSessionRefresh);
        int seq = session.counter.getAndIncrement();
        String postUrl = session.origin + "/ttranslatev3?isVertical=1&IG="
                + urlEncode(session.ig) + "&IID=" + urlEncode(session.iid + "." + seq);

        String form = "fromLang=auto-detect"
                + "&text=" + formEncode(text)
                + "&to=" + formEncode(bingLang)
                + "&token=" + formEncode(session.token)
                + "&key=" + formEncode(session.key);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", BROWSER_UA);
        headers.put("Referer", session.referer);
        headers.put("Origin", session.origin);
        if (!session.cookieHeader.isEmpty()) {
            headers.put("Cookie", session.cookieHeader);
        }

        HttpResponse response;
        try {
            response = transport.execute(new RequestSpec("POST", postUrl, headers, form, CONTENT_TYPE_FORM));
        } catch (IOException e) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Bing translate HTTP I/O failed: " + safeErrMsg(e), e);
        }
        String body = response.body.trim();
        if ((response.code == 401 || response.code == 403 || body.isEmpty() || body.startsWith("<"))
                && !forceSessionRefresh) {
            invalidateBingSession(session);
            return callBingText(text, bingLang, true);
        }
        if (response.code < 200 || response.code >= 300 || body.isEmpty()) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Bing translate HTTP " + response.code + (body.isEmpty() ? " (empty body)" : ""));
        }
        try {
            JsonElement parsed = new JsonParser().parse(body);
            if (!parsed.isJsonArray()) {
                if (!forceSessionRefresh) {
                    invalidateBingSession(session);
                    return callBingText(text, bingLang, true);
                }
                throw new TranslationException(TranslationException.Code.NETWORK,
                        "Bing translate unexpected payload");
            }
            JsonArray arr = parsed.getAsJsonArray();
            if (arr.size() == 0) return "";
            JsonObject first = arr.get(0).getAsJsonObject();
            JsonArray translations = first.getAsJsonArray("translations");
            if (translations == null || translations.size() == 0) return "";
            JsonElement tEl = translations.get(0).getAsJsonObject().get("text");
            return tEl != null && !tEl.isJsonNull() ? tEl.getAsString() : "";
        } catch (TranslationException e) {
            throw e;
        } catch (RuntimeException parseError) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Malformed Bing translate JSON", parseError);
        }
    }

    private BingSession getBingSession(boolean forceRefresh) throws TranslationException {
        synchronized (tokenLock) {
            long now = System.currentTimeMillis();
            if (!forceRefresh && cachedBingSession != null
                    && (now - cachedBingSession.fetchedAtMs) < BING_SESSION_TTL_MS) {
                return cachedBingSession;
            }
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", BROWSER_UA);
            HttpResponse res;
            try {
                res = transport.execute(new RequestSpec("GET", BING_TRANSLATOR_URL, headers, null));
            } catch (IOException e) {
                throw new TranslationException(TranslationException.Code.NETWORK,
                        "Bing session page failed: " + safeErrMsg(e), e);
            }
            if (res.code < 200 || res.code >= 300 || res.body.trim().isEmpty()) {
                throw new TranslationException(TranslationException.Code.NETWORK,
                        "Bing session page HTTP " + res.code);
            }
            String html = res.body;
            Matcher igMatcher = BING_IG_PATTERN.matcher(html);
            Matcher abuseMatcher = BING_ABUSE_PATTERN.matcher(html);
            if (!igMatcher.find() || !abuseMatcher.find()) {
                throw new TranslationException(TranslationException.Code.NETWORK,
                        "Bing translator tokens missing");
            }
            Matcher iidMatcher = BING_IID_PATTERN.matcher(html);
            String ig = igMatcher.group(1);
            String iid = iidMatcher.find() ? iidMatcher.group(1) : "translator.5028";
            String key = abuseMatcher.group(1);
            String token = abuseMatcher.group(2);
            String referer = !res.finalUrl.isEmpty() ? res.finalUrl : BING_TRANSLATOR_URL;
            String origin = extractOrigin(referer, "https://www.bing.com");
            String cookieHeader = buildCookieHeader(res.setCookies);

            BingSession session = new BingSession(
                    origin, referer, ig, iid, key, token, cookieHeader, System.currentTimeMillis());
            cachedBingSession = session;
            return session;
        }
    }

    private void invalidateBingSession(BingSession stale) {
        synchronized (tokenLock) {
            if (stale != null && stale == cachedBingSession) {
                cachedBingSession = null;
            }
        }
    }

    private static String extractOrigin(String url, String fallback) {
        try {
            URL parsed = new URL(url);
            int port = parsed.getPort();
            return parsed.getProtocol() + "://" + parsed.getHost() + (port > 0 ? ":" + port : "");
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String buildCookieHeader(List<String> setCookies) {
        if (setCookies == null || setCookies.isEmpty()) return "";
        Map<String, String> pairs = new LinkedHashMap<>();
        for (String header : setCookies) {
            if (header == null) continue;
            int semi = header.indexOf(';');
            String kv = (semi >= 0 ? header.substring(0, semi) : header).trim();
            int eq = kv.indexOf('=');
            if (eq > 0) {
                pairs.put(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
            }
        }
        if (pairs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : pairs.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    private String callYoudaoText(String text, String youdaoType) throws TranslationException {
        String form = "inputtext=" + formEncode(text) + "&type=" + formEncode(youdaoType);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", MOBILE_UA);
        headers.put("Referer", YOUDAO_MOBILE_URL);

        HttpResponse response;
        try {
            response = transport.execute(new RequestSpec("POST", YOUDAO_MOBILE_URL, headers, form, CONTENT_TYPE_FORM));
        } catch (IOException e) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Youdao translate HTTP I/O failed: " + safeErrMsg(e), e);
        }
        if (response.code < 200 || response.code >= 300 || response.body.trim().isEmpty()) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Youdao translate HTTP " + response.code);
        }
        String parsed = parseYoudaoResultHtml(response.body);
        if (parsed.trim().isEmpty()) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Youdao translate result missing");
        }
        return parsed;
    }

    static String parseYoudaoResultHtml(String html) {
        if (html == null || html.isEmpty()) return "";
        Matcher ul = YOUDAO_RESULT_UL.matcher(html);
        if (!ul.find()) return "";
        String ulBody = ul.group(1);
        Matcher li = HTML_LI_PATTERN.matcher(ulBody);
        StringBuilder out = new StringBuilder();
        while (li.find()) {
            String rawItem = li.group(1);
            String withBreaks = HTML_BR_PATTERN.matcher(rawItem).replaceAll("\n");
            String stripped = HTML_TAG_PATTERN.matcher(withBreaks).replaceAll("");
            String decoded = unescapeHtmlEntities(stripped);
            if (!decoded.isEmpty()) {
                if (out.length() > 0) out.append('\n');
                out.append(decoded);
            }
        }
        return out.toString();
    }

    static String unescapeHtmlEntities(String text) {
        if (text == null || text.isEmpty() || text.indexOf('&') < 0) {
            return text != null ? text : "";
        }
        String s = text.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#x27;", "'")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ");
        Matcher m = NUMERIC_ENTITY_PATTERN.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String raw = m.group(1);
            String replacement = m.group(0);
            try {
                int cp = raw.startsWith("x") || raw.startsWith("X")
                        ? Integer.parseInt(raw.substring(1), 16)
                        : Integer.parseInt(raw, 10);
                if (Character.isValidCodePoint(cp)) {
                    replacement = new String(Character.toChars(cp));
                }
            } catch (NumberFormatException ignored) {
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString().replace("&amp;", "&");
    }

    private String callGoogleGtxText(String queryText, String googleLang) throws TranslationException {
        String url = GOOGLE_GTX_URL + urlEncode(googleLang) + "&q=" + urlEncode(queryText);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", BROWSER_UA);
        HttpResponse response;
        try {
            response = transport.execute(new RequestSpec("GET", url, headers, null));
        } catch (IOException e) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Google translate request failed: " + safeErrMsg(e), e);
        }
        if (response.code < 200 || response.code >= 300) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Google translate HTTP " + response.code);
        }
        try {
            JsonArray root = new JsonParser().parse(response.body).getAsJsonArray();
            if (root.size() == 0 || root.get(0).isJsonNull()) return "";
            JsonArray segments = root.get(0).getAsJsonArray();
            StringBuilder sb = new StringBuilder();
            for (JsonElement seg : segments) {
                if (!seg.isJsonArray()) continue;
                JsonArray pair = seg.getAsJsonArray();
                if (pair.size() > 0 && !pair.get(0).isJsonNull()) {
                    sb.append(pair.get(0).getAsString());
                }
            }
            return sb.toString();
        } catch (RuntimeException parseError) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Malformed Google translate JSON", parseError);
        }
    }

    static String normalizeAiEndpoint(String baseUrl) throws TranslationException {
        String raw = baseUrl != null ? baseUrl.trim() : "";
        if (raw.isEmpty()) raw = DEFAULT_AI_BASE_URL;
        String lower = raw.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            throw new TranslationException(TranslationException.Code.INVALID_BASE_URL,
                    "AI Base URL must start with http:// or https://");
        }
        while (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }
        if (raw.toLowerCase(Locale.ROOT).endsWith("/chat/completions")) {
            return raw;
        }
        return raw + "/chat/completions";
    }

    private Map<String, String> callAiChunk(
            String endpoint,
            String apiKey,
            String model,
            String targetLanguageName,
            String trackTitle,
            String trackArtist,
            List<String> chunk) throws TranslationException {
        JsonObject inputMap = new JsonObject();
        for (int i = 0; i < chunk.size(); i++) {
            inputMap.addProperty(Integer.toString(i), chunk.get(i));
        }

        StringBuilder sysPrompt = new StringBuilder();
        sysPrompt.append("Translate each song lyric line naturally and faithfully into ")
                .append(targetLanguageName)
                .append('.');
        String title = trackTitle != null ? trackTitle.trim() : "";
        String artist = trackArtist != null ? trackArtist.trim() : "";
        if (!title.isEmpty() || !artist.isEmpty()) {
            sysPrompt.append(" Context: track");
            if (!title.isEmpty()) sysPrompt.append(" \"").append(title).append('"');
            if (!artist.isEmpty()) sysPrompt.append(" by ").append(artist);
            sysPrompt.append('.');
        }
        sysPrompt.append(" Return ONLY a valid JSON object mapping every exact string index key (\"0\", \"1\", ...) to its translated line string without commentary or markdown.");

        JsonArray messages = new JsonArray();
        JsonObject sysMsg = new JsonObject();
        sysMsg.addProperty("role", "system");
        sysMsg.addProperty("content", sysPrompt.toString());
        messages.add(sysMsg);

        JsonObject userMsg = new JsonObject();
        userMsg.addProperty("role", "user");
        userMsg.addProperty("content", GSON.toJson(inputMap));
        messages.add(userMsg);

        JsonObject payload = new JsonObject();
        payload.addProperty("model", model);
        payload.addProperty("temperature", 0.2);
        payload.add("messages", messages);

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + apiKey);
        headers.put("Content-Type", "application/json; charset=UTF-8");

        HttpResponse response;
        try {
            response = transport.execute(new RequestSpec(
                    "POST", endpoint, headers, GSON.toJson(payload), CONTENT_TYPE_JSON, true));
        } catch (IOException e) {
            throw new TranslationException(TranslationException.Code.NETWORK, "AI translate request failed", e);
        }
        if (response.code < 200 || response.code >= 300) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "AI translate HTTP " + response.code);
        }
        try {
            JsonObject root = new JsonParser().parse(response.body).getAsJsonObject();
            JsonArray choices = root.getAsJsonArray("choices");
            if (choices == null || choices.size() == 0) {
                throw new TranslationException(TranslationException.Code.NETWORK, "AI returned empty choices");
            }
            JsonObject message = choices.get(0).getAsJsonObject().getAsJsonObject("message");
            String content = message != null && message.get("content") != null && !message.get("content").isJsonNull()
                    ? message.get("content").getAsString()
                    : "";
            JsonObject parsed = parseJsonObjectFromContent(content);
            Map<String, String> out = new LinkedHashMap<>();
            for (int i = 0; i < chunk.size(); i++) {
                JsonElement val = parsed.get(Integer.toString(i));
                if (val != null && !val.isJsonNull()) {
                    String translated = val.getAsString().trim();
                    if (!translated.isEmpty()) out.put(chunk.get(i), translated);
                }
            }
            return out;
        } catch (TranslationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new TranslationException(TranslationException.Code.NETWORK,
                    "Malformed AI translate response", e);
        }
    }

    static JsonObject parseJsonObjectFromContent(String rawContent) {
        String s = rawContent != null ? rawContent.trim() : "";
        s = THINK_BLOCK_PATTERN.matcher(s).replaceAll("").trim();
        Matcher fence = FENCED_BLOCK_PATTERN.matcher(s);
        String fencedJson = null;
        while (fence.find()) {
            String inner = fence.group(1).trim();
            if (inner.indexOf('{') >= 0 && inner.lastIndexOf('}') > inner.indexOf('{')) {
                fencedJson = inner;
            }
        }
        if (fencedJson != null) {
            s = fencedJson;
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            s = s.substring(start, end + 1);
        }
        return new JsonParser().parse(s).getAsJsonObject();
    }

    private static String joinLines(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i));
        }
        return sb.toString();
    }

    private static String safeErrMsg(Throwable e) {
        if (e == null) return "unknown";
        String msg = e.getMessage();
        return msg != null && !msg.trim().isEmpty() ? msg : e.getClass().getSimpleName();
    }

    private static String toBingLang(String targetLang) {
        if ("zh-TW".equalsIgnoreCase(targetLang)) return "zh-Hant";
        if ("en".equalsIgnoreCase(targetLang)) return "en";
        if ("ja".equalsIgnoreCase(targetLang)) return "ja";
        if ("ko".equalsIgnoreCase(targetLang)) return "ko";
        if ("es".equalsIgnoreCase(targetLang)) return "es";
        return "zh-Hans";
    }

    private static String toYoudaoType(String targetLang) {
        if ("en".equalsIgnoreCase(targetLang)) return "ZH_CN2EN";
        if ("ja".equalsIgnoreCase(targetLang)) return "ZH_CN2JA";
        if ("ko".equalsIgnoreCase(targetLang)) return "ZH_CN2KR";
        if ("es".equalsIgnoreCase(targetLang)) return "ZH_CN2SP";
        return "AUTO";
    }

    private static String toGoogleLang(String targetLang) {
        if ("zh-TW".equalsIgnoreCase(targetLang)) return "zh-TW";
        if ("en".equalsIgnoreCase(targetLang)) return "en";
        if ("ja".equalsIgnoreCase(targetLang)) return "ja";
        if ("ko".equalsIgnoreCase(targetLang)) return "ko";
        if ("es".equalsIgnoreCase(targetLang)) return "es";
        return "zh-CN";
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return value;
        }
    }

    private static String formEncode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (Exception e) {
            return value;
        }
    }

    private static void checkCancelled(Supplier<Boolean> isCancelled) throws TranslationException {
        if (Thread.currentThread().isInterrupted() || (isCancelled != null && Boolean.TRUE.equals(isCancelled.get()))) {
            throw new TranslationException(TranslationException.Code.CANCELLED, "Translation cancelled");
        }
    }

    private static boolean hasLetterOrDigit(String text) {
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) return true;
        }
        return false;
    }

    private static boolean isHanCodePoint(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF)
                || (cp >= 0x3400 && cp <= 0x4DBF)
                || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0x20000 && cp <= 0x2A6DF);
    }

    private static boolean isKanaCodePoint(int cp) {
        return (cp >= 0x3040 && cp <= 0x309F)
                || (cp >= 0x30A0 && cp <= 0x30FF)
                || (cp >= 0x31F0 && cp <= 0x31FF);
    }

    private static boolean isHangulCodePoint(int cp) {
        return (cp >= 0xAC00 && cp <= 0xD7AF)
                || (cp >= 0x1100 && cp <= 0x11FF)
                || (cp >= 0x3130 && cp <= 0x318F);
    }

    private static boolean sameNormalizedText(String a, String b) {
        return a.trim().replaceAll("\\s+", " ")
                .equalsIgnoreCase(b.trim().replaceAll("\\s+", " "));
    }

    static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >>> 4) & 0x0F, 16));
                hex.append(Character.forDigit(b & 0x0F, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
