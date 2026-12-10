package com.pzcore.agent.mods;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.jar.JarFile;

/**
 * Reports whether a mod jar is signed. Signed jars are fully verified (every entry is read with
 * {@link JarFile} verification enabled), unsigned jars are reported as such, and a jar whose
 * signature does not match is reported as invalid.
 */
public final class ModSignatures {
    private ModSignatures() {}

    public enum State {
        UNSIGNED,
        SIGNED,
        INVALID,
        UNREADABLE
    }

    public static State check(Path jar) {
        try (var file = new JarFile(jar.toFile(), true)) {
            if (!hasSignature(file)) {
                return State.UNSIGNED;
            }
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                try (var in = file.getInputStream(entry)) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
            }
            return State.SIGNED;
        } catch (SecurityException _) {
            return State.INVALID;
        } catch (IOException _) {
            return State.UNREADABLE;
        }
    }

    private static boolean hasSignature(JarFile file) {
        var entries = file.entries();
        while (entries.hasMoreElements()) {
            var name = entries.nextElement().getName();
            if (name.startsWith("META-INF/") && name.endsWith(".SF")) {
                return true;
            }
        }
        return false;
    }
}
