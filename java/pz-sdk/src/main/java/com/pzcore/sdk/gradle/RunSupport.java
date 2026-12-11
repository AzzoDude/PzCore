package com.pzcore.sdk.gradle;

import com.pzcore.sdk.game.PzGameLocator;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.bundling.Jar;
import org.gradle.jvm.toolchain.JavaLanguageVersion;
import org.gradle.jvm.toolchain.JavaToolchainService;
import org.jetbrains.annotations.Nullable;

/**
 * Execution-time support for the plugin-provided {@code prepareRunDir} and {@code runGame}
 * tasks: resolves the game install, prepares the isolated project-local {@code Zomboid/}
 * cache (bundled default options, installed mods, workshop mods enabled, reset sentinel),
 * watches sources and recompiles them with the in-process javac on save, and wires the
 * forked game JVM from the {@code pzGame} DSL plus read-only launcher defaults. Dev runs
 * never write to the game install or the real {@code ~/Zomboid} folder.
 */
public final class RunSupport {
    private RunSupport() {}

    /** Resolves the single game install to run, honoring the {@code pzGame.gameDir} override. */
    public static Path resolveGameDir(PzGameExtension pzGame) {
        var configured = pzGame.getGameDir().getOrNull();
        Path override = null;
        if (configured != null && !configured.isBlank()) {
            try {
                override = Path.of(configured);
            } catch (InvalidPathException e) {
                throw new GradleException("Invalid pzGame.gameDir: " + configured, e);
            }
        }
        var installs = PzGameLocator.windows(override).findAll();
        if (installs.isEmpty()) {
            throw new GradleException("Project Zomboid install not found. Set pzSdk.gameDir, the "
                    + "pzcore.gameDir project property, or the PZ_GAME_DIR environment variable.");
        }
        if (installs.size() > 1) {
            throw new GradleException(
                    "Multiple Project Zomboid installs found: " + installs + ". Set pzSdk.gameDir to choose one.");
        }
        return installs.getFirst();
    }

    /** Creates/refreshes the isolated dev cache: options, installed mods, default.txt, sentinel. */
    public static void prepare(Project project, PzGameExtension pzGame) {
        var gameDir = resolveGameDir(pzGame);
        var cacheDir = pzGame.getCacheDir().get().toPath();
        try {
            Files.createDirectories(cacheDir);
            var options = new ArrayList<String>();
            options.add("version=8");
            setOption(options, "fullScreen", "false");
            setOption(options, "borderless", "false");
            setOption(options, "width", pzGame.getWidth().get());
            setOption(options, "height", pzGame.getHeight().get());
            Files.writeString(cacheDir.resolve("options.ini"), String.join("\n", options) + "\n");

            var modsDir = cacheDir.resolve("mods");
            Files.createDirectories(modsDir);
            var enabled = new ArrayList<String>();
            for (var source : pzGame.getMods().get()) {
                installMod(project, source.toPath(), modsDir, enabled);
            }
            var steamapps = gameDir.getParent().getParent();
            for (var workshopId : pzGame.getWorkshopIds().get()) {
                var contentDir = steamapps.resolve("workshop/content/108600/" + workshopId);
                if (!Files.isDirectory(contentDir)) {
                    project.getLogger()
                            .lifecycle(
                                    "workshop mod {} not found at {} (subscribe in Steam first)",
                                    workshopId,
                                    contentDir);
                    continue;
                }
                findModInfo(contentDir)
                        .flatMap(RunSupport::parseId)
                        .filter(id -> !enabled.contains(id))
                        .ifPresent(enabled::add);
            }

            var listText = new StringBuilder("VERSION = 1,\n\nmods\n{\n");
            for (var id : enabled) {
                listText.append("    mod = ").append(id).append(",\n");
            }
            listText.append("}\n\nmaps\n{\n}\n");
            Files.writeString(modsDir.resolve("default.txt"), listText.toString());
            // Seed the release sentinel so the mods above survive first launch (the game
            // wipes default.txt when it is missing).
            Files.writeString(
                    modsDir.resolve("reset-mods-42_00.txt"),
                    "If this file does not exist, default.txt will be reset to empty (no mods active).");
            project.getLogger().lifecycle("run dir: {}", cacheDir);
        } catch (IOException e) {
            throw new GradleException("Failed to prepare dev cache at " + cacheDir, e);
        }
    }

