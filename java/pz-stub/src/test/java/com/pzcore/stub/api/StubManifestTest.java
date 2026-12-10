package com.pzcore.stub.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;

class StubManifestTest {
    private static final String SHA = "0123456789abcdef".repeat(4);

    @Test
    void foldsLinesAtSeventyTwoBytes() {
        var text = new String(new StubManifest().put("PzCore-Game-SHA256", SHA).toBytes(), StandardCharsets.US_ASCII);

        for (var line : text.lines().toList()) {
            assertTrue(line.getBytes(StandardCharsets.US_ASCII).length <= 72, line);
        }
    }

    @Test
    void roundTripsThroughJdkManifest() throws Exception {
        var bytes = new StubManifest()
                .put("PzCore-Game-SHA256", SHA)
                .put("PzCore-Stub-Classes", "6196")
                .toBytes();
        var manifest = new Manifest(new ByteArrayInputStream(bytes));

        assertEquals(SHA, manifest.getMainAttributes().getValue("PzCore-Game-SHA256"));
        assertEquals("6196", manifest.getMainAttributes().getValue("PzCore-Stub-Classes"));
    }

    @Test
    void endsWithBlankLine() {
        var text = new String(new StubManifest().put("Manifest-Version", "1.0").toBytes(), StandardCharsets.US_ASCII);

        assertTrue(text.endsWith("\r\n\r\n"));
    }
}
