package com.pzcore.agent;

import com.pzcore.agent.api.GameApiIndex;
import com.pzcore.agent.hotswap.HotReload;
import com.pzcore.agent.mods.LoadedMods;
import com.pzcore.agent.mods.ModLoader;
import com.pzcore.agent.mods.ModSignatures;
import com.pzcore.agent.transform.HookInjector;
import com.pzcore.agent.transform.PzCoreTransformer;
import com.pzcore.agent.transform.TransformStats;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/**
 * JVM agent entry point for PzCore: the composition root that wires logging, mod loading,
 * the transformer, and statistics together.
 *
 * <p>Loaded through {@code -javaagent:pz-agent.jar} (premain) or the attach API
 * (agentmain). A guarded transformer injects mod hooks into {@code zombie/} game classes.
 *
 * <p>This agent supports Java 25 only. It is compiled for Java 25 bytecode, so older
 * JVMs reject it before {@code premain}/{@code agentmain} run; newer JVMs are rejected
 * explicitly at startup.
 *
 * <p>{@link #hookFailed(Throwable)} is part of the generated-bytecode contract: injected
 * hooks call it when a hook throws, so its name and descriptor must not change.
 */
public final class PzCoreAgent {
    private static final AgentLogger LOG = AgentLogger.stderr();
    private static final int SUPPORTED_JAVA_VERSION = 25;
    private static final String ENABLED_PROPERTY = "pzcore.agent.enabled";
    private static final String MODS_PROPERTY = "pzcore.mods";
    private static final String REQUIRE_SIGNED_PROPERTY = "pzcore.mods.requireSigned";
    private static final int MAX_ARGS_LENGTH = 256;
    private static final int MAX_HOOK_FAILURES = 5;
    private static final int MAX_MOD_JARS = 512;
    private static final Pattern COMMA_SEPARATOR = Pattern.compile(",");

    private enum State {
        NEW,
        STARTING,
        RUNNING,
        DISABLED
    }

    private record Outcome(State state, String message) {}

    private static final String FLAVOR = manifestValue("PzCore-Flavor", "sdk");
    private static final String FLAVOR_TITLE =
            manifestValue("Implementation-Title", "workshop".equals(FLAVOR) ? "PzCore" : "PzCore SDK");

    private static final AtomicReference<State> STATE = new AtomicReference<>(State.NEW);
    private static final AtomicInteger HOOK_FAILURES = new AtomicInteger();
    // Retained for the lifetime of the process so appended JarFiles stay open.
    private static final List<JarFile> MOD_JARS = new ArrayList<>();

    private PzCoreAgent() {}

    public static void premain(String args, Instrumentation inst) {
        start(args, inst);
    }

    public static void agentmain(String args, Instrumentation inst) {
        start(args, inst);
    }

    private static void start(String args, Instrumentation inst) {
        if (!STATE.compareAndSet(State.NEW, State.STARTING)) {
            return;
        }

        var startedAt = TransformStats.isEnabled() ? System.nanoTime() : 0L;
        try {
            var outcome = evaluate(args);
            if (outcome.state() == State.RUNNING) {
                registerTransformer(inst);
            }
            LOG.log(outcome.message());
            STATE.set(outcome.state());
            if (TransformStats.isEnabled()) {
                LOG.log("premain: " + ((System.nanoTime() - startedAt) / 1_000_000) + " ms");
            }
        } catch (Throwable t) {
            STATE.set(State.DISABLED);
            LOG.log("initialization failed: " + t.getClass().getName() + messageSuffix(t));
        }
    }