    /** Wires the forked {@code JavaExec} from launcher defaults plus the {@code pzGame} DSL. */
    public static void configureExec(JavaExec task, Project project, PzGameExtension pzGame) {
        var gameDir = resolveGameDir(pzGame);
        GameConfig config;
        try {
            config = GameConfig.read(gameDir.resolve("ProjectZomboid64.json"));
        } catch (IOException e) {
            throw new GradleException("Failed to read ProjectZomboid64.json in " + gameDir, e);
        }
        var agentJar = pzGame.getAgentJar().get();
        if (!agentJar.isFile()) {
            throw new GradleException("The PzCore SDK agent is not installed at " + agentJar
                    + ". Download the PzCore SDK package from GitHub and run its tools\\setup.ps1 first"
                    + " (or set pzGame.agentJar / -PpzAgentJar), then run this again.");
        }
        project.getLogger().lifecycle("agent: {}", agentJar);

        var cacheDir = pzGame.getCacheDir().get().toPath();
        var modsDir = cacheDir.resolve("mods");
        var workshopDirs = resolveWorkshopDirs(gameDir, pzGame.getWorkshopIds().get());
        var modsArgDirs = new ArrayList<Path>();
        modsArgDirs.add(modsDir);
        pzGame.getMods().get().forEach(mod -> modsArgDirs.add(mod.toPath()));
        modsArgDirs.addAll(workshopDirs);
        var modsArg = modsArgDirs.stream()
                .map(Path::toAbsolutePath)
                .map(Path::toString)
                .collect(Collectors.joining(";"));

        var jreJava = gameDir.resolve("jre64/bin/java.exe");
        if (Files.isRegularFile(jreJava) && !task.getJavaLauncher().isPresent()) {
            // No toolchain launcher (e.g. a root project without the java plugin): run on
            // the game's bundled JRE. When the java plugin supplied a launcher, keep it -
            // Gradle rejects an executable/launcher pair from different installs, and the
            // project toolchain JVM runs the game fine.
            task.setExecutable(jreJava.toString());
        }
        task.setWorkingDir(gameDir);
        task.setClasspath(task.getProject()
                .files(config.classpath().stream().map(gameDir::resolve).toList()));
        task.getMainClass().set(config.mainClass());
        var jvmArgs = new ArrayList<String>();
        config.vmArgs().stream().filter(arg -> !arg.startsWith("-javaagent:")).forEach(jvmArgs::add);
        jvmArgs.addAll(pzGame.getJvmArgs().get());
        jvmArgs.add("-javaagent:" + agentJar.getAbsolutePath());
        jvmArgs.add("-Dpzcore.mods=" + modsArg);
        if (pzGame.getHotReload().get()) {
            jvmArgs.add("-Dpzcore.hotReload=" + pzGame.getHotReloadDir().get().getAbsolutePath());
        }
        task.setJvmArgs(jvmArgs);
        task.setArgs(List.of("-cachedir=" + cacheDir.toAbsolutePath()));
    }

