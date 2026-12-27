package dev.t1m3.qplayer.plugin;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Package-private {@link ByteArrayOutputStream} exposing its backing buffer so
 * callers can decode UTF-8, Base64, or hex without duplicating multi-megabyte payloads.
 */
final class ExposedByteArrayOutputStream extends ByteArrayOutputStream {
    ExposedByteArrayOutputStream(int size) {
        super(size);
    }

    byte[] rawBuffer() {
        return buf;
    }

    int length() {
        return count;
    }

    byte[] toExactByteArray() {
        return count == buf.length ? buf : toByteArray();
    }

    String toUtf8String() {
        return count == 0 ? "" : new String(buf, 0, count, StandardCharsets.UTF_8);
    }

    String toBase64String() {
        return encodeBase64(buf, count);
    }

    static String encodeBase64(byte[] bytes, int length) {
        if (length == 0) return "";
        ByteBuffer encoded = Base64.getEncoder().encode(ByteBuffer.wrap(bytes, 0, length));
        if (encoded.hasArray()) {
            return new String(encoded.array(),
                    encoded.arrayOffset() + encoded.position(),
                    encoded.remaining(),
                    StandardCharsets.ISO_8859_1);
        }
        byte[] out = new byte[encoded.remaining()];
        encoded.get(out);
        return new String(out, StandardCharsets.ISO_8859_1);
    }
}
