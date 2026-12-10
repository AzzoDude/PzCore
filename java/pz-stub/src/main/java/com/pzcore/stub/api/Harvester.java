package com.pzcore.stub.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Extracts original (not stubbed) game classes to a directory for inspection or decompilation. */
public final class Harvester {
    private Harvester() {}

    public static int harvest(GameJar jar, Set<String> classNames, Path outputDir) throws IOException {
        var written = 0;
        for (var name : classNames) {
            if (!isSafeName(name)) {
                continue;
            }
            var bytes = jar.read(name);
            if (bytes.isEmpty()) {
                continue;
            }
            var target = outputDir.resolve(name + ".class");
            var parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(target, bytes.get());
            written++;
        }
        return written;
    }

    static boolean isSafeName(String internalName) {
        if (internalName == null || internalName.isBlank() || internalName.indexOf('\\') >= 0) {
            return false;
        }
        var start = 0;
        while (start <= internalName.length()) {
            var end = internalName.indexOf('/', start);
            if (end < 0) {
                end = internalName.length();
            }
            var segment = internalName.substring(start, end);
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return false;
            }
            start = end + 1;
        }
        return true;
    }
}
