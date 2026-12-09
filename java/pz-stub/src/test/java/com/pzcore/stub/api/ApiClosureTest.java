package com.pzcore.stub.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pzcore.stub.TestJar;
import com.pzcore.stub.game.PzGameLocator;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApiClosureTest {
    @TempDir
    Path temp;

    @Test
    void collectsZombieClassesAndSignatureClosure() throws IOException {
        var jar = TestJar.write(
                temp.resolve("fixture.jar"),
                "zombie/fixture/GameClass.class",
                "com/pzcore/stub/fixture/ApiRoot.class",
                "com/pzcore/stub/fixture/ApiMiddle.class",
                "com/pzcore/stub/fixture/ApiExternal.class",
                "com/pzcore/stub/fixture/ApiException.class");

        assertEquals(
                Set.of(
                        "zombie/fixture/GameClass",
                        "com/pzcore/stub/fixture/ApiRoot",
                        "com/pzcore/stub/fixture/ApiMiddle",
                        "com/pzcore/stub/fixture/ApiExternal",
                        "com/pzcore/stub/fixture/ApiException"),
                new ApiClosure(jar).classes());
    }

    @Test
    void effectiveEntriesPrefersHighestApplicableVersion() {
        var entries = ApiClosure.effectiveEntries(List.of(
                "zombie/A.class",
                "META-INF/versions/11/zombie/A.class",
                "META-INF/versions/25/zombie/A.class",
                "META-INF/versions/26/zombie/A.class",
                "META-INF/MANIFEST.MF"));

        assertEquals(Map.of("zombie/A", "META-INF/versions/25/zombie/A.class"), entries);
    }

    @Test
    void effectiveEntriesIsOrderIndependent() {
        var entries = ApiClosure.effectiveEntries(List.of(
                "META-INF/versions/25/zombie/A.class", "zombie/A.class", "META-INF/versions/17/zombie/A.class"));

        assertEquals(Map.of("zombie/A", "META-INF/versions/25/zombie/A.class"), entries);
    }

    @Test
    void recognizesJdkPackagesByModule() {
        assertTrue(ApiClosure.isJdk("java/lang/String"));
        assertTrue(ApiClosure.isJdk("org/w3c/dom/Document"));
        assertFalse(ApiClosure.isJdk("org/joml/Vector3f"));
    }

    @Test
    void realInstallClosureWhenEnabled() throws IOException {
        Assumptions.assumeTrue(Boolean.getBoolean("pzcore.realInstall"));

        var installs = PzGameLocator.windows(null).findAll();
        assertFalse(installs.isEmpty());
        var closure = new ApiClosure(installs.getFirst().resolve("projectzomboid.jar")).classes();

        assertTrue(closure.size() > 5139);
        assertTrue(closure.contains("zombie/gameStates/MainScreenState"));
        assertTrue(closure.contains("org/joml/Vector3f"));
        assertTrue(closure.contains("se/krka/kahlua/vm/KahluaTable"));
    }
}
