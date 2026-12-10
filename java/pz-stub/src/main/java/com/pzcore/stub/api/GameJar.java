package com.pzcore.stub.api;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.zip.ZipFile;

/**
 * An opened game jar plus its effective class entries: for multi-release jars the highest
 * {@code META-INF/versions/<25} entry wins, entries above Java 25 are ignored. Shared by
 * {@link ApiClosure} and {@link StubWriter} so a jar is opened and indexed only once.
 */
public final class GameJar implements AutoCloseable {
    static final int TARGET_VERSION = 25;

    private final Path path;
    private final ZipFile zip;
    private final Map<String, String> entries;
    private volatile String sha256;

    private GameJar(Path path, ZipFile zip, Map<String, String> entries) {
        this.path = path;
        this.zip = zip;
        this.entries = entries;
    }

    public static GameJar open(Path path) throws IOException {
        var zip = new ZipFile(Objects.requireNonNull(path).toFile());
        try {
            var names = new ArrayList<String>();
            var scan = zip.entries();
            while (scan.hasMoreElements()) {
                names.add(scan.nextElement().getName());
            }
            return new GameJar(path, zip, Map.copyOf(effectiveEntries(names)));
        } catch (RuntimeException e) {
            zip.close();
            throw e;
        }
    }

    public Path path() {
        return path;
    }

    /** Effective entries keyed by class name (internal, without {@code .class}). */
    public Map<String, String> entries() {
        return entries;
    }

    public Optional<byte[]> read(String className) throws IOException {
        var entryName = entries.get(className);
        if (entryName == null) {
            return Optional.empty();
        }
        var entry = zip.getEntry(entryName);
        if (entry == null) {
            return Optional.empty();
        }
        try (var in = zip.getInputStream(entry)) {
            return Optional.of(in.readAllBytes());
        }
    }

    /** SHA-256 of the jar file, computed once and cached. */
    public String sha256() throws IOException {
        var result = sha256;
        if (result == null) {
            result = sha256(path);
            sha256 = result;
        }
        return result;
    }

    static String sha256(Path file) throws IOException {
        var digest = digest();
        try (var in = new DigestInputStream(Files.newInputStream(file), digest)) {
            in.readAllBytes();
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }

    static Map<String, String> effectiveEntries(Iterable<String> names) {
        var versions = new HashMap<String, Integer>();
        var entries = new TreeMap<String, String>();
        for (var name : names) {
            if (!name.endsWith(".class") || name.endsWith("/module-info.class") || name.equals("module-info.class")) {
                continue;
            }
            if (name.startsWith("META-INF/versions/")) {
                var rest = name.substring("META-INF/versions/".length());
                var slash = rest.indexOf('/');
                if (slash < 0) {
                    continue;
                }
                int version;
                try {
                    version = Integer.parseInt(rest.substring(0, slash));
                } catch (NumberFormatException _) {
                    continue;
                }
                if (version > TARGET_VERSION) {
                    continue;
                }
                var className = rest.substring(slash + 1, rest.length() - ".class".length());
                var previous = versions.get(className);
                if (previous == null || version > previous) {
                    versions.put(className, version);
                    entries.put(className, name);
                }
            } else if (!name.startsWith("META-INF/")) {
                var className = name.substring(0, name.length() - ".class".length());
                if (!versions.containsKey(className)) {
                    entries.put(className, name);
                }
            }
        }
        return entries;
    }
}
