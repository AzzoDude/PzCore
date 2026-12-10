package com.pzcore.agent;

import com.pzcore.agent.mods.LoadedMods;
import com.pzcore.agent.mods.ModLoader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Command-line hook validator: loads the mods at a path and reports every hook that could
 * not be resolved to a target, reusing the loader's own diagnostics.
 */
public final class Validate {
    private Validate() {}

    public static void main(String[] args) {
        var mods = option(args, "--mods");
        if (mods == null) {
            System.err.println("Usage: Validate --mods <path>");
            throw new IllegalArgumentException("--mods is required");
        }
        try {
            var report = validate(Path.of(mods));
            report.resolved().forEach(line -> System.out.println("resolved   " + line));
            report.unresolved().forEach(line -> System.out.println("unresolved " + line));
            System.out.println("hooks: " + report.resolved().size() + " resolved, "
                    + report.unresolved().size() + " unresolved");
            if (!report.isClean()) {
                throw new IllegalStateException(
                        "unresolved hooks: " + report.unresolved().size());
            }
        } catch (IOException e) {
            throw new IllegalStateException("validation failed", e);
        }
    }

    static Report validate(Path path) throws IOException {
        var mods = ModLoader.load(path);
        var resolved = new ArrayList<String>();
        for (var target : mods.registry().all().entrySet()) {
            for (var hook : target.getValue()) {
                resolved.add(hook.hookClass() + "#" + hook.hookMethod() + " -> " + target.getKey() + "#"
                        + String.join("|", hook.targetMethods()) + hook.targetParams() + " " + hook.phase());
            }
        }
        var unresolved = mods.skipped().stream().map(LoadedMods.Skipped::line).toList();
        return new Report(List.copyOf(resolved), unresolved);
    }

    private static String option(String[] args, String name) {
        for (var i = 0; i < args.length - 1; i++) {
            if (args[i].equals(name)) {
                return args[i + 1];
            }
        }
        return null;
    }

    record Report(List<String> resolved, List<String> unresolved) {
        boolean isClean() {
            return unresolved.isEmpty();
        }
    }
}
