package com.pzcore.agent.hotswap;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Dispatch table that lets mod hooks be replaced while the game runs.
 *
 * <p>In hot reload mode the injected game code calls a generated dispatcher method instead of
 * the hook method directly. The dispatcher forwards to the {@link MethodHandle} stored for its
 * hook, so a reload only swaps the handle: new hook bodies, new fields and new signatures run
 * without re-patching the game class. Hook classes are loaded by a fresh class loader on every
 * reload, so their static state resets like a mod restart.
 *
 * <p>Faithful override hooks have no dispatcher call to repoint (their bodies are transplanted
 * into the game class), so they reload by **retransplantation**: the watcher (or a debugger
 * redefinition recorded by the transformer) enqueues the changed hook class, and the drain
 * below calls {@link Instrumentation#retransformClasses(Class[])} on each affected target
 * class; the transformer re-runs the transplant from the cached original bytes with the fresh
 * hook bytes. That is only supported on JetBrains Runtime with enhanced class redefinition
 * ({@code -XX:+AllowEnhancedClassRedefinition}), which also accepts schema changes (new
 * synthetic fields/methods); elsewhere the change is logged and a game restart is required.
 *
 * <p>Everything here is fail-open: a dispatcher that cannot be generated falls back to the
 * original direct call, and a reload that fails keeps the previous handle/code.
 */
public final class HotReload {
    public static final String PROPERTY = "pzcore.hotReload";
    public static final String DISPATCH_METHOD = "call";

    private static final int MAX_DISPATCHERS = 4096;
    private static final long DEBOUNCE_MILLIS = 40L;
    private static final int MAX_PENDING_ATTEMPTS = 5;
    private static final ClassDesc SELF = ClassDesc.of("com.pzcore.agent.hotswap.HotReload");
    private static final ClassDesc METHOD_HANDLE = ClassDesc.of("java.lang.invoke.MethodHandle");
    private static final MethodTypeDesc HANDLE = MethodTypeDesc.of(METHOD_HANDLE, ConstantDescs.CD_int);
    private static final AtomicReferenceArray<MethodHandle> HANDLES = new AtomicReferenceArray<>(MAX_DISPATCHERS);
    private static final Map<String, Dispatcher> DISPATCHERS = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT_ID = new AtomicInteger();
    private static final Set<String> PENDING_HOOKS = ConcurrentHashMap.newKeySet();
    private static final Map<String, Integer> APPLIED_HASHES = new ConcurrentHashMap<>();
    private static volatile boolean active;
    private static volatile AgentLogger logger = AgentLogger.stderr();
    private static volatile Instrumentation instrumentation;
    private static volatile boolean enhanced;

    private record Dispatcher(int id, ClassDesc owner) {}

    private HotReload() {}

    public static void enable(AgentLogger log) {
        enable(log, null);
    }

    /** Enables hot reload and records the instrumentation handle used for retransplantation. */
    public static void enable(AgentLogger log, Instrumentation inst) {
        logger = log;
        instrumentation = inst;
        enhanced = detectEnhancedRedefinition();
        active = true;
        if (inst != null) {
            logger.log(
                    enhanced
                            ? "hot reload: enhanced class redefinition available (JetBrains Runtime)"
                                    + " - faithful override hooks reload live"
                            : "hot reload: faithful override hooks need JetBrains Runtime with"
                                    + " -XX:+AllowEnhancedClassRedefinition to reload live (restart to apply changes)");
        }
    }

    /** Whether this JVM accepts schema-changing redefinition (JetBrains Runtime + flag). */
    static boolean enhancedRedefinition(List<String> jvmArgs, String vendor) {
        return vendor != null
                && vendor.contains("JetBrains")
                && jvmArgs != null
                && jvmArgs.contains("-XX:+AllowEnhancedClassRedefinition");
    }

    private static boolean detectEnhancedRedefinition() {
        var vendor = System.getProperty("java.vendor", "");
        if (!vendor.contains("JetBrains")) {
            return false;
        }
        try {
            // Reflective ManagementFactory access: a direct reference would add
            // java.management to the agent's module requirements (the agent must stay within
            // java.base + java.instrument). ProcessHandle arguments are unavailable for the
            // current process on Windows, so they are not an option either.
            var factory = Class.forName("java.lang.management.ManagementFactory");
            var runtimeMxBean = factory.getMethod("getRuntimeMXBean").invoke(null);
            var raw = runtimeMxBean.getClass().getMethod("getInputArguments").invoke(runtimeMxBean);
            if (raw instanceof List<?> list) {
                var args = list.stream()
                        .filter(String.class::isInstance)
                        .map(String.class::cast)
                        .toList();
                return enhancedRedefinition(args, vendor);
            }
            return true;
        } catch (Throwable _) {
            // JetBrains vendor but the management API is unavailable: attempt reloads and
            // let the JVM accept or refuse each redefinition.
            return true;
        }
    }

    /** Records that a hook class was redefined (e.g. by a debugger); drained by the watcher. */
    public static void enqueueHookClass(String internalName) {
        if (active && internalName != null) {
            PENDING_HOOKS.add(internalName);
        }
    }

    /** Dispatcher of the injected call, or {@code null} when the hook runs directly. */
    public static ClassDesc dispatcherFor(MethodHook hook) {
        if (!active) {
            return null;
        }
        var dispatcher = DISPATCHERS.get(key(hook));
        return dispatcher == null ? null : dispatcher.owner();
    }

    /** Creates the dispatcher for a hook once and binds it to the hook method in {@code loader}. */
    public static ClassDesc register(MethodHook hook, ClassLoader loader) {
        registerAll(List.of(hook), loader);
        return dispatcherFor(hook);
    }

    /**
     * Creates dispatchers for all hooks in two phases: first define and publish every
     * dispatcher, then resolve handles. Resolving a hook can trigger transformation of
     * its target class, which must already find every dispatcher's owner - hooks
     * registered later would otherwise be injected as direct calls.
     */
    public static void registerAll(List<MethodHook> hooks, ClassLoader loader) {
        var pending = new ArrayList<MethodHook>();
        for (var hook : hooks) {
            // Override hooks are transplanted into the game class; there is no dispatcher
            // call to retarget, so they reload only on game restart.
            if (hook.isOverride()) {
                continue;
            }
            if (DISPATCHERS.containsKey(key(hook))) {
                continue;
            }
            synchronized (DISPATCHERS) {
                if (DISPATCHERS.containsKey(key(hook))) {
                    continue;
                }
                var id = NEXT_ID.getAndIncrement();
                if (id >= MAX_DISPATCHERS) {
                    logger.log("hot reload: dispatcher limit reached, hook " + hook.hookMethod() + " stays static");
                    continue;
                }
                var owner = ClassDesc.of("com.pzcore.agent.hotswap.Dispatch" + id);
                try {
                    var bytes = dispatcherBytes(owner, id, hook.hookSignature().type());
                    MethodHandles.lookup().defineClass(bytes);
                    DISPATCHERS.put(key(hook), new Dispatcher(id, owner));
                    pending.add(hook);
                } catch (Throwable t) {
                    logger.log("hot reload: no dispatcher for " + hook.hookMethod() + ": " + t);
                }
            }
        }
        for (var hook : pending) {
            var dispatcher = DISPATCHERS.get(key(hook));
            if (dispatcher == null) {
                continue;
            }
            try {
                HANDLES.set(dispatcher.id(), resolve(hook, loader));
            } catch (Throwable t) {
                DISPATCHERS.remove(key(hook));
                logger.log("hot reload: no dispatcher for " + hook.hookMethod() + ": " + t);
            }
        }
    }

    /** Points the hook's dispatcher at a new implementation. */
    public static void retarget(MethodHook hook, MethodHandle handle) {
        var dispatcher = DISPATCHERS.get(key(hook));
        if (dispatcher != null) {
            HANDLES.set(dispatcher.id(), handle);
        }
    }

    /** Called from generated dispatcher bytecode. Descriptor must not change. */
    public static MethodHandle handle(int id) {
        return HANDLES.get(id);
    }

    /** Watches {@code classesDir} and reloads every registered hook on class file changes. */
    public static void watch(Path classesDir, URL[] urls, HookRegistry registry) {
        var thread = new Thread(() -> loop(classesDir, urls, registry), "pzcore-hot-reload");
        thread.setDaemon(true);
        thread.start();
    }

    private static void loop(Path classesDir, URL[] urls, HookRegistry registry) {
        try (var service = FileSystems.getDefault().newWatchService()) {
            registerAll(classesDir, service);
            seedAppliedHashes(classesDir, urls, registry);
            var allHooks =
                    registry.all().values().stream().flatMap(List::stream).toList();
            var pending = List.<MethodHook>of();
            var pendingAttempts = 0;
            while (true) {
                WatchKey key;
                if (pending.isEmpty() && PENDING_HOOKS.isEmpty()) {
                    key = service.take();
                } else {
                    key = service.poll(200, TimeUnit.MILLISECONDS);
                    if (key == null) {
                        // No new file event: retry hooks whose last reload failed
                        // (e.g. they raced the class-file write) a few times, and drain
                        // override-hook redefinitions recorded by the transformer.
                        pending = reload(urls, pending);
                        drainPendingOverrides(classesDir, urls, registry);
                        if (++pendingAttempts >= MAX_PENDING_ATTEMPTS) {
                            pending = List.of();
                            pendingAttempts = 0;
                        }
                        continue;
                    }
                }
                // Quiet window: keep draining while events keep arriving.
                var current = key;
                while (current != null) {
                    current.pollEvents();
                    current.reset();
                    current = service.poll(DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
                }
                pendingAttempts = 0;
                // Re-scan so packages created after startup (new subdirectories) are watched too.
                // A failed reload is logged and skipped: the watcher keeps running and the
                // previously loaded hook stays in place.
                try {
                    registerAll(classesDir, service);
                    pending = reload(urls, allHooks);
                    enqueueAllOverrideHooks(registry);
                    drainPendingOverrides(classesDir, urls, registry);
                } catch (Throwable t) {
                    logger.log("hot reload failed: " + t.getClass().getName() + messageSuffix(t));
                    pending = List.of();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            logger.log("hot reload stopped: " + t.getClass().getName());
        }
    }

    /** Registers {@code root} and every subdirectory under it; returns how many directories are watched. */
    static int registerAll(Path root, WatchService service) throws IOException {
        var count = 0;
        try (var stream = Files.walk(root)) {
            for (var dir : stream.filter(Files::isDirectory).toList()) {
                dir.register(service, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
                count++;
            }
        }
        return count;
    }

    private static String messageSuffix(Throwable t) {
        var msg = t.getMessage();
        return msg == null ? "" : ": " + msg;
    }

    private static Map<String, Set<String>> overrideTargetsByHook(HookRegistry registry) {
        var byHook = new HashMap<String, Set<String>>();
        registry.all().forEach((target, hooks) -> {
            for (var hook : hooks) {
                if (hook.isOverride()) {
                    byHook.computeIfAbsent(hook.hookClass(), ignored -> new LinkedHashSet<>())
                            .add(target);
                }
            }
        });
        return byHook;
    }

    private static void enqueueAllOverrideHooks(HookRegistry registry) {
        if (!active) {
            return;
        }
        for (var hookClass : overrideTargetsByHook(registry).keySet()) {
            PENDING_HOOKS.add(hookClass);
        }
    }

    /** Records the currently applied hook bytes so the first drain does not retransform. */
    private static void seedAppliedHashes(Path classesDir, URL[] urls, HookRegistry registry) {
        try (var loader = new URLClassLoader(urls, HotReload.class.getClassLoader())) {
            for (var hookClass : overrideTargetsByHook(registry).keySet()) {
                var bytes = readClassBytes(classesDir, loader, hookClass);
                if (bytes != null) {
                    APPLIED_HASHES.put(hookClass, Arrays.hashCode(bytes));
                }
            }
        } catch (Throwable _) {
            // Seeding is best-effort: the first drain re-reads and re-applies.
        }
    }

    /**
     * Retransplants changed override hooks: for each pending hook class whose fresh bytes
     * differ from the last applied ones, retransform its target game classes (the transformer
     * re-runs the transplant from cached originals). Requires enhanced class redefinition.
     */
    private static void drainPendingOverrides(Path classesDir, URL[] urls, HookRegistry registry) {
        if (PENDING_HOOKS.isEmpty()) {
            return;
        }
        var pending = new ArrayList<>(PENDING_HOOKS);
        PENDING_HOOKS.removeAll(pending);
        var inst = instrumentation;
        if (inst == null) {
            return;
        }
        var byHook = overrideTargetsByHook(registry);
        var changed = new LinkedHashMap<String, Integer>();
        try (var loader = new URLClassLoader(urls, HotReload.class.getClassLoader())) {
            for (var hookClass : pending) {
                if (!byHook.containsKey(hookClass)) {
                    continue;
                }
                var bytes = readClassBytes(classesDir, loader, hookClass);
                if (bytes == null) {
                    continue;
                }
                var hash = Arrays.hashCode(bytes);
                var applied = APPLIED_HASHES.get(hookClass);
                if (applied == null || applied != hash) {
                    changed.put(hookClass, hash);
                }
            }
        } catch (Throwable t) {
            logger.log("hot reload: could not read override hook classes: "
                    + t.getClass().getName());
            return;
        }
        if (changed.isEmpty()) {
            return;
        }
        if (!enhanced) {
            // Record the hashes so unchanged recompiles do not re-log on every file event.
            changed.forEach(APPLIED_HASHES::put);
            logger.log("hot reload: override hook changed but this JVM cannot reload it live"
                    + " - restart the game to apply (JetBrains Runtime with"
                    + " -XX:+AllowEnhancedClassRedefinition enables live reload)");
            return;
        }
        var targets = new LinkedHashSet<String>();
        changed.keySet().forEach(hookClass -> targets.addAll(byHook.get(hookClass)));
        var failed = new LinkedHashSet<String>();
        var reloaded = 0;
        for (var target : targets) {
            Class<?> clazz;
            try {
                clazz = Class.forName(target.replace('/', '.'), false, ClassLoader.getSystemClassLoader());
            } catch (Throwable _) {
                continue; // Not loaded yet: the initial transform will use the fresh bytes.
            }
            try {
                inst.retransformClasses(clazz);
                reloaded++;
            } catch (Throwable t) {
                failed.add(target);
                logger.log("hot reload: override hooks for " + target + " failed to reload ("
                        + t.getClass().getName() + ") - restart the game to apply");
            }
        }
        // Only record hashes whose targets all reloaded (or are not loaded yet), so a failed
        // retransform is retried on the next change instead of being marked applied.
        changed.forEach((hookClass, hash) -> {
            var hookTargets = byHook.get(hookClass);
            if (hookTargets == null || hookTargets.stream().noneMatch(failed::contains)) {
                APPLIED_HASHES.put(hookClass, hash);
            }
        });
        if (reloaded > 0) {
            logger.log("hot reload: " + reloaded + " override target class(es) retransplanted");
        }
    }

    /**
     * Fresh hook bytes, classes-directory file first. A parent-first URLClassLoader would
     * otherwise find a stale copy on the system classpath before the recompiled one.
     */
    private static byte[] readClassBytes(Path classesDir, ClassLoader loader, String internalName) {
        var file = classesDir.resolve(internalName + ".class");
        if (Files.isRegularFile(file)) {
            try (var in = Files.newInputStream(file)) {
                var bytes = in.readNBytes((1 << 20) + 1);
                if (bytes.length <= (1 << 20)) {
                    return bytes;
                }
            } catch (Throwable _) {
                // Fall through to the loader URLs.
            }
        }
        try (InputStream in = loader.getResourceAsStream(internalName + ".class")) {
            if (in == null) {
                return null;
            }
            var bytes = in.readNBytes((1 << 20) + 1);
            return bytes.length <= (1 << 20) ? bytes : null;
        } catch (Throwable _) {
            return null;
        }
    }

    private static List<MethodHook> reload(URL[] urls, Collection<MethodHook> hooks) {
        var loader = new URLClassLoader(urls, HotReload.class.getClassLoader());
        var reloaded = 0;
        var failed = new ArrayList<MethodHook>();
        for (var hook : hooks) {
            var dispatcher = DISPATCHERS.get(key(hook));
            if (dispatcher == null) {
                continue;
            }
            try {
                HANDLES.set(dispatcher.id(), resolve(hook, loader));
                reloaded++;
            } catch (Throwable t) {
                // The class file may still be flushing from the compile that
                // triggered this reload; retry once with a fresh loader.
                try {
                    Thread.sleep(250);
                    var freshLoader = new URLClassLoader(urls, HotReload.class.getClassLoader());
                    HANDLES.set(dispatcher.id(), resolve(hook, freshLoader));
                    reloaded++;
                } catch (Throwable retryError) {
                    if (retryError instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    failed.add(hook);
                    logger.log("hot reload: " + hook.hookClass().replace('/', '.') + "#" + hook.hookMethod()
                            + " failed: " + retryError.getClass().getName() + messageSuffix(retryError)
                            + " (keeping old code)");
                }
            }
        }
        if (!failed.isEmpty()) {
            logger.log("hot reload: " + reloaded + " hooks reloaded, " + failed.size()
                    + " kept old code (restart for signature changes)");
        } else {
            logger.log("hot reload: " + reloaded + " hooks reloaded");
        }
        return failed;
    }

    private static MethodHandle resolve(MethodHook hook, ClassLoader loader) throws ReflectiveOperationException {
        var owner = Class.forName(hook.hookClass().replace('/', '.'), false, loader);
        var type = MethodType.fromMethodDescriptorString(hook.hookDescriptor(), loader);
        var method = owner.getMethod(hook.hookMethod(), type.parameterArray());
        if (!Modifier.isStatic(method.getModifiers())) {
            // Instance patch: bind one fresh instance (public no-arg constructor required),
            // so the dispatcher call keeps the plain (target...) signature shape.
            var instance = owner.getConstructor().newInstance();
            try {
                return MethodHandles.publicLookup()
                        .findVirtual(owner, hook.hookMethod(), type)
                        .bindTo(instance);
            } catch (IllegalAccessException _) {
                return MethodHandles.privateLookupIn(owner, MethodHandles.lookup())
                        .findVirtual(owner, hook.hookMethod(), type)
                        .bindTo(instance);
            }
        }
        try {
            return MethodHandles.publicLookup().findStatic(owner, hook.hookMethod(), type);
        } catch (IllegalAccessException _) {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup())
                    .findStatic(owner, hook.hookMethod(), type);
        }
    }

    private static byte[] dispatcherBytes(ClassDesc owner, int id, MethodTypeDesc type) {
        return ClassFile.of().build(owner, classBuilder -> {
            classBuilder.withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL, AccessFlag.SUPER);
            classBuilder.withMethodBody(
                    DISPATCH_METHOD, type, AccessFlag.PUBLIC.mask() | AccessFlag.STATIC.mask(), code -> {
                        code.loadConstant(id);
                        code.invokestatic(SELF, "handle", HANDLE);
                        var parameters = type.parameterList();
                        for (var i = 0; i < parameters.size(); i++) {
                            var kind = TypeKind.fromDescriptor(parameters.get(i).descriptorString())
                                    .asLoadable();
                            code.loadLocal(kind, code.parameterSlot(i));
                        }
                        code.invokevirtual(METHOD_HANDLE, "invokeExact", type);
                        var returnType = type.returnType();
                        if (returnType.equals(ConstantDescs.CD_void)) {
                            code.return_();
                        } else {
                            code.return_(TypeKind.fromDescriptor(returnType.descriptorString())
                                    .asLoadable());
                        }
                    });
        });
    }

    private static String key(MethodHook hook) {
        return hook.hookClass() + "#" + hook.hookMethod() + hook.hookDescriptor() + hook.phase();
    }
}
