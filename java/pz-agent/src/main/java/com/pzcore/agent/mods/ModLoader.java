package com.pzcore.agent.mods;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.api.GameApiIndex;
import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Supplier;

/**
 * Loads mod jars from a directory (or a single jar), discovers their hooks and binds them to
 * targets. Skipped hooks are returned in {@link LoadedMods#skipped()} and mirrored to the
 * logger; the game API index is built lazily, only when a static hook needs it.
 */
public final class ModLoader {
    private ModLoader() {}

    public static LoadedMods load(Path path) {
        return load(path, () -> GameApiIndex.load(AgentLogger.stderr()), AgentLogger.stderr());
    }

    public static LoadedMods load(Path path, Supplier<GameApiIndex> indexSupplier) {
        return load(path, indexSupplier, AgentLogger.stderr());
    }

    public static LoadedMods load(Path path, Supplier<GameApiIndex> indexSupplier, AgentLogger logger) {
        if (path == null) {
            return LoadedMods.EMPTY;
        }
        var skipped = new ArrayList<LoadedMods.Skipped>();
        var hooks = new HashMap<String, List<MethodHook>>();
        var jars = new ArrayList<Path>();

        List<Path> jarPaths;
        try {
            jarPaths = ModScanner.jars(path);
        } catch (IOException e) {
            skipped.add(new LoadedMods.Skipped(path, "", "", "", e.getClass().getName()));
            jarPaths = List.of();
        }

        var resolver = new HookResolver(new SystemClassModelSource(), indexSupplier);
        for (var jar : jarPaths) {
            var resolved = 0;
            for (var candidate : HookDiscovery.discover(jar, skipped)) {
                switch (resolver.resolve(candidate)) {
                    case HookResolver.Resolution.Resolved result -> {
                        hooks.computeIfAbsent(result.targetClass(), key -> new ArrayList<>())
                                .add(result.hook());
                        resolved++;
                    }
                    case HookResolver.Resolution.Skipped skip ->
                        skipped.add(new LoadedMods.Skipped(
                                candidate.jar(),
                                candidate.hookClass(),
                                candidate.hookMethod(),
                                candidate.hookDescriptor(),
                                skip.reason()));
                }
            }
            if (resolved > 0) {
                jars.add(jar);
            }
        }

        skipped.forEach(skip -> logger.log(skip.message()));
        var registry = hooks.isEmpty() ? HookRegistry.EMPTY : new HookRegistry(hooks);
        return new LoadedMods(registry, jars, skipped);
    }
}
