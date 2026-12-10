package com.pzcore.agent.transform;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.HookRegistry;
import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Benchmark)
@Fork(1)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
public class TransformerBenchmark {
    private static final String TARGET = "zombie/fixture/AgentTarget";
    private static final ClassLoader LOADER = TransformerBenchmark.class.getClassLoader();
    private static final byte[] UNRELATED = {1, 2, 3};

    private PzCoreTransformer emptyRegistry;
    private PzCoreTransformer oneHook;
    private PzCoreTransformer tenHooks;
    private PzCoreTransformer noMatch;
    private byte[] targetBytes;

    @Setup
    public void setup() throws IOException {
        emptyRegistry = transformer(HookRegistry.EMPTY);
        oneHook = transformer(registry(1));
        tenHooks = transformer(registry(10));
        noMatch = transformer(registryFor("missingMethod"));
        targetBytes = readClass(TARGET + ".class");
    }

    @Benchmark
    public void emptyRegistry(Blackhole hole) {
        hole.consume(emptyRegistry.transform(null, LOADER, TARGET, null, null, targetBytes));
    }

    @Benchmark
    public void unrelatedClass(Blackhole hole) {
        hole.consume(oneHook.transform(null, LOADER, "com/example/Unrelated", null, null, UNRELATED));
    }

    @Benchmark
    public void targetOneHook(Blackhole hole) {
        hole.consume(oneHook.transform(null, LOADER, TARGET, null, null, targetBytes));
    }

    @Benchmark
    public void targetTenHooks(Blackhole hole) {
        hole.consume(tenHooks.transform(null, LOADER, TARGET, null, null, targetBytes));
    }

    /** Registry hits this class name, but no hook's target method exists on it. */
    @Benchmark
    public void targetWithoutMatch(Blackhole hole) {
        hole.consume(noMatch.transform(null, LOADER, TARGET, null, null, targetBytes));
    }

    private static PzCoreTransformer transformer(HookRegistry registry) {
        AgentLogger logger = message -> {};
        return new PzCoreTransformer(registry, new HookInjector(logger), new TransformStats(false), logger, self -> {});
    }

    private static HookRegistry registry(int count) {
        var hooks = new ArrayList<MethodHook>();
        for (var i = 0; i < count; i++) {
            hooks.add(new MethodHook(
                    "com/pzcore/fixture/ModHook",
                    "enter",
                    "(Lzombie/fixture/AgentTarget;)V",
                    List.of("render"),
                    "()",
                    "()V",
                    false,
                    MethodHook.Phase.ENTER));
        }
        var byClass = new HashMap<String, List<MethodHook>>();
        byClass.put(TARGET, hooks);
        return new HookRegistry(byClass);
    }

    private static HookRegistry registryFor(String targetMethod) {
        var hook = new MethodHook(
                "com/pzcore/fixture/ModHook",
                "enter",
                "(Lzombie/fixture/AgentTarget;)V",
                List.of(targetMethod),
                "()",
                "()V",
                false,
                MethodHook.Phase.ENTER);
        return new HookRegistry(Map.of(TARGET, List.of(hook)));
    }

    private static byte[] readClass(String name) throws IOException {
        try (InputStream in = TransformerBenchmark.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException(name);
            }
            return in.readAllBytes();
        }
    }
}
