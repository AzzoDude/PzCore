package com.pzcore.stub.api;

import java.util.HashSet;
import java.util.Set;

/** Whether an internal class name belongs to a JDK module package. */
final class JdkPackages {
    private static final Set<String> PACKAGES = bootPackages();

    private JdkPackages() {}

    static boolean isJdk(String internalName) {
        var slash = internalName.lastIndexOf('/');
        var packageName = slash < 0 ? "" : internalName.substring(0, slash).replace('/', '.');
        return PACKAGES.contains(packageName);
    }

    private static Set<String> bootPackages() {
        var packages = new HashSet<String>();
        for (var module : ModuleLayer.boot().modules()) {
            packages.addAll(module.getPackages());
        }
        return Set.copyOf(packages);
    }
}
