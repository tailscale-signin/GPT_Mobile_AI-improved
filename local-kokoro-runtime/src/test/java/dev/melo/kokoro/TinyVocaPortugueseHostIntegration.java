package dev.melo.kokoro;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Executes the production Java/JNI boundary and real pinned Portuguese model. */
public final class TinyVocaPortugueseHostIntegration {
    private static int checks;

    private record Case(String id, int voice, long[] tokens, long[] stress) { }

    private static void require(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++;
    }

    private static void reject(String code, Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected " + code);
        } catch (TinyVocaPortuguese.Failure error) {
            require(code.equals(error.code), "Unexpected fixed failure: " + error.code);
        }
    }

    private static long[] numbers(String value) {
        return Arrays.stream(value.split(",")).mapToLong(Long::parseLong).toArray();
    }

    private static List<Case> read(Path path) throws Exception {
        List<Case> cases = new ArrayList<>();
        for (String line : Files.readAllLines(path)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] fields = line.split("\t", -1);
            require(fields.length == 4 && fields[0].matches("[a-z_]+"), "Invalid fixture row");
            cases.add(new Case(fields[0], Integer.parseInt(fields[1]), numbers(fields[2]), numbers(fields[3])));
        }
        require(cases.size() >= 4, "Need both voice and adaptation fixtures");
        return cases;
    }

    private static void validate(TinyVocaPortuguese.Audio audio, Case fixture) {
        require(audio.durations.length == fixture.tokens.length, "Token timing count");
        require(Arrays.stream(audio.durations).sum() * TinyVocaPortuguese.HOP == audio.samples.length,
                "Actual audio matches model duration frame domain");
        require(audio.samples.length > 0 && audio.samples.length <= TinyVocaPortuguese.MAX_FRAMES * TinyVocaPortuguese.HOP,
                "Actual audio bounded");
        require(audio.appliedGain > 0 && audio.appliedGain <= 1 && audio.inferenceMicros >= 0,
                "Gain and observed time");
        double energy = 0;
        for (float sample : audio.samples) {
            if (!Float.isFinite(sample) || Math.abs(sample) > 0.99001f) throw new AssertionError("Invalid actual PCM");
            energy += sample * sample;
        }
        require(energy > 1e-8, "Real synthesis is non-silent");
    }

    private static String wave(Path path, float[] samples) throws Exception {
        ByteBuffer out = ByteBuffer.allocate(44 + samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes()).putInt(36 + samples.length * 2).put("WAVEfmt ".getBytes());
        out.putInt(16).putShort((short) 1).putShort((short) 1).putInt(TinyVocaPortuguese.SAMPLE_RATE);
        out.putInt(TinyVocaPortuguese.SAMPLE_RATE * 2).putShort((short) 2).putShort((short) 16);
        out.put("data".getBytes()).putInt(samples.length * 2);
        for (float sample : samples) out.putShort((short) Math.round(sample * 32767));
        Files.write(path, out.array());
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(out.array()));
    }

    private static Thread running(TinyVocaPortuguese engine, Case fixture, AtomicReference<Throwable> failure) {
        Thread worker = new Thread(() -> {
            try { engine.generate(fixture.tokens, fixture.stress, fixture.voice); }
            catch (Throwable error) { failure.set(error); }
        }, "portuguese-real-native-cancellation");
        worker.start();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (worker.isAlive() && !engine.isGenerating() && System.nanoTime() < deadline) Thread.onSpinWait();
        require(engine.isGenerating(), "Observe an active production native operation before cancellation");
        return worker;
    }

    private static void cancelled(Thread worker, AtomicReference<Throwable> failure) throws Exception {
        worker.join(5000);
        require(!worker.isAlive(), "Native cancellation retired within the fixture deadline");
        require(failure.get() instanceof TinyVocaPortuguese.Failure &&
                ((TinyVocaPortuguese.Failure) failure.get()).code.equals("PORTUGUESE_SPEECH_CANCELLED"),
                "In-flight cancellation preserves its fixed outcome");
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("model.onnx cases.tsv output-directory");
        Path output = Path.of(args[2]);
        Files.createDirectories(output);
        List<Case> cases = read(Path.of(args[1]));
        reject("PORTUGUESE_SPEECH_INVALID_THREADS", () -> new TinyVocaPortuguese(args[0], 0));
        reject("PORTUGUESE_SPEECH_MODEL_UNAVAILABLE", () -> new TinyVocaPortuguese("/unavailable/model.onnx", 1));
        TinyVocaPortuguese engine = new TinyVocaPortuguese(args[0], 2);
        Case first = cases.get(0);
        try {
            for (Case fixture : cases) {
                TinyVocaPortuguese.Audio audio = engine.generate(fixture.tokens, fixture.stress, fixture.voice);
                validate(audio, fixture);
                String filename = fixture.id + "-voice-" + fixture.voice + ".wav";
                String digest = wave(output.resolve(filename), audio.samples);
                System.out.println("{\"case\":\"" + fixture.id + "\",\"voice\":" + fixture.voice +
                        ",\"file\":\"" + filename + "\",\"sha256\":\"" + digest +
                        "\",\"frames\":" + audio.samples.length + ",\"tokens\":" + fixture.tokens.length +
                        ",\"durations\":" + Arrays.toString(audio.durations) +
                        ",\"durationFrames\":" + Arrays.stream(audio.durations).sum() +
                        ",\"gain\":" + audio.appliedGain + ",\"inferenceMicros\":" + audio.inferenceMicros + "}");
            }
            reject("PORTUGUESE_SPEECH_INPUT_LENGTH", () -> engine.generate(null, first.stress, 0));
            reject("PORTUGUESE_SPEECH_INPUT_LENGTH", () -> engine.generate(new long[129], new long[129], 0));
            reject("PORTUGUESE_SPEECH_INVALID_VOICE", () -> engine.generate(first.tokens, first.stress, 2));
            long[] invalid = first.tokens.clone(); invalid[1] = 53;
            reject("PORTUGUESE_SPEECH_INVALID_TOKEN", () -> engine.generate(invalid, first.stress, 0));
            long[] stress = first.stress.clone(); stress[1] = 3;
            reject("PORTUGUESE_SPEECH_INVALID_STRESS", () -> engine.generate(first.tokens, stress, 0));
            engine.cancel();
            reject("PORTUGUESE_SPEECH_CANCELLED", () -> engine.generate(first.tokens, first.stress, 0));
            engine.resetCancellation();
            validate(engine.generate(first.tokens, first.stress, 0), first);
            require(!engine.isGenerating(), "Idle observation after success");
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = running(engine, first, failure);
            engine.cancel();
            cancelled(worker, failure);
            require(!engine.isGenerating(), "Active operation retired after cancel");
            engine.resetCancellation();
            validate(engine.generate(first.tokens, first.stress, 1), new Case(first.id, 1, first.tokens, first.stress));
            failure.set(null);
            worker = running(engine, first, failure);
            engine.close();
            cancelled(worker, failure);
            require(!engine.isGenerating(), "Closed engine cannot remain active");
            reject("PORTUGUESE_SPEECH_CLOSED", () -> engine.generate(first.tokens, first.stress, 0));
            reject("PORTUGUESE_SPEECH_CLOSED", engine::resetCancellation);
        } finally { engine.close(); }
        try (TinyVocaPortuguese reopened = new TinyVocaPortuguese(args[0], 1)) {
            validate(reopened.generate(first.tokens, first.stress, 0), first);
        }
        System.out.println("{\"scope\":\"actual_java_jni_ort_cpu\",\"cases\":" + cases.size() +
                ",\"checks\":" + checks + ",\"status\":\"passed\",\"androidDeviceQualified\":false}");
    }
}
