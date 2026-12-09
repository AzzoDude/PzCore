package com.pzcore.agent;

final class Descriptors {
    private Descriptors() {}

    static String paramsOf(String methodDescriptor) {
        var end = methodDescriptor.indexOf(')');
        return methodDescriptor.substring(0, end + 1);
    }

    static String firstParameterType(String methodDescriptor) {
        if (methodDescriptor.length() < 3 || methodDescriptor.charAt(1) == ')') {
            return null;
        }
        return methodDescriptor.substring(1, afterFirstParameter(methodDescriptor));
    }

    static String paramsAfterFirst(String methodDescriptor) {
        var end = methodDescriptor.indexOf(')');
        return "(" + methodDescriptor.substring(afterFirstParameter(methodDescriptor), end + 1);
    }

    static boolean returnsVoid(String methodDescriptor) {
        return methodDescriptor.endsWith(")V");
    }

    private static int afterFirstParameter(String methodDescriptor) {
        var index = 1;
        while (methodDescriptor.charAt(index) == '[') {
            index++;
        }
        if (methodDescriptor.charAt(index) == 'L') {
            return methodDescriptor.indexOf(';', index) + 1;
        }
        return index + 1;
    }
}
