package dev.t1m3.qplayer.bridge;

import dev.t1m3.qplayer.audio.AudioBackend;
import dev.t1m3.qplayer.media.Playlist;
import dev.t1m3.qplayer.model.Track;
import dev.t1m3.qplayer.netease.NeteaseClient;
import dev.t1m3.qplayer.store.AppDirs;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public final class PlayerControllerQueueToolsTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void deduplicatesQueuePreservingActiveSlotAndSavesLocalPlaylist() throws Exception {
        String oldBase = AppDirs.base();
        String oldCacheBase = AppDirs.cacheBase();
        PlayerController controller = null;
        try {
            Path base = temporaryFolder.newFolder("queue-tools").toPath();
            AppDirs.setBase(base.toString());
            AppDirs.setCacheBase(base.resolve("cache").toString());

            // Queue: [A(0), B(1), A(2, active!), C(3), B(4)] -> after dedup: [B(0), A(1, active!), C(2)]
            Track a1 = mediaTrack("netease:song:1", "Song A");
            Track b1 = mediaTrack("netease:song:2", "Song B");
            Track a2 = mediaTrack("netease:song:1", "Song A");
            Track c1 = mediaTrack("netease:song:3", "Song C");
            Track b2 = mediaTrack("netease:song:2", "Song B");
            QueuePersistence pre = new QueuePersistence(AppDirs.stateFile("queue.json"), Runnable::run);
            pre.save(new QueuePersistence.Snapshot(Arrays.asList(a1, b1, a2, c1, b2), 2, 0L, 0)).join();

            PlayerController active = new PlayerController(new SilentAudioBackend(), track -> { }, NeteaseClient.INSTANCE);
            controller = active;
            active.pump();

            assertEquals(5, active.queueTracks.peek().size());
            assertEquals(2, active.index.peek().intValue());

            active.deduplicateQueue();
            active.pump();

            List<Track> after = active.queueTracks.peek();
            assertEquals(3, after.size());
            assertEquals("netease:song:2", after.get(0).canonicalId());
            assertEquals("netease:song:1", after.get(1).canonicalId());
            assertEquals("netease:song:3", after.get(2).canonicalId());
            assertEquals(1, active.index.peek().intValue());

            // Save queue as a local playlist and verify persisted tracks
            active.saveQueueAsLocalPlaylist("My Deduped Mix");
            active.pump();

            List<Playlist> playlists = active.localPlaylists.peek();
            assertFalse(playlists.isEmpty());
            Playlist created = playlists.stream()
                    .filter(p -> "My Deduped Mix".equals(p.name))
                    .findFirst()
                    .orElse(null);
            assertNotNull(created);
            assertEquals(3L, created.trackCount);

            active.openLocalPlaylist(created.id);
            active.pump();
            List<Track> savedTracks = active.localPlaylistTracks.peek();
            assertEquals(3, savedTracks.size());
            assertEquals("netease:song:2", savedTracks.get(0).canonicalId());
            assertEquals("netease:song:1", savedTracks.get(1).canonicalId());
            assertEquals("netease:song:3", savedTracks.get(2).canonicalId());
            assertTrue(after.stream().anyMatch(t -> "netease:song:1".equals(t.canonicalId())));
        } finally {
            if (controller != null) {
                try { controller.pump(); } catch (Exception ignored) { }
            }
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCacheBase);
        }
    }

    @Test
    public void shuffleQueuePinsActiveTrackAtZeroAndReverseQueueUpdatesActiveIndex() throws Exception {
        String oldBase = AppDirs.base();
        String oldCacheBase = AppDirs.cacheBase();
        PlayerController controller = null;
        try {
            Path base = temporaryFolder.newFolder("queue-shuffle-reverse").toPath();
            AppDirs.setBase(base.toString());
            AppDirs.setCacheBase(base.resolve("cache").toString());

            Track t1 = mediaTrack("netease:song:10", "Track 1");
            Track t2 = mediaTrack("netease:song:20", "Track 2");
            Track t3 = mediaTrack("netease:song:30", "Track 3");
            Track t4 = mediaTrack("netease:song:40", "Track 4");
            QueuePersistence pre = new QueuePersistence(AppDirs.stateFile("queue.json"), Runnable::run);
            pre.save(new QueuePersistence.Snapshot(Arrays.asList(t1, t2, t3, t4), 2, 0L, 0)).join();

            PlayerController active = new PlayerController(new SilentAudioBackend(), track -> { }, NeteaseClient.INSTANCE);
            controller = active;
            active.pump();

            // Active track is t3 (index 2). Shuffle keeps t3 at index 0 with exact same track set.
            active.shuffleQueue();
            active.pump();
            List<Track> shuffled = active.queueTracks.peek();
            assertEquals(4, shuffled.size());
            assertEquals(0, active.index.peek().intValue());
            assertEquals("netease:song:30", shuffled.get(0).canonicalId());
            Set<String> shuffledIds = new HashSet<>();
            for (Track t : shuffled) shuffledIds.add(t.canonicalId());
            assertEquals(new HashSet<>(Arrays.asList(
                    "netease:song:10", "netease:song:20", "netease:song:30", "netease:song:40")), shuffledIds);

            // Reverse moves index 0 -> index 3 while inverting order.
            String secondIdBeforeReverse = shuffled.get(1).canonicalId();
            active.reverseQueue();
            active.pump();
            List<Track> reversed = active.queueTracks.peek();
            assertEquals(4, reversed.size());
            assertEquals(3, active.index.peek().intValue());
            assertEquals("netease:song:30", reversed.get(3).canonicalId());
            assertEquals(secondIdBeforeReverse, reversed.get(2).canonicalId());
        } finally {
            if (controller != null) {
                try { controller.pump(); } catch (Exception ignored) { }
            }
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCacheBase);
        }
    }

    @Test
    public void shuffleReverseAndDedupRemapPendingResumeIndex() throws Exception {
        String oldBase = AppDirs.base();
        String oldCacheBase = AppDirs.cacheBase();
        PlayerController controller = null;
        try {
            Path base = temporaryFolder.newFolder("queue-resume-remap").toPath();
            AppDirs.setBase(base.toString());
            AppDirs.setCacheBase(base.resolve("cache").toString());

            // Pre-save queue where index 1 (song 20) is active with resume position 42_000 ms,
            // plus a duplicate of song 10 at index 2 so dedup shifts later indices.
            Track t1 = mediaTrack("netease:song:10", "Track 10");
            Track t2 = mediaTrack("netease:song:20", "Track 20");
            Track t1Dup = mediaTrack("netease:song:10", "Track 10");
            Track t3 = mediaTrack("netease:song:30", "Track 30");
            QueuePersistence pre = new QueuePersistence(AppDirs.stateFile("queue.json"), Runnable::run);
            pre.save(new QueuePersistence.Snapshot(Arrays.asList(t1, t2, t1Dup, t3), 1, 42_000L, 0)).join();

            PlayerController active = new PlayerController(new SilentAudioBackend(), track -> { }, NeteaseClient.INSTANCE);
            controller = active;
            active.pump();

            java.lang.reflect.Field resumeIdxField = PlayerController.class.getDeclaredField("pendingResumeIndex");
            resumeIdxField.setAccessible(true);
            assertEquals(1, resumeIdxField.getInt(active));

            // 1. Reverse moves active/resume track from 1 -> 2
            active.reverseQueue();
            active.pump();
            assertEquals(2, active.index.peek().intValue());
            assertEquals(2, resumeIdxField.getInt(active));

            // 2. Shuffle pins active/resume track to 0
            active.shuffleQueue();
            active.pump();
            assertEquals(0, active.index.peek().intValue());
            assertEquals(0, resumeIdxField.getInt(active));

            // 3. Play slot 2 first -> no wrong 42_000ms jump; instead slot 0 keeps pendingResumeIndex if unplayed,
            // and test dedup preservation on a fresh controller too:
            active.deduplicateQueue();
            active.pump();
            int afterDedupActive = active.index.peek();
            assertEquals(afterDedupActive, resumeIdxField.getInt(active));
            assertEquals("netease:song:20", active.queueTracks.peek().get(afterDedupActive).canonicalId());
        } finally {
            if (controller != null) {
                try { controller.pump(); } catch (Exception ignored) { }
            }
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCacheBase);
        }
    }

    private static Track mediaTrack(String mediaId, String title) {
        Track t = new Track();
        t.source = Track.Source.PLUGIN;
        t.mediaId = mediaId;
        t.title = title;
        t.artist = "Artist";
        t.durationMs = 180_000L;
        return t;
    }

    private static final class SilentAudioBackend implements AudioBackend {
        @Override public void play(String source, long startMs) { }
        @Override public void pause() { }
        @Override public void resume() { }
        @Override public boolean isPlaying() { return false; }
        @Override public void seek(long ms) { }
        @Override public long position() { return 0L; }
        @Override public long duration() { return 180_000L; }
        @Override public void setVolume(float volume) { }
        @Override public void setOnComplete(Runnable callback) { }
        @Override public void setOnStarted(Runnable callback) { }
        @Override public void release() { }
    }

    @Test
    public void clearsSleepTimerWaitingTrackEndOnQueueSwitchAndTeardown() throws Exception {
        String oldBase = AppDirs.base();
        String oldCacheBase = AppDirs.cacheBase();
        PlayerController controller = null;
        try {
            Path base = temporaryFolder.newFolder("sleep-timer-reset").toPath();
            AppDirs.setBase(base.toString());
            AppDirs.setCacheBase(base.resolve("cache").toString());

            Track t1 = mediaTrack("netease:song:1", "One");
            Track t2 = mediaTrack("netease:song:2", "Two");
            QueuePersistence pre = new QueuePersistence(AppDirs.stateFile("queue.json"), Runnable::run);
            pre.save(new QueuePersistence.Snapshot(Arrays.asList(t1, t2), 0, 0L, 0)).join();

            PlayerController active = new PlayerController(new SilentAudioBackend(), track -> { }, NeteaseClient.INSTANCE);
            controller = active;
            active.pump();

            // Switching selection manually clears waiting flag
            active.sleepTimerWaitingTrackEnd.set(true);
            active.playQueueIndex(1);
            active.pump();
            assertFalse(active.sleepTimerWaitingTrackEnd.peek());

            // Removing current track clears waiting flag
            active.sleepTimerWaitingTrackEnd.set(true);
            active.removeFromQueue(1);
            active.pump();
            assertFalse(active.sleepTimerWaitingTrackEnd.peek());

            // Clearing queue resets waiting flag
            active.sleepTimerWaitingTrackEnd.set(true);
            active.clearQueue();
            active.pump();
            assertFalse(active.sleepTimerWaitingTrackEnd.peek());
        } finally {
            if (controller != null) {
                try { controller.pump(); } catch (Exception ignored) { }
            }
            AppDirs.setBase(oldBase);
            AppDirs.setCacheBase(oldCacheBase);
        }
    }
}
