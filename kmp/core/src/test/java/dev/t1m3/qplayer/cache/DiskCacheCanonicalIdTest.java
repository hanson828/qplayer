package dev.t1m3.qplayer.cache;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DiskCacheCanonicalIdTest {
    @Test public void canonicalIdsUseBoundedSafeNames() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-id-");
        DiskCache cache = new DiskCache(0);
        cache.setBaseDir(root.toString());
        String path = cache.audioPath("provider:song:a%2Fb%3Ac");
        String name = java.nio.file.Paths.get(path).getFileName().toString();
        assertTrue(name.matches("v2-[a-f0-9]{64}\\.cache"));
        assertFalse(name.contains("%"));
        assertTrue(cache.audioPendingPath("provider:song:a%2Fb%3Ac").endsWith(".cache.pending"));
    }

    @Test public void legacyNumericAudioMovesOnlyAfterCanonicalLookup() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-migration-");
        DiskCache cache = new DiskCache(0);
        cache.setBaseDir(root.toString());
        Path legacy = java.nio.file.Paths.get(cache.audioPath(123L));
        Files.createDirectories(legacy.getParent());
        Files.write(legacy, new byte[]{1, 2, 3});

        String migrated = cache.getAudio("netease:song:123");
        assertEquals(3L, Files.size(java.nio.file.Paths.get(migrated)));
        assertFalse(Files.exists(legacy));
        assertTrue(migrated.endsWith(".cache"));
    }

    /**
     * Reproduces the mid-playback auto-skip: {@link DiskCache#getAudio} bumps a
     * file's mtime on every read, the audio eviction policy evicts the NEWEST
     * unprotected file first, and nothing used to stop those two facts from
     * combining to delete the very file a still-open MediaPlayer was reading
     * from. setCurrentlyPlaying must keep it out of eviction regardless of how
     * recently it was touched.
     */
    @Test public void currentlyPlayingAudioSurvivesEvictionEvenWhenNewest() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-protect-");
        DiskCache cache = new DiskCache(0);
        cache.setBaseDir(root.toString());
        byte[] payload = new byte[2 * 1024 * 1024]; // 2MB — three of these force eviction under a 3MB cap

        long now = System.currentTimeMillis();
        writeAudioFile(cache, 1L, payload, now - 30_000);
        writeAudioFile(cache, 2L, payload, now - 20_000);
        writeAudioFile(cache, 3L, payload, now - 10_000);

        // Playing song 2: a real play touches it (mtime -> now, the newest file
        // in the directory) and marks it protected.
        cache.getAudio(2L);
        cache.setCurrentlyPlaying(2L);

        // 3MB cap over 6MB of files forces evicting both unprotected ones even
        // though song 2 — being protected — is skipped despite being newest.
        cache.setMaxSizeMB(3);

        assertTrue("the currently-playing song must survive", cache.hasAudio(2L));
        assertEquals(payload.length, Files.size(java.nio.file.Paths.get(cache.audioPath(2L))));
        assertFalse("an older, unprotected song must be evicted first", cache.hasAudio(1L));
        assertFalse("a newer, unprotected song is still evicted before the"
                + " protected one, matching the newest-first policy", cache.hasAudio(3L));
    }

    @Test public void activeWriterSurvivesEvictionAndPromotionBeforeManualPin() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-writer-");
        DiskCache cache = new DiskCache(0);
        cache.setBaseDir(root.toString());
        String mediaId = "source:song:pending";
        Path target = java.nio.file.Paths.get(cache.audioPath(mediaId));
        Path pending = java.nio.file.Paths.get(cache.audioPendingPath(mediaId));
        Files.createDirectories(target.getParent());
        try (DiskCache.WriteLease lease = cache.beginExternalWrite(target.toString())) {
            Files.write(pending, new byte[2 * 1024 * 1024]);
            cache.setMaxSizeMB(1);
            assertTrue(Files.exists(pending));
            Files.move(pending, target);
            cache.setMaxSizeMB(1);
            assertTrue("promotion is still owned until the writer completes", Files.exists(target));
            cache.markActivelyCached(mediaId);
        }
        assertTrue("manual pin must precede lease eviction", Files.exists(target));
    }

    @Test public void pendingIsNotAnEvictionEntryEvenAfterWriterStops() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-staging-");
        DiskCache cache = new DiskCache(0);
        cache.setBaseDir(root.toString());
        cache.setCurrentlyPlaying("source:song:playing");
        Path pending = java.nio.file.Paths.get(cache.audioPendingPath("source:song:playing"));
        Files.createDirectories(pending.getParent());
        Files.write(pending, new byte[2 * 1024 * 1024]);
        cache.setMaxSizeMB(1);
        assertTrue("uncommitted data must not become an eviction candidate", Files.exists(pending));
    }

    @Test public void clearDoesNotDeleteAnOwnedWriterAndUnpinnedCommitCanBeEvicted() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-clear-writer-");
        DiskCache cache = new DiskCache(1);
        cache.setBaseDir(root.toString());
        Path target = java.nio.file.Paths.get(cache.audioPath("source:song:unpinned"));
        Path pending = java.nio.file.Paths.get(cache.audioPendingPath("source:song:unpinned"));
        Files.createDirectories(pending.getParent());
        try (DiskCache.WriteLease lease = cache.beginExternalWrite(target.toString())) {
            Files.write(pending, new byte[2 * 1024 * 1024]);
            cache.clearAll();
            assertTrue(Files.exists(pending));
            Files.move(pending, target);
        }
        assertFalse("once committed and released normal policy applies", Files.exists(target));
    }

    @Test public void clearAllAndClearAudioDropActivelyCachedMarkersFromMemoryAndDisk() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-clear-active-");
        DiskCache cache = new DiskCache(0);
        cache.setBaseDir(root.toString());

        String mediaId = "qq:song:active-1";
        Path audioA = java.nio.file.Paths.get(cache.audioPath(mediaId));
        Path audioB = java.nio.file.Paths.get(cache.audioPath(999L));
        Files.createDirectories(audioA.getParent());
        Files.write(audioA, new byte[]{1, 2, 3, 4});
        Files.write(audioB, new byte[]{5, 6, 7, 8});
        cache.markActivelyCached(mediaId);
        cache.markActivelyCached(999L);
        assertTrue(cache.isActivelyCached(mediaId));
        assertTrue(cache.isActivelyCached(999L));

        // Clearing IMAGE must not drop AUDIO active-cache pins.
        cache.clearType(DiskCache.IMAGE);
        assertTrue(cache.isActivelyCached(mediaId));
        assertTrue(cache.isActivelyCached(999L));

        // Clearing AUDIO drops both in-memory and persisted pins.
        cache.clearType(DiskCache.AUDIO);
        assertFalse(cache.isActivelyCached(mediaId));
        assertFalse(cache.isActivelyCached(999L));
        DiskCache reloadedAfterAudioClear = new DiskCache(0);
        reloadedAfterAudioClear.setBaseDir(root.toString());
        reloadedAfterAudioClear.loadActivelyCached();
        assertFalse(reloadedAfterAudioClear.isActivelyCached(mediaId));
        assertFalse(reloadedAfterAudioClear.isActivelyCached(999L));

        // clearAll also drops pins and deletes nested subdirectories.
        Files.createDirectories(audioA.getParent());
        Files.write(audioA, new byte[]{1, 2});
        cache.markActivelyCached(mediaId);
        Path nestedDir = java.nio.file.Paths.get(cache.baseDir(), DiskCache.IMAGE, "nested", "deep");
        Files.createDirectories(nestedDir);
        Path nestedFile = nestedDir.resolve("orphan.tmp");
        Files.write(nestedFile, new byte[]{9});

        cache.clearAll();
        assertFalse(cache.isActivelyCached(mediaId));
        assertFalse("nested file inside cache subdir must be removed", Files.exists(nestedFile));
        assertFalse("nested cache subdir must be removed", Files.exists(nestedDir));
        DiskCache reloadedAfterClearAll = new DiskCache(0);
        reloadedAfterClearAll.setBaseDir(root.toString());
        reloadedAfterClearAll.loadActivelyCached();
        assertFalse(reloadedAfterClearAll.isActivelyCached(mediaId));
    }

    @Test public void downloadToFileRejectsTruncatedAndHttpErrorResponses() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-download-integrity-");
        DiskCache cache = new DiskCache(10);
        cache.setBaseDir(root.toString());

        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            Thread accept = new Thread(() -> {
                for (int i = 0; i < 4; i++) {
                    try (Socket s = server.accept()) {
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                        String line = reader.readLine();
                        if (line == null) continue;
                        String path = line.split(" ")[1];
                        while ((line = reader.readLine()) != null && !line.isEmpty()) { }
                        OutputStream out = s.getOutputStream();
                        if ("/truncated.img".equals(path)) {
                            String hdr = "HTTP/1.1 200 OK\r\nContent-Length: 2048\r\nConnection: close\r\n\r\n";
                            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                            out.write(new byte[100]);
                            out.flush();
                        } else if ("/error.img".equals(path)) {
                            String hdr = "HTTP/1.1 500 Internal Server Error\r\nContent-Length: 4\r\nConnection: close\r\n\r\nfail";
                            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        } else if ("/empty.img".equals(path)) {
                            String hdr = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        } else {
                            byte[] ok = "0123456789ABCDEF".getBytes(StandardCharsets.US_ASCII);
                            String hdr = "HTTP/1.1 200 OK\r\nContent-Length: " + ok.length + "\r\nConnection: close\r\n\r\n";
                            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                            out.write(ok);
                            out.flush();
                        }
                    } catch (Exception ignored) {
                        break;
                    }
                }
            }, "diskcache-test-http");
            accept.setDaemon(true);
            accept.start();

            String base = "http://127.0.0.1:" + server.getLocalPort();
            String truncatedUrl = base + "/truncated.img";
            String errorUrl = base + "/error.img";
            String emptyUrl = base + "/empty.img";
            String okUrl = base + "/ok.img";

            cache.cacheImage(truncatedUrl);
            assertFalse("truncated download must not be promoted", cache.hasImage(truncatedUrl));
            assertFalse("pending file must be cleaned on truncation",
                    Files.exists(java.nio.file.Paths.get(cache.imagePath(truncatedUrl) + ".pending")));

            cache.cacheImage(errorUrl);
            assertFalse("HTTP 500 response must not be cached", cache.hasImage(errorUrl));

            cache.cacheImage(emptyUrl);
            assertFalse("empty 200 response must not be cached", cache.hasImage(emptyUrl));

            cache.cacheImage(okUrl);
            assertTrue("complete download must be cached", cache.hasImage(okUrl));
            assertEquals(16L, Files.size(java.nio.file.Paths.get(cache.imagePath(okUrl))));
        }
    }

    @Test public void trackedBudgetSkipsRedundantEvictionScansUnderCap() throws Exception {
        Path root = Files.createTempDirectory("qplayer-cache-tracked-budget-");
        DiskCache cache = new DiskCache(10); // 10 MB budget
        cache.setBaseDir(root.toString());

        // Write 15 small committed images through WriteLease: only the initial cold write
        // needs a directory scan; subsequent writes under the 10 MB budget must stay O(1).
        byte[] small = new byte[4096];
        for (int i = 0; i < 15; i++) {
            String path = cache.imagePath("https://cdn.example/img-" + i + ".jpg");
            Path target = java.nio.file.Paths.get(path);
            Files.createDirectories(target.getParent());
            try (DiskCache.WriteLease lease = cache.beginExternalWrite(path)) {
                Files.write(target, small);
            }
        }
        assertEquals("expected only 1 cold-start eviction scan for 15 under-cap writes",
                1, cache.evictScanCountForTest());

        // Thumb64 writes must never trigger main-budget eviction scans.
        for (int i = 0; i < 5; i++) {
            String thumb = cache.thumb64Path("https://cdn.example/t-" + i + ".jpg");
            Path target = java.nio.file.Paths.get(thumb);
            Files.createDirectories(target.getParent());
            try (DiskCache.WriteLease lease = cache.beginExternalWrite(thumb)) {
                Files.write(target, small);
            }
        }
        assertEquals("thumb64 writes must not trigger main-budget eviction scans",
                1, cache.evictScanCountForTest());

        // Exceeding the 10 MB cap must immediately trigger an eviction scan and reclaim space.
        byte[] large = new byte[6 * 1024 * 1024];
        for (int i = 0; i < 2; i++) {
            String path = cache.imagePath("https://cdn.example/big-" + i + ".jpg");
            Path target = java.nio.file.Paths.get(path);
            try (DiskCache.WriteLease lease = cache.beginExternalWrite(path)) {
                Files.write(target, large);
            }
        }
        assertTrue("crossing budget must trigger eviction scan", cache.evictScanCountForTest() >= 2);
        assertTrue("total main cache size must be brought back within cap",
                cache.totalSize() <= 10L * 1024L * 1024L + 5L * 4096L);
    }

    private static void writeAudioFile(DiskCache cache, long neteaseId, byte[] payload,
                                       long lastModifiedMs) throws Exception {
        Path path = java.nio.file.Paths.get(cache.audioPath(neteaseId));
        Files.createDirectories(path.getParent());
        Files.write(path, payload);
        path.toFile().setLastModified(lastModifiedMs);
    }
}
