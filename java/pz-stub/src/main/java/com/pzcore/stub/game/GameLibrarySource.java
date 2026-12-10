package com.pzcore.stub.game;

import java.nio.file.Path;
import java.util.List;

/** A place game installs are looked for, e.g. a Steam or GOG library. */
@FunctionalInterface
interface GameLibrarySource {
    List<Path> gameDirs();
}
