import java.io.File;
import java.util.*;
import org.jf.dexlib2.*;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.writer.pool.DexPool;

// Partition each input dex separately so no output can exceed its reference budget.
class Partition {
    static String owner(String type) {
        if (type.startsWith("Lorg/apache/poi/") || type.startsWith("Lcom/tom_roush/")) return "documents";
        if (type.startsWith("Lorg/maplibre/")) return "maps";
        for (String name : new String[] {"ImageCompanion", "ImageStudioClient", "ImageStudioModels", "ImageJobsKt"}) {
            String prefix = "Ldev/chungjungsoo/gptmobile/studio/" + name;
            if (type.equals(prefix + ";") || type.startsWith(prefix + "$")) return "base";
        }
        if (type.startsWith("Ldev/chungjungsoo/gptmobile/studio/")) return "images";
        return "base";
    }

    public static void main(String[] args) throws Exception {
        var counts = new HashMap<String,Integer>();
        for (int i = 1; i < args.length; i++) {
            var dex = DexFileFactory.loadDexFile(new File(args[i]), null);
            var groups = new TreeMap<String,DexPool>();
            for (ClassDef cls : dex.getClasses()) {
                groups.computeIfAbsent(owner(cls.getType()), k -> new DexPool(dex.getOpcodes())).internClass(cls);
            }
            for (var entry : groups.entrySet()) {
                String name = entry.getKey();
                int n = counts.merge(name, 1, Integer::sum);
                File dir = new File(args[0], name);
                dir.mkdirs();
                entry.getValue().writeTo(new org.jf.dexlib2.writer.io.FileDataStore(
                    new File(dir, "classes" + (n == 1 ? "" : Integer.toString(n)) + ".dex")));
            }
        }
    }
}
