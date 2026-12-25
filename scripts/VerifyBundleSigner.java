import java.io.OutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.jar.JarFile;

/** Verify every bundle payload entry against the same approved leaf certificate as the APKs. */
public final class VerifyBundleSigner {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[1].matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("An approved SHA-256 certificate fingerprint is required");
        }
        var expected = HexFormat.of().parseHex(args[1]);
        var digest = MessageDigest.getInstance("SHA-256");
        var names = new HashSet<String>();
        String signatureFile = null;
        String signatureBlock = null;
        int payloads = 0;
        try (var jar = new JarFile(Path.of(args[0]).toFile(), true)) {
            for (var entries = jar.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                var name = entry.getName();
                if (!names.add(name)) throw new SecurityException("Duplicate bundle entry");
                if (entry.isDirectory()) {
                    if (entry.getSize() != 0) throw new SecurityException("Unexpected directory payload");
                    continue;
                }
                if (name.equals("META-INF/MANIFEST.MF")) continue;
                var upper = name.toUpperCase(Locale.ROOT);
                if (upper.matches("META-INF/[A-Z0-9_-]{1,8}\\.SF")) {
                    if (signatureFile != null) throw new SecurityException("Multiple bundle signature files");
                    signatureFile = upper.substring(0, upper.lastIndexOf('.'));
                    continue;
                }
                if (upper.matches("META-INF/[A-Z0-9_-]{1,8}\\.(RSA|DSA|EC)")) {
                    if (signatureBlock != null) throw new SecurityException("Multiple bundle signature blocks");
                    signatureBlock = upper.substring(0, upper.lastIndexOf('.'));
                    continue;
                }
                // JarFile determines each entry's signers only after verifying its complete byte stream.
                try (var input = jar.getInputStream(entry)) {
                    input.transferTo(OutputStream.nullOutputStream());
                }
                var signers = entry.getCodeSigners();
                if (signers == null || signers.length != 1) throw new SecurityException("Unsigned or multiply signed bundle payload");
                var leaf = signers[0].getSignerCertPath().getCertificates().get(0);
                if (!MessageDigest.isEqual(expected, digest.digest(leaf.getEncoded()))) {
                    throw new SecurityException("Bundle certificate differs from the approved release identity");
                }
                payloads++;
            }
        }
        if (payloads == 0 || signatureFile == null || !signatureFile.equals(signatureBlock)
                || !names.contains("META-INF/MANIFEST.MF") || !names.contains("base/manifest/AndroidManifest.xml")) {
            throw new SecurityException("Bundle signing metadata or base manifest is incomplete");
        }
        System.out.println(payloads);
    }
}
