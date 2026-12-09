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
