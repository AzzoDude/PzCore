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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * forked game JVM from the {@code pzCore} DSL plus read-only launcher defaults. Dev runs
 * never write to the game install or the real {@code ~/Zomboid} folder.
 */
public final class RunSupport {
    private RunSupport() {}

    /** Resolves the single game install to run, honoring the {@code pzCore.gameDir} override. */
    public static Path resolveGameDir(PzCoreExtension pzCore) {
        var configured = pzCore.getGameDir().getOrNull();
        Path override = null;
        if (configured != null && !configured.isBlank()) {
            try {
                override = Path.of(configured);
            } catch (InvalidPathException e) {
                throw new GradleException("Invalid pzCore.gameDir: " + configured, e);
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
    public static void prepare(Project project, PzCoreExtension pzCore) {
        var gameDir = resolveGameDir(pzCore);
        var cacheDir = pzCore.getCacheDir().get().toPath();
        try {
            Files.createDirectories(cacheDir);
            // Preserve the options the game previously saved in this cache (in-game
            // toggles, EULA acceptance via termsOfServiceVersion, ...); only the keys
            // managed here are overwritten. Rewriting from scratch every run reset
            // every saved setting and re-prompted the EULA on each launch.
            var optionsPath = cacheDir.resolve("options.ini");
            var options = Files.isRegularFile(optionsPath)
                    ? new ArrayList<>(Files.readAllLines(optionsPath))
                    : new ArrayList<String>();
            setOption(options, "version", "8");
            setOption(options, "fullScreen", "false");
            setOption(options, "borderless", "false");
            setOption(options, "width", pzCore.getWidth().get());
            setOption(options, "height", pzCore.getHeight().get());
            Files.writeString(optionsPath, String.join("\n", options) + "\n");

            var modsDir = cacheDir.resolve("mods");
            Files.createDirectories(modsDir);
            var enabled = new LinkedHashSet<String>();
            var entries = new ArrayList<ModEntry>();
            for (var spec : modPlan(project, pzCore)) {
                ModEntry entry;
                if (spec.kind() == PzModsExtension.Kind.WORKSHOP) {
                    var request = new WorkshopRequest(spec.workshopId(), spec.workshopLabel());
                    var contentDir = ensureWorkshopContent(project, gameDir, request);
                    entry = installMod(
                            project, contentDir, modsDir, enabled, spec.tag(), request.id(), request.label(), null);
                } else {
                    entry = installMod(
                            project, spec.modDir(), modsDir, enabled, spec.tag(), null, null, spec.jarProject());
                }
                if (entry != null) {
                    entries.add(entry);
                }
            }
            writeModLists(modsDir, entries);

            var listText = new StringBuilder("VERSION = 1,\n\nmods\n{\n");
            for (var id : enabled) {
                listText.append("    mod = ").append(id).append(",\n");
            }
            listText.append("}\n\nmaps\n{\n}\n");
            Files.writeString(modsDir.resolve("default.txt"), listText.toString());
            project.getLogger()
                    .lifecycle(
                            "mod load order: {}",
                            entries.stream()
                                    .map(entry -> entry.id() + " [" + entry.tag() + "]")
                                    .collect(Collectors.joining(" -> ")));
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

    /** Wires the forked {@code JavaExec} from launcher defaults plus the {@code pzCore} DSL. */
    public static void configureExec(JavaExec task, Project project, PzCoreExtension pzCore) {
        var gameDir = resolveGameDir(pzCore);
        GameConfig config;
        try {
            config = GameConfig.read(gameDir.resolve("ProjectZomboid64.json"));
        } catch (IOException e) {
            throw new GradleException("Failed to read ProjectZomboid64.json in " + gameDir, e);
        }
        var agentJar = pzCore.getAgentJar().get();
        if (!agentJar.isFile()) {
            throw new GradleException("The PzCore SDK agent is not installed at " + agentJar
                    + ". Build or copy pz-agent.jar there, or set pzCore.agentJar / -PpzAgentJar,"
                    + " then run this again.");
        }
        project.getLogger().lifecycle("agent: {}", agentJar);

        var cacheDir = pzCore.getCacheDir().get().toPath();
        var modsDir = cacheDir.resolve("mods");
        // Workshop mods are copied into the cache mods dir by prepareRunDir, so they
        // load from there; the Steam content dirs are deliberately not passed here.
        var modsArgDirs = new ArrayList<Path>();
        modsArgDirs.add(modsDir);
        pzCore.getMods().get().forEach(mod -> modsArgDirs.add(mod.toPath()));
        var modsArg = modsArgDirs.stream()
                .map(Path::toAbsolutePath)
                .map(Path::toString)
                .collect(Collectors.joining(";"));

        // pzCore.javaHome is the single explicit JVM selector: when set it replaces the
        // toolchain launcher entirely. When unset, the previous selection stands (toolchain
        // launcher, or the game's bundled JRE when no launcher is present).
        var configuredJavaHome = pzCore.getJavaHome().getOrNull();
        var javaHomeConfigured = configuredJavaHome != null && !configuredJavaHome.isBlank();
        Path effectiveJavaHome = null;
        if (javaHomeConfigured) {
            var home = project.file(configuredJavaHome).toPath();
            var javaExe = home.resolve("bin/java.exe");
            if (!Files.isRegularFile(javaExe)) {
                javaExe = home.resolve("bin/java");
            }
            if (!Files.isRegularFile(javaExe)) {
                throw new GradleException("pzCore.javaHome does not contain a java executable: " + home
                        + " (set it to a JDK/JRE home such as a JetBrains Runtime directory,"
                        + " or unset it to use the toolchain/game JRE)");
            }
            Path launcherHome = null;
            try {
                var launcher = task.getJavaLauncher().getOrNull();
                if (launcher != null) {
                    launcherHome = launcher.getMetadata()
                            .getInstallationPath()
                            .getAsFile()
                            .toPath();
                }
            } catch (RuntimeException _) {
                launcherHome = null;
            }
            if (launcherHome == null) {
                // No launcher resolved (no JetBrains toolchain found): the executable is the
                // only selector Gradle accepts in this state.
                task.setExecutable(javaExe.toString());
                effectiveJavaHome = home;
                project.getLogger().lifecycle("game java: {} (pzCore.javaHome)", home);
            } else {
                effectiveJavaHome = launcherHome;
                project.getLogger().lifecycle("game java: {} (pzCore.javaHome: {})", launcherHome, home);
                if (!samePath(launcherHome, home)) {
                    project.getLogger()
                            .lifecycle("hot reload: javaLauncher resolved to a different JetBrains"
                                    + " Runtime than pzCore.javaHome - launching on the launcher JVM");
                }
            }
        } else {
            var jreJava = gameDir.resolve("jre64/bin/java.exe");
            if (Files.isRegularFile(jreJava) && !task.getJavaLauncher().isPresent()) {
                // No toolchain launcher (e.g. a root project without the java plugin): run on
                // the game's bundled JRE. When the java plugin supplied a launcher, keep it -
                // Gradle rejects an executable/launcher pair from different installs, and the
                // project toolchain JVM runs the game fine.
                task.setExecutable(jreJava.toString());
            }
        }
        task.setWorkingDir(gameDir);
        task.setClasspath(
                project.files(config.classpath().stream().map(gameDir::resolve).toList()));
        task.getMainClass().set(config.mainClass());
        var jvmArgs =
                new ArrayList<>(mergeVmArgs(config.vmArgs(), pzCore.getJvmArgs().get()));
        if (isJetBrainsRuntime(effectiveJavaHome)) {
            // Enhanced class redefinition: faithful override hooks then reload live,
            // including schema changes. The flag exists only on JetBrains Runtime.
            jvmArgs.add("-XX:+AllowEnhancedClassRedefinition");
            project.getLogger()
                    .lifecycle("hot reload: JetBrains Runtime detected - enhanced class redefinition enabled");
        } else if (javaHomeConfigured) {
            project.getLogger()
                    .lifecycle("hot reload: pzCore.javaHome is not a JetBrains Runtime - faithful override"
                            + " hooks will not reload live (use a JetBrains Runtime home, e.g. an IDE jbr directory)");
        }
        jvmArgs.add("-javaagent:" + agentJar.getAbsolutePath());
        jvmArgs.add("-Dpzcore.mods=" + modsArg);
        if (pzCore.getHotReload().get()) {
            jvmArgs.add("-Dpzcore.hotReload=" + pzCore.getHotReloadDir().get().getAbsolutePath());
        }
        task.setJvmArgs(jvmArgs);
        task.setArgs(List.of("-cachedir=" + cacheDir.toAbsolutePath()));
    }

    private static boolean samePath(Path left, Path right) {
        return left.toAbsolutePath()
                .normalize()
                .toString()
                .equalsIgnoreCase(right.toAbsolutePath().normalize().toString());
    }

    /**
     * Whether {@code javaHome} is a JetBrains Runtime, per its {@code release} file
     * ({@code IMPLEMENTOR="JetBrains s.r.o."}). Only such JVMs accept
     * {@code -XX:+AllowEnhancedClassRedefinition}.
     */
    static boolean isJetBrainsRuntime(@Nullable Path javaHome) {
        if (javaHome == null) {
            return false;
        }
        try {
            var release = Files.readString(javaHome.resolve("release"));
            return release.contains("JetBrains");
        } catch (IOException | RuntimeException _) {
            return false;
        }
    }

    /** Starts the compile-on-save watcher thread, or returns {@code null} when unavailable. */
    public static @Nullable Watcher startWatcher(Project project, PzCoreExtension pzCore, Path stubJar) {
        if (!pzCore.getHotReload().get()) {
            return null;
        }
        var srcDir = project.getLayout()
                .getProjectDirectory()
                .dir("src/main/java")
                .getAsFile()
                .toPath();
        var outDir = pzCore.getHotReloadDir().get().toPath();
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

    /** One installed mod for the readable mod list: display name, game mod id, and where it came from. */
    record ModEntry(
            String name,
            String id,
            String tag,
            String source,
            @Nullable String workshopId) {}

    /** A requested Workshop item: published file id plus an optional readable label from the DSL. */
    record WorkshopRequest(String id, @Nullable String label) {}

    private static @Nullable ModEntry installMod(
            Project project,
            Path source,
            Path modsDir,
            Set<String> enabled,
            String tag,
            @Nullable String workshopId,
            @Nullable String label,
            @Nullable Project jarProject) {
        if (!Files.isDirectory(source)) {
            project.getLogger().lifecycle("mod source not found: {}", source);
            return null;
        }
        var info = findModInfo(source);
        if (info.isEmpty()) {
            return null;
        }
        var id = parseId(info.get()).orElse("");
        if (id.isEmpty()) {
            return null;
        }
        if (!enabled.add(id)) {
            project.getLogger()
                    .warn("duplicate mod id '{}' from {} skipped; the first entry keeps its position", id, source);
            return null;
        }
        var displayName =
                id.equals("PzCore") ? "PzCore SDK" : parseName(info.get()).orElse(id);
        if (label != null && !label.equals(displayName)) {
            project.getLogger()
                    .warn(
                            "workshop mod {} is labelled '{}' in the DSL but its mod.info name is '{}'",
                            workshopId,
                            label,
                            displayName);
        }
        var parent = info.get().getParent();
        var modRoot = parent.getFileName().toString().equals("common")
                        || parent.getFileName().toString().matches("\\d+(\\.\\d+)*")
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
            if (jarProject != null) {
                copyProjectJar(jarProject, target);
            }
        } catch (IOException e) {
            throw new GradleException("Failed to install mod from " + source, e);
        }
        project.getLogger().lifecycle("mod: {} ({}) [{}]", displayName, id, tag);
        return new ModEntry(displayName, id, tag, source.toAbsolutePath().toString(), workshopId);
    }

    /** Copies the built jar of {@code project} into an installed mod's {@code media/java}. */
    private static void copyProjectJar(Project project, Path target) throws IOException {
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
        return parseKey(info, "id");
    }

    static java.util.Optional<String> parseName(Path info) {
        return parseKey(info, "name");
    }

    private static java.util.Optional<String> parseKey(Path info, String key) {
        try {
            for (var line : Files.readAllLines(info)) {
                var trimmed = line.trim();
                if (trimmed.startsWith(key + "=")) {
                    var value = trimmed.substring(key.length() + 1).trim();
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

    /**
     * Builds the final install plan in load order: the ordered {@code mods {}} block first
     * (disabled entries removed, Workshop IDs deduped), then legacy flat local mods, then the
     * legacy Workshop settings. A disabled Workshop ID also suppresses the same ID from the
     * legacy settings.
     */
    static List<PzModsExtension.Entry> modPlan(Project project, PzCoreExtension pzCore) {
        var plan = new ArrayList<PzModsExtension.Entry>();
        var seenWorkshop = new LinkedHashSet<String>();
        var disabledWorkshop = new LinkedHashSet<String>();

        var spec = pzCore.modsSpec();
        if (spec != null) {
            for (var entry : spec.entries()) {
                if (entry.kind() == PzModsExtension.Kind.WORKSHOP) {
                    if (!entry.enabled()) {
                        disabledWorkshop.add(entry.workshopId());
                    } else if (seenWorkshop.add(entry.workshopId())) {
                        plan.add(entry);
                    }
                    continue;
                }
                if (entry.enabled()) {
                    plan.add(entry);
                }
            }
        }

        var ownMod = project.getLayout()
                .getProjectDirectory()
                .dir("mod")
                .getAsFile()
                .toPath()
                .normalize();
        for (var source : pzCore.getMods().get()) {
            var path = source.toPath();
            var jarProject = path.toAbsolutePath().normalize().equals(ownMod) ? project : null;
            plan.add(
                    new PzModsExtension.Entry(PzModsExtension.Kind.LOCAL, path, jarProject, null, null, "local", true));
        }

        for (var request : mergeWorkshopRequests(pzCore)) {
            if (disabledWorkshop.contains(request.id()) || !seenWorkshop.add(request.id())) {
                continue;
            }
            plan.add(new PzModsExtension.Entry(
                    PzModsExtension.Kind.WORKSHOP,
                    null,
                    null,
                    request.id(),
                    request.label(),
                    "workshop " + request.id(),
                    true));
        }
        return plan;
    }

    /**
     * Merges the nested {@code workshop {}} block, the named {@code workshopMods} map,
     * and the plain {@code workshopIds} list, deduped by workshop ID (first label wins).
     * IDs marked disabled in the nested block are removed last.
     */
    static List<WorkshopRequest> mergeWorkshopRequests(PzCoreExtension pzCore) {
        var byId = new LinkedHashMap<String, WorkshopRequest>();
        java.util.function.BiConsumer<String, String> addNamed = (label, id) -> {
            if (id != null && !id.isBlank()) {
                byId.putIfAbsent(id.trim(), new WorkshopRequest(id.trim(), label));
            }
        };
        var workshop = pzCore.getWorkshop();
        workshop.getMods().get().forEach(addNamed);
        pzCore.getWorkshopMods().get().forEach(addNamed);
        for (var id : workshop.getIds().get()) {
            if (id != null && !id.isBlank()) {
                byId.putIfAbsent(id.trim(), new WorkshopRequest(id.trim(), null));
            }
        }
        for (var id : pzCore.getWorkshopIds().get()) {
            if (id != null && !id.isBlank()) {
                byId.putIfAbsent(id.trim(), new WorkshopRequest(id.trim(), null));
            }
        }
        for (var id : workshop.getDisabledIds().get()) {
            if (id != null && !id.isBlank()) {
                byId.remove(id.trim());
            }
        }
        return new ArrayList<>(byId.values());
    }

    /** Writes the readable mod inventory next to the game's {@code default.txt}: combined plus per-source split lists. */
    static void writeModLists(Path modsDir, List<ModEntry> entries) throws IOException {
        var local =
                entries.stream().filter(e -> !e.tag().startsWith("workshop")).toList();
        var workshop =
                entries.stream().filter(e -> e.tag().startsWith("workshop")).toList();
        var combined = new StringBuilder(
                "# PzCore dev mods - generated by prepareRunDir, do not edit\n# load order (same as default.txt):\n\n");
        var position = 1;
        for (var entry : entries) {
            combined.append(position++).append(". ").append(formatEntry(entry));
        }
        Files.writeString(modsDir.resolve("pzcore-modlist.txt"), combined.toString());
        Files.writeString(
                modsDir.resolve("pzcore-modlist-local.txt"),
                "# PzCore local dev mods - generated by prepareRunDir, do not edit\n\n" + formatEntries(local));
        Files.writeString(
                modsDir.resolve("pzcore-modlist-workshop.txt"),
                "# PzCore workshop dev mods - generated by prepareRunDir, do not edit\n\n" + formatEntries(workshop));
    }

    static String formatEntries(List<ModEntry> entries) {
        var out = new StringBuilder();
        for (var entry : entries) {
            out.append(formatEntry(entry));
        }
        return out.toString();
    }

    private static String formatEntry(ModEntry entry) {
        return entry.name() + " (" + entry.id() + ") [" + entry.tag() + "] " + entry.source() + "\n";
    }

    /**
     * Returns the local Steam workshop content dir for {@code request}, downloading it
     * first when missing: SteamCMD (no subscription needed, reuses the user's cached
     * login for an account owning the game), then the Steam client subscribe fallback.
     */
    private static Path ensureWorkshopContent(Project project, Path gameDir, WorkshopRequest request) {
        var display = request.label() != null ? request.label() + " (" + request.id() + ")" : request.id();
        var candidates = workshopCandidates(project, gameDir, request.id());
        var found = findWorkshopContent(candidates);
        if (found != null) {
            project.getLogger().lifecycle("workshop mod {} already installed: {}", display, found);
            return found;
        }
        var timeoutSeconds = workshopTimeoutSeconds(project);
        project.getLogger()
                .lifecycle(
                        "workshop mod {} not downloaded - requesting download (needs SteamCMD logged in with an account"
                                + " that owns Project Zomboid, or the Steam client; no subscription needed for SteamCMD)",
                        display);
        var steamCmd = findSteamCmd(project);
        if (steamCmd != null) {
            downloadViaSteamCmd(project, steamCmd, request.id(), timeoutSeconds);
            found = findWorkshopContent(workshopCandidates(project, gameDir, request.id()));
            if (found != null) {
                return found;
            }
            project.getLogger()
                    .lifecycle(
                            "workshop mod {} not downloaded via SteamCMD - falling back to the Steam client", display);
        }
        var steamExe = findSteamExe(gameDir);
        if (steamExe != null) {
            try {
                new ProcessBuilder(steamExe.toString(), "steam://subscribe/" + request.id()).start();
            } catch (IOException e) {
                project.getLogger()
                        .warn("failed to launch Steam client for workshop mod {}: {}", request.id(), e.toString());
            }
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            while (System.nanoTime() < deadline) {
                found = findWorkshopContent(workshopCandidates(project, gameDir, request.id()));
                if (found != null) {
                    return found;
                }
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw new GradleException("Workshop mod " + display + " not found in Steam content and could not be downloaded."
                + " Install SteamCMD via the PzCore SDK setup (tools\\setup.ps1 installs it to"
                + " ~/Zomboid/PzCore/steamcmd), subscribe at"
                + " https://steamcommunity.com/sharedfiles/filedetails/?id=" + request.id()
                + " or download it with SteamCMD logged in once (account must own Project Zomboid):"
                + " steamcmd +login <username> +workshop_download_item 108600 " + request.id() + " +quit");
    }

    private static long workshopTimeoutSeconds(Project project) {
        var raw = project.getProviders().gradleProperty("pzWorkshopTimeout").getOrNull();
        if (raw == null || raw.isBlank()) {
            return 300;
        }
        try {
            return Math.max(1L, Long.parseLong(raw.trim()));
        } catch (NumberFormatException _) {
            return 300;
        }
    }

    /** Candidate content dirs: the Steam client's library plus any SteamCMD install's own {@code steamapps}. */
    private static List<Path> workshopCandidates(Project project, Path gameDir, String workshopId) {
        var dirs = new ArrayList<Path>();
        var steamapps = gameDir.getParent().getParent();
        if (steamapps != null) {
            dirs.add(steamapps.resolve("workshop/content/108600/" + workshopId));
        }
        var steamCmd = findSteamCmd(project);
        if (steamCmd != null && steamCmd.getParent() != null) {
            dirs.add(steamCmd.getParent().resolve("steamapps/workshop/content/108600/" + workshopId));
        }
        return dirs;
    }

    private static @Nullable Path findWorkshopContent(List<Path> candidates) {
        for (var dir : candidates) {
            if (Files.isDirectory(dir) && findModInfo(dir).isPresent()) {
                return dir;
            }
        }
        return null;
    }

    private static void downloadViaSteamCmd(Project project, Path steamCmd, String workshopId, long timeoutSeconds) {
        var args = new ArrayList<String>();
        args.add(steamCmd.toAbsolutePath().toString());
        var username = project.getProviders().gradleProperty("pzSteamUsername").getOrNull();
        if (username == null || username.isBlank()) {
            username = System.getenv("PZ_STEAM_USERNAME");
        }
        if (username != null && !username.isBlank()) {
            // Username only: SteamCMD reuses its cached login token from the one-time
            // interactive login; the password is never passed or stored by the plugin.
            args.add("+login");
            args.add(username.trim());
        } else {
            // No account configured: anonymous workshop downloads work for public items
            // without creating a subscription (verified against Project Zomboid items).
            args.add("+login");
            args.add("anonymous");
        }
        args.add("+workshop_download_item");
        args.add("108600");
        args.add(workshopId);
        args.add("+quit");
        try {
            var process = new ProcessBuilder(args).inheritIO().start();
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                project.getLogger()
                        .warn("SteamCMD download of workshop mod {} timed out after {}s", workshopId, timeoutSeconds);
            }
        } catch (IOException e) {
            project.getLogger().warn("SteamCMD download of workshop mod {} failed: {}", workshopId, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Finds SteamCMD: explicit {@code -PpzSteamCmd} / {@code PZ_STEAMCMD} / {@code STEAMCMD}
     * first, then the SDK setup convention ({@code ~/Zomboid/PzCore/steamcmd}, installed by
     * the PzCore SDK {@code setup.ps1} from its portable {@code tools/steamcmd} bootstrap),
     * then other known locations and {@code PATH}. The plugin never downloads SteamCMD itself.
     */
    private static @Nullable Path findSteamCmd(Project project) {
        var explicit = project.getProviders().gradleProperty("pzSteamCmd").getOrNull();
        if (explicit == null || explicit.isBlank()) {
            explicit = System.getenv("PZ_STEAMCMD");
        }
        if (explicit == null || explicit.isBlank()) {
            explicit = System.getenv("STEAMCMD");
        }
        if (explicit != null && !explicit.isBlank() && Files.isRegularFile(Path.of(explicit.trim()))) {
            return Path.of(explicit.trim());
        }
        var home = Path.of(System.getProperty("user.home"));
        var candidates = List.of(
                home.resolve("Zomboid/PzCore/steamcmd/steamcmd.exe"),
                home.resolve(".pzcore/steamcmd/steamcmd.exe"),
                Path.of("C:/steamcmd/steamcmd.exe"),
                Path.of("C:/Program Files (x86)/Steam/steamcmd.exe"),
                home.resolve("steamcmd/steamcmd.exe"));
        for (var candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        try {
            var out = new ProcessBuilder("where", "steamcmd")
                    .redirectErrorStream(true)
                    .start()
                    .getInputStream()
                    .readAllBytes();
            var first = new String(out, java.nio.charset.StandardCharsets.UTF_8)
                    .lines()
                    .filter(s -> !s.isBlank())
                    .findFirst();
            if (first.isPresent() && Files.isRegularFile(Path.of(first.get().trim()))) {
                return Path.of(first.get().trim());
            }
        } catch (Exception _) {
            // Fall through to not found.
        }
        return null;
    }

    private static @Nullable Path findSteamExe(Path gameDir) {
        var steamapps = gameDir.getParent() == null ? null : gameDir.getParent().getParent();
        if (steamapps != null && steamapps.getParent() != null) {
            var candidate = steamapps.getParent().resolve("steam.exe");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    /** Arguments the game needs to run; users may add args via {@code jvmArgs} but cannot remove or override these. */
    private static final List<String> REQUIRED_VM_ARGS = List.of(
            "-Djava.awt.headless=true",
            "--enable-native-access=ALL-UNNAMED",
            "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
            "-Dzomboid.steam=1",
            "-Dzomboid.znetlog=1",
            "-Djava.library.path=win64/;.",
            "-XX:-CreateCoredumpOnCrash",
            "-XX:-OmitStackTraceInFastThrow");

    private static final Set<String> REQUIRED_SYSTEM_PROPERTIES =
            Set.of("java.awt.headless", "zomboid.steam", "zomboid.znetlog", "java.library.path");

    /**
     * Merges launcher VM args with user {@code jvmArgs}: agent entries are stripped,
     * user {@code -Xmx}/{@code -Xms} replace the launcher's, required arguments are
     * guaranteed present and cannot be overridden, everything else is appended.
     */
    static List<String> mergeVmArgs(List<String> base, List<String> user) {
        var userHasXmx = user.stream().anyMatch(arg -> arg.startsWith("-Xmx"));
        var userHasXms = user.stream().anyMatch(arg -> arg.startsWith("-Xms"));
        var result = new LinkedHashSet<String>();
        for (var arg : base) {
            if (arg.startsWith("-javaagent:")) {
                continue;
            }
            if (userHasXmx && arg.startsWith("-Xmx")) {
                continue;
            }
            if (userHasXms && arg.startsWith("-Xms")) {
                continue;
            }
            result.add(arg);
        }
        for (var required : REQUIRED_VM_ARGS) {
            if (!containsKey(result, required)) {
                result.add(required);
            }
        }
        for (var arg : user) {
            if (arg.startsWith("-javaagent:")) {
                continue;
            }
            if (REQUIRED_VM_ARGS.contains(arg)) {
                continue;
            }
            if (arg.contains("CreateCoredumpOnCrash") || arg.contains("OmitStackTraceInFastThrow")) {
                continue;
            }
            var key = systemPropertyKey(arg);
            if (key != null && REQUIRED_SYSTEM_PROPERTIES.contains(key)) {
                continue;
            }
            result.add(arg);
        }
        return new ArrayList<>(result);
    }

    private static boolean containsKey(Set<String> args, String arg) {
        var key = systemPropertyKey(arg);
        if (key != null) {
            return args.stream().map(RunSupport::systemPropertyKey).anyMatch(key::equals);
        }
        return args.contains(arg);
    }

    private static @Nullable String systemPropertyKey(String arg) {
        if (!arg.startsWith("-D")) {
            return null;
        }
        var eq = arg.indexOf('=');
        return eq >= 0 ? arg.substring(2, eq) : arg.substring(2);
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
