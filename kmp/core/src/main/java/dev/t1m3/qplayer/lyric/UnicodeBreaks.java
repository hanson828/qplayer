// Ported unchanged from UnicodeBreaks in the QML4J engine 0.2.43 (Apache-2.0, same
// author), which hosted this renderer before the Compose rewrite.
package dev.t1m3.qplayer.lyric;

/**
 * UAX #14 strict line opportunities, UAX #29 extended grapheme boundaries, and
 * word boundaries. Desktop/JVM hosts use the bundled ICU4J backend lazily;
 * Android installs its platform {@code android.icu.*} backend at startup so
 * {@code icu4j} does not need to be packaged into the APK.
 */
public final class UnicodeBreaks {
    private static volatile Backend backend;

    private UnicodeBreaks() { }

    /** Platform ICU provider for Unicode segmentation. */
    public interface Backend {
        Analysis analyze(String text);
        void forEachWordBoundary(String text, WordBoundaryConsumer consumer);
    }

    @FunctionalInterface
    public interface WordBoundaryConsumer {
        void accept(int endOffset, boolean wordLike);
    }

    /** Arrays use original UTF-16 offsets; callers own the result and must not alter its boundaries. */
    public static final class Analysis {
        public final int[] graphemes;
        public final boolean[] line;
        public final boolean[] emergency;
        public final boolean[] mandatory;

        public Analysis(int[] graphemes, boolean[] line, boolean[] emergency, boolean[] mandatory) {
            this.graphemes = graphemes;
            this.line = line;
            this.emergency = emergency;
            this.mandatory = mandatory;
        }
    }

    /** Install a platform-native Unicode break backend (e.g., {@code android.icu.*} on Android). */
    public static void install(Backend custom) {
        backend = custom;
    }

    private static Backend resolveBackend() {
        Backend current = backend;
        if (current != null) return current;
        synchronized (UnicodeBreaks.class) {
            if (backend == null) {
                try {
                    Class<?> cls = Class.forName("dev.t1m3.qplayer.lyric.Icu4jUnicodeBreaksBackend");
                    backend = (Backend) cls.getDeclaredConstructor().newInstance();
                } catch (Throwable error) {
                    throw new IllegalStateException("No UnicodeBreaks.Backend available", error);
                }
            }
            return backend;
        }
    }

    public static Analysis analyze(String text) {
        return resolveBackend().analyze(text);
    }

    public static void forEachWordBoundary(String text, WordBoundaryConsumer consumer) {
        resolveBackend().forEachWordBoundary(text, consumer);
    }
}
