package dev.t1m3.qplayer.playlist;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.t1m3.qplayer.media.MediaId;
import dev.t1m3.qplayer.media.MediaKind;
import dev.t1m3.qplayer.model.Track;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Versioned JSON backup codec for all local playlists and per-track lyric offsets.
 */
public final class LibraryDataTransfer {
    public static final String FORMAT = "qplayer.libraryBackup";
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MIN_OFFSET_MS = -5000;
    private static final int MAX_OFFSET_MS = 5000;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private LibraryDataTransfer() {}

    public static final class BackupData {
        public final List<LocalPlaylist> playlists;
        public final Map<String, Integer> lyricOffsets;

        public BackupData(List<LocalPlaylist> playlists, Map<String, Integer> lyricOffsets) {
            this.playlists = Collections.unmodifiableList(playlists);
            this.lyricOffsets = Collections.unmodifiableMap(lyricOffsets);
        }
    }

    public static final class InvalidDocument extends IOException {
        public InvalidDocument(String message) {
            super(message);
        }
    }

    private static final class Document {
        String format = FORMAT;
        int version = VERSION;
        long exportedAtMs;
        List<LocalPlaylist> playlists = new ArrayList<>();
        Map<String, Integer> lyricOffsets = new TreeMap<>();
    }

    /** Encode local playlists and per-track lyric offsets into portable UTF-8 JSON. */
    public static byte[] encode(List<LocalPlaylist> playlists, Map<String, Integer> lyricOffsets) {
        Document document = new Document();
        document.exportedAtMs = System.currentTimeMillis();
        if (playlists != null) {
            for (LocalPlaylist playlist : playlists) {
                if (playlist == null) continue;
                LocalPlaylist copy = GSON.fromJson(GSON.toJson(playlist), LocalPlaylist.class);
                copy.coverPath = "";
                copy.sanitize();
                document.playlists.add(copy);
            }
        }
        if (lyricOffsets != null) {
            for (Map.Entry<String, Integer> entry : lyricOffsets.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                String canonical = canonicalLyricOffsetKey(entry.getKey());
                int clamped = clampOffset(entry.getValue());
                if (!canonical.isEmpty() && clamped != 0) {
                    document.lyricOffsets.put(canonical, clamped);
                }
            }
        }
        return GSON.toJson(document).getBytes(StandardCharsets.UTF_8);
    }

    /** Read and validate a backup document from {@code input} off the main thread. */
    public static BackupData read(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int count; (count = input.read(buffer, 0, Math.min(buffer.length, MAX_BYTES - bytes.size() + 1))) != -1; ) {
            if (bytes.size() + count > MAX_BYTES) {
                throw new InvalidDocument("library backup exceeds size limit");
            }
            bytes.write(buffer, 0, count);
        }
        String json;
        try {
            json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (IOException error) {
            throw new InvalidDocument("library backup is not valid UTF-8");
        }
        return parse(json);
    }

    public static BackupData parse(String json) throws InvalidDocument {
        if (json == null || json.trim().isEmpty()) {
            throw new InvalidDocument("empty library backup");
        }
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!parsed.isJsonObject()) throw new InvalidDocument("not a JSON object");
            JsonObject root = parsed.getAsJsonObject();
            JsonElement format = root.get("format");
            JsonElement version = root.get("version");
            if (format == null || !format.isJsonPrimitive() || !FORMAT.equals(format.getAsString())) {
                throw new InvalidDocument("unsupported library backup format");
            }
            if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()
                    || version.getAsInt() != VERSION) {
                throw new InvalidDocument("unsupported library backup version");
            }

            List<LocalPlaylist> playlists = new ArrayList<>();
            JsonElement rawPlaylists = root.get("playlists");
            if (rawPlaylists != null && !rawPlaylists.isJsonNull()) {
                if (!rawPlaylists.isJsonArray()) throw new InvalidDocument("playlists must be an array");
                for (JsonElement element : rawPlaylists.getAsJsonArray()) {
                    if (!element.isJsonObject()) continue;
                    LocalPlaylist playlist = GSON.fromJson(element, LocalPlaylist.class);
                    if (playlist == null) continue;
                    playlist.coverPath = "";
                    playlist.sanitize();
                    playlists.add(playlist);
                }
            }

            Map<String, Integer> offsets = new LinkedHashMap<>();
            JsonElement rawOffsets = root.get("lyricOffsets");
            if (rawOffsets != null && !rawOffsets.isJsonNull()) {
                if (!rawOffsets.isJsonObject()) throw new InvalidDocument("lyricOffsets must be an object");
                for (Map.Entry<String, JsonElement> entry : rawOffsets.getAsJsonObject().entrySet()) {
                    if (entry.getValue() == null || !entry.getValue().isJsonPrimitive()
                            || !entry.getValue().getAsJsonPrimitive().isNumber()) {
                        continue;
                    }
                    String key = canonicalLyricOffsetKey(entry.getKey());
                    int value = clampOffset(entry.getValue().getAsInt());
                    if (!key.isEmpty() && value != 0) {
                        offsets.put(key, value);
                    }
                }
            }

            return new BackupData(playlists, offsets);
        } catch (InvalidDocument error) {
            throw error;
        } catch (RuntimeException error) {
            throw new InvalidDocument("invalid library backup JSON");
        }
    }

    public static int clampOffset(int value) {
        return Math.max(MIN_OFFSET_MS, Math.min(MAX_OFFSET_MS, value));
    }

    public static String canonicalLyricOffsetKey(String key) {
        if (key == null || key.isEmpty()) return "";
        try {
            return MediaId.parse(key).toString();
        } catch (IllegalArgumentException ignored) {
        }
        if (key.startsWith("netease:")) {
            return MediaId.of("netease", MediaKind.SONG, key.substring("netease:".length())).toString();
        }
        if (key.startsWith("custom:")) {
            return MediaId.of("legacy-custom", MediaKind.SONG, key.substring("custom:".length())).toString();
        }
        if (key.startsWith("local:")) {
            Track legacy = new Track();
            legacy.source = Track.Source.LOCAL;
            legacy.filePath = key.substring("local:".length());
            return legacy.canonicalId();
        }
        return key;
    }
}
