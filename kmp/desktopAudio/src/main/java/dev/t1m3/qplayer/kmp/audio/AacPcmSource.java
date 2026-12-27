package dev.t1m3.qplayer.kmp.audio;

import net.sourceforge.jaad.aac.Decoder;

import java.io.IOException;

/** AAC in ordinary or fragmented MP4, decoded to OpenAL's interleaved 16-bit LE PCM. */
final class AacPcmSource implements PcmSource {

    private static final byte[] EMPTY = new byte[0];
    private final SeekableByteSource src;
    private final Mp4AacTrack track;
    private Decoder decoder;
    private int sampleRate;
    private int channels;
    private byte[] pending = EMPTY;
    private int pendingPos;
    private int pendingLen;
    private int decodedRate;
    private int decodedChannels;
    private long pendingTimeMs;
    private boolean eof;

    @Override public boolean hasBuffered(int n) {
        return pendingPos < pendingLen || eof || src.hasBuffered(n);
    }

    AacPcmSource(SeekableByteSource src) throws IOException {
        this.src = src;
        track = new Mp4AacTrack(src);
        resetDecoder();
        // The decoded format can differ from the MP4 entry (for example HE-AAC).
        if (!fill()) throw new IOException("empty AAC track in MP4");
    }

    @Override
    public int sampleRate() {
        return sampleRate;
    }

    @Override
    public int channels() {
        return channels;
    }

    @Override
    public int read(byte[] dst, int off, int len) throws IOException {
        if (len <= 0) return 0;
        if (pendingPos >= pendingLen && !fill()) return -1;
        int count = Math.min(len, pendingLen - pendingPos);
        System.arraycopy(pending, pendingPos, dst, off, count);
        pendingPos += count;
        return count;
    }

    private boolean fill() throws IOException {
        if (eof) return false;
        Mp4AacTrack.Frame frame = track.nextFrame();
        if (frame == null) {
            pendingPos = 0;
            pendingLen = 0;
            eof = true;
            return false;
        }
        pendingPos = 0;
        pendingLen = 0;
        decodedRate = 0;
        decodedChannels = 0;
        try {
            // JAAD can swallow a truncated-frame exception; pendingLen stays 0 so
            // a corrupt packet cannot replay the previous packet's PCM.
            decoder.decodeFrame(frame.data, (samples, length, rate) -> {
                if (samples == null || samples.isEmpty() || length <= 0) return;
                // JAAD reserves stereo output for possible parametric stereo by
                // adding the same array twice for mono. Preserve true mono;
                // decoded stereo channels have distinct arrays.
                int chCount = samples.size();
                if (chCount == 2 && samples.get(0) == samples.get(1)) chCount = 1;
                decodedRate = rate;
                decodedChannels = chCount;
                if (rate <= 0 || chCount < 1 || chCount > 2) return;
                int needed = length * chCount * 2;
                if (pending.length < needed) pending = new byte[needed];
                int out = 0;
                if (chCount == 1) {
                    float[] c0 = samples.get(0);
                    if (c0.length == length) {
                        for (int i = 0; i < length; i++) {
                            int s = clampPcm16(c0[i]);
                            pending[out++] = (byte) s;
                            pending[out++] = (byte) (s >> 8);
                        }
                    } else {
                        for (int i = 0; i < length; i++) {
                            int idx = (int) (((long) c0.length * i) / length);
                            int s = clampPcm16(c0[idx]);
                            pending[out++] = (byte) s;
                            pending[out++] = (byte) (s >> 8);
                        }
                    }
                } else {
                    float[] c0 = samples.get(0);
                    float[] c1 = samples.get(1);
                    if (c0.length == length && c1.length == length) {
                        for (int i = 0; i < length; i++) {
                            int s0 = clampPcm16(c0[i]);
                            pending[out++] = (byte) s0;
                            pending[out++] = (byte) (s0 >> 8);
                            int s1 = clampPcm16(c1[i]);
                            pending[out++] = (byte) s1;
                            pending[out++] = (byte) (s1 >> 8);
                        }
                    } else {
                        for (int i = 0; i < length; i++) {
                            int idx0 = (int) (((long) c0.length * i) / length);
                            int idx1 = (int) (((long) c1.length * i) / length);
                            int s0 = clampPcm16(c0[idx0]);
                            pending[out++] = (byte) s0;
                            pending[out++] = (byte) (s0 >> 8);
                            int s1 = clampPcm16(c1[idx1]);
                            pending[out++] = (byte) s1;
                            pending[out++] = (byte) (s1 >> 8);
                        }
                    }
                }
                pendingLen = needed;
            });
        } catch (RuntimeException e) {
            throw new IOException("AAC decode failed", e);
        }
        int rate = decodedRate;
        int count = decodedChannels;
        if ((rate != 0 || count != 0) && (rate <= 0 || count < 1 || count > 2)) {
            throw new IOException("unsupported AAC output: " + rate + " Hz, " + count + " channels");
        }
        if (pendingLen == 0) throw new IOException("empty or truncated AAC frame");
        if (rate <= 0 || count < 1 || count > 2) {
            throw new IOException("unsupported AAC output: " + rate + " Hz, " + count + " channels");
        }
        if (sampleRate != 0 && (sampleRate != rate || channels != count)) {
            throw new IOException("AAC output format changed during playback");
        }
        sampleRate = rate;
        channels = count;
        pendingTimeMs = frame.timeMs;
        return true;
    }

    private static int clampPcm16(float sample) {
        int value = Math.round(sample);
        if (value > 32767) return 32767;
        if (value < -32768) return -32768;
        return value;
    }

    @Override
    public long seek(long ms) throws IOException {
        long target = Math.max(0, ms);
        long duration = durationMs();
        if (duration > 0) target = Math.min(target, duration);
        pendingPos = 0;
        pendingLen = 0;
        eof = false;
        resetDecoder();
        if (duration > 0 && target == duration) {
            eof = true;
            return duration;
        }
        // Rebuild AAC overlap/SBR state from a few preceding packets after a
        // jump, then discard PCM up to the requested position.
        track.seek(Math.max(0, target - 100));
        while (fill()) {
            long skipMs = Math.max(0, target - pendingTimeMs);
            int frames = pendingLen / (channels * 2);
            if (skipMs >= (frames * 1000L + sampleRate - 1) / sampleRate) continue;
            pendingPos = (int) Math.min(frames, skipMs * sampleRate / 1000L) * channels * 2;
            if (pendingPos < pendingLen) return Math.max(target, pendingTimeMs);
        }
        return track.durationMs();
    }

    private void resetDecoder() throws IOException {
        try {
            decoder = Decoder.create(track.decoderConfig());
        } catch (RuntimeException e) {
            throw new IOException("unsupported or malformed AAC configuration", e);
        }
    }

    @Override
    public long durationMs() {
        return track.durationMs();
    }

    @Override
    public void close() {
        src.close();
    }
}
