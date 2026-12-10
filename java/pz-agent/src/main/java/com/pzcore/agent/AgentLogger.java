package com.pzcore.agent;

/**
 * Destination for agent diagnostics. Implementations must never throw: logging runs inside
 * class transformation and startup paths where a failure must not break the host JVM.
 */
@FunctionalInterface
public interface AgentLogger {
    void log(String message);

    /** Logger writing {@code [PzAgent]}-prefixed lines to standard error. */
    static AgentLogger stderr() {
        return StderrAgentLogger.INSTANCE;
    }
}
