package com.pzcore.stub.game;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class WindowsRegistry implements RegistryReader {
    private static final Pattern VALUE = Pattern.compile("^(\\S+)\\s+REG_(?:SZ|EXPAND_SZ)\\s+(.+)$");
    private static final Charset NATIVE_ENCODING = nativeEncoding();
    private static final long TIMEOUT_SECONDS = 5;

    static RegistryReader system() {
        return new WindowsRegistry();
    }

    private WindowsRegistry() {}

    @Override
    public Optional<String> read(String key, String name) {
        Process process = null;
        try {
            process = new ProcessBuilder("reg", "query", key, "/v", name)
                    .redirectErrorStream(true)
                    .start();
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return Optional.empty();
            }
            return parse(new String(process.getInputStream().readAllBytes(), NATIVE_ENCODING), name);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return Optional.empty();
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static Optional<String> parse(String output, String name) {
        for (var line : output.split("\\R")) {
            var matcher = VALUE.matcher(line.strip());
            if (matcher.matches() && matcher.group(1).equalsIgnoreCase(name)) {
                return Optional.of(matcher.group(2).strip());
            }
        }
        return Optional.empty();
    }

    private static Charset nativeEncoding() {
        try {
            return Charset.forName(System.getProperty("native.encoding", StandardCharsets.UTF_8.name()));
        } catch (RuntimeException _) {
            return StandardCharsets.UTF_8;
        }
    }
}
