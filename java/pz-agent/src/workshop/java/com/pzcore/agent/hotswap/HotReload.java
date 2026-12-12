package com.pzcore.agent.hotswap;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import java.lang.constant.ClassDesc;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.net.URL;
import java.nio.file.Path;
import java.util.List;

/**
 * Workshop-flavor replacement for the real {@code HotReload}: same API surface so the
 * shared agent code links and runs, but no watcher, no dynamic class loading, and no
 * dispatchers - hooks always run through the direct call. The workshop jar contains
 * this stub instead of the real implementation.
 */
public final class HotReload {
    public static final String PROPERTY = "pzcore.hotReload";
    public static final String DISPATCH_METHOD = "call";

    private HotReload() {}

    public static void enable(AgentLogger log) {}

    public static void enable(AgentLogger log, Instrumentation inst) {}

    public static void enqueueHookClass(String internalName) {}

    public static ClassDesc dispatcherFor(MethodHook hook) {
        return null;
    }

    public static ClassDesc register(MethodHook hook, ClassLoader loader) {
        return null;
    }

    public static void registerAll(List<MethodHook> hooks, ClassLoader loader) {}

    public static void retarget(MethodHook hook, MethodHandle handle) {}

    public static MethodHandle handle(int id) {
        return null;
    }

    public static void watch(Path classesDir, URL[] urls, HookRegistry registry) {}
}
