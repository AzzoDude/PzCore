package com.pzcore.agent.mods;

import com.pzcore.agent.hooks.HookRegistry;
import java.nio.file.Path;
import java.util.List;

/** Result of scanning a mods path: the resolved hooks plus everything that was skipped. */
public record LoadedMods(HookRegistry registry, List<Path> jars, List<Skipped> skipped) {
    public static final LoadedMods EMPTY = new LoadedMods(HookRegistry.EMPTY, List.of(), List.of());

    public LoadedMods {
        jars = List.copyOf(jars);
        skipped = List.copyOf(skipped);
    }

    /**
     * A hook (or jar) that was not loaded, with the reason. Returned as data so callers can
     * log it or report it — the loader itself has no logging side effects.
     */
    public record Skipped(Path jar, String hookClass, String hookMethod, String hookDescriptor, String reason) {
        /** Agent log line for this skip. */
        public String message() {
            var jarName = jar == null ? "?" : jar.getFileName().toString();
            if (hookClass.isEmpty() && hookMethod.isEmpty()) {
                return "mod " + jarName + " failed: " + reason;
            }
            if (hookMethod.isEmpty()) {
                return "mod " + jarName + " " + hookClass + " skipped: " + reason;
            }
            return "mod " + jarName + " " + hookClass + " " + hookMethod + " skipped: " + reason;
        }

        /** One-line {@code Validate} report entry for this skip. */
        public String line() {
            if (hookMethod.isEmpty()) {
                return hookClass.isEmpty()
                        ? jar.getFileName().toString() + " (" + reason + ")"
                        : hookClass + " (" + reason + ")";
            }
            return hookDescriptor.isEmpty()
                    ? hookClass + "#" + hookMethod
                    : hookClass + "#" + hookMethod + " " + hookDescriptor;
        }
    }
}
