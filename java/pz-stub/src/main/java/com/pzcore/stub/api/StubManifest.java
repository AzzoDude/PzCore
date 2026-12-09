package com.pzcore.stub.api;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

final class StubManifest {
    private static final int MAX_LINE = 72;

    private final Map<String, String> attributes = new LinkedHashMap<>();

    StubManifest put(String name, String value) {
        attributes.put(name, value);
        return this;
    }

    byte[] toBytes() {
        var text = new StringBuilder();
        for (var attribute : attributes.entrySet()) {
            append(text, attribute.getKey() + ": " + attribute.getValue());
        }
        text.append("\r\n");
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static void append(StringBuilder out, String line) {
        var remaining = line;
        var first = true;
        while (!remaining.isEmpty()) {
            var capacity = first ? MAX_LINE : MAX_LINE - 1;
            var count = Math.min(remaining.length(), capacity);
            if (!first) {
                out.append(' ');
            }
            out.append(remaining, 0, count).append("\r\n");
            remaining = remaining.substring(count);
            first = false;
        }
    }
}
