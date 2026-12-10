package com.pzcore.stub.game;

import java.nio.file.Path;
import java.util.List;

/** GOG installs: the registry-recorded install dir and the Galaxy library folder. */
final class GogLibrarySource implements GameLibrarySource {
    private final RegistryReader registry;
    private final Path programData;

    GogLibrarySource(RegistryReader registry, Path programData) {
        this.registry = registry;
        this.programData = programData;
    }

    @Override
    public List<Path> gameDirs() {
        return GogLibrary.gameDirs(registry, programData);
    }
}