    /** Starts the compile-on-save watcher thread, or returns {@code null} when unavailable. */
    public static @Nullable Watcher startWatcher(Project project, PzGameExtension pzGame, Path stubJar) {
        if (!pzGame.getHotReload().get()) {
            return null;
        }
        var srcDir = project.getLayout()
                .getProjectDirectory()
                .dir("src/main/java")
                .getAsFile()
                .toPath();
        var outDir = pzGame.getHotReloadDir().get().toPath();
        var javac = findJavac(project);
        var inProcess = ToolProvider.getSystemJavaCompiler() != null;
        if ((!inProcess && javac == null) || !Files.isRegularFile(stubJar) || !Files.isDirectory(srcDir)) {
            project.getLogger()
                    .lifecycle("hot reload watcher: no javac/stubs available - rebuild manually (Ctrl+F9) after edits");
            return null;
        }
        var stop = new AtomicBoolean(false);
        var thread = new Thread(() -> runWatchLoop(project, srcDir, outDir, stubJar, javac, stop));
        thread.setDaemon(true);
        thread.setName("pzcore-hot-reload-watcher");
        thread.start();
        project.getLogger()
                .lifecycle(
                        "hot reload watcher: watching {} (in-process javac: {}, javac exe: {})",
                        srcDir,
                        inProcess,
                        javac);
        return new Watcher(thread, stop);
    }

    /** Handle for the watcher thread; closing it stops watching (used by {@code runGame} doLast). */
    public static final class Watcher implements AutoCloseable {
        private final Thread thread;
        private final AtomicBoolean stop;

        private Watcher(Thread thread, AtomicBoolean stop) {
            this.thread = thread;
            this.stop = stop;
        }

        @Override
        public void close() {
            stop.set(true);
            thread.interrupt();
        }
    }

