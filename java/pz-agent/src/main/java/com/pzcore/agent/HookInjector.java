package com.pzcore.agent;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.ReturnInstruction;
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
        var changed = new boolean[1];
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
            builder.transformCode(code, transform(className, methodHooks, changed));
        });
        var transformed = CLASS_FILE.transformClass(model, transform);
        return changed[0] ? transformed : null;
    }

    private static List<MethodHook> hooksFor(List<MethodHook> hooks, MethodModel method) {
        var name = method.methodName().stringValue();
        var descriptor = method.methodType().stringValue();
        if (name.startsWith("<") || !descriptor.equals("()V") || method.flags().has(AccessFlag.STATIC)) {
            return List.of();
        }
        return hooks.stream()
                .filter(hook -> hook.enter().isPresent() || hook.exit().isPresent())
                .filter(hook ->
                        hook.methodName().equals(name) && hook.descriptor().equals(descriptor))
                .toList();
    }

    private static CodeTransform transform(String className, List<MethodHook> hooks, boolean[] changed) {
        var enters = hooks.stream().filter(hook -> hook.enter().isPresent()).toList();
        var exits = hooks.stream().filter(hook -> hook.exit().isPresent()).toList();
        var first = new boolean[] {true};
        return (builder, element) -> {
            if (first[0]) {
                first[0] = false;
                if (!enters.isEmpty()) {
                    emit(builder, className, enters, true);
                    changed[0] = true;
                }
            }
            if (!exits.isEmpty() && element instanceof ReturnInstruction) {
                emit(builder, className, exits, false);
                changed[0] = true;
            }
            builder.with(element);
        };
    }

    private static void emit(CodeBuilder builder, String className, List<MethodHook> hooks, boolean enter) {
        var type = MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.of(className.replace('/', '.')));
        for (var hook : hooks) {
            var hookMethod = enter ? hook.enter() : hook.exit();
            hookMethod.ifPresent(name -> guard(builder, () -> {
                builder.aload(0);
                builder.invokestatic(ClassDesc.of(hook.hookClass().replace('/', '.')), name, type);
            }));
        }
    }

    private static void guard(CodeBuilder builder, Runnable call) {
        var start = builder.newLabel();
        var end = builder.newLabel();
        var handler = builder.newLabel();
        var after = builder.newLabel();

        builder.labelBinding(start);
        call.run();
        builder.labelBinding(end);
        builder.goto_(after);
        builder.labelBinding(handler);
        builder.invokestatic(AGENT, "hookFailed", REPORT_FAILURE);
        builder.labelBinding(after);
        builder.exceptionCatchAll(start, end, handler);
    }
}
