package com.pzcore.agent;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.List;

final class HookInjector {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final ClassDesc AGENT = ClassDesc.of("com.pzcore.agent.PzCoreAgent");
    private static final MethodTypeDesc REPORT_FAILURE =
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Throwable);

    private HookInjector() {}

    static byte[] inject(String className, byte[] bytes, List<MethodHook> hooks) {
        var model = CLASS_FILE.parse(bytes);
        var applied = new int[1];
        var transform = ClassTransform.transformingMethods((builder, element) -> {
            if (!(element instanceof CodeModel code)) {
                builder.with(element);
                return;
            }
            var method = code.parent().orElse(null);
            var methodHooks = method == null ? List.<MethodHook>of() : hooksFor(hooks, method);
            if (methodHooks.isEmpty()) {
                builder.with(code);
                return;
            }
            builder.transformCode(code, prepend(className, methodHooks, applied));
        });
        var transformed = CLASS_FILE.transformClass(model, transform);
        return applied[0] == 0 ? null : transformed;
    }

    private static List<MethodHook> hooksFor(List<MethodHook> hooks, MethodModel method) {
        var name = method.methodName().stringValue();
        var descriptor = method.methodType().stringValue();
        if (name.startsWith("<") || !descriptor.equals("()V") || method.flags().has(AccessFlag.STATIC)) {
            return List.of();
        }
        return hooks.stream()
                .filter(hook -> hook.enter().isPresent())
                .filter(hook ->
                        hook.methodName().equals(name) && hook.descriptor().equals(descriptor))
                .toList();
    }

    private static CodeTransform prepend(String className, List<MethodHook> hooks, int[] applied) {
        var first = new boolean[] {true};
        return (builder, element) -> {
            if (first[0]) {
                first[0] = false;
                prepend(builder, className, hooks);
                applied[0]++;
            }
            builder.with(element);
        };
    }

    private static void prepend(CodeBuilder builder, String className, List<MethodHook> hooks) {
        var start = builder.newLabel();
        var end = builder.newLabel();
        var handler = builder.newLabel();
        var after = builder.newLabel();
        var type = MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.of(className.replace('/', '.')));

        builder.labelBinding(start);
        for (var hook : hooks) {
            hook.enter().ifPresent(name -> {
                builder.aload(0);
                builder.invokestatic(ClassDesc.of(hook.hookClass().replace('/', '.')), name, type);
            });
        }
        builder.labelBinding(end);
        builder.goto_(after);
        builder.labelBinding(handler);
        builder.invokestatic(AGENT, "hookFailed", REPORT_FAILURE);
        builder.labelBinding(after);
        builder.exceptionCatchAll(start, end, handler);
    }
}
