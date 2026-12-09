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
        Phase phase,
        int order) {
    MethodHook {
        targetMethods = List.copyOf(targetMethods);
    }

    MethodHook(
            String hookClass,
            String hookMethod,
            String hookDescriptor,
            List<String> targetMethods,
            String targetParams,
            String targetDescriptor,
            boolean targetStatic,
            Phase phase) {
        this(
                hookClass,
                hookMethod,
                hookDescriptor,
                targetMethods,
                targetParams,
                targetDescriptor,
                targetStatic,
                phase,
                0);
    }

    enum Phase {
        ENTER,
        EXIT
    }
}
