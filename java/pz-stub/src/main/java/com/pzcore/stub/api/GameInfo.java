package com.pzcore.stub.api;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.util.ArrayList;

/**
 * Game build version and git revision, read from the constants of {@code zombie.core.Core}'s
 * static initializer. Best effort: unknown fields stay empty when the game changes shape.
 */
public record GameInfo(String version, String revision) {
    public static final GameInfo UNKNOWN = new GameInfo("", "");

    static final String CORE_CLASS = "zombie/core/Core";
    private static final String GAME_VERSION = "zombie/core/GameVersion";
    private static final ClassFile CLASS_FILE = ClassFile.of();

    public static GameInfo read(GameJar jar) throws IOException {
        return jar.read(CORE_CLASS).map(GameInfo::parse).orElse(UNKNOWN);
    }

    static GameInfo parse(byte[] coreClass) {
        try {
            var version = "";
            var revision = "";
            for (var method : CLASS_FILE.parse(coreClass).methods()) {
                if (!method.methodName().stringValue().equals("<clinit>")) {
                    continue;
                }
                var code = method.code().orElse(null);
                if (code == null) {
                    continue;
                }
                var numbers = new ArrayList<Integer>();
                var suffix = new StringBuilder();
                var collecting = false;
                String lastString = null;
                for (var element : code) {
                    if (element instanceof NewObjectInstruction created
                            && created.className().asInternalName().equals(GAME_VERSION)) {
                        collecting = true;
                        numbers.clear();
                        suffix.setLength(0);
                    } else if (element instanceof ConstantInstruction constant) {
                        var value = constant.constantValue();
                        if (value instanceof Integer number) {
                            if (collecting) {
                                numbers.add(number);
                            }
                        } else if (value instanceof String text) {
                            lastString = text;
                            if (collecting) {
                                suffix.append(text);
                            }
                        }
                    } else if (element instanceof InvokeInstruction invoke
                            && invoke.name().stringValue().equals("<init>")
                            && invoke.owner().asInternalName().equals(GAME_VERSION)) {
                        if (collecting && numbers.size() >= 3 && version.isEmpty()) {
                            version = numbers.get(0) + "." + numbers.get(1) + "." + numbers.get(2) + suffix;
                        }
                        collecting = false;
                    } else if (element instanceof FieldInstruction field
                            && field.name().stringValue().equals("gitRevision")
                            && revision.isEmpty()
                            && lastString != null) {
                        revision = lastString;
                    }
                }
            }
            return new GameInfo(version, revision);
        } catch (Throwable _) {
            return UNKNOWN;
        }
    }
}
