package com.pzcore.agent.transform;

import com.pzcore.agent.AgentLogger;
import com.pzcore.agent.hooks.MethodHook;
import com.pzcore.agent.method.MethodSignature;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ConstantPoolBuilder;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Rewrites game methods for faithful override hooks: a mod method that overrides a
 * {@code zombie/} supertype method 1:1 has its body transplanted into the target class as a
 * synthetic method, the original game body is renamed to {@code <name>$pzcore$original}, and
 * the game entry method becomes a guarded call to the head of the transplant chain.
 * {@code super.<method>(...)} in a transplanted body invokes the next layer (the next mod's
 * hook, or the renamed original for the innermost hook).
 *
 * <p>References owned by the hook class are rewritten to the target class (the game instance
 * is not an instance of the hook class at runtime). Own instance helpers are copied as
 * mangled synthetics and own instance fields become synthetic fields on the game class.
 * Own static helpers and fields stay in the hook class untouched. Anything the transplant
 * cannot rewrite safely skips the hook with a log line; the game method stays untouched.
 */
final class HookTransplant {
    private static final ClassFile CLASS_FILE = ClassFile.of();
    private static final ClassDesc AGENT = ClassDesc.of("com.pzcore.agent.PzCoreAgent");
    private static final MethodTypeDesc REPORT_FAILURE =
            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Throwable);
    private static final String ORIGINAL_SUFFIX = "$pzcore$original";
    private static final String HOOK_SUFFIX = "$pzcore$hook";
    private static final int MAX_CLASS_BYTES = 1 << 20;

    private final AgentLogger logger;
    private final Function<String, byte[]> classBytes;
    private final Map<String, Optional<ClassModel>> models = new ConcurrentHashMap<>();

    HookTransplant(AgentLogger logger, Function<String, byte[]> classBytes) {
        this.logger = logger;
        this.classBytes = classBytes;
    }

    /** Hook-class bytes from the system class loader (mod jars appended) or the test classpath. */
    static byte[] systemClassBytes(String internalName) {
        try (InputStream in = ClassLoader.getSystemResourceAsStream(internalName + ".class")) {
            if (in == null) {
                return null;
            }
            var bytes = in.readNBytes(MAX_CLASS_BYTES + 1);
            return bytes.length > MAX_CLASS_BYTES ? null : bytes;
        } catch (Throwable _) {
            return null;
        }
    }

    /** Transplants override {@code hooks} (registry order = chain order) or returns null. */
    byte[] apply(String className, byte[] bytes, List<MethodHook> hooks) {
        try {
            return transplant(className, bytes, hooks);
        } catch (Throwable t) {
            logger.log("override transplant failed for " + className + ": "
                    + t.getClass().getName());
            return null;
        }
    }

    private byte[] transplant(String className, byte[] bytes, List<MethodHook> hooks) {
        var model = CLASS_FILE.parse(bytes);
        var classDesc = ClassDesc.of(className.replace('/', '.'));

        var groups = new LinkedHashMap<String, Group>();
        for (var hook : hooks) {
            var key = hook.targetMethods().getFirst() + hook.targetDescriptor();
            groups.computeIfAbsent(key, ignored -> new Group(hook)).chain.add(hook);
        }

        var hookIndexes = new HashMap<String, Integer>();
        var surviving = new ArrayList<Group>();
        for (var group : groups.values()) {
            var target = findMethod(model, group.name, group.targetDescriptor);
            if (target == null || target.findAttribute(Attributes.code()).isEmpty()) {
                logger.log("override hook skipped for " + className + "#" + group.name + ": target method not found");
                continue;
            }
            group.target = target;
            var chain = new ArrayList<HookPlan>();
            for (var hook : group.chain) {
                var index = hookIndexes.computeIfAbsent(hook.hookClass(), ignored -> hookIndexes.size());
                var plan = HookPlan.plan(this, hook, index, className, groups.values());
                if (plan == null) {
                    logger.log("override hook skipped: " + hook.hookClass() + "#" + hook.hookMethod());
                    continue;
                }
                plan.chainIndex = chain.size();
                chain.add(plan);
            }
            if (!chain.isEmpty()) {
                group.plans = chain;
                surviving.add(group);
            }
        }
        if (surviving.isEmpty()) {
            return null;
        }

        var drop = surviving.stream()
                .map(group -> group.name + group.targetDescriptor)
                .collect(Collectors.toSet());
        var ctx = new RewriteContext(className, classDesc, surviving, groupByNameParams(surviving));
        var copiedHelpers = new HashSet<String>();
        var distinctPlans = plansIn(surviving);
        var transform = ClassTransform.dropping(el -> el instanceof MethodModel mm
                        && drop.contains(
                                mm.methodName().stringValue() + mm.methodType().stringValue()))
                .andThen(ClassTransform.transformingMethodBodies(
                        method -> method.methodName().stringValue().equals("<clinit>"),
                        clinitMerge(distinctPlans, ctx)))
                .andThen(ClassTransform.endHandler(builder -> {
                    var cp = builder.constantPool();
                    for (var plan : distinctPlans) {
                        for (var field : plan.ownFields.entrySet()) {
                            builder.withField(
                                    cp.utf8Entry(field.getValue()),
                                    cp.utf8Entry(field.getKey().descriptor()),
                                    AccessFlag.PRIVATE.mask() | AccessFlag.SYNTHETIC.mask());
                        }
                        for (var field : plan.ownStaticFields.entrySet()) {
                            builder.withField(
                                    cp.utf8Entry(field.getValue()),
                                    cp.utf8Entry(field.getKey().descriptor()),
                                    AccessFlag.PRIVATE.mask() | AccessFlag.STATIC.mask() | AccessFlag.SYNTHETIC.mask());
                        }
                    }
                    if (!hasClinit(model)) {
                        addClinit(builder, distinctPlans, ctx);
                    }
                    for (var group : surviving) {
                        copyMethod(
                                builder,
                                group.target,
                                originalName(group.name),
                                group.target.flags().flagsMask());
                        for (var plan : group.plans) {
                            var next = nextName(group, plan);
                            var nextType = plan.chainIndex + 1 < group.plans.size()
                                    ? MethodTypeDesc.ofDescriptor(group.plans
                                            .get(plan.chainIndex + 1)
                                            .hook
                                            .hookDescriptor())
                                    : MethodTypeDesc.ofDescriptor(group.targetDescriptor);
                            copyRewritten(builder, plan, ctx, group, next, nextType);
                            copyHelpersOnce(builder, plan, ctx, copiedHelpers);
                        }
                        entry(builder, group, ctx);
                        bridges(builder, group, ctx);
                    }
                }));
        return CLASS_FILE.transformClass(model, transform);
    }

    private static List<HookPlan> plansIn(List<Group> groups) {
        var plans = new ArrayList<HookPlan>();
        for (var group : groups) {
            plans.addAll(group.plans);
        }
        var seen = new HashSet<String>();
        plans.removeIf(plan -> !seen.add(plan.hook.hookClass()));
        return plans;
    }

    private static String originalName(String name) {
        return name + ORIGINAL_SUFFIX;
    }

    private static String nextName(Group group, HookPlan plan) {
        return plan.chainIndex + 1 < group.plans.size()
                ? group.name + HOOK_SUFFIX + (plan.chainIndex + 1)
                : originalName(group.name);
    }

    private static Map<String, Group> groupByNameParams(List<Group> groups) {
        var map = new LinkedHashMap<String, Group>();
        for (var group : groups) {
            map.put(group.name + group.params, group);
        }
        return map;
    }

    private static MethodModel findMethod(ClassModel model, String name, String descriptor) {
        for (var method : model.methods()) {
            if (method.methodName().stringValue().equals(name)
                    && method.methodType().stringValue().equals(descriptor)) {
                return method;
            }
        }
        return null;
    }

    /** Cached model lookup for game-class ancestors, whose bytes never change in a run. */
    private Optional<ClassModel> model(String internalName) {
        return models.computeIfAbsent(internalName, this::freshModel);
    }

    /**
     * Uncached model parse from the current provider bytes. Hook classes themselves are
     * always read this way: hot reload replaces their bytes between applies, and a cached
     * model would transplant the old body again.
     */
    private Optional<ClassModel> freshModel(String internalName) {
        var bytes = classBytes.apply(internalName);
        if (bytes == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(CLASS_FILE.parse(bytes));
        } catch (Throwable _) {
            return Optional.empty();
        }
    }

    /** Superclass chain starting at {@code internalName} (inclusive), stopping when unknown. */
    private List<String> chainOf(String internalName) {
        var chain = new ArrayList<String>();
        var seen = new HashSet<String>();
        var current = internalName;
        while (current != null && seen.add(current)) {
            chain.add(current);
            var model = model(current);
            if (model.isEmpty()) {
                break;
            }
            current = model.get()
                    .superclass()
                    .map(entry -> entry.asInternalName())
                    .orElse(null);
        }
        return chain;
    }

    // ------------------------------------------------------------------ entry / bridges

    private void entry(ClassBuilder builder, Group group, RewriteContext ctx) {
        var type = MethodTypeDesc.ofDescriptor(group.targetDescriptor);
        var head = group.plans.getFirst();
        var headType = MethodTypeDesc.ofDescriptor(head.hook.hookDescriptor());
        var flags = (group.target.flags().flagsMask()
                & ~AccessFlag.ABSTRACT.mask()
                & ~AccessFlag.NATIVE.mask()
                & ~AccessFlag.FINAL.mask());
        builder.withMethodBody(group.name, type, flags, code -> {
            var start = code.newLabel();
            var end = code.newLabel();
            var handler = code.newLabel();
            code.labelBinding(start);
            loadArgs(code, !group.targetStatic, headType);
            if (group.targetStatic) {
                code.invokestatic(ctx.classDesc, group.name + HOOK_SUFFIX + "0", headType);
            } else {
                code.invokevirtual(ctx.classDesc, group.name + HOOK_SUFFIX + "0", headType);
            }
            code.labelBinding(end);
            return_(code, type);
            code.labelBinding(handler);
            // The handler stack holds the throwable; hookFailed consumes it.
            code.invokestatic(AGENT, "hookFailed", REPORT_FAILURE);
            loadArgs(code, !group.targetStatic, type);
            if (group.targetStatic) {
                code.invokestatic(ctx.classDesc, originalName(group.name), type);
            } else {
                code.invokevirtual(ctx.classDesc, originalName(group.name), type);
            }
            return_(code, type);
            code.exceptionCatchAll(start, end, handler);
        });
    }

    private void bridges(ClassBuilder builder, Group group, RewriteContext ctx) {
        var descriptors = new LinkedHashSet<String>();
        for (var plan : group.plans) {
            descriptors.add(plan.hook.hookDescriptor());
        }
        descriptors.remove(group.targetDescriptor);
        var targetType = MethodTypeDesc.ofDescriptor(group.targetDescriptor);
        var flags = (group.target.flags().flagsMask()
                & ~AccessFlag.ABSTRACT.mask()
                & ~AccessFlag.NATIVE.mask()
                & ~AccessFlag.FINAL.mask());
        for (var descriptor : descriptors) {
            var type = MethodTypeDesc.ofDescriptor(descriptor);
            builder.withMethodBody(group.name, type, flags, code -> {
                loadArgs(code, !group.targetStatic, type);
                if (group.targetStatic) {
                    code.invokestatic(ctx.classDesc, group.name, targetType);
                } else {
                    code.invokevirtual(ctx.classDesc, group.name, targetType);
                }
                return_(code, type);
            });
        }
    }

    private static void loadArgs(CodeBuilder code, boolean instance, MethodTypeDesc type) {
        if (instance) {
            code.loadLocal(TypeKind.REFERENCE, code.receiverSlot());
        }
        var parameters = type.parameterList();
        for (var i = 0; i < parameters.size(); i++) {
            var kind = TypeKind.fromDescriptor(parameters.get(i).descriptorString())
                    .asLoadable();
            code.loadLocal(kind, code.parameterSlot(i));
        }
    }

    private static void return_(CodeBuilder code, MethodTypeDesc type) {
        var returnType = type.returnType();
        if (returnType.descriptorString().equals("V")) {
            code.return_(TypeKind.VOID);
        } else {
            code.return_(TypeKind.fromDescriptor(returnType.descriptorString()).asLoadable());
        }
    }

    // ------------------------------------------------------------------ copying

    private void copyMethod(ClassBuilder builder, MethodModel source, String newName, int flags) {
        var code = source.findAttribute(Attributes.code()).orElseThrow();
        builder.withMethod(
                newName,
                source.methodTypeSymbol(),
                flags,
                mb -> mb.withCode(cb -> {
                    for (var element : code.elementStream().toList()) {
                        cb.with(element);
                    }
                }));
    }

    private void copyRewritten(
            ClassBuilder builder,
            HookPlan plan,
            RewriteContext ctx,
            Group group,
            String nextName,
            MethodTypeDesc nextType) {
        var name = group.name + HOOK_SUFFIX + plan.chainIndex;
        var flags = ((plan.method.flags().flagsMask()
                        & ~AccessFlag.ABSTRACT.mask()
                        & ~AccessFlag.NATIVE.mask()
                        & ~AccessFlag.FINAL.mask())
                | AccessFlag.SYNTHETIC.mask());
        var rewriter = new Rewriter(plan, ctx, group, nextName, nextType);
        copyWith(builder, plan.method, name, flags, rewriter);
    }

    private void copyHelpersOnce(ClassBuilder builder, HookPlan plan, RewriteContext ctx, Set<String> copied) {
        if (!copied.add(plan.hook.hookClass())) {
            return;
        }
        for (var helper : plan.helpers) {
            var flags = ((helper.flags().flagsMask()
                            & ~AccessFlag.ABSTRACT.mask()
                            & ~AccessFlag.NATIVE.mask()
                            & ~AccessFlag.FINAL.mask())
                    | AccessFlag.SYNTHETIC.mask());
            var rewriter = new Rewriter(plan, ctx, null, null, null);
            copyWith(builder, helper, plan.helperName(helper), flags, rewriter);
        }
        // Own static helpers are transplanted too: in hot-reload mode the hook class is not
        // on the system classpath, so a verbatim invokestatic to it would fail to link.
        for (var helper : plan.staticHelpers) {
            var flags = ((helper.flags().flagsMask()
                            & ~AccessFlag.ABSTRACT.mask()
                            & ~AccessFlag.NATIVE.mask()
                            & ~AccessFlag.FINAL.mask())
                    | AccessFlag.SYNTHETIC.mask());
            var rewriter = new Rewriter(plan, ctx, null, null, null);
            copyWith(builder, helper, plan.staticHelperName(helper), flags, rewriter);
        }
    }

    private static boolean hasClinit(ClassModel model) {
        for (var method : model.methods()) {
            if (method.methodName().stringValue().equals("<clinit>")) {
                return true;
            }
        }
        return false;
    }

    private static boolean anyClinit(List<HookPlan> plans) {
        for (var plan : plans) {
            if (plan.clinit != null) {
                return true;
            }
        }
        return false;
    }

    /** Adds a game-class {@code <clinit>} carrying the hook clinits when the game has none. */
    private void addClinit(ClassBuilder builder, List<HookPlan> plans, RewriteContext ctx) {
        if (!anyClinit(plans)) {
            return;
        }
        builder.withMethodBody("<clinit>", MethodTypeDesc.ofDescriptor("()V"), AccessFlag.STATIC.mask(), code -> {
            emitClinitCopies(code, plans, ctx);
            code.return_(TypeKind.VOID);
        });
    }

    /** Merges hook {@code <clinit>} bodies at the start of the game class initializer. */
    private CodeTransform clinitMerge(List<HookPlan> plans, RewriteContext ctx) {
        return new CodeTransform() {
            private boolean started;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                if (!started) {
                    started = true;
                    emitClinitCopies(builder, plans, ctx);
                }
                builder.with(element);
            }

            @Override
            public void atEnd(CodeBuilder builder) {}
        };
    }

    /**
     * Emits guarded copies of the hook {@code <clinit>} bodies (final return dropped). A
     * failure inside a hook initializer is logged via {@code hookFailed} and swallowed, so
     * game class initialization can never break because of mod static state.
     */
    private void emitClinitCopies(CodeBuilder code, List<HookPlan> plans, RewriteContext ctx) {
        var sawAny = false;
        for (var plan : plans) {
            if (plan.clinit != null) {
                sawAny = true;
                break;
            }
        }
        if (!sawAny) {
            return;
        }
        var start = code.newLabel();
        var end = code.newLabel();
        var handler = code.newLabel();
        var after = code.newLabel();
        code.labelBinding(start);
        for (var plan : plans) {
            if (plan.clinit == null) {
                continue;
            }
            var clinitCode = plan.clinit.findAttribute(Attributes.code()).orElseThrow();
            var rewriter = new Rewriter(plan, ctx, null, null, null);
            for (var element : clinitCode.elementStream().toList()) {
                if (element instanceof ReturnInstruction) {
                    continue;
                }
                rewriter.accept(code, element);
            }
        }
        code.labelBinding(end);
        code.goto_(after);
        code.labelBinding(handler);
        code.invokestatic(AGENT, "hookFailed", REPORT_FAILURE);
        code.labelBinding(after);
        code.exceptionCatchAll(start, end, handler);
    }

    private static void copyWith(
            ClassBuilder builder, MethodModel source, String newName, int flags, Rewriter rewriter) {
        var code = source.findAttribute(Attributes.code()).orElseThrow();
        builder.withMethod(
                newName,
                source.methodTypeSymbol(),
                flags,
                mb -> mb.withCode(cb -> {
                    for (var element : code.elementStream().toList()) {
                        rewriter.accept(cb, element);
                    }
                }));
    }

    // ------------------------------------------------------------------ rewrite context

    private record RewriteContext(
            String className, ClassDesc classDesc, List<Group> groups, Map<String, Group> byNameParams) {}

    private static final class Group {
        private final String name;
        private final String params;
        private final String targetDescriptor;
        private final boolean targetStatic;
        private final List<MethodHook> chain = new ArrayList<>();
        private MethodModel target;
        private List<HookPlan> plans = List.of();

        private Group(MethodHook hook) {
            this.name = hook.targetMethods().getFirst();
            this.params = hook.targetParams();
            this.targetDescriptor = hook.targetDescriptor();
            this.targetStatic = hook.targetStatic();
        }
    }

    /** Per-hook-class transplant data computed before any bytecode is rewritten. */
    private static final class HookPlan {
        private final MethodHook hook;
        private final MethodModel method;
        private final ClassModel hookModel;
        private final List<MethodModel> helpers;
        private final List<MethodModel> staticHelpers;
        private final Map<FieldKey, String> ownFields;
        private final Map<FieldKey, String> ownStaticFields;
        private final MethodModel clinit;
        private final String directSuperclass;
        private final List<String> chain;
        private final int index;
        private int chainIndex;

        private record FieldKey(String name, String descriptor) {}

        private HookPlan(
                MethodHook hook,
                MethodModel method,
                ClassModel hookModel,
                List<MethodModel> helpers,
                List<MethodModel> staticHelpers,
                Map<FieldKey, String> ownFields,
                Map<FieldKey, String> ownStaticFields,
                MethodModel clinit,
                String directSuperclass,
                List<String> chain,
                int index) {
            this.hook = hook;
            this.method = method;
            this.hookModel = hookModel;
            this.helpers = helpers;
            this.staticHelpers = staticHelpers;
            this.ownFields = ownFields;
            this.ownStaticFields = ownStaticFields;
            this.clinit = clinit;
            this.directSuperclass = directSuperclass;
            this.chain = chain;
            this.index = index;
        }

        private String helperName(MethodModel helper) {
            return helper.methodName().stringValue() + "$pzcore$helper" + index;
        }

        private String staticHelperName(MethodModel helper) {
            return helper.methodName().stringValue() + "$pzcore$shelper" + index;
        }

        private String staticHelperName(String name, String descriptor) {
            for (var helper : staticHelpers) {
                if (helper.methodName().stringValue().equals(name)
                        && helper.methodType().stringValue().equals(descriptor)) {
                    return staticHelperName(helper);
                }
            }
            return name + "$pzcore$shelper" + index;
        }

        private boolean declaresOwnMethod(String name, String descriptor) {
            return declaresMethod(hookModel, name, descriptor);
        }

        private boolean declaresOwnStaticMethod(String name, String descriptor) {
            for (var method : hookModel.methods()) {
                if (method.flags().has(AccessFlag.STATIC)
                        && method.methodName().stringValue().equals(name)
                        && method.methodType().stringValue().equals(descriptor)) {
                    return true;
                }
            }
            return false;
        }

        private static HookPlan plan(
                HookTransplant owner, MethodHook hook, int index, String targetClass, Collection<Group> allGroups) {
            var hookClass = hook.hookClass();
            // Always parse the hook class fresh (hot reload may have replaced its bytes);
            // refresh the cached entry so hierarchy walks see the same model.
            var model = owner.freshModel(hookClass);
            model.ifPresent(parsed -> owner.models.put(hookClass, model));
            if (model.isEmpty()) {
                owner.logger.log("hook class bytes unavailable for " + hookClass);
                return null;
            }
            var classModel = model.get();
            var method = findMethod(classModel, hook.hookMethod(), hook.hookDescriptor());
            if (method == null) {
                // Covariant override: same name and parameters, narrower return type.
                var params = MethodSignature.paramsOf(hook.hookDescriptor());
                for (var candidate : classModel.methods()) {
                    if (candidate.methodName().stringValue().equals(hook.hookMethod())
                            && MethodSignature.paramsOf(candidate.methodType().stringValue())
                                    .equals(params)
                            && !candidate.flags().has(AccessFlag.SYNTHETIC)) {
                        method = candidate;
                        break;
                    }
                }
            }
            if (method == null || method.findAttribute(Attributes.code()).isEmpty()) {
                owner.logger.log("hook method not found or abstract: " + hookClass + "#" + hook.hookMethod());
                return null;
            }
            var directSuperclass =
                    classModel.superclass().map(entry -> entry.asInternalName()).orElse("");
            var chain = owner.chainOf(hookClass);
            var targetIndex = chain.indexOf(targetClass);
            if (targetIndex < 0) {
                owner.logger.log("target class not in hook hierarchy: " + hookClass);
                return null;
            }
            var bound = new HashSet<String>();
            for (var g : allGroups) {
                bound.add(g.name + g.params);
            }
            var helpers = new ArrayList<MethodModel>();
            var staticHelpers = new ArrayList<MethodModel>();
            var ownFields = new LinkedHashMap<FieldKey, String>();
            var ownStaticFields = new LinkedHashMap<FieldKey, String>();
            for (var field : classModel.fields()) {
                var key = new FieldKey(
                        field.fieldName().stringValue(), field.fieldType().stringValue());
                if (field.flags().has(AccessFlag.STATIC)) {
                    ownStaticFields.put(key, key.name() + "$pzcore$sfield" + index);
                } else {
                    ownFields.put(key, key.name() + "$pzcore$field" + index);
                }
            }
            MethodModel clinit = null;
            for (var candidate : classModel.methods()) {
                var name = candidate.methodName().stringValue();
                if (name.equals("<clinit>")) {
                    if (candidate.findAttribute(Attributes.code()).isPresent()) {
                        clinit = candidate;
                    }
                    continue;
                }
                if (name.startsWith("<")
                        || candidate.flags().has(AccessFlag.SYNTHETIC)
                        || candidate.flags().has(AccessFlag.BRIDGE)) {
                    continue;
                }
                var key = name + MethodSignature.paramsOf(candidate.methodType().stringValue());
                if (bound.contains(key)) {
                    continue;
                }
                if (candidate.flags().has(AccessFlag.STATIC)) {
                    staticHelpers.add(candidate);
                } else {
                    helpers.add(candidate);
                }
            }
            if (clinit != null && countReturns(clinit) != 1) {
                owner.logger.log("override hook skipped: " + hookClass + "#" + hook.hookMethod()
                        + " - static initializer has multiple exits and cannot be transplanted");
                return null;
            }
            var plan = new HookPlan(
                    hook,
                    method,
                    classModel,
                    helpers,
                    staticHelpers,
                    ownFields,
                    ownStaticFields,
                    clinit,
                    directSuperclass,
                    chain,
                    index);
            for (var helper : helpers) {
                if (helper.findAttribute(Attributes.code()).isEmpty()) {
                    owner.logger.log("helper method is abstract: " + hookClass + "#"
                            + helper.methodName().stringValue());
                    return null;
                }
            }
            for (var helper : staticHelpers) {
                if (helper.findAttribute(Attributes.code()).isEmpty()) {
                    owner.logger.log("static helper method is abstract: " + hookClass + "#"
                            + helper.methodName().stringValue());
                    return null;
                }
            }
            var toScan = new ArrayList<MethodModel>();
            toScan.add(method);
            toScan.addAll(helpers);
            toScan.addAll(staticHelpers);
            if (clinit != null) {
                toScan.add(clinit);
            }
            for (var scanned : toScan) {
                var problem = owner.scanProblem(hookClass, chain, targetIndex, scanned, bound, classModel);
                if (problem != null) {
                    owner.logger.log("override hook skipped: " + hookClass + "#" + hook.hookMethod() + " - " + problem);
                    return null;
                }
            }
            return plan;
        }
    }

    /** Scan one method body for references the transplant cannot rewrite safely. */
    private String scanProblem(
            String hookClass,
            List<String> chain,
            int targetIndex,
            MethodModel method,
            Set<String> boundTargets,
            ClassModel hookModel) {
        var code = method.findAttribute(Attributes.code()).orElseThrow();
        for (var element : code.elementStream().toList()) {
            if (element instanceof InvokeDynamicInstruction indy) {
                for (var argument : indy.bootstrapArgs()) {
                    if (argument instanceof DirectMethodHandleDesc handle
                            && handle.owner().descriptorString().equals("L" + hookClass + ";")) {
                        return "lambda or method reference to the hook class is not supported in override hooks yet";
                    }
                }
            } else if (element instanceof TypeCheckInstruction typeCheck
                    && typeCheck.type().asInternalName().equals(hookClass)) {
                return typeCheck.opcode() == Opcode.INSTANCEOF
                        ? "instanceof on the hook class is not supported (this is the game instance)"
                        : "cast to the hook class is not supported (this is the game instance)";
            } else if (element instanceof InvokeInstruction invoke) {
                var problem = invokeProblem(hookClass, chain, targetIndex, invoke, boundTargets, hookModel);
                if (problem != null) {
                    return problem;
                }
            } else if (element instanceof FieldInstruction field
                    && (field.opcode() == Opcode.GETFIELD || field.opcode() == Opcode.PUTFIELD)) {
                var owner = field.owner().asInternalName();
                var ownerIndex = chain.indexOf(owner);
                if (ownerIndex >= 0 && ownerIndex <= targetIndex && !declaresField(hookModel, field)) {
                    var declaring = declaringFieldIndex(chain, ownerIndex, field);
                    if (declaring >= 0 && declaring < targetIndex) {
                        return "field " + field.name().stringValue() + " is declared between the target"
                                + " class and the hook class and cannot be transplanted";
                    }
                    if (declaring < 0) {
                        return "field " + field.name().stringValue() + " cannot be resolved in the hook hierarchy";
                    }
                }
            } else if (element instanceof FieldInstruction field
                    && (field.opcode() == Opcode.GETSTATIC || field.opcode() == Opcode.PUTSTATIC)
                    && field.owner().asInternalName().equals(hookClass)
                    && !declaresStaticField(hookModel, field)) {
                var declaring = declaringFieldIndex(chain, 0, field);
                if (declaring >= 0 && declaring < targetIndex) {
                    return "static field " + field.name().stringValue() + " is declared between the target"
                            + " class and the hook class and cannot be transplanted";
                }
                if (declaring < 0) {
                    return "static field " + field.name().stringValue() + " cannot be resolved in the hook hierarchy";
                }
            }
        }
        return null;
    }

    private String invokeProblem(
            String hookClass,
            List<String> chain,
            int targetIndex,
            InvokeInstruction invoke,
            Set<String> boundTargets,
            ClassModel hookModel) {
        var owner = invoke.owner().asInternalName();
        var name = invoke.name().stringValue();
        var descriptor = invoke.typeSymbol().descriptorString();
        var ownerIndex = chain.indexOf(owner);
        if (invoke.opcode() == Opcode.INVOKEVIRTUAL && owner.equals(hookClass)) {
            if (boundTargets.contains(name + MethodSignature.paramsOf(descriptor))
                    || declaresMethod(hookModel, name, descriptor)) {
                return null;
            }
            var declaring = declaringMethodIndex(chain, 0, name, descriptor);
            if (declaring >= 0 && declaring < targetIndex) {
                return "method " + name + " is declared between the target class and the hook class"
                        + " and cannot be transplanted";
            }
            if (declaring < 0) {
                return "method " + name + " cannot be resolved in the hook hierarchy";
            }
            return null;
        }
        if (invoke.opcode() == Opcode.INVOKESTATIC && owner.equals(hookClass)) {
            if (boundTargets.contains(name + MethodSignature.paramsOf(descriptor))
                    || declaresStaticMethod(hookModel, name, descriptor)) {
                return null;
            }
            var declaring = declaringMethodIndex(chain, 0, name, descriptor);
            if (declaring >= 0 && declaring < targetIndex) {
                return "static method " + name + " is declared between the target class and the hook class"
                        + " and cannot be transplanted";
            }
            if (declaring < 0) {
                return "static method " + name + " cannot be resolved in the hook hierarchy";
            }
            return null;
        }
        if (invoke.opcode() == Opcode.INVOKESPECIAL && ownerIndex >= 0 && ownerIndex <= targetIndex) {
            if (owner.equals(hookClass)) {
                return declaresMethod(hookModel, name, descriptor)
                        ? null
                        : "invokespecial target " + name + " is not declared in the hook class";
            }
            var declaring = declaringMethodIndex(chain, ownerIndex, name, descriptor);
            if (declaring >= 0 && declaring < targetIndex) {
                return "super method " + name + " is declared between the target class and the hook class"
                        + " and cannot be transplanted";
            }
            if (declaring < 0) {
                return "super method " + name + " cannot be resolved in the hook hierarchy";
            }
        }
        return null;
    }

    private int declaringMethodIndex(List<String> chain, int from, String name, String descriptor) {
        for (var i = from; i < chain.size(); i++) {
            var model = model(chain.get(i));
            if (model.isEmpty()) {
                return -1;
            }
            if (declaresMethod(model.get(), name, descriptor)) {
                return i;
            }
        }
        return -1;
    }

    private int declaringFieldIndex(List<String> chain, int from, FieldInstruction field) {
        for (var i = from; i < chain.size(); i++) {
            var model = model(chain.get(i));
            if (model.isEmpty()) {
                return -1;
            }
            if (declaresField(model.get(), field)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean declaresMethod(ClassModel model, String name, String descriptor) {
        for (var method : model.methods()) {
            if (method.methodName().stringValue().equals(name)
                    && method.methodType().stringValue().equals(descriptor)) {
                return true;
            }
        }
        return false;
    }

    private static boolean declaresField(ClassModel model, FieldInstruction field) {
        for (var candidate : model.fields()) {
            if (candidate.fieldName().stringValue().equals(field.name().stringValue())
                    && candidate.fieldType().stringValue().equals(field.type().stringValue())) {
                return true;
            }
        }
        return false;
    }

    private static boolean declaresStaticField(ClassModel model, FieldInstruction field) {
        for (var candidate : model.fields()) {
            if (candidate.flags().has(AccessFlag.STATIC)
                    && candidate.fieldName().stringValue().equals(field.name().stringValue())
                    && candidate.fieldType().stringValue().equals(field.type().stringValue())) {
                return true;
            }
        }
        return false;
    }

    private static boolean declaresStaticMethod(ClassModel model, String name, String descriptor) {
        for (var method : model.methods()) {
            if (method.flags().has(AccessFlag.STATIC)
                    && method.methodName().stringValue().equals(name)
                    && method.methodType().stringValue().equals(descriptor)) {
                return true;
            }
        }
        return false;
    }

    private static int countReturns(MethodModel method) {
        var code = method.findAttribute(Attributes.code()).orElseThrow();
        var count = 0;
        for (var element : code.elementStream().toList()) {
            if (element instanceof ReturnInstruction) {
                count++;
            }
        }
        return count;
    }

    // ------------------------------------------------------------------ element rewriting

    private static final class Rewriter {
        private final HookPlan plan;
        private final RewriteContext ctx;
        private final Group group;
        private final String nextName;
        private final MethodTypeDesc nextType;

        private Rewriter(HookPlan plan, RewriteContext ctx, Group group, String nextName, MethodTypeDesc nextType) {
            this.plan = plan;
            this.ctx = ctx;
            this.group = group;
            this.nextName = nextName;
            this.nextType = nextType;
        }

        private void accept(CodeBuilder cb, CodeElement element) {
            if (element instanceof InvokeInstruction invoke && rewriteInvoke(cb, invoke)) {
                return;
            }
            if (element instanceof FieldInstruction field && rewriteField(cb, field)) {
                return;
            }
            cb.with(element);
        }

        private boolean rewriteInvoke(CodeBuilder cb, InvokeInstruction invoke) {
            var hookClass = plan.hook.hookClass();
            var owner = invoke.owner().asInternalName();
            var name = invoke.name().stringValue();
            var descriptor = invoke.typeSymbol().descriptorString();
            var type = invoke.typeSymbol();
            var opcode = invoke.opcode();
            if (opcode == Opcode.INVOKEINTERFACE) {
                return false;
            }
            if (opcode == Opcode.INVOKESPECIAL) {
                if (owner.equals(hookClass)) {
                    if (name.startsWith("<") || !plan.declaresOwnMethod(name, descriptor)) {
                        return false;
                    }
                    cb.invokespecial(ctx.classDesc(), helperName(name, descriptor), type);
                    return true;
                }
                var superGroup = ctx.byNameParams().get(name + MethodSignature.paramsOf(descriptor));
                if (superGroup != null) {
                    if (superGroup == group) {
                        cb.invokespecial(ctx.classDesc(), nextName, nextType);
                    } else {
                        cb.invokespecial(
                                ctx.classDesc(),
                                originalName(superGroup.name),
                                MethodTypeDesc.ofDescriptor(superGroup.targetDescriptor));
                    }
                    return true;
                }
                if (plan.chain.contains(owner)) {
                    cb.invokespecial(ctx.classDesc(), name, type);
                    return true;
                }
                return false;
            }
            if (opcode == Opcode.INVOKEVIRTUAL) {
                if (!owner.equals(hookClass)) {
                    return false;
                }
                var bound = ctx.byNameParams().get(name + MethodSignature.paramsOf(descriptor));
                if (bound != null) {
                    cb.invokevirtual(ctx.classDesc(), name, MethodTypeDesc.ofDescriptor(bound.targetDescriptor));
                    return true;
                }
                if (plan.declaresOwnMethod(name, descriptor)) {
                    cb.invokevirtual(ctx.classDesc(), helperName(name, descriptor), type);
                    return true;
                }
                cb.invokevirtual(ctx.classDesc(), name, type);
                return true;
            }
            if (opcode == Opcode.INVOKESTATIC) {
                var g = ctx.byNameParams().get(name + MethodSignature.paramsOf(descriptor));
                var fromHookFamily =
                        owner.equals(hookClass) || owner.equals(ctx.className()) || owner.equals(plan.directSuperclass);
                if (g != null && g.targetStatic && fromHookFamily) {
                    if (g == group) {
                        cb.invokestatic(ctx.classDesc(), nextName, nextType);
                    } else {
                        cb.invokestatic(
                                ctx.classDesc(), originalName(g.name), MethodTypeDesc.ofDescriptor(g.targetDescriptor));
                    }
                    return true;
                }
                if (owner.equals(hookClass)) {
                    // Own statics are transplanted synthetics; inherited statics resolve
                    // upward from the target class. Neither may stay pointed at the hook
                    // class, which is unloadable in hot-reload mode.
                    if (plan.declaresOwnStaticMethod(name, descriptor)) {
                        cb.invokestatic(ctx.classDesc(), plan.staticHelperName(name, descriptor), type);
                    } else {
                        cb.invokestatic(ctx.classDesc(), name, type);
                    }
                    return true;
                }
                return false;
            }
            return false;
        }

        private boolean rewriteField(CodeBuilder cb, FieldInstruction field) {
            var owner = field.owner().asInternalName();
            var name = field.name().stringValue();
            var descriptor = field.type().stringValue();
            if (field.opcode() == Opcode.GETSTATIC || field.opcode() == Opcode.PUTSTATIC) {
                if (!owner.equals(plan.hook.hookClass())) {
                    return false;
                }
                // Own statics live in transplanted synthetic fields (the hook class is
                // unloadable in hot-reload mode); inherited statics resolve from the target.
                var synth = plan.ownStaticFields.get(new HookPlan.FieldKey(name, descriptor));
                emitField(cb, field, synth != null ? synth : name);
                return true;
            }
            if (field.opcode() != Opcode.GETFIELD && field.opcode() != Opcode.PUTFIELD) {
                return false;
            }
            if (owner.equals(plan.hook.hookClass())) {
                var synth = plan.ownFields.get(new HookPlan.FieldKey(name, descriptor));
                emitField(cb, field, synth != null ? synth : name);
                return true;
            }
            if (plan.chain.contains(owner)) {
                emitField(cb, field, name);
                return true;
            }
            return false;
        }

        private void emitField(CodeBuilder cb, FieldInstruction field, String newName) {
            ConstantPoolBuilder cp = cb.constantPool();
            var entry = cp.fieldRefEntry(
                    cp.classEntry(ctx.classDesc()),
                    cp.nameAndTypeEntry(
                            cp.utf8Entry(newName), cp.utf8Entry(field.type().stringValue())));
            cb.fieldAccess(field.opcode(), entry);
        }

        private String helperName(String name, String descriptor) {
            for (var helper : plan.helpers) {
                if (helper.methodName().stringValue().equals(name)
                        && helper.methodType().stringValue().equals(descriptor)) {
                    return plan.helperName(helper);
                }
            }
            return name + "$pzcore$helper" + plan.index;
        }
    }
}
