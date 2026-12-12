package com.pzcore.agent.hotswap;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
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
import java.util.Collection;
import java.util.List;
import java.util.Map;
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
 * <p>Everything here is fail-open: a dispatcher that cannot be generated falls back to the
 * original direct call, and a reload that fails keeps the previous handle.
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
    private static volatile boolean active;
    private static volatile AgentLogger logger = AgentLogger.stderr();

    private record Dispatcher(int id, ClassDesc owner) {}

    private HotReload() {}

    public static void enable(AgentLogger log) {
        logger = log;
        active = true;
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
            var allHooks =
                    registry.all().values().stream().flatMap(List::stream).toList();
            var pending = List.<MethodHook>of();
            var pendingAttempts = 0;
            while (true) {
                WatchKey key;
                if (pending.isEmpty()) {
                    key = service.take();
                } else {
                    key = service.poll(200, TimeUnit.MILLISECONDS);
                    if (key == null) {
                        // No new file event: retry hooks whose last reload failed
                        // (e.g. they raced the class-file write) a few times.
                        pending = reload(urls, pending);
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
