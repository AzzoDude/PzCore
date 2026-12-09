package com.pzcore.agent;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;

class PzCoreAgentTest {
    private static final int JAVA_25_MAJOR_VERSION = 69;
    private static final String AGENT_CLASS = "com.pzcore.agent.PzCoreAgent";
    private static final String MODS_ARG = "-Dpzcore.mods=" + Path.of("build", "empty-mods");

    @Test
    void runsOnJava25() {
        assertEquals(25, Runtime.version().feature());
    }

    @Test
    void targetsJava25Bytecode() throws IOException {
        try (InputStream stream = PzCoreAgent.class.getResourceAsStream("PzCoreAgent.class")) {
            assertNotNull(stream);

            DataInputStream classFile = new DataInputStream(stream);
            assertEquals(0xCAFEBABE, classFile.readInt());
            classFile.readUnsignedShort();
            assertEquals(JAVA_25_MAJOR_VERSION, classFile.readUnsignedShort());
        }
    }

    @Test
    void jarDeclaresAgentEntryPoints() throws IOException {
        try (JarFile jar = new JarFile(agentJar().toFile())) {
            Manifest manifest = jar.getManifest();
            var attributes = manifest.getMainAttributes();

            assertEquals(AGENT_CLASS, attributes.getValue("Premain-Class"));
            assertEquals(AGENT_CLASS, attributes.getValue("Agent-Class"));
            assertEquals("com.pzcore.agent", attributes.getValue("Automatic-Module-Name"));
            assertEquals("true", attributes.getValue("Can-Retransform-Classes"));
        }
    }

    @Test
    void jarDependsOnlyOnJavaBaseAndInstrument() throws Exception {
        Process process = new ProcessBuilder(
                        jdepsBinary().toString(),
                        "--print-module-deps",
                        "--multi-release",
                        "25",
                        agentJar().toString())
                .redirectErrorStream(true)
                .start();

        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();

        assertTrue(process.waitFor(30, TimeUnit.SECONDS), output);
        assertEquals(0, process.exitValue(), output);
        assertEquals("java.base,java.instrument", output);
    }

    @Test
    void startsOnJava25() throws Exception {
        Process process = new ProcessBuilder(javaBinary().toString(), MODS_ARG, "-javaagent:" + agentJar(), "-version")
                .redirectErrorStream(true)
                .start();

        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertTrue(process.waitFor(30, TimeUnit.SECONDS), output);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("[PzAgent] loaded"), output);
    }

    @Test
    void killSwitchDisablesAgent() throws Exception {
        Process process = new ProcessBuilder(
                        javaBinary().toString(),
                        MODS_ARG,
                        "-Dpzcore.agent.enabled=false",
                        "-javaagent:" + agentJar(),
                        "-version")
                .redirectErrorStream(true)
                .start();

        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertTrue(process.waitFor(30, TimeUnit.SECONDS), output);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("[PzAgent] disabled"), output);
        assertFalse(output.contains("[PzAgent] loaded"), output);
    }

    @Test
    void agentArgsKillSwitchDisablesAgent() throws Exception {
        Process process = new ProcessBuilder(
                        javaBinary().toString(), MODS_ARG, "-javaagent:" + agentJar() + "=enabled=false", "-version")
                .redirectErrorStream(true)
                .start();

        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertTrue(process.waitFor(30, TimeUnit.SECONDS), output);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("[PzAgent] disabled"), output);
        assertFalse(output.contains("[PzAgent] loaded"), output);
    }

    @Test
    void malformedAgentArgsDoNotPreventStartup() throws Exception {
        Process process = new ProcessBuilder(
                        javaBinary().toString(),
                        MODS_ARG,
                        "-javaagent:" + agentJar() + "=%%%,,,enabled,===",
                        "-version")
                .redirectErrorStream(true)
                .start();

        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertTrue(process.waitFor(30, TimeUnit.SECONDS), output);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("[PzAgent] loaded"), output);
    }

    @Test
    void premainIsIdempotent() {
        assertDoesNotThrow(() -> {
            PzCoreAgent.premain(null, null);
            PzCoreAgent.premain(null, null);
        });
    }

    private static Path javaBinary() {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executable);
    }

    private static Path jdepsBinary() {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "jdeps.exe" : "jdeps";
        return Path.of(System.getProperty("java.home"), "bin", executable);
    }

    private static Path agentJar() {
        String path = System.getProperty("agent.jar");
        assertNotNull(path, "agent.jar system property is missing");
        return Path.of(path);
    }
}
