package com.pzcore.agent;

import java.util.Optional;

record MethodHook(
        String hookClass,
        String methodName,
        String descriptor,
        Optional<String> enter,
        Optional<String> exit,
        Optional<String> returnHook,
        Optional<String> thrown,
        boolean cancel) {
    MethodHook(
            String hookClass, String methodName, String descriptor, Optional<String> enter, Optional<String> exit) {
        this(hookClass, methodName, descriptor, enter, exit, Optional.empty(), Optional.empty(), false);
    }
}
