package com.pzcore.sdk.gradle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Launcher configuration for a dev run, read from the game's
 * {@code ProjectZomboid64.json} when present and falling back to the official
 * defaults when it is not. The file is only ever read - dev runs are configured
 * through the {@code pzCore} Gradle DSL instead of editing the game install.
 */
public final class GameConfig {
    private static final List<String> DEFAULT_VM_ARGS = List.of(
            "-Djava.awt.headless=true",
            "--enable-native-access=ALL-UNNAMED",
            "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
            "-Xmx3072m",
            "-Dzomboid.steam=1",
            "-Dzomboid.znetlog=1",
            "-Djava.library.path=win64/;.",
            "-XX:-CreateCoredumpOnCrash",
            "-XX:-OmitStackTraceInFastThrow");

    private final String mainClass;
    private final List<String> classpath;
    private final List<String> vmArgs;

    private GameConfig(String mainClass, List<String> classpath, List<String> vmArgs) {
        this.mainClass = mainClass;
        this.classpath = List.copyOf(classpath);
        this.vmArgs = List.copyOf(vmArgs);
    }

    /** Reads {@code launcherJson} if present, otherwise returns the official defaults. */
    public static GameConfig read(Path launcherJson) throws IOException {
        if (!Files.isRegularFile(launcherJson)) {
            return defaults();
        }
        var text = Files.readString(launcherJson);
        var main = stringValue(text, "mainClass");
        var classpath = stringArray(text, "classpath");
        var vmArgs = stringArray(text, "vmArgs");
        return new GameConfig(
                main != null ? main.replace('/', '.') : "zombie.gameStates.MainScreenState",
                classpath.isEmpty() ? List.of(".", "projectzomboid.jar") : classpath,
                vmArgs.isEmpty() ? DEFAULT_VM_ARGS : vmArgs);
    }

    /** Built-in copies of the official launcher defaults. */
    public static GameConfig defaults() {
        return new GameConfig("zombie.gameStates.MainScreenState", List.of(".", "projectzomboid.jar"), DEFAULT_VM_ARGS);
    }

    public String mainClass() {
        return mainClass;
    }

    public List<String> classpath() {
        return classpath;
    }

    public List<String> vmArgs() {
        return vmArgs;
    }

    private static String stringValue(String text, String key) {
        var colon = valueStart(text, key);
        if (colon < 0) {
            return null;
        }
        var end = new int[1];
        return readString(text, colon, end);
    }

    private static List<String> stringArray(String text, String key) {
        var colon = valueStart(text, key);
        if (colon < 0) {
            return List.of();
        }
        var out = new ArrayList<String>();
        var inString = false;
        var escaped = false;
        var sb = new StringBuilder();
        for (var i = colon; i < text.length(); i++) {
            var ch = text.charAt(i);
            if (inString) {
                if (escaped) {
                    sb.append(ch);
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    out.add(sb.toString());
                    sb.setLength(0);
                    inString = false;
                } else {
                    sb.append(ch);
                }
            } else if (ch == '"') {
                inString = true;
            } else if (ch == ']' && !out.isEmpty()) {
                break;
            } else if (ch == ']' && sb.length() == 0 && out.isEmpty()) {
                break;
            }
        }
        return out;
    }

    private static int valueStart(String text, String key) {
        var needle = "\"" + key + "\"";
        var idx = text.indexOf(needle);
        if (idx < 0) {
            return -1;
        }
        var colon = text.indexOf(':', idx + needle.length());
        return colon < 0 ? -1 : colon + 1;
    }

    private static String readString(String text, int start, int[] endOut) {
        var quote = text.indexOf('"', start);
        if (quote < 0) {
            return null;
        }
        var sb = new StringBuilder();
        var escaped = false;
        for (var i = quote + 1; i < text.length(); i++) {
            var ch = text.charAt(i);
            if (escaped) {
                sb.append(ch);
                escaped = false;
            } else if (ch == '\\') {
                escaped = true;
            } else if (ch == '"') {
                endOut[0] = i + 1;
                return sb.toString();
            } else {
                sb.append(ch);
            }
        }
        return null;
    }
}
