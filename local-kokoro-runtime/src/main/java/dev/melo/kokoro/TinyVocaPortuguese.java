package dev.melo.kokoro;

/** Pinned European Portuguese CPU synthesis with the model's own token durations. */
public final class TinyVocaPortuguese implements AutoCloseable {
    public static final String RUNTIME_ID = "ort1.31-tiny-voca-pt-pt-cpu-v2";
    public static final int SAMPLE_RATE = 24000;
    public static final int HOP = 256;
    /** Mobile phrase admission is deliberately smaller than the model's 512-token limit. */
    public static final int MAX_INPUT_TOKENS = 128;
    public static final int MAX_FRAMES = 3000;
    static { System.loadLibrary("timed_kokoro"); }

    public static final class Audio {
        public final float[] samples;
        /** Predicted acoustic frames per input token; one frame is HOP samples. */
        public final long[] durations;
        public final float appliedGain;
        public final long inferenceMicros;

        public Audio(float[] samples, long[] durations, float appliedGain, long inferenceMicros) {
            this.samples = samples;
            this.durations = durations;
            this.appliedGain = appliedGain;
            this.inferenceMicros = inferenceMicros;
        }
    }

    /** Only bounded fixed codes cross this boundary; no text, paths or runtime logs. */
    public static final class Failure extends IllegalStateException {
        public final String code;
        public Failure(String code) { super(code); this.code = code; }
    }

    private volatile long handle;
    private volatile boolean retirementFailed;
    private final Object cancellationMonitor = new Object();

    public TinyVocaPortuguese(String modelPath, int threads) {
        handle = nativeCreate(modelPath, threads);
        if (handle == 0) throw new Failure("PORTUGUESE_SPEECH_INITIALIZATION_FAILED");
    }

    /**
     * Legacy: F3 is speaker 0 and M1 is speaker 1. V2: F07 is 0 and M02 is 1.
     * The owner binds the selected voice to its verified model before opening a session.
     * The model's speed and pitch inputs stay neutral; v2 runs its learned wave heads.
     * Playback speed is applied by the app's pitch-preserving PCM tempo path.
     */
    public synchronized Audio generate(long[] tokens, long[] stress, int speaker) {
        return nativeGenerate(checkedHandle(), tokens, stress, speaker);
    }

    /** Remains cancelled until the owner admits a new stream and explicitly resets it. */
    public void cancel() {
        synchronized (cancellationMonitor) {
            long current = handle;
            if (current != 0 && !retirementFailed) nativeCancel(current);
        }
    }

    /** A bounded observation for retirement/watchdog owners; it does not block behind inference. */
    public boolean isGenerating() {
        synchronized (cancellationMonitor) {
            long current = handle;
            return current != 0 && !retirementFailed && nativeRunning(current);
        }
    }

    public synchronized void resetCancellation() {
        synchronized (cancellationMonitor) {
            nativeReset(checkedHandle());
        }
    }

    @Override public void close() {
        cancel();
        synchronized (this) {
            synchronized (cancellationMonitor) {
                if (retirementFailed) throw new Failure("PORTUGUESE_SPEECH_RETIREMENT_UNCONFIRMED");
                long current = handle;
                if (current != 0) {
                    try {
                        nativeDelete(current);
                    } catch (RuntimeException | LinkageError failure) {
                        retirementFailed = true;
                        throw failure;
                    }
                    handle = 0;
                }
            }
        }
    }

    private long checkedHandle() {
        if (retirementFailed) throw new Failure("PORTUGUESE_SPEECH_RETIREMENT_UNCONFIRMED");
        long current = handle;
        if (current == 0) throw new Failure("PORTUGUESE_SPEECH_CLOSED");
        return current;
    }

    private static native long nativeCreate(String modelPath, int threads);
    private static native Audio nativeGenerate(long handle, long[] tokens, long[] stress, int speaker);
    private static native void nativeCancel(long handle);
    private static native boolean nativeRunning(long handle);
    private static native void nativeReset(long handle);
    private static native void nativeDelete(long handle);
}
