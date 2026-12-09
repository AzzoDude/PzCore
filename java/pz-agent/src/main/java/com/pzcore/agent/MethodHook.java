package com.pzcore.agent;

import java.util.List;

record MethodHook(
        String hookClass,
        String hookMethod,
        String hookDescriptor,
        List<String> targetMethods,
        String targetParams,
        String targetDescriptor,
        boolean targetStatic,
        Phase phase) {

    MethodHook {
        targetMethods = List.copyOf(targetMethods);
    }

    enum Phase {
        ENTER,
        EXIT
    }
}
