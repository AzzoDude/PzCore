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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Loads mod jars from a directory (or a single jar), discovers their hooks and binds them to
 * targets. Skipped hooks are returned in {@link LoadedMods#skipped()} and mirrored to the
 * logger; the game API index is built lazily, only when a static hook needs it.
 *
 * <p>Jar discovery (the IO- and parse-heavy part) fans out across cores for many-jar scans;
 * resolution stays sequential so diagnostics and hook order are exactly as if scanned serially.
 */
public final class ModLoader {
    /** Discovery runs in parallel at or above this many jars. */
    private static final int PARALLEL_JARS = 4;

    /** Shared inflation budget for one scan of a mods tree; each jar also has its own cap. */
    private static final long MAX_TOTAL_INFLATED_BYTES = 256L << 20;

    private ModLoader() {}

    public static LoadedMods load(Path path) {
        return load(path == null ? List.of() : List.of(path));
    }

    public static LoadedMods load(Path path, Supplier<GameApiIndex> indexSupplier) {
        return load(path == null ? List.of() : List.of(path), indexSupplier, AgentLogger.stderr());
    }

    public static LoadedMods load(List<Path> paths) {
        return load(paths, () -> GameApiIndex.load(AgentLogger.stderr()), AgentLogger.stderr());
    }

    public static LoadedMods load(List<Path> paths, Supplier<GameApiIndex> indexSupplier) {
        return load(paths, indexSupplier, AgentLogger.stderr());
    }

    public static LoadedMods load(List<Path> paths, Supplier<GameApiIndex> indexSupplier, AgentLogger logger) {
        if (paths == null || paths.isEmpty()) {
            return LoadedMods.EMPTY;
        }
        var skipped = new ArrayList<LoadedMods.Skipped>();
        var hooks = new HashMap<String, List<MethodHook>>();
        var jars = new ArrayList<Path>();

        List<Path> jarPaths;
        try {
            jarPaths = ModScanner.jars(paths);
        } catch (IOException e) {
            var root = paths.getFirst();
            skipped.add(new LoadedMods.Skipped(root, "", "", "", e.getClass().getName()));
            jarPaths = List.of();
        }

        var discoveries = discoverAll(jarPaths, new AtomicLong(MAX_TOTAL_INFLATED_BYTES));
        var resolver = new HookResolver(new SystemClassModelSource(), indexSupplier);
        for (var i = 0; i < jarPaths.size(); i++) {
            var discovery = discoveries.get(i);
            skipped.addAll(discovery.skipped());
            var resolved = 0;
            for (var candidate : discovery.candidates()) {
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
                    case HookResolver.Resolution.Ignored ignored -> {}
                }
            }
            if (resolved > 0) {
                jars.add(jarPaths.get(i));
            }
        }

        skipped.forEach(skip -> logger.log(skip.message()));
        var registry = hooks.isEmpty() ? HookRegistry.EMPTY : new HookRegistry(hooks);
        return new LoadedMods(registry, jars, skipped);
    }

    /** Discovers every jar (in parallel for many jars), preserving jar order in the results. */
    private static List<HookDiscovery.Result> discoverAll(List<Path> jarPaths, AtomicLong budget) {
        if (jarPaths.size() < PARALLEL_JARS) {
            return jarPaths.stream()
                    .map(jar -> HookDiscovery.discover(jar, budget))
                    .toList();
        }
        var workers = Math.min(Runtime.getRuntime().availableProcessors(), jarPaths.size());
        try (var pool = Executors.newFixedThreadPool(workers)) {
            var futures = new ArrayList<Future<HookDiscovery.Result>>(jarPaths.size());
            for (var jar : jarPaths) {
                futures.add(pool.submit(() -> HookDiscovery.discover(jar, budget)));
            }
            var discoveries = new ArrayList<HookDiscovery.Result>(futures.size());
            for (var i = 0; i < futures.size(); i++) {
                discoveries.add(await(futures.get(i), jarPaths.get(i)));
            }
            return discoveries;
        }
    }

    private static HookDiscovery.Result await(Future<HookDiscovery.Result> future, Path jar) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed(jar, e);
        } catch (ExecutionException e) {
            return failed(jar, e.getCause());
        }
    }

    private static HookDiscovery.Result failed(Path jar, Throwable cause) {
        var reason = cause == null ? "unknown" : cause.getClass().getName();
        return new HookDiscovery.Result(List.of(), List.of(new LoadedMods.Skipped(jar, "", "", "", reason)));
    }
}
