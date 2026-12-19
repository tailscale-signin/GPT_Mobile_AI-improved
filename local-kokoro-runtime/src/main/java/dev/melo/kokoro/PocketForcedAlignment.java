package dev.melo.kokoro;

/** Known-text CTC alignment of the actual Pocket PCM; never uses ASR emission points as word ends. */
public final class PocketForcedAlignment implements AutoCloseable {
    public static final String RUNTIME_ID = "ort1.31-omnilingual-ctc-v2-forced4-open-prefix";
    public static final int SAMPLE_RATE = 16000;
    public static final int FRAME_STRIDE = 320;
    public static final int RECEPTIVE_FIELD = 400;
    /** Midpoint cell origin derived from the unpadded convolution centers, not a fitted time offset. */
    public static final int FRAME_OFFSET = (RECEPTIVE_FIELD - FRAME_STRIDE) / 2;
    public static final int MAX_SECONDS = 8;
    public static final int MAX_TARGET_TOKENS = 512;
    public static final int MAX_PREFIX_SECONDS = 6;
    public static final int MAX_PREFIX_WORDS = 8;
    /** Supported separately from the complete-window endpoint contract. */
    public enum Capability { COMPLETE_WINDOW, OPEN_PREFIX }
    static { System.loadLibrary("timed_kokoro"); }

    public static final class Result {
        public final String status;
        /** Half-open original input bounds: required tokens, or only an accepted complete prefix. */
        public final int[] tokenStartFrames, tokenEndFrames;
        /** Geometric mean of the aligned token's acoustic posterior, not calibrated certainty. */
        public final float[] tokenScores;
        public final int inputSampleRate, inputFrames, analysisFrames, emissionFrames;
        public final float pathScore, pathGap, textAgreement, minimumWordScore;
        public final long inferenceMicros, alignmentMicros;

        public Result(String status, int[] tokenStartFrames, int[] tokenEndFrames, float[] tokenScores,
                      int inputSampleRate, int inputFrames, int analysisFrames, int emissionFrames,
                      float pathScore, float pathGap, float textAgreement, float minimumWordScore,
                      long inferenceMicros, long alignmentMicros) {
            this.status = status;
            this.tokenStartFrames = tokenStartFrames;
            this.tokenEndFrames = tokenEndFrames;
            this.tokenScores = tokenScores;
            this.inputSampleRate = inputSampleRate;
            this.inputFrames = inputFrames;
            this.analysisFrames = analysisFrames;
            this.emissionFrames = emissionFrames;
            this.pathScore = pathScore;
            this.pathGap = pathGap;
            this.textAgreement = textAgreement;
            this.minimumWordScore = minimumWordScore;
            this.inferenceMicros = inferenceMicros;
            this.alignmentMicros = alignmentMicros;
        }
    }

    /** Fixed codes only: no source text, audio, model paths, or raw runtime messages. */
    public static final class Failure extends IllegalStateException {
        public final String code;
        public Failure(String code) { super(code); this.code = code; }
    }

    private volatile long handle;
    private volatile boolean retirementFailed;
    private final Object cancellationMonitor = new Object();

    public PocketForcedAlignment(String modelPath, int threads) {
        handle = nativeCreate(modelPath, threads);
        if (handle == 0) throw new Failure("CAPTION_ALIGNMENT_INITIALIZATION_FAILED");
    }

    /**
     * Accepts mono 16/24 kHz PCM. Space token 4 has owner -1; lexical owners are contiguous
     * and nondecreasing, even when a separator occurs inside the same displayed word.
     * Rejected results have no token spans. CTC's 20 ms grid and learned boundaries remain
     * estimates of the acoustic boundaries; they are not a sample-accuracy guarantee.
     */
    public synchronized Result align(float[] mono, int sampleRate, int[] tokenIds, int[] wordIndices) {
        return nativeAlign(checkedHandle(), mono, sampleRate, tokenIds, wordIndices, 0, 0, -1, -1, false, false);
    }

