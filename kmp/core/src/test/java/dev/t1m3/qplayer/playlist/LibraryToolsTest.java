package dev.t1m3.qplayer.playlist;

import dev.t1m3.qplayer.bridge.ListeningStatsStore;
import dev.t1m3.qplayer.media.MediaId;
import dev.t1m3.qplayer.media.MediaKind;
import dev.t1m3.qplayer.media.Song;
import dev.t1m3.qplayer.model.Track;
import dev.t1m3.qplayer.plugin.PluginProviderService;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class LibraryToolsTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static PlaylistTrack track(String provider, String nativeId, String title, String artist) {
        Track t = new Track();
        t.source = Track.Source.PLUGIN;
        t.mediaId = MediaId.of(provider, MediaKind.SONG, nativeId).toString();
        t.title = title;
        t.artist = artist;
        t.durationMs = 210_000L;
        return PlaylistTrack.from(t, PlaylistTrack.MANUAL, 100L);
    }

    @Test
    public void deduplicateRemovesCrossSourceDuplicatesAndKeepsFirst() {
        LocalPlaylist playlist = LocalPlaylist.create("Mix", 1L);
        playlist.add(track("netease", "1", "Hello  World", "Alice / Bob"));
        playlist.add(track("qq", "abc", "hello world", "Bob, Alice"));
        playlist.add(track("qq", "def", "Hello World (Live)", "Alice / Bob"));

        int removed = playlist.deduplicate();
        assertEquals(1, removed);
        assertEquals(2, playlist.size());
        assertEquals("netease:song:1", playlist.tracks.get(0).mediaId);
        assertEquals("qq:song:def", playlist.tracks.get(1).mediaId);
    }

    @Test
    public void replaceTrackSwapsInPlaceWithoutDuplicating() {
        LocalPlaylist playlist = LocalPlaylist.create("Rematch", 1L);
        playlist.add(track("netease", "1", "Song A", "Artist"));
        playlist.add(track("netease", "2", "Song B", "Artist"));

        assertTrue(playlist.replaceTrack("netease:song:1", track("qq", "99", "Song A", "Artist")));
        assertEquals("qq:song:99", playlist.tracks.get(0).mediaId);
        assertEquals(2, playlist.size());

        // Replacing Song B with a song already at index 0 drops Song B cleanly.
        assertTrue(playlist.replaceTrack("netease:song:2", track("qq", "99", "Song A", "Artist")));
        assertEquals(1, playlist.size());
    }

    @Test
    public void libraryDataTransferRoundTripsPlaylistsAndClampedOffsets() throws Exception {
        LocalPlaylist playlist = LocalPlaylist.create("Favorites", 10L);
        playlist.coverPath = "/tmp/nonexistent-local-cover.png";
        playlist.add(track("netease", "10", "Night", "Singer"));

        Map<String, Integer> offsets = new LinkedHashMap<>();
        offsets.put("netease:song:10", -1250);
        offsets.put("qq:song:7", 9999);
        offsets.put("qq:song:zero", 0);

        byte[] encoded = LibraryDataTransfer.encode(Collections.singletonList(playlist), offsets);
        LibraryDataTransfer.BackupData decoded = LibraryDataTransfer.read(new ByteArrayInputStream(encoded));

        assertEquals(1, decoded.playlists.size());
        assertEquals("Favorites", decoded.playlists.get(0).name);
        assertEquals("", decoded.playlists.get(0).coverPath);
        assertEquals(1, decoded.playlists.get(0).size());
        assertEquals(Integer.valueOf(-1250), decoded.lyricOffsets.get("netease:song:10"));
        assertEquals(Integer.valueOf(5000), decoded.lyricOffsets.get("qq:song:7"));
        assertNull(decoded.lyricOffsets.get("qq:song:zero"));

        assertThrows(LibraryDataTransfer.InvalidDocument.class,
                () -> LibraryDataTransfer.parse("{\"format\":\"other\",\"version\":1}"));
    }

    @Test
    public void listeningStatsComputesTopPlayedAndArtistsOffMainThread() throws Exception {
        Path file = temp.newFile("listening-stats.json").toPath();
        Executor direct = Runnable::run;
        ListeningStatsStore store = new ListeningStatsStore(file, direct);
        store.load().get();

        Track t1 = track("netease", "1", "One", "Alice / Bob").toTrack();
        Track t2 = track("qq", "2", "Two", "Alice").toTrack();
        Track legacy = track("local", "3", "Legacy", "Charlie").toTrack();

        store.recordPlay(t1);
        store.recordPlay(t1);
        store.recordListenedDuration(t1, 180_000L);
        store.recordPlay(t2);

        ListeningStatsStore.Summary summary = store.computeSummaryAsync(
                Arrays.asList(t1, legacy), provider -> "src:" + provider).get();

        assertEquals(4, summary.totalPlays);
        assertEquals(3, summary.uniqueTracks);
        assertEquals("netease:song:1", summary.topPlayed.get(0).track.canonicalId());
        assertEquals(2, summary.topPlayed.get(0).playCount);
        assertEquals("Alice", summary.topArtists.get(0).name);
        assertEquals(3, summary.topArtists.get(0).playCount);
    }

    @Test
    public void pluginProviderServiceParsesMatchedSongShapes() throws Exception {
        PluginProviderService service = new PluginProviderService(null, null);
        Method parse = PluginProviderService.class.getDeclaredMethod(
                "parseMatchedSong", String.class, Object.class);
        parse.setAccessible(true);

        Map<String, Object> blocked = new LinkedHashMap<>();
        blocked.put("id", "1");
        blocked.put("title", "Song");
        blocked.put("playable", false);

        Map<String, Object> playable = new LinkedHashMap<>();
        playable.put("id", "2");
        playable.put("title", "Song");
        playable.put("playable", true);

        Song fromList = (Song) parse.invoke(service, "qq", Arrays.asList(blocked, playable));
        assertNotNull(fromList);
        assertEquals("qq:song:2", fromList.id);

        Song fromNested = (Song) parse.invoke(service, "qq",
                Collections.singletonMap("song", playable));
        assertNotNull(fromNested);
        assertEquals("qq:song:2", fromNested.id);

        assertNull(parse.invoke(service, "qq", null));
        assertNull(parse.invoke(service, "qq", Collections.emptyMap()));
    }
}
