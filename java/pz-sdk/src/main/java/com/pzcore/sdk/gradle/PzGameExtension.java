package com.pzcore.sdk.gradle;

import java.io.File;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/**
 * Gradle-side configuration for running Project Zomboid with the PzCore agent.
 *
 * <p>Everything needed to launch the game (agent jar, mod directories, hot-reload
 * classes directory, window size, extra JVM args) is configured here in the build
 * script instead of by editing the game's {@code ProjectZomboid64.json}. The launcher
 * config is only read for its defaults (classpath, main class, base VM args); the
 * agent entry is supplied by this extension. Defaults come from the matching
 * {@code pz*} Gradle properties where one exists.
 */
public abstract class PzGameExtension {
    /** Game install directory (convention: the {@code pzSdk.gameDir} value). */
    public abstract Property<String> getGameDir();

    /** Agent jar passed as {@code -javaagent:}. Default: {@code ~/Zomboid/PzCore/pz-agent.jar} (see {@code -PpzAgentJar}). */
    public abstract Property<File> getAgentJar();

    /** Whether hot reload is enabled for this run. Default: true (see {@code -PpzHotReload}, empty disables). */
    public abstract Property<Boolean> getHotReload();

    /** Classes directory the compile-on-save watcher recompiles into and the agent watches. */
    public abstract Property<File> getHotReloadDir();

    /** Extra mod directories appended to the dev cache mods dir (see {@code -PpzWorkshopIds} for Workshop mods). */
    public abstract ListProperty<File> getMods();

    /** Steam Workshop item IDs to enable for dev runs (see {@code -PpzWorkshopIds=111,222}). */
    public abstract ListProperty<String> getWorkshopIds();

    /** Extra JVM arguments appended after the launcher config's own VM args. */
    public abstract ListProperty<String> getJvmArgs();

    /** Window width for the isolated dev cache options. Default: 1280 (see {@code -PpzWidth}). */
    public abstract Property<String> getWidth();

    /** Window height for the isolated dev cache options. Default: 720 (see {@code -PpzHeight}). */
    public abstract Property<String> getHeight();

    /** Isolated game cache directory ({@code -cachedir}). Default: project-local {@code Zomboid/}. */
    public abstract Property<File> getCacheDir();
}
