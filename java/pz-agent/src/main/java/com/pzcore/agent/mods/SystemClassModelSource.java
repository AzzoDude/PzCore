package com.pzcore.agent.mods;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.util.Optional;

/** {@link ClassModelSource} backed by the system class loader. */
final class SystemClassModelSource implements ClassModelSource {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 1 << 20;

    @Override
    public Optional<ClassModel> load(String internalName) {
        try (InputStream in = ClassLoader.getSystemResourceAsStream(internalName + ".class")) {
            if (in == null) {
                return Optional.empty();
            }
            var bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
            if (bytes.length > MAX_CLASS_BYTES) {
                return Optional.empty();
            }
            return Optional.of(CLASS_FILE.parse(bytes));
        } catch (Throwable _) {
            return Optional.empty();
        }
    }
}
