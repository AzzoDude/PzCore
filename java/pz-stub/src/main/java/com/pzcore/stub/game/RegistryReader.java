package com.pzcore.stub.game;

import java.util.Optional;

@FunctionalInterface
public interface RegistryReader {
    Optional<String> read(String key, String name);
}
