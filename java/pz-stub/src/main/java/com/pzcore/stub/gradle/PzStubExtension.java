package com.pzcore.stub.gradle;

import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/**
 * Configuration for the PzCore stub plugin. Defaults: the game directory comes from the
 * {@code pzcore.gameDir} project property or the {@code PZ_GAME_DIR} environment variable
 * (auto-detected via Steam/GOG when neither is set), and stubs are written to
 * {@code build/generated/pzcore-stubs/zombie.jar}.
 */
public abstract class PzStubExtension {
    /** Directory of the Project Zomboid install (the folder containing {@code projectzomboid.jar}). */
    public abstract Property<String> getGameDir();

    /** Jar that receives the harvested API stubs. */
    public abstract RegularFileProperty getOutputJar();
}
