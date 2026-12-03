package dev.melo.kokoro;

/** Phrase generation and close share the synthesis owner. Cancellation is checked by the PCM sink. */
public final class PocketPortugalSpeech implements AutoCloseable {
    static { System.loadLibrary("timed_kokoro"); }

    public interface Sink {
        boolean accept(float[] samples);
    }

    private long handle;

    public PocketPortugalSpeech(String directory, float[] reference, int threads) {
        handle = open(directory, reference, threads);
        if (handle == 0) throw new IllegalStateException("Could not open the Portuguese Pocket model.");
    }

    public synchronized void stream(String text, Sink sink) {
        if (handle == 0) throw new IllegalStateException("The Portuguese Pocket model is closed.");
        generate(handle, text.getBytes(java.nio.charset.StandardCharsets.UTF_8), sink);
    }

    @Override public synchronized void close() {
        if (handle != 0) {
            destroy(handle);
            handle = 0;
        }
    }

    private static native long open(String directory, float[] reference, int threads);
    private static native void generate(long handle, byte[] utf8, Sink sink);
    private static native void destroy(long handle);
}
