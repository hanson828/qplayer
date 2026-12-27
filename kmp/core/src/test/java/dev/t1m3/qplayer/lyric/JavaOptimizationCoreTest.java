package dev.t1m3.qplayer.lyric;

import dev.t1m3.qplayer.bridge.ListeningStatsStore;
import dev.t1m3.qplayer.cache.DiskCache;
import dev.t1m3.qplayer.cache.MediaPlaylistCacheIndex;
import dev.t1m3.qplayer.library.EmbeddedLyrics;
import dev.t1m3.qplayer.library.LibraryCache;
import dev.t1m3.qplayer.library.LibraryScanner;
import dev.t1m3.qplayer.media.LyricsPayload;
import dev.t1m3.qplayer.media.MediaId;
import dev.t1m3.qplayer.media.MediaKind;
import dev.t1m3.qplayer.media.Playlist;
import dev.t1m3.qplayer.media.Song;
import dev.t1m3.qplayer.model.Track;
import dev.t1m3.qplayer.playlist.LocalPlaylist;
import dev.t1m3.qplayer.playlist.LocalPlaylistStore;
import dev.t1m3.qplayer.playlist.PlaylistTrack;
import dev.t1m3.qplayer.store.AppDirs;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Targeted regression tests covering Java engine performance & safety optimizations. */
public final class JavaOptimizationCoreTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void lyricTimelineFastHelpersMatchFrameAt() {
        LyricLine l1 = new LyricLine();
        l1.syllables.add(new Syllable("Hel", 1_000, 500));
        l1.syllables.add(new Syllable("lo", 1_500, 700));
        l1.translation = "你好";
        LyricLine l2 = new LyricLine();
        l2.syllables.add(new Syllable("World", 3_000, 1_000));
        l2.translation = "世界";

