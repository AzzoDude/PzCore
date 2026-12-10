package com.pzcore.agent.method;

import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Optional;

/**
 * A parsed method descriptor such as {@code (Lzombie/Foo;I)Ljava/lang/String;}.
 *
 * <p>All descriptor inspection goes through {@link MethodTypeDesc} here instead of ad-hoc
 * substring parsing, so the parameter/return manipulations exist in exactly one place.
 * Parameter types are derived once at construction and reused by every accessor.
 */
public record MethodSignature(MethodTypeDesc type, List<String> parameterTypes) {
    public MethodSignature {
        if (type == null) {
            throw new IllegalArgumentException("type is required");
        }
        parameterTypes = parameterTypes == null
                ? type.parameterList().stream()
                        .map(desc -> desc.descriptorString())
                        .toList()
                : List.copyOf(parameterTypes);
    }

    public static MethodSignature parse(String descriptor) {
        return new MethodSignature(MethodTypeDesc.ofDescriptor(descriptor), null);
    }

    public static MethodSignature of(MethodTypeDesc type) {
        return new MethodSignature(type, null);
    }

    /**
     * Parameter list substring of a valid descriptor, e.g. {@code "(I)"} for {@code "(I)V"}.
     * Fast path for callers that only need the parameter string and must not pay for parsing.
     */
    public static String paramsOf(String descriptor) {
        return descriptor.substring(0, descriptor.indexOf(')') + 1);
    }

    public String descriptor() {
        return type.descriptorString();
    }

    /** Parameter list including parentheses, e.g. {@code (I)} or {@code ()}. */
    public String params() {
        return "(" + String.join("", parameterTypes) + ")";
    }

    public Optional<String> firstParameterType() {
        return parameterTypes.isEmpty() ? Optional.empty() : Optional.of(parameterTypes.getFirst());
    }

    public Optional<String> lastParameterType() {
        return parameterTypes.isEmpty() ? Optional.empty() : Optional.of(parameterTypes.getLast());
    }

    /** Parameter list with the first parameter removed; unchanged when there are no parameters. */
    public String paramsAfterFirst() {
        if (parameterTypes.isEmpty()) {
            return params();
        }
        return "(" + String.join("", parameterTypes.subList(1, parameterTypes.size())) + ")";
    }

    /** This signature without its last parameter (return type unchanged); {@code this} when empty. */
    public MethodSignature withoutLastParameter() {
        if (parameterTypes.isEmpty()) {
            return this;
        }
        var kept = parameterTypes.subList(0, parameterTypes.size() - 1);
        return withParameters(String.join("", kept), returnType());
    }

    public String returnType() {
        return type.returnType().descriptorString();
    }

    public boolean returnsVoid() {
        return returnType().equals("V");
    }

    public MethodSignature prependParameter(String parameterDescriptor) {
        return withParameters(parameterDescriptor + String.join("", parameterTypes), returnType());
    }

    public MethodSignature appendParameter(String parameterDescriptor) {
        return withParameters(String.join("", parameterTypes) + parameterDescriptor, returnType());
    }

    public MethodSignature withReturn(String returnDescriptor) {
        return withParameters(String.join("", parameterTypes), returnDescriptor);
    }

    private MethodSignature withParameters(String innerParams, String returnDescriptor) {
        return parse("(" + innerParams + ")" + returnDescriptor);
    }

    @Override
    public String toString() {
        return descriptor();
    }
}
