package dev.melo.kokoro;

import static dev.melo.kokoro.StreamingAsrNativeIntegration.json;
import static dev.melo.kokoro.StreamingAsrNativeIntegration.require;
import static dev.melo.kokoro.StreamingAsrNativeIntegration.run;
import static dev.melo.kokoro.StreamingAsrNativeIntegration.timings;
import static dev.melo.kokoro.StreamingAsrNativeIntegration.wave;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

/** Real bilingual PCM through one resident Nemotron model, without a forced input language. */
public final class StreamingAsrAutomaticLanguagesIntegration {
    private static String strings(String[] values) {
        return "[" + String.join(", ", Arrays.stream(values).map(StreamingAsrNativeIntegration::json).toList()) + "]";
    }

    public static void main(String[] args) throws Exception {
        require(args.length == 11, "Expected pack, encoder, decoder, joiner, tokens, chunk, English wav/prefix, French wav/prefix, receipt");
        Path pack = Path.of(args[0]), receipt = Path.of(args[10]);
        Path work = receipt.toAbsolutePath().getParent().resolve("automatic-native-work");
        Files.createDirectories(work);
        Path[] fixtures = {Path.of(args[6]), Path.of(args[8])};
        String[] prefixes = {args[7], args[9]};
        float[][] audio = {wave(fixtures[0]), wave(fixtures[1])};
        StreamingAsr.Result[] streamed = new StreamingAsr.Result[2];
        String[] records = new String[2];
        try (var model = new StreamingAsr(pack.resolve(args[1]).toString(), pack.resolve(args[2]).toString(),
            pack.resolve(args[3]).toString(), pack.resolve(args[4]).toString(), "nemo_transducer", "cpu", "auto",
            work.toString(), work.toString(), 2, Integer.parseInt(args[5]), .65f)) {
            // Alternate both speakers before repeating with a different capture
            // packet size. The prepared model is never recreated or forced to a locale.
            for (int pass = 0; pass < 4; ++pass) {
                int index = pass % 2;
                if (pass > 0) model.reset("auto");
                require(!model.evidence().executionVerified && model.evidence().acceptedAudioFrames == 0,
                    "A new capture inherited another language's execution state");
                int[] updates = {0};
                var result = run(model, audio[index], pass < 2 ? 640 : 32000, updates);
                timings(result, audio[index].length);
                require(result.text.toLowerCase(Locale.ROOT).startsWith(prefixes[index].toLowerCase(Locale.ROOT)),
                    "Automatic multilingual recognition did not transcribe the expected fixture language");
                var evidence = model.evidence();
                require(evidence.executionVerified && evidence.actualProvider.equals("cpu") && evidence.completedChunks > 0,
                    "Automatic recognition did not complete on the selected CPU runtime");
                for (long count : evidence.completedComponentRuns) require(count > 0, "Missing Nemotron component execution");
                require(Arrays.stream(evidence.sampledAcceleratorKernels).sum() == 0, "CPU execution cannot qualify an accelerator");
                if (pass < 2) {
                    require(updates[0] > 1, "Automatic recognition did not provide incremental text");
                    streamed[index] = result;
                    records[index] = "    {\"wav\": " + json(fixtures[index].toString())
                        + ", \"text\": " + json(result.text) + ", \"tokens\": " + strings(result.tokens)
                        + ", \"tokenEmissionSeconds\": " + Arrays.toString(result.timestampsSeconds)
                        + ", \"segmentStartSeconds\": " + result.segmentStartSeconds
                        + ", \"acceptedRealFrames\": " + result.acceptedAudioFrames
                        + ", \"audioSeconds\": " + result.acceptedAudioFrames / 16000.0
                        + ", \"partialUpdates\": " + updates[0]
                        + ", \"execution\": " + json(evidence.toString()) + "}";
                } else {
                    var earlier = streamed[index];
                    require(result.text.equals(earlier.text) && Arrays.equals(result.tokens, earlier.tokens)
                        && Arrays.equals(result.timestampsSeconds, earlier.timestampsSeconds)
                        && result.segmentStartSeconds == earlier.segmentStartSeconds,
                        "Language alternation or capture packet size changed the native transcript/timeline");
                }
            }
            model.reset("auto");
            var empty = model.finish();
            require(empty.text.isEmpty() && empty.acceptedAudioFrames == 0 && !model.evidence().executionVerified,
                "An empty automatic capture retained a previous language or transcript");
        }
        Files.writeString(receipt, "{\n  \"scope\": \"CPU_HOST_PRODUCTION_JNI_AUTOMATIC_LANGUAGES_ONLY\",\n"
            + "  \"physicalDeviceQualified\": false,\n  \"runtime\": " + json(StreamingAsr.RUNTIME_ID)
            + ",\n  \"prompt\": \"auto\",\n  \"singleResidentModel\": true,\n  \"chunkInvariant\": true,\n"
            + "  \"timingProvenance\": \"TOKEN_EMISSION_NOT_ACOUSTIC_WORD_BOUNDARIES\",\n"
            + "  \"detectedLanguageEvidenceAvailable\": false,\n  \"streams\": [\n"
            + String.join(",\n", records) + "\n  ]\n}\n");
        System.out.println("Production JNI automatic English/French recognition passed with one resident CPU model.");
    }
}
