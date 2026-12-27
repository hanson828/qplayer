package dev.t1m3.qplayer.lyric;

import dev.t1m3.qplayer.media.LyricsPayload;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class LyricParserSidecarTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void rawLrcAndPluginAssetsShareNearestTimeAndEarlierTieRule() {
        String main = "[00:01]first\n[00:03]second";
        String translated = "[00:02]tie\n[00:03.100]near second";
        List<LyricLine> raw = LyricParser.fromNeteaseStrings(null, main, translated, translated);
        assertEquals("tie", raw.get(0).translation);
        assertEquals("near second", raw.get(1).translation);
        assertEquals("tie", raw.get(0).romaji);
        LyricsPayload payload = new LyricsPayload();
        payload.assets.add(asset("original", "lrc", main));
        payload.assets.add(asset("translation", "lrc", translated));
        List<LyricLine> plugin = LyricParser.fromPluginAssets(payload);
        assertEquals(raw.get(0).translation, plugin.get(0).translation);
        assertEquals(raw.get(1).translation, plugin.get(1).translation);
    }

    @Test public void fileSidecarStillUsesItsOwnFormatRatherThanRawLrcParser() throws Exception {
        Path main = temporary.newFile("main.lrc").toPath();
        Path translated = temporary.newFile("translation.yrc").toPath();
        Files.write(main, "[00:01]first\n[00:03]second".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Files.write(translated, "[1000,1000](1000,1000,0)translation".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        List<LyricLine> lines = LyricParser.parse(main.toString(), translated.toString(), null);
        assertEquals("translation", lines.get(0).translation);
    }

    @Test public void qrcYrcLysStripBomAndAnchorLeadingBlankZeroSyllable() {
        List<LyricLine> qrc = QrcParser.parse(
                "\uFEFF[1500,1000] (0,0)Hello(1500,500) world(2000,500)\n"
                        + "[3000,1000]solo(0,0)");
        assertEquals(2, qrc.size());
        assertEquals("Hello world", qrc.get(0).text());
        assertEquals(1500L, qrc.get(0).startMs());
        assertEquals("solo", qrc.get(1).text());
        assertEquals(3000L, qrc.get(1).startMs());

        List<LyricLine> yrc = YrcParser.parse("\uFEFF[1000,500](1000,500,0)Hi");
        assertEquals(1, yrc.size());
        assertEquals("Hi", yrc.get(0).text());

        List<LyricLine> lys = LysParser.parse("\uFEFF[1]Hi(1000,500)");
        assertEquals(1, lys.size());
        assertEquals("Hi", lys.get(0).text());
    }

    @Test public void ttmlParseClockSupportsMetricSuffixesAndWhitespace() {
        assertEquals(500L, TtmlParser.parseClock(" 500ms "));
        assertEquals(1500L, TtmlParser.parseClock("1.5s"));
        assertEquals(120_000L, TtmlParser.parseClock(" 2m "));
        assertEquals(3_600_000L, TtmlParser.parseClock("1h"));
        assertEquals(62_345L, TtmlParser.parseClock(" 01:02.345 "));
        assertEquals(3_662_000L, TtmlParser.parseClock(" 1:01:02 "));
    }

    @Test public void ignoresSlashPlaceholderLinesInPluginTranslationAssets() {
        String main = "[00:00.00]Song\n[00:09.55]Club isn't the best place";
        String translated = "[00:00.00]//\n[00:09.55]俱乐部不是最佳场所";
        LyricsPayload payload = new LyricsPayload();
        payload.assets.add(asset("original", "lrc", main));
        payload.assets.add(asset("translation", "lrc", translated));
        List<LyricLine> lines = LyricParser.fromPluginAssets(payload);
        assertNull(lines.get(0).translation);
        assertEquals("俱乐部不是最佳场所", lines.get(1).translation);
    }

    @Test public void mergeMissingSidecarsPreservesFallbackWithinToleranceWithoutMutatingPrimary() {
        LyricsPayload wordTimedPayload = new LyricsPayload();
        wordTimedPayload.assets.add(asset("original", "yrc",
                "[1000,1000](1000,500,0)Hel(1500,500,0)lo\n"
                        + "[10000,1000](10000,500,0)Far(10500,500,0)away"));
        List<LyricLine> primary = LyricParser.fromPluginAssets(wordTimedPayload, true);

        LyricsPayload fallbackPayload = new LyricsPayload();
        fallbackPayload.assets.add(asset("original", "lrc",
                "[00:01.80]Hello\n[00:15.00]Faraway"));
        fallbackPayload.assets.add(asset("translation", "lrc",
                "[00:01.80]你好\n[00:15.00]遥远"));
        fallbackPayload.assets.add(asset("romanization", "lrc",
                "[00:01.80]he-lo"));
        List<LyricLine> fallback = LyricParser.fromPluginAssets(fallbackPayload, false);

        List<LyricLine> merged = LyricParser.mergeMissingSidecars(primary, fallback);
        assertNull(primary.get(0).translation);
        assertEquals("你好", merged.get(0).translation);
        assertEquals("he-lo", merged.get(0).romaji);
        assertNull(merged.get(1).translation);

        List<LyricLine> alreadyTranslated = LyricParser.fromPluginAssets(fallbackPayload, false);
        assertSame(alreadyTranslated, LyricParser.mergeMissingSidecars(alreadyTranslated, Collections.singletonList(merged.get(0))));

        // Single stray annotation line in primary must not block merging full fallback translations.
        LyricsPayload sparsePrimaryPayload = new LyricsPayload();
        sparsePrimaryPayload.assets.add(asset("original", "yrc",
                "[1000,1000](1000,500,0)Line 1\n"
                        + "[2000,1000](2000,500,0)Line 2\n"
                        + "[3000,1000](3000,500,0)Line 3\n"
                        + "[4000,1000](4000,500,0)Line 4\n"
                        + "[5000,1000](5000,500,0)Line 5"));
        sparsePrimaryPayload.assets.add(asset("translation", "lrc", "[00:01.00]已有首行注释"));
        List<LyricLine> sparsePrimary = LyricParser.fromPluginAssets(sparsePrimaryPayload, true);

        LyricsPayload fullFallbackPayload = new LyricsPayload();
        fullFallbackPayload.assets.add(asset("original", "lrc",
                "[00:01.00]Line 1\n[00:02.00]Line 2\n[00:03.00]Line 3\n[00:04.00]Line 4\n[00:05.00]Line 5"));
        fullFallbackPayload.assets.add(asset("translation", "lrc",
                "[00:01.00]第一行\n[00:02.00]第二行\n[00:03.00]第三行\n[00:04.00]第四行\n[00:05.00]第五行"));
        List<LyricLine> fullFallback = LyricParser.fromPluginAssets(fullFallbackPayload, false);

        List<LyricLine> completed = LyricParser.mergeMissingSidecars(sparsePrimary, fullFallback);
        assertEquals("已有首行注释", completed.get(0).translation);
        assertEquals("第二行", completed.get(1).translation);
        assertEquals("第五行", completed.get(4).translation);
    }

    private static LyricsPayload.Asset asset(String role, String format, String text) {
        LyricsPayload.Asset asset = new LyricsPayload.Asset();
        asset.role = role;
        asset.format = format;
        asset.text = text;
        return asset;
    }
}
