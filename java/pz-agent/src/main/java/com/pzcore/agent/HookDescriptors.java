package com.pzcore.agent;

import java.lang.classfile.TypeKind;
import java.util.ArrayList;
import java.util.List;

final class HookDescriptors {
    private HookDescriptors() {}

    static String baseParameters(String targetClass, String targetDescriptor, boolean isStatic) {
        var parameters = targetDescriptor.substring(1, targetDescriptor.indexOf(')'));
        return (isStatic ? "(" : "(L" + targetClass + ";") + parameters;
    }

    static String enter(String base, boolean cancel) {
        return base + (cancel ? ")Z" : ")V");
    }

    static String exit(String base) {
        return base + ")V";
    }

    static String returnHook(String base, String returnType) {
        return base + returnType + ")" + returnType;
    }

    static String thrown(String base) {
        return base + "Ljava/lang/Throwable;)V";
    }

    static String returnType(String targetDescriptor) {
        return targetDescriptor.substring(targetDescriptor.indexOf(')') + 1);
    }

    static List<String> parameterTypes(String params) {
        var types = new ArrayList<String>();
        var index = 1;
        while (params.charAt(index) != ')') {
            var start = index;
            while (params.charAt(index) == '[') {
                index++;
            }
            if (params.charAt(index) == 'L') {
                index = params.indexOf(';', index) + 1;
            } else {
                index++;
            }
            types.add(params.substring(start, index));
        }
        return types;
    }

    static String paramsWithoutLast(String params) {
        var types = parameterTypes(params);
        if (types.isEmpty()) {
            return params;
        }
        return "(" + String.join("", types.subList(0, types.size() - 1)) + ")";
    }

    static String lastParameter(String params) {
        var types = parameterTypes(params);
        return types.isEmpty() ? "" : types.getLast();
    }

    static List<TypeKind> parameterKinds(String descriptor) {
        var kinds = new ArrayList<TypeKind>();
        var index = 1;
        while (descriptor.charAt(index) != ')') {
            while (descriptor.charAt(index) == '[') {
                index++;
            }
            var type = descriptor.charAt(index);
            if (type == 'L') {
                index = descriptor.indexOf(';', index) + 1;
                kinds.add(TypeKind.REFERENCE);
            } else {
                index++;
                kinds.add(kind(type));
            }
        }
        return kinds;
    }

    private static TypeKind kind(char descriptor) {
        return switch (descriptor) {
            case 'J' -> TypeKind.LONG;
            case 'F' -> TypeKind.FLOAT;
            case 'D' -> TypeKind.DOUBLE;
            case 'L', '[' -> TypeKind.REFERENCE;
            default -> TypeKind.INT;
        };
    }
}
