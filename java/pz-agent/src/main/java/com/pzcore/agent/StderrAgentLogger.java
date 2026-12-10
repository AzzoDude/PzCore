package com.pzcore.agent;

final class StderrAgentLogger implements AgentLogger {
    static final StderrAgentLogger INSTANCE = new StderrAgentLogger();

    private StderrAgentLogger() {}

    @Override
    public void log(String message) {
        try {
            System.err.println("[PzAgent] " + message);
        } catch (Throwable _) {
            // Logging must never throw into agent or game code.
        }
    }
}