    /**
     * Streaming windows may include neighboring speech only within the explicitly copied
     * edge context (at most half a second per edge, in original input frames). The complete
     * target and each word still require acoustic evidence. Complete utterances use align().
     */
    public synchronized Result alignWindow(float[] mono, int sampleRate, int[] tokenIds, int[] wordIndices,
                                           int leadingContextFrames, int trailingContextFrames) {
        return nativeAlign(checkedHandle(), mono, sampleRate, tokenIds, wordIndices, leadingContextFrames, trailingContextFrames, -1, -1, false, false);
    }

    /**
     * Aligns a bounded known source neighborhood using one acoustic forward pass. The
     * required word range is half-open. Prefix/suffix words may be partial at the audio
     * edges; every required token must have evidence. No guessed PCM edge grants wildcard
     * speech permission. Returned token arrays contain only required words and their
     * interior separators, with bounds in the unchanged original PCM frame domain.
     * A repeated complete required sequence at another source occurrence is rejected as
     * AMBIGUOUS_SOURCE; the caller can provide more distinctive central source context.
     */
    public synchronized Result alignNeighborhood(float[] mono, int sampleRate, int[] tokenIds,
                                                  int[] wordIndices, int firstRequiredWord,
                                                  int endRequiredWord) {
        if (firstRequiredWord < 0 || endRequiredWord <= firstRequiredWord)
            throw new Failure("CAPTION_ALIGNMENT_INVALID_TARGET");
        return nativeAlign(checkedHandle(), mono, sampleRate, tokenIds, wordIndices,
                0, 0, firstRequiredWord, endRequiredWord, false, false);
    }

    public boolean supports(Capability capability) {
        return capability == Capability.COMPLETE_WINDOW || capability == Capability.OPEN_PREFIX;
    }

    /**
     * Aligns partial audio to at most eight upcoming known source words without
     * forcing unheard future tokens. The CTC lattice may end at any target state;
     * returned arrays stop after the last complete word with 160 ms of real right
     * context. PREFIX_PENDING returns no token bounds. A finalized source and its
     * finalized synthesis region may set finalSource to release the right guard.
     * PCM is bounded to six seconds. The caller owns the established source/audio
     * anchor and must not derive it from character count or playback wall time.
     */
    public synchronized Result alignPrefix(float[] mono, int sampleRate, int[] tokenIds,
                                           int[] wordIndices, int leadingContextFrames,
                                           boolean finalSource) {
        return nativeAlign(checkedHandle(), mono, sampleRate, tokenIds, wordIndices,
                leadingContextFrames, 0, -1, -1, true, finalSource);
    }

    /** Only the currently active call is cancelled. An idle cancel does not poison the next call. */
    public void cancel() {
        synchronized (cancellationMonitor) {
            long current = handle;
            if (current != 0 && !retirementFailed) nativeCancel(current);
        }
    }

    @Override public void close() {
        cancel();
        synchronized (this) {
            synchronized (cancellationMonitor) {
                if (retirementFailed) throw new Failure("CAPTION_ALIGNMENT_RETIREMENT_UNCONFIRMED");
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
        if (retirementFailed) throw new Failure("CAPTION_ALIGNMENT_RETIREMENT_UNCONFIRMED");
        long current = handle;
        if (current == 0) throw new Failure("CAPTION_ALIGNMENT_CLOSED");
        return current;
    }

    private static native long nativeCreate(String modelPath, int threads);
    private static native Result nativeAlign(long handle, float[] mono, int sampleRate, int[] tokenIds, int[] wordIndices,
                                             int leadingContextFrames, int trailingContextFrames,
                                             int firstRequiredWord, int endRequiredWord,
                                             boolean openPrefix, boolean finalSource);
    private static native void nativeCancel(long handle);
    private static native void nativeDelete(long handle);
}
