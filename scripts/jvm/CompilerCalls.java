import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.TreeSet;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.stream.Stream;
import org.objectweb.asm.*;

/** Reads already-compiled bytecode. No repository classes are loaded or executed. */
class CompilerCalls {
    static String key(String owner, String name, String descriptor) {
        return owner + "." + name + descriptor;
    }

    static String fingerprint(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static final long MAX_OUTPUT_BYTES = 512L * 1024 * 1024;

    static long outputLimit() {
        long limit = Long.parseLong(System.getProperty("compiler.calls.maxOutputBytes", Long.toString(MAX_OUTPUT_BYTES)));
        if (limit < 1 || limit > MAX_OUTPUT_BYTES) throw new IllegalArgumentException("Invalid compiled call extraction budget");
        return limit;
    }

    // Count encoded bytes before the staging file grows, not after extraction.
    static final class BoundedOutput extends FilterOutputStream {
        private long remaining;
        BoundedOutput(OutputStream out, long limit) { super(out); remaining = limit; }
        private void admit(int length) throws IOException {
            if (length > remaining) throw new IOException("Compiled call list exceeds the extraction budget");
        }
        @Override public void write(int value) throws IOException {
            admit(1);
            out.write(value);
            remaining--;
        }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, length, bytes.length);
            admit(length);
            out.write(bytes, offset, length);
            remaining -= length;
        }
    }

    public static void main(String[] roots) throws IOException {
        OutputStream bounded = new BoundedOutput(System.out, outputLimit());
        OutputStream transport = Boolean.getBoolean("compiler.calls.gzip")
            ? new java.util.zip.GZIPOutputStream(bounded) : bounded;
        var out = new BufferedWriter(new OutputStreamWriter(transport, StandardCharsets.UTF_8));
        for (String root : roots) {
            try (Stream<Path> files = Files.walk(Path.of(root))) {
                for (Path path : files.filter(p -> p.toString().endsWith(".class")).sorted().toList()) {
                    if (Files.size(path) > 8 * 1024 * 1024) throw new IOException("Oversize class");
                    var reader = new ClassReader(Files.readAllBytes(path));
                    reader.accept(new ClassVisitor(Opcodes.ASM9) {
                        final String owner = reader.getClassName();
                        String source;
                        int access;
                        String parent;
                        String[] interfaces;
                        @Override public void visit(int version, int flags, String name, String signature, String superName, String[] implemented) {
                            access = flags;
                            parent = superName == null ? "" : superName;
                            interfaces = implemented == null ? new String[0] : implemented;
                        }
                        @Override public void visitSource(String name, String debug) {
                            source = name;
                            var fields = new ArrayList<String>();
                            fields.add("T"); fields.add(owner); fields.add(source);
                            fields.add(Integer.toString(access)); fields.add(parent);
                            for (String implemented : interfaces) fields.add(implemented);
                            emit(fields.toArray(String[]::new));
                        }
                        boolean emit(String... fields) {
                            for (String s : fields) {
                                if (s == null || s.indexOf('\t') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) return false;
                            }
                            try { out.write(String.join("\t", fields)); out.newLine(); return true; }
                            catch (IOException e) { throw new UncheckedIOException(e); }
                        }
                        @Override public MethodVisitor visitMethod(int flags, String name, String descriptor, String signature, String[] exceptions) {
                            if (source == null) return null;
                            String caller = key(owner, name, descriptor);
                            if (!emit("M", caller, owner, source, Integer.toString(flags))) return null;
                            // Isolate each method's constant pool. Exclude debug tables and frames so
                            // unrelated edits and line moves do not change the method fingerprint.
                            var isolated = new ClassWriter(0);
                            isolated.visit(reader.readUnsignedShort(6), Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null);
                            var body = isolated.visitMethod(flags, name, descriptor, signature, exceptions);
                            return new MethodVisitor(Opcodes.ASM9, body) {
                                int line;
                                int firstLine = Integer.MAX_VALUE;
                                final TreeSet<Integer> sourceLines = new TreeSet<>();
                                @Override public void visitLineNumber(int n, Label at) {
                                    line = n;
                                    if (n > 0) {
                                        firstLine = Math.min(firstLine, n);
                                        sourceLines.add(n);
                                    }
                                }
                                @Override public void visitLocalVariable(String name, String desc, String sig, Label start, Label end, int slot) {}
                                @Override public void visitMethodInsn(int op, String target, String name, String desc, boolean itf) {
                                    super.visitMethodInsn(op, target, name, desc, itf);
                                    emit("C", key(target, name, desc), Integer.toString(line), Integer.toString(op));
                                }
                                @Override public void visitEnd() {
                                    super.visitEnd();
                                    isolated.visitEnd();
                                    for (int n : sourceLines) emit("N", Integer.toString(n));
                                    emit("L", Integer.toString(firstLine == Integer.MAX_VALUE ? 0 : firstLine), fingerprint(isolated.toByteArray()));
                                }
                            };
                        }
                    }, ClassReader.SKIP_FRAMES);
                }
            }
        }
        out.close();
        if (System.out.checkError()) throw new IOException("Compiled call output write failed");
    }
}
