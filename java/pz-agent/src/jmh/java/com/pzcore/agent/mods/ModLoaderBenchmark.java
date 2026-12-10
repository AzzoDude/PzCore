package com.pzcore.agent.mods;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Benchmark)
@Fork(1)
@Warmup(iterations = 2, time = 1)
@Measurement(iterations = 3, time = 1)
public class ModLoaderBenchmark {
    private static final String HOOK = "com/pzcore/fixture/AutoBenchHook";

    @Param({"1", "10", "50"})
    public int mods;

    private Path dir;
    private byte[] hookBytes;

    @Setup(Level.Trial)
    public void setup() throws IOException {
        dir = Files.createTempDirectory("pzcore-jmh-mods");
        try (InputStream in = ModLoaderBenchmark.class.getClassLoader().getResourceAsStream(HOOK + ".class")) {
            if (in == null) {
                throw new IllegalStateException(HOOK);
            }
            hookBytes = in.readAllBytes();
        }
        for (var i = 0; i < mods; i++) {
            writeJar(dir.resolve("mod-" + i + ".jar"));
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() throws IOException {
        try (var stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException _) {
                    // Best-effort temp cleanup.
                }
            });
        }
    }

    @Benchmark
    public void load(Blackhole hole) {
        hole.consume(ModLoader.load(dir));
    }

    private void writeJar(Path jar) throws IOException {
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(HOOK + ".class"));
            out.write(hookBytes);
            out.closeEntry();
        }
    }
}
