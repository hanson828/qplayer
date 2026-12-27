package dev.t1m3.qplayer.lyric;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class LyricTranslatorTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static LyricLine line(long startMs, String text, String translation) {
        LyricLine l = new LyricLine();
        l.syllables.add(new Syllable(text, startMs, 1000L));
        l.translation = translation;
        return l;
    }

    @Test
    public void detectsExistingTranslationsTargetLanguagesAndFormatsPrefix() {
        List<LyricLine> nativeTranslated = Arrays.asList(
                line(0, "Hello world", "你好世界"),
                line(1000, "Goodbye", "再见")
        );
        assertTrue(LyricTranslator.hasTranslations(nativeTranslated));
        assertFalse(LyricTranslator.needsAutoTranslation(nativeTranslated, "zh-CN"));

        List<LyricLine> chinese = Arrays.asList(
                line(0, "月光洒在屋檐上", null),
                line(1000, "微风轻吹过夜空", null)
        );
        assertFalse(LyricTranslator.needsAutoTranslation(chinese, "zh-CN"));
        assertTrue(LyricTranslator.needsAutoTranslation(chinese, "en"));

        List<LyricLine> japanese = Arrays.asList(
                line(0, "夜に駆ける", null),
                line(1000, "君と見た夢", null)
        );
        assertTrue(LyricTranslator.needsAutoTranslation(japanese, "zh-CN"));
        assertFalse(LyricTranslator.needsAutoTranslation(japanese, "ja"));

        List<LyricLine> english = Arrays.asList(
                line(0, "Dancing in the moonlight", null),
                line(1000, "Waiting for tomorrow", null)
        );
        assertTrue(LyricTranslator.needsAutoTranslation(english, "zh-CN"));
        assertFalse(LyricTranslator.needsAutoTranslation(english, "en"));

        List<LyricLine> instrumental = Collections.singletonList(
                line(0, "纯音乐，请欣赏", null)
        );
        assertFalse(LyricTranslator.needsAutoTranslation(instrumental, "en"));
        assertTrue(LyricTranslator.extractUniqueLines(instrumental).isEmpty());

        assertEquals("译：你好世界", LyricTranslator.formatTranslationLine("你好世界", "译："));
        assertEquals("译：你好世界", LyricTranslator.formatTranslationLine("译：你好世界", "译："));
        assertEquals("译: 你好世界", LyricTranslator.formatTranslationLine("译: 你好世界", "译："));
        assertEquals("Tr: Hello", LyricTranslator.formatTranslationLine("Hello", "Tr: "));
        assertEquals("Tr: Hello", LyricTranslator.formatTranslationLine("Tr: Hello", "Tr: "));
        assertEquals("", LyricTranslator.formatTranslationLine("   ", "译："));
        assertEquals("", LyricTranslator.formatTranslationLine("//", "译："));
        assertFalse(LyricTranslator.hasTranslations(Arrays.asList(
                line(0, "Line 1", "//"),
                line(1000, "Line 2", " // ")
        )));
    }

    @Test
    public void copyLinesPreservesSourceImmutabilityAndRespectsOverwriteFlag() {
        LyricLine line1 = line(100, "First line", "已有译文");
        LyricLine line2 = line(500, "Second line", null);
        List<LyricLine> source = Arrays.asList(line1, line2);

        Map<String, String> trans = new LinkedHashMap<>();
        trans.put("First line", "覆盖译文");
        trans.put("Second line", "第二行");

        List<LyricLine> mergedKeepExisting = LyricTranslator.copyLinesWithTranslations(source, trans, false);
        assertEquals("已有译文", mergedKeepExisting.get(0).translation);
        assertEquals("第二行", mergedKeepExisting.get(1).translation);
        assertNull(line2.translation);

        List<LyricLine> mergedOverwrite = LyricTranslator.copyLinesWithTranslations(source, trans, true);
        assertEquals("覆盖译文", mergedOverwrite.get(0).translation);
        assertEquals("第二行", mergedOverwrite.get(1).translation);
        assertEquals("已有译文", line1.translation);
    }

    @Test
    public void smartRoutingUsesYoudaoFirstForZhCnAndBingFirstForZhTwWithFallbacks() throws Exception {
        List<LyricLine> lines = Arrays.asList(
                line(0, "Hello world", null),
                line(1000, "Good night", null),
                line(2000, "Hello world", null)
        );

        // 1. zh-CN uses Youdao first (single fast stateless request, decodes HTML entities)
        AtomicInteger youdaoCalls = new AtomicInteger();
        LyricTranslator zhCnYoudao = new LyricTranslator(req -> {
            youdaoCalls.incrementAndGet();
            assertEquals("https://m.youdao.com/translate", req.url);
            String html = "<ul id=\"translateResult\"><li>你好&amp;世界<br/>晚安&nbsp;&quot;朋友&quot;</li></ul>";
            return new LyricTranslator.HttpResponse(200, html);
        });
        Map<String, String> youdaoRes = zhCnYoudao.translate(
                lines, "Test", "Artist",
                new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "zh-CN", "", "", ""),
                () -> false);
        assertEquals(1, youdaoCalls.get());
        assertEquals("你好&世界", youdaoRes.get("Hello world"));
        assertEquals("晚安 \"朋友\"", youdaoRes.get("Good night"));

        // 2. zh-CN falls back from Youdao failure -> Bing -> Google GTX
        LyricTranslator fallbackToBing = new LyricTranslator(req -> {
            if (req.url.equals("https://m.youdao.com/translate")) {
                return new LyricTranslator.HttpResponse(503, "");
            }
            if (req.url.equals("https://www.bing.com/translator")) {
                String html = "<script>IG:\"ABCIG123\";var params_AbusePreventionHelper = [1700000,\"TOK999\"];</script>"
                        + "<div data-iid=\"translator.5023\"></div>";
                return new LyricTranslator.HttpResponse(
                        200, html, "https://www.bing.com/translator?mkt=zh-CN",
                        Arrays.asList("MUID=m1; path=/", "_EDGE_S=s1; domain=.bing.com; path=/"));
            }
            if (req.url.contains("https://www.bing.com/ttranslatev3")) {
                assertEquals("MUID=m1; _EDGE_S=s1", req.headers.get("Cookie"));
                return new LyricTranslator.HttpResponse(200,
                        "[{\"translations\":[{\"text\":\"你好世界\\n\\n晚安\"}]}]");
            }
            throw new IOException("unexpected url: " + req.url);
        });
        Map<String, String> bingRes = fallbackToBing.translate(
                lines, "Test", "Artist",
                new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "zh-CN", "", "", ""),
                () -> false);
        assertEquals("你好世界", bingRes.get("Hello world"));
        assertEquals("晚安", bingRes.get("Good night"));

        // 3. zh-TW starts with Bing directly (supports zh-Hant) and falls back to Google GTX
        List<String> zhTwUrls = new CopyOnWriteArrayList<>();
        LyricTranslator zhTwTranslator = new LyricTranslator(req -> {
            zhTwUrls.add(req.url);
            if (req.url.contains("bing.com")) {
                return new LyricTranslator.HttpResponse(503, "");
            }
            if (req.url.contains("translate.googleapis.com")) {
                assertTrue(req.url.contains("tl=zh-TW"));
                return new LyricTranslator.HttpResponse(200,
                        "[[[\"你好世界\\n\",null,null,1],[\"晚安\",null,null,1]],null,\"en\"]");
            }
            throw new IOException("unexpected url: " + req.url);
        });
        Map<String, String> zhTwRes = zhTwTranslator.translate(
                lines, "Test", "Artist",
                new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "zh-TW", "", "", ""),
                () -> false);
        assertTrue(zhTwUrls.get(0).contains("bing.com"));
        assertEquals("你好世界", zhTwRes.get("Hello world"));
        assertEquals("晚安", zhTwRes.get("Good night"));
    }

    @Test
    public void prioritizesActiveLineStreamsPartialsAndRecoversWithBinarySplit() throws Exception {
        List<LyricLine> lines = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            lines.add(line(i * 1000L, "Line " + i, null));
        }

        // Priority index 10 should place Line 10..13 first in extracted order.
        List<String> prioritized = LyricTranslator.extractUniqueLinesPrioritized(lines, 10);
        assertEquals("Line 10", prioritized.get(0));
        assertEquals("Line 13", prioritized.get(3));
        assertEquals("Line 0", prioritized.get(4));

        // Force mismatch on a >1-line batch once so binary split kicks in cleanly,
        // and verify progressive partial callbacks run incrementally across parallel chunks.
        AtomicInteger mismatchTriggers = new AtomicInteger();
        List<Integer> partialSizes = new CopyOnWriteArrayList<>();
        LyricTranslator parallelTranslator = new LyricTranslator(req -> {
            assertEquals("https://m.youdao.com/translate", req.url);
            int idx = req.jsonBody.indexOf("inputtext=");
            int amp = req.jsonBody.indexOf('&', idx);
            String encoded = amp > idx ? req.jsonBody.substring(idx + 10, amp) : req.jsonBody.substring(idx + 10);
            String input = URLDecoder.decode(encoded, "UTF-8");
            String[] split = input.split("\\r?\\n");
            // Simulate a line-merge mismatch only on the exact 10-line batch (Line 10..Line 5) once.
            if (split.length == 10 && mismatchTriggers.getAndIncrement() == 0) {
                return new LyricTranslator.HttpResponse(200,
                        "<ul id=\"translateResult\"><li>已合并只有一行</li></ul>");
            }
            StringBuilder liBody = new StringBuilder();
            for (int i = 0; i < split.length; i++) {
                if (i > 0) liBody.append("<br/>");
                liBody.append("译:").append(split[i]);
            }
            return new LyricTranslator.HttpResponse(200,
                    "<ul id=\"translateResult\"><li>" + liBody + "</li></ul>");
        });

        Map<String, String> out = parallelTranslator.translate(
                lines,
                "Test",
                "Artist",
                new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "zh-CN", "", "", ""),
                () -> false,
                10,
                partial -> partialSizes.add(partial.size()));

        assertEquals(14, out.size());
        for (int i = 0; i < 14; i++) {
            assertEquals("译:Line " + i, out.get("Line " + i));
        }
        assertTrue("Expected >=2 progressive callbacks, got " + partialSizes, partialSizes.size() >= 2);
        assertEquals(Integer.valueOf(14), partialSizes.get(partialSizes.size() - 1));
    }

    @Test
    public void aiEngineParsesFencedJsonAndValidatesConfig() throws Exception {
        LyricTranslator missingKey = new LyricTranslator(req -> new LyricTranslator.HttpResponse(200, "{}"));
        try {
            missingKey.translate(
                    Collections.singletonList(line(0, "Hello", null)),
                    "Song",
                    "Singer",
                    new LyricTranslator.Config(LyricTranslator.ENGINE_AI, "zh-CN", "https://api.example.com/v1", "", "gpt-4o-mini"),
                    () -> false);
            fail("Expected missing API key exception");
        } catch (LyricTranslator.TranslationException e) {
            assertEquals(LyricTranslator.TranslationException.Code.MISSING_API_KEY, e.code);
        }

        try {
            missingKey.translate(
                    Collections.singletonList(line(0, "Hello", null)),
                    "Song",
                    "Singer",
                    new LyricTranslator.Config(LyricTranslator.ENGINE_AI, "zh-CN", "ftp://bad.example.com", "sk-test", "gpt-4o-mini"),
                    () -> false);
            fail("Expected invalid base URL exception");
        } catch (LyricTranslator.TranslationException e) {
            assertEquals(LyricTranslator.TranslationException.Code.INVALID_BASE_URL, e.code);
        }

        LyricTranslator aiTranslator = new LyricTranslator(req -> {
            assertEquals("https://api.example.com/v1/chat/completions", req.url);
            assertEquals("Bearer sk-secret", req.headers.get("Authorization"));
            JsonObject msg = new JsonObject();
            msg.addProperty("content", "```json\n{\"0\":\"星海漫步\",\"1\":\"直到黎明\"}\n```");
            JsonObject choice = new JsonObject();
            choice.add("message", msg);
            JsonArray choices = new JsonArray();
            choices.add(choice);
            JsonObject body = new JsonObject();
            body.add("choices", choices);
            return new LyricTranslator.HttpResponse(200, body.toString());
        });

        List<LyricLine> lines = Arrays.asList(
                line(0, "Walking through stars", null),
                line(1000, "Until dawn", null)
        );
        Map<String, String> out = aiTranslator.translate(
                lines,
                "Starlight",
                "Tester",
                new LyricTranslator.Config(LyricTranslator.ENGINE_AI, "zh-CN", "https://api.example.com/v1/", "sk-secret", "gpt-4o-mini"),
                () -> false);
        assertEquals("星海漫步", out.get("Walking through stars"));
        assertEquals("直到黎明", out.get("Until dawn"));
    }

    @Test
    public void diskCachePersistsAcrossInstancesAndClearsCleanly() throws Exception {
        Path cacheDir = tmp.newFolder("lyric-trans-cache").toPath();
        List<LyricLine> lines = Arrays.asList(
                line(0, "Hello", null),
                line(1000, "World", null)
        );
        String sig = LyricTranslator.lyricsSignature(lines);
        assertFalse(sig.isEmpty());

        LyricTranslationCache writer = new LyricTranslationCache(cacheDir);
        Map<String, String> data = new LinkedHashMap<>();
        data.put("Hello", "你好");
        data.put("World", "世界");
        writer.put(sig, "zh-CN", "online", data);
        assertEquals(1, writer.count());

        LyricTranslationCache reader = new LyricTranslationCache(cacheDir);
        assertEquals(0, reader.peekCount());
        assertEquals(1, reader.refreshCount());
        assertEquals(1, reader.peekCount());
        Map<String, String> loaded = reader.get(sig, "zh-CN");
        assertNotNull(loaded);
        assertEquals("你好", loaded.get("Hello"));
        assertEquals("世界", loaded.get("World"));
        assertNull(reader.get(sig, "ja"));

        reader.clearAll();
        assertEquals(0, reader.count());
        assertEquals(0, reader.peekCount());
        assertNull(reader.get(sig, "zh-CN"));
    }

    @Test
    public void skipsChineseLinesInBilingualYoudaoAndExcludesYoudaoFromForeignPairs() throws Exception {
        List<LyricLine> bilingual = Arrays.asList(
                line(0, "晚风吹过耳畔", null),
                line(1000, "Dancing in the rain", null)
        );
        AtomicInteger bingOrGoogleHits = new AtomicInteger();
        List<String> sentInputs = new CopyOnWriteArrayList<>();
        LyricTranslator bilingualTranslator = new LyricTranslator(req -> {
            if (!req.url.equals("https://m.youdao.com/translate")) {
                bingOrGoogleHits.incrementAndGet();
                throw new IOException("unexpected fallback url: " + req.url);
            }
            int idx = req.jsonBody.indexOf("inputtext=");
            int amp = req.jsonBody.indexOf('&', idx);
            String encoded = amp > idx ? req.jsonBody.substring(idx + 10, amp) : req.jsonBody.substring(idx + 10);
            String input = URLDecoder.decode(encoded, "UTF-8");
            sentInputs.add(input);
            return new LyricTranslator.HttpResponse(200, "<ul id=\"translateResult\"><li>在雨中起舞</li></ul>");
        });
        Map<String, String> biOut = bilingualTranslator.translate(
                bilingual, "Dual", "Artist",
                new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "zh-CN", "", "", ""),
                () -> false);
        assertEquals(0, bingOrGoogleHits.get());
        assertEquals(1, sentInputs.size());
        assertEquals("Dancing in the rain", sentInputs.get(0));
        assertNull(biOut.get("晚风吹过耳畔"));
        assertEquals("在雨中起舞", biOut.get("Dancing in the rain"));
        assertEquals(1, LyricTranslator.countTranslatableLines(bilingual, "zh-CN"));

        List<LyricLine> japanese = Arrays.asList(
                line(0, "夢灯籠", null),
                line(1000, "君の名前を呼ぶ", null)
        );
        List<String> foreignUrls = new CopyOnWriteArrayList<>();
        LyricTranslator jaToEn = new LyricTranslator(req -> {
            foreignUrls.add(req.url);
            return new LyricTranslator.HttpResponse(503, "");
        });
        try {
            jaToEn.translate(
                    japanese, "Dream", "RADWIMPS",
                    new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "en", "", "", ""),
                    () -> false);
            fail("Expected network exception");
        } catch (LyricTranslator.TranslationException expected) {
            assertEquals(LyricTranslator.TranslationException.Code.NETWORK, expected.code);
        }
        for (String url : foreignUrls) {
            assertFalse("Youdao must not handle JA->EN: " + url, url.contains("youdao.com"));
        }
    }

    @Test
    public void handlesThinkingBlocksHtmlEntityOrderAndResponsiveCancellation() throws Exception {
        JsonObject parsedThink = LyricTranslator.parseJsonObjectFromContent(
                "<think>Let's draft {invalid json here</think>\n```json\n{\"0\":\"译文\"}\n```");
        assertEquals("译文", parsedThink.get("0").getAsString());

        JsonObject parsedUnfencedThink = LyricTranslator.parseJsonObjectFromContent(
                "<think>{noise}</think>{\"0\":\"纯文本结果\"}");
        assertEquals("纯文本结果", parsedUnfencedThink.get("0").getAsString());

        assertEquals("&lt;tag&gt; & \"quoted\" 'a'",
                LyricTranslator.unescapeHtmlEntities("&amp;lt;tag&amp;gt; &amp; &quot;quoted&quot; &#x27;a&#39;"));

        List<LyricLine> manyLines = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            manyLines.add(line(i * 1000L, "Slow line " + i, null));
        }
        final java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        LyricTranslator cancellable = new LyricTranslator(req -> {
            try {
                Thread.sleep(5000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            return new LyricTranslator.HttpResponse(503, "");
        });
        Thread killer = new Thread(() -> {
            try { Thread.sleep(150L); } catch (InterruptedException ignored) {}
            cancelled.set(true);
        });
        killer.start();
        long startNs = System.nanoTime();
        try {
            cancellable.translate(
                    manyLines, "Slow", "Artist",
                    new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "zh-CN", "", "", ""),
                    cancelled::get);
            fail("Expected cancellation");
        } catch (LyricTranslator.TranslationException e) {
            assertEquals(LyricTranslator.TranslationException.Code.CANCELLED, e.code);
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertTrue("Cancellation took too long: " + elapsedMs + "ms", elapsedMs < 1500L);
    }

    @Test
    public void translatesJapaneseKanjiOnlyLinesWhenSongContainsKana() throws Exception {
        List<LyricLine> japaneseSong = Arrays.asList(
                line(0, "夢灯籠", null),
                line(1000, "君の名前を呼ぶ", null),
                line(2000, "大丈夫", null)
        );
        assertEquals(3, LyricTranslator.countTranslatableLines(japaneseSong, "zh-CN"));

        List<String> sentLines = new CopyOnWriteArrayList<>();
        LyricTranslator jaTranslator = new LyricTranslator(req -> {
            assertEquals("https://m.youdao.com/translate", req.url);
            int idx = req.jsonBody.indexOf("inputtext=");
            int amp = req.jsonBody.indexOf('&', idx);
            String encoded = amp > idx ? req.jsonBody.substring(idx + 10, amp) : req.jsonBody.substring(idx + 10);
            String[] parts = URLDecoder.decode(encoded, "UTF-8").split("\\r?\\n");
            Collections.addAll(sentLines, parts);
            StringBuilder li = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) li.append("<br/>");
                li.append("译:").append(parts[i]);
            }
            return new LyricTranslator.HttpResponse(200,
                    "<ul id=\"translateResult\"><li>" + li + "</li></ul>");
        });

        Map<String, String> out = jaTranslator.translate(
                japaneseSong, "Yume", "RADWIMPS",
                new LyricTranslator.Config(LyricTranslator.ENGINE_ONLINE, "zh-CN", "", "", ""),
                () -> false);
        assertEquals(3, sentLines.size());
        assertEquals("译:夢灯籠", out.get("夢灯籠"));
        assertEquals("译:君の名前を呼ぶ", out.get("君の名前を呼ぶ"));
        assertEquals("译:大丈夫", out.get("大丈夫"));
    }
}
