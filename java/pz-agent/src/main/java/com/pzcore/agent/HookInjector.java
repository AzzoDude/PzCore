package com.pzcore.agent;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.List;
import java.util.function.Consumer;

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
            var methodHooks = method == null ? List.<MethodHook>of() : matchingHooks(hooks, method);
            if (methodHooks.isEmpty()) {
                builder.with(code);
                return;
            }
            builder.transformCode(code, injector(className, method, methodHooks, changed));
        });
        var transformed = CLASS_FILE.transformClass(model, transform);
        return changed[0] ? transformed : null;
    }

    static List<MethodHook> matchingHooks(List<MethodHook> hooks, MethodModel method) {
        var name = method.methodName().stringValue();
        if (name.startsWith("<")) {
            return List.of();
        }
        var descriptor = method.methodType().stringValue();
        var params = Descriptors.paramsOf(descriptor);
        var isStatic = method.flags().has(AccessFlag.STATIC);
        return hooks.stream()
                .filter(hook -> hook.targetMethods().contains(name))
                .filter(hook -> hook.targetParams().equals(params))
                .filter(hook -> hook.targetStatic() == isStatic)
                .filter(hook -> hook.targetDescriptor().isEmpty()
                        || hook.targetDescriptor().equals(descriptor))
                .toList();
    }

    private static CodeTransform injector(
            String className, MethodModel method, List<MethodHook> hooks, boolean[] changed) {
        var enters = hooks.stream()
                .filter(hook -> hook.phase() == MethodHook.Phase.ENTER)
                .toList();
        var exits = hooks.stream()
                .filter(hook -> hook.phase() == MethodHook.Phase.EXIT)
                .toList();
        return new Injector(className, method, enters, exits, changed);
    }

    private static final class Injector implements CodeTransform {
        private final String className;
        private final MethodModel method;
        private final List<MethodHook> enters;
        private final List<MethodHook> exits;
        private final boolean[] changed;

        private boolean started;
        private boolean instance;
        private int selfSlot;
        private int[] paramSlots = new int[0];
        private TypeKind[] paramKinds = new TypeKind[0];
        private TypeKind returnKind = TypeKind.VOID;
        private int returnSlot;
        private String base;
        private String returnDescriptor;
        private Label start;

        Injector(
                String className,
                MethodModel method,
                List<MethodHook> enters,
                List<MethodHook> exits,
                boolean[] changed) {
            this.className = className;
            this.method = method;
            this.enters = enters;
            this.exits = exits;
            this.changed = changed;
        }

        @Override
        public void accept(CodeBuilder builder, CodeElement element) {
            if (!started) {
                started = true;
                changed[0] = true;
                capture(builder);
                start = builder.newBoundLabel();
                emitEnters(builder);
            }
            if (element instanceof ReturnInstruction) {
                emitOnReturn(builder);
            }
            builder.with(element);
        }

        @Override
        public void atEnd(CodeBuilder builder) {
            if (!started || exits.stream().allMatch(this::isReturn)) {
                return;
            }
            var end = builder.newBoundLabel();
            var handler = builder.newBoundLabel();
            var throwable = builder.allocateLocal(TypeKind.REFERENCE);
            builder.storeLocal(TypeKind.REFERENCE, throwable);
            for (var hook : exits) {
                if (isReturn(hook)) {
                    continue;
                }
                if (!validHook(hook)) {
                    PzCoreAgent.log("hook " + hook.hookMethod() + " skipped: descriptor does not match target");
                    continue;
                }
                if (isThrown(hook)) {
                    guard(builder, () -> {
                        loadReceiverAndArgs(builder);
                        builder.loadLocal(TypeKind.REFERENCE, throwable);
                        invoke(builder, hook);
                    });
                } else {
                    emitHook(builder, hook);
                }
            }
            builder.loadLocal(TypeKind.REFERENCE, throwable);
            builder.athrow();
            builder.exceptionCatchAll(start, end, handler);
        }

        private void capture(CodeBuilder builder) {
            instance = !method.flags().has(AccessFlag.STATIC);
            if (instance) {
                selfSlot = builder.allocateLocal(TypeKind.REFERENCE);
                builder.loadLocal(TypeKind.REFERENCE, builder.receiverSlot());
                builder.storeLocal(TypeKind.REFERENCE, selfSlot);
            }

            var parameters = method.methodTypeSymbol().parameterList();
            paramSlots = new int[parameters.size()];
            paramKinds = new TypeKind[parameters.size()];
            for (var i = 0; i < parameters.size(); i++) {
                var kind = TypeKind.fromDescriptor(parameters.get(i).descriptorString())
                        .asLoadable();
                var slot = builder.parameterSlot(i);
                var destination = builder.allocateLocal(kind);
                builder.loadLocal(kind, slot);
                builder.storeLocal(kind, destination);
                paramSlots[i] = destination;
                paramKinds[i] = kind;
            }

            var returnDescriptor = method.methodTypeSymbol().returnType().descriptorString();
            returnKind = returnDescriptor.equals("V")
                    ? TypeKind.VOID
                    : TypeKind.fromDescriptor(returnDescriptor).asLoadable();
            if (returnKind != TypeKind.VOID) {
                returnSlot = builder.allocateLocal(returnKind);
            }
            this.returnDescriptor = returnDescriptor;
            base = HookDescriptors.baseParameters(className, method.methodType().stringValue(), !instance);
        }

        private void emitEnters(CodeBuilder builder) {
            for (var hook : enters) {
                if (hook.hookDescriptor().endsWith(")Z")) {
                    var proceed = builder.newLabel();
                    guard(builder, () -> invokeHook(builder, hook), b -> b.iconst_0());
                    builder.ifeq(proceed);
                    emitDefaultReturn(builder);
                    builder.labelBinding(proceed);
                } else {
                    emitHook(builder, hook);
                }
            }
        }

        private void emitHook(CodeBuilder builder, MethodHook hook) {
            guard(builder, () -> invokeHook(builder, hook));
        }

        private void invokeHook(CodeBuilder builder, MethodHook hook) {
            loadReceiverAndArgs(builder);
            invoke(builder, hook);
        }

        private void loadReceiverAndArgs(CodeBuilder builder) {
            if (instance) {
                builder.loadLocal(TypeKind.REFERENCE, selfSlot);
            }
            for (var i = 0; i < paramSlots.length; i++) {
                builder.loadLocal(paramKinds[i], paramSlots[i]);
            }
        }

        private void invoke(CodeBuilder builder, MethodHook hook) {
            builder.invokestatic(
                    ClassDesc.of(hook.hookClass().replace('/', '.')),
                    hook.hookMethod(),
                    MethodTypeDesc.ofDescriptor(hook.hookDescriptor()));
        }

        private void emitDefaultReturn(CodeBuilder builder) {
            switch (returnKind) {
                case VOID -> {}
                case REFERENCE -> builder.aconst_null();
                case LONG -> builder.lconst_0();
                case FLOAT -> builder.fconst_0();
                case DOUBLE -> builder.dconst_0();
                default -> builder.iconst_0();
            }
            builder.return_(returnKind);
        }

        private void emitOnReturn(CodeBuilder builder) {
            if (exits.isEmpty()) {
                return;
            }
            if (returnKind != TypeKind.VOID) {
                builder.storeLocal(returnKind, returnSlot);
            }
            for (var hook : exits) {
                if (isThrown(hook)) {
                    continue;
                }
                if (!validHook(hook)) {
                    PzCoreAgent.log("hook " + hook.hookMethod() + " skipped: descriptor does not match target");
                    continue;
                }
                if (isReturn(hook)) {
                    guard(builder, () -> {
                        loadReceiverAndArgs(builder);
                        builder.loadLocal(returnKind, returnSlot);
                        invoke(builder, hook);
                        builder.storeLocal(returnKind, returnSlot);
                    });
                } else {
                    emitHook(builder, hook);
                }
            }
            if (returnKind != TypeKind.VOID) {
                builder.loadLocal(returnKind, returnSlot);
            }
        }

        private boolean isReturn(MethodHook hook) {
            return !Descriptors.returnsVoid(hook.hookDescriptor());
        }

        private boolean isThrown(MethodHook hook) {
            return Descriptors.returnsVoid(hook.hookDescriptor())
                    && hook.hookDescriptor().endsWith("Ljava/lang/Throwable;)V");
        }

        private boolean validHook(MethodHook hook) {
            if (isReturn(hook)) {
                return returnKind != TypeKind.VOID
                        && hook.hookDescriptor().equals(HookDescriptors.returnHook(base, returnDescriptor));
            }
            if (isThrown(hook)) {
                return hook.hookDescriptor().equals(HookDescriptors.thrown(base));
            }
            return true;
        }
    }

    private static void guard(CodeBuilder builder, Runnable call) {
        guard(builder, call, b -> {});
    }

    private static void guard(CodeBuilder builder, Runnable call, Consumer<CodeBuilder> fallback) {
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
        fallback.accept(builder);
        builder.labelBinding(after);
        builder.exceptionCatchAll(start, end, handler);
    }
}
