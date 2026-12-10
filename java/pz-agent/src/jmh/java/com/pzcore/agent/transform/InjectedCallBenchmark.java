package com.pzcore.agent.transform;

import com.pzcore.agent.hooks.MethodHook;
import java.io.IOException;
import java.io.InputStream;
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
public class InjectedCallBenchmark {
    private static final String TARGET_NAME = "zombie.fixture.BenchTarget";
    private static final String TARGET = "zombie/fixture/BenchTarget";
    private static final String HOOK = "com/pzcore/fixture/BenchHook";

    private Call plain;
    private Call enter;
    private Call exit;
    private Call both;

    @Setup
    public void setup() throws Exception {
        plain = load(List.of());
        enter = load(List.of(hook(true)));
        exit = load(List.of(hook(false)));
        both = load(List.of(hook(true), hook(false)));
    }

    @Benchmark
    public void plain(Blackhole hole) {
        call(plain, hole);
    }

    @Benchmark
    public void enter(Blackhole hole) {
        call(enter, hole);
    }

    @Benchmark
    public void exit(Blackhole hole) {
        call(exit, hole);
    }

    @Benchmark
    public void both(Blackhole hole) {
        call(both, hole);
    }

    private static void call(Call target, Blackhole hole) {
        target.render();
        hole.consume(target.value());
    }

    private static MethodHook hook(boolean enter) {
        return new MethodHook(
                HOOK,
                enter ? "enter" : "exit",
                "(Lzombie/fixture/BenchTarget;)V",
                List.of("render"),
                "()",
                "()V",
                false,
                enter ? MethodHook.Phase.ENTER : MethodHook.Phase.EXIT);
    }

    private static Call load(List<MethodHook> hooks) throws Exception {
        var targetBytes = readClass(TARGET + ".class");
        if (!hooks.isEmpty()) {
            var transformed = new HookInjector(message -> {}).inject(TARGET, targetBytes, hooks);
            if (transformed == null) {
                throw new IllegalStateException("no injection for " + hooks);
            }
            targetBytes = transformed;
        }
        var loader = new FixtureLoader(
                Map.of(TARGET_NAME, targetBytes, "com.pzcore.fixture.BenchHook", readClass(HOOK + ".class")));
        return (Call) loader.loadClass(TARGET_NAME).getConstructor().newInstance();
    }

    private static byte[] readClass(String name) throws IOException {
        try (InputStream in = InjectedCallBenchmark.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException(name);
            }
            return in.readAllBytes();
        }
    }

    public interface Call {
        void render();

        int value();
    }

    private static final class FixtureLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        FixtureLoader(Map<String, byte[]> classes) {
            super(InjectedCallBenchmark.class.getClassLoader());
            this.classes = Map.copyOf(classes);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            var bytes = classes.get(name);
            if (bytes == null) {
                return super.loadClass(name, resolve);
            }
            var loaded = findLoadedClass(name);
            if (loaded == null) {
                loaded = defineClass(name, bytes, 0, bytes.length);
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }
}
