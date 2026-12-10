package com.pzcore.agent.method;

import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Optional;

/**
 * A parsed method descriptor such as {@code (Lzombie/Foo;I)Ljava/lang/String;}.
 *
 * <p>All descriptor inspection goes through {@link MethodTypeDesc} here instead of ad-hoc
 * substring parsing, so the parameter/return manipulations exist in exactly one place.
 */
public record MethodSignature(MethodTypeDesc type) {
    public MethodSignature {
        if (type == null) {
            throw new IllegalArgumentException("type is required");
        }
    }

    public static MethodSignature parse(String descriptor) {
        return new MethodSignature(MethodTypeDesc.ofDescriptor(descriptor));
    }

    public static MethodSignature of(MethodTypeDesc type) {
        return new MethodSignature(type);
    }

    public String descriptor() {
        return type.descriptorString();
    }

    /** Parameter list including parentheses, e.g. {@code (I)} or {@code ()}. */
    public String params() {
        return "(" + String.join("", parameterTypes()) + ")";
    }

    /** Descriptor of each parameter type, in declaration order. */
    public List<String> parameterTypes() {
        return type.parameterList().stream()
                .map(desc -> desc.descriptorString())
                .toList();
    }

    public Optional<String> firstParameterType() {
        var parameters = parameterTypes();
        return parameters.isEmpty() ? Optional.empty() : Optional.of(parameters.getFirst());
    }

    public Optional<String> lastParameterType() {
        var parameters = parameterTypes();
        return parameters.isEmpty() ? Optional.empty() : Optional.of(parameters.getLast());
    }

    /** Parameter list with the first parameter removed. Requires at least one parameter. */
    public String paramsAfterFirst() {
        var parameters = parameterTypes();
        if (parameters.isEmpty()) {
            return params();
        }
        return "(" + String.join("", parameters.subList(1, parameters.size())) + ")";
    }

    /** Parameter list with the last parameter removed; unchanged when there are no parameters. */
    public String paramsWithoutLast() {
        var parameters = parameterTypes();
        if (parameters.isEmpty()) {
            return params();
        }
        return "(" + String.join("", parameters.subList(0, parameters.size() - 1)) + ")";
    }

    public String returnType() {
        return type.returnType().descriptorString();
    }

    public boolean returnsVoid() {
        return returnType().equals("V");
    }

    public MethodSignature prependParameter(String parameterDescriptor) {
        return withParameters(parameterDescriptor + String.join("", parameterTypes()), returnType());
    }

    public MethodSignature appendParameter(String parameterDescriptor) {
        return withParameters(String.join("", parameterTypes()) + parameterDescriptor, returnType());
    }

    public MethodSignature withReturn(String returnDescriptor) {
        return withParameters(String.join("", parameterTypes()), returnDescriptor);
    }

    private MethodSignature withParameters(String innerParams, String returnDescriptor) {
        return parse("(" + innerParams + ")" + returnDescriptor);
    }

    @Override
    public String toString() {
        return descriptor();
    }
}