        LyricTimeline.Prepared prepared = LyricTimeline.prepare(Arrays.asList(l1, l2), false);
        long[] timestamps = {0, 500, 1_000, 1_250, 1_850, 2_500, 3_000, 3_500, 5_000};
        for (long ts : timestamps) {
            LyricTimeline.Frame frame = LyricTimeline.frameAt(prepared, ts);
            int expectedIndex = LyricTimeline.displayGroupIndex(prepared, ts);
            float expectedProgress = LyricTimeline.progressAt(prepared, expectedIndex, ts);
            assertEquals("displayGroupIndex at " + ts, frame.groupIndex, expectedIndex);
            assertEquals("progressAt at " + ts, frame.progress, expectedProgress, 1e-6f);
        }
        LyricTimeline.Prepared empty = LyricTimeline.prepare(java.util.Collections.emptyList(), false);
        assertEquals(-1, LyricTimeline.displayGroupIndex(empty, 1_000));
        assertEquals(0f, LyricTimeline.progressAt(empty, -1, 1_000), 0f);
    }

    @Test
    public void lyricSpringPrepareStepMatchesDirectStepAcrossAllDampingRegimes() {
        LyricSpring[] springs = {
                new LyricSpring(180.0, 18.0),      // underdamped
                LyricSpring.critical(200.0),        // critically damped
                new LyricSpring(120.0, 36.0)        // overdamped
        };
        double[] dts = {0.008, 0.016, 0.033};
        double[] coeffs = new double[4];
        for (LyricSpring spring : springs) {
            for (double dt : dts) {
                float[] posA = {0f, -120f, 350f};
                float[] velA = {0f, 80f, -200f};
                float[] posB = posA.clone();
                float[] velB = velA.clone();
                float[] targets = {100f, 40f, 350f};
                spring.prepareStep(dt, coeffs);
                for (int step = 0; step < 30; step++) {
                    for (int i = 0; i < targets.length; i++) {
                        spring.step(posA, velA, i, targets[i], dt);
                        spring.stepPrepared(posB, velB, i, targets[i], coeffs);
                        assertEquals("position mismatch", posA[i], posB[i], 1e-4f);
                        assertEquals("velocity mismatch", velA[i], velB[i], 1e-3f);
                    }
                }
            }
        }
    }

    @Test
    public void lyricHaloBlurReusesThreadLocalBuffersDeterministically() {
        int[] a = new int[64 * 24];
        int[] b = new int[64 * 24];
        for (int y = 6; y < 18; y++) {
            for (int x = 10; x < 50; x++) {
                int argb = 0xFF_FFFFFF;
                a[y * 64 + x] = argb;
                b[y * 64 + x] = argb;
            }
        }
        LyricHaloBlur.blur(a, 64, 24, 3.5f);
        // Exercise a different dimension in between to confirm scratch resizing never corrupts state.
        int[] other = new int[120 * 40];
        Arrays.fill(other, 0x80_FFFFFF);
        LyricHaloBlur.blur(other, 120, 40, 5.0f);
        LyricHaloBlur.blur(b, 64, 24, 3.5f);
        assertArrayEquals("repeated blur with ThreadLocal buffers must be bit-identical", a, b);
    }

    @Test
    public void trackCanonicalIdCachesAndInvalidatesOnMediaIdMutation() {
        Track track = new Track();
        track.mediaId = "qq:song:abc123";
        String first = track.canonicalId();
        assertEquals("qq:song:abc123", first);
        assertSame("cached canonicalId returns identical instance", first, track.canonicalId());
        track.mediaId = "netease:song:999";
        assertEquals("netease:song:999", track.canonicalId());
        track.mediaId = null;
        track.filePath = "/music/demo.flac";
        String localId = track.canonicalId();
        assertTrue(localId.startsWith("local:song:"));
        assertEquals(localId, track.canonicalId());
    }

    @Test
    public void mediaIdFastPathEncodeDecodeMatchesUnicodeAndAscii() {
        String ascii = MediaId.of("qq", MediaKind.SONG, "abc_123-XYZ.9~").toString();
        assertEquals("qq:song:abc_123-XYZ.9~", ascii);
        assertEquals("abc_123-XYZ.9~", MediaId.parse(ascii).nativeId());

        String unicode = MediaId.of("kugou", MediaKind.PLAYLIST, "歌单/收藏 100% #1").toString();
        assertEquals("歌单/收藏 100% #1", MediaId.parse(unicode).nativeId());
        assertTrue(MediaId.isValidProvider("qq-music_1"));
        assertFalse(MediaId.isValidProvider("BadProvider"));
        assertFalse(MediaId.isValidProvider(""));
    }

    @Test
    public void embeddedLyricsStreamsId3AndFlacWithoutReadingWholePayload() throws Exception {
        // 1. Non-audio stream exits after 4-byte magic check
        AtomicInteger bytesRead = new AtomicInteger();
        ByteArrayInputStream noise = new ByteArrayInputStream(new byte[128 * 1024]) {
            @Override public int read(byte[] b, int off, int len) {
                int n = super.read(b, off, len);
                if (n > 0) bytesRead.addAndGet(n);
                return n;
            }
        };
        assertNull(EmbeddedLyrics.extract(noise));
        assertTrue("non-audio should stop after buffered magic peek, read=" + bytesRead.get(),
                bytesRead.get() <= 8192);

        // 2. ID3v2.3 with giant APIC frame skipped before USLT frame
        ByteArrayOutputStream id3 = new ByteArrayOutputStream();
        byte[] apicPayload = new byte[64 * 1024];
        byte[] usltText = "Hello\nWorld".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream usltPayload = new ByteArrayOutputStream();
        usltPayload.write(3); // UTF-8
        usltPayload.write(new byte[]{'e', 'n', 'g'});
        usltPayload.write(0); // empty descriptor
        usltPayload.write(usltText);
        byte[] usltBytes = usltPayload.toByteArray();
        int bodySize = (10 + apicPayload.length) + (10 + usltBytes.length);
        id3.write(new byte[]{'I', 'D', '3', 3, 0, 0});
        id3.write(new byte[]{
                (byte) ((bodySize >> 21) & 0x7F),
                (byte) ((bodySize >> 14) & 0x7F),
                (byte) ((bodySize >> 7) & 0x7F),
                (byte) (bodySize & 0x7F)
        });
        // APIC frame header + body
        id3.write(new byte[]{'A', 'P', 'I', 'C'});
        writeBe32(id3, apicPayload.length);
        id3.write(new byte[]{0, 0});
        id3.write(apicPayload);
        // USLT frame header + body
        id3.write(new byte[]{'U', 'S', 'L', 'T'});
        writeBe32(id3, usltBytes.length);
        id3.write(new byte[]{0, 0});
        id3.write(usltBytes);
        assertEquals("Hello\nWorld", EmbeddedLyrics.extract(new ByteArrayInputStream(id3.toByteArray())));

        // 3. FLAC with skipped PICTURE block (type 6) followed by VORBIS_COMMENT (type 4)
        ByteArrayOutputStream flac = new ByteArrayOutputStream();
        flac.write(new byte[]{'f', 'L', 'a', 'C'});
        int picLen = 32 * 1024;
        flac.write(6); // not last, type=6 PICTURE
        writeBe24(flac, picLen);
        flac.write(new byte[picLen]);
        ByteArrayOutputStream vorbis = new ByteArrayOutputStream();
        writeLe32(vorbis, 3);
        vorbis.write("ref".getBytes(StandardCharsets.UTF_8));
        writeLe32(vorbis, 1);
        byte[] comment = "LYRICS=[00:01.00]FlacLine".getBytes(StandardCharsets.UTF_8);
        writeLe32(vorbis, comment.length);
        vorbis.write(comment);
        byte[] vorbisBytes = vorbis.toByteArray();
        flac.write(0x80 | 4); // last block, type=4 VORBIS_COMMENT
        writeBe24(flac, vorbisBytes.length);
        flac.write(vorbisBytes);
        assertEquals("[00:01.00]FlacLine", EmbeddedLyrics.extract(new ByteArrayInputStream(flac.toByteArray())));
    }

    @Test
    public void playlistCacheDeepCopyTrimMemoryAndFastAccessorsWork() throws Exception {
        String oldBase = AppDirs.base();
        String oldCache = AppDirs.cacheBase();
        try {
            Path root = temporary.newFolder("mpci-opt").toPath();
            AppDirs.setBase(root.toString());
            Playlist p = new Playlist();
            p.id = "qq:playlist:42";
            p.name = "Night Drive";
            p.artworkUrl = "https://img.example/cover.jpg";
            Song s = new Song();
            s.id = "qq:song:100";
            s.title = "Track A";
            p.songs.add(s);

            MediaPlaylistCacheIndex index = new MediaPlaylistCacheIndex();
            index.upsert(p);
            index.save();

            // Mutating original or returned copy must not leak into internal cache
            p.name = "Mutated";
            p.songs.get(0).title = "Mutated Track";
            assertEquals("Night Drive", index.displayName("qq:playlist:42"));
            assertEquals("https://img.example/cover.jpg", index.artworkUrl("qq:playlist:42"));
            Playlist copy = index.get("qq:playlist:42");
            assertEquals("Track A", copy.songs.get(0).title);
            copy.songs.get(0).title = "Mutated Copy";
            assertEquals("Track A", index.get("qq:playlist:42").songs.get(0).title);

            // Background trimMemory clears RAM and lazily reloads on next query
            index.trimMemory();
            assertEquals("Night Drive", index.displayName("qq:playlist:42"));
            assertEquals("Track A", index.get("qq:playlist:42").songs.get(0).title);

            // Deleting the backing file after trimMemory must clear memoryEvicted cleanly on load()
            index.trimMemory();
            Files.deleteIfExists(AppDirs.indexFile("playlists-v2.json"));
            assertEquals("", index.displayName("qq:playlist:42"));
            Playlist fresh = new Playlist();
            fresh.id = "qq:playlist:99";
            fresh.name = "Fresh After Missing File";
            index.upsert(fresh);
            assertEquals("Fresh After Missing File", index.displayName("qq:playlist:99"));

            // Corrupt backing file on disk after trimMemory must NOT be overwritten on subsequent upsert+save
            index.save();
            index.trimMemory();
            Path indexFile = AppDirs.indexFile("playlists-v2.json");
            String sentinel = "{corrupt-sentinel";
            Files.write(indexFile, sentinel.getBytes(StandardCharsets.UTF_8));
            Playlist extra = new Playlist();
            extra.id = "qq:playlist:101";
            extra.name = "Extra";
            index.upsert(extra);
            index.save();
            assertEquals("failed load must prevent destructive overwrite of playlists-v2.json",
                    sentinel, new String(Files.readAllBytes(indexFile), StandardCharsets.UTF_8));
        } finally {
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCache);
        }
    }

    @Test
    public void localPlaylistBulkAddAndStoreFastQueriesWork() throws Exception {
        String oldBase = AppDirs.base();
        String oldCache = AppDirs.cacheBase();
        try {
            Path root = temporary.newFolder("lp-opt").toPath();
            AppDirs.setBase(root.toString());
            LocalPlaylistStore store = new LocalPlaylistStore();
            store.load();
            assertTrue(store.save());
            assertFalse(store.isDirty());

            LocalPlaylist created = store.create("Bulk Test");
            assertTrue(store.isDirty());
            List<PlaylistTrack> batch = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                PlaylistTrack t = new PlaylistTrack();
                t.mediaId = "qq:song:" + i;
                t.title = String.format("Song %02d", 50 - i);
                t.artist = "Artist " + (i % 5);
                batch.add(t);
            }
            // Duplicates in batch should be deduplicated in O(N)
            batch.add(batch.get(0));
            LocalPlaylist loaded = store.get(created.id);
            int added = loaded.addAll(batch);
            assertEquals(50, added);
            assertEquals(50, loaded.tracks.size());

            // Sorting with precomputed CollationKeys produces deterministic order
            loaded.sortField = LocalPlaylist.SORT_TITLE;
            loaded.sortDescending = false;
            List<PlaylistTrack> sorted = loaded.sortedTracks();
            assertEquals(50, sorted.size());
            assertTrue(sorted.get(0).title.compareTo(sorted.get(49).title) < 0);

            assertTrue(store.save());
            assertFalse(store.isDirty());
            assertFalse(store.isSubscribed(created.id, "qq:playlist:missing"));
        } finally {
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCache);
        }
    }

    @Test
    public void diskCacheStemsAndThumb64BudgetIndependence() throws Exception {
        String oldBase = AppDirs.base();
        String oldCache = AppDirs.cacheBase();
        try {
            Path root = temporary.newFolder("dc-opt").toPath();
            AppDirs.setBase(root.toString());
            DiskCache cache = new DiskCache(1L); // small budget

            String mediaId = "qq:song:stem-test-1";
            File audioTarget = new File(cache.audioPath(mediaId));
            audioTarget.getParentFile().mkdirs();
            Files.write(audioTarget.toPath(), new byte[1024]);
            Set<String> stems = cache.cachedAudioStems();
            assertTrue(stems.contains(DiskCache.audioCacheStem(mediaId)));

            // Write a thumb64 file and ensure it survives tight main-cache eviction triggered by setMaxSizeMB
            String thumbPath = cache.thumb64Path("https://img.example/a.jpg");
            File thumbFile = new File(thumbPath);
            thumbFile.getParentFile().mkdirs();
            Files.write(thumbFile.toPath(), new byte[512]);
            cache.setMaxSizeMB(0L);
            assertTrue("thumb64 has its own count budget and must not be evicted by main byte cap",
                    thumbFile.exists());

            // Switching cache root via setBaseDir must clear and reload activelyCachedIds
            cache.markActivelyCached(mediaId);
            assertTrue(cache.isActivelyCached(mediaId));
            Path dirB = temporary.newFolder("dc-opt-b").toPath();
            cache.setBaseDir(dirB.toString());
            assertFalse("new cache dir must not inherit old activelyCachedIds", cache.isActivelyCached(mediaId));
            String otherId = "qq:song:stem-test-b";
            cache.markActivelyCached(otherId);
            assertTrue(cache.isActivelyCached(otherId));
            cache.setBaseDir(root.toString());
            assertTrue("reloading original cache dir restores its persisted activelyCachedIds",
                    cache.isActivelyCached(mediaId));
            assertFalse(cache.isActivelyCached(otherId));
        } finally {
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCache);
        }
    }

    @Test
    public void unicodeBreaksSpiRoutesAndDefaultIcu4jWorks() {
        UnicodeBreaks.Analysis analysis = UnicodeBreaks.analyze("你好世界 Hello\nWorld");
        assertTrue(analysis.graphemes.length > 5);
        List<Integer> words = new ArrayList<>();
        UnicodeBreaks.forEachWordBoundary("Hello, 世界!", (end, wordLike) -> {
            if (wordLike) words.add(end);
        });
        assertFalse(words.isEmpty());

        AtomicInteger customCalls = new AtomicInteger();
        UnicodeBreaks.Backend custom = new UnicodeBreaks.Backend() {
            @Override public UnicodeBreaks.Analysis analyze(String text) {
                customCalls.incrementAndGet();
                return new UnicodeBreaks.Analysis(new int[]{0, text.length()},
                        new boolean[text.length() + 1], new boolean[text.length() + 1],
                        new boolean[text.length() + 1]);
            }
            @Override public void forEachWordBoundary(String text, UnicodeBreaks.WordBoundaryConsumer c) {
                customCalls.incrementAndGet();
                c.accept(text.length(), true);
            }
        };
        try {
            UnicodeBreaks.install(custom);
            UnicodeBreaks.analyze("abc");
            UnicodeBreaks.forEachWordBoundary("abc", (e, w) -> { });
            assertEquals(2, customCalls.get());
        } finally {
            UnicodeBreaks.install(null);
        }
        // Restored default ICU4J backend works cleanly
        assertTrue(UnicodeBreaks.analyze("恢复默认").graphemes.length == 5);
    }

    @Test
    public void amllMeshGradientSharesTopologyAndReusesScreenPoints() {
        AMLLMeshGradient.Data first = AMLLMeshGradient.create();
        float[] p1 = first.points(800f, 600f);
        assertSame("same dimensions return cached array", p1, first.points(800f, 600f));
        float[] p2 = first.points(1280f, 720f);
        assertSame("resize reuses existing screenPoints buffer in-place", p1, p2);
        // Verify topology sharing across instances of identical grid size
        boolean foundSameGrid = false;
        for (int attempt = 0; attempt < 25; attempt++) {
            AMLLMeshGradient.Data other = AMLLMeshGradient.create();
            if (other.normalizedPoints.length == first.normalizedPoints.length) {
                assertSame("immutable textureCoordinates shared per grid size",
                        first.textureCoordinates, other.textureCoordinates);
                assertSame("immutable indices shared per grid size",
                        first.indices, other.indices);
                foundSameGrid = true;
                break;
            }
        }
        assertTrue("expected at least one matching preset grid size", foundSameGrid);
    }

    @Test
    public void libraryScannerMatchesCaseInsensitiveSidecars() throws Exception {
        String oldBase = AppDirs.base();
        String oldCache = AppDirs.cacheBase();
        try {
            Path appRoot = temporary.newFolder("scanner-app").toPath();
            AppDirs.setBase(appRoot.toString());
            Path musicDir = temporary.newFolder("scanner-music").toPath();
            Files.write(musicDir.resolve("TrackOne.MP3"), new byte[]{0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 0, 0});
            Files.write(musicDir.resolve("TrackOne.LRC"), "[00:01.00]Hello\n".getBytes(StandardCharsets.UTF_8));
            Files.write(musicDir.resolve("Cover.JPG"), new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});

            LibraryScanner scanner = new LibraryScanner(track -> { });
            List<Track> tracks = scanner.scan(musicDir.toString());
            assertEquals(1, tracks.size());
            Track t = tracks.get(0);
            assertNotNull("case-insensitive .LRC sidecar must be matched", t.lyricFilePath);
            assertTrue(t.lyricFilePath.endsWith("TrackOne.LRC"));
            assertNotNull("case-insensitive Cover.JPG sidecar must be matched", t.coverThumbPath);
        } finally {
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCache);
        }
    }

    @Test
    public void lyricParserPrefersWordTimedAssetWhenEnabled() {
        LyricsPayload payload = new LyricsPayload();
        LyricsPayload.Asset plain = new LyricsPayload.Asset();
        plain.role = "original";
        plain.format = "lrc";
        plain.text = "[00:01.00]Hello world\n";
        LyricsPayload.Asset yrc = new LyricsPayload.Asset();
        yrc.role = "original";
        yrc.format = "yrc";
        yrc.text = "[1000,1000](1000,500,0)Hel(1500,500,0)lo\n";
        payload.assets = Arrays.asList(plain, yrc);

        List<LyricLine> defaultParsed = LyricParser.fromPluginAssets(payload, false);
        assertFalse("default mode keeps first original asset", LyricParser.hasWordTiming(defaultParsed));

        List<LyricLine> preferred = LyricParser.fromPluginAssets(payload, true);
        assertTrue("preferWordTiming picks word-timed YRC asset over plain LRC", LyricParser.hasWordTiming(preferred));
        assertEquals("Hello", preferred.get(0).text());
    }

    @Test
    public void embeddedLyricsHandlesId3v2ExtendedHeaderAndUnsynchronisedUtf16() throws Exception {
        // 1. ID3v2.3 with extended header flag (0x40) + 10-byte extended header before USLT
        ByteArrayOutputStream usltPayload = new ByteArrayOutputStream();
        usltPayload.write(3); // UTF-8
        usltPayload.write(new byte[]{'e', 'n', 'g'});
        usltPayload.write(0); // empty descriptor
        usltPayload.write("[00:05.00]ExtHeaderLine".getBytes(StandardCharsets.UTF_8));
        byte[] usltBytes = usltPayload.toByteArray();

        ByteArrayOutputStream v23 = new ByteArrayOutputStream();
        int extBodyLen = 10;
        int v23BodySize = 4 + extBodyLen + 10 + usltBytes.length;
        v23.write(new byte[]{'I', 'D', '3', 3, 0, 0x40}); // flags = 0x40 (extended header)
        writeSynchsafe(v23, v23BodySize);
        writeBe32(v23, extBodyLen); // v2.3 extended header size excludes its 4-byte length field
        v23.write(new byte[extBodyLen]);
        v23.write(new byte[]{'U', 'S', 'L', 'T'});
        writeBe32(v23, usltBytes.length);
        v23.write(new byte[]{0, 0});
        v23.write(usltBytes);
        assertEquals("[00:05.00]ExtHeaderLine",
                EmbeddedLyrics.extract(new ByteArrayInputStream(v23.toByteArray())));

        // 2. ID3v2.4 with extended header (0x40, size includes 4 length bytes) + unsynced UTF-16 USLT
        ByteArrayOutputStream rawUtf16Uslt = new ByteArrayOutputStream();
        rawUtf16Uslt.write(1); // UTF-16 with BOM
        rawUtf16Uslt.write(new byte[]{'z', 'h', 'o'});
        rawUtf16Uslt.write(new byte[]{0, 0}); // 2-byte UTF-16 empty descriptor terminator
        rawUtf16Uslt.write(new byte[]{(byte) 0xFF, (byte) 0xFE}); // UTF-16LE BOM (contains 0xFF)
        rawUtf16Uslt.write("歌词测试".getBytes(StandardCharsets.UTF_16LE));
        // Apply unsynchronisation: insert 0x00 after every 0xFF
        ByteArrayOutputStream unsyncedUslt = new ByteArrayOutputStream();
        for (byte b : rawUtf16Uslt.toByteArray()) {
            unsyncedUslt.write(b);
            if ((b & 0xff) == 0xff) unsyncedUslt.write(0);
        }
        byte[] v24Uslt = unsyncedUslt.toByteArray();

        ByteArrayOutputStream v24 = new ByteArrayOutputStream();
        int v24ExtTotal = 10; // v2.4 synchsafe ext header size includes its 4-byte length field
        int v24BodySize = v24ExtTotal + 10 + v24Uslt.length;
        v24.write(new byte[]{'I', 'D', '3', 4, 0, 0x40});
        writeSynchsafe(v24, v24BodySize);
        writeSynchsafe(v24, v24ExtTotal);
        v24.write(new byte[v24ExtTotal - 4]);
        v24.write(new byte[]{'U', 'S', 'L', 'T'});
        writeSynchsafe(v24, v24Uslt.length);
        v24.write(new byte[]{0, 0x02}); // frame-level unsynchronisation flag
        v24.write(v24Uslt);
        assertEquals("歌词测试",
                EmbeddedLyrics.extract(new ByteArrayInputStream(v24.toByteArray())));
    }

    @Test
    public void sidecarAttachmentHandlesDuplicateAndNonMonotonicTimestamps() {
        // Main line + BG line share 1000ms, followed by 3000ms — previously wedged on line 0 forever.
        String yrc = "[1000,1000](1000,500,0)First(1000,500,0)（BG）\n"
                + "[3000,1000](3000,1000,0)Second\n";
        String trans = "[00:01.00]第一句\n[00:03.00]第二句\n";
        List<LyricLine> lines = LyricParser.fromNeteaseStrings(yrc, null, trans, null);
        assertEquals(3, lines.size());
        assertEquals("第一句", lines.get(0).translation);
        assertNull(lines.get(1).translation);
        assertEquals("第二句", lines.get(2).translation);

        // Non-monotonic TTML main + earlier-starting BG line followed by later main line
        String ttml = "<tt><body><div>"
                + "<p begin=\"3.0\" end=\"4.0\"><span begin=\"3.0\" end=\"4.0\">MainA</span>"
                + "<span ttm:role=\"x-bg\"><span begin=\"1.0\" end=\"2.0\">BgEarly</span></span></p>"
                + "<p begin=\"5.0\" end=\"6.0\"><span begin=\"5.0\" end=\"6.0\">MainB</span></p>"
                + "</div></body></tt>";
        LyricsPayload payload = new LyricsPayload();
        LyricsPayload.Asset orig = new LyricsPayload.Asset();
        orig.role = "original";
        orig.format = "ttml";
        orig.text = ttml;
        LyricsPayload.Asset tr = new LyricsPayload.Asset();
        tr.role = "translation";
        tr.format = "lrc";
        tr.text = "[00:03.00]翻译A\n[00:05.00]翻译B\n";
        payload.assets = Arrays.asList(orig, tr);
        List<LyricLine> ttmlLines = LyricParser.fromPluginAssets(payload);
        assertEquals("翻译A", ttmlLines.get(0).translation);
        assertEquals("翻译B", ttmlLines.get(2).translation);
    }

    @Test(timeout = 3_000)
    public void lyricParsersAreLinearAndResilientToOverflowTimestamps() {
        StringBuilder hugePlain = new StringBuilder(100_000);
        for (int i = 0; i < 100_000; i++) hugePlain.append('a');
        assertFalse(WordTimeLrcParser.looksLikeWordTimeLrc(hugePlain.toString()));
        assertTrue(WordTimeLrcParser.parse(hugePlain.toString()).isEmpty());

        assertTrue(WordTimeLrcParser.looksLikeWordTimeLrc("[00:01.00]朝[00:01.50]花[00:02.00]"));
        List<LyricLine> wordTime = WordTimeLrcParser.parse(
                "[00:01.00]朝[00:01.50]花[00:02.00]\n[999999999999999999999:00]bad[00:03.00]");
        assertEquals(1, wordTime.size());
        assertEquals("朝花", wordTime.get(0).text());

        // Overflow digits in YRC / QRC / LYS / ESLRC must never throw NumberFormatException
        assertEquals(0, YrcParser.parse("[1,1](99999999999999999999,1,0)x").size());
        assertEquals(0, QrcParser.parse("[1,1]x(99999999999999999999,1)").size());
        assertEquals(0, LysParser.parse("[99999999999999999999]x(99999999999999999999,1)").size());
        assertEquals(0, EsLrcParser.parse("[99999999999999999999:00]x[00:01.00]").size());
    }

    @Test
    public void ttmlParserHardensXmlParseClockAndSidecarOnlyParagraphs() {
        assertEquals(0L, TtmlParser.parseClock(":"));
        assertEquals(0L, TtmlParser.parseClock("::"));
        assertEquals(0L, TtmlParser.parseClock("NaN"));
        assertEquals(83_456L, TtmlParser.parseClock("1:23.456"));
        assertEquals(3_683_456L, TtmlParser.parseClock("1:01:23.456"));

        String xxe = "<!DOCTYPE tt [<!ENTITY secret \"leaked\">]>"
                + "<tt><body><div><p begin=\"1\" end=\"2\">&secret;</p></div></body></tt>";
        List<LyricLine> xxeLines = TtmlParser.parse(xxe);
        for (LyricLine line : xxeLines) {
            assertFalse("DOCTYPE entity must never expand", line.text().contains("leaked"));
        }

        String bgOnly = "<tt><body><div><p begin=\"1\" end=\"5\">"
                + "<span ttm:role=\"x-bg\"><span begin=\"1\" end=\"2\">Echo</span></span>"
                + "</p></div></body></tt>";
        List<LyricLine> bgOnlyLines = TtmlParser.parse(bgOnly);
        assertEquals("bg-only <p> must not synthesize a duplicate main line", 1, bgOnlyLines.size());
        assertEquals(LyricLine.VocalChannel.BACKGROUND, bgOnlyLines.get(0).vocalChannel);
        assertEquals("Echo", bgOnlyLines.get(0).text());
    }

    @Test
    public void libraryCacheDeduplicatesIdenticalEmbeddedCovers() throws Exception {
        String oldBase = AppDirs.base();
        String oldCache = AppDirs.cacheBase();
        try {
            Path root = temporary.newFolder("libcache-dedup").toPath();
            AppDirs.setBase(root.toString());
            LibraryCache cache = new LibraryCache();
            byte[] cover = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
            Track t1 = new Track();
            Track t2 = new Track();
            cache.writeCovers(t1, "/music/album/01.mp3", cover);
            cache.writeCovers(t2, "/music/album/02.mp3", cover);
            assertNotNull(t1.coverLocalPath);
            assertEquals("identical covers should share one content-addressed file",
                    t1.coverLocalPath, t2.coverLocalPath);
            assertEquals(t1.coverThumbPath, t2.coverThumbPath);
        } finally {
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCache);
        }
    }

    @Test
    public void listeningStatsStorePreservesCorruptFileAndBoundsDurationEntries() throws Exception {
        Path corrupt = temporary.newFile("corrupt-stats.json").toPath();
        Files.write(corrupt, "{not valid json".getBytes(StandardCharsets.UTF_8));
        ListeningStatsStore corruptStore = new ListeningStatsStore(corrupt, Runnable::run);
        corruptStore.load().join();
        Track sample = new Track();
        sample.source = Track.Source.PLUGIN;
        sample.mediaId = "qq:song:1";
        sample.title = "Song";
        corruptStore.recordPlay(sample);
        corruptStore.pendingWrites().join();
        assertEquals("failed load must not overwrite existing disk file",
                "{not valid json", new String(Files.readAllBytes(corrupt), StandardCharsets.UTF_8));

        Path bounded = temporary.newFile("bounded-stats.json").toPath();
        Files.deleteIfExists(bounded);
        ListeningStatsStore boundedStore = new ListeningStatsStore(bounded, Runnable::run);
        boundedStore.load().join();
        for (int i = 0; i < ListeningStatsStore.MAX_ENTRIES + 5; i++) {
            Track t = new Track();
            t.source = Track.Source.PLUGIN;
            t.mediaId = "qq:song:" + i;
            t.title = "Track " + i;
            boundedStore.recordListenedDuration(t, 10_000L);
        }
        ListeningStatsStore.Summary summary = boundedStore
                .computeSummaryAsync(java.util.Collections.emptyList(), id -> id).join();
        assertEquals(ListeningStatsStore.MAX_ENTRIES, summary.uniqueTracks);
    }

    @Test
    public void wave3LyricParserTtmlLrcWordTimeAndTupleParsersHandleEdgeCases() {
        // 1. Extra translation asset must not fall through into originals when preferWordTiming = true
        LyricsPayload extraSidecars = new LyricsPayload();
        LyricsPayload.Asset orig = new LyricsPayload.Asset();
        orig.role = "original";
        orig.format = "lrc";
        orig.text = "[00:01.00]Original Line\n";
        LyricsPayload.Asset tr1 = new LyricsPayload.Asset();
        tr1.role = "translation";
        tr1.format = "lrc";
        tr1.text = "[00:01.00]翻译一\n";
        LyricsPayload.Asset tr2 = new LyricsPayload.Asset();
        tr2.role = "translation";
        tr2.format = "yrc";
        tr2.text = "[1000,1000](1000,500,0)多余翻译\n";
        extraSidecars.assets = Arrays.asList(orig, tr1, tr2);
        List<LyricLine> chosen = LyricParser.fromPluginAssets(extraSidecars, true);
        assertEquals("Original Line", chosen.get(0).text());
        assertEquals("翻译一", chosen.get(0).translation);

        // 2. Non-empty unparseable yrc falls back to lrc, and blank sidecar lines do not wipe translation
        String emptyYrc = "{\"t\":0,\"c\":[{\"tx\":\"作词\"}]}\n";
        List<LyricLine> fallback = LyricParser.fromNeteaseStrings(
                emptyYrc, "[00:01.00]First\n[00:05.00]Second\n", "[00:01.00]第一句\n[00:01.50]\n", null);
        assertEquals(2, fallback.size());
        assertEquals("First", fallback.get(0).text());
        assertEquals("第一句", fallback.get(0).translation);

        // 3. TTML line-level <p> preserves end timestamp, separates <translations> from <transliterations>,
        //    and handles line-level & parenthesized word-timed x-bg spans
        String appleTtml = "<tt xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\">"
                + "<head><metadata><iTunesMetadata>"
                + "<translations><translation><text for=\"L1\">翻译行</text></translation></translations>"
                + "<transliterations><transliteration><text for=\"L1\">honyaku</text></transliteration></transliterations>"
                + "</iTunesMetadata></metadata></head>"
                + "<body><div>"
                + "<p begin=\"10.000\" end=\"15.000\" itunes:key=\"L1\">Hello world"
                + "<span ttm:role=\"x-bg\">(bg echo)</span></p>"
                + "<p begin=\"16.000\" end=\"19.000\"><span begin=\"16.000\" end=\"17.000\">Main</span>"
                + "<span ttm:role=\"x-bg\">(<span begin=\"17.000\" end=\"18.000\">adlib</span>)</span></p>"
                + "</div></body></tt>";
        List<LyricLine> ttmlLines = TtmlParser.parse(appleTtml);
        assertEquals(4, ttmlLines.size());
        assertEquals("Hello world", ttmlLines.get(0).text());
        assertEquals(10_000L, ttmlLines.get(0).startMs());
        assertEquals(15_000L, ttmlLines.get(0).endMs());
        assertEquals("翻译行", ttmlLines.get(0).translation);
        assertEquals("honyaku", ttmlLines.get(0).romaji);
        assertEquals("bg echo", ttmlLines.get(1).text());
        assertEquals("adlib", ttmlLines.get(3).text());

        // 4. LRC preserves literal <...> in plain lines & does not overshoot next line on unclosed final syllable
        List<LyricLine> lrcLines = LrcParser.parse(
                "[00:01.00]<Love> & <3\n"
                + "[00:02.00]<00:02.00>A<00:02.10>B\n"
                + "[00:02.30]Next\n");
        assertEquals(3, lrcLines.size());
        assertEquals("<Love> & <3", lrcLines.get(0).text());
        assertEquals(200L, lrcLines.get(1).syllables.get(1).durationMs);

        // 5. WordTimeLrcParser flushes trailing text and avoids misclassifying plain LRC with one inline tag
        assertFalse(WordTimeLrcParser.looksLikeWordTimeLrc("[00:01.00]Plain chorus [00:01.50]\n[00:05.00]Second"));
        List<LyricLine> wtTrailing = WordTimeLrcParser.parse("[00:01.00]Hel[00:01.40]lo\n[00:02.00]World\n");
        assertEquals("Hello", wtTrailing.get(0).text());
        assertEquals("World", wtTrailing.get(1).text());

        // 6. YRC / QRC / LYS preserve ASCII parentheses and keep BG attached across sort
        List<LyricLine> yrcParens = YrcParser.parse(
                "[2000,1000](2000,400,0)Lead (2400,600,0)(yeah)(1500,500,0)（EarlyBG）\n"
                + "[3000,1000](3000,500,0)NextMain\n");
        assertEquals(3, yrcParens.size());
        assertEquals("Lead (yeah)", yrcParens.get(0).text());
        assertEquals(LyricLine.VocalChannel.BACKGROUND, yrcParens.get(1).vocalChannel);
        assertEquals("EarlyBG", yrcParens.get(1).text());
        assertEquals("NextMain", yrcParens.get(2).text());

        List<LyricLine> qrcParens = QrcParser.parse("[1000,1000]Don't (stop)(1000,500) now(1500,500)");
        assertEquals("Don't (stop) now", qrcParens.get(0).text());

        List<LyricLine> lysParens = LysParser.parse(
                "[1]Don't (stop)(2000,500)\n[2](echo)(1500,400)\n[1]Next(3000,500)\n");
        assertEquals(3, lysParens.size());
        assertEquals("Don't (stop)", lysParens.get(0).text());
        assertEquals(LyricLine.VocalChannel.BACKGROUND, lysParens.get(1).vocalChannel);
        assertEquals("(echo)", lysParens.get(1).text());
    }

    private static void writeSynchsafe(ByteArrayOutputStream out, int v) {
        out.write((v >>> 21) & 0x7F);
        out.write((v >>> 14) & 0x7F);
        out.write((v >>> 7) & 0x7F);
        out.write(v & 0x7F);
    }

    private static void writeBe32(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeBe24(ByteArrayOutputStream out, int v) {
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeLe32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }
}
