package com.pzcore.agent;

import java.util.Optional;

record MethodHook(
        String hookClass, String methodName, String descriptor, Optional<String> enter, Optional<String> exit) {}
