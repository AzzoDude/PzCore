package com.pzcore.agent;

import java.lang.instrument.Instrumentation;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * JVM agent entry point for PzCore.
 *
 * <p>Loaded through {@code -javaagent:pzcore-agent.jar} (premain) or the attach API
 * (agentmain). A guarded transformer is registered, but no game classes are changed yet.
 *
 * <p>This agent supports Java 25 only. It is compiled for Java 25 bytecode, so older
 * JVMs reject it before {@code premain}/{@code agentmain} run; newer JVMs are rejected
 * explicitly at startup.
 */
public final class PzCoreAgent {
    private static final String PREFIX = "[PzAgent] ";
    private static final int SUPPORTED_JAVA_VERSION = 25;
    private static final String ENABLED_PROPERTY = "pzcore.agent.enabled";
    private static final String MODS_PROPERTY = "pzcore.mods";
    private static final int MAX_ARGS_LENGTH = 256;
    private static final int MAX_HOOK_FAILURES = 5;

    private enum State {
        NEW,
        STARTING,
        RUNNING,
        DISABLED
    }

    private record Outcome(State state, String message) {}

    private static final AtomicReference<State> STATE = new AtomicReference<>(State.NEW);
    private static final AtomicInteger HOOK_FAILURES = new AtomicInteger();

    private PzCoreAgent() {}

    public static void premain(String args, Instrumentation inst) {
        start(args, inst);
    }

    public static void agentmain(String args, Instrumentation inst) {
        start(args, inst);
    }

    private static void start(String args, Instrumentation inst) {
        if (!STATE.compareAndSet(State.NEW, State.STARTING)) {
            return;
        }

        try {
            var outcome = evaluate(args);
            if (outcome.state() == State.RUNNING) {
                registerTransformer(inst);
            }
            log(outcome.message());
            STATE.set(outcome.state());
        } catch (Throwable t) {
            STATE.set(State.DISABLED);
            log("initialization failed: " + t.getClass().getName() + messageSuffix(t));
        }
    }

    private static void registerTransformer(Instrumentation inst) {
        if (inst == null) {
            return;
        }
        var registry = ModLoader.load(modsDir());
        inst.addTransformer(new PzCoreTransformer(registry, inst), false);
        if (!registry.isEmpty()) {
            log("hooks: " + registry.size() + " target classes");
        }
    }

    private static Path modsDir() {
        var value = System.getProperty(MODS_PROPERTY);
        if (value == null || value.isBlank()) {
            return Path.of(System.getProperty("user.home"), "Zomboid", "PzCore", "mods");
        }
        try {
            return Path.of(value);
        } catch (InvalidPathException _) {
            return null;
        }
    }

    private static Outcome evaluate(String args) {
        if (isDisabled(args)) {
            return new Outcome(State.DISABLED, "disabled");
        }

        var feature = Runtime.version().feature();
        if (feature != SUPPORTED_JAVA_VERSION) {
            return new Outcome(
                    State.DISABLED,
                    "not started: Java " + SUPPORTED_JAVA_VERSION + " is required, but this JVM is Java " + feature);
        }

        return new Outcome(State.RUNNING, "loaded (args=" + sanitize(args) + ")");
    }

    private static boolean isDisabled(String args) {
        return "false".equalsIgnoreCase(System.getProperty(ENABLED_PROPERTY)) || disablesInArgs(args);
    }

    private static boolean disablesInArgs(String args) {
        if (args == null || args.isEmpty()) {
            return false;
        }

        var prefix = args.substring(0, Math.min(args.length(), MAX_ARGS_LENGTH));
        for (var part : prefix.split(",")) {
            var sep = part.indexOf('=');
            if (sep < 0) continue;
            if (part.substring(0, sep).trim().equalsIgnoreCase("enabled")
                    && part.substring(sep + 1).trim().equalsIgnoreCase("false")) {
                return true;
            }
        }
        return false;
    }

    private static String sanitize(String args) {
        if (args == null) {
            return "null";
        }

        var length = Math.min(args.length(), MAX_ARGS_LENGTH);
        var sb = new StringBuilder(length + 3);
        for (var i = 0; i < length; i++) {
            var c = args.charAt(i);
            sb.append(Character.isISOControl(c) ? '?' : c);
        }
        if (args.length() > MAX_ARGS_LENGTH) {
            sb.append("...");
        }
        return sb.toString();
    }

    private static String messageSuffix(Throwable t) {
        var msg = t.getMessage();
        return msg == null ? "" : ": " + msg;
    }

    static void log(String message) {
        try {
            System.err.println(PREFIX + message);
        } catch (Throwable _) {
        }
    }

    public static void hookFailed(Throwable throwable) {
        try {
            var count = HOOK_FAILURES.incrementAndGet();
            if (count <= MAX_HOOK_FAILURES) {
                log("hook failed: " + throwable.getClass().getName());
            }
        } catch (Throwable _) {
        }
    }
}
