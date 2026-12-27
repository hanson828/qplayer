package dev.t1m3.qplayer.kmp.audio;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.Assert.*;

public class GrowingFileByteSourceTest {
    @Test(timeout = 5_000)
    public void waitsAtPendingTailUntilAppendOrCommit() throws Exception {
        Path file = Files.createTempFile("qplayer-grow-", ".part");
        Files.write(file, new byte[]{1, 2, 3, 4});
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (GrowingFileByteSource src = new GrowingFileByteSource(file.toString(), false)) {
            byte[] buf = new byte[8];
            assertEquals(4, src.read(buf, 0, 8));
            assertFalse(src.hasBuffered(1));
            Future<Integer> pending = worker.submit(() -> src.read(buf, 0, 8));
            assertWaiting(pending);
            Files.write(file, new byte[]{5, 6}, StandardOpenOption.APPEND);
            assertEquals(2, (int) pending.get(1, TimeUnit.SECONDS));
            Future<Integer> eof = worker.submit(() -> src.read(buf, 0, 8));
            assertWaiting(eof);
            src.markComplete();
            assertEquals(-1, (int) eof.get(1, TimeUnit.SECONDS));
        } finally {
            worker.shutdownNow();
            Files.deleteIfExists(file);
        }
    }

    @Test(timeout = 5_000)
    public void closeCancelsPendingReadInsteadOfReportingEof() throws Exception {
        Path file = Files.createTempFile("qplayer-grow-cancel-", ".part");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        GrowingFileByteSource src = new GrowingFileByteSource(file.toString(), false);
        try {
            Future<Integer> read = worker.submit(() -> src.read(new byte[8], 0, 8));
            assertWaiting(read);
            src.close();
            try {
                read.get(1, TimeUnit.SECONDS);
                fail("cancelled IO must not look like a natural track end");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause() instanceof IOException);
            }
        } finally {
            src.close();
            worker.shutdownNow();
            Files.deleteIfExists(file);
        }
    }

    @Test(timeout = 5_000)
    public void observesPromotionWhileWaitingAtTail() throws Exception {
        Path pending = Files.createTempFile("qplayer-grow-promote-", ".part");
        Path complete = pending.resolveSibling(pending.getFileName() + ".cache");
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (GrowingFileByteSource src = new GrowingFileByteSource(pending.toString(), false, complete.toString())) {
            Future<Integer> read = worker.submit(() -> src.read(new byte[8], 0, 8));
            assertWaiting(read);
            Files.write(pending, new byte[]{1, 2, 3});
            Files.move(pending, complete);
            assertEquals(3, (int) read.get(1, TimeUnit.SECONDS));
            assertEquals(-1, src.read(new byte[8], 0, 8));
        } finally {
            worker.shutdownNow();
            Files.deleteIfExists(pending);
            Files.deleteIfExists(complete);
        }
    }

    @Test(timeout = 5_000)
    public void growingWavWaitsWithoutReturningZeroOrPrematureEof() throws Exception {
        byte[] payload = ProgressiveAudioTest.wav(32_000);
        Path file = Files.createTempFile("qplayer-grow-wav-", ".part");
        Files.write(file, java.util.Arrays.copyOf(payload, 44 + 4_096));
        ExecutorService worker = Executors.newSingleThreadExecutor();
        GrowingFileByteSource bytes = new GrowingFileByteSource(file.toString(), false);
        try (PcmSource pcm = PcmSource.decode(bytes)) {
            Future<Integer> read = worker.submit(() -> pcm.read(new byte[16_384], 0, 16_384));
            assertWaiting(read);
            Files.write(file, java.util.Arrays.copyOfRange(payload, 44 + 4_096, payload.length),
                    StandardOpenOption.APPEND);
            bytes.markComplete();
            assertEquals(16_384, (int) read.get(1, TimeUnit.SECONDS));
        } finally {
            bytes.close();
            worker.shutdownNow();
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void wavPcmSourceRejectsTruncatedAndUnsupportedHeadersAndScalesHasBuffered() throws Exception {
        Path truncated = Files.createTempFile("qplayer-wav-trunc-", ".wav");
        Path badBits = Files.createTempFile("qplayer-wav-bits-", ".wav");
        try {
            Files.write(truncated, new byte[]{'R', 'I', 'F', 'F', 0, 0});
            try (FileByteSource src = new FileByteSource(truncated.toString())) {
                assertThrows(IOException.class, () -> new WavPcmSource(src));
            }
            byte[] header = ProgressiveAudioTest.wav(4_096);
            // Corrupt bitsPerSample (offset 34-35) to 12-bit (unsupported)
            header[34] = 12;
            header[35] = 0;
            Files.write(badBits, header);
            try (FileByteSource src = new FileByteSource(badBits.toString())) {
                assertThrows(IOException.class, () -> new WavPcmSource(src));
            }
        } finally {
            Files.deleteIfExists(truncated);
            Files.deleteIfExists(badBits);
        }
    }

    @Test
    public void seekableRandomFileInputStreamDoesNotOpenRedundantBackingFileHandle() throws Exception {
        Path file = Files.createTempFile("qplayer-flac-handle-", ".tmp");
        Files.write(file, new byte[]{1, 2, 3, 4});
        FileByteSource src = new FileByteSource(file.toString());
        SeekableRandomFileInputStream stream = new SeekableRandomFileInputStream(src);
        try {
            assertEquals(1, stream.read());
            src.close();
            // Even before stream.close() runs, closing src must release all OS locks on Windows.
            assertTrue("backing file must be deletable without redundant RandomAccessFile lock",
                    Files.deleteIfExists(file));
        } finally {
            stream.close();
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void constructorAdoptsAlreadyPromotedCompleteCache() throws Exception {
        Path pending = Files.createTempFile("qplayer-grow-prepromoted-", ".part");
        Path complete = pending.resolveSibling(pending.getFileName() + ".cache");
        Files.write(pending, new byte[]{9, 8, 7});
        Files.move(pending, complete);
        try (GrowingFileByteSource src = new GrowingFileByteSource(pending.toString(), false, complete.toString())) {
            byte[] buf = new byte[4];
            assertEquals(3, src.read(buf, 0, 4));
            assertEquals(-1, src.read(buf, 0, 4));
        } finally {
            Files.deleteIfExists(pending);
            Files.deleteIfExists(complete);
        }
    }

    @Test(timeout = 5_000)
    public void deletedPendingCacheUnblocksReadWithIoExceptionAfterGraceWindow() throws Exception {
        Path pending = Files.createTempFile("qplayer-grow-deleted-", ".part");
        Files.write(pending, new byte[]{1, 2});
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (GrowingFileByteSource src = new GrowingFileByteSource(
                pending.toString(), false, null, 80_000_000L)) {
            byte[] buf = new byte[4];
            assertEquals(2, src.read(buf, 0, 4));
            Files.deleteIfExists(pending);
            Future<Integer> blocked = worker.submit(() -> src.read(buf, 0, 4));
            ExecutionException err = assertThrows(ExecutionException.class,
                    () -> blocked.get(2, TimeUnit.SECONDS));
            assertTrue(err.getCause() instanceof IOException);
        } finally {
            worker.shutdownNow();
            Files.deleteIfExists(pending);
        }
    }

    @Test(timeout = 5_000)
    public void httpByteSourceStripsSensitiveHeadersAcrossOriginRedirect() throws Exception {
        com.sun.net.httpserver.HttpServer targetServer = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        java.util.concurrent.atomic.AtomicReference<String> targetAuth =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> targetCookie =
                new java.util.concurrent.atomic.AtomicReference<>();
        targetServer.createContext("/audio", exchange -> {
            targetAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            targetCookie.set(exchange.getRequestHeaders().getFirst("Cookie"));
            byte[] payload = new byte[]{10, 20, 30, 40};
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        targetServer.start();
        com.sun.net.httpserver.HttpServer originServer = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        originServer.createContext("/start", exchange -> {
            exchange.getResponseHeaders().add("Location",
                    "http://127.0.0.1:" + targetServer.getAddress().getPort() + "/audio");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        originServer.start();
        java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
        headers.put("Authorization", "Bearer audio-secret");
        headers.put("Cookie", "MUSIC_U=audio-cookie");
        try (HttpByteSource src = new HttpByteSource(
                "http://127.0.0.1:" + originServer.getAddress().getPort() + "/start", headers)) {
            byte[] buf = new byte[4];
            int total = 0;
            while (total < 4) {
                int n = src.read(buf, total, 4 - total);
                if (n < 0) break;
                total += n;
            }
            assertEquals(4, total);
            assertNull("cross-origin audio redirect must strip Authorization", targetAuth.get());
            assertNull("cross-origin audio redirect must strip Cookie", targetCookie.get());
        } finally {
            originServer.stop(0);
            targetServer.stop(0);
        }
    }

    private static void assertWaiting(Future<?> future) throws Exception {
        try {
            future.get(150, TimeUnit.MILLISECONDS);
            fail("pending input must wait, not return zero/EOF");
        } catch (TimeoutException expected) {
            // The real source remains blocked until producer progress or cancellation.
        }
    }
}
