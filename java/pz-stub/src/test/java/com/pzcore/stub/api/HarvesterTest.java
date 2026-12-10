package com.pzcore.stub.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.stub.TestJar;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HarvesterTest {
    @TempDir
    Path temp;

    @Test
    void writesOriginalClasses() throws IOException {
        var source = TestJar.write(temp.resolve("game.jar"), "com/pzcore/stub/fixture/ApiRoot.class");
        var output = temp.resolve("out");
        try (var jar = GameJar.open(source)) {
            var count = Harvester.harvest(jar, Set.of("com/pzcore/stub/fixture/ApiRoot"), output);
            assertEquals(1, count);
        }
        assertTrue(Files.isRegularFile(output.resolve("com/pzcore/stub/fixture/ApiRoot.class")));
    }

    @Test
    void skipsUnsafeNames() {
        assertFalse(Harvester.isSafeName("zombie/../evil"));
        assertFalse(Harvester.isSafeName("/absolute/Name"));
        assertFalse(Harvester.isSafeName("zombie\\evil"));
        assertTrue(Harvester.isSafeName("zombie/iso/IsoPlayer"));
    }
}