    private static void registerTransformer(Instrumentation inst) {
        if (inst == null) {
            return;
        }
        var mods = ModLoader.load(modsDirs(), () -> GameApiIndex.load(LOG), LOG);
        var hotReloadDir = hotReloadDir();
        var freshHookBytes = new ConcurrentHashMap<String, byte[]>();
        var knownHookClasses = new HashSet<String>();
        mods.registry().all().values().forEach(hooks -> hooks.forEach(hook -> knownHookClasses.add(hook.hookClass())));
        var injector = new HookInjector(LOG, hookBytes(mods.jars(), hotReloadDir, freshHookBytes));
        var transformer = new PzCoreTransformer(
                mods.registry(),
                injector,
                new TransformStats(),
                LOG,
                self -> {
                    try {
                        inst.removeTransformer(self);
                    } catch (Throwable _) {
                        // Best-effort removal: the transformer is disabled either way.
                    }
                },
                (name, bytes) -> {
                    // A debugger redefined a mod class: remember its fresh bytes for the next
                    // retransplant and queue its target classes for reload.
                    if (knownHookClasses.contains(name)) {
                        freshHookBytes.put(name, bytes);
                        HotReload.enqueueHookClass(name);
                    }
                });
        // Register the transformer before resolving any hook class: resolving a hook
        // loads its referenced game classes, and classes loaded before the transformer
        // exists can never be injected (the transformer cannot retransform). Registered as
        // retransformable so hot reload can retransplant already-loaded game classes.
        inst.addTransformer(transformer, true);
        if (hotReloadDir == null) {
            appendModJars(inst, mods.jars());
            warnInstanceHooks(mods.registry());
        } else {
            startHotReload(mods, hotReloadDir, inst);
        }
        if (TransformStats.isEnabled()) {
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(() -> LOG.log("stats: " + transformer.stats()), "pzcore-stats"));
        }
        if (!mods.registry().isEmpty()) {
            LOG.log("hooks: " + mods.registry().size() + " target classes");
        }
    }

    private static String manifestValue(String name, String fallback) {
        try {
            var resources = PzCoreAgent.class.getClassLoader().getResources("META-INF/MANIFEST.MF");
            while (resources.hasMoreElements()) {
                var value = new java.util.jar.Manifest(resources.nextElement().openStream())
                        .getMainAttributes()
                        .getValue(name);
                if (value != null) {
                    return value;
                }
            }
        } catch (Throwable _) {
            // Fall through to the fallback below.
        }
        return fallback;
    }

    private static Path hotReloadDir() {
        var value = System.getProperty(HotReload.PROPERTY);
        if ("workshop".equals(FLAVOR)) {
            if (value != null && !value.isBlank()) {
                LOG.log("hot reload: disabled in PzCore workshop agent");
            }
            return null;
        }
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Path.of(value);
        } catch (InvalidPathException _) {
            LOG.log("hot reload: invalid directory " + value);
            return null;
        }
    }

    private static void startHotReload(LoadedMods mods, Path classesDir, Instrumentation inst) {
        try {
            var urls = new ArrayList<URL>();
            urls.add(classesDir.toUri().toURL());
            for (var jar : mods.jars()) {
                urls.add(jar.toUri().toURL());
            }
            var loader = new URLClassLoader(urls.toArray(URL[]::new), PzCoreAgent.class.getClassLoader());
            HotReload.enable(LOG, inst);
            HotReload.registerAll(
                    mods.registry().all().values().stream()
                            .flatMap(List::stream)
                            .toList(),
                    loader);
            HotReload.watch(classesDir, urls.toArray(URL[]::new), mods.registry());
            LOG.log("hot reload: watching " + classesDir);
        } catch (Throwable t) {
            LOG.log("hot reload unavailable: " + t.getClass().getName());
        }
    }

    /**
     * Resolves hook class bytes for override transplants. Order: bytes recorded from a
     * debugger redefinition, then (in hot-reload mode) the watched classes directory, then
     * mod jars (not yet appended when the transformer is registered), then the system class
     * loader (game jar and already-appended mod jars). Outside hot-reload mode results are
     * cached per class; in hot-reload mode the classes directory and recorded bytes are
     * re-read on every transform so recompiles are picked up.
     */
    private static Function<String, byte[]> hookBytes(List<Path> jars, Path hotReloadDir, Map<String, byte[]> fresh) {
        if (hotReloadDir != null) {
            return internalName -> {
                var recorded = fresh.get(internalName);
                if (recorded != null) {
                    return recorded;
                }
                var entry = internalName + ".class";
                var file = hotReloadDir.resolve(entry);
                if (Files.isRegularFile(file)) {
                    try (var in = Files.newInputStream(file)) {
                        var bytes = readCapped(in);
                        if (bytes != null) {
                            return bytes;
                        }
                    } catch (Throwable _) {
                        // Fall through to jars / system class loader.
                    }
                }
                return readFromJarsAndSystem(jars, entry);
            };
        }
        var cache = new ConcurrentHashMap<String, Optional<byte[]>>();
        return internalName -> cache.computeIfAbsent(
                        internalName, name -> Optional.ofNullable(readFromJarsAndSystem(jars, name + ".class")))
                .orElse(null);
    }

    private static byte[] readFromJarsAndSystem(List<Path> jars, String entry) {
        for (var jar : jars) {
            try (var file = new JarFile(jar.toFile())) {
                var zipEntry = file.getEntry(entry);
                if (zipEntry == null) {
                    continue;
                }
                try (var in = file.getInputStream(zipEntry)) {
                    var bytes = readCapped(in);
                    if (bytes != null) {
                        return bytes;
                    }
                }
            } catch (Throwable _) {
                // Try the next jar / the system class loader.
            }
        }
        try (var in = ClassLoader.getSystemResourceAsStream(entry)) {
            if (in != null) {
                return readCapped(in);
            }
        } catch (Throwable _) {
            // Unavailable: the transplant logs and skips the hook.
        }
        return null;
    }

    private static byte[] readCapped(InputStream in) throws IOException {
        var bytes = in.readNBytes((1 << 20) + 1);
        return bytes.length <= (1 << 20) ? bytes : null;
    }

    /** Instance patches run only through the hot-reload dispatcher; say so in direct mode. */
    private static void warnInstanceHooks(com.pzcore.agent.hooks.HookRegistry registry) {
        for (var hooks : registry.all().values()) {
            for (var hook : hooks) {
                if (hook.isOverride()) {
                    continue;
                }
                try {
                    var owner = Class.forName(
                            hook.hookClass().replace('/', '.'), false, PzCoreAgent.class.getClassLoader());
                    var type = java.lang.invoke.MethodType.fromMethodDescriptorString(
                            hook.hookDescriptor(), owner.getClassLoader());
                    var method = owner.getMethod(hook.hookMethod(), type.parameterArray());
                    if (!Modifier.isStatic(method.getModifiers())) {
                        LOG.log("instance hook " + hook.hookClass().replace('/', '.') + "#" + hook.hookMethod()
                                + " requires hot reload (pzcore.hotReload) - not run in direct mode");
                    }
                } catch (Throwable _) {
                    // Class/method not loadable here; discovery already reported it.
                }
            }
        }
    }

    static void appendModJars(Instrumentation inst, List<Path> jars) {
        appendModJars(inst, jars, MAX_MOD_JARS, Boolean.getBoolean(REQUIRE_SIGNED_PROPERTY));
    }

    static void appendModJars(Instrumentation inst, List<Path> jars, int maxJars, boolean requireSigned) {
        var appended = 0;
        for (var jar : jars) {
            if (appended >= maxJars) {
                LOG.log("mod limit reached, skipping " + jar.getFileName());
                break;
            }
            var state = ModSignatures.check(jar);
            if (state == ModSignatures.State.INVALID) {
                LOG.log("mod " + jar.getFileName() + " not appended: invalid signature");
                continue;
            }
            if (state == ModSignatures.State.UNREADABLE) {
                LOG.log("mod " + jar.getFileName() + " not appended: unreadable");
                continue;
            }
            if (state == ModSignatures.State.UNSIGNED) {
                if (requireSigned) {
                    LOG.log("mod " + jar.getFileName() + " not appended: unsigned");
                    continue;
                }
                LOG.log("mod " + jar.getFileName() + ": unsigned");
            } else {
                LOG.log("mod " + jar.getFileName() + ": signed");
            }
            try {
                var file = new JarFile(jar.toFile());
                inst.appendToSystemClassLoaderSearch(file);
                MOD_JARS.add(file);
                appended++;
                LOG.log("mod loaded: " + jar.getFileName());
            } catch (Throwable t) {
                LOG.log("mod " + jar.getFileName() + " not appended: "
                        + t.getClass().getName());
            }
        }
    }

    private static List<Path> modsDirs() {
        var value = System.getProperty(MODS_PROPERTY);
        if (value != null && !value.isBlank()) {
            var dirs = new ArrayList<Path>();
            var start = 0;
            while (start <= value.length()) {
                var end = value.indexOf(';', start);
                if (end < 0) {
                    end = value.length();
                }
                var trimmed = value.substring(start, end).trim();
                if (!trimmed.isEmpty()) {
                    try {
                        var dir = Path.of(trimmed);
                        if (isAllowedModsDir(dir)) {
                            dirs.add(dir);
                        } else {
                            LOG.log("mods dir ignored in PzCore workshop agent: " + dir);
                        }
                    } catch (InvalidPathException _) {
                        // Skip unparseable entries.
                    }
                }
                start = end + 1;
            }
            return dirs;
        }
        var zomboid = Path.of(System.getProperty("user.home"), "Zomboid");
        return List.of(zomboid.resolve("mods"));
    }

    /** Workshop flavor may only load mods from Workshop content or a Zomboid/mods store. */
    private static boolean isAllowedModsDir(Path dir) {
        if (!"workshop".equals(FLAVOR)) {
            return true;
        }
        var normalized = dir.toString().replace('\\', '/');
        return normalized.contains("/workshop/content/") || normalized.endsWith("/Zomboid/mods");
    }

    private static Outcome evaluate(String args) {
        if (isDisabled(args)) {
            return new Outcome(State.DISABLED, "disabled");
        }

        var feature = Runtime.version().feature();
        if (feature != SUPPORTED_JAVA_VERSION) {
            return new Outcome(
                    State.DISABLED,
                    "not started: Java " + SUPPORTED_JAVA_VERSION + " is required, but this JVM is Java " + feature);
        }

        return new Outcome(State.RUNNING, "loaded (args=" + sanitize(args) + ") [" + FLAVOR_TITLE + "]");
    }

    private static boolean isDisabled(String args) {
        return "false".equalsIgnoreCase(System.getProperty(ENABLED_PROPERTY)) || disablesInArgs(args);
    }

    private static boolean disablesInArgs(String args) {
        if (args == null || args.isEmpty()) {
            return false;
        }

        var prefix = args.substring(0, Math.min(args.length(), MAX_ARGS_LENGTH));
        return COMMA_SEPARATOR.splitAsStream(prefix).anyMatch(PzCoreAgent::disablesInPart);
    }

    private static boolean disablesInPart(String part) {
        var sep = part.indexOf('=');
        return sep >= 0
                && part.substring(0, sep).trim().equalsIgnoreCase("enabled")
                && part.substring(sep + 1).trim().equalsIgnoreCase("false");
    }

    private static String sanitize(String args) {
        if (args == null) {
            return "null";
        }

        var length = Math.min(args.length(), MAX_ARGS_LENGTH);
        var sb = new StringBuilder(length + 3);
        for (var i = 0; i < length; i++) {
            var c = args.charAt(i);
            sb.append(Character.isISOControl(c) ? '?' : c);
        }
        if (args.length() > MAX_ARGS_LENGTH) {
            sb.append("...");
        }
        return sb.toString();
    }

    private static String messageSuffix(Throwable t) {
        var msg = t.getMessage();
        return msg == null ? "" : ": " + msg;
    }

    /** Called from injected hook guards when a mod hook throws. Descriptor must not change. */
    public static void hookFailed(Throwable throwable) {
        try {
            var count = HOOK_FAILURES.incrementAndGet();
            if (count <= MAX_HOOK_FAILURES) {
                LOG.log("hook failed: " + throwable.getClass().getName());
            }
        } catch (Throwable _) {
            // Must never throw into injected game code.
        }
    }
}