    private static void runWatchLoop(
            Project project, Path srcDir, Path outDir, Path stubJar, @Nullable File javac, AtomicBoolean stop) {
        try (var watchService = FileSystems.getDefault().newWatchService()) {
            registerAllDirs(watchService, srcDir);
            var applied = snapshot(srcDir);
            while (!stop.get()) {
                java.nio.file.WatchKey key;
                try {
                    key = watchService.take();
                } catch (InterruptedException e) {
                    break;
                }
                var current = key;
                while (current != null) {
                    current.pollEvents();
                    current.reset();
                    try {
                        current = watchService.poll(40, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException e) {
                        current = null;
                    }
                }
                registerAllDirs(watchService, srcDir);
                var now = snapshot(srcDir);
                if (now.equals(applied)) {
                    continue;
                }
                final var appliedBefore = applied;
                var deleted = now.keySet().stream().anyMatch(k -> !appliedBefore.containsKey(k))
                        || appliedBefore.keySet().stream().anyMatch(k -> !now.containsKey(k));
                var targets = new ArrayList<String>();
                if (deleted) {
                    targets.addAll(now.keySet());
                } else {
                    now.forEach((path, sig) -> {
                        if (!sig.equals(appliedBefore.get(path))) {
                            targets.add(path);
                        }
                    });
                }
                if (targets.isEmpty()) {
                    applied = now;
                    continue;
                }
                System.out.println("[hot-reload watcher] compiling " + targets.size() + " changed source(s)...");
                var ok = false;
                for (var attempt = 1; attempt <= 3 && !ok; attempt++) {
                    ok = compileChanged(targets, srcDir, outDir, stubJar, javac);
                    if (!ok) {
                        System.out.println(
                                "[hot-reload watcher] compile failed (attempt " + attempt + ") - retrying...");
                        try {
                            Thread.sleep(200);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                System.out.println("[hot-reload watcher] javac exit=" + (ok ? 0 : 1));
                if (ok) {
                    applied = snapshot(srcDir);
                } else {
                    System.out.println(
                            "[hot-reload watcher] compile FAILED - keeping previous classes, fix the error and save again");
                }
            }
        } catch (IOException e) {
            project.getLogger().lifecycle("hot reload watcher stopped: {}", e.toString());
        }
    }

    private static void registerAllDirs(java.nio.file.WatchService service, Path srcDir) throws IOException {
        try (var stream = Files.walk(srcDir)) {
            for (var dir : stream.filter(Files::isDirectory).toList()) {
                dir.register(
                        service,
                        java.nio.file.StandardWatchEventKinds.ENTRY_CREATE,
                        java.nio.file.StandardWatchEventKinds.ENTRY_MODIFY);
            }
        }
    }

    private static Map<String, String> snapshot(Path srcDir) {
        var map = new TreeMap<String, String>();
        if (!Files.isDirectory(srcDir)) {
            return map;
        }
        try (var stream = Files.walk(srcDir)) {
            stream.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                    .forEach(p -> {
                        try {
                            map.put(
                                    p.toAbsolutePath().toString(),
                                    Files.getLastModifiedTime(p).toMillis() + ":" + Files.size(p));
                        } catch (IOException _) {
                            // Unreadable during an editor write; next poll will see it settled.
                        }
                    });
        } catch (IOException _) {
            // Directory may be mid-rewrite; next poll will see it settled.
        }
        return map;
    }

    private static boolean compileChanged(
            List<String> files, Path srcDir, Path outDir, Path stubJar, @Nullable File javac) {
        var options = List.of(
                "-cp",
                stubJar.toAbsolutePath() + ";" + outDir.toAbsolutePath(),
                "-d",
                outDir.toAbsolutePath().toString(),
                "-sourcepath",
                srcDir.toAbsolutePath().toString(),
                "-encoding",
                "UTF-8");
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler != null) {
            var diagnostics = new DiagnosticCollector<JavaFileObject>();
            try (var fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
                var units = fileManager.getJavaFileObjectsFromStrings(files);
                var task = compiler.getTask(null, fileManager, diagnostics, options, null, units);
                var ok = task.call();
                diagnostics.getDiagnostics().forEach(d -> System.out.println(d));
                return ok;
            } catch (Exception e) {
                System.out.println("[hot-reload watcher] compile error: " + e);
                return false;
            }
        }
        if (javac == null) {
            return false;
        }
        var args = new ArrayList<String>();
        args.add(javac.getAbsolutePath());
        args.addAll(options);
        args.addAll(files);
        try {
            return new ProcessBuilder(args).inheritIO().start().waitFor() == 0;
        } catch (IOException e) {
            System.out.println("[hot-reload watcher] javac failed to start: " + e.getMessage());
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static @Nullable File findJavac(Project project) {
        var javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) {
            var candidate = Path.of(javaHome, "bin/javac.exe").toFile();
            if (candidate.isFile()) {
                return candidate;
            }
        }
        try {
            var out = new ProcessBuilder("where", "javac")
                    .redirectErrorStream(true)
                    .start()
                    .getInputStream()
                    .readAllBytes();
            var first = new String(out, java.nio.charset.StandardCharsets.UTF_8)
                    .lines()
                    .filter(s -> !s.isBlank())
                    .findFirst();
            if (first.isPresent() && new File(first.get().trim()).isFile()) {
                return new File(first.get().trim());
            }
        } catch (Exception _) {
            // Fall through to the toolchain lookup.
        }
        try {
            return project.getExtensions()
                    .getByType(JavaToolchainService.class)
                    .launcherFor(spec -> spec.getLanguageVersion().set(JavaLanguageVersion.of(25)))
                    .get()
                    .getMetadata()
                    .getInstallationPath()
                    .getAsFile()
                    .toPath()
                    .resolve("bin/javac.exe")
                    .toFile();
        } catch (Exception _) {
            return null;
        }
    }

    private static void installMod(Project project, Path source, Path modsDir, List<String> enabled) {
        if (!Files.isDirectory(source)) {
            project.getLogger().lifecycle("mod source not found: {}", source);
            return;
        }
        var info = findModInfo(source);
        if (info.isEmpty()) {
            return;
        }
        var id = parseId(info.get()).orElse("");
        if (id.isEmpty()) {
            return;
        }
        var parent = info.get().getParent();
        var modRoot = parent.getFileName().toString().equals("common")
                        || parent.getFileName().toString().matches("\\d+(\\.\\d+)+")
                ? parent.getParent()
                : parent;
        var target = modsDir.resolve(id);
        try {
            deleteRecursively(target);
            Files.createDirectories(target);
            try (var stream = Files.list(modRoot)) {
                for (var child : stream.toList()) {
                    copyRecursively(child, target.resolve(child.getFileName().toString()));
                }
            }
            if (id.equals("PzCore")) {
                rewriteModName(target);
            }
            if (source.toAbsolutePath()
                    .normalize()
                    .equals(project.getLayout()
                            .getProjectDirectory()
                            .dir("mod")
                            .getAsFile()
                            .toPath()
                            .normalize())) {
                copyOwnJar(project, target);
            }
        } catch (IOException e) {
            throw new GradleException("Failed to install mod from " + source, e);
        }
        if (!enabled.contains(id)) {
            enabled.add(id);
        }
        project.getLogger().lifecycle("mod: {}", id);
    }

    private static void copyOwnJar(Project project, Path target) throws IOException {
        File jarFile;
        try {
            jarFile = project.getTasks()
                    .named("jar", Jar.class)
                    .get()
                    .getArchiveFile()
                    .get()
                    .getAsFile();
        } catch (Exception _) {
            return;
        }
        if (!jarFile.isFile()) {
            return;
        }
        var javaDir = target.resolve("common/media/java");
        Files.createDirectories(javaDir);
        Files.copy(jarFile.toPath(), javaDir.resolve(jarFile.getName()), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void rewriteModName(Path target) throws IOException {
        try (var stream = Files.walk(target)) {
            for (var info : stream.filter(p ->
                            Files.isRegularFile(p) && p.getFileName().toString().equals("mod.info"))
                    .toList()) {
                var lines = Files.readAllLines(info);
                var rewritten = new ArrayList<String>();
                for (var line : lines) {
                    rewritten.add(line.trim().startsWith("name=") ? "name=PzCore SDK" : line);
                }
                Files.writeString(info, String.join("\n", rewritten) + "\n");
            }
        }
    }

    private static java.util.Optional<Path> findModInfo(Path root) {
        try (var stream = Files.walk(root)) {
            return stream.filter(p ->
                            Files.isRegularFile(p) && p.getFileName().toString().equals("mod.info"))
                    .findFirst();
        } catch (IOException _) {
            return java.util.Optional.empty();
        }
    }

    private static java.util.Optional<String> parseId(Path info) {
        try {
            for (var line : Files.readAllLines(info)) {
                var trimmed = line.trim();
                if (trimmed.startsWith("id=")) {
                    var value = trimmed.substring("id=".length()).trim();
                    if (!value.isEmpty()) {
                        return java.util.Optional.of(value);
                    }
                }
            }
        } catch (IOException _) {
            // Fall through to empty.
        }
        return java.util.Optional.empty();
    }

    private static List<Path> resolveWorkshopDirs(Path gameDir, List<String> workshopIds) {
        var steamapps = gameDir.getParent().getParent();
        var dirs = new ArrayList<Path>();
        for (var id : workshopIds) {
            var dir = steamapps.resolve("workshop/content/108600/" + id);
            if (Files.isDirectory(dir)) {
                dirs.add(dir);
            }
        }
        return dirs;
    }

    private static void setOption(List<String> lines, String key, String value) {
        for (var i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            var eq = line.indexOf('=');
            var existingKey = eq >= 0 ? line.substring(0, eq).trim() : line.trim();
            if (existingKey.equals(key)) {
                lines.set(i, key + "=" + value);
                return;
            }
        }
        lines.add(key + "=" + value);
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        try (var stream = Files.walk(path)) {
            for (var entry : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(entry);
            }
        }
    }

    private static void copyRecursively(Path source, Path target) throws IOException {
        try (var stream = Files.walk(source)) {
            for (var entry : stream.toList()) {
                var dest = target.resolve(source.relativize(entry).toString());
                if (Files.isDirectory(entry)) {
                    Files.createDirectories(dest);
                } else {
                    Files.createDirectories(dest.getParent());
                    Files.copy(entry, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}
