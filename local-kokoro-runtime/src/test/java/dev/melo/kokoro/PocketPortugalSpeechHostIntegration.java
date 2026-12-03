package dev.melo.kokoro;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs the Android JNI entry points against the real Portuguese Pocket pack on a host JVM. */
public final class PocketPortugalSpeechHostIntegration {
    public static void main(String[] args) throws Exception {
        ShortBuffer source = ByteBuffer.wrap(Files.readAllBytes(Path.of(args[1])))
                .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();
        float[] reference = new float[source.remaining()];
        for (int i = 0; i < reference.length; i++) reference[i] = source.get() / 32768f;

        try (PocketPortugalSpeech voice = new PocketPortugalSpeech(args[0], reference, 2)) {
            AtomicInteger blocks = new AtomicInteger();
            voice.stream("Bom dia. Podemos conversar em português.", samples -> {
                blocks.incrementAndGet();
                return false;
            });
            if (blocks.get() != 1) throw new AssertionError("Cancelled stream emitted another block");

            AtomicInteger shortFrames = new AtomicInteger();
            voice.stream("Sim.", samples -> {
                shortFrames.addAndGet(samples.length);
                return true;
            });
            // The earlier renderer accepted a premature stop and delivered only 7,680 frames.
            if (shortFrames.get() < 6 * 1920) throw new AssertionError("Short Portuguese word ended prematurely");

            AtomicInteger audible = new AtomicInteger();
            voice.stream("Hoje vou a Ponta Delgada visitar a minha família.", samples -> {
                for (float value : samples) {
                    if (!Float.isFinite(value)) throw new AssertionError("Invalid PCM");
                    if (Math.abs(value) > .001f) audible.incrementAndGet();
                }
                return true;
            });
            if (audible.get() < 2400) throw new AssertionError("No sustained speech after restart");
        }
    }
}
