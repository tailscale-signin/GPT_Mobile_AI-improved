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

    private static int[] wordInterval(PocketForcedAlignment.Result result, Target target, int word) {
        int start = Integer.MAX_VALUE, end = -1;
        for (int i = 0; i < target.tokens.length; ++i) {
            if (target.owners[i] == word) {
                start = Math.min(start, result.tokenStartFrames[i]);
                end = Math.max(end, result.tokenEndFrames[i]);
            }
        }
        return new int[]{start, end};
    }

    /** A real-model contract control; complete-window coordinates select a crop, not accuracy truth. */
    private static void openPrefix(PocketForcedAlignment model, Fixture fixture,
                                   PocketForcedAlignment.Result complete,
                                   Map<Integer, Integer> vocabulary, List<String> records) throws Exception {
        require(model.supports(PocketForcedAlignment.Capability.COMPLETE_WINDOW)
            && model.supports(PocketForcedAlignment.Capability.OPEN_PREFIX), "Endpoint capabilities are not explicit");
        int words = Math.min(PocketForcedAlignment.MAX_PREFIX_WORDS, fixture.target.words.length);
        if (words < 2) return;
        Target known = target(String.join(" ", Arrays.copyOf(fixture.target.words, words)), vocabulary);
        // Match PocketCaptionCapture's quarter-second cadence. A pending prefix
        // cannot publish a cue or advance the source anchor. Only additional real
        // samples may resolve it, never padding or a complete-source fallback.
        int step = fixture.wave.rate / 4;
        int initial = wordInterval(complete, fixture.target, 0)[1] + step;
        int limit = Math.min(Math.min(fixture.wave.samples.length - 1,
            fixture.wave.rate * PocketForcedAlignment.MAX_PREFIX_SECONDS),
            wordInterval(complete, fixture.target, words - 1)[0] - 1);
        if (initial > limit) return;
        String audioDigest = digest(fixture.path);
        int regular = initial;
        for (int cut = initial; cut <= limit;) {
            Wave partial = new Wave(Arrays.copyOf(fixture.wave.samples, cut), fixture.wave.rate);
            PocketForcedAlignment.Result result = model.alignPrefix(partial.samples, partial.rate,
                known.tokens, known.owners, 0, false);
            int count = result.tokenStartFrames.length;
            Target accepted = known;
            if (result.status.equals("ALIGNED")) {
                require(count > 0 && count < known.tokens.length, "Partial PCM forced a future known-source token");
                int last = known.owners[count - 1];
                require(last >= 0, "Open prefix ended on a separator");
                for (int i = count; i < known.owners.length; ++i)
                    require(known.owners[i] != last, "Open prefix published an unfinished source word");
                accepted = new Target(Arrays.copyOf(known.tokens, count), Arrays.copyOf(known.owners, count),
                    Arrays.copyOf(known.words, last + 1));
                bounds(result, partial, accepted);
                require(result.tokenEndFrames[count - 1] <= cut - partial.rate * 160 / 1000,
                    "Live prefix omitted its real acoustic right context");
            } else {
                require(count == 0 && result.tokenEndFrames.length == 0 && result.tokenScores.length == 0,
                    "Pending or rejected prefix exposed candidate spans");
            }
            records.add("{\"wav\":" + json(fixture.path.getFileName().toString())
                + ",\"sourceWavSha256\":" + json(audioDigest)
                + ",\"knownSource\":" + json(String.join(" ", known.words))
                + ",\"cropBasis\":\"COMPLETE_ALIGNMENT_CONTROL_NOT_GROUND_TRUTH\""
                + ",\"sourceStartFrame\":0,\"sourceEndFrame\":" + cut
                + ",\"finalSource\":false,\"result\":" + record("open_prefix_partial_pcm", result, accepted) + "}");
            if (result.status.equals("ALIGNED")) return;
            require(result.status.equals("PREFIX_PENDING") || result.status.equals("TEXT_MISMATCH"),
                "Unexpected live prefix failure: " + result.status);
            // The synchronous probe is idle after every result. Match the
            // capture's bounded off-cycle retry without skipping a regular crop.
            // One encoder frame of new real PCM may resolve an edge-sensitive
            // rejection. The regular quarter-second schedule stays unchanged.
            int retry = regular + fixture.wave.rate / 50;
            if (cut == regular && result.status.equals("TEXT_MISMATCH") && retry <= 2 * fixture.wave.rate) {
                cut = retry;
            } else {
                regular += step;
                cut = regular;
            }
        }
        throw new AssertionError("No stable complete word before the final known word or six-second limit");
    }

    private static String contextAttempt(String audioSha256, Target known, Target required,
                                         int first, int end, int startFrame, int endFrame,
                                         PocketForcedAlignment.Result result) throws Exception {
        return "{\"sourceWavSha256\":" + json(audioSha256)
            + ",\"knownSourceSha256\":" + json(digest(String.join(" ", known.words).getBytes(StandardCharsets.UTF_8)))
            + ",\"requiredSourceSha256\":" + json(digest(String.join(" ", required.words).getBytes(StandardCharsets.UTF_8)))
            + ",\"firstRequiredSourceWord\":" + first + ",\"endRequiredSourceWord\":" + end
            + ",\"sourceStartFrame\":" + startFrame + ",\"sourceEndFrame\":" + endFrame
            + ",\"result\":" + record("rolling_known_source", result, required) + "}";
    }

    private static boolean acousticRejection(PocketForcedAlignment.Result result) {
        return result.status.equals("TEXT_MISMATCH") || result.status.equals("NO_PATH")
            || result.status.equals("BOUNDARY_TRUNCATED");
    }

    /**
     * Verified publisher/generated PCM through a controlled bounded-context probe. Full-utterance
     * model bounds select reproducible crops only; they are not human boundary truth.
     * Crops deliberately begin/end inside neighboring words, with 20 ms perturbations.
     * Required central source words are unchanged and complete in every crop.
     * This probe does not reproduce the application's later-window recovery or retry an SDK-owned target.
     */
    private static void rollingNeighborhoods(PocketForcedAlignment model, Fixture fixture,
                                              PocketForcedAlignment.Result reference,
                                              Map<Integer, Integer> vocabulary, List<String> records,
                                              List<String> reconciliations) throws Exception {
        String[] words = fixture.target.words;
        String audioSha256 = digest(fixture.path);
        String sourceSha256 = digest(String.join(" ", words).getBytes(StandardCharsets.UTF_8));
        boolean sealedEligible = words.length <= 8 && fixture.text.length() <= 128
            && fixture.target.tokens.length <= PocketForcedAlignment.MAX_TARGET_TOKENS
            && fixture.wave.samples.length <= fixture.wave.rate * 8;
        PocketForcedAlignment.Result sealedResult = null;
        String sealedId = null;
        List<String> unqualified = new ArrayList<>();
        require(words.length >= 4, "Rolling source fixture needs central and neighboring words");
        int observed = 0;
        for (int group = 0; group < 2; ++group) {
            int first = 1 + group * 3, end = Math.min(words.length - 1, first + 4);
            if (end - first < 2) continue;
            String[] knownWords = Arrays.copyOfRange(words, first - 1, end + 1);
            Target known = target(String.join(" ", knownWords), vocabulary);
            Target required = target(String.join(" ", Arrays.copyOfRange(words, first, end)), vocabulary);
            require(known.words.length <= 8 && known.tokens.length <= PocketForcedAlignment.MAX_TARGET_TOKENS,
                "Rolling source fixture exceeds the production neighborhood budget");
            int[] before = wordInterval(reference, fixture.target, first - 1);
            int[] after = wordInterval(reference, fixture.target, end);
            int[] firstRequired = wordInterval(reference, fixture.target, first);
            int[] lastRequired = wordInterval(reference, fixture.target, end - 1);
            for (int shift : new int[]{-fixture.wave.rate / 50, fixture.wave.rate / 50}) {
                int start = Math.max(0, Math.min((before[0] + before[1]) / 2 + shift, firstRequired[0] - fixture.wave.rate / 100));
                int stop = Math.min(fixture.wave.samples.length, Math.max((after[0] + after[1]) / 2 + shift, lastRequired[1] + fixture.wave.rate / 100));
                int initialStart = start, initialStop = stop;
                Wave window = new Wave(Arrays.copyOfRange(fixture.wave.samples, start, stop), fixture.wave.rate);
                var result = model.alignNeighborhood(window.samples, window.rate, known.tokens, known.owners,
                    1, known.words.length - 1);
                String initialAttempt = contextAttempt(audioSha256, known, required, first, end, start, stop, result);
                String retryAttempt = "null";
                boolean widened = false;
                if (acousticRejection(result)) {
                    // Fixed stress probe: add at most 500 ms per original edge.
                    // Added audio can exceed the supplied neighboring labels and must
                    // still satisfy the native acoustic guards. This is separate from
                    // production's total edge allowance and sealed-source reconciliation.
                    int allowance = fixture.wave.rate / 2;
                    int widenedStart = Math.max(0, Math.min(start, start - allowance));
                    int widenedStop = Math.min(fixture.wave.samples.length, Math.max(stop, stop + allowance));
                    if (widenedStart < start || widenedStop > stop) {
                        start = widenedStart;
                        stop = widenedStop;
                        window = new Wave(Arrays.copyOfRange(fixture.wave.samples, start, stop), fixture.wave.rate);
                        result = model.alignNeighborhood(window.samples, window.rate, known.tokens, known.owners,
                            1, known.words.length - 1);
                        retryAttempt = contextAttempt(audioSha256, known, required, first, end, start, stop, result);
                        widened = true;
                    }
                }
                if (acousticRejection(result) && sealedEligible && sealedResult == null) {
                    // A separate once-only reconciliation of a sealed, complete short
                    // source. Use true recording endpoints and require every source
                    // word; the earlier cropped attempts remain failed observations.
                    sealedId = "sealed:" + fixture.path.getFileName();
                    sealedResult = align(model, fixture.wave, fixture.target);
                    String[] changed = words.clone();
                    changed[first] = changed[first].equals("banana") ? "coconut" : "banana";
                    Target wrongTarget = target(String.join(" ", changed), vocabulary);
                    var wrong = align(model, fixture.wave, wrongTarget);
                    reconciliations.add("{\"id\":" + json(sealedId)
                        + ",\"scope\":\"SEALED_COMPLETE_SOURCE_RECONCILIATION\""
                        + ",\"sourceWav\":" + json(fixture.path.getFileName().toString())
                        + ",\"sourceWavSha256\":" + json(audioSha256)
                        + ",\"sourceTextSha256\":" + json(sourceSha256)
                        + ",\"sealed\":true,\"completeSourceRetained\":true,\"sourceTruncated\":false"
                        + ",\"executedAfterCropRejection\":true,\"executionCount\":1"
                        + ",\"alignmentMode\":\"ALL_SOURCE_WORDS_MANDATORY\""
                        + ",\"leadingContextFrames\":0,\"trailingContextFrames\":0"
                        + ",\"sourceStartFrame\":0,\"sourceEndFrame\":" + fixture.wave.samples.length
                        + ",\"sourceWords\":" + words.length + ",\"sourceUtf16Characters\":" + fixture.text.length()
                        + ",\"sourceTokens\":" + fixture.target.tokens.length
                        + ",\"firstRequiredSourceWord\":0,\"endRequiredSourceWord\":" + words.length
                        + ",\"result\":" + record("sealed_complete_source", sealedResult, fixture.target)
                        + ",\"wrongMandatoryWordControl\":{\"sourceWordIndex\":" + first
                        + ",\"replacementWord\":" + json(changed[first])
                        + ",\"changedSourceTextSha256\":" + json(digest(String.join(" ", changed).getBytes(StandardCharsets.UTF_8)))
                        + ",\"result\":" + record("sealed_mandatory_word_substitution", wrong, wrongTarget) + "}}");
                    if (sealedResult.status.equals("ALIGNED")) bounds(sealedResult, fixture.wave, fixture.target);
                    if (!wrong.status.equals("TEXT_MISMATCH") || wrong.tokenStartFrames.length != 0
                        || wrong.tokenEndFrames.length != 0 || wrong.tokenScores.length != 0)
                        unqualified.add("sealed source accepted a substituted mandatory word");
                }
                boolean croppedAligned = result.status.equals("ALIGNED");
                boolean sealedCovers = acousticRejection(result) && sealedId != null;
                String qualification = croppedAligned ? "CROPPED_KNOWN_SOURCE"
                    : sealedCovers ? "SEALED_COMPLETE_SOURCE_RECONCILIATION" : "UNQUALIFIED";
                records.add("{\"sourceWav\":" + json(fixture.path.getFileName().toString())
                    + ",\"probeScope\":\"CONTROLLED_BOUNDED_CONTEXT\",\"productionSameTargetRecovery\":false"
                    + ",\"retryPolicy\":\"FIXED_EXTRA_CONTEXT_500MS\""
                    + ",\"initialSourceStartFrame\":" + initialStart + ",\"initialSourceEndFrame\":" + initialStop
                    + ",\"sourceStartFrame\":" + start + ",\"sourceEndFrame\":" + stop
                    + ",\"contextExpansionFrames\":" + (widened ? Math.max(initialStart - start, stop - initialStop) : 0)
                    + ",\"firstRequiredSourceWord\":" + first + ",\"endRequiredSourceWord\":" + end
                    + ",\"knownSourceWords\":" + known.words.length + ",\"windowShiftFrames\":" + shift
                    + ",\"initialAttempt\":" + initialAttempt + ",\"retryAttempt\":" + retryAttempt
                    + ",\"qualificationScope\":" + json(qualification)
                    + ",\"sealedReconciliationId\":" + (sealedCovers ? json(sealedId) : "null")
                    + ",\"result\":" + record("rolling_known_source", result, required) + "}");
                if (croppedAligned) bounds(result, window, required);
                else if (!sealedCovers || sealedResult == null || !sealedResult.status.equals("ALIGNED"))
                    unqualified.add("group=" + group + " shift=" + shift + " crop=" + result.status
                        + " sealed=" + (sealedResult == null ? "INELIGIBLE" : sealedResult.status));
                ++observed;
            }
        }
        require(observed >= 2, "No rolling source fixture was actually executed");
        require(unqualified.isEmpty(), "Known source has no complete qualified alignment: " + unqualified);
    }

    private static String timingComparison(String name, PocketForcedAlignment.Result analysis,
                                           PocketForcedAlignment.Result source, Target target) {
        List<String> differences = new ArrayList<>();
        for (int i = 0; i < target.tokens.length; ++i) {
            double start = source.tokenStartFrames[i] * 2.0 / 3 - analysis.tokenStartFrames[i];
            double end = source.tokenEndFrames[i] * 2.0 / 3 - analysis.tokenEndFrames[i];
            if (start != 0 || end != 0) {
                int owner = target.owners[i];
                differences.add("{\"tokenIndex\":" + i + ",\"tokenId\":" + target.tokens[i]
                    + ",\"wordOwner\":" + owner + ",\"word\":" + json(owner < 0 ? "" : target.words[owner])
                    + ",\"analysisStart\":" + analysis.tokenStartFrames[i] + ",\"analysisEnd\":" + analysis.tokenEndFrames[i]
                    + ",\"sourceStart\":" + source.tokenStartFrames[i] + ",\"sourceEnd\":" + source.tokenEndFrames[i]
                    + ",\"startDeltaAt16k\":" + start + ",\"endDeltaAt16k\":" + end + "}");
            }
        }
        return "{\"name\":" + json(name) + ",\"modelEmissionsCompared\":false,\"tokenDifferences\":["
            + String.join(",", differences) + "],\"analysisWords\":" + words(analysis, target)
            + ",\"sourceWords\":" + words(source, target) + "}";
    }

    private static Wave prepareAnalysisPcm(Wave source, Path directory) throws Exception {
        require(source.rate == 24000, "Expected 24 kHz comparison input");
        String executable = System.getProperty("pocket.alignment.resampleFixture");
        require(executable != null && Files.isRegularFile(Path.of(executable)), "Missing host resampling fixture");
        Files.createDirectories(directory);
        Path input = directory.resolve("comparison-24k.f32"), output = directory.resolve("comparison-analysis16k.f32");
        ByteBuffer bytes = ByteBuffer.allocate(source.samples.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float sample : source.samples) bytes.putFloat(sample);
        Files.write(input, bytes.array());
        Files.deleteIfExists(output);
        Process process = new ProcessBuilder(executable, input.toString(), output.toString())
            .redirectErrorStream(true).redirectOutput(directory.resolve("resample-fixture.log").toFile()).start();
        try {
            require(process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0,
                "Host resampling fixture did not complete");
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        }
        int frames = (source.samples.length * 2 + 2) / 3;
        require(Files.size(output) == (long) frames * 4, "Incorrect paired analysis PCM length");
        ByteBuffer data = ByteBuffer.wrap(Files.readAllBytes(output)).order(ByteOrder.LITTLE_ENDIAN);
        float[] samples = new float[frames];
        for (int i = 0; i < frames; ++i) {
            samples[i] = data.getFloat();
            require(Float.isFinite(samples[i]), "Nonfinite paired analysis PCM");
        }
        return new Wave(samples, 16000);
    }

    private static int expectedSourceFrame(int analysisFrame, int sourceFrames, boolean end) {
        return (int) Math.min(sourceFrames, ((long) analysisFrame * 3 + (end ? 1 : 0)) / 2);
    }

    private static void exactProjection(PocketForcedAlignment.Result analysis, PocketForcedAlignment.Result source,
                                        Target target) {
        require(analysis.inputSampleRate == 16000 && source.inputSampleRate == 24000
            && source.analysisFrames == analysis.inputFrames && source.analysisFrames == analysis.analysisFrames
            && source.emissionFrames == analysis.emissionFrames, "Paired analysis domain changed");
        for (int i = 0; i < target.tokens.length; ++i) {
            int expectedStart = expectedSourceFrame(analysis.tokenStartFrames[i], source.inputFrames, false);
            int expectedEnd = expectedSourceFrame(analysis.tokenEndFrames[i], source.inputFrames, true);
            require(source.tokenStartFrames[i] == expectedStart && source.tokenEndFrames[i] == expectedEnd,
                "Original-domain projection changed at token " + i + " id=" + target.tokens[i]
                    + " owner=" + target.owners[i] + ": expected [" + expectedStart + "," + expectedEnd
                    + "] actual [" + source.tokenStartFrames[i] + "," + source.tokenEndFrames[i] + "]");
        }
        for (int word = 0; word < target.words.length; ++word) {
            int[] a = wordInterval(analysis, target, word), b = wordInterval(source, target, word);
            require(b[0] == expectedSourceFrame(a[0], source.inputFrames, false)
                && b[1] == expectedSourceFrame(a[1], source.inputFrames, true),
                "Displayed word lost its original-domain acoustic interval: " + word);
        }
    }

    private static PocketForcedAlignment.Result withIntervals(PocketForcedAlignment.Result source, int[] starts, int[] ends) {
        return new PocketForcedAlignment.Result(source.status, starts, ends, source.tokenScores,
            source.inputSampleRate, source.inputFrames, source.analysisFrames, source.emissionFrames,
            source.pathScore, source.pathGap, source.textAgreement, source.minimumWordScore,
            source.inferenceMicros, source.alignmentMicros);
    }

    private static void projectionMustReject(String defect, PocketForcedAlignment.Result analysis,
                                            PocketForcedAlignment.Result changed, Target target) {
        boolean rejected = false;
        try { exactProjection(analysis, changed, target); }
        catch (AssertionError expected) { rejected = true; }
        require(rejected, "Original-domain oracle accepted " + defect);
    }

    private static void controls(PocketForcedAlignment model, Fixture fixture, Map<Integer, Integer> vocabulary,
                                 PocketForcedAlignment.Result reference, List<String> records, List<String> comparisons,
                                 List<String> projectionChecks, Path directory) throws Exception {
        Target target = fixture.target;
        Wave original = fixture.wave;
        var strictWindow = model.alignWindow(original.samples, original.rate, target.tokens, target.owners, 0, 0);
        require(strictWindow.status.equals(reference.status)
            && Arrays.equals(strictWindow.tokenStartFrames, reference.tokenStartFrames)
            && Arrays.equals(strictWindow.tokenEndFrames, reference.tokenEndFrames),
            "Zero-context streaming API changed strict whole-utterance alignment");
        records.add(record("zero_context_preserves_strict_alignment", strictWindow, target));
        for (int[] context : new int[][]{{-1, 0}, {0, -1}, {original.rate / 2 + 1, 0}, {0, original.rate / 2 + 1}}) {
            var invalid = model.alignWindow(original.samples, original.rate, target.tokens, target.owners, context[0], context[1]);
            rejected(invalid, "INVALID_AUDIO");
            require(invalid.inferenceMicros == 0 && invalid.alignmentMicros == 0, "Invalid edge context reached model inference");
        }
        var allContext = model.alignWindow(new float[16000], 16000, target.tokens, target.owners, 8000, 8000);
        rejected(allContext, "INVALID_AUDIO");
        require(allContext.inferenceMicros == 0, "All-context audio reached inference");
        Target repeated = target("go go later", vocabulary);
        var ambiguous = model.alignNeighborhood(original.samples, original.rate, repeated.tokens, repeated.owners, 1, 2);
        rejected(ambiguous, "AMBIGUOUS_SOURCE");
        require(ambiguous.inferenceMicros == 0, "Ambiguous source allocated acoustic inference");
        records.add(record("known_source_occurrence_ambiguity", ambiguous, target("go", vocabulary)));
        var escaped = model.alignNeighborhood(original.samples, original.rate, repeated.tokens, repeated.owners, 1, 4);
        rejected(escaped, "INVALID_TARGET");
        require(escaped.inferenceMicros == 0, "Escaping source range reached acoustic inference");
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
        Target shortPrefix = target("go later", vocabulary);
        var oversizedPrefix = model.alignPrefix(new float[96001], 16000, shortPrefix.tokens, shortPrefix.owners, 0, false);
        rejected(oversizedPrefix, "AUDIO_LIMIT");
        require(oversizedPrefix.inferenceMicros == 0, "Six-second prefix guard reached inference");
        Target excessivePrefix = target("go go go go go go go go go", vocabulary);
        var oversizedSource = model.alignPrefix(original.samples, original.rate, excessivePrefix.tokens, excessivePrefix.owners, 0, false);
        rejected(oversizedSource, "INVALID_TARGET");
        require(oversizedSource.inferenceMicros == 0, "Eight-word prefix guard reached inference");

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
        Wave pairedAnalysis = prepareAnalysisPcm(at24k, directory);
        // Adjacent calls analyze the same float32 PCM through the actual JNI.
        // This is separate from the fixed-logit C++ oracle: emissions themselves
        // are not captured, so their bitwise equality is not claimed here.
        var resampled = align(model, at24k, target);
        records.add(record("24k_interpolated_input", resampled, target));
        require(resampled.status.equals("ALIGNED"), "24 kHz real speech did not align");
        bounds(resampled, at24k, target);
        comparisons.add(timingComparison("different_waveforms_original16k_vs_filtered24k", reference, resampled, target));
        var paired = align(model, pairedAnalysis, target);
        records.add(record("paired_analysis16k_input", paired, target));
        require(paired.status.equals("ALIGNED"), "Paired analysis PCM did not align");
        bounds(paired, pairedAnalysis, target);
        comparisons.add(timingComparison("paired_analysis_pcm_original_domain_projection", paired, resampled, target));
        exactProjection(paired, resampled, target);

        projectionMustReject("missing 3/2 scaling", paired,
            withIntervals(resampled, paired.tokenStartFrames.clone(), paired.tokenEndFrames.clone()), target);
        int[] clippedStarts = resampled.tokenStartFrames.clone(), clippedEnds = resampled.tokenEndFrames.clone();
        int[] doubledStarts = resampled.tokenStartFrames.clone(), doubledEnds = resampled.tokenEndFrames.clone();
        for (int i = 0; i < target.tokens.length; ++i) {
            clippedStarts[i] = Math.min(clippedStarts[i], paired.inputFrames);
            clippedEnds[i] = Math.min(clippedEnds[i], paired.inputFrames);
            doubledStarts[i] = expectedSourceFrame(doubledStarts[i], resampled.inputFrames, false);
            doubledEnds[i] = expectedSourceFrame(doubledEnds[i], resampled.inputFrames, true);
        }
        require(!Arrays.equals(clippedEnds, resampled.tokenEndFrames), "Fixture must expose premature analysis-domain clipping");
        projectionMustReject("analysis-domain clipping", paired, withIntervals(resampled, clippedStarts, clippedEnds), target);
        projectionMustReject("double 3/2 scaling", paired, withIntervals(resampled, doubledStarts, doubledEnds), target);
        projectionChecks.add("{\"basis\":\"PAIRED_ANALYSIS_PCM\",\"modelEmissionsCompared\":false,"
            + "\"exactTokenProjection\":true,\"exactDisplayedWordProjection\":true,\"missingScalingRejected\":true,"
            + "\"analysisDomainClippingRejected\":true,\"doubleScalingRejected\":true,"
            + "\"inputPcmSha256\":" + json(digest(directory.resolve("comparison-24k.f32")))
            + ",\"analysisPcmSha256\":" + json(digest(directory.resolve("comparison-analysis16k.f32"))) + "}");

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
        List<String> comparisons = new ArrayList<>(), projectionChecks = new ArrayList<>(), rolling = new ArrayList<>();
        List<String> reconciliations = new ArrayList<>();
        List<String> prefixes = new ArrayList<>();
        long started = System.nanoTime();
        try (var model = new PocketForcedAlignment(modelPath.toAbsolutePath().toString(), 2)) {
            long loadMicros = (System.nanoTime() - started) / 1000;
            PocketForcedAlignment.Result first = null;
            for (Fixture fixture : fixtures) {
                var result = align(model, fixture.wave, fixture.target);
                System.out.println(fixture.language + " " + fixture.path.getFileName() + " " + result.status
                    + " gap=" + result.pathGap + " agreement=" + result.textAgreement + " minimumWord=" + result.minimumWordScore);
                if (result.status.equals("ALIGNED")) {
                    bounds(result, fixture.wave, fixture.target);
                    try {
                        rollingNeighborhoods(model, fixture, result, vocabulary, rolling, reconciliations);
                    } catch (AssertionError failure) {
                        failures.add(fixture.path.getFileName() + ":rolling_source:" + failure.getMessage());
                    }
                    try {
                        openPrefix(model, fixture, result, vocabulary, prefixes);
                    } catch (AssertionError failure) {
                        failures.add(fixture.path.getFileName() + ":open_prefix:" + failure.getMessage());
                    }
                }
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
                controls(model, firstFixture, vocabulary, first, controls, comparisons, projectionChecks,
                    receipt.toAbsolutePath().getParent());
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
                    + "],\n\"controls\":[" + String.join(",\n", controls)
                    + "],\n\"rollingNeighborhoods\":[" + String.join(",\n", rolling)
                    + "],\n\"sealedReconciliations\":[" + String.join(",\n", reconciliations)
                    + "],\n\"openPrefixControls\":[" + String.join(",\n", prefixes)
                    + "],\n\"timingComparisons\":[" + String.join(",\n", comparisons)
                    + "],\n\"sourceDomainProjection\":[" + String.join(",\n", projectionChecks) + "]\n}\n");
            }
        }
        System.out.println("PASS: " + fixtures.size() + " provided references, warm reuse, mismatch, silence, "
            + "known-source rolling evidence, open-prefix PCM controls and sealed-source reconciliation, source-domain timing, cancellation recovery and closed-handle checks.");
    }
}
