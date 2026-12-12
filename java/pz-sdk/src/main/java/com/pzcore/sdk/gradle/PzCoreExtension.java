package com.pzcore.sdk.gradle;

import java.io.File;
import org.gradle.api.Action;
import org.gradle.api.plugins.ExtensionAware;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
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
 *
 * <p>Registered under the {@code pzCore} name; the legacy {@code pzGame} name is kept
 * as an alias to the same instance for one release.
 */
public abstract class PzCoreExtension implements ExtensionAware {
    /**
     * Game install directory. When unset, the install is auto-detected through the Steam and
     * GOG libraries (convention: the {@code pzSdk.gameDir} value, itself optional).
     */
    public abstract Property<String> getGameDir();

    /**
     * Agent jar passed as {@code -javaagent:}. Default: {@code <cacheDir>/PzCore/pz-agent.jar}
     * (project-local {@code Zomboid/PzCore/pz-agent.jar} unless {@code cacheDir} is changed).
     * Override with {@code -PpzAgentJar}.
     */
    public abstract Property<File> getAgentJar();

    /**
     * Whether hot reload is enabled for this run. Default: true. {@code -PpzHotReload=false}
     * or an empty value disables it; any other value is treated as a classes directory.
     */
    public abstract Property<Boolean> getHotReload();

    /**
     * Classes directory the compile-on-save watcher recompiles into and the agent watches.
     * Default: {@code build/classes/java/main}. A non-boolean {@code -PpzHotReload} value
     * overrides it.
     */
    public abstract Property<File> getHotReloadDir();

    /**
     * Legacy flat local-mod list. Prefer the ordered {@link #mods(Action)} block, which also
     * covers project mods, this project's own mod, and Workshop items. Entries from this list
     * are appended after the {@code mods {}} block.
     */
    public abstract ListProperty<File> getMods();

    /**
     * Ordered mod list; declaration order is load order (the order written to
     * {@code default.txt}). Supports {@code local(...)}, {@code self(...)},
     * {@code modProject(...)}/{@code project(...)} and {@code workshop(...)}:
     *
     * <pre>{@code
     * pzCore {
     *     mods {
     *         local(file("../mods/library"))
     *         modProject(project(":mods:alpha"))
     *         self()
     *         workshop("Some Workshop Mod", "1234567890")
     *         workshop("2345678901", false) // skipped
     *     }
     * }
     * }</pre>
     */
    public void mods(Action<? super PzModsExtension> action) {
        action.execute(modsSpec);
    }

    private PzModsExtension modsSpec;

    PzModsExtension modsSpec() {
        return modsSpec;
    }

    void setModsSpec(PzModsExtension modsSpec) {
        this.modsSpec = modsSpec;
    }

    /** Steam Workshop item IDs installed for dev runs (see {@code -PpzWorkshopIds=111,222}). Plain IDs; prefer the named {@link #getWorkshopMods()} entries for readability. */
    public abstract ListProperty<String> getWorkshopIds();

    /**
     * Named Steam Workshop items to install for dev runs: readable label to published
     * file ID. The label is shown in logs before download; after install the name from
     * the mod's own {@code mod.info} wins. Merged with {@link #getWorkshopIds()}.
     */
    public abstract MapProperty<String, String> getWorkshopMods();

    /** Adds a named Workshop item, e.g. {@code workshopMod("Some Mod", "1234567890")}. */
    public void workshopMod(String name, String workshopId) {
        getWorkshopMods().put(name.trim(), workshopId.trim());
    }

    private PzWorkshopExtension workshop;

    /**
     * Workshop mods as a nested block, e.g.
     * {@code workshop { mod("Some Mod", "1234567890"); id("2345678901") }}.
     * Merged with {@link #getWorkshopMods()} and {@link #getWorkshopIds()}.
     * Registered as the {@code workshop} nested extension by the plugin.
     */
    public PzWorkshopExtension getWorkshop() {
        return workshop;
    }

    void setWorkshop(PzWorkshopExtension workshop) {
        this.workshop = workshop;
    }

    /**
     * Extra JVM arguments appended after the launcher config's own VM args and before
     * the agent arguments. A user {@code -Xmx}/{@code -Xms} replaces the launcher's;
     * the arguments the game requires to run cannot be overridden here.
     */
    public abstract ListProperty<String> getJvmArgs();

    /** Window width for the isolated dev cache options. Default: 1280 (see {@code -PpzWidth}). */
    public abstract Property<String> getWidth();

    /** Window height for the isolated dev cache options. Default: 720 (see {@code -PpzHeight}). */
    public abstract Property<String> getHeight();

    /** Isolated game cache directory ({@code -cachedir}). Default: project-local {@code Zomboid/}. */
    public abstract Property<File> getCacheDir();

    /**
     * JVM home used to launch the game in {@code runGame}. Unset by default: the toolchain
     * launcher (or the game's bundled JRE when no launcher is present) runs the game. Set
     * this to a JetBrains Runtime home (for example an IntelliJ IDEA {@code jbr} directory)
     * to enable live reload of faithful override hooks: the SDK then also passes
     * {@code -XX:+AllowEnhancedClassRedefinition}. Convention: {@code -PpzJavaHome}.
     */
    public abstract Property<String> getJavaHome();
}
