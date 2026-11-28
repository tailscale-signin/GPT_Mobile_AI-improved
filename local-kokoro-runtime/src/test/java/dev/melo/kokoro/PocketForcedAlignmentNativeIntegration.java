package dev.melo.kokoro;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Real PCM and provided known text through the production CPU JNI boundary. */
public final class PocketForcedAlignmentNativeIntegration {
    private record Wave(float[] samples, int rate) {}
    private record Target(int[] tokens, int[] owners, String[] words) {}
    private record Fixture(String language, Path path, String text, Wave wave, Target target) {}

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static String json(String text) {
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < text.length(); ++i) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') result.append('\\').append(c);
            else if (c < 32) result.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else result.append(c);
        }
        return result.append('"').toString();
    }

    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String digest(Path path) throws Exception {
        var hash = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        try (var input = Files.newInputStream(path)) {
            for (int count; (count = input.read(buffer)) != -1;) hash.update(buffer, 0, count);
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    private static Wave wave(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        require(bytes.length >= 44, "Invalid WAV");
        ByteBuffer data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        require(data.getInt(0) == 0x46464952 && data.getInt(8) == 0x45564157, "Expected RIFF/WAVE");
        int format = 0, rate = 0, channels = 0, bits = 0, start = -1, length = 0;
        for (int offset = 12; offset <= bytes.length - 8;) {
            int kind = data.getInt(offset), size = data.getInt(offset + 4);
            require(size >= 0 && size <= bytes.length - offset - 8, "Invalid WAV chunk");
            if (kind == 0x20746d66) {
                require(size >= 16, "Invalid WAV format chunk");
                format = Short.toUnsignedInt(data.getShort(offset + 8));
                channels = Short.toUnsignedInt(data.getShort(offset + 10));
                rate = data.getInt(offset + 12);
                bits = Short.toUnsignedInt(data.getShort(offset + 22));
            } else if (kind == 0x61746164) {
                start = offset + 8;
                length = size;
            }
            offset += 8 + size + (size & 1);
        }
        require(channels == 1 && (rate == 16000 || rate == 24000) && start >= 0,
            "Expected mono 16/24 kHz fixture");
        require((format == 3 && bits == 32) || (format == 1 && bits == 16), "Unsupported WAV encoding");
        int width = bits / 8;
        require(length % width == 0, "Partial WAV frame");
        float[] pcm = new float[length / width];
        for (int i = 0; i < pcm.length; ++i) {
            pcm[i] = format == 3 ? data.getFloat(start + i * width) : data.getShort(start + i * width) / 32768f;
            require(Float.isFinite(pcm[i]), "Nonfinite publisher PCM");
        }
        return new Wave(pcm, rate);
    }

    private static Map<Integer, Integer> vocabulary(Path path) throws Exception {
        Map<Integer, Integer> vocabulary = new HashMap<>();
        int rows = 0;
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            int split = line.lastIndexOf(' ');
            require(split >= 1, "Invalid vocabulary line");
            int id = Integer.parseInt(line.substring(split + 1));
            String token = line.substring(0, split);
            require(id == rows++, "Vocabulary IDs must be contiguous");
            if (id >= 4) {
                require(token.codePointCount(0, token.length()) == 1, "Expected one-codepoint CTC vocabulary");
                require(vocabulary.put(token.codePointAt(0), id) == null, "Duplicate vocabulary character");
            }
        }
        require(rows == 10288 && vocabulary.get((int) ' ') == 4, "Unexpected pinned vocabulary");
        return vocabulary;
    }

    // Normalized fixture text is deliberately separate from the
    // production Unicode source-span policy, which has its own Kotlin tests.
    private static Target target(String text, Map<Integer, Integer> vocabulary) {
        String normalized = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFC)
            .replace('\u2019', '\'').trim();
        String[] words = normalized.split("\\s+");
        List<Integer> ids = new ArrayList<>(), owners = new ArrayList<>();
        for (int w = 0; w < words.length; ++w) {
            if (w != 0) { ids.add(4); owners.add(-1); }
            int owner = w;
            words[w].codePoints().forEach(codepoint -> {
                Integer id = vocabulary.get(codepoint);
                require(id != null && id >= 4, "Fixture text is outside the vocabulary");
                ids.add(id);
                owners.add(owner);
            });
        }
        return new Target(ids.stream().mapToInt(Integer::intValue).toArray(),
            owners.stream().mapToInt(Integer::intValue).toArray(), words);
    }

    private static PocketForcedAlignment.Result align(PocketForcedAlignment model, Wave wave, Target target) {
        return model.align(wave.samples, wave.rate, target.tokens, target.owners);
    }

    private static void bounds(PocketForcedAlignment.Result result, Wave wave, Target target) {
        require(result.inputFrames == wave.samples.length && result.inputSampleRate == wave.rate,
            "Result lost the original PCM domain");
        int analysis = (int) (((long) wave.samples.length * 16000 + wave.rate - 1) / wave.rate);
        require(result.analysisFrames == analysis && result.emissionFrames == 1 + (analysis - 400) / 320,
            "Incorrect unpadded feature length");
        require(result.tokenStartFrames.length == target.tokens.length
            && result.tokenEndFrames.length == target.tokens.length && result.tokenScores.length == target.tokens.length,
            "Incomplete known-text alignment");
        int previous = 0;
        for (int i = 0; i < target.tokens.length; ++i) {
            require(result.tokenStartFrames[i] >= previous && result.tokenEndFrames[i] > result.tokenStartFrames[i]
                && result.tokenEndFrames[i] <= wave.samples.length, "Invalid acoustic interval");
            require(Float.isFinite(result.tokenScores[i]) && result.tokenScores[i] >= 0 && result.tokenScores[i] <= 1,
                "Invalid acoustic score");
            previous = result.tokenEndFrames[i];
        }
    }

    private static String words(PocketForcedAlignment.Result result, Target target) {
        if (!result.status.equals("ALIGNED")) return "[]";
        List<String> values = new ArrayList<>();
        for (int w = 0; w < target.words.length; ++w) {
            int start = Integer.MAX_VALUE, end = -1;
            for (int i = 0; i < target.tokens.length; ++i) {
                if (target.owners[i] == w) {
                    start = Math.min(start, result.tokenStartFrames[i]);
                    end = Math.max(end, result.tokenEndFrames[i]);
                }
            }
            values.add("{\"word\":" + json(target.words[w]) + ",\"startFrame\":" + start + ",\"endFrame\":" + end + "}");
        }
        return "[" + String.join(",", values) + "]";
    }

    private static String record(String name, PocketForcedAlignment.Result result, Target target) {
        return "{\"name\":" + json(name) + ",\"status\":" + json(result.status)
            + ",\"inputRate\":" + result.inputSampleRate + ",\"inputFrames\":" + result.inputFrames
            + ",\"analysisFrames\":" + result.analysisFrames + ",\"emissionFrames\":" + result.emissionFrames
            + ",\"pathScore\":" + result.pathScore + ",\"pathGap\":" + result.pathGap
            + ",\"textAgreement\":" + result.textAgreement + ",\"minimumWordScore\":" + result.minimumWordScore
            + ",\"inferenceMicros\":" + result.inferenceMicros + ",\"alignmentMicros\":" + result.alignmentMicros
            + ",\"tokenStarts\":" + Arrays.toString(result.tokenStartFrames)
            + ",\"tokenEnds\":" + Arrays.toString(result.tokenEndFrames)
            + ",\"tokenScores\":" + Arrays.toString(result.tokenScores)
            + ",\"words\":" + words(result, target) + "}";
    }

    private static void rejected(PocketForcedAlignment.Result result, String status) {
        require(result.status.equals(status), "Expected " + status + ", received " + result.status);
        require(result.tokenStartFrames.length == 0 && result.tokenEndFrames.length == 0 && result.tokenScores.length == 0,
            "Rejected input exposed candidate word intervals");
    }

    private static void controls(PocketForcedAlignment model, Fixture fixture, Map<Integer, Integer> vocabulary,
                                 PocketForcedAlignment.Result reference, List<String> records) throws Exception {
        Target target = fixture.target;
        Wave original = fixture.wave;
        rejected(align(model, new Wave(new float[original.samples.length], original.rate), target), "SILENCE");
        float[] constant = new float[16000];
        Arrays.fill(constant, .25f);
        rejected(align(model, new Wave(constant, 16000), target), "SILENCE");
        float[] nonfinite = original.samples.clone();
        nonfinite[0] = Float.NaN;
        rejected(align(model, new Wave(nonfinite, original.rate), target), "INVALID_AUDIO");
        nonfinite[0] = Float.POSITIVE_INFINITY;
        rejected(align(model, new Wave(nonfinite, original.rate), target), "INVALID_AUDIO");
        rejected(model.align(original.samples, 22050, target.tokens, target.owners), "INVALID_AUDIO");
        rejected(model.align(new float[128001], 16000, target.tokens, target.owners), "AUDIO_LIMIT");
        rejected(model.align(original.samples, original.rate, new int[]{0}, new int[]{0}), "INVALID_TARGET");
        rejected(model.align(original.samples, original.rate, new int[]{5}, new int[]{1}), "INVALID_TARGET");
        rejected(model.align(original.samples, original.rate, target.tokens, new int[0]), "INVALID_TARGET");
        int[] tooLong = new int[513];
        Arrays.fill(tooLong, 5);
        rejected(model.align(original.samples, original.rate, tooLong, new int[513]), "INVALID_TARGET");

        float[] noise = new float[original.samples.length];
        Random random = new Random(82713);
        for (int i = 0; i < noise.length; ++i) noise[i] = (random.nextFloat() - .5f) * .2f;
        var noiseResult = align(model, new Wave(noise, original.rate), target);
        rejected(noiseResult, "TEXT_MISMATCH");
        records.add(record("seeded_noise", noiseResult, target));

        Target unrelated = target("the elephants are reading newspapers beside the quiet river", vocabulary);
        var mismatch = align(model, original, unrelated);
        rejected(mismatch, "TEXT_MISMATCH");
        records.add(record("unrelated_text", mismatch, unrelated));

        // Padding shifts acoustic evidence in the original sample domain. No
        // text-length or phrase-duration allocation can satisfy this check.
        require(original.rate == 16000 && original.samples.length + 8000 <= 128000, "Padding fixture exceeds cap");
        float[] padded = new float[original.samples.length + 8000];
        System.arraycopy(original.samples, 0, padded, 4000, original.samples.length);
        Wave paddedWave = new Wave(padded, 16000);
        var shifted = align(model, paddedWave, target);
        require(shifted.status.equals("ALIGNED"), "Padded real speech did not align");
        bounds(shifted, paddedWave, target);
        require(Math.abs(shifted.tokenStartFrames[0] - reference.tokenStartFrames[0] - 4000) <= 640,
            "Leading silence did not move the known-text acoustic start");
        int last = target.tokens.length - 1;
        require(Math.abs(shifted.tokenEndFrames[last] - reference.tokenEndFrames[last] - 4000) <= 640,
            "Trailing silence stretched the known-text acoustic end");
        records.add(record("silence_padding_250ms_each_end", shifted, target));

        // Independent test-only interpolation creates a 24 kHz source waveform;
        // production performs its own bandlimited 24-to-16 kHz conversion.
        float[] upsampled = new float[original.samples.length * 3 / 2];
        for (int i = 0; i < upsampled.length; ++i) {
            double source = i * 2.0 / 3;
            int left = (int) source, right = Math.min(left + 1, original.samples.length - 1);
            upsampled[i] = (float) (original.samples[left] * (1 - source + left) + original.samples[right] * (source - left));
        }
        Wave at24k = new Wave(upsampled, 24000);
        var resampled = align(model, at24k, target);
        require(resampled.status.equals("ALIGNED"), "24 kHz real speech did not align");
        bounds(resampled, at24k, target);
        for (int i = 0; i < target.tokens.length; ++i) {
            require(Math.abs(resampled.tokenStartFrames[i] / 1.5 - reference.tokenStartFrames[i]) <= 960,
                "Resampling lost original-domain start timing");
            require(Math.abs(resampled.tokenEndFrames[i] / 1.5 - reference.tokenEndFrames[i]) <= 960,
                "Resampling lost original-domain end timing");
        }
        records.add(record("24k_interpolated_input", resampled, target));

        model.cancel();
        var idleRecovery = align(model, original, target);
        require(Arrays.equals(idleRecovery.tokenStartFrames, reference.tokenStartFrames), "Idle cancellation poisoned model reuse");
        try (var executor = Executors.newSingleThreadExecutor()) {
            CountDownLatch entered = new CountDownLatch(1);
            var cancelled = executor.submit(() -> {
                entered.countDown();
                try { align(model, original, target); return "NOT_CANCELLED"; }
                catch (PocketForcedAlignment.Failure failure) { return failure.code; }
            });
            require(entered.await(5, TimeUnit.SECONDS), "Inference thread did not start");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!cancelled.isDone() && System.nanoTime() < deadline) {
                model.cancel();
                Thread.sleep(5);
            }
            require(cancelled.get(10, TimeUnit.SECONDS).equals("CAPTION_ALIGNMENT_CANCELLED"), "Active inference was not cancelled");
        }
        var recovered = align(model, original, target);
        require(recovered.status.equals("ALIGNED") && Arrays.equals(recovered.tokenStartFrames, reference.tokenStartFrames)
            && Arrays.equals(recovered.tokenEndFrames, reference.tokenEndFrames), "Cancelled session could not be reused safely");
        records.add(record("after_active_cancel", recovered, target));
    }

    public static void main(String[] args) throws Exception {
        require(args.length >= 6 && (args.length - 3) % 3 == 0,
            "Expected model, vocabulary, receipt, then language/WAV/reference-text triples");
        Path modelPath = Path.of(args[0]), vocabularyPath = Path.of(args[1]), receipt = Path.of(args[2]);
        Map<Integer, Integer> vocabulary = vocabulary(vocabularyPath);
        List<Fixture> fixtures = new ArrayList<>();
        for (int i = 3; i < args.length; i += 3) {
            Path path = Path.of(args[i + 1]);
            fixtures.add(new Fixture(args[i], path, args[i + 2], wave(path), target(args[i + 2], vocabulary)));
        }
        List<String> records = new ArrayList<>(), controls = new ArrayList<>(), failures = new ArrayList<>();
        long started = System.nanoTime();
        try (var model = new PocketForcedAlignment(modelPath.toAbsolutePath().toString(), 2)) {
            long loadMicros = (System.nanoTime() - started) / 1000;
            PocketForcedAlignment.Result first = null;
            for (Fixture fixture : fixtures) {
                var result = align(model, fixture.wave, fixture.target);
                System.out.println(fixture.language + " " + fixture.path.getFileName() + " " + result.status
                    + " gap=" + result.pathGap + " agreement=" + result.textAgreement + " minimumWord=" + result.minimumWordScore);
                if (result.status.equals("ALIGNED")) bounds(result, fixture.wave, fixture.target);
                else failures.add(fixture.path.getFileName() + ":" + result.status);
                if (first == null) first = result;
                records.add("{\"language\":" + json(fixture.language) + ",\"wav\":" + json(fixture.path.getFileName().toString())
                    + ",\"wavSha256\":" + json(digest(Files.readAllBytes(fixture.path))) + ",\"reference\":" + json(fixture.text)
                    + ",\"result\":" + record("provided_reference", result, fixture.target) + "}");
            }
            try {
                require(failures.isEmpty(), "Provided reference alignment failed: " + failures);
                Fixture firstFixture = fixtures.getFirst();
                var repeat = align(model, firstFixture.wave, firstFixture.target);
                require(repeat.status.equals("ALIGNED") && Arrays.equals(repeat.tokenStartFrames, first.tokenStartFrames)
                    && Arrays.equals(repeat.tokenEndFrames, first.tokenEndFrames), "Warm language alternation changed alignment");
                controls(model, firstFixture, vocabulary, first, controls);
                for (int i = 0; i < fixtures.size(); i += 2) {
                    Fixture fixture = fixtures.get(i);
                    String[] changed = fixture.text.split("\\s+");
                    changed[changed.length / 2] = "banana";
                    Target wrongWord = target(String.join(" ", changed), vocabulary);
                    var result = align(model, fixture.wave, wrongWord);
                    rejected(result, "TEXT_MISMATCH");
                    controls.add(record("single_word_substitution_" + fixture.language + "_" + fixture.path.getFileName(), result, wrongWord));
                }
                model.close();
                model.close();
                try { align(model, firstFixture.wave, firstFixture.target); throw new AssertionError("Closed model accepted work"); }
                catch (PocketForcedAlignment.Failure failure) {
                    require(failure.code.equals("CAPTION_ALIGNMENT_CLOSED"), "Closed model returned an unexpected failure");
                }
            } finally {
                Files.createDirectories(receipt.toAbsolutePath().getParent());
                Files.writeString(receipt, "{\n\"scope\":\"CPU_HOST_PRODUCTION_JNI_KNOWN_TEXT_CTC\",\n"
                    + "\"physicalDeviceQualified\":false,\n\"manuallyAnnotatedBoundaryAccuracyMeasured\":false,\n"
                    + "\"boundaryMeaning\":\"Known-text CTC target-state occupancy on a learned 20ms grid; not sample-accurate ground truth\",\n"
                    + "\"runtime\":" + json(PocketForcedAlignment.RUNTIME_ID) + ",\n\"singleResidentModel\":true,\n"
                    + "\"modelSha256\":" + json(digest(modelPath))
                    + ",\n\"vocabularySha256\":" + json(digest(vocabularyPath))
                    + ",\n\"modelLoadMicros\":" + loadMicros + ",\n\"records\":[" + String.join(",\n", records)
                    + "],\n\"controls\":[" + String.join(",\n", controls) + "]\n}\n");
            }
        }
        System.out.println("PASS: " + fixtures.size() + " provided references, warm reuse, mismatch, silence, "
            + "source-domain timing, cancellation recovery and closed-handle checks.");
    }
}
