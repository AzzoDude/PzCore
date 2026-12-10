package com.pzcore.agent.api;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.method.MethodSignature;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.reflect.AccessFlag;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipFile;

/**
 * Index of every method declared by {@code zombie/} classes in the game jar, keyed by
 * method name + parameter descriptor. Used to resolve static hook targets, whose declaring
 * class cannot be derived from the hook signature alone.
 */
public final class GameApiIndex {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final int MAX_CLASS_BYTES = 4 << 20;

    public static final GameApiIndex EMPTY = new GameApiIndex(Map.of());

    private final Map<String, List<TargetMethod>> bySignature;

    private GameApiIndex(Map<String, List<TargetMethod>> bySignature) {
        var copy = new HashMap<String, List<TargetMethod>>();
        bySignature.forEach((key, methods) -> copy.put(key, List.copyOf(methods)));
        this.bySignature = Map.copyOf(copy);
    }

    public record TargetMethod(
            String className, String methodName, String params, String descriptor, boolean isStatic) {}

    public static GameApiIndex load(AgentLogger logger) {
        try {
            var jar = GameJarLocator.findGameJar();
            return jar == null ? EMPTY : fromJar(jar);
        } catch (Throwable t) {
            logger.log("game index unavailable: " + t.getClass().getName());
            return EMPTY;
        }
    }

    /**
     * Reading and parsing fan out across cores only for large indexes (many classes and many
     * megabytes); below that, thread and random-access overheads lose to sequential streaming.
     * Merge order is preserved either way.
     */
    private static final int PARALLEL_MIN_ENTRIES = 512;

    private static final long PARALLEL_MIN_BYTES = 8L << 20;

    private record EntryRef(String className, String entryName, long size) {}

    public static GameApiIndex fromJar(Path jar) throws IOException {
        List<EntryRef> refs;
        try (var file = new ZipFile(jar.toFile())) {
            refs = zombieEntries(file);
        }
        var parsed = parseEntries(jar, refs);
        var bySignature = new HashMap<String, List<TargetMethod>>();
        for (var targets : parsed) {
            for (var target : targets) {
                add(bySignature, target);
            }
        }
        return new GameApiIndex(bySignature);
    }

    private static List<EntryRef> zombieEntries(ZipFile file) {
        var refs = new ArrayList<EntryRef>();
        var entries = file.entries();
        while (entries.hasMoreElements()) {
            var entry = entries.nextElement();
            var name = entry.getName();
            if (!name.startsWith("zombie/") || !name.endsWith(".class") || name.startsWith("META-INF/")) {
                continue;
            }
            if (entry.getSize() > MAX_CLASS_BYTES) {
                continue;
            }
            refs.add(new EntryRef(name.substring(0, name.length() - ".class".length()), name, entry.getSize()));
        }
        return refs;
    }

    /**
     * Reads and parses the given entries. Large jars are split into contiguous slices balanced
     * by uncompressed size, one task per core, each with its own {@link ZipFile}; results merge
     * in entry order.
     */
    private static List<List<TargetMethod>> parseEntries(Path jar, List<EntryRef> refs) throws IOException {
        var totalBytes = refs.stream().mapToLong(EntryRef::size).sum();
        if (refs.size() < PARALLEL_MIN_ENTRIES || totalBytes < PARALLEL_MIN_BYTES) {
            return List.of(parseSlice(jar, refs));
        }
        var workers = Math.min(Runtime.getRuntime().availableProcessors(), refs.size());
        var slices = slicesBySize(refs, workers, totalBytes);
        try (ExecutorService pool = Executors.newFixedThreadPool(workers)) {
            var futures = new ArrayList<Future<List<TargetMethod>>>(slices.size());
            for (var slice : slices) {
                futures.add(pool.submit(() -> parseSlice(jar, slice)));
            }
            var parsed = new ArrayList<List<TargetMethod>>(futures.size());
            for (var future : futures) {
                parsed.add(await(future));
            }
            return parsed;
        }
    }

    /** Contiguous slices balanced by uncompressed size (at most roughly one per worker). */
    private static List<List<EntryRef>> slicesBySize(List<EntryRef> refs, int workers, long totalBytes) {
        var targetBytes = Math.max(1, (totalBytes + workers - 1) / workers);
        var slices = new ArrayList<List<EntryRef>>();
        var current = new ArrayList<EntryRef>();
        var currentBytes = 0L;
        for (var ref : refs) {
            current.add(ref);
            currentBytes += Math.max(ref.size(), 0);
            if (currentBytes >= targetBytes && slices.size() < workers - 1) {
                slices.add(current);
                current = new ArrayList<>();
                currentBytes = 0;
            }
        }
        if (!current.isEmpty()) {
            slices.add(current);
        }
        return slices;
    }

    private static List<TargetMethod> await(Future<List<TargetMethod>> future) throws IOException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted while indexing game jar", e);
        } catch (ExecutionException e) {
            var cause = e.getCause();
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException("failed to index game jar", cause);
        }
    }

    private static List<TargetMethod> parseSlice(Path jar, List<EntryRef> refs) throws IOException {
        var targets = new ArrayList<TargetMethod>();
        try (var file = new ZipFile(jar.toFile())) {
            for (var ref : refs) {
                var entry = file.getEntry(ref.entryName());
                if (entry == null) {
                    continue;
                }
                byte[] bytes;
                try (var in = file.getInputStream(entry)) {
                    bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
                }
                if (bytes.length > MAX_CLASS_BYTES) {
                    continue;
                }
                targets.addAll(methodsOf(bytes, ref.className()));
            }
        }
        return targets;
    }

    /** Indexable methods of one class; empty when the class cannot be parsed. */
    private static List<TargetMethod> methodsOf(byte[] bytes, String className) {
        try {
            var targets = new ArrayList<TargetMethod>();
            for (var method : CLASS_FILE.parse(bytes).methods()) {
                var methodName = method.methodName().stringValue();
                if (methodName.startsWith("<")) {
                    continue;
                }
                var descriptor = method.methodType().stringValue();
                targets.add(new TargetMethod(
                        className,
                        methodName,
                        MethodSignature.parse(descriptor).params(),
                        descriptor,
                        method.flags().has(AccessFlag.STATIC)));
            }
            return targets;
        } catch (Throwable _) {
            return List.of();
        }
    }

    public static GameApiIndex of(List<TargetMethod> methods) {
        var bySignature = new HashMap<String, List<TargetMethod>>();
        for (var method : methods) {
            add(bySignature, method);
        }
        return new GameApiIndex(bySignature);
    }

    private static void add(Map<String, List<TargetMethod>> bySignature, TargetMethod target) {
        bySignature
                .computeIfAbsent(target.methodName() + target.params(), key -> new ArrayList<>())
                .add(target);
    }

    public List<TargetMethod> find(List<String> methodNames, String params) {
        var result = new ArrayList<TargetMethod>();
        for (var name : methodNames) {
            result.addAll(bySignature.getOrDefault(name + params, List.of()));
        }
        return result;
    }

    public boolean isEmpty() {
        return bySignature.isEmpty();
    }
}
