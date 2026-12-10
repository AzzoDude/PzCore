package com.pzcore.agent.mods;

import java.lang.classfile.ClassModel;
import java.util.Optional;

/** Loads parsed class models by internal name; empty when the class is unavailable. */
@FunctionalInterface
interface ClassModelSource {
    Optional<ClassModel> load(String internalName);
}
