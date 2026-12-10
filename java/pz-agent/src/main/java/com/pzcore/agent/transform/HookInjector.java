package com.pzcore.agent.transform;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.MethodHook;
import com.pzcore.agent.method.MethodSignature;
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
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Rewrites game methods to call mod hooks on entry and exit. Enter hooks run before the
 * original body (a cancelling hook returns a default value instead), exit hooks run before
 * every return, and thrown-exit hooks run from a catch-all handler. Every hook call is
 * guarded so a failing hook never breaks the game method.
 */
public final class HookInjector {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final ClassDesc AGENT = ClassDesc.of("com.pzcore.agent.PzCoreAgent");
    private static final MethodTypeDesc REPORT_FAILURE =
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Throwable);
    private static final String THROWABLE_DESCRIPTOR = "Ljava/lang/Throwable;";

    private final AgentLogger logger;

    public HookInjector(AgentLogger logger) {
        this.logger = Objects.requireNonNull(logger);
    }

    /** Returns the transformed class bytes, or {@code null} when no method changed. */
    byte[] inject(String className, byte[] bytes, List<MethodHook> hooks) {
        var model = CLASS_FILE.parse(bytes);
        var prepared = hooks.stream().map(PreparedHook::of).toList();
        var matched = new IdentityHashMap<MethodModel, List<PreparedHook>>();
        var state = new InjectionState();
        // The predicate matches on method headers only, so unmatched methods pass through
        // without their code being parsed; the transform then only visits matched bodies.
        var transform = ClassTransform.transformingMethods(
                method -> {
                    var methodHooks = matching(prepared, method);
                    if (methodHooks.isEmpty()) {
                        return false;
                    }
                    matched.put(method, methodHooks);
                    return true;
                },
                (builder, element) -> {
                    if (!(element instanceof CodeModel code)) {
                        builder.with(element);
                        return;
                    }
                    var method = code.parent().orElse(null);
                    var methodHooks = method == null ? null : matched.get(method);
                    if (methodHooks == null || methodHooks.isEmpty()) {
                        builder.with(code);
                        return;
                    }
                    builder.transformCode(code, injector(className, method, methodHooks, state));
                });
        var transformed = CLASS_FILE.transformClass(model, transform);
        return state.changed ? transformed : null;
    }

    /**
     * Hooks matching a method header (name, static-ness, parameters, descriptor). Cheap
     * checks run first; the descriptor string is only inspected on a name hit.
     */
    private static List<PreparedHook> matching(List<PreparedHook> prepared, MethodModel method) {
        var name = method.methodName().stringValue();
        if (name.startsWith("<")) {
            return List.of();
        }
        var byName = new ArrayList<PreparedHook>();
        for (var hook : prepared) {
            if (hook.hook().targetMethods().contains(name)) {
                byName.add(hook);
            }
        }
        if (byName.isEmpty()) {
            return List.of();
        }
        var descriptor = method.methodType().stringValue();
        var params = descriptor.substring(0, descriptor.indexOf(')') + 1);
        var isStatic = method.flags().has(AccessFlag.STATIC);
        var result = new ArrayList<PreparedHook>(byName.size());
        for (var hook : byName) {
            var target = hook.hook();
            if (target.targetStatic() == isStatic
                    && target.targetParams().equals(params)
                    && (target.targetDescriptor().isEmpty()
                            || target.targetDescriptor().equals(descriptor))) {
                result.add(hook);
            }
        }
        return result;
    }

    private CodeTransform injector(
            String className, MethodModel method, List<PreparedHook> hooks, InjectionState state) {
        return new Injector(logger, className, method, hooks, state);
    }

    /** A hook with its signature parsed and classified once per class transform. */
    private record PreparedHook(MethodHook hook, MethodHook.Kind kind, MethodTypeDesc typeDesc) {
        static PreparedHook of(MethodHook hook) {
            var signature = hook.hookSignature();
            return new PreparedHook(hook, hook.kind(signature), signature.type());
        }
    }

    /** A prepared hook bound to one method, validated once when the method is captured. */
    private record HookCall(PreparedHook prepared, boolean valid) {
        MethodHook hook() {
            return prepared.hook();
        }

        MethodHook.Kind kind() {
            return prepared.kind();
        }

        MethodTypeDesc typeDesc() {
            return prepared.typeDesc();
        }
    }

    /** Whether any method was rewritten during a transform. */
    private static final class InjectionState {
        private boolean changed;
    }

    /** Locals captured at method entry so hooks can be invoked from any point in the body. */
    private static final class CapturedLocals {
        private final boolean instance;
        private final int selfSlot;
        private final int[] paramSlots;
        private final TypeKind[] paramKinds;
        private final TypeKind returnKind;
        private final int returnSlot;
        private final List<HookCall> enters;
        private final List<HookCall> exits;

        CapturedLocals(
                boolean instance,
                int selfSlot,
                int[] paramSlots,
                TypeKind[] paramKinds,
                TypeKind returnKind,
                int returnSlot,
                List<HookCall> enters,
                List<HookCall> exits) {
            this.instance = instance;
            this.selfSlot = selfSlot;
            this.paramSlots = paramSlots;
            this.paramKinds = paramKinds;
            this.returnKind = returnKind;
            this.returnSlot = returnSlot;
            this.enters = enters;
            this.exits = exits;
        }
    }

    private static final class Injector implements CodeTransform {
        private final AgentLogger logger;
        private final String className;
        private final MethodModel method;
        private final List<PreparedHook> hooks;
        private final InjectionState state;

        private boolean started;
        private CapturedLocals captured;
        private Label start;

        Injector(
                AgentLogger logger,
                String className,
                MethodModel method,
                List<PreparedHook> hooks,
                InjectionState state) {
            this.logger = logger;
            this.className = className;
            this.method = method;
            this.hooks = hooks;
            this.state = state;
        }

        @Override
        public void accept(CodeBuilder builder, CodeElement element) {
            if (!started) {
                started = true;
                state.changed = true;
                captured = capture(builder);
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
            if (!started || captured.exits.stream().allMatch(call -> call.kind() == MethodHook.Kind.EXIT_RETURN)) {
                return;
            }
            var end = builder.newBoundLabel();
            var handler = builder.newBoundLabel();
            var throwable = builder.allocateLocal(TypeKind.REFERENCE);
            builder.storeLocal(TypeKind.REFERENCE, throwable);
            for (var call : captured.exits) {
                if (call.kind() == MethodHook.Kind.EXIT_RETURN) {
                    continue;
                }
                if (!call.valid()) {
                    logger.log("hook " + call.hook().hookMethod() + " skipped: descriptor does not match target");
                    continue;
                }
                if (call.kind() == MethodHook.Kind.EXIT_THROWN) {
                    guard(builder, () -> {
                        loadReceiverAndArgs(builder);
                        builder.loadLocal(TypeKind.REFERENCE, throwable);
                        invoke(builder, call);
                    });
                } else {
                    emitHook(builder, call);
                }
            }
            builder.loadLocal(TypeKind.REFERENCE, throwable);
            builder.athrow();
            builder.exceptionCatchAll(start, end, handler);
        }

        private CapturedLocals capture(CodeBuilder builder) {
            var instance = !method.flags().has(AccessFlag.STATIC);
            var selfSlot = 0;
            if (instance) {
                selfSlot = builder.allocateLocal(TypeKind.REFERENCE);
                builder.loadLocal(TypeKind.REFERENCE, builder.receiverSlot());
                builder.storeLocal(TypeKind.REFERENCE, selfSlot);
            }

            var parameters = method.methodTypeSymbol().parameterList();
            var paramSlots = new int[parameters.size()];
            var paramKinds = new TypeKind[parameters.size()];
            for (var i = 0; i < parameters.size(); i++) {
                var kind = TypeKind.fromDescriptor(parameters.get(i).descriptorString())
                        .asLoadable();
                var destination = builder.allocateLocal(kind);
                builder.loadLocal(kind, builder.parameterSlot(i));
                builder.storeLocal(kind, destination);
                paramSlots[i] = destination;
                paramKinds[i] = kind;
            }

            var returnDescriptor = method.methodTypeSymbol().returnType().descriptorString();
            var returnKind = returnDescriptor.equals("V")
                    ? TypeKind.VOID
                    : TypeKind.fromDescriptor(returnDescriptor).asLoadable();
            var returnSlot = returnKind == TypeKind.VOID ? 0 : builder.allocateLocal(returnKind);

            var signature = MethodSignature.parse(method.methodType().stringValue());
            var base = instance ? signature.prependParameter("L" + className + ";") : signature;

            var enters = new ArrayList<HookCall>();
            var exits = new ArrayList<HookCall>();
            for (var prepared : hooks) {
                var call = hookCall(prepared, base, returnKind, returnDescriptor);
                if (prepared.hook().phase() == MethodHook.Phase.ENTER) {
                    enters.add(call);
                } else {
                    exits.add(call);
                }
            }
            return new CapturedLocals(
                    instance,
                    selfSlot,
                    paramSlots,
                    paramKinds,
                    returnKind,
                    returnSlot,
                    List.copyOf(enters),
                    List.copyOf(exits));
        }

        private HookCall hookCall(
                PreparedHook prepared, MethodSignature base, TypeKind returnKind, String returnDescriptor) {
            var descriptor = prepared.hook().hookDescriptor();
            var valid = switch (prepared.kind()) {
                case EXIT_RETURN ->
                    returnKind != TypeKind.VOID
                            && descriptor.equals(base.appendParameter(returnDescriptor)
                                    .withReturn(returnDescriptor)
                                    .descriptor());
                case EXIT_THROWN ->
                    descriptor.equals(base.appendParameter(THROWABLE_DESCRIPTOR)
                            .withReturn("V")
                            .descriptor());
                default -> true;
            };
            return new HookCall(prepared, valid);
        }

        private void emitEnters(CodeBuilder builder) {
            for (var call : captured.enters) {
                if (call.kind() == MethodHook.Kind.ENTER_CANCEL) {
                    var proceed = builder.newLabel();
                    guard(builder, () -> invokeHook(builder, call), b -> b.iconst_0());
                    builder.ifeq(proceed);
                    emitDefaultReturn(builder);
                    builder.labelBinding(proceed);
                } else {
                    emitHook(builder, call);
                }
            }
        }

        private void emitHook(CodeBuilder builder, HookCall call) {
            guard(builder, () -> invokeHook(builder, call));
        }

        private void invokeHook(CodeBuilder builder, HookCall call) {
            loadReceiverAndArgs(builder);
            invoke(builder, call);
        }

        private void loadReceiverAndArgs(CodeBuilder builder) {
            if (captured.instance) {
                builder.loadLocal(TypeKind.REFERENCE, captured.selfSlot);
            }
            for (var i = 0; i < captured.paramSlots.length; i++) {
                builder.loadLocal(captured.paramKinds[i], captured.paramSlots[i]);
            }
        }

        private void invoke(CodeBuilder builder, HookCall call) {
            builder.invokestatic(
                    ClassDesc.of(call.hook().hookClass().replace('/', '.')),
                    call.hook().hookMethod(),
                    call.typeDesc());
        }

        private void emitDefaultReturn(CodeBuilder builder) {
            switch (captured.returnKind) {
                case VOID -> {}
                case REFERENCE -> builder.aconst_null();
                case LONG -> builder.lconst_0();
                case FLOAT -> builder.fconst_0();
                case DOUBLE -> builder.dconst_0();
                default -> builder.iconst_0();
            }
            builder.return_(captured.returnKind);
        }

        private void emitOnReturn(CodeBuilder builder) {
            if (captured.exits.isEmpty()) {
                return;
            }
            if (captured.returnKind != TypeKind.VOID) {
                builder.storeLocal(captured.returnKind, captured.returnSlot);
            }
            for (var call : captured.exits) {
                if (call.kind() == MethodHook.Kind.EXIT_THROWN) {
                    continue;
                }
                if (!call.valid()) {
                    logger.log("hook " + call.hook().hookMethod() + " skipped: descriptor does not match target");
                    continue;
                }
                if (call.kind() == MethodHook.Kind.EXIT_RETURN) {
                    guard(builder, () -> {
                        loadReceiverAndArgs(builder);
                        builder.loadLocal(captured.returnKind, captured.returnSlot);
                        invoke(builder, call);
                        builder.storeLocal(captured.returnKind, captured.returnSlot);
                    });
                } else {
                    emitHook(builder, call);
                }
            }
            if (captured.returnKind != TypeKind.VOID) {
                builder.loadLocal(captured.returnKind, captured.returnSlot);
            }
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
