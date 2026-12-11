package com.pzcore.sdk.gradle;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.gradle.api.Project;
import org.jetbrains.annotations.Nullable;

/**
 * Ordered mod list configured with the nested {@code mods {}} block:
 *
 * <pre>{@code
 * pzCore {
 *     mods {
 *         local(file("../mods/library"))
 *         modProject(project(":mods:alpha"))
 *         self()
 *         workshop("Some Workshop Mod", "1234567890")
 *         workshop("2345678901", false)
 *     }
 * }
 * }</pre>
 *
 * <p>Call order is load order: {@code prepareRunDir} installs the entries in the same order
 * and writes that order to {@code default.txt}. A disabled entry is skipped entirely, so it
 * does not occupy a position. Entries configured through the legacy flat settings
 * ({@code pzCore.mods}, {@code pzCore.workshopMods}, {@code pzCore.workshopIds}) and the
 * nested {@code workshop {}} block are appended after this list, keeping their previous
 * order.
 */
public final class PzModsExtension {
    /** Where a mod comes from: a folder, this project, a sibling Gradle project, or Workshop. */
    public enum Kind {
        LOCAL,
        SELF,
        PROJECT,
        WORKSHOP
    }

    /**
     * One configured mod. Disabled entries are kept in the configured list but filtered out
     * of the install plan. {@code jarProject} is set for {@link Kind#SELF} and
     * {@link Kind#PROJECT}; its {@code jar} output is copied into the installed mod.
     */
    public record Entry(
            Kind kind,
            @Nullable Path modDir,
            @Nullable Project jarProject,
            @Nullable String workshopId,
            @Nullable String workshopLabel,
            String tag,
            boolean enabled) {}

    private final Project owner;
    private final List<Entry> entries = new ArrayList<>();
    private Consumer<Project> jarDependency = ignored -> {};

    PzModsExtension(Project owner) {
        this.owner = owner;
    }

    /** Registers the callback that makes the run tasks depend on a mod project's {@code jar}. */
    void setJarDependency(Consumer<Project> jarDependency) {
        this.jarDependency = jarDependency;
    }

    List<Entry> entries() {
        return List.copyOf(entries);
    }

    /** Adds a mod folder copied as-is into the dev cache. */
    public void local(Object directory) {
        local(directory, true);
    }

    /** Adds a mod folder; {@code false} skips it entirely. */
    public void local(Object directory, boolean enabled) {
        entries.add(new Entry(Kind.LOCAL, owner.file(directory).toPath(), null, null, null, "local", enabled));
    }

    /** Adds this project's mod from {@code <projectDir>/mod} together with its built jar. */
    public void self() {
        self(owner.file("mod"));
    }

    /** Adds this project's mod from {@code modDir} together with its built jar. */
    public void self(Object modDir) {
        self(modDir, true);
    }

    /** Adds this project's mod from {@code modDir}; {@code false} skips it entirely. */
    public void self(Object modDir, boolean enabled) {
        addProject(Kind.SELF, owner, owner.file(modDir).toPath(), "self", enabled);
    }

    /** Adds a sibling Gradle project's mod from {@code <projectDir>/mod}; its jar is built first. */
    public void modProject(Project project) {
        modProject(project, true);
    }

    /** Adds a sibling Gradle project's mod; {@code false} skips it entirely. */
    public void modProject(Project project, boolean enabled) {
        addProject(Kind.PROJECT, project, project.file("mod").toPath(), "project " + project.getPath(), enabled);
    }

    /** Alias for {@link #modProject(Project)}: {@code project(project(":mods:alpha"))}. */
    public void project(Project project) {
        modProject(project);
    }

    /** Alias for {@link #modProject(Project, boolean)}. */
    public void project(Project project, boolean enabled) {
        modProject(project, enabled);
    }

    /** Adds a Workshop item by published file ID, enabled by default. */
    public void workshop(String workshopId) {
        workshop(workshopId, true);
    }

    /** Adds a Workshop item by published file ID; {@code false} skips it entirely. */
    public void workshop(String workshopId, boolean enabled) {
        addWorkshop(null, workshopId, enabled);
    }

    /** Adds a named Workshop item, enabled by default. */
    public void workshop(String name, String workshopId) {
        workshop(name, workshopId, true);
    }

    /** Adds a named Workshop item; {@code false} skips it entirely. */
    public void workshop(String name, String workshopId, boolean enabled) {
        addWorkshop(name, workshopId, enabled);
    }

    private void addProject(Kind kind, Project project, Path modDir, String tag, boolean enabled) {
        if (enabled) {
            // The callback waits for the java plugin, so this also works when the sibling
            // project has not been configured yet (the usual root-project case).
            jarDependency.accept(project);
        }
        entries.add(new Entry(kind, modDir, enabled ? project : null, null, null, tag, enabled));
    }

    private void addWorkshop(@Nullable String name, String workshopId, boolean enabled) {
        var id = workshopId.trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("workshop id must not be blank");
        }
        var label = name == null || name.isBlank() ? null : name.trim();
        entries.add(new Entry(Kind.WORKSHOP, null, null, id, label, "workshop " + id, enabled));
    }
}
