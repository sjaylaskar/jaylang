/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import jaylang.compiler.javasrc.JavaSourceIndex.JavaSourceOwnerInfo;
import jaylang.compiler.resolve.SymbolResolver;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static org.objectweb.asm.Opcodes.*;

public final class NativeBodyEmitter {
    private static final Set<String> UNSUPPORTED_TOKENS = Set.of("::", "?.", "??", "=>", "super");
    private static final Set<String> VARARG_BUILTINS = Set.of("list", "mutableList", "set", "seq");
    private static final String NULL_DESCRIPTOR = "<null>";
    private static final String LAMBDA_DESCRIPTOR = "<lambda>";
    private static final Handle LAMBDA_METAFACTORY = new Handle(
            H_INVOKESTATIC,
            "java/lang/invoke/LambdaMetafactory",
            "metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
            false);
    private static final Map<String, List<BuiltinMethod>> BUILTINS = builtins();

    private final Ast.SourceFile file;
    private final Set<String> localTypeNames;
    private final TypeResolver types;
    private final ConstantFolder constants = new ConstantFolder();
    private final SourceModel sourceModel;
    private final ProjectModel projectModel;
    private final SymbolResolver symbols;
    private final Map<String, OwnerInfo> projectOwnerCache = new HashMap<>();
    private final Map<String, Optional<FunctionalInterfaceInfo>> functionalInterfaceCache = new HashMap<>();
    private final Map<String, List<LambdaImplementation>> pendingLambdaMethods = new LinkedHashMap<>();
    private final Map<String, Integer> lambdaCounters = new HashMap<>();
    private String lastUnsupportedReason;

    public NativeBodyEmitter(Ast.SourceFile file,
                             Set<String> localTypeNames,
                             ProjectModel projectModel,
                             SymbolResolver symbols,
                             TypeResolver types) {
        this.file = file;
        this.localTypeNames = new LinkedHashSet<>(localTypeNames);
        this.projectModel = projectModel == null ? ProjectModel.empty() : projectModel;
        this.symbols = symbols;
        this.types = types == null ? new TypeResolver() : types;
        this.sourceModel = new SourceModel(file, this.localTypeNames, this.types);
    }

    public NativeBodyEmitter fork() {
        return new NativeBodyEmitter(file, localTypeNames, projectModel, symbols, types);
    }

    public String lastUnsupportedReason() {
        return lastUnsupportedReason;
    }

    public void emitPendingLambdaMethods(ClassWriter writer, String ownerSimpleName) {
        while (true) {
            List<LambdaImplementation> implementations = pendingLambdaMethods.remove(ownerSimpleName);
            if (implementations == null || implementations.isEmpty()) {
                return;
            }
            for (LambdaImplementation implementation : implementations) {
                emitLambdaImplementation(writer, implementation);
            }
        }
    }

    private OwnerInfo ownerByDescriptor(String descriptor) {
        OwnerInfo localOwner = sourceModel.ownerByDescriptor(descriptor);
        if (localOwner != null) {
            return localOwner;
        }
        OwnerInfo cached = projectOwnerCache.get(descriptor);
        if (cached != null) {
            return cached;
        }
        ProjectOwnerInfo projectOwner = projectModel.ownerByDescriptor(descriptor);
        OwnerInfo adapted = null;
        if (projectOwner != null) {
            adapted = adaptProjectOwner(projectOwner);
        } else if (symbols != null) {
            adapted = symbols.javaSourceOwnerByDescriptor(descriptor).map(this::adaptJavaSourceOwner).orElse(null);
        }
        if (adapted != null) {
            projectOwnerCache.put(descriptor, adapted);
        }
        return adapted;
    }

    private OwnerInfo adaptProjectOwner(ProjectOwnerInfo owner) {
        Map<String, FieldInfo> instanceFields = new LinkedHashMap<>();
        for (Map.Entry<String, ProjectFieldInfo> entry : owner.instanceFields().entrySet()) {
            ProjectFieldInfo field = entry.getValue();
            instanceFields.put(entry.getKey(), new FieldInfo(field.ownerInternalName(), field.name(), field.descriptor(), toValueType(field.shape()), field.staticField(), field.mutable(), field.accessLevel()));
        }
        Map<String, FieldInfo> staticFields = new LinkedHashMap<>();
        for (Map.Entry<String, ProjectFieldInfo> entry : owner.staticFields().entrySet()) {
            ProjectFieldInfo field = entry.getValue();
            staticFields.put(entry.getKey(), new FieldInfo(field.ownerInternalName(), field.name(), field.descriptor(), toValueType(field.shape()), field.staticField(), field.mutable(), field.accessLevel()));
        }
        Map<String, List<MethodInfo>> instanceMethods = new LinkedHashMap<>();
        for (Map.Entry<String, List<ProjectMethodInfo>> entry : owner.instanceMethods().entrySet()) {
            List<MethodInfo> methods = new ArrayList<>();
            for (ProjectMethodInfo method : entry.getValue()) {
                methods.add(new MethodInfo(method.ownerInternalName(), method.name(), method.parameterDescriptors(), method.parameterShapes().stream().map(NativeBodyEmitter::toValueType).toList(), method.returnDescriptor(), toValueType(method.returnShape()), method.staticMethod(), method.interfaceMethod(), method.accessLevel()));
            }
            instanceMethods.put(entry.getKey(), methods);
        }
        Map<String, List<MethodInfo>> staticMethods = new LinkedHashMap<>();
        for (Map.Entry<String, List<ProjectMethodInfo>> entry : owner.staticMethods().entrySet()) {
            List<MethodInfo> methods = new ArrayList<>();
            for (ProjectMethodInfo method : entry.getValue()) {
                methods.add(new MethodInfo(method.ownerInternalName(), method.name(), method.parameterDescriptors(), method.parameterShapes().stream().map(NativeBodyEmitter::toValueType).toList(), method.returnDescriptor(), toValueType(method.returnShape()), method.staticMethod(), method.interfaceMethod(), method.accessLevel()));
            }
            staticMethods.put(entry.getKey(), methods);
        }
        List<ConstructorInfo> constructors = new ArrayList<>();
        for (ProjectConstructorInfo constructor : owner.constructors()) {
            constructors.add(new ConstructorInfo(constructor.ownerInternalName(), constructor.parameterDescriptors(), constructor.parameterShapes().stream().map(NativeBodyEmitter::toValueType).toList(), constructor.accessLevel()));
        }
        return new OwnerInfo(owner.file(), owner.simpleName(), owner.internalName(), owner.interfaceLike(), owner.implicitlyStatic(),
                instanceFields, staticFields, instanceMethods, staticMethods, constructors, owner.superDescriptor(), owner.interfaceDescriptors());
    }

    private OwnerInfo adaptJavaSourceOwner(JavaSourceOwnerInfo owner) {
        Map<String, FieldInfo> instanceFields = new LinkedHashMap<>();
        for (Map.Entry<String, jaylang.compiler.javasrc.JavaSourceIndex.JavaSourceFieldInfo> entry : owner.instanceFields().entrySet()) {
            var field = entry.getValue();
            instanceFields.put(entry.getKey(), new FieldInfo(field.ownerInternalName(), field.name(), field.descriptor(), toValueType(field.shape()), field.staticField(), field.mutable(), field.accessLevel()));
        }
        Map<String, FieldInfo> staticFields = new LinkedHashMap<>();
        for (Map.Entry<String, jaylang.compiler.javasrc.JavaSourceIndex.JavaSourceFieldInfo> entry : owner.staticFields().entrySet()) {
            var field = entry.getValue();
            staticFields.put(entry.getKey(), new FieldInfo(field.ownerInternalName(), field.name(), field.descriptor(), toValueType(field.shape()), field.staticField(), field.mutable(), field.accessLevel()));
        }
        Map<String, List<MethodInfo>> instanceMethods = new LinkedHashMap<>();
        for (Map.Entry<String, List<jaylang.compiler.javasrc.JavaSourceIndex.JavaSourceMethodInfo>> entry : owner.instanceMethods().entrySet()) {
            List<MethodInfo> methods = new ArrayList<>();
            for (var method : entry.getValue()) {
                methods.add(new MethodInfo(method.ownerInternalName(), method.name(), method.parameterDescriptors(), method.parameterShapes().stream().map(NativeBodyEmitter::toValueType).toList(), method.returnDescriptor(), toValueType(method.returnShape()), method.staticMethod(), method.interfaceMethod(), method.accessLevel()));
            }
            instanceMethods.put(entry.getKey(), methods);
        }
        Map<String, List<MethodInfo>> staticMethods = new LinkedHashMap<>();
        for (Map.Entry<String, List<jaylang.compiler.javasrc.JavaSourceIndex.JavaSourceMethodInfo>> entry : owner.staticMethods().entrySet()) {
            List<MethodInfo> methods = new ArrayList<>();
            for (var method : entry.getValue()) {
                methods.add(new MethodInfo(method.ownerInternalName(), method.name(), method.parameterDescriptors(), method.parameterShapes().stream().map(NativeBodyEmitter::toValueType).toList(), method.returnDescriptor(), toValueType(method.returnShape()), method.staticMethod(), method.interfaceMethod(), method.accessLevel()));
            }
            staticMethods.put(entry.getKey(), methods);
        }
        List<ConstructorInfo> constructors = new ArrayList<>();
        for (var constructor : owner.constructors()) {
            constructors.add(new ConstructorInfo(constructor.ownerInternalName(), constructor.parameterDescriptors(), constructor.parameterShapes().stream().map(NativeBodyEmitter::toValueType).toList(), constructor.accessLevel()));
        }
        return new OwnerInfo(file, owner.simpleName(), owner.internalName(), owner.interfaceLike(), owner.implicitlyStatic(),
                instanceFields, staticFields, instanceMethods, staticMethods, constructors, owner.superDescriptor(), owner.interfaceDescriptors());
    }

    public boolean emitFieldInitializer(MethodVisitor mv, String ownerSimpleName, Ast.FieldDecl field, boolean staticContext) {
        lastUnsupportedReason = null;
        if (field.initializer() == null) {
            return true;
        }
        OwnerInfo owner = sourceModel.requireOwner(ownerSimpleName);
        String descriptor = staticContext
                ? owner.staticFields().getOrDefault(field.name(), new FieldInfo(owner.internalName(), field.name(), "Ljava/lang/Object;", ValueType.raw("Ljava/lang/Object;"), true, field.mutable(), AccessLevel.PUBLIC)).descriptor()
                : owner.instanceFields().getOrDefault(field.name(), new FieldInfo(owner.internalName(), field.name(), "Ljava/lang/Object;", ValueType.raw("Ljava/lang/Object;"), false, field.mutable(), AccessLevel.PUBLIC)).descriptor();
        try {
            MethodState state = MethodState.forFieldInitializer(this, owner, staticContext);
            ExprNode expr = parseExpression(field.initializer(), state);
            if (!emitConverted(expr, descriptor, mv, state)) {
                return false;
            }
            return true;
        } catch (UnsupportedDirectCode ex) {
            lastUnsupportedReason = ex.getMessage();
            return false;
        }
    }

    public boolean emitMethodBody(MethodVisitor mv, String ownerSimpleName, Ast.MethodDecl method, boolean staticMethod) {
        lastUnsupportedReason = null;
        OwnerInfo owner = sourceModel.requireOwner(ownerSimpleName);
        MethodState state = MethodState.forMethod(this, owner, staticMethod, method, file, localTypeNames, types);
        try {
            return emitMethodBody(mv, state, method.body());
        } catch (UnsupportedDirectCode ex) {
            lastUnsupportedReason = ex.getMessage();
            if (Boolean.getBoolean("jaylang.debug.direct")) {
                System.err.println("[jaylang] direct method fallback for " + ownerSimpleName + "." + method.name() + ": " + ex.getMessage());
            }
            return false;
        }
    }

    private boolean emitMethodBody(MethodVisitor mv, MethodState state, Ast.MethodBody body) {
        if (body instanceof Ast.ExprBody exprBody) {
            ExprNode expr = parseExpression(exprBody.expression(), state);
            if ("V".equals(state.returnDescriptor())) {
                emitAsStatement(expr, mv, state);
                mv.visitInsn(RETURN);
                return true;
            }
            if (!emitConverted(expr, state.returnDescriptor(), mv, state)) {
                return false;
            }
            emitReturn(mv, state.returnDescriptor());
            return true;
        }
        if (body instanceof Ast.BlockBody blockBody) {
            boolean terminal = emitTypedBlockBody(mv, state, blockBody.block());
            if (!terminal) {
                if ("V".equals(state.returnDescriptor())) {
                    mv.visitInsn(RETURN);
                } else {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private boolean emitTypedBlockBody(MethodVisitor mv, MethodState state, Ast.BlockStmt block) {
        TypedBlock blockIr = optimizeTypedBlock(lowerTypedBlock(state, block));
        emitTypedBlock(mv, state, blockIr);
        return blockIr.terminal();
    }

    private TypedBlock lowerTypedBlock(MethodState state, Ast.BlockStmt block) {
        Scope previous = state.scope();
        state.pushScope();
        List<TypedStmt> statements = new ArrayList<>();
        boolean terminal = false;
        for (Ast.Stmt stmt : block.statements()) {
            if (terminal) {
                break;
            }
            TypedStmt lowered = lowerTypedStatement(state, stmt);
            statements.add(lowered);
            terminal = lowered.terminal();
        }
        state.popScope(previous);
        return new TypedBlock(List.copyOf(statements));
    }

    private TypedStmt lowerTypedStatement(MethodState state, Ast.Stmt stmt) {
        return switch (stmt) {
            case Ast.BlockStmt block -> lowerTypedBlock(state, block);
            case Ast.IfStmt ifStmt -> {
                TypedExpr condition = typedExpr(parseExpression(ifStmt.condition(), state));
                TypedBlock thenBranch = lowerTypedBlock(state, ifStmt.thenBranch());
                TypedStmt elseBranch = ifStmt.elseBranch() == null ? null : lowerTypedStatement(state, ifStmt.elseBranch());
                yield new TypedIf(condition, thenBranch, elseBranch);
            }
            case Ast.WhileStmt whileStmt -> {
                TypedExpr condition = typedExpr(parseExpression(whileStmt.condition(), state));
                TypedBlock body = lowerTypedBlock(state, whileStmt.body());
                yield new TypedWhile(condition, body);
            }
            case Ast.ForEachStmt forEachStmt -> lowerTypedForEach(state, forEachStmt);
            case Ast.ForRawStmt forRawStmt -> lowerTypedForRaw(state, forRawStmt);
            case Ast.ReturnStmt returnStmt -> {
                TypedExpr expression = returnStmt.expression() == null ? null : typedExpr(parseExpression(returnStmt.expression(), state));
                yield new TypedReturn(expression);
            }
            case Ast.ThrowStmt throwStmt -> new TypedThrow(typedExpr(parseExpression(throwStmt.expression(), state)));
            case Ast.BreakStmt ignored -> new TypedBreak();
            case Ast.ContinueStmt ignored -> new TypedContinue();
            case Ast.VarDeclStmt varDeclStmt -> lowerTypedVarDecl(state, varDeclStmt);
            case Ast.ExprStmt exprStmt -> new TypedExprStmt(typedExpr(parseExpression(exprStmt.expression(), state)));
        };
    }

    private TypedStmt lowerTypedVarDecl(MethodState state, Ast.VarDeclStmt varDeclStmt) {
        ValueType valueType;
        TypedExpr initializer = null;
        if (varDeclStmt.initializer() != null) {
            initializer = typedExpr(parseExpression(varDeclStmt.initializer(), state));
        }
        if (varDeclStmt.declaredType() != null && !varDeclStmt.declaredType().isBlank()) {
            valueType = valueTypeFromSource(varDeclStmt.declaredType(), false);
        } else if (initializer != null) {
            valueType = initializer.valueType();
            if (NULL_DESCRIPTOR.equals(valueType.descriptor())) {
                throw new UnsupportedDirectCode("Cannot infer a variable type from nil");
            }
            if (LAMBDA_DESCRIPTOR.equals(valueType.descriptor())) {
                throw new UnsupportedDirectCode("Lambda locals require an explicit target type in the direct backend");
            }
        } else {
            throw new UnsupportedDirectCode("Local variable without initializer is not yet supported natively");
        }
        int slot = state.allocateSlot(valueType.descriptor());
        LocalVar localVar = new LocalVar(varDeclStmt.name(), valueType, slot, varDeclStmt.mutable(), initializer != null);
        state.declare(localVar);
        return new TypedVarDecl(localVar, initializer);
    }

    private TypedStmt lowerTypedForEach(MethodState state, Ast.ForEachStmt forEachStmt) {
        TypedExpr iterable = typedExpr(parseExpression(forEachStmt.iterable(), state));
        String iterableDescriptor = effectiveDescriptor(iterable.descriptor());
        if (!iterableDescriptor.startsWith("[") && !implementsIterable(iterableDescriptor)) {
            throw new UnsupportedDirectCode("for-in expects an array or Iterable");
        }
        ValueType inferredType = iterableDescriptor.startsWith("[")
                ? ValueType.raw(loopVariableDescriptor(forEachStmt, iterableDescriptor.substring(1), true))
                : iterableElementType(iterable.valueType(), forEachStmt.declaredType());
        ValueType loopType = forEachStmt.declaredType() != null && !forEachStmt.declaredType().isBlank()
                ? valueTypeFromSource(forEachStmt.declaredType(), false)
                : inferredType;
        Scope previous = state.scope();
        state.pushScope();
        int loopSlot = state.allocateSlot(loopType.descriptor());
        LocalVar loopVar = new LocalVar(forEachStmt.variableName(), loopType, loopSlot, true, true);
        state.declare(loopVar);
        TypedBlock body = lowerTypedBlock(state, forEachStmt.body());
        state.popScope(previous);
        return new TypedForEach(iterable, loopVar, body);
    }

    private TypedStmt lowerTypedForRaw(MethodState state, Ast.ForRawStmt forRawStmt) {
        List<List<Token>> parts = splitRawForHeaderParts(forRawStmt.rawHeader());
        if (parts.size() != 3) {
            throw new UnsupportedDirectCode("Raw for loops must have initializer, condition, and update parts");
        }
        Scope previous = state.scope();
        state.pushScope();
        TypedStmt initializer = lowerRawForInitializer(state, parts.get(0));
        TypedExpr condition = typedExpr(parseExpression(tokensToExpr(parts.get(1).isEmpty() ? Tokenizer.tokenize("true") : parts.get(1)), state));
        TypedExpr update = parts.get(2).isEmpty() ? null : typedExpr(parseExpression(tokensToExpr(parts.get(2)), state));
        TypedBlock body = lowerTypedBlock(state, forRawStmt.body());
        state.popScope(previous);
        return new TypedForRaw(initializer, condition, update, body);
    }

    private TypedStmt lowerRawForInitializer(MethodState state, List<Token> tokens) {
        List<Token> trimmed = trimTokens(tokens);
        if (trimmed.isEmpty()) {
            return null;
        }
        int equalsIndex = topLevelTokenIndex(trimmed, "=");
        if (!trimmed.isEmpty() && (trimmed.get(0).text().equals("let") || trimmed.get(0).text().equals("var"))) {
            if (trimmed.size() < 4 || equalsIndex < 0) {
                throw new UnsupportedDirectCode("Unsupported raw for initializer declaration");
            }
            boolean mutable = trimmed.get(0).text().equals("var");
            String name = trimmed.get(1).text();
            Ast.VarDeclStmt stmt = new Ast.VarDeclStmt(mutable, name, null, tokensToExpr(trimmed.subList(equalsIndex + 1, trimmed.size())));
            return lowerTypedVarDecl(state, stmt);
        }
        if (equalsIndex > 0 && equalsIndex < trimmed.size() - 1) {
            int nameIndex = equalsIndex - 1;
            String variableName = trimmed.get(nameIndex).text();
            List<Token> typeTokens = stripDeclarationModifiers(trimmed.subList(0, nameIndex));
            if (!typeTokens.isEmpty() && trimmed.get(nameIndex).type() == Token.TokenType.IDENTIFIER) {
                String declaredType = joinTokenTexts(typeTokens);
                Ast.VarDeclStmt stmt = new Ast.VarDeclStmt(true, variableName, declaredType, tokensToExpr(trimmed.subList(equalsIndex + 1, trimmed.size())));
                return lowerTypedVarDecl(state, stmt);
            }
        }
        return new TypedExprStmt(typedExpr(parseExpression(tokensToExpr(trimmed), state)));
    }

    private List<List<Token>> splitRawForHeaderParts(String rawHeader) {
        List<Token> tokens = trimTokens(Tokenizer.tokenize(rawHeader));
        List<List<Token>> parts = new ArrayList<>();
        List<Token> current = new ArrayList<>();
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        for (Token token : tokens) {
            String value = token.text();
            switch (value) {
                case "(" -> parenDepth++;
                case ")" -> parenDepth = Math.max(0, parenDepth - 1);
                case "[" -> bracketDepth++;
                case "]" -> bracketDepth = Math.max(0, bracketDepth - 1);
                case "{" -> braceDepth++;
                case "}" -> braceDepth = Math.max(0, braceDepth - 1);
                case ";" -> {
                    if (parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                        parts.add(List.copyOf(current));
                        current.clear();
                        continue;
                    }
                }
                default -> {
                }
            }
            current.add(token);
        }
        parts.add(List.copyOf(current));
        return parts;
    }

    private int topLevelTokenIndex(List<Token> tokens, String symbol) {
        int parenDepth = 0;
        int bracketDepth = 0;
        int braceDepth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            String value = tokens.get(i).text();
            switch (value) {
                case "(" -> parenDepth++;
                case ")" -> parenDepth = Math.max(0, parenDepth - 1);
                case "[" -> bracketDepth++;
                case "]" -> bracketDepth = Math.max(0, bracketDepth - 1);
                case "{" -> braceDepth++;
                case "}" -> braceDepth = Math.max(0, braceDepth - 1);
                default -> {
                }
            }
            if (value.equals(symbol) && parenDepth == 0 && bracketDepth == 0 && braceDepth == 0) {
                return i;
            }
        }
        return -1;
    }

    private List<Token> stripDeclarationModifiers(List<Token> tokens) {
        List<String> modifiers = List.of("final", "volatile", "transient", "public", "private", "protected", "static");
        int start = 0;
        while (start < tokens.size() && modifiers.contains(tokens.get(start).text())) {
            start++;
        }
        return tokens.subList(start, tokens.size());
    }

    private Ast.Expr tokensToExpr(List<Token> tokens) {
        return new Ast.Expr(List.copyOf(trimTokens(tokens)));
    }

    private TypedBlock optimizeTypedBlock(TypedBlock block) {
        return optimizeTypedBlock(block, true);
    }

    private TypedBlock optimizeTypedBlock(TypedBlock block, boolean allowDataFlow) {
        List<TypedStmt> optimized = new ArrayList<>();
        for (TypedStmt stmt : block.statements()) {
            TypedStmt current = optimizeTypedStatement(stmt, false);
            if (current instanceof TypedBlock nested && nested.statements().isEmpty()) {
                continue;
            }
            optimized.add(current);
            if (current.terminal()) {
                break;
            }
        }
        List<TypedStmt> lowered = optimized;
        if (allowDataFlow && !containsLambda(lowered)) {
            lowered = eliminateDeadStores(lowered);
            lowered = inlineSingleUseLocals(lowered);
            lowered = eliminateDeadStores(lowered);
        }
        return new TypedBlock(List.copyOf(lowered));
    }

    private TypedStmt optimizeTypedStatement(TypedStmt stmt) {
        return optimizeTypedStatement(stmt, true);
    }

    private TypedStmt optimizeTypedStatement(TypedStmt stmt, boolean allowDataFlow) {
        return switch (stmt) {
            case TypedBlock block -> optimizeTypedBlock(block, allowDataFlow);
            case TypedIf ifStmt -> {
                TypedBlock thenBranch = optimizeTypedBlock(ifStmt.thenBranch(), false);
                TypedStmt elseBranch = ifStmt.elseBranch() == null ? null : optimizeTypedStatement(ifStmt.elseBranch(), false);
                Optional<Boolean> constant = constantBoolean(ifStmt.condition());
                if (constant.isPresent()) {
                    if (constant.get()) {
                        yield thenBranch;
                    }
                    yield elseBranch == null ? new TypedBlock(List.of()) : elseBranch;
                }
                yield new TypedIf(ifStmt.condition(), thenBranch, elseBranch);
            }
            case TypedWhile whileStmt -> {
                TypedBlock body = optimizeTypedBlock(whileStmt.body(), false);
                Optional<Boolean> constant = constantBoolean(whileStmt.condition());
                if (constant.isPresent() && !constant.get()) {
                    yield new TypedBlock(List.of());
                }
                yield new TypedWhile(whileStmt.condition(), body);
            }
            case TypedForEach forEach -> new TypedForEach(forEach.iterable(), forEach.loopVar(), optimizeTypedBlock(forEach.body(), false));
            case TypedForRaw forRaw -> new TypedForRaw(forRaw.initializer() == null ? null : optimizeTypedStatement(forRaw.initializer(), false), forRaw.condition(), forRaw.update(), optimizeTypedBlock(forRaw.body(), false));
            default -> stmt;
        };
    }

    private List<TypedStmt> eliminateDeadStores(List<TypedStmt> statements) {
        Set<LocalVar> live = identityLocalSet();
        List<TypedStmt> kept = new ArrayList<>();
        for (int i = statements.size() - 1; i >= 0; i--) {
            TypedStmt stmt = statements.get(i);
            if (stmt instanceof TypedVarDecl varDecl) {
                TypedExpr initializer = varDecl.initializer();
                if (!live.contains(varDecl.local())) {
                    if (initializer != null && !isPure(initializer.node())) {
                        kept.add(0, new TypedExprStmt(initializer));
                        live.addAll(readLocals(initializer.node()));
                    }
                    continue;
                }
                live.remove(varDecl.local());
                if (initializer != null) {
                    live.addAll(readLocals(initializer.node()));
                }
                kept.add(0, stmt);
                continue;
            }
            if (stmt instanceof TypedExprStmt exprStmt && exprStmt.expression().node() instanceof AssignmentNode assignment
                    && assignment.target() instanceof LocalNode localNode) {
                Set<LocalVar> reads = readLocals(assignment.value());
                if (!live.contains(localNode.local())) {
                    if (!isPure(assignment.value())) {
                        kept.add(0, new TypedExprStmt(typedExpr(assignment.value())));
                        live.addAll(reads);
                    }
                    continue;
                }
                live.remove(localNode.local());
                live.addAll(reads);
                kept.add(0, stmt);
                continue;
            }
            live = livenessBefore(stmt, live);
            kept.add(0, stmt);
        }
        return List.copyOf(kept);
    }

    private List<TypedStmt> inlineSingleUseLocals(List<TypedStmt> statements) {
        Map<LocalVar, Integer> reads = new IdentityHashMap<>();
        Map<LocalVar, Integer> writes = new IdentityHashMap<>();
        for (TypedStmt stmt : statements) {
            accumulateLocalReads(stmt, reads);
            accumulateLocalWrites(stmt, writes);
        }
        Map<LocalVar, ExprNode> replacements = new IdentityHashMap<>();
        List<TypedStmt> rewritten = new ArrayList<>();
        for (TypedStmt stmt : statements) {
            TypedStmt current = rewriteStmt(stmt, replacements);
            if (current instanceof TypedVarDecl varDecl
                    && !varDecl.local().mutable()
                    && varDecl.initializer() != null
                    && reads.getOrDefault(varDecl.local(), 0) == 1
                    && writes.getOrDefault(varDecl.local(), 0) == 0
                    && isInlineCandidate(varDecl.initializer().node())) {
                replacements.put(varDecl.local(), varDecl.initializer().node());
                continue;
            }
            rewritten.add(current);
            pruneUsedReplacements(current, replacements);
        }
        return List.copyOf(rewritten);
    }

    private Set<LocalVar> identityLocalSet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private Set<LocalVar> livenessBefore(TypedStmt stmt, Set<LocalVar> liveAfter) {
        Set<LocalVar> live = identityLocalSet();
        live.addAll(liveAfter);
        return switch (stmt) {
            case TypedBlock block -> {
                Set<LocalVar> nested = identityLocalSet();
                nested.addAll(liveAfter);
                for (int i = block.statements().size() - 1; i >= 0; i--) {
                    nested = livenessBefore(block.statements().get(i), nested);
                }
                yield nested;
            }
            case TypedIf ifStmt -> {
                Set<LocalVar> thenLive = livenessBefore(ifStmt.thenBranch(), liveAfter);
                Set<LocalVar> elseLive = ifStmt.elseBranch() == null ? identityLocalSet() : livenessBefore(ifStmt.elseBranch(), liveAfter);
                Set<LocalVar> merged = identityLocalSet();
                merged.addAll(thenLive);
                merged.addAll(elseLive);
                merged.addAll(readLocals(ifStmt.condition().node()));
                yield merged;
            }
            case TypedWhile whileStmt -> {
                live.addAll(readLocals(whileStmt.condition().node()));
                live.addAll(readLocals(whileStmt.body()));
                yield live;
            }
            case TypedForEach forEach -> {
                live.addAll(readLocals(forEach.iterable().node()));
                live.addAll(readLocals(forEach.body()));
                live.remove(forEach.loopVar());
                yield live;
            }
            case TypedForRaw forRaw -> {
                if (forRaw.initializer() != null) {
                    live = livenessBefore(forRaw.initializer(), live);
                }
                live.addAll(readLocals(forRaw.condition().node()));
                if (forRaw.update() != null) {
                    live.addAll(readLocals(forRaw.update().node()));
                }
                live.addAll(readLocals(forRaw.body()));
                yield live;
            }
            case TypedReturn returnStmt -> {
                Set<LocalVar> result = identityLocalSet();
                if (returnStmt.expression() != null) {
                    result.addAll(readLocals(returnStmt.expression().node()));
                }
                yield result;
            }
            case TypedThrow throwStmt -> {
                Set<LocalVar> result = identityLocalSet();
                result.addAll(readLocals(throwStmt.expression().node()));
                yield result;
            }
            case TypedBreak ignored -> live;
            case TypedContinue ignored -> live;
            case TypedVarDecl varDecl -> {
                live.remove(varDecl.local());
                if (varDecl.initializer() != null) {
                    live.addAll(readLocals(varDecl.initializer().node()));
                }
                yield live;
            }
            case TypedExprStmt exprStmt -> {
                Set<LocalVar> result = identityLocalSet();
                result.addAll(liveAfter);
                ExprNode expr = exprStmt.expression().node();
                if (expr instanceof AssignmentNode assignment && assignment.target() instanceof LocalNode localNode) {
                    result.remove(localNode.local());
                    result.addAll(readLocals(assignment.value()));
                } else {
                    result.addAll(readLocals(expr));
                }
                yield result;
            }
        };
    }

    private boolean containsLambda(List<TypedStmt> statements) {
        for (TypedStmt stmt : statements) {
            if (containsLambda(stmt)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsLambda(TypedStmt stmt) {
        return switch (stmt) {
            case TypedBlock block -> containsLambda(block.statements());
            case TypedIf ifStmt -> containsLambda(ifStmt.condition().node()) || containsLambda(ifStmt.thenBranch()) || (ifStmt.elseBranch() != null && containsLambda(ifStmt.elseBranch()));
            case TypedWhile whileStmt -> containsLambda(whileStmt.condition().node()) || containsLambda(whileStmt.body());
            case TypedForEach forEach -> containsLambda(forEach.iterable().node()) || containsLambda(forEach.body());
            case TypedForRaw forRaw -> (forRaw.initializer() != null && containsLambda(forRaw.initializer())) || containsLambda(forRaw.condition().node()) || (forRaw.update() != null && containsLambda(forRaw.update().node())) || containsLambda(forRaw.body());
            case TypedReturn returnStmt -> returnStmt.expression() != null && containsLambda(returnStmt.expression().node());
            case TypedThrow throwStmt -> containsLambda(throwStmt.expression().node());
            case TypedVarDecl varDecl -> varDecl.initializer() != null && containsLambda(varDecl.initializer().node());
            case TypedExprStmt exprStmt -> containsLambda(exprStmt.expression().node());
            default -> false;
        };
    }

    private boolean containsLambda(ExprNode node) {
        return switch (node) {
            case LambdaNode ignored -> true;
            case UnaryNode unary -> containsLambda(unary.operand());
            case ArithmeticNode arithmetic -> containsLambda(arithmetic.left()) || containsLambda(arithmetic.right());
            case LogicalNode logical -> containsLambda(logical.left()) || containsLambda(logical.right());
            case ComparisonNode comparison -> containsLambda(comparison.left()) || containsLambda(comparison.right());
            case StringConcatNode concat -> concat.parts().stream().anyMatch(this::containsLambda);
            case InterpolatedStringNode interpolated -> interpolated.parts().stream().anyMatch(part -> part instanceof ExprNode expr && containsLambda(expr));
            case ConstructorCallNode constructor -> constructor.args().stream().anyMatch(this::containsLambda);
            case StaticCallNode call -> call.args().stream().anyMatch(this::containsLambda);
            case InstanceCallNode call -> containsLambda(call.receiver()) || call.args().stream().anyMatch(this::containsLambda);
            case AssignmentNode assignment -> containsLambda(assignment.target()) || containsLambda(assignment.value());
            case CompoundAssignmentNode assignment -> containsLambda(assignment.target()) || containsLambda(assignment.value());
            case InstanceOfNode instanceOf -> containsLambda(instanceOf.value());
            case ArrayIndexNode index -> containsLambda(index.array()) || containsLambda(index.index());
            case ArrayLengthNode length -> containsLambda(length.array());
            case VarArgsBuiltinCallNode builtin -> builtin.args().stream().anyMatch(this::containsLambda);
            case FieldAccessNode field -> containsLambda(field.receiver());
            default -> false;
        };
    }

    private boolean isPure(ExprNode node) {
        return switch (node) {
            case ConstantNode constant -> true;
            case ThisNode self -> true;
            case LocalNode local -> true;
            case StaticFieldNode staticField -> true;
            case TypeRefNode typeRef -> true;
            case FieldAccessNode field -> isPure(field.receiver());
            case UnaryNode unary -> isPure(unary.operand());
            case ArithmeticNode arithmetic -> isPure(arithmetic.left()) && isPure(arithmetic.right());
            case LogicalNode logical -> isPure(logical.left()) && isPure(logical.right());
            case ComparisonNode comparison -> isPure(comparison.left()) && isPure(comparison.right());
            case StringConcatNode concat -> concat.parts().stream().allMatch(this::isPure);
            case InterpolatedStringNode interpolated -> interpolated.parts().stream().allMatch(part -> !(part instanceof ExprNode expr) || isPure(expr));
            case InstanceOfNode instanceOf -> isPure(instanceOf.value());
            case ArrayIndexNode index -> isPure(index.array()) && isPure(index.index());
            case ArrayLengthNode length -> isPure(length.array());
            default -> false;
        };
    }

    private boolean isInlineCandidate(ExprNode node) {
        return isPure(node) && estimateNodeCost(node) <= 5;
    }

    private int estimateNodeCost(ExprNode node) {
        return switch (node) {
            case ConstantNode constant -> 1;
            case ThisNode self -> 1;
            case LocalNode local -> 1;
            case StaticFieldNode staticField -> 1;
            case TypeRefNode typeRef -> 1;
            case FieldAccessNode field -> 1 + estimateNodeCost(field.receiver());
            case UnaryNode unary -> 1 + estimateNodeCost(unary.operand());
            case ArithmeticNode arithmetic -> 1 + estimateNodeCost(arithmetic.left()) + estimateNodeCost(arithmetic.right());
            case ComparisonNode comparison -> 1 + estimateNodeCost(comparison.left()) + estimateNodeCost(comparison.right());
            case LogicalNode logical -> 1 + estimateNodeCost(logical.left()) + estimateNodeCost(logical.right());
            case StringConcatNode concat -> 1 + concat.parts().stream().mapToInt(this::estimateNodeCost).sum();
            case InterpolatedStringNode interpolated -> 1 + interpolated.parts().stream().mapToInt(part -> part instanceof ExprNode expr ? estimateNodeCost(expr) : 0).sum();
            case InstanceOfNode instanceOf -> 1 + estimateNodeCost(instanceOf.value());
            case ArrayIndexNode index -> 1 + estimateNodeCost(index.array()) + estimateNodeCost(index.index());
            case ArrayLengthNode length -> 1 + estimateNodeCost(length.array());
            default -> 99;
        };
    }

    private Set<LocalVar> readLocals(TypedStmt stmt) {
        Set<LocalVar> reads = identityLocalSet();
        collectReadLocals(stmt, reads);
        return reads;
    }

    private Set<LocalVar> readLocals(ExprNode node) {
        Set<LocalVar> reads = identityLocalSet();
        collectReadLocals(node, reads);
        return reads;
    }

    private void collectReadLocals(TypedStmt stmt, Set<LocalVar> reads) {
        switch (stmt) {
            case TypedBlock block -> block.statements().forEach(nested -> collectReadLocals(nested, reads));
            case TypedIf ifStmt -> {
                collectReadLocals(ifStmt.condition().node(), reads);
                collectReadLocals(ifStmt.thenBranch(), reads);
                if (ifStmt.elseBranch() != null) {
                    collectReadLocals(ifStmt.elseBranch(), reads);
                }
            }
            case TypedWhile whileStmt -> {
                collectReadLocals(whileStmt.condition().node(), reads);
                collectReadLocals(whileStmt.body(), reads);
            }
            case TypedForEach forEach -> {
                collectReadLocals(forEach.iterable().node(), reads);
                collectReadLocals(forEach.body(), reads);
            }
            case TypedForRaw forRaw -> {
                if (forRaw.initializer() != null) {
                    collectReadLocals(forRaw.initializer(), reads);
                }
                collectReadLocals(forRaw.condition().node(), reads);
                if (forRaw.update() != null) {
                    collectReadLocals(forRaw.update().node(), reads);
                }
                collectReadLocals(forRaw.body(), reads);
            }
            case TypedReturn returnStmt -> { if (returnStmt.expression() != null) collectReadLocals(returnStmt.expression().node(), reads); }
            case TypedThrow throwStmt -> collectReadLocals(throwStmt.expression().node(), reads);
            case TypedVarDecl varDecl -> { if (varDecl.initializer() != null) collectReadLocals(varDecl.initializer().node(), reads); }
            case TypedExprStmt exprStmt -> collectReadLocals(exprStmt.expression().node(), reads);
            default -> {}
        }
    }

    private void collectReadLocals(ExprNode node, Set<LocalVar> reads) {
        switch (node) {
            case LocalNode local -> reads.add(local.local());
            case FieldAccessNode field -> collectReadLocals(field.receiver(), reads);
            case UnaryNode unary -> collectReadLocals(unary.operand(), reads);
            case ArithmeticNode arithmetic -> { collectReadLocals(arithmetic.left(), reads); collectReadLocals(arithmetic.right(), reads); }
            case LogicalNode logical -> { collectReadLocals(logical.left(), reads); collectReadLocals(logical.right(), reads); }
            case ComparisonNode comparison -> { collectReadLocals(comparison.left(), reads); collectReadLocals(comparison.right(), reads); }
            case StringConcatNode concat -> concat.parts().forEach(part -> collectReadLocals(part, reads));
            case InterpolatedStringNode interpolated -> interpolated.parts().forEach(part -> { if (part instanceof ExprNode expr) collectReadLocals(expr, reads); });
            case ConstructorCallNode constructor -> constructor.args().forEach(arg -> collectReadLocals(arg, reads));
            case StaticCallNode call -> call.args().forEach(arg -> collectReadLocals(arg, reads));
            case InstanceCallNode call -> { collectReadLocals(call.receiver(), reads); call.args().forEach(arg -> collectReadLocals(arg, reads)); }
            case AssignmentNode assignment -> {
                if (!(assignment.target() instanceof LocalNode)) {
                    collectReadLocals(assignment.target(), reads);
                }
                collectReadLocals(assignment.value(), reads);
            }
            case CompoundAssignmentNode assignment -> { collectReadLocals(assignment.target(), reads); collectReadLocals(assignment.value(), reads); }
            case InstanceOfNode instanceOf -> collectReadLocals(instanceOf.value(), reads);
            case ArrayIndexNode index -> { collectReadLocals(index.array(), reads); collectReadLocals(index.index(), reads); }
            case ArrayLengthNode length -> collectReadLocals(length.array(), reads);
            case VarArgsBuiltinCallNode builtin -> builtin.args().forEach(arg -> collectReadLocals(arg, reads));
            default -> {}
        }
    }

    private void accumulateLocalReads(TypedStmt stmt, Map<LocalVar, Integer> reads) {
        for (LocalVar local : readLocals(stmt)) {
            reads.merge(local, 1, Integer::sum);
        }
    }

    private void accumulateLocalWrites(TypedStmt stmt, Map<LocalVar, Integer> writes) {
        switch (stmt) {
            case TypedBlock block -> block.statements().forEach(nested -> accumulateLocalWrites(nested, writes));
            case TypedIf ifStmt -> {
                accumulateLocalWrites(ifStmt.thenBranch(), writes);
                if (ifStmt.elseBranch() != null) {
                    accumulateLocalWrites(ifStmt.elseBranch(), writes);
                }
            }
            case TypedWhile whileStmt -> accumulateLocalWrites(whileStmt.body(), writes);
            case TypedForEach forEach -> accumulateLocalWrites(forEach.body(), writes);
            case TypedForRaw forRaw -> {
                if (forRaw.initializer() != null) {
                    accumulateLocalWrites(forRaw.initializer(), writes);
                }
                if (forRaw.update() != null && forRaw.update().node() instanceof AssignmentNode assignment && assignment.target() instanceof LocalNode localNode) {
                    writes.merge(localNode.local(), 1, Integer::sum);
                }
                accumulateLocalWrites(forRaw.body(), writes);
            }
            case TypedVarDecl varDecl -> writes.merge(varDecl.local(), 1, Integer::sum);
            case TypedExprStmt exprStmt -> {
                if (exprStmt.expression().node() instanceof AssignmentNode assignment && assignment.target() instanceof LocalNode localNode) {
                    writes.merge(localNode.local(), 1, Integer::sum);
                }
            }
            default -> {}
        }
    }

    private void pruneUsedReplacements(TypedStmt stmt, Map<LocalVar, ExprNode> replacements) {
        if (replacements.isEmpty()) {
            return;
        }
        Set<LocalVar> used = readLocals(stmt);
        replacements.keySet().removeIf(used::contains);
    }

    private TypedStmt rewriteStmt(TypedStmt stmt, Map<LocalVar, ExprNode> replacements) {
        if (replacements.isEmpty()) {
            return stmt;
        }
        return switch (stmt) {
            case TypedBlock block -> new TypedBlock(block.statements().stream().map(nested -> rewriteStmt(nested, replacements)).toList());
            case TypedIf ifStmt -> new TypedIf(rewriteExpr(ifStmt.condition(), replacements), (TypedBlock) rewriteStmt(ifStmt.thenBranch(), replacements), ifStmt.elseBranch() == null ? null : rewriteStmt(ifStmt.elseBranch(), replacements));
            case TypedWhile whileStmt -> new TypedWhile(rewriteExpr(whileStmt.condition(), replacements), (TypedBlock) rewriteStmt(whileStmt.body(), replacements));
            case TypedForEach forEach -> new TypedForEach(rewriteExpr(forEach.iterable(), replacements), forEach.loopVar(), (TypedBlock) rewriteStmt(forEach.body(), replacements));
            case TypedForRaw forRaw -> new TypedForRaw(forRaw.initializer() == null ? null : rewriteStmt(forRaw.initializer(), replacements), rewriteExpr(forRaw.condition(), replacements), forRaw.update() == null ? null : rewriteExpr(forRaw.update(), replacements), (TypedBlock) rewriteStmt(forRaw.body(), replacements));
            case TypedReturn returnStmt -> new TypedReturn(returnStmt.expression() == null ? null : rewriteExpr(returnStmt.expression(), replacements));
            case TypedThrow throwStmt -> new TypedThrow(rewriteExpr(throwStmt.expression(), replacements));
            case TypedVarDecl varDecl -> new TypedVarDecl(varDecl.local(), varDecl.initializer() == null ? null : rewriteExpr(varDecl.initializer(), replacements));
            case TypedExprStmt exprStmt -> new TypedExprStmt(rewriteExpr(exprStmt.expression(), replacements));
            default -> stmt;
        };
    }

    private TypedExpr rewriteExpr(TypedExpr expression, Map<LocalVar, ExprNode> replacements) {
        ExprNode rewritten = rewriteExprNode(expression.node(), replacements);
        return new TypedExpr(rewritten, rewritten.valueType());
    }

    private ExprNode rewriteExprNode(ExprNode node, Map<LocalVar, ExprNode> replacements) {
        return switch (node) {
            case LocalNode local when replacements.containsKey(local.local()) -> replacements.get(local.local());
            case FieldAccessNode field -> new FieldAccessNode(rewriteExprNode(field.receiver(), replacements), field.ownerInternalName(), field.name(), field.descriptor(), field.valueType(), field.staticField(), field.mutable());
            case UnaryNode unary -> new UnaryNode(unary.operator(), rewriteExprNode(unary.operand(), replacements));
            case ArithmeticNode arithmetic -> new ArithmeticNode(arithmetic.operator(), rewriteExprNode(arithmetic.left(), replacements), rewriteExprNode(arithmetic.right(), replacements));
            case LogicalNode logical -> new LogicalNode(logical.operator(), rewriteExprNode(logical.left(), replacements), rewriteExprNode(logical.right(), replacements));
            case ComparisonNode comparison -> new ComparisonNode(comparison.operator(), rewriteExprNode(comparison.left(), replacements), rewriteExprNode(comparison.right(), replacements));
            case StringConcatNode concat -> new StringConcatNode(concat.parts().stream().map(part -> rewriteExprNode(part, replacements)).toList());
            case InterpolatedStringNode interpolated -> new InterpolatedStringNode(interpolated.parts().stream().map(part -> part instanceof ExprNode expr ? rewriteExprNode(expr, replacements) : part).toList());
            case ConstructorCallNode constructor -> new ConstructorCallNode(constructor.type(), constructor.constructor(), constructor.args().stream().map(arg -> rewriteExprNode(arg, replacements)).toList());
            case StaticCallNode call -> new StaticCallNode(call.method(), call.args().stream().map(arg -> rewriteExprNode(arg, replacements)).toList(), call.returnType(), call.parameterTypes());
            case InstanceCallNode call -> new InstanceCallNode(rewriteExprNode(call.receiver(), replacements), call.method(), call.args().stream().map(arg -> rewriteExprNode(arg, replacements)).toList(), call.returnType(), call.parameterTypes());
            case AssignmentNode assignment -> new AssignmentNode((AssignableNode) rewriteExprNode(assignment.target(), replacements), rewriteExprNode(assignment.value(), replacements));
            case CompoundAssignmentNode assignment -> new CompoundAssignmentNode((AssignableNode) rewriteExprNode(assignment.target(), replacements), assignment.operator(), rewriteExprNode(assignment.value(), replacements));
            case InstanceOfNode instanceOf -> new InstanceOfNode(rewriteExprNode(instanceOf.value(), replacements), instanceOf.type());
            case ArrayIndexNode index -> new ArrayIndexNode(rewriteExprNode(index.array(), replacements), rewriteExprNode(index.index(), replacements), index.componentDescriptor());
            case ArrayLengthNode length -> new ArrayLengthNode(rewriteExprNode(length.array(), replacements));
            case VarArgsBuiltinCallNode builtin -> new VarArgsBuiltinCallNode(builtin.builtin(), builtin.args().stream().map(arg -> rewriteExprNode(arg, replacements)).toList(), builtin.returnType());
            default -> node;
        };
    }

    private Optional<Boolean> constantBoolean(TypedExpr expression) {
        if (expression == null || !(expression.node() instanceof ConstantNode constant) || constant.value().kind() != ConstantValue.Kind.BOOLEAN) {
            return Optional.empty();
        }
        return Optional.of(constant.value().asBoolean());
    }

    private void emitTypedBlock(MethodVisitor mv, MethodState state, TypedBlock block) {
        Scope previous = state.scope();
        state.pushScope();
        try {
            for (TypedStmt stmt : block.statements()) {
                emitTypedStatement(mv, state, stmt);
            }
        } finally {
            state.popScope(previous);
        }
    }

    private void emitTypedStatement(MethodVisitor mv, MethodState state, TypedStmt stmt) {
        switch (stmt) {
            case TypedBlock block -> emitTypedBlock(mv, state, block);
            case TypedIf ifStmt -> emitTypedIf(mv, state, ifStmt);
            case TypedWhile whileStmt -> emitTypedWhile(mv, state, whileStmt);
            case TypedForEach forEach -> emitTypedForEach(mv, state, forEach);
            case TypedForRaw forRaw -> emitTypedForRaw(mv, state, forRaw);
            case TypedReturn returnStmt -> emitTypedReturn(mv, state, returnStmt);
            case TypedThrow throwStmt -> emitTypedThrow(mv, state, throwStmt);
            case TypedBreak ignored -> {
                LoopLabels loop = state.currentLoop();
                if (loop == null) {
                    throw new UnsupportedDirectCode("break outside loop");
                }
                mv.visitJumpInsn(GOTO, loop.breakLabel());
            }
            case TypedContinue ignored -> {
                LoopLabels loop = state.currentLoop();
                if (loop == null) {
                    throw new UnsupportedDirectCode("continue outside loop");
                }
                mv.visitJumpInsn(GOTO, loop.continueLabel());
            }
            case TypedVarDecl varDecl -> emitTypedVarDecl(mv, state, varDecl);
            case TypedExprStmt exprStmt -> emitAsStatement(exprStmt.expression().node(), mv, state);
        }
    }

    private void emitTypedIf(MethodVisitor mv, MethodState state, TypedIf ifStmt) {
        Label elseLabel = new Label();
        Label endLabel = new Label();
        emitBooleanJump(mv, state, ifStmt.condition().node(), elseLabel, false);
        boolean thenTerminal = ifStmt.thenBranch().terminal();
        emitTypedBlock(mv, state, ifStmt.thenBranch());
        boolean elseTerminal = ifStmt.elseBranch() != null && ifStmt.elseBranch().terminal();
        if (!thenTerminal && ifStmt.elseBranch() != null) {
            mv.visitJumpInsn(GOTO, endLabel);
        }
        mv.visitLabel(elseLabel);
        if (ifStmt.elseBranch() != null) {
            emitTypedStatement(mv, state, ifStmt.elseBranch());
        }
        if (!thenTerminal || ifStmt.elseBranch() == null || !elseTerminal) {
            mv.visitLabel(endLabel);
        }
    }

    private void emitTypedWhile(MethodVisitor mv, MethodState state, TypedWhile whileStmt) {
        Label startLabel = new Label();
        Label continueLabel = new Label();
        Label endLabel = new Label();
        mv.visitLabel(startLabel);
        mv.visitLabel(continueLabel);
        emitBooleanJump(mv, state, whileStmt.condition().node(), endLabel, false);
        state.pushLoop(new LoopLabels(endLabel, continueLabel));
        emitTypedBlock(mv, state, whileStmt.body());
        state.popLoop();
        mv.visitJumpInsn(GOTO, startLabel);
        mv.visitLabel(endLabel);
    }

    private void emitTypedForEach(MethodVisitor mv, MethodState state, TypedForEach forEach) {
        String iterableDescriptor = effectiveDescriptor(forEach.iterable().descriptor());
        if (iterableDescriptor.startsWith("[")) {
            emitTypedArrayForEach(mv, state, forEach, iterableDescriptor);
            return;
        }
        emitTypedIterableForEach(mv, state, forEach, iterableDescriptor);
    }

    private void emitTypedForRaw(MethodVisitor mv, MethodState state, TypedForRaw forRaw) {
        Scope previous = state.scope();
        state.pushScope();
        try {
            if (forRaw.initializer() != null) {
                emitTypedStatement(mv, state, forRaw.initializer());
            }
            Label startLabel = new Label();
            Label continueLabel = new Label();
            Label endLabel = new Label();
            mv.visitLabel(startLabel);
            emitBooleanJump(mv, state, forRaw.condition().node(), endLabel, false);
            state.pushLoop(new LoopLabels(endLabel, continueLabel));
            try {
                emitTypedBlock(mv, state, forRaw.body());
            } finally {
                state.popLoop();
            }
            mv.visitLabel(continueLabel);
            if (forRaw.update() != null) {
                emitAsStatement(forRaw.update().node(), mv, state);
            }
            mv.visitJumpInsn(GOTO, startLabel);
            mv.visitLabel(endLabel);
        } finally {
            state.popScope(previous);
        }
    }

    private void emitTypedArrayForEach(MethodVisitor mv, MethodState state, TypedForEach forEach, String arrayDescriptor) {
        forEach.iterable().node().emit(mv, state);
        int arraySlot = state.allocateSlot(arrayDescriptor);
        storeVariable(mv, arrayDescriptor, arraySlot);
        int indexSlot = state.allocateSlot("I");
        pushIntConstant(mv, 0);
        mv.visitVarInsn(ISTORE, indexSlot);
        int lengthSlot = state.allocateSlot("I");
        mv.visitVarInsn(ALOAD, arraySlot);
        mv.visitInsn(ARRAYLENGTH);
        mv.visitVarInsn(ISTORE, lengthSlot);

        Label startLabel = new Label();
        Label continueLabel = new Label();
        Label endLabel = new Label();
        mv.visitLabel(startLabel);
        mv.visitVarInsn(ILOAD, indexSlot);
        mv.visitVarInsn(ILOAD, lengthSlot);
        mv.visitJumpInsn(IF_ICMPGE, endLabel);

        String componentDescriptor = arrayDescriptor.substring(1);
        mv.visitVarInsn(ALOAD, arraySlot);
        mv.visitVarInsn(ILOAD, indexSlot);
        emitArrayLoad(mv, componentDescriptor);
        if (!adaptValue(mv, componentDescriptor, forEach.loopVar().descriptor())) {
            throw new UnsupportedDirectCode("Unsupported array element adaptation");
        }
        storeVariable(mv, forEach.loopVar().descriptor(), forEach.loopVar().slot());

        Scope previous = state.scope();
        state.pushScope();
        state.declare(forEach.loopVar());
        state.pushLoop(new LoopLabels(endLabel, continueLabel));
        try {
            emitTypedBlock(mv, state, forEach.body());
        } finally {
            state.popLoop();
            state.popScope(previous);
        }

        mv.visitLabel(continueLabel);
        mv.visitIincInsn(indexSlot, 1);
        mv.visitJumpInsn(GOTO, startLabel);
        mv.visitLabel(endLabel);
    }

    private void emitTypedIterableForEach(MethodVisitor mv, MethodState state, TypedForEach forEach, String iterableDescriptor) {
        forEach.iterable().node().emit(mv, state);
        int iterableSlot = state.allocateSlot(iterableDescriptor);
        storeVariable(mv, iterableDescriptor, iterableSlot);
        mv.visitVarInsn(ALOAD, iterableSlot);
        if (iterableDescriptor.startsWith("L") && loadClass(iterableDescriptor).map(Class::isInterface).orElse(false)) {
            mv.visitMethodInsn(INVOKEINTERFACE, internalName(iterableDescriptor), "iterator", "()Ljava/util/Iterator;", true);
        } else {
            mv.visitMethodInsn(INVOKEINTERFACE, "java/lang/Iterable", "iterator", "()Ljava/util/Iterator;", true);
        }
        int iteratorSlot = state.allocateSlot("Ljava/util/Iterator;");
        mv.visitVarInsn(ASTORE, iteratorSlot);

        Label startLabel = new Label();
        Label continueLabel = new Label();
        Label endLabel = new Label();
        mv.visitLabel(startLabel);
        mv.visitVarInsn(ALOAD, iteratorSlot);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", true);
        mv.visitJumpInsn(IFEQ, endLabel);

        mv.visitVarInsn(ALOAD, iteratorSlot);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;", true);
        if (!adaptValue(mv, "Ljava/lang/Object;", forEach.loopVar().descriptor())) {
            throw new UnsupportedDirectCode("Unsupported iterator element adaptation");
        }
        storeVariable(mv, forEach.loopVar().descriptor(), forEach.loopVar().slot());

        Scope previous = state.scope();
        state.pushScope();
        state.declare(forEach.loopVar());
        state.pushLoop(new LoopLabels(endLabel, continueLabel));
        try {
            emitTypedBlock(mv, state, forEach.body());
        } finally {
            state.popLoop();
            state.popScope(previous);
        }

        mv.visitLabel(continueLabel);
        mv.visitJumpInsn(GOTO, startLabel);
        mv.visitLabel(endLabel);
    }

    private void emitTypedReturn(MethodVisitor mv, MethodState state, TypedReturn returnStmt) {
        if (returnStmt.expression() == null) {
            if (!"V".equals(state.returnDescriptor())) {
                throw new UnsupportedDirectCode("Non-void method requires a return value");
            }
            mv.visitInsn(RETURN);
            return;
        }
        if (!emitConverted(returnStmt.expression().node(), state.returnDescriptor(), mv, state)) {
            throw new UnsupportedDirectCode("Unsupported return conversion");
        }
        emitReturn(mv, state.returnDescriptor());
    }

    private void emitTypedThrow(MethodVisitor mv, MethodState state, TypedThrow throwStmt) {
        if (!emitConverted(throwStmt.expression().node(), "Ljava/lang/Throwable;", mv, state)) {
            throw new UnsupportedDirectCode("throw expects Throwable");
        }
        mv.visitInsn(ATHROW);
    }

    private void emitTypedVarDecl(MethodVisitor mv, MethodState state, TypedVarDecl varDecl) {
        if (varDecl.initializer() == null) {
            state.declare(varDecl.local());
            return;
        }
        if (!emitConverted(varDecl.initializer().node(), varDecl.local().descriptor(), mv, state)) {
            throw new UnsupportedDirectCode("Unsupported local variable initializer conversion");
        }
        storeVariable(mv, varDecl.local().descriptor(), varDecl.local().slot());
        varDecl.local().markInitialized();
        state.declare(varDecl.local());
    }

    private TypedExpr typedExpr(ExprNode node) {
        return new TypedExpr(node, node.valueType());
    }

    private boolean emitBlock(MethodVisitor mv, MethodState state, Ast.BlockStmt block) {
        Scope previous = state.scope();
        state.pushScope();
        boolean terminal = false;
        for (Ast.Stmt stmt : block.statements()) {
            if (terminal) {
                break;
            }
            terminal = emitStatement(mv, state, stmt);
        }
        state.popScope(previous);
        return terminal;
    }

    private boolean emitStatement(MethodVisitor mv, MethodState state, Ast.Stmt stmt) {
        return switch (stmt) {
            case Ast.BlockStmt block -> emitBlock(mv, state, block);
            case Ast.IfStmt ifStmt -> emitIf(mv, state, ifStmt);
            case Ast.WhileStmt whileStmt -> {
                emitWhile(mv, state, whileStmt);
                yield false;
            }
            case Ast.ForEachStmt forEachStmt -> {
                emitForEach(mv, state, forEachStmt);
                yield false;
            }
            case Ast.ForRawStmt ignored -> throw new UnsupportedDirectCode("Raw for loops are not yet supported natively");
            case Ast.ReturnStmt returnStmt -> {
                emitReturnStatement(mv, state, returnStmt);
                yield true;
            }
            case Ast.ThrowStmt throwStmt -> {
                ExprNode expr = parseExpression(throwStmt.expression(), state);
                if (!emitConverted(expr, "Ljava/lang/Throwable;", mv, state)) {
                    throw new UnsupportedDirectCode("throw expects Throwable");
                }
                mv.visitInsn(ATHROW);
                yield true;
            }
            case Ast.BreakStmt ignored -> {
                LoopLabels loop = state.currentLoop();
                if (loop == null) {
                    throw new UnsupportedDirectCode("break outside loop");
                }
                mv.visitJumpInsn(GOTO, loop.breakLabel());
                yield true;
            }
            case Ast.ContinueStmt ignored -> {
                LoopLabels loop = state.currentLoop();
                if (loop == null) {
                    throw new UnsupportedDirectCode("continue outside loop");
                }
                mv.visitJumpInsn(GOTO, loop.continueLabel());
                yield true;
            }
            case Ast.VarDeclStmt varDeclStmt -> {
                emitVarDecl(mv, state, varDeclStmt);
                yield false;
            }
            case Ast.ExprStmt exprStmt -> {
                ExprNode expr = parseExpression(exprStmt.expression(), state);
                emitAsStatement(expr, mv, state);
                yield false;
            }
        };
    }

    private boolean emitIf(MethodVisitor mv, MethodState state, Ast.IfStmt ifStmt) {
        ExprNode condition = parseExpression(ifStmt.condition(), state);
        Label elseLabel = new Label();
        Label endLabel = new Label();
        emitBooleanJump(mv, state, condition, elseLabel, false);
        boolean thenTerminal = emitBlock(mv, state, ifStmt.thenBranch());
        boolean elseTerminal = false;
        if (!thenTerminal && ifStmt.elseBranch() != null) {
            mv.visitJumpInsn(GOTO, endLabel);
        }
        mv.visitLabel(elseLabel);
        if (ifStmt.elseBranch() != null) {
            elseTerminal = emitStatement(mv, state, ifStmt.elseBranch());
        }
        if (!thenTerminal || ifStmt.elseBranch() == null || !elseTerminal) {
            mv.visitLabel(endLabel);
        }
        return ifStmt.elseBranch() != null && thenTerminal && elseTerminal;
    }

    private void emitWhile(MethodVisitor mv, MethodState state, Ast.WhileStmt whileStmt) {
        Label startLabel = new Label();
        Label continueLabel = new Label();
        Label endLabel = new Label();
        mv.visitLabel(startLabel);
        mv.visitLabel(continueLabel);
        ExprNode condition = parseExpression(whileStmt.condition(), state);
        emitBooleanJump(mv, state, condition, endLabel, false);
        state.pushLoop(new LoopLabels(endLabel, continueLabel));
        emitBlock(mv, state, whileStmt.body());
        state.popLoop();
        mv.visitJumpInsn(GOTO, startLabel);
        mv.visitLabel(endLabel);
    }

    private void emitForEach(MethodVisitor mv, MethodState state, Ast.ForEachStmt forEachStmt) {
        ExprNode iterable = parseExpression(forEachStmt.iterable(), state);
        String iterableDescriptor = effectiveDescriptor(iterable.descriptor());
        if (iterableDescriptor.startsWith("[")) {
            emitArrayForEach(mv, state, iterable, iterableDescriptor, forEachStmt);
            return;
        }
        if (!implementsIterable(iterableDescriptor)) {
            throw new UnsupportedDirectCode("for-in expects an array or Iterable");
        }
        emitIterableForEach(mv, state, iterable, iterableDescriptor, forEachStmt);
    }

    private void emitArrayForEach(MethodVisitor mv, MethodState state, ExprNode iterable, String arrayDescriptor, Ast.ForEachStmt forEachStmt) {
        ExprNode normalized = iterable;
        String actualArrayDescriptor = arrayDescriptor;
        normalized.emit(mv, state);
        int arraySlot = state.allocateSlot(actualArrayDescriptor);
        storeVariable(mv, actualArrayDescriptor, arraySlot);
        int indexSlot = state.allocateSlot("I");
        pushIntConstant(mv, 0);
        mv.visitVarInsn(ISTORE, indexSlot);
        int lengthSlot = state.allocateSlot("I");
        mv.visitVarInsn(ALOAD, arraySlot);
        mv.visitInsn(ARRAYLENGTH);
        mv.visitVarInsn(ISTORE, lengthSlot);

        Label startLabel = new Label();
        Label continueLabel = new Label();
        Label endLabel = new Label();
        mv.visitLabel(startLabel);
        mv.visitVarInsn(ILOAD, indexSlot);
        mv.visitVarInsn(ILOAD, lengthSlot);
        mv.visitJumpInsn(IF_ICMPGE, endLabel);

        String componentDescriptor = actualArrayDescriptor.substring(1);
        String loopDescriptor = loopVariableDescriptor(forEachStmt, componentDescriptor, true);
        state.pushScope();
        int loopSlot = state.allocateSlot(loopDescriptor);
        LocalVar loopVar = new LocalVar(forEachStmt.variableName(), ValueType.raw(loopDescriptor), loopSlot, true, true);
        state.declare(loopVar);
        mv.visitVarInsn(ALOAD, arraySlot);
        mv.visitVarInsn(ILOAD, indexSlot);
        emitArrayLoad(mv, componentDescriptor);
        if (!adaptValue(mv, componentDescriptor, loopDescriptor)) {
            throw new UnsupportedDirectCode("Unsupported array element adaptation");
        }
        storeVariable(mv, loopDescriptor, loopSlot);

        state.pushLoop(new LoopLabels(endLabel, continueLabel));
        emitBlock(mv, state, forEachStmt.body());
        state.popLoop();
        state.popScope();

        mv.visitLabel(continueLabel);
        mv.visitIincInsn(indexSlot, 1);
        mv.visitJumpInsn(GOTO, startLabel);
        mv.visitLabel(endLabel);
    }

    private void emitIterableForEach(MethodVisitor mv, MethodState state, ExprNode iterable, String iterableDescriptor, Ast.ForEachStmt forEachStmt) {
        iterable.emit(mv, state);
        int iterableSlot = state.allocateSlot(iterableDescriptor);
        storeVariable(mv, iterableDescriptor, iterableSlot);
        mv.visitVarInsn(ALOAD, iterableSlot);
        if (iterableDescriptor.startsWith("L") && loadClass(iterableDescriptor).map(Class::isInterface).orElse(false)) {
            mv.visitMethodInsn(INVOKEINTERFACE, internalName(iterableDescriptor), "iterator", "()Ljava/util/Iterator;", true);
        } else {
            mv.visitMethodInsn(INVOKEINTERFACE, "java/lang/Iterable", "iterator", "()Ljava/util/Iterator;", true);
        }
        int iteratorSlot = state.allocateSlot("Ljava/util/Iterator;");
        mv.visitVarInsn(ASTORE, iteratorSlot);

        Label startLabel = new Label();
        Label continueLabel = new Label();
        Label endLabel = new Label();
        mv.visitLabel(startLabel);
        mv.visitVarInsn(ALOAD, iteratorSlot);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", true);
        mv.visitJumpInsn(IFEQ, endLabel);

        String elementDescriptor = loopVariableDescriptor(forEachStmt, "Ljava/lang/Object;", false);
        state.pushScope();
        int loopSlot = state.allocateSlot(elementDescriptor);
        LocalVar loopVar = new LocalVar(forEachStmt.variableName(), ValueType.raw(elementDescriptor), loopSlot, true, true);
        state.declare(loopVar);
        mv.visitVarInsn(ALOAD, iteratorSlot);
        mv.visitMethodInsn(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;", true);
        if (!adaptValue(mv, "Ljava/lang/Object;", elementDescriptor)) {
            throw new UnsupportedDirectCode("Unsupported iterator element adaptation");
        }
        storeVariable(mv, elementDescriptor, loopSlot);

        state.pushLoop(new LoopLabels(endLabel, continueLabel));
        emitBlock(mv, state, forEachStmt.body());
        state.popLoop();
        state.popScope();

        mv.visitLabel(continueLabel);
        mv.visitJumpInsn(GOTO, startLabel);
        mv.visitLabel(endLabel);
    }

    private String loopVariableDescriptor(Ast.ForEachStmt forEachStmt, String inferredDescriptor, boolean primitiveArray) {
        if (forEachStmt.declaredType() != null && !forEachStmt.declaredType().isBlank()) {
            return types.descriptor(file, forEachStmt.declaredType(), localTypeNames, false);
        }
        if (primitiveArray) {
            return inferredDescriptor;
        }
        return "Ljava/lang/Object;";
    }

    private void emitReturnStatement(MethodVisitor mv, MethodState state, Ast.ReturnStmt returnStmt) {
        if (returnStmt.expression() == null) {
            if (!"V".equals(state.returnDescriptor())) {
                throw new UnsupportedDirectCode("Non-void method requires a return value");
            }
            mv.visitInsn(RETURN);
            return;
        }
        ExprNode expr = parseExpression(returnStmt.expression(), state);
        if (!emitConverted(expr, state.returnDescriptor(), mv, state)) {
            throw new UnsupportedDirectCode("Unsupported return conversion");
        }
        emitReturn(mv, state.returnDescriptor());
    }

    private void emitVarDecl(MethodVisitor mv, MethodState state, Ast.VarDeclStmt varDeclStmt) {
        String descriptor;
        ExprNode initializer = null;
        if (varDeclStmt.initializer() != null) {
            initializer = parseExpression(varDeclStmt.initializer(), state);
        }
        if (varDeclStmt.declaredType() != null && !varDeclStmt.declaredType().isBlank()) {
            descriptor = types.descriptor(file, varDeclStmt.declaredType(), localTypeNames, false);
        } else if (initializer != null) {
            descriptor = initializer.descriptor();
            if (NULL_DESCRIPTOR.equals(descriptor)) {
                throw new UnsupportedDirectCode("Cannot infer a variable type from nil");
            }
            if (LAMBDA_DESCRIPTOR.equals(descriptor)) {
                throw new UnsupportedDirectCode("Lambda locals require an explicit target type in the direct backend");
            }
        } else {
            throw new UnsupportedDirectCode("Local variable without initializer is not yet supported natively");
        }
        int slot = state.allocateSlot(descriptor);
        LocalVar localVar = new LocalVar(varDeclStmt.name(), ValueType.raw(descriptor), slot, varDeclStmt.mutable(), initializer != null);
        state.declare(localVar);
        if (initializer != null) {
            if (!emitConverted(initializer, descriptor, mv, state)) {
                throw new UnsupportedDirectCode("Unsupported local variable initializer conversion");
            }
            storeVariable(mv, descriptor, slot);
        }
    }

    private ExprNode parseExpression(Ast.Expr expr, MethodState state) {
        List<Token> tokens = trimTokens(constants.fold(expr == null ? List.of() : expr.tokens()));
        if (tokens.isEmpty()) {
            throw new UnsupportedDirectCode("Empty expression");
        }
        for (Token token : tokens) {
            if (UNSUPPORTED_TOKENS.contains(token.text())) {
                throw new UnsupportedDirectCode("Unsupported token in direct backend: " + token.text());
            }
        }
        ExpressionParser parser = new ExpressionParser(tokens, state);
        ExprNode node = parser.parseExpression();
        if (!parser.isAtEnd()) {
            throw new UnsupportedDirectCode("Could not fully parse expression near: " + parser.peek().text());
        }
        return node;
    }

    private void emitAsStatement(ExprNode expr, MethodVisitor mv, MethodState state) {
        expr.emit(mv, state);
        popIfNeeded(mv, expr.descriptor());
    }

    private boolean emitConverted(ExprNode expr, String targetDescriptor, MethodVisitor mv, MethodState state) {
        return emitConverted(expr, ValueType.raw(targetDescriptor), mv, state);
    }

    private boolean emitConverted(ExprNode expr, ValueType targetType, MethodVisitor mv, MethodState state) {
        if (expr instanceof LambdaNode lambda) {
            return emitLambdaConversion(lambda, targetType, mv, state);
        }
        expr.emit(mv, state);
        return adaptValue(mv, expr.descriptor(), targetType.descriptor());
    }

    private boolean emitLambdaConversion(LambdaNode lambda, ValueType targetType, MethodVisitor mv, MethodState state) {
        if (lambda.bodyTokens().isEmpty()) {
            return false;
        }
        Optional<FunctionalInterfaceInfo> functional = functionalInterfaceInfo(targetType.descriptor());
        if (functional.isEmpty()) {
            return false;
        }
        FunctionalTarget target = specializeFunctionalTarget(functional.get(), targetType);
        List<String> lambdaParameterDescriptors = resolveLambdaParameterDescriptors(lambda, target.parameterTypes());
        if (lambdaParameterDescriptors == null) {
            return false;
        }
        Ast.BlockStmt blockBody = isBlockLambda(lambda) ? parseLambdaBlock(lambda.bodyTokens()) : null;
        List<LocalCapture> captures = captureLocalsForLambda(state, lambda, blockBody);
        LambdaImplementation implementation = registerLambdaImplementation(state, lambda, functional.get(), lambdaParameterDescriptors, captures, blockBody);
        if (!implementation.staticMethod()) {
            mv.visitVarInsn(ALOAD, 0);
        }
        for (LocalCapture capture : captures) {
            loadVariable(mv, capture.descriptor(), capture.slot());
        }
        String invokedDescriptor = lambdaInvokedDescriptor(targetType.descriptor(), state, implementation);
        int handleTag = implementation.staticMethod() ? H_INVOKESTATIC : H_INVOKESPECIAL;
        Handle implHandle = new Handle(handleTag, implementation.ownerInternalName(), implementation.methodName(), implementation.implementationDescriptor(), implementation.interfaceOwner());
        mv.visitInvokeDynamicInsn(
                functional.get().samMethodName(),
                invokedDescriptor,
                LAMBDA_METAFACTORY,
                Type.getMethodType(functional.get().samDescriptor()),
                implHandle,
                Type.getMethodType(methodDescriptor(lambdaParameterDescriptors, functional.get().samReturnDescriptor())));
        return true;
    }

    private String lambdaInvokedDescriptor(String targetDescriptor, MethodState state, LambdaImplementation implementation) {
        List<String> captures = new ArrayList<>();
        if (!implementation.staticMethod()) {
            captures.add(state.owner().descriptor());
        }
        for (LocalCapture capture : implementation.captures()) {
            captures.add(capture.descriptor());
        }
        return methodDescriptor(captures, targetDescriptor);
    }

    private LambdaImplementation registerLambdaImplementation(MethodState state,
                                                              LambdaNode lambda,
                                                              FunctionalInterfaceInfo target,
                                                              List<String> lambdaParameterDescriptors,
                                                              List<LocalCapture> captures,
                                                              Ast.BlockStmt blockBody) {
        String ownerSimpleName = state.owner().simpleName();
        int index = lambdaCounters.compute(ownerSimpleName, (key, value) -> value == null ? 1 : value + 1) - 1;
        String methodName = "jl$lambda$" + index;
        LambdaImplementation implementation = new LambdaImplementation(
                ownerSimpleName,
                state.owner().internalName(),
                state.staticContext(),
                state.owner().interfaceLike(),
                methodName,
                List.copyOf(captures),
                List.copyOf(lambda.parameters()),
                List.copyOf(lambdaParameterDescriptors),
                target.samReturnDescriptor(),
                List.copyOf(lambda.bodyTokens()),
                blockBody);
        pendingLambdaMethods.computeIfAbsent(ownerSimpleName, key -> new ArrayList<>()).add(implementation);
        return implementation;
    }

    private List<LocalCapture> captureLocalsForLambda(MethodState state, LambdaNode lambda, Ast.BlockStmt blockBody) {
        Set<String> referencedNames = blockBody == null
                ? collectExpressionLambdaReferences(lambda)
                : collectBlockLambdaReferences(blockBody, lambda.parameters());
        for (LambdaParam parameter : lambda.parameters()) {
            referencedNames.remove(parameter.name());
        }
        List<LocalCapture> captures = new ArrayList<>();
        for (LocalVar local : state.visibleLocals()) {
            if (referencedNames.contains(local.name())) {
                captures.add(new LocalCapture(local.name(), local.descriptor(), local.slot()));
            }
        }
        return captures;
    }

    private boolean isBlockLambda(LambdaNode lambda) {
        return !lambda.bodyTokens().isEmpty() && "{".equals(lambda.bodyTokens().get(0).text());
    }

    private Set<String> collectExpressionLambdaReferences(LambdaNode lambda) {
        Set<String> referencedNames = new LinkedHashSet<>();
        for (Token token : lambda.bodyTokens()) {
            if (token.type() == Token.TokenType.IDENTIFIER) {
                referencedNames.add(token.text());
            }
        }
        return referencedNames;
    }

    private Set<String> collectBlockLambdaReferences(Ast.BlockStmt blockBody, List<LambdaParam> parameters) {
        Set<String> initialScope = new LinkedHashSet<>();
        for (LambdaParam parameter : parameters) {
            initialScope.add(parameter.name());
        }
        Set<String> references = new LinkedHashSet<>();
        collectBlockLambdaReferences(blockBody, new ArrayDeque<>(List.of(initialScope)), references);
        return references;
    }

    private void collectBlockLambdaReferences(Ast.BlockStmt block, Deque<Set<String>> scopes, Set<String> references) {
        scopes.push(new LinkedHashSet<>());
        try {
            for (Ast.Stmt stmt : block.statements()) {
                collectBlockLambdaReferences(stmt, scopes, references);
            }
        } finally {
            scopes.pop();
        }
    }

    private void collectBlockLambdaReferences(Ast.Stmt stmt, Deque<Set<String>> scopes, Set<String> references) {
        switch (stmt) {
            case Ast.BlockStmt block -> collectBlockLambdaReferences(block, scopes, references);
            case Ast.IfStmt ifStmt -> {
                collectExpressionIdentifiers(ifStmt.condition(), scopes, references);
                collectBlockLambdaReferences(ifStmt.thenBranch(), scopes, references);
                if (ifStmt.elseBranch() != null) {
                    collectBlockLambdaReferences(ifStmt.elseBranch(), scopes, references);
                }
            }
            case Ast.WhileStmt whileStmt -> {
                collectExpressionIdentifiers(whileStmt.condition(), scopes, references);
                collectBlockLambdaReferences(whileStmt.body(), scopes, references);
            }
            case Ast.ForEachStmt forEachStmt -> {
                collectExpressionIdentifiers(forEachStmt.iterable(), scopes, references);
                scopes.push(new LinkedHashSet<>());
                try {
                    scopes.peek().add(forEachStmt.variableName());
                    collectBlockLambdaReferences(forEachStmt.body(), scopes, references);
                } finally {
                    scopes.pop();
                }
            }
            case Ast.ForRawStmt forRawStmt -> {
                Ast.Expr headerExpr = new Ast.Expr(Tokenizer.tokenize(forRawStmt.rawHeader()));
                collectExpressionIdentifiers(headerExpr, scopes, references);
                collectBlockLambdaReferences(forRawStmt.body(), scopes, references);
            }
            case Ast.ReturnStmt returnStmt -> collectExpressionIdentifiers(returnStmt.expression(), scopes, references);
            case Ast.ThrowStmt throwStmt -> collectExpressionIdentifiers(throwStmt.expression(), scopes, references);
            case Ast.VarDeclStmt varDeclStmt -> {
                collectExpressionIdentifiers(varDeclStmt.initializer(), scopes, references);
                scopes.peek().add(varDeclStmt.name());
            }
            case Ast.ExprStmt exprStmt -> collectExpressionIdentifiers(exprStmt.expression(), scopes, references);
            case Ast.BreakStmt ignored -> {
            }
            case Ast.ContinueStmt ignored -> {
            }
        }
    }

    private void collectExpressionIdentifiers(Ast.Expr expression, Deque<Set<String>> scopes, Set<String> references) {
        if (expression == null) {
            return;
        }
        for (Token token : expression.tokens()) {
            if (token.type() != Token.TokenType.IDENTIFIER) {
                continue;
            }
            if (!isDeclaredInScopes(scopes, token.text())) {
                references.add(token.text());
            }
        }
    }

    private boolean isDeclaredInScopes(Deque<Set<String>> scopes, String name) {
        for (Set<String> scope : scopes) {
            if (scope.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private Ast.BlockStmt parseLambdaBlock(List<Token> bodyTokens) {
        StringBuilder source = new StringBuilder();
        source.append("/**\n")
                .append(" * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.\n")
                .append(" */\n")
                .append("object __JayLambdaTmp {\n")
                .append("    fn __lambda(): void ")
                .append(renderTokensAsSource(bodyTokens))
                .append("\n}\n");
        Ast.SourceFile synthetic = Parser.parse("__JayLambdaTmp.jl", source.toString());
        for (Ast.TopLevelType type : synthetic.topLevelTypes()) {
            if (!(type instanceof Ast.ObjectDecl objectDecl)) {
                continue;
            }
            for (Ast.Member member : objectDecl.members()) {
                if (member instanceof Ast.MethodDecl method && method.name().equals("__lambda") && method.body() instanceof Ast.BlockBody blockBody) {
                    return blockBody.block();
                }
            }
        }
        throw new UnsupportedDirectCode("Could not parse lambda block body");
    }

    private String renderTokensAsSource(List<Token> tokens) {
        StringBuilder builder = new StringBuilder();
        for (Token token : tokens) {
            if (token.type() == Token.TokenType.EOF) {
                continue;
            }
            if (token.type() == Token.TokenType.NEWLINE) {
                builder.append('\n');
            } else {
                builder.append(token.text()).append(' ');
            }
        }
        return builder.toString();
    }

    private List<String> resolveLambdaParameterDescriptors(LambdaNode lambda, FunctionalInterfaceInfo target) {
        List<ValueType> parameterTypes = target.parameterDescriptors().stream().map(ValueType::raw).toList();
        return resolveLambdaParameterDescriptors(lambda, parameterTypes);
    }

    private List<String> resolveLambdaParameterDescriptors(LambdaNode lambda, List<ValueType> targetParameterTypes) {
        if (lambda.parameters().size() != targetParameterTypes.size()) {
            return null;
        }
        List<String> descriptors = new ArrayList<>();
        for (int i = 0; i < lambda.parameters().size(); i++) {
            LambdaParam parameter = lambda.parameters().get(i);
            String expected = targetParameterTypes.get(i).descriptor();
            String descriptor;
            if (parameter.explicitType() == null || parameter.explicitType().isBlank()) {
                descriptor = expected;
            } else {
                descriptor = types.descriptor(file, parameter.explicitType(), localTypeNames, false);
                if (!lambdaParameterCompatible(expected, descriptor)) {
                    return null;
                }
            }
            descriptors.add(descriptor);
        }
        return descriptors;
    }

    private boolean lambdaParameterCompatible(String samParameterDescriptor, String implementationParameterDescriptor) {
        String sam = effectiveDescriptor(samParameterDescriptor);
        String implementation = effectiveDescriptor(implementationParameterDescriptor);
        if (sam.equals(implementation)) {
            return true;
        }
        if (isReferenceDescriptor(sam) && isReferenceDescriptor(implementation)) {
            return true;
        }
        String samUnboxed = unboxedDescriptor(sam);
        String implementationUnboxed = unboxedDescriptor(implementation);
        if (samUnboxed.equals(implementationUnboxed)) {
            return true;
        }
        if (isPrimitiveDescriptor(samUnboxed) && isPrimitiveDescriptor(implementationUnboxed) && canWiden(samUnboxed, implementationUnboxed)) {
            return true;
        }
        if (isReferenceDescriptor(sam) && isPrimitiveDescriptor(implementationUnboxed)) {
            String boxed = boxedDescriptor(implementationUnboxed);
            return sam.equals("Ljava/lang/Object;") || boxed.equals(sam) || isReferenceAssignable(boxed, sam);
        }
        if (isPrimitiveDescriptor(samUnboxed) && isReferenceDescriptor(implementation)) {
            return boxedDescriptor(samUnboxed).equals(implementation);
        }
        return false;
    }

    private void emitLambdaImplementation(ClassWriter writer, LambdaImplementation implementation) {
        int access = ACC_PRIVATE | ACC_SYNTHETIC | (implementation.staticMethod() ? ACC_STATIC : 0);
        MethodVisitor mv = writer.visitMethod(access, implementation.methodName(), implementation.implementationDescriptor(), null, null);
        mv.visitCode();
        OwnerInfo owner = sourceModel.requireOwner(implementation.ownerSimpleName());
        MethodState lambdaState = MethodState.forLambda(this, owner, implementation.staticMethod(), implementation.samReturnDescriptor(), implementation.captures(), implementation.parameters(), implementation.parameterDescriptors().stream().map(ValueType::raw).toList());
        if (implementation.blockBody() != null) {
            boolean terminal = emitTypedBlockBody(mv, lambdaState, implementation.blockBody());
            if (!terminal) {
                if ("V".equals(implementation.samReturnDescriptor())) {
                    mv.visitInsn(RETURN);
                } else {
                    throw new UnsupportedDirectCode("Non-void block lambda requires an explicit return");
                }
            }
        } else {
            ExprNode body = parseExpression(new Ast.Expr(implementation.bodyTokens()), lambdaState);
            if ("V".equals(implementation.samReturnDescriptor())) {
                emitAsStatement(body, mv, lambdaState);
                mv.visitInsn(RETURN);
            } else {
                if (!emitConverted(body, implementation.samReturnDescriptor(), mv, lambdaState)) {
                    throw new UnsupportedDirectCode("Unsupported lambda return conversion");
                }
                emitReturn(mv, implementation.samReturnDescriptor());
            }
        }
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private Optional<FunctionalInterfaceInfo> functionalInterfaceInfo(String descriptor) {
        String key = effectiveDescriptor(descriptor);
        Optional<FunctionalInterfaceInfo> cached = functionalInterfaceCache.get(key);
        if (cached != null) {
            return cached;
        }
        Optional<FunctionalInterfaceInfo> resolved = resolveFunctionalInterfaceInfo(key);
        functionalInterfaceCache.put(key, resolved);
        return resolved;
    }

    private Optional<FunctionalInterfaceInfo> resolveFunctionalInterfaceInfo(String descriptor) {
        OwnerInfo localOwner = ownerByDescriptor(descriptor);
        if (localOwner != null && localOwner.interfaceLike()) {
            List<MethodInfo> abstractMethods = localFunctionalMethods(localOwner);
            if (abstractMethods.size() == 1) {
                MethodInfo method = abstractMethods.get(0);
                return Optional.of(new FunctionalInterfaceInfo(descriptor, method.ownerInternalName(), method.name(), method.parameterDescriptors(), method.returnDescriptor()));
            }
        }
        Class<?> cls = loadClass(descriptor).orElse(null);
        if (cls == null || !cls.isInterface()) {
            return Optional.empty();
        }
        Map<String, Method> abstractMethods = new LinkedHashMap<>();
        for (Method method : cls.getMethods()) {
            int modifiers = method.getModifiers();
            if (!Modifier.isAbstract(modifiers) || Modifier.isStatic(modifiers) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            if (method.getDeclaringClass() == Object.class) {
                continue;
            }
            abstractMethods.putIfAbsent(reflectionMethodKey(method), method);
        }
        if (abstractMethods.size() != 1) {
            return Optional.empty();
        }
        Method method = abstractMethods.values().iterator().next();
        List<String> parameterDescriptors = Arrays.stream(method.getParameterTypes()).map(this::descriptorOf).toList();
        return Optional.of(new FunctionalInterfaceInfo(descriptor, internalName(cls), method.getName(), parameterDescriptors, descriptorOf(method.getReturnType())));
    }

    private List<MethodInfo> localFunctionalMethods(OwnerInfo owner) {
        for (Ast.TopLevelType type : file.topLevelTypes()) {
            if (type instanceof Ast.InterfaceDecl decl && decl.name().equals(owner.simpleName())) {
                List<MethodInfo> methods = new ArrayList<>();
                for (Ast.Member member : decl.members()) {
                    if (member instanceof Ast.MethodDecl method) {
                        boolean staticMethod = method.modifiers().contains("static") || method.modifiers().contains("private");
                        if (!staticMethod && method.body() instanceof Ast.EmptyBody) {
                            methods.add(OwnerInfo.methodInfo(file, owner.internalName(), method, localTypeNames, types, false, true));
                        }
                    }
                }
                return methods;
            }
        }
        List<MethodInfo> flattened = new ArrayList<>();
        for (List<MethodInfo> methods : owner.instanceMethods().values()) {
            flattened.addAll(methods);
        }
        return flattened;
    }

    private String reflectionMethodKey(Method method) {
        StringBuilder builder = new StringBuilder(method.getName()).append('(');
        for (Class<?> parameterType : method.getParameterTypes()) {
            builder.append(descriptorOf(parameterType));
        }
        builder.append(')').append(descriptorOf(method.getReturnType()));
        return builder.toString();
    }

    private static String methodDescriptor(List<String> parameterDescriptors, String returnDescriptor) {
        StringBuilder builder = new StringBuilder();
        builder.append('(');
        for (String parameter : parameterDescriptors) {
            builder.append(parameter);
        }
        builder.append(')').append(returnDescriptor);
        return builder.toString();
    }

    private void emitBooleanJump(MethodVisitor mv, MethodState state, ExprNode expr, Label target, boolean jumpIfTrue) {
        String descriptor = booleanDescriptor(expr.descriptor());
        if (!"Z".equals(descriptor) && !canRuntimeUnboxReference(expr.descriptor(), "Z")) {
            throw new UnsupportedDirectCode("Condition must be boolean");
        }
        expr.emit(mv, state);
        if (isReferenceDescriptor(expr.descriptor())) {
            unboxToPrimitive(mv, expr.descriptor(), "Z");
        }
        mv.visitJumpInsn(jumpIfTrue ? IFNE : IFEQ, target);
    }

    private List<Token> trimTokens(List<Token> tokens) {
        List<Token> result = new ArrayList<>();
        int braceDepth = 0;
        for (Token token : tokens) {
            if (token.type() == Token.TokenType.EOF) {
                continue;
            }
            if (token.type() == Token.TokenType.NEWLINE) {
                if (braceDepth > 0) {
                    result.add(token);
                }
                continue;
            }
            result.add(token);
            if ("{".equals(token.text())) {
                braceDepth++;
            } else if ("}".equals(token.text())) {
                braceDepth = Math.max(0, braceDepth - 1);
            }
        }
        return result;
    }

    private String joinTokenTexts(List<Token> tokens) {
        StringBuilder builder = new StringBuilder();
        for (Token token : tokens) {
            builder.append(token.text());
        }
        return builder.toString();
    }

    private static Map<String, List<BuiltinMethod>> builtins() {
        Map<String, List<BuiltinMethod>> values = new HashMap<>();
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/Jay", "println", List.of("Ljava/lang/Object;"), "V"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/Jay", "print", List.of("Ljava/lang/Object;"), "V"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/Jay", "range", List.of("I", "I"), "Ljaylang/lang/Seq;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "sleep", List.of("J"), "V"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "spawn", List.of("Ljava/lang/Runnable;"), "Ljava/lang/Thread;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "spawn", List.of("Ljava/lang/String;", "Ljava/lang/Runnable;"), "Ljava/lang/Thread;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "spawnVirtual", List.of("Ljava/lang/Runnable;"), "Ljava/lang/Thread;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "fixedPool", List.of("I"), "Ljava/util/concurrent/ExecutorService;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "cachedPool", List.of(), "Ljava/util/concurrent/ExecutorService;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "singlePool", List.of(), "Ljava/util/concurrent/ExecutorService;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "virtualPool", List.of(), "Ljava/util/concurrent/ExecutorService;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "scheduledPool", List.of("I"), "Ljava/util/concurrent/ScheduledExecutorService;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "async", List.of("Ljava/util/function/Supplier;"), "Ljava/util/concurrent/CompletableFuture;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "async", List.of("Ljava/lang/Runnable;"), "Ljava/util/concurrent/CompletableFuture;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "async", List.of("Ljava/util/concurrent/Executor;", "Ljava/util/function/Supplier;"), "Ljava/util/concurrent/CompletableFuture;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "async", List.of("Ljava/util/concurrent/Executor;", "Ljava/lang/Runnable;"), "Ljava/util/concurrent/CompletableFuture;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "await", List.of("Ljava/util/concurrent/Future;"), "Ljava/lang/Object;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "join", List.of("Ljava/util/concurrent/CompletableFuture;"), "Ljava/lang/Object;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "lock", List.of("Ljava/util/concurrent/locks/Lock;", "Ljava/lang/Runnable;"), "V"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayThreads", "lock", List.of("Ljava/util/concurrent/locks/Lock;", "Ljava/util/function/Supplier;"), "Ljava/lang/Object;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "concurrentMap", List.of(), "Ljava/util/concurrent/ConcurrentMap;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "concurrentSet", List.of(), "Ljava/util/Set;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "copyOnWriteList", List.of(), "Ljava/util/concurrent/CopyOnWriteArrayList;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "queue", List.of(), "Ljava/util/Queue;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "deque", List.of(), "Ljava/util/Deque;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "blockingQueue", List.of(), "Ljava/util/concurrent/BlockingQueue;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "atomicInt", List.of("I"), "Ljava/util/concurrent/atomic/AtomicInteger;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "atomicLong", List.of("J"), "Ljava/util/concurrent/atomic/AtomicLong;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "atomicBool", List.of("Z"), "Ljava/util/concurrent/atomic/AtomicBoolean;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "atomicRef", List.of("Ljava/lang/Object;"), "Ljava/util/concurrent/atomic/AtomicReference;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "reentrantLock", List.of(), "Ljava/util/concurrent/locks/ReentrantLock;"));
        addBuiltin(values, BuiltinMethod.fixed("jaylang/lang/JayConcurrent", "readWriteLock", List.of(), "Ljava/util/concurrent/locks/ReentrantReadWriteLock;"));
        addBuiltin(values, BuiltinMethod.varargs("jaylang/lang/Jay", "list", "Ljava/util/List;"));
        addBuiltin(values, BuiltinMethod.varargs("jaylang/lang/Jay", "mutableList", "Ljava/util/List;"));
        addBuiltin(values, BuiltinMethod.varargs("jaylang/lang/Jay", "set", "Ljava/util/Set;"));
        addBuiltin(values, "seq", BuiltinMethod.varargs("jaylang/lang/Seq", "of", "Ljaylang/lang/Seq;"));
        return values;
    }

    private static void addBuiltin(Map<String, List<BuiltinMethod>> values, BuiltinMethod builtin) {
        addBuiltin(values, builtin.name(), builtin);
    }

    private static void addBuiltin(Map<String, List<BuiltinMethod>> values, String alias, BuiltinMethod builtin) {
        values.computeIfAbsent(alias, ignored -> new ArrayList<>()).add(builtin);
    }

    private final class ExpressionParser {
        private final List<Token> tokens;
        private final MethodState state;
        private int current;

        ExpressionParser(List<Token> tokens, MethodState state) {
            this.tokens = tokens;
            this.state = state;
        }

        ExprNode parseExpression() {
            return parseLambda();
        }

        private ExprNode parseLambda() {
            int start = current;
            List<LambdaParam> parameters = tryParseLambdaParameters();
            if (parameters != null && match("->")) {
                List<Token> bodyTokens = sliceLambdaBodyTokens();
                if (bodyTokens.isEmpty()) {
                    throw new UnsupportedDirectCode("Lambda body is empty");
                }
                return new LambdaNode(parameters, bodyTokens);
            }
            current = start;
            return parseAssignment();
        }

        private ExprNode parseAssignment() {
            ExprNode left = parseLogicalOr();
            if (match("=", "+=", "-=", "*=", "/=", "%=")) {
                String operator = previous().text();
                if (!(left instanceof AssignableNode assignable)) {
                    throw new UnsupportedDirectCode("Left-hand side is not assignable");
                }
                ExprNode right = parseLambda();
                if ("=".equals(operator)) {
                    return new AssignmentNode(assignable, right);
                }
                return new CompoundAssignmentNode(assignable, operator.substring(0, 1), right);
            }
            return left;
        }

        private List<LambdaParam> tryParseLambdaParameters() {
            if (isAtEnd()) {
                return null;
            }
            if (peek().type() == Token.TokenType.IDENTIFIER && current + 1 < tokens.size() && tokens.get(current + 1).text().equals("->")) {
                Token parameter = advance();
                return List.of(new LambdaParam(parameter.text(), null));
            }
            if (!check("(")) {
                return null;
            }
            int start = current;
            advance();
            List<LambdaParam> parameters = new ArrayList<>();
            if (match(")")) {
                return parameters;
            }
            while (!isAtEnd()) {
                if (peek().type() != Token.TokenType.IDENTIFIER) {
                    current = start;
                    return null;
                }
                String name = advance().text();
                String explicitType = null;
                if (match(":")) {
                    explicitType = parseLambdaParameterType();
                    if (explicitType == null || explicitType.isBlank()) {
                        current = start;
                        return null;
                    }
                }
                parameters.add(new LambdaParam(name, explicitType));
                if (match(",")) {
                    continue;
                }
                if (match(")")) {
                    return parameters;
                }
                current = start;
                return null;
            }
            current = start;
            return null;
        }

        private String parseLambdaParameterType() {
            List<Token> parameterType = new ArrayList<>();
            int angleDepth = 0;
            int bracketDepth = 0;
            while (!isAtEnd()) {
                Token token = peek();
                if (angleDepth == 0 && bracketDepth == 0 && (token.text().equals(",") || token.text().equals(")"))) {
                    break;
                }
                if (token.text().equals("<")) {
                    angleDepth++;
                } else if (token.text().equals(">")) {
                    angleDepth = Math.max(0, angleDepth - 1);
                } else if (token.text().equals("[")) {
                    bracketDepth++;
                } else if (token.text().equals("]")) {
                    bracketDepth--;
                }
                parameterType.add(advance());
            }
            if (parameterType.isEmpty()) {
                return null;
            }
            return joinTokenTexts(parameterType);
        }

        private List<Token> sliceLambdaBodyTokens() {
            List<Token> body = new ArrayList<>();
            int parens = 0;
            int brackets = 0;
            int braces = 0;
            while (!isAtEnd()) {
                Token token = peek();
                if (parens == 0 && brackets == 0 && braces == 0 && (token.text().equals(",") || token.text().equals(")") || token.text().equals("]") || token.text().equals("}"))) {
                    break;
                }
                if (token.text().equals("(")) {
                    parens++;
                } else if (token.text().equals(")")) {
                    parens--;
                } else if (token.text().equals("[")) {
                    brackets++;
                } else if (token.text().equals("]")) {
                    brackets--;
                } else if (token.text().equals("{")) {
                    braces++;
                } else if (token.text().equals("}")) {
                    braces--;
                }
                body.add(advance());
            }
            return body;
        }

        private ExprNode parseLogicalOr() {
            ExprNode expr = parseLogicalAnd();
            while (match("||") || match("or")) {
                ExprNode right = parseLogicalAnd();
                expr = new LogicalNode("or", expr, right);
            }
            return expr;
        }

        private ExprNode parseLogicalAnd() {
            ExprNode expr = parseEquality();
            while (match("&&") || match("and")) {
                ExprNode right = parseEquality();
                expr = new LogicalNode("and", expr, right);
            }
            return expr;
        }

        private ExprNode parseEquality() {
            ExprNode expr = parseComparison();
            while (match("==", "!=")) {
                String operator = previous().text();
                ExprNode right = parseComparison();
                expr = new ComparisonNode(operator, expr, right);
            }
            return expr;
        }

        private ExprNode parseComparison() {
            ExprNode expr = parseAdditive();
            while (match("<", ">", "<=", ">=", "is")) {
                String operator = previous().text();
                if (operator.equals("is")) {
                    ExprNode typeExpr = parsePrimary();
                    if (!(typeExpr instanceof TypeRefNode typeRef)) {
                        throw new UnsupportedDirectCode("is expects a type on the right-hand side");
                    }
                    expr = new InstanceOfNode(expr, typeRef.type());
                } else {
                    ExprNode right = parseAdditive();
                    expr = new ComparisonNode(operator, expr, right);
                }
            }
            return expr;
        }

        private ExprNode parseAdditive() {
            ExprNode expr = parseMultiplicative();
            while (match("+", "-")) {
                String operator = previous().text();
                ExprNode right = parseMultiplicative();
                if (operator.equals("+") && (isStringLike(expr.descriptor()) || isStringLike(right.descriptor()))) {
                    expr = new StringConcatNode(List.of(expr, right));
                } else {
                    expr = new ArithmeticNode(operator, expr, right);
                }
            }
            return expr;
        }

        private ExprNode parseMultiplicative() {
            ExprNode expr = parseUnary();
            while (match("*", "/", "%")) {
                String operator = previous().text();
                ExprNode right = parseUnary();
                expr = new ArithmeticNode(operator, expr, right);
            }
            return expr;
        }

        private ExprNode parseUnary() {
            if (match("!", "not", "+", "-")) {
                String operator = previous().text();
                return new UnaryNode(operator, parseUnary());
            }
            return parsePostfix();
        }

        private ExprNode parsePostfix() {
            ExprNode expr = parsePrimary();
            while (true) {
                if (match(".")) {
                    Token name = expectIdentifier("Expected member name after .");
                    if (match("(")) {
                        List<ExprNode> args = parseArguments();
                        expr = resolveMemberCall(expr, name.text(), args);
                    } else {
                        expr = resolveMemberAccess(expr, name.text());
                    }
                    continue;
                }
                if (match("[")) {
                    ExprNode index = parseExpression();
                    expect("]", "Expected ] after index expression");
                    expr = resolveIndex(expr, index);
                    continue;
                }
                break;
            }
            return expr;
        }

        private ExprNode parsePrimary() {
            if (match("(")) {
                ExprNode expr = parseExpression();
                expect(")", "Expected ) after expression");
                return expr;
            }
            Token token = advance();
            return switch (token.type()) {
                case NUMBER -> numberNode(token);
                case STRING -> stringNode(token);
                case CHARACTER -> charNode(token);
                case IDENTIFIER -> identifierNode(token);
                default -> throw new UnsupportedDirectCode("Unsupported token in expression: " + token.text());
            };
        }

        private ExprNode numberNode(Token token) {
            ConstantValue value = constants.tryEvaluate(List.of(token)).orElseThrow(() -> new UnsupportedDirectCode("Unsupported number literal"));
            return new ConstantNode(value, constantDescriptor(value));
        }

        private ExprNode stringNode(Token token) {
            if (!token.text().contains("${")) {
                ConstantValue value = constants.tryEvaluate(List.of(token)).orElseThrow(() -> new UnsupportedDirectCode("Unsupported string literal"));
                return new ConstantNode(value, "Ljava/lang/String;");
            }
            return interpolationNode(token, state);
        }

        private ExprNode charNode(Token token) {
            ConstantValue value = constants.tryEvaluate(List.of(token)).orElseThrow(() -> new UnsupportedDirectCode("Unsupported char literal"));
            return new ConstantNode(value, "C");
        }

        private ExprNode identifierNode(Token token) {
            String text = token.text();
            if (text.equals("this")) {
                if (state.staticContext()) {
                    throw new UnsupportedDirectCode("this is not available in a static context");
                }
                return new ThisNode(state.owner().descriptor());
            }
            Optional<ConstantValue> constant = constants.tryEvaluate(List.of(token));
            if (constant.isPresent()) {
                ConstantValue value = constant.get();
                return switch (value.kind()) {
                    case BOOLEAN -> new ConstantNode(value, "Z");
                    case NULL -> new ConstantNode(value, NULL_DESCRIPTOR);
                    default -> resolveIdentifier(token);
                };
            }
            if (check("(")) {
                match("(");
                List<ExprNode> args = parseArguments();
                return resolveUnqualifiedCall(text, args);
            }
            return resolveIdentifier(token);
        }

        private ExprNode resolveIdentifier(Token token) {
            String text = token.text();
            LocalVar local = state.lookup(text);
            if (local != null) {
                return new LocalNode(local);
            }
            FieldInfo instanceField = !state.staticContext() ? state.owner().instanceFields().get(text) : null;
            if (instanceField != null) {
                return new FieldAccessNode(new ThisNode(state.owner().descriptor()), state.owner().internalName(), instanceField.name(), instanceField.descriptor(), instanceField.valueType(), false, instanceField.mutable());
            }
            FieldInfo staticField = state.owner().staticFields().get(text);
            if (staticField != null) {
                return new StaticFieldNode(staticField.ownerInternalName(), staticField.name(), staticField.descriptor(), staticField.valueType(), staticField.mutable());
            }
            OwnerInfo moduleOwner = sourceModel.moduleOwner();
            if (moduleOwner != null && !moduleOwner.simpleName().equals(state.owner().simpleName())) {
                FieldInfo moduleField = moduleOwner.staticFields().get(text);
                if (moduleField != null && isAccessible(moduleField.accessLevel(), moduleField.ownerInternalName(), state)) {
                    return new StaticFieldNode(moduleField.ownerInternalName(), moduleField.name(), moduleField.descriptor(), moduleField.valueType(), moduleField.mutable());
                }
            }
            return new TypeRefNode(resolveType(text));
        }

        private ExprNode resolveUnqualifiedCall(String name, List<ExprNode> args) {
            List<BuiltinMethod> builtinCandidates = BUILTINS.get(name);
            if (builtinCandidates != null) {
                BuiltinMethod builtin = selectBestBuiltin(builtinCandidates, args, state);
                if (builtin != null) {
                    ValueType builtinType = switch (name) {
                        case "seq", "list", "mutableList", "set", "range" -> builtinReturnType(name, args);
                        default -> ValueType.raw(builtin.returnDescriptor());
                    };
                    return builtin.toCall(args, builtinType);
                }
            }
            List<MethodInfo> ownerInstance = !state.staticContext() ? state.owner().instanceMethods().getOrDefault(name, List.of()) : List.of();
            if (!ownerInstance.isEmpty()) {
                MethodInfo method = selectBestMethod(ownerInstance, args, state);
                if (method != null) {
                    ExprNode receiver = new ThisNode(state.owner().descriptor());
                    MethodCallShape shape = specializeInstanceCall(receiver, method, args, state);
                    return new InstanceCallNode(receiver, method, args, shape.returnType(), shape.parameterTypes());
                }
            }
            List<MethodInfo> ownerStatic = state.owner().staticMethods().getOrDefault(name, List.of());
            if (!ownerStatic.isEmpty()) {
                MethodInfo method = selectBestMethod(ownerStatic, args, state);
                if (method != null) {
                    MethodCallShape shape = specializeStaticCall(method, args, state);
                    return new StaticCallNode(method, args, shape.returnType(), shape.parameterTypes());
                }
            }
            OwnerInfo moduleOwner = sourceModel.moduleOwner();
            if (moduleOwner != null) {
                List<MethodInfo> moduleMethods = moduleOwner.staticMethods().getOrDefault(name, List.of());
                if (!moduleMethods.isEmpty()) {
                    MethodInfo method = selectBestMethod(moduleMethods, args, state);
                    if (method != null) {
                        MethodCallShape shape = specializeStaticCall(method, args, state);
                        return new StaticCallNode(method, args, shape.returnType(), shape.parameterTypes());
                    }
                }
            }
            ResolvedType type = resolveType(name);
            ConstructorInfo constructor = selectBestConstructor(type, args, state);
            if (constructor != null) {
                return new ConstructorCallNode(type, constructor, args);
            }
            throw new UnsupportedDirectCode("Could not resolve call: " + name);
        }

        private ExprNode resolveMemberAccess(ExprNode target, String name) {
            if (target instanceof TypeRefNode typeRef) {
                FieldInfo field = resolveStaticField(typeRef.type(), name, state);
                if (field == null) {
                    throw new UnsupportedDirectCode("Could not resolve static field: " + typeRef.type().displayName() + "." + name);
                }
                return new StaticFieldNode(field.ownerInternalName(), field.name(), field.descriptor(), field.valueType(), field.mutable());
            }
            if (effectiveDescriptor(target.descriptor()).startsWith("[") && name.equals("length")) {
                return new ArrayLengthNode(target);
            }
            FieldInfo field = resolveInstanceField(target.descriptor(), name, state);
            if (field != null) {
                return new FieldAccessNode(target, field.ownerInternalName(), field.name(), field.descriptor(), field.valueType(), false, field.mutable());
            }
            MethodInfo method = resolveInstanceMethod(target.descriptor(), name, List.of(), state);
            if (method != null && method.parameterDescriptors().isEmpty()) {
                MethodCallShape shape = specializeInstanceCall(target, method, List.of(), state);
                return new InstanceCallNode(target, method, List.of(), shape.returnType(), shape.parameterTypes());
            }
            throw new UnsupportedDirectCode("Could not resolve field: " + name + " on " + target.descriptor());
        }

        private ExprNode resolveMemberCall(ExprNode target, String name, List<ExprNode> args) {
            if (target instanceof TypeRefNode typeRef) {
                ExprNode factory = resolveStaticFactoryCall(typeRef.type(), name, args);
                if (factory != null) {
                    return factory;
                }
                MethodInfo method = resolveStaticMethod(typeRef.type(), name, args, state);
                if (method == null) {
                    throw new UnsupportedDirectCode("Could not resolve static method: " + typeRef.type().displayName() + "." + name);
                }
                MethodCallShape shape = specializeStaticCall(method, args, state);
                return new StaticCallNode(method, args, shape.returnType(), shape.parameterTypes());
            }
            MethodInfo method = resolveInstanceMethod(target.descriptor(), name, args, state);
            if (method == null) {
                throw new UnsupportedDirectCode("Could not resolve method: " + name + " on " + target.descriptor());
            }
            List<ExprNode> specializedArgs = specializeMemberCallArgs(target, method, args);
            MethodCallShape shape = specializeInstanceCall(target, method, specializedArgs, state);
            return new InstanceCallNode(target, method, specializedArgs, shape.returnType(), shape.parameterTypes());
        }

        private List<ExprNode> specializeMemberCallArgs(ExprNode target, MethodInfo method, List<ExprNode> args) {
            if (args.isEmpty()) {
                return args;
            }
            String ownerDescriptor = effectiveDescriptor(target.descriptor());
            if (method.name().equals("collect") && isDescriptorLike(ownerDescriptor, "Ljava/util/stream/Stream;")
                    && !target.valueType().arguments().isEmpty()) {
                ValueType elementType = firstTypeArgument(target.valueType());
                ExprNode collector = rewriteCollectorExpression(args.get(0), elementType, state);
                List<ExprNode> rewritten = new ArrayList<>(args);
                rewritten.set(0, collector);
                return List.copyOf(rewritten);
            }
            return args;
        }

        private ExprNode resolveStaticFactoryCall(ResolvedType type, String name, List<ExprNode> args) {
            String ownerDescriptor = effectiveDescriptor(type.descriptor());
            if (ownerDescriptor.equals("Ljava/util/List;") && name.equals("of")) {
                ValueType elementType = commonValueType(args);
                return new VarargsStaticArrayCallNode(type.internalName(), name, ValueType.raw("Ljava/lang/Object;"),
                        "Ljava/util/List;", listType(elementType), true, args);
            }
            if (ownerDescriptor.equals("Ljava/util/Set;") && name.equals("of")) {
                ValueType elementType = commonValueType(args);
                return new VarargsStaticArrayCallNode(type.internalName(), name, ValueType.raw("Ljava/lang/Object;"),
                        "Ljava/util/Set;", setType(elementType), true, args);
            }
            if (ownerDescriptor.equals("Ljava/util/stream/Stream;") && name.equals("of")) {
                ValueType elementType = commonValueType(args);
                return new VarargsStaticArrayCallNode(type.internalName(), name, ValueType.raw("Ljava/lang/Object;"),
                        "Ljava/util/stream/Stream;", streamType(elementType), true, args);
            }
            if (ownerDescriptor.equals("Ljava/util/Map;") && name.equals("ofEntries")) {
                ValueType keyType = args.isEmpty() ? objectType() : firstTypeArgument(args.get(0).valueType());
                ValueType valueType = args.isEmpty() ? objectType() : secondTypeArgument(args.get(0).valueType());
                for (int i = 1; i < args.size(); i++) {
                    keyType = mergeValueTypes(keyType, firstTypeArgument(args.get(i).valueType()));
                    valueType = mergeValueTypes(valueType, secondTypeArgument(args.get(i).valueType()));
                }
                return new VarargsStaticArrayCallNode(type.internalName(), name, mapEntryType(keyType, valueType),
                        "Ljava/util/Map;", mapType(keyType, valueType), true, args);
            }
            if (ownerDescriptor.equals("Ljava/util/Map;") && name.equals("of")) {
                if (args.size() % 2 != 0) {
                    throw new UnsupportedDirectCode("Map.of expects an even number of arguments");
                }
                if (args.size() > 20) {
                    throw new UnsupportedDirectCode("Map.of supports at most 10 key/value pairs in the direct backend; use Map.ofEntries for larger maps");
                }
                ValueType keyType = commonValueType(args, 0, 2);
                ValueType valueType = commonValueType(args, 1, 2);
                List<String> parameterDescriptors = new ArrayList<>();
                List<ValueType> parameterTypes = new ArrayList<>();
                for (int i = 0; i < args.size(); i++) {
                    parameterDescriptors.add("Ljava/lang/Object;");
                    parameterTypes.add(ValueType.raw("Ljava/lang/Object;"));
                }
                MethodInfo method = new MethodInfo(type.internalName(), name, parameterDescriptors, parameterTypes,
                        "Ljava/util/Map;", mapType(keyType, valueType), true, true, AccessLevel.PUBLIC);
                return new StaticCallNode(method, args, mapType(keyType, valueType), parameterTypes);
            }
            return null;
        }

        private ExprNode resolveIndex(ExprNode target, ExprNode index) {
            String descriptor = effectiveDescriptor(target.descriptor());
            if (!descriptor.startsWith("[")) {
                throw new UnsupportedDirectCode("Only array indexing is currently supported natively");
            }
            return new ArrayIndexNode(target, index, descriptor.substring(1));
        }

        private List<ExprNode> parseArguments() {
            List<ExprNode> args = new ArrayList<>();
            if (check(")")) {
                expect(")", "Expected )");
                return args;
            }
            do {
                args.add(parseExpression());
            } while (match(","));
            expect(")", "Expected ) after arguments");
            return args;
        }

        boolean isAtEnd() {
            return current >= tokens.size();
        }

        Token peek() {
            return isAtEnd() ? tokens.get(tokens.size() - 1) : tokens.get(current);
        }

        Token previous() {
            return tokens.get(current - 1);
        }

        boolean check(String text) {
            return !isAtEnd() && Objects.equals(tokens.get(current).text(), text);
        }

        boolean match(String... texts) {
            if (isAtEnd()) {
                return false;
            }
            for (String text : texts) {
                if (Objects.equals(tokens.get(current).text(), text)) {
                    current++;
                    return true;
                }
            }
            return false;
        }

        Token advance() {
            if (isAtEnd()) {
                throw new UnsupportedDirectCode("Unexpected end of expression");
            }
            return tokens.get(current++);
        }

        Token expect(String text, String message) {
            if (!match(text)) {
                throw new UnsupportedDirectCode(message);
            }
            return previous();
        }

        Token expectIdentifier(String message) {
            if (isAtEnd() || tokens.get(current).type() != Token.TokenType.IDENTIFIER) {
                throw new UnsupportedDirectCode(message);
            }
            return advance();
        }
    }

    private MethodInfo selectBestMethod(List<MethodInfo> candidates, List<ExprNode> args) {
        MethodInfo best = null;
        int bestScore = Integer.MAX_VALUE;
        for (MethodInfo candidate : candidates) {
            int score = scoreParameters(candidate.parameterDescriptors(), args);
            if (score >= 0 && score < bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private MethodInfo selectBestMethod(List<MethodInfo> candidates, List<ExprNode> args, MethodState state) {
        MethodInfo best = null;
        int bestScore = Integer.MAX_VALUE;
        for (MethodInfo candidate : candidates) {
            if (!isAccessible(candidate.accessLevel(), candidate.ownerInternalName(), state)) {
                continue;
            }
            int score = scoreParameters(candidate.parameterDescriptors(), args);
            if (score >= 0 && score < bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    private BuiltinMethod selectBestBuiltin(List<BuiltinMethod> candidates, List<ExprNode> args, MethodState state) {
        BuiltinMethod best = null;
        int bestScore = Integer.MAX_VALUE;
        BuiltinMethod varargs = null;
        for (BuiltinMethod candidate : candidates) {
            if (candidate.varargs()) {
                varargs = candidate;
                continue;
            }
            int score = scoreParameters(candidate.parameters(), args);
            if (score >= 0 && score < bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        if (best != null) {
            return best;
        }
        return varargs;
    }

    private ConstructorInfo selectBestConstructor(ResolvedType type, List<ExprNode> args, MethodState state) {
        if (type.localOwner() != null) {
            ConstructorInfo best = null;
            int bestScore = Integer.MAX_VALUE;
            for (ConstructorInfo constructor : type.localOwner().constructors()) {
                if (!isAccessible(constructor.accessLevel(), constructor.ownerInternalName(), state)) {
                    continue;
                }
                int score = scoreParameters(constructor.parameterDescriptors(), args);
                if (score >= 0 && score < bestScore) {
                    best = constructor;
                    bestScore = score;
                }
            }
            return best;
        }
        Class<?> cls = type.reflectionClass().orElse(null);
        if (cls == null) {
            return null;
        }
        ConstructorInfo best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Constructor<?> constructor : cls.getConstructors()) {
            List<String> params = Arrays.stream(constructor.getParameterTypes()).map(this::descriptorOf).toList();
            int score = scoreParameters(params, args);
            if (score >= 0 && score < bestScore) {
                best = new ConstructorInfo(type.internalName(), params, Arrays.stream(constructor.getGenericParameterTypes()).map(TypeShape::fromReflectType).map(NativeBodyEmitter::toValueType).toList(), AccessLevel.PUBLIC);
                bestScore = score;
            }
        }
        return best;
    }

    private MethodInfo resolveStaticMethod(ResolvedType type, String name, List<ExprNode> args, MethodState state) {
        if (type.localOwner() != null) {
            MethodInfo method = selectBestMethod(type.localOwner().staticMethods().getOrDefault(name, List.of()), args, state);
            if (method != null) {
                return method;
            }
        }
        Class<?> cls = type.reflectionClass().orElse(null);
        if (cls == null) {
            return null;
        }
        return selectBestMethod(reflectionMethods(cls, name, true), args);
    }

    private MethodInfo resolveInstanceMethod(String ownerDescriptor, String name, List<ExprNode> args, MethodState state) {
        String descriptor = effectiveDescriptor(ownerDescriptor);
        OwnerInfo localOwner = ownerByDescriptor(descriptor);
        if (localOwner != null) {
            MethodInfo method = selectBestMethod(localOwner.instanceMethods().getOrDefault(name, List.of()), args, state);
            if (method != null) {
                return method;
            }
            if (localOwner.interfaceLike()) {
                MethodInfo objectMethod = selectBestMethod(reflectionMethods(Object.class, name, false), args);
                if (objectMethod != null) {
                    return objectMethod.withInvokeOwner("java/lang/Object", false);
                }
            }
        }
        Class<?> cls = loadClass(descriptor).orElse(null);
        if (cls != null) {
            return selectBestMethod(reflectionMethods(cls, name, false), args);
        }
        return null;
    }

    private FieldInfo resolveStaticField(ResolvedType type, String name, MethodState state) {
        if (type.localOwner() != null) {
            FieldInfo field = type.localOwner().staticFields().get(name);
            if (field != null && isAccessible(field.accessLevel(), field.ownerInternalName(), state)) {
                return field;
            }
        }
        Class<?> cls = type.reflectionClass().orElse(null);
        if (cls == null) {
            return null;
        }
        try {
            Field field = cls.getField(name);
            if (!Modifier.isStatic(field.getModifiers())) {
                return null;
            }
            TypeShape shape = TypeShape.fromReflectType(field.getGenericType());
            return new FieldInfo(internalName(field.getDeclaringClass()), field.getName(), descriptorOf(field.getType()), toValueType(shape), true, !Modifier.isFinal(field.getModifiers()), AccessLevel.PUBLIC);
        } catch (NoSuchFieldException ex) {
            return null;
        }
    }

    private FieldInfo resolveInstanceField(String ownerDescriptor, String name, MethodState state) {
        String descriptor = effectiveDescriptor(ownerDescriptor);
        OwnerInfo localOwner = ownerByDescriptor(descriptor);
        if (localOwner != null) {
            FieldInfo field = localOwner.instanceFields().get(name);
            if (field != null && isAccessible(field.accessLevel(), field.ownerInternalName(), state)) {
                return field;
            }
        }
        Class<?> cls = loadClass(descriptor).orElse(null);
        if (cls == null) {
            return null;
        }
        try {
            Field field = cls.getField(name);
            if (Modifier.isStatic(field.getModifiers())) {
                return null;
            }
            TypeShape shape = TypeShape.fromReflectType(field.getGenericType());
            return new FieldInfo(internalName(field.getDeclaringClass()), field.getName(), descriptorOf(field.getType()), toValueType(shape), false, !Modifier.isFinal(field.getModifiers()), AccessLevel.PUBLIC);
        } catch (NoSuchFieldException ex) {
            return null;
        }
    }

    private boolean isAccessible(AccessLevel accessLevel, String memberOwnerInternalName, MethodState state) {
        if (memberOwnerInternalName.equals(state.owner().internalName())) {
            return true;
        }
        return switch (accessLevel) {
            case PUBLIC -> true;
            case PRIVATE -> false;
            case PACKAGE, PROTECTED -> samePackage(memberOwnerInternalName, state.owner().internalName());
        };
    }

    private boolean samePackage(String leftInternalName, String rightInternalName) {
        return packageInternalName(leftInternalName).equals(packageInternalName(rightInternalName));
    }

    private String packageInternalName(String internalName) {
        int index = internalName.lastIndexOf('/');
        return index < 0 ? "" : internalName.substring(0, index);
    }

    private List<MethodInfo> reflectionMethods(Class<?> cls, String name, boolean staticOnly) {
        List<MethodInfo> result = new ArrayList<>();
        for (Method method : cls.getMethods()) {
            if (!method.getName().equals(name)) {
                continue;
            }
            boolean isStatic = Modifier.isStatic(method.getModifiers());
            if (staticOnly != isStatic) {
                continue;
            }
            List<String> params = Arrays.stream(method.getParameterTypes()).map(this::descriptorOf).toList();
            String returnDescriptor = descriptorOf(method.getReturnType());
            boolean interfaceOwner = method.getDeclaringClass().isInterface();
            List<ValueType> parameterTypes = Arrays.stream(method.getGenericParameterTypes()).map(TypeShape::fromReflectType).map(NativeBodyEmitter::toValueType).toList();
            ValueType returnType = toValueType(TypeShape.fromReflectType(method.getGenericReturnType()));
            result.add(new MethodInfo(internalName(method.getDeclaringClass()), method.getName(), params, parameterTypes, returnDescriptor, returnType, isStatic, interfaceOwner, AccessLevel.PUBLIC));
        }
        return result;
    }

    private int scoreParameters(List<String> parameters, List<ExprNode> args) {
        if (parameters.size() != args.size()) {
            return -1;
        }
        int score = 0;
        for (int i = 0; i < parameters.size(); i++) {
            ExprNode argument = args.get(i);
            int part = argument instanceof LambdaNode lambda
                    ? lambdaConversionScore(lambda, parameters.get(i))
                    : conversionScore(argument.descriptor(), parameters.get(i));
            if (part < 0) {
                return -1;
            }
            score += part;
        }
        return score;
    }

    private int lambdaConversionScore(LambdaNode lambda, String expectedDescriptor) {
        Optional<FunctionalInterfaceInfo> functional = functionalInterfaceInfo(expectedDescriptor);
        if (functional.isEmpty()) {
            return -1;
        }
        FunctionalInterfaceInfo target = functional.get();
        if (lambda.parameters().size() != target.parameterDescriptors().size()) {
            return -1;
        }
        for (int i = 0; i < lambda.parameters().size(); i++) {
            LambdaParam parameter = lambda.parameters().get(i);
            if (parameter.explicitType() == null || parameter.explicitType().isBlank()) {
                continue;
            }
            String explicitDescriptor = types.descriptor(file, parameter.explicitType(), localTypeNames, false);
            if (!lambdaParameterCompatible(target.parameterDescriptors().get(i), explicitDescriptor)) {
                return -1;
            }
        }
        return 6 + lambda.parameters().size();
    }

    private int conversionScore(String actualDescriptor, String expectedDescriptor) {
        String actual = effectiveDescriptor(actualDescriptor);
        String expected = effectiveDescriptor(expectedDescriptor);
        if (actual.equals(expected)) {
            return 0;
        }
        if (NULL_DESCRIPTOR.equals(actualDescriptor) && isReferenceDescriptor(expected)) {
            return 1;
        }
        String actualUnboxed = unboxedDescriptor(actual);
        String expectedUnboxed = unboxedDescriptor(expected);
        if (actualUnboxed.equals(expectedUnboxed)) {
            return isWrapperDescriptor(actual) || isWrapperDescriptor(expected) ? 2 : 1;
        }
        if (isNumericPrimitive(actualUnboxed) && isNumericPrimitive(expectedUnboxed) && canWiden(actualUnboxed, expectedUnboxed)) {
            return 3;
        }
        if (isIntLike(actualUnboxed) && isIntLike(expectedUnboxed)) {
            return 1;
        }
        if (isReferenceDescriptor(expected) && isReferenceDescriptor(actual)) {
            if (expected.equals("Ljava/lang/Object;")) {
                return 4;
            }
            if (isReferenceAssignable(actual, expected)) {
                return 3;
            }
        }
        if (isPrimitiveDescriptor(actualUnboxed) && isReferenceDescriptor(expected)) {
            String boxed = boxedDescriptor(actualUnboxed);
            if (boxed.equals(expected) || expected.equals("Ljava/lang/Object;") || isReferenceAssignable(boxed, expected)) {
                return 5;
            }
        }
        if (isReferenceDescriptor(actual) && isPrimitiveDescriptor(expected)) {
            if (canRuntimeUnboxReference(actual, expected)) {
                return 5;
            }
        }
        return -1;
    }

    private boolean isReferenceAssignable(String actualDescriptor, String expectedDescriptor) {
        if (expectedDescriptor.equals(actualDescriptor)) {
            return true;
        }
        if (expectedDescriptor.equals("Ljava/lang/Object;")) {
            return true;
        }
        OwnerInfo actualLocal = ownerByDescriptor(actualDescriptor);
        if (actualLocal != null) {
            if (actualLocal.descriptor().equals(expectedDescriptor)) {
                return true;
            }
            if (actualLocal.superDescriptor() != null && isReferenceAssignable(actualLocal.superDescriptor(), expectedDescriptor)) {
                return true;
            }
            for (String iface : actualLocal.interfaceDescriptors()) {
                if (iface.equals(expectedDescriptor) || isReferenceAssignable(iface, expectedDescriptor)) {
                    return true;
                }
            }
        }
        Optional<Class<?>> actualClass = loadClass(actualDescriptor);
        Optional<Class<?>> expectedClass = loadClass(expectedDescriptor);
        return actualClass.isPresent() && expectedClass.isPresent() && expectedClass.get().isAssignableFrom(actualClass.get());
    }

    private ResolvedType resolveType(String rawName) {
        String descriptor = types.descriptor(file, rawName, localTypeNames, false);
        String internalName = internalName(descriptor);
        OwnerInfo localOwner = ownerByDescriptor(descriptor);
        Optional<Class<?>> cls = loadClass(descriptor);
        boolean interfaceLike = localOwner != null ? localOwner.interfaceLike() : cls.map(Class::isInterface).orElse(false);
        return new ResolvedType(rawName, descriptor, internalName, interfaceLike, localOwner, cls);
    }


    private ValueType valueTypeFromSource(String rawType, boolean allowVoid) {
        return valueTypeFromSource(file, localTypeNames, rawType, allowVoid);
    }

    private ValueType valueTypeFromSource(Ast.SourceFile sourceFile, Set<String> localNames, String rawType, boolean allowVoid) {
        return toValueType(TypeShape.fromSource(types, sourceFile, localNames, rawType, allowVoid));
    }

    private static ValueType toValueType(TypeShape shape) {
        if (shape == null) {
            return ValueType.raw("Ljava/lang/Object;");
        }
        List<ValueType> arguments = new ArrayList<>();
        for (TypeShape argument : shape.arguments()) {
            arguments.add(toValueType(argument));
        }
        return new ValueType(shape.descriptor(), List.copyOf(arguments));
    }

    private String stripWildcardType(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.startsWith("? extends ")) {
            return trimmed.substring("? extends ".length()).trim();
        }
        if (trimmed.startsWith("? super ")) {
            return trimmed.substring("? super ".length()).trim();
        }
        if (trimmed.equals("?")) {
            return "Object";
        }
        return trimmed;
    }

    private List<String> splitTopLevelTypes(String value) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int angleDepth = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '<' -> angleDepth++;
                case '>' -> angleDepth = Math.max(0, angleDepth - 1);
                case '[' -> bracketDepth++;
                case ']' -> bracketDepth = Math.max(0, bracketDepth - 1);
                case '(' -> parenDepth++;
                case ')' -> parenDepth = Math.max(0, parenDepth - 1);
                default -> {
                }
            }
            if (ch == ',' && angleDepth == 0 && bracketDepth == 0 && parenDepth == 0) {
                parts.add(current.toString().trim());
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }
        if (!current.isEmpty()) {
            parts.add(current.toString().trim());
        }
        return parts;
    }

    private List<ValueType> rawParameterTypes(MethodInfo method) {
        return method.parameterTypes() == null || method.parameterTypes().isEmpty()
                ? method.parameterDescriptors().stream().map(ValueType::raw).toList()
                : method.parameterTypes();
    }

    private ValueType boxForGeneric(ValueType type) {
        if (type == null) {
            return ValueType.raw("Ljava/lang/Object;");
        }
        String descriptor = effectiveDescriptor(type.descriptor());
        if (NULL_DESCRIPTOR.equals(descriptor)) {
            return ValueType.raw("Ljava/lang/Object;");
        }
        if (isPrimitiveDescriptor(descriptor) && !"V".equals(descriptor)) {
            return new ValueType(boxedDescriptor(descriptor), boxArguments(type.arguments()));
        }
        if (type.arguments().isEmpty()) {
            return type;
        }
        return new ValueType(descriptor, boxArguments(type.arguments()));
    }

    private List<ValueType> boxArguments(List<ValueType> arguments) {
        List<ValueType> boxed = new ArrayList<>();
        for (ValueType argument : arguments) {
            boxed.add(boxForGeneric(argument));
        }
        return List.copyOf(boxed);
    }

    private ValueType builtinReturnType(String name, List<ExprNode> args) {
        return switch (name) {
            case "seq" -> new ValueType("Ljaylang/lang/Seq;", List.of(commonValueType(args)));
            case "list", "mutableList" -> new ValueType("Ljava/util/List;", List.of(commonValueType(args)));
            case "set" -> new ValueType("Ljava/util/Set;", List.of(commonValueType(args)));
            case "range" -> new ValueType("Ljaylang/lang/Seq;", List.of(ValueType.raw("Ljava/lang/Integer;")));
            default -> ValueType.raw("Ljava/lang/Object;");
        };
    }

    private ValueType commonValueType(List<ExprNode> args) {
        if (args == null || args.isEmpty()) {
            return ValueType.raw("Ljava/lang/Object;");
        }
        ValueType current = boxForGeneric(args.get(0).valueType());
        for (int i = 1; i < args.size(); i++) {
            current = mergeValueTypes(current, boxForGeneric(args.get(i).valueType()));
        }
        return current;
    }

    private ValueType commonValueType(List<ExprNode> args, int startIndex, int step) {
        if (args == null || args.isEmpty() || startIndex >= args.size()) {
            return ValueType.raw("Ljava/lang/Object;");
        }
        ValueType current = boxForGeneric(args.get(startIndex).valueType());
        for (int i = startIndex + step; i < args.size(); i += step) {
            current = mergeValueTypes(current, boxForGeneric(args.get(i).valueType()));
        }
        return current;
    }

    private ValueType mergeValueTypes(ValueType left, ValueType right) {
        if (left.descriptor().equals(right.descriptor())) {
            if (left.arguments().isEmpty() || right.arguments().isEmpty() || left.arguments().size() != right.arguments().size()) {
                return left.arguments().isEmpty() ? left : new ValueType(left.descriptor(), mergeArgumentLists(left.arguments(), right.arguments()));
            }
            return new ValueType(left.descriptor(), mergeArgumentLists(left.arguments(), right.arguments()));
        }
        String leftDescriptor = effectiveDescriptor(left.descriptor());
        String rightDescriptor = effectiveDescriptor(right.descriptor());
        String leftUnboxed = unboxedDescriptor(leftDescriptor);
        String rightUnboxed = unboxedDescriptor(rightDescriptor);
        if ((isPrimitiveDescriptor(leftUnboxed) || isWrapperDescriptor(leftDescriptor))
                && (isPrimitiveDescriptor(rightUnboxed) || isWrapperDescriptor(rightDescriptor))
                && (isNumericPrimitive(leftUnboxed) || isIntLike(leftUnboxed))
                && (isNumericPrimitive(rightUnboxed) || isIntLike(rightUnboxed))) {
            return ValueType.raw(boxedDescriptor(arithmeticResultDescriptor(leftUnboxed, rightUnboxed)));
        }
        if (isReferenceDescriptor(leftDescriptor) && isReferenceDescriptor(rightDescriptor)) {
            if (isReferenceAssignable(leftDescriptor, rightDescriptor)) {
                return right;
            }
            if (isReferenceAssignable(rightDescriptor, leftDescriptor)) {
                return left;
            }
        }
        return ValueType.raw("Ljava/lang/Object;");
    }

    private List<ValueType> mergeArgumentLists(List<ValueType> left, List<ValueType> right) {
        if (left.size() != right.size()) {
            return List.of();
        }
        List<ValueType> merged = new ArrayList<>();
        for (int i = 0; i < left.size(); i++) {
            merged.add(mergeValueTypes(left.get(i), right.get(i)));
        }
        return List.copyOf(merged);
    }

    private ValueType iterableElementType(ValueType iterableType, String declaredType) {
        if (declaredType != null && !declaredType.isBlank()) {
            return valueTypeFromSource(declaredType, false);
        }
        String descriptor = effectiveDescriptor(iterableType.descriptor());
        if (descriptor.startsWith("[")) {
            return ValueType.raw(descriptor.substring(1));
        }
        if (!iterableType.arguments().isEmpty()) {
            return boxForGeneric(iterableType.arguments().get(0));
        }
        return ValueType.raw("Ljava/lang/Object;");
    }

    private ValueType inferFunctionReturnType(MethodState state, ExprNode argument, List<ValueType> parameterTypes) {
        if (argument instanceof LambdaNode lambda) {
            return boxForGeneric(inferLambdaReturnType(state, lambda, parameterTypes));
        }
        ValueType valueType = argument.valueType();
        String descriptor = effectiveDescriptor(valueType.descriptor());
        if (descriptor.equals("Ljava/util/function/Function;") && valueType.arguments().size() >= 2) {
            return boxForGeneric(valueType.arguments().get(1));
        }
        if (descriptor.equals("Ljava/util/function/UnaryOperator;") && !valueType.arguments().isEmpty()) {
            return boxForGeneric(valueType.arguments().get(0));
        }
        if (descriptor.equals("Ljava/util/function/Supplier;") && !valueType.arguments().isEmpty()) {
            return boxForGeneric(valueType.arguments().get(0));
        }
        return ValueType.raw("Ljava/lang/Object;");
    }

    private ValueType inferLambdaReturnType(MethodState state, LambdaNode lambda, List<ValueType> parameterTypes) {
        try {
            Ast.BlockStmt blockBody = isBlockLambda(lambda) ? parseLambdaBlock(lambda.bodyTokens()) : null;
            List<LocalCapture> captures = captureLocalsForLambda(state, lambda, blockBody);
            MethodState lambdaState = MethodState.forLambda(this, state.owner(), state.staticContext(), "Ljava/lang/Object;", captures, lambda.parameters(), parameterTypes);
            if (blockBody != null) {
                TypedBlock block = lowerTypedBlock(lambdaState, blockBody);
                List<ValueType> returns = new ArrayList<>();
                collectReturnTypes(block, returns);
                if (returns.isEmpty()) {
                    return ValueType.raw("V");
                }
                ValueType current = boxForGeneric(returns.get(0));
                for (int i = 1; i < returns.size(); i++) {
                    current = mergeValueTypes(current, boxForGeneric(returns.get(i)));
                }
                return current;
            }
            ExprNode body = parseExpression(new Ast.Expr(lambda.bodyTokens()), lambdaState);
            return boxForGeneric(body.valueType());
        } catch (RuntimeException ex) {
            return ValueType.raw("Ljava/lang/Object;");
        }
    }

    private void collectReturnTypes(TypedStmt stmt, List<ValueType> returns) {
        switch (stmt) {
            case TypedBlock block -> {
                for (TypedStmt nested : block.statements()) {
                    collectReturnTypes(nested, returns);
                }
            }
            case TypedIf ifStmt -> {
                collectReturnTypes(ifStmt.thenBranch(), returns);
                if (ifStmt.elseBranch() != null) {
                    collectReturnTypes(ifStmt.elseBranch(), returns);
                }
            }
            case TypedReturn returnStmt -> {
                if (returnStmt.expression() != null) {
                    returns.add(returnStmt.expression().valueType());
                }
            }
            case TypedWhile whileStmt -> collectReturnTypes(whileStmt.body(), returns);
            case TypedForEach forEach -> collectReturnTypes(forEach.body(), returns);
            case TypedForRaw forRaw -> {
                if (forRaw.initializer() != null) {
                    collectReturnTypes(forRaw.initializer(), returns);
                }
                collectReturnTypes(forRaw.body(), returns);
            }
            default -> {
            }
        }
    }

    private FunctionalTarget specializeFunctionalTarget(FunctionalInterfaceInfo raw, ValueType targetType) {
        List<ValueType> parameterTypes = raw.parameterDescriptors().stream().map(ValueType::raw).toList();
        String descriptor = effectiveDescriptor(targetType.descriptor());
        if (descriptor.equals("Ljava/util/function/Function;") && targetType.arguments().size() >= 2) {
            parameterTypes = List.of(boxForGeneric(targetType.arguments().get(0)));
        } else if ((descriptor.equals("Ljava/util/function/Predicate;") || descriptor.equals("Ljava/util/function/Consumer;")
                || descriptor.equals("Ljava/util/function/UnaryOperator;")) && !targetType.arguments().isEmpty()) {
            parameterTypes = descriptor.equals("Ljava/util/function/UnaryOperator;")
                    ? List.of(boxForGeneric(targetType.arguments().get(0)))
                    : List.of(boxForGeneric(targetType.arguments().get(0)));
        } else if (descriptor.equals("Ljava/util/function/BiFunction;") && targetType.arguments().size() >= 3) {
            parameterTypes = List.of(boxForGeneric(targetType.arguments().get(0)), boxForGeneric(targetType.arguments().get(1)));
        } else if (descriptor.equals("Ljava/util/function/BinaryOperator;") && !targetType.arguments().isEmpty()) {
            ValueType item = boxForGeneric(targetType.arguments().get(0));
            parameterTypes = List.of(item, item);
        } else if (descriptor.equals("Ljava/util/function/Supplier;")) {
            parameterTypes = List.of();
        }
        return new FunctionalTarget(parameterTypes);
    }

    private MethodCallShape specializeInstanceCall(ExprNode receiver, MethodInfo method, List<ExprNode> args, MethodState state) {
        ValueType returnType = method.returnType() == null ? ValueType.raw(method.returnDescriptor()) : method.returnType();
        List<ValueType> parameterTypes = rawParameterTypes(method);
        ValueType receiverType = receiver.valueType();
        String ownerDescriptor = effectiveDescriptor(receiver.descriptor());
        if (ownerDescriptor.equals("Ljaylang/lang/Seq;")) {
            ValueType elementType = firstTypeArgument(receiverType);
            switch (method.name()) {
                case "map" -> {
                    ValueType mapped = args.size() == 1 ? inferFunctionReturnType(state, args.get(0), List.of(elementType)) : objectType();
                    parameterTypes = List.of(new ValueType("Ljava/util/function/Function;", List.of(elementType, mapped)));
                    returnType = new ValueType("Ljaylang/lang/Seq;", List.of(mapped));
                }
                case "filter" -> {
                    parameterTypes = List.of(new ValueType("Ljava/util/function/Predicate;", List.of(elementType)));
                    returnType = new ValueType("Ljaylang/lang/Seq;", List.of(elementType));
                }
                case "flatMap" -> {
                    ValueType mappedIterable = args.size() == 1 ? inferFunctionReturnType(state, args.get(0), List.of(elementType)) : objectType();
                    ValueType mappedElement = iterableElementType(mappedIterable, null);
                    parameterTypes = List.of(new ValueType("Ljava/util/function/Function;", List.of(elementType, mappedIterable)));
                    returnType = new ValueType("Ljaylang/lang/Seq;", List.of(boxForGeneric(mappedElement)));
                }
                case "fold" -> {
                    ValueType identity = args.isEmpty() ? objectType() : boxForGeneric(args.get(0).valueType());
                    if (args.size() >= 2) {
                        parameterTypes = List.of(identity, new ValueType("Ljava/util/function/BiFunction;", List.of(identity, elementType, identity)));
                    }
                    returnType = identity;
                }
                case "reduce" -> {
                    parameterTypes = List.of(new ValueType("Ljava/util/function/BinaryOperator;", List.of(elementType)));
                    returnType = optionalType(elementType);
                }
                case "take", "drop" -> returnType = new ValueType("Ljaylang/lang/Seq;", List.of(elementType));
                case "first", "firstOrNull" -> returnType = elementType;
                case "iterator" -> returnType = iteratorType(elementType);
                case "toList" -> returnType = listType(elementType);
                case "toSet" -> returnType = setType(elementType);
                default -> {
                }
            }
        } else if (isDescriptorLike(ownerDescriptor, "Ljava/util/Map;") && receiverType.arguments().size() >= 2) {
            ValueType keyType = firstTypeArgument(receiverType);
            ValueType valueType = secondTypeArgument(receiverType);
            switch (method.name()) {
                case "get" -> {
                    parameterTypes = List.of(keyType);
                    returnType = valueType;
                }
                case "getOrDefault" -> {
                    parameterTypes = List.of(keyType, valueType);
                    returnType = valueType;
                }
                case "put", "putIfAbsent", "replace" -> {
                    parameterTypes = List.of(keyType, valueType);
                    returnType = valueType;
                }
                case "remove" -> {
                    parameterTypes = args.size() >= 2 ? List.of(keyType, valueType) : List.of(keyType);
                    returnType = valueType;
                }
                case "keySet" -> returnType = setType(keyType);
                case "values" -> returnType = collectionType(valueType);
                case "entrySet" -> returnType = setType(mapEntryType(keyType, valueType));
                case "forEach" -> parameterTypes = List.of(new ValueType("Ljava/util/function/BiConsumer;", List.of(keyType, valueType)));
                case "computeIfAbsent" -> {
                    parameterTypes = List.of(keyType, new ValueType("Ljava/util/function/Function;", List.of(keyType, valueType)));
                    returnType = valueType;
                }
                case "computeIfPresent", "compute" -> {
                    parameterTypes = List.of(keyType, new ValueType("Ljava/util/function/BiFunction;", List.of(keyType, valueType, valueType)));
                    returnType = valueType;
                }
                case "merge" -> {
                    parameterTypes = List.of(keyType, valueType, new ValueType("Ljava/util/function/BiFunction;", List.of(valueType, valueType, valueType)));
                    returnType = valueType;
                }
                case "replaceAll" -> parameterTypes = List.of(new ValueType("Ljava/util/function/BiFunction;", List.of(keyType, valueType, valueType)));
                default -> {
                }
            }
        } else if (isDescriptorLike(ownerDescriptor, "Ljava/util/Map$Entry;") && receiverType.arguments().size() >= 2) {
            ValueType keyType = firstTypeArgument(receiverType);
            ValueType valueType = secondTypeArgument(receiverType);
            switch (method.name()) {
                case "getKey" -> returnType = keyType;
                case "getValue" -> returnType = valueType;
                case "setValue" -> {
                    parameterTypes = List.of(valueType);
                    returnType = valueType;
                }
                default -> {
                }
            }
        } else if (isDescriptorLike(ownerDescriptor, "Ljava/util/stream/Stream;") && !receiverType.arguments().isEmpty()) {
            ValueType elementType = firstTypeArgument(receiverType);
            switch (method.name()) {
                case "map" -> {
                    ValueType mapped = args.size() == 1 ? inferFunctionReturnType(state, args.get(0), List.of(elementType)) : objectType();
                    parameterTypes = List.of(new ValueType("Ljava/util/function/Function;", List.of(elementType, mapped)));
                    returnType = streamType(mapped);
                }
                case "flatMap" -> {
                    ValueType mappedStream = args.size() == 1 ? inferFunctionReturnType(state, args.get(0), List.of(elementType)) : objectType();
                    ValueType mappedElement = firstTypeArgument(mappedStream);
                    parameterTypes = List.of(new ValueType("Ljava/util/function/Function;", List.of(elementType, streamType(mappedElement))));
                    returnType = streamType(mappedElement);
                }
                case "filter" -> {
                    parameterTypes = List.of(new ValueType("Ljava/util/function/Predicate;", List.of(elementType)));
                    returnType = streamType(elementType);
                }
                case "peek" -> {
                    parameterTypes = List.of(new ValueType("Ljava/util/function/Consumer;", List.of(elementType)));
                    returnType = streamType(elementType);
                }
                case "forEach", "forEachOrdered" -> parameterTypes = List.of(new ValueType("Ljava/util/function/Consumer;", List.of(elementType)));
                case "distinct", "sorted", "limit", "skip", "sequential", "parallel", "unordered" -> returnType = streamType(elementType);
                case "iterator" -> returnType = iteratorType(elementType);
                case "toList" -> returnType = listType(elementType);
                case "findFirst", "findAny" -> returnType = optionalType(elementType);
                case "max", "min" -> {
                    parameterTypes = List.of(new ValueType("Ljava/util/Comparator;", List.of(elementType)));
                    returnType = optionalType(elementType);
                }
                case "reduce" -> {
                    if (args.size() == 1) {
                        parameterTypes = List.of(new ValueType("Ljava/util/function/BinaryOperator;", List.of(elementType)));
                        returnType = optionalType(elementType);
                    } else if (args.size() == 2) {
                        parameterTypes = List.of(elementType, new ValueType("Ljava/util/function/BinaryOperator;", List.of(elementType)));
                        returnType = elementType;
                    } else if (args.size() == 3) {
                        ValueType identity = boxForGeneric(args.get(0).valueType());
                        parameterTypes = List.of(
                                identity,
                                new ValueType("Ljava/util/function/BiFunction;", List.of(identity, elementType, identity)),
                                new ValueType("Ljava/util/function/BinaryOperator;", List.of(identity)));
                        returnType = identity;
                    }
                }
                case "collect" -> {
                    if (args.size() == 1) {
                        ValueType collected = inferCollectorResultType(args.get(0), elementType);
                        parameterTypes = List.of(collectorType(elementType, collected));
                        returnType = collected;
                    } else if (args.size() == 3) {
                        ValueType container = args.isEmpty() ? objectType() : inferSupplierReturnType(state, args.get(0));
                        parameterTypes = List.of(
                                new ValueType("Ljava/util/function/Supplier;", List.of(container)),
                                new ValueType("Ljava/util/function/BiConsumer;", List.of(container, elementType)),
                                new ValueType("Ljava/util/function/BiConsumer;", List.of(container, container)));
                        returnType = container;
                    }
                }
                case "anyMatch", "allMatch", "noneMatch" -> parameterTypes = List.of(new ValueType("Ljava/util/function/Predicate;", List.of(elementType)));
                default -> {
                }
            }
        } else if ((isDescriptorLike(ownerDescriptor, "Ljava/util/List;")
                || isDescriptorLike(ownerDescriptor, "Ljava/util/Collection;")
                || ownerDescriptor.equals("Ljava/lang/Iterable;")
                || isDescriptorLike(ownerDescriptor, "Ljava/lang/Iterable;")
                || isDescriptorLike(ownerDescriptor, "Ljava/util/Iterator;")
                || ownerDescriptor.equals("Ljava/util/Optional;"))
                && !receiverType.arguments().isEmpty()) {
            ValueType elementType = firstTypeArgument(receiverType);
            switch (method.name()) {
                case "get", "next", "orElse", "orElseThrow", "getFirst", "getLast", "removeFirst", "removeLast", "pop" -> returnType = elementType;
                case "iterator" -> returnType = iteratorType(elementType);
                case "stream", "parallelStream" -> returnType = streamType(elementType);
                case "subList" -> returnType = listType(elementType);
                case "forEach", "forEachRemaining", "ifPresent" -> parameterTypes = List.of(new ValueType("Ljava/util/function/Consumer;", List.of(elementType)));
                case "add", "contains" -> parameterTypes = List.of(elementType);
                case "remove" -> {
                    if (!ownerDescriptor.equals("Ljava/util/Optional;")) {
                        parameterTypes = List.of(elementType);
                    }
                }
                case "addAll" -> parameterTypes = List.of(collectionType(elementType));
                case "map" -> {
                    if (ownerDescriptor.equals("Ljava/util/Optional;")) {
                        ValueType mapped = args.size() == 1 ? inferFunctionReturnType(state, args.get(0), List.of(elementType)) : objectType();
                        parameterTypes = List.of(new ValueType("Ljava/util/function/Function;", List.of(elementType, mapped)));
                        returnType = optionalType(mapped);
                    }
                }
                case "flatMap" -> {
                    if (ownerDescriptor.equals("Ljava/util/Optional;")) {
                        ValueType mappedOptional = args.size() == 1 ? inferFunctionReturnType(state, args.get(0), List.of(elementType)) : optionalType(objectType());
                        ValueType mapped = firstTypeArgument(mappedOptional);
                        parameterTypes = List.of(new ValueType("Ljava/util/function/Function;", List.of(elementType, optionalType(mapped))));
                        returnType = optionalType(mapped);
                    }
                }
                case "filter" -> {
                    if (ownerDescriptor.equals("Ljava/util/Optional;")) {
                        parameterTypes = List.of(new ValueType("Ljava/util/function/Predicate;", List.of(elementType)));
                        returnType = optionalType(elementType);
                    }
                }
                case "or" -> {
                    if (ownerDescriptor.equals("Ljava/util/Optional;")) {
                        parameterTypes = List.of(new ValueType("Ljava/util/function/Supplier;", List.of(optionalType(elementType))));
                        returnType = optionalType(elementType);
                    }
                }
                case "orElseGet" -> {
                    if (ownerDescriptor.equals("Ljava/util/Optional;")) {
                        parameterTypes = List.of(new ValueType("Ljava/util/function/Supplier;", List.of(elementType)));
                        returnType = elementType;
                    }
                }
                default -> {
                }
            }
        }
        return new MethodCallShape(returnType, parameterTypes);
    }

    private MethodCallShape specializeStaticCall(MethodInfo method, List<ExprNode> args, MethodState state) {
        ValueType returnType = method.returnType() == null ? ValueType.raw(method.returnDescriptor()) : method.returnType();
        List<ValueType> parameterTypes = rawParameterTypes(method);
        String ownerDescriptor = 'L' + method.ownerInternalName() + ';';
        if (ownerDescriptor.equals("Ljava/util/Optional;")) {
            switch (method.name()) {
                case "of", "ofNullable" -> {
                    ValueType elementType = args.isEmpty() ? objectType() : boxForGeneric(args.get(0).valueType());
                    parameterTypes = List.of(elementType);
                    returnType = optionalType(elementType);
                }
                case "empty" -> returnType = optionalType(objectType());
                default -> {
                }
            }
        } else if (ownerDescriptor.equals("Ljava/util/Collections;")) {
            switch (method.name()) {
                case "emptyList" -> returnType = listType(objectType());
                case "emptySet" -> returnType = setType(objectType());
                case "singletonList" -> {
                    ValueType elementType = args.isEmpty() ? objectType() : boxForGeneric(args.get(0).valueType());
                    parameterTypes = List.of(elementType);
                    returnType = listType(elementType);
                }
                case "singleton" -> {
                    ValueType elementType = args.isEmpty() ? objectType() : boxForGeneric(args.get(0).valueType());
                    parameterTypes = List.of(elementType);
                    returnType = setType(elementType);
                }
                case "singletonMap" -> {
                    ValueType keyType = args.isEmpty() ? objectType() : boxForGeneric(args.get(0).valueType());
                    ValueType valueType = args.size() < 2 ? objectType() : boxForGeneric(args.get(1).valueType());
                    parameterTypes = List.of(keyType, valueType);
                    returnType = mapType(keyType, valueType);
                }
                case "unmodifiableList" -> {
                    ValueType elementType = args.isEmpty() ? objectType() : firstTypeArgument(args.get(0).valueType());
                    parameterTypes = List.of(listType(elementType));
                    returnType = listType(elementType);
                }
                case "unmodifiableSet" -> {
                    ValueType elementType = args.isEmpty() ? objectType() : firstTypeArgument(args.get(0).valueType());
                    parameterTypes = List.of(setType(elementType));
                    returnType = setType(elementType);
                }
                case "unmodifiableMap" -> {
                    ValueType keyType = args.isEmpty() ? objectType() : firstTypeArgument(args.get(0).valueType());
                    ValueType valueType = args.isEmpty() ? objectType() : secondTypeArgument(args.get(0).valueType());
                    parameterTypes = List.of(mapType(keyType, valueType));
                    returnType = mapType(keyType, valueType);
                }
                default -> {
                }
            }
        } else if (ownerDescriptor.equals("Ljava/util/Map;")) {
            switch (method.name()) {
                case "entry" -> {
                    ValueType keyType = args.isEmpty() ? objectType() : boxForGeneric(args.get(0).valueType());
                    ValueType valueType = args.size() < 2 ? objectType() : boxForGeneric(args.get(1).valueType());
                    parameterTypes = List.of(keyType, valueType);
                    returnType = mapEntryType(keyType, valueType);
                }
                case "copyOf" -> {
                    ValueType keyType = args.isEmpty() ? objectType() : firstTypeArgument(args.get(0).valueType());
                    ValueType valueType = args.isEmpty() ? objectType() : secondTypeArgument(args.get(0).valueType());
                    parameterTypes = List.of(mapType(keyType, valueType));
                    returnType = mapType(keyType, valueType);
                }
                default -> {
                }
            }
        } else if (ownerDescriptor.equals("Ljava/util/List;") && method.name().equals("copyOf")) {
            ValueType elementType = args.isEmpty() ? objectType() : firstTypeArgument(args.get(0).valueType());
            parameterTypes = List.of(collectionType(elementType));
            returnType = listType(elementType);
        } else if (ownerDescriptor.equals("Ljava/util/Set;") && method.name().equals("copyOf")) {
            ValueType elementType = args.isEmpty() ? objectType() : firstTypeArgument(args.get(0).valueType());
            parameterTypes = List.of(collectionType(elementType));
            returnType = setType(elementType);
        } else if (ownerDescriptor.equals("Ljava/util/stream/Stream;")) {
            switch (method.name()) {
                case "empty" -> returnType = streamType(objectType());
                case "of" -> {
                    if (args.size() == 1) {
                        ValueType elementType = boxForGeneric(args.get(0).valueType());
                        parameterTypes = List.of(elementType);
                        returnType = streamType(elementType);
                    }
                }
                default -> {
                }
            }
        } else if (ownerDescriptor.equals("Ljava/util/stream/Collectors;")) {
            switch (method.name()) {
                case "toList", "toUnmodifiableList" -> returnType = collectorType(objectType(), listType(objectType()));
                case "toSet", "toUnmodifiableSet" -> returnType = collectorType(objectType(), setType(objectType()));
                case "joining" -> returnType = collectorType(ValueType.raw("Ljava/lang/CharSequence;"), ValueType.raw("Ljava/lang/String;"));
                case "counting" -> returnType = collectorType(objectType(), ValueType.raw("Ljava/lang/Long;"));
                default -> {
                }
            }
        }
        return new MethodCallShape(returnType, parameterTypes);
    }

    private boolean isDescriptorLike(String actualDescriptor, String expectedDescriptor) {
        String actual = effectiveDescriptor(actualDescriptor);
        if (actual.equals(expectedDescriptor)) {
            return true;
        }
        if (!isReferenceDescriptor(actual) || !isReferenceDescriptor(expectedDescriptor)) {
            return false;
        }
        return isReferenceAssignable(actual, expectedDescriptor);
    }

    private ValueType objectType() {
        return ValueType.raw("Ljava/lang/Object;");
    }

    private ValueType firstTypeArgument(ValueType valueType) {
        return valueTypeArgument(valueType, 0);
    }

    private ValueType secondTypeArgument(ValueType valueType) {
        return valueTypeArgument(valueType, 1);
    }

    private ValueType valueTypeArgument(ValueType valueType, int index) {
        if (valueType == null || valueType.arguments().size() <= index) {
            return objectType();
        }
        return boxForGeneric(valueType.arguments().get(index));
    }

    private ValueType listType(ValueType elementType) {
        return new ValueType("Ljava/util/List;", List.of(boxForGeneric(elementType)));
    }

    private ValueType setType(ValueType elementType) {
        return new ValueType("Ljava/util/Set;", List.of(boxForGeneric(elementType)));
    }

    private ValueType collectionType(ValueType elementType) {
        return new ValueType("Ljava/util/Collection;", List.of(boxForGeneric(elementType)));
    }

    private ValueType iteratorType(ValueType elementType) {
        return new ValueType("Ljava/util/Iterator;", List.of(boxForGeneric(elementType)));
    }

    private ValueType streamType(ValueType elementType) {
        return new ValueType("Ljava/util/stream/Stream;", List.of(boxForGeneric(elementType)));
    }

    private ValueType optionalType(ValueType elementType) {
        return new ValueType("Ljava/util/Optional;", List.of(boxForGeneric(elementType)));
    }

    private ValueType mapType(ValueType keyType, ValueType valueType) {
        return new ValueType("Ljava/util/Map;", List.of(boxForGeneric(keyType), boxForGeneric(valueType)));
    }

    private ValueType mapEntryType(ValueType keyType, ValueType valueType) {
        return new ValueType("Ljava/util/Map$Entry;", List.of(boxForGeneric(keyType), boxForGeneric(valueType)));
    }

    private ValueType collectorType(ValueType inputType, ValueType resultType) {
        return new ValueType("Ljava/util/stream/Collector;", List.of(boxForGeneric(inputType), objectType(), boxForGeneric(resultType)));
    }

    private ValueType inferSupplierReturnType(MethodState state, ExprNode supplier) {
        if (supplier instanceof LambdaNode lambda) {
            return boxForGeneric(inferLambdaReturnType(state, lambda, List.of()));
        }
        ValueType supplierType = supplier.valueType();
        if (effectiveDescriptor(supplierType.descriptor()).equals("Ljava/util/function/Supplier;") && !supplierType.arguments().isEmpty()) {
            return boxForGeneric(supplierType.arguments().get(0));
        }
        return objectType();
    }

    private ValueType inferCollectorResultType(ExprNode collector, ValueType streamElementType) {
        ValueType collectorType = collector.valueType();
        if (effectiveDescriptor(collectorType.descriptor()).equals("Ljava/util/stream/Collector;") && collectorType.arguments().size() >= 3) {
            ValueType resultType = boxForGeneric(collectorType.arguments().get(2));
            if (!resultType.descriptor().equals("Ljava/lang/Object;")) {
                return resultType;
            }
        }
        if (collector instanceof StaticCallNode staticCall && staticCall.method().ownerInternalName().equals("java/util/stream/Collectors")) {
            return switch (staticCall.method().name()) {
                case "toList", "toUnmodifiableList" -> listType(streamElementType);
                case "toSet", "toUnmodifiableSet" -> setType(streamElementType);
                case "joining" -> ValueType.raw("Ljava/lang/String;");
                case "counting" -> ValueType.raw("Ljava/lang/Long;");
                case "groupingBy" -> mapType(objectType(), listType(streamElementType));
                case "partitioningBy" -> mapType(ValueType.raw("Ljava/lang/Boolean;"), listType(streamElementType));
                case "toMap" -> mapType(objectType(), objectType());
                default -> objectType();
            };
        }
        return objectType();
    }


    private ExprNode rewriteCollectorExpression(ExprNode collector, ValueType inputType, MethodState state) {
        if (!(collector instanceof StaticCallNode staticCall) || !staticCall.method().ownerInternalName().equals("java/util/stream/Collectors")) {
            return collector;
        }
        return switch (staticCall.method().name()) {
            case "toList", "toUnmodifiableList" -> collectorStaticCall(staticCall.method(), staticCall.args(), inputType, listType(inputType), List.of());
            case "toSet", "toUnmodifiableSet" -> collectorStaticCall(staticCall.method(), staticCall.args(), inputType, setType(inputType), List.of());
            case "joining" -> collectorStaticCall(staticCall.method(), staticCall.args(), ValueType.raw("Ljava/lang/CharSequence;"), ValueType.raw("Ljava/lang/String;"), List.of());
            case "counting" -> collectorStaticCall(staticCall.method(), staticCall.args(), inputType, ValueType.raw("Ljava/lang/Long;"), List.of());
            case "mapping" -> rewriteMappingCollector(staticCall, inputType, state);
            case "filtering" -> rewriteFilteringCollector(staticCall, inputType, state);
            case "flatMapping" -> rewriteFlatMappingCollector(staticCall, inputType, state);
            case "collectingAndThen" -> rewriteCollectingAndThenCollector(staticCall, inputType, state);
            case "groupingBy" -> rewriteGroupingByCollector(staticCall, inputType, state);
            case "partitioningBy" -> rewritePartitioningByCollector(staticCall, inputType, state);
            case "toMap" -> rewriteToMapCollector(staticCall, inputType, state);
            default -> collector;
        };
    }

    private StaticCallNode rewriteMappingCollector(StaticCallNode staticCall, ValueType inputType, MethodState state) {
        ValueType mappedType = staticCall.args().isEmpty() ? objectType() : boxForGeneric(inferFunctionReturnType(state, staticCall.args().get(0), List.of(inputType)));
        ExprNode downstream = staticCall.args().size() < 2 ? null : rewriteCollectorExpression(staticCall.args().get(1), mappedType, state);
        ValueType resultType = downstream == null ? listType(mappedType) : inferCollectorResultType(downstream, mappedType);
        List<ExprNode> rewrittenArgs = downstream == null ? staticCall.args() : List.of(staticCall.args().get(0), downstream);
        List<ValueType> parameterTypes = downstream == null
                ? List.of(new ValueType("Ljava/util/function/Function;", List.of(inputType, mappedType)))
                : List.of(new ValueType("Ljava/util/function/Function;", List.of(inputType, mappedType)), collectorType(mappedType, resultType));
        return collectorStaticCall(staticCall.method(), rewrittenArgs, inputType, resultType, parameterTypes);
    }

    private StaticCallNode rewriteFilteringCollector(StaticCallNode staticCall, ValueType inputType, MethodState state) {
        ExprNode downstream = staticCall.args().size() < 2 ? null : rewriteCollectorExpression(staticCall.args().get(1), inputType, state);
        ValueType resultType = downstream == null ? listType(inputType) : inferCollectorResultType(downstream, inputType);
        List<ExprNode> rewrittenArgs = downstream == null ? staticCall.args() : List.of(staticCall.args().get(0), downstream);
        List<ValueType> parameterTypes = downstream == null
                ? List.of(new ValueType("Ljava/util/function/Predicate;", List.of(inputType)))
                : List.of(new ValueType("Ljava/util/function/Predicate;", List.of(inputType)), collectorType(inputType, resultType));
        return collectorStaticCall(staticCall.method(), rewrittenArgs, inputType, resultType, parameterTypes);
    }

    private StaticCallNode rewriteFlatMappingCollector(StaticCallNode staticCall, ValueType inputType, MethodState state) {
        ValueType mappedReturn = staticCall.args().isEmpty() ? streamType(objectType()) : inferFunctionReturnType(state, staticCall.args().get(0), List.of(inputType));
        ValueType mappedElement = iterableElementType(mappedReturn, null);
        ExprNode downstream = staticCall.args().size() < 2 ? null : rewriteCollectorExpression(staticCall.args().get(1), mappedElement, state);
        ValueType resultType = downstream == null ? listType(mappedElement) : inferCollectorResultType(downstream, mappedElement);
        List<ExprNode> rewrittenArgs = downstream == null ? staticCall.args() : List.of(staticCall.args().get(0), downstream);
        List<ValueType> parameterTypes = downstream == null
                ? List.of(new ValueType("Ljava/util/function/Function;", List.of(inputType, streamType(mappedElement))))
                : List.of(new ValueType("Ljava/util/function/Function;", List.of(inputType, streamType(mappedElement))), collectorType(mappedElement, resultType));
        return collectorStaticCall(staticCall.method(), rewrittenArgs, inputType, resultType, parameterTypes);
    }

    private StaticCallNode rewriteCollectingAndThenCollector(StaticCallNode staticCall, ValueType inputType, MethodState state) {
        if (staticCall.args().isEmpty()) {
            return collectorStaticCall(staticCall.method(), staticCall.args(), inputType, objectType(), List.of());
        }
        ExprNode downstream = rewriteCollectorExpression(staticCall.args().get(0), inputType, state);
        ValueType downstreamResult = inferCollectorResultType(downstream, inputType);
        ValueType finalResult = staticCall.args().size() < 2 ? downstreamResult : boxForGeneric(inferFunctionReturnType(state, staticCall.args().get(1), List.of(downstreamResult)));
        List<ExprNode> rewrittenArgs = staticCall.args().size() < 2 ? List.of(downstream) : List.of(downstream, staticCall.args().get(1));
        List<ValueType> parameterTypes = staticCall.args().size() < 2
                ? List.of(collectorType(inputType, downstreamResult))
                : List.of(collectorType(inputType, downstreamResult), new ValueType("Ljava/util/function/Function;", List.of(downstreamResult, finalResult)));
        return collectorStaticCall(staticCall.method(), rewrittenArgs, inputType, finalResult, parameterTypes);
    }

    private StaticCallNode rewriteGroupingByCollector(StaticCallNode staticCall, ValueType inputType, MethodState state) {
        ValueType keyType = staticCall.args().isEmpty() ? objectType() : boxForGeneric(inferFunctionReturnType(state, staticCall.args().get(0), List.of(inputType)));
        if (staticCall.args().size() == 1) {
            return collectorStaticCall(staticCall.method(), staticCall.args(), inputType, mapType(keyType, listType(inputType)),
                    List.of(new ValueType("Ljava/util/function/Function;", List.of(inputType, keyType))));
        }
        if (staticCall.args().size() == 2) {
            ExprNode downstream = rewriteCollectorExpression(staticCall.args().get(1), inputType, state);
            ValueType downstreamResult = inferCollectorResultType(downstream, inputType);
            return collectorStaticCall(staticCall.method(), List.of(staticCall.args().get(0), downstream), inputType, mapType(keyType, downstreamResult),
                    List.of(new ValueType("Ljava/util/function/Function;", List.of(inputType, keyType)), collectorType(inputType, downstreamResult)));
        }
        ExprNode downstream = rewriteCollectorExpression(staticCall.args().get(2), inputType, state);
        ValueType downstreamResult = inferCollectorResultType(downstream, inputType);
        ValueType suppliedMap = boxForGeneric(inferSupplierReturnType(state, staticCall.args().get(1)));
        ValueType resultType = effectiveDescriptor(suppliedMap.descriptor()).equals("Ljava/lang/Object;") ? mapType(keyType, downstreamResult) : suppliedMap;
        return collectorStaticCall(staticCall.method(), List.of(staticCall.args().get(0), staticCall.args().get(1), downstream), inputType, resultType,
                List.of(new ValueType("Ljava/util/function/Function;", List.of(inputType, keyType)),
                        new ValueType("Ljava/util/function/Supplier;", List.of(resultType)),
                        collectorType(inputType, downstreamResult)));
    }

    private StaticCallNode rewritePartitioningByCollector(StaticCallNode staticCall, ValueType inputType, MethodState state) {
        ValueType keyType = ValueType.raw("Ljava/lang/Boolean;");
        if (staticCall.args().size() == 1) {
            return collectorStaticCall(staticCall.method(), staticCall.args(), inputType, mapType(keyType, listType(inputType)),
                    List.of(new ValueType("Ljava/util/function/Predicate;", List.of(inputType))));
        }
        ExprNode downstream = rewriteCollectorExpression(staticCall.args().get(1), inputType, state);
        ValueType downstreamResult = inferCollectorResultType(downstream, inputType);
        return collectorStaticCall(staticCall.method(), List.of(staticCall.args().get(0), downstream), inputType, mapType(keyType, downstreamResult),
                List.of(new ValueType("Ljava/util/function/Predicate;", List.of(inputType)), collectorType(inputType, downstreamResult)));
    }

    private StaticCallNode rewriteToMapCollector(StaticCallNode staticCall, ValueType inputType, MethodState state) {
        ValueType keyType = staticCall.args().isEmpty() ? objectType() : boxForGeneric(inferFunctionReturnType(state, staticCall.args().get(0), List.of(inputType)));
        ValueType valueType = staticCall.args().size() < 2 ? objectType() : boxForGeneric(inferFunctionReturnType(state, staticCall.args().get(1), List.of(inputType)));
        ValueType resultType = mapType(keyType, valueType);
        List<ValueType> parameterTypes = new ArrayList<>();
        parameterTypes.add(new ValueType("Ljava/util/function/Function;", List.of(inputType, keyType)));
        if (staticCall.args().size() >= 2) {
            parameterTypes.add(new ValueType("Ljava/util/function/Function;", List.of(inputType, valueType)));
        }
        if (staticCall.args().size() >= 3) {
            parameterTypes.add(new ValueType("Ljava/util/function/BinaryOperator;", List.of(valueType)));
        }
        if (staticCall.args().size() >= 4) {
            ValueType suppliedMap = boxForGeneric(inferSupplierReturnType(state, staticCall.args().get(3)));
            if (!effectiveDescriptor(suppliedMap.descriptor()).equals("Ljava/lang/Object;")) {
                resultType = suppliedMap;
            }
            parameterTypes.add(new ValueType("Ljava/util/function/Supplier;", List.of(resultType)));
        }
        return collectorStaticCall(staticCall.method(), staticCall.args(), inputType, resultType, parameterTypes);
    }

    private StaticCallNode collectorStaticCall(MethodInfo method, List<ExprNode> args, ValueType inputType, ValueType resultType, List<ValueType> parameterTypes) {
        return new StaticCallNode(method, args, collectorType(inputType, resultType), parameterTypes);
    }

    private InterpolatedStringNode interpolationNode(Token token, MethodState state) {
        String content = token.text().substring(1, token.text().length() - 1);
        List<Object> parts = new ArrayList<>();
        StringBuilder plain = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '$' && i + 1 < content.length() && content.charAt(i + 1) == '{' && !isEscaped(content, i)) {
                if (!plain.isEmpty()) {
                    parts.add(decodeJavaEscapes(plain.toString()));
                    plain.setLength(0);
                }
                int end = findInterpolationEnd(content, i + 2);
                String expression = content.substring(i + 2, end);
                List<Token> inner = trimTokens(Tokenizer.tokenize(expression));
                ExpressionParser parser = new ExpressionParser(inner, state);
                ExprNode expr = parser.parseExpression();
                if (!parser.isAtEnd()) {
                    throw new UnsupportedDirectCode("Unsupported interpolation expression");
                }
                parts.add(expr);
                i = end;
            } else {
                plain.append(ch);
            }
        }
        if (!plain.isEmpty()) {
            parts.add(decodeJavaEscapes(plain.toString()));
        }
        return new InterpolatedStringNode(parts);
    }

    private boolean isEscaped(String content, int index) {
        int count = 0;
        for (int i = index - 1; i >= 0 && content.charAt(i) == '\\'; i--) {
            count++;
        }
        return count % 2 != 0;
    }

    private int findInterpolationEnd(String content, int start) {
        int depth = 1;
        boolean inString = false;
        boolean inChar = false;
        boolean escaped = false;
        for (int i = start; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                escaped = true;
                continue;
            }
            if (inString) {
                if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (inChar) {
                if (ch == '\'') {
                    inChar = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
                continue;
            }
            if (ch == '\'') {
                inChar = true;
                continue;
            }
            if (ch == '{') {
                depth++;
            } else if (ch == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        throw new UnsupportedDirectCode("Unclosed string interpolation");
    }

    private String decodeJavaEscapes(String value) {
        StringBuilder decoded = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch != '\\' || i + 1 >= value.length()) {
                decoded.append(ch);
                continue;
            }
            char next = value.charAt(++i);
            switch (next) {
                case 'n' -> decoded.append('\n');
                case 'r' -> decoded.append('\r');
                case 't' -> decoded.append('\t');
                case 'b' -> decoded.append('\b');
                case 'f' -> decoded.append('\f');
                case '\\' -> decoded.append('\\');
                case '\'' -> decoded.append('\'');
                case '"' -> decoded.append('"');
                default -> decoded.append(next);
            }
        }
        return decoded.toString();
    }

    private String constantDescriptor(ConstantValue value) {
        return switch (value.kind()) {
            case BOOLEAN -> "Z";
            case CHAR -> "C";
            case INT -> "I";
            case LONG -> "J";
            case FLOAT -> "F";
            case DOUBLE -> "D";
            case STRING -> "Ljava/lang/String;";
            case NULL -> NULL_DESCRIPTOR;
        };
    }

    private boolean adaptValue(MethodVisitor mv, String actualDescriptor, String expectedDescriptor) {
        String actual = effectiveDescriptor(actualDescriptor);
        String expected = effectiveDescriptor(expectedDescriptor);
        if (actual.equals(expected)) {
            return true;
        }
        if (NULL_DESCRIPTOR.equals(actualDescriptor)) {
            return isReferenceDescriptor(expected);
        }
        String actualUnboxed = unboxedDescriptor(actual);
        String expectedUnboxed = unboxedDescriptor(expected);
        if (actualUnboxed.equals(expectedUnboxed)) {
            if (isReferenceDescriptor(actual) && isPrimitiveDescriptor(expectedUnboxed)) {
                unboxToPrimitive(mv, actual, expectedUnboxed);
            } else if (isPrimitiveDescriptor(actualUnboxed) && isReferenceDescriptor(expected)) {
                boxPrimitive(mv, actualUnboxed);
                if (!boxedDescriptor(actualUnboxed).equals(expected) && !expected.equals("Ljava/lang/Object;")) {
                    mv.visitTypeInsn(CHECKCAST, internalName(expected));
                }
            }
            return true;
        }
        if (isNumericPrimitive(actualUnboxed) && isNumericPrimitive(expectedUnboxed) && canWiden(actualUnboxed, expectedUnboxed)) {
            if (isReferenceDescriptor(actual)) {
                unboxToPrimitive(mv, actual, actualUnboxed);
            }
            widenNumeric(mv, actualUnboxed, expectedUnboxed);
            if (isReferenceDescriptor(expected)) {
                boxPrimitive(mv, expectedUnboxed);
            }
            return true;
        }
        if (isIntLike(actualUnboxed) && isIntLike(expectedUnboxed)) {
            if (isReferenceDescriptor(actual)) {
                unboxToPrimitive(mv, actual, actualUnboxed);
            }
            if (isReferenceDescriptor(expected)) {
                boxPrimitive(mv, expectedUnboxed);
                if (!boxedDescriptor(expectedUnboxed).equals(expected) && !expected.equals("Ljava/lang/Object;")) {
                    mv.visitTypeInsn(CHECKCAST, internalName(expected));
                }
            }
            return true;
        }
        if (isReferenceDescriptor(actual) && isReferenceDescriptor(expected)) {
            if (!expected.equals("Ljava/lang/Object;") && !actual.equals(expected)) {
                mv.visitTypeInsn(CHECKCAST, internalName(expected));
            }
            return true;
        }
        if (!isReferenceDescriptor(actual) && isPrimitiveDescriptor(actualUnboxed) && isReferenceDescriptor(expected)) {
            boxPrimitive(mv, actualUnboxed);
            if (!expected.equals("Ljava/lang/Object;")) {
                mv.visitTypeInsn(CHECKCAST, internalName(expected));
            }
            return true;
        }
        if (isReferenceDescriptor(actual) && isPrimitiveDescriptor(expected) && canRuntimeUnboxReference(actual, expected)) {
            unboxToPrimitive(mv, actual, expected);
            return true;
        }
        return false;
    }

    private boolean canRuntimeUnboxReference(String actualDescriptor, String expectedPrimitiveDescriptor) {
        String actual = effectiveDescriptor(actualDescriptor);
        if (!isReferenceDescriptor(actual) || !isPrimitiveDescriptor(expectedPrimitiveDescriptor)) {
            return false;
        }
        if (boxedDescriptor(expectedPrimitiveDescriptor).equals(actual)) {
            return true;
        }
        return switch (actual) {
            case "Ljava/lang/Object;" -> true;
            case "Ljava/lang/Number;" -> switch (expectedPrimitiveDescriptor) {
                case "B", "S", "I", "J", "F", "D" -> true;
                default -> false;
            };
            default -> false;
        };
    }

    private boolean implementsIterable(String descriptor) {
        OwnerInfo localOwner = ownerByDescriptor(descriptor);
        if (localOwner != null) {
            if (descriptor.equals("Ljaylang/lang/Seq;")) {
                return true;
            }
            if (localOwner.superDescriptor() != null && implementsIterable(localOwner.superDescriptor())) {
                return true;
            }
            for (String iface : localOwner.interfaceDescriptors()) {
                if (implementsIterable(iface)) {
                    return true;
                }
            }
        }
        Class<?> cls = loadClass(descriptor).orElse(null);
        return cls != null && Iterable.class.isAssignableFrom(cls);
    }

    private Optional<Class<?>> loadClass(String descriptor) {
        if (descriptor == null || descriptor.isBlank() || NULL_DESCRIPTOR.equals(descriptor)) {
            return Optional.empty();
        }
        if (symbols != null) {
            return symbols.loadClassFromDescriptor(descriptor);
        }
        try {
            return Optional.of(Class.forName(className(descriptor), false, NativeBodyEmitter.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError ex) {
            return Optional.empty();
        }
    }

    private String className(String descriptor) {
        if (descriptor.startsWith("[")) {
            return descriptor.replace('/', '.');
        }
        if (descriptor.startsWith("L") && descriptor.endsWith(";")) {
            return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
        }
        return switch (descriptor) {
            case "V" -> "void";
            case "Z" -> "boolean";
            case "B" -> "byte";
            case "C" -> "char";
            case "S" -> "short";
            case "I" -> "int";
            case "J" -> "long";
            case "F" -> "float";
            case "D" -> "double";
            default -> throw new IllegalStateException("Unknown descriptor: " + descriptor);
        };
    }

    private String descriptorOf(Class<?> cls) {
        if (cls.isPrimitive()) {
            return switch (cls.getName()) {
                case "void" -> "V";
                case "boolean" -> "Z";
                case "byte" -> "B";
                case "char" -> "C";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float" -> "F";
                case "double" -> "D";
                default -> throw new IllegalStateException(cls.getName());
            };
        }
        if (cls.isArray()) {
            return cls.getName().replace('.', '/');
        }
        return 'L' + cls.getName().replace('.', '/') + ';';
    }

    private String internalName(String descriptor) {
        String value = effectiveDescriptor(descriptor);
        if (value.startsWith("L") && value.endsWith(";")) {
            return value.substring(1, value.length() - 1);
        }
        if (value.startsWith("[")) {
            return value;
        }
        throw new IllegalStateException("Not a reference descriptor: " + descriptor);
    }

    private String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    private static String effectiveDescriptor(String descriptor) {
        return NULL_DESCRIPTOR.equals(descriptor) ? "Ljava/lang/Object;" : descriptor;
    }

    private static String boxedDescriptor(String primitiveDescriptor) {
        return switch (primitiveDescriptor) {
            case "Z" -> "Ljava/lang/Boolean;";
            case "B" -> "Ljava/lang/Byte;";
            case "C" -> "Ljava/lang/Character;";
            case "S" -> "Ljava/lang/Short;";
            case "I" -> "Ljava/lang/Integer;";
            case "J" -> "Ljava/lang/Long;";
            case "F" -> "Ljava/lang/Float;";
            case "D" -> "Ljava/lang/Double;";
            default -> primitiveDescriptor;
        };
    }

    private static String unboxedDescriptor(String descriptor) {
        return switch (effectiveDescriptor(descriptor)) {
            case "Ljava/lang/Boolean;" -> "Z";
            case "Ljava/lang/Byte;" -> "B";
            case "Ljava/lang/Character;" -> "C";
            case "Ljava/lang/Short;" -> "S";
            case "Ljava/lang/Integer;" -> "I";
            case "Ljava/lang/Long;" -> "J";
            case "Ljava/lang/Float;" -> "F";
            case "Ljava/lang/Double;" -> "D";
            default -> effectiveDescriptor(descriptor);
        };
    }

    private static boolean isWrapperDescriptor(String descriptor) {
        String value = effectiveDescriptor(descriptor);
        return !value.equals(unboxedDescriptor(value));
    }

    private static boolean isWrapperBoolean(String descriptor) {
        return effectiveDescriptor(descriptor).equals("Ljava/lang/Boolean;");
    }

    private static String booleanDescriptor(String descriptor) {
        return unboxedDescriptor(descriptor);
    }

    private static boolean isStringLike(String descriptor) {
        return effectiveDescriptor(descriptor).equals("Ljava/lang/String;");
    }

    private static boolean isPrimitiveDescriptor(String descriptor) {
        return switch (effectiveDescriptor(descriptor)) {
            case "V", "Z", "B", "C", "S", "I", "J", "F", "D" -> true;
            default -> false;
        };
    }

    private static boolean isNumericPrimitive(String descriptor) {
        return switch (descriptor) {
            case "B", "C", "S", "I", "J", "F", "D" -> true;
            default -> false;
        };
    }

    private static boolean isIntLike(String descriptor) {
        return switch (descriptor) {
            case "B", "C", "S", "I", "Z" -> true;
            default -> false;
        };
    }

    private static boolean isReferenceDescriptor(String descriptor) {
        String value = effectiveDescriptor(descriptor);
        return value.startsWith("L") || value.startsWith("[");
    }

    private static boolean canWiden(String from, String to) {
        if (from.equals(to)) {
            return true;
        }
        return switch (from) {
            case "B", "C", "S", "I" -> Set.of("J", "F", "D").contains(to);
            case "J" -> Set.of("F", "D").contains(to);
            case "F" -> to.equals("D");
            default -> false;
        };
    }

    private void widenNumeric(MethodVisitor mv, String from, String to) {
        if (from.equals(to)) {
            return;
        }
        switch (from + "->" + to) {
            case "B->J", "C->J", "S->J", "I->J" -> mv.visitInsn(I2L);
            case "B->F", "C->F", "S->F", "I->F" -> mv.visitInsn(I2F);
            case "B->D", "C->D", "S->D", "I->D" -> mv.visitInsn(I2D);
            case "J->F" -> mv.visitInsn(L2F);
            case "J->D" -> mv.visitInsn(L2D);
            case "F->D" -> mv.visitInsn(F2D);
            default -> throw new UnsupportedDirectCode("Unsupported numeric widening: " + from + " -> " + to);
        }
    }

    private void boxPrimitive(MethodVisitor mv, String descriptor) {
        switch (descriptor) {
            case "Z" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;", false);
            case "B" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;", false);
            case "C" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Character", "valueOf", "(C)Ljava/lang/Character;", false);
            case "S" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Short", "valueOf", "(S)Ljava/lang/Short;", false);
            case "I" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false);
            case "J" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;", false);
            case "F" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Float", "valueOf", "(F)Ljava/lang/Float;", false);
            case "D" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Double", "valueOf", "(D)Ljava/lang/Double;", false);
            default -> {
            }
        }
    }

    private void unboxToPrimitive(MethodVisitor mv, String wrapperDescriptor, String primitiveDescriptor) {
        String actual = effectiveDescriptor(wrapperDescriptor);
        if ("Ljava/lang/Object;".equals(actual)) {
            if ("Z".equals(primitiveDescriptor)) {
                mv.visitTypeInsn(CHECKCAST, "java/lang/Boolean");
                mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z", false);
                return;
            }
            if ("C".equals(primitiveDescriptor)) {
                mv.visitTypeInsn(CHECKCAST, "java/lang/Character");
                mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Character", "charValue", "()C", false);
                return;
            }
            mv.visitTypeInsn(CHECKCAST, "java/lang/Number");
            unboxToPrimitive(mv, "Ljava/lang/Number;", primitiveDescriptor);
            return;
        }
        if ("Ljava/lang/Number;".equals(actual)) {
            switch (primitiveDescriptor) {
                case "B" -> mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "byteValue", "()B", false);
                case "S" -> mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "shortValue", "()S", false);
                case "I" -> mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "intValue", "()I", false);
                case "J" -> mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "longValue", "()J", false);
                case "F" -> mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "floatValue", "()F", false);
                case "D" -> mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Number", "doubleValue", "()D", false);
                default -> throw new UnsupportedDirectCode("Unsupported Number unboxing target: " + primitiveDescriptor);
            }
            return;
        }
        String internal = internalName(actual);
        switch (primitiveDescriptor) {
            case "Z" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "booleanValue", "()Z", false);
            case "B" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "byteValue", "()B", false);
            case "C" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "charValue", "()C", false);
            case "S" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "shortValue", "()S", false);
            case "I" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "intValue", "()I", false);
            case "J" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "longValue", "()J", false);
            case "F" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "floatValue", "()F", false);
            case "D" -> mv.visitMethodInsn(INVOKEVIRTUAL, internal, "doubleValue", "()D", false);
            default -> throw new UnsupportedDirectCode("Unsupported unboxing target: " + primitiveDescriptor);
        }
    }

    private void pushConstant(MethodVisitor mv, ConstantValue value, String descriptor) {
        switch (value.kind()) {
            case NULL -> mv.visitInsn(ACONST_NULL);
            case BOOLEAN -> pushIntConstant(mv, value.asBoolean() ? 1 : 0);
            case CHAR -> pushIntConstant(mv, value.asInt());
            case INT -> pushIntConstant(mv, value.asInt());
            case LONG -> mv.visitLdcInsn(value.asLong());
            case FLOAT -> mv.visitLdcInsn(value.asFloat());
            case DOUBLE -> mv.visitLdcInsn(value.asDouble());
            case STRING -> mv.visitLdcInsn(value.asString());
        }
    }

    private void pushIntConstant(MethodVisitor mv, int value) {
        switch (value) {
            case -1 -> mv.visitInsn(ICONST_M1);
            case 0 -> mv.visitInsn(ICONST_0);
            case 1 -> mv.visitInsn(ICONST_1);
            case 2 -> mv.visitInsn(ICONST_2);
            case 3 -> mv.visitInsn(ICONST_3);
            case 4 -> mv.visitInsn(ICONST_4);
            case 5 -> mv.visitInsn(ICONST_5);
            default -> {
                if (value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE) {
                    mv.visitIntInsn(BIPUSH, value);
                } else if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) {
                    mv.visitIntInsn(SIPUSH, value);
                } else {
                    mv.visitLdcInsn(value);
                }
            }
        }
    }

    private void storeVariable(MethodVisitor mv, String descriptor, int slot) {
        switch (effectiveDescriptor(descriptor)) {
            case "J" -> mv.visitVarInsn(LSTORE, slot);
            case "F" -> mv.visitVarInsn(FSTORE, slot);
            case "D" -> mv.visitVarInsn(DSTORE, slot);
            case "B", "C", "S", "I", "Z" -> mv.visitVarInsn(ISTORE, slot);
            default -> mv.visitVarInsn(ASTORE, slot);
        }
    }

    private void loadVariable(MethodVisitor mv, String descriptor, int slot) {
        switch (effectiveDescriptor(descriptor)) {
            case "J" -> mv.visitVarInsn(LLOAD, slot);
            case "F" -> mv.visitVarInsn(FLOAD, slot);
            case "D" -> mv.visitVarInsn(DLOAD, slot);
            case "B", "C", "S", "I", "Z" -> mv.visitVarInsn(ILOAD, slot);
            default -> mv.visitVarInsn(ALOAD, slot);
        }
    }

    private void emitReturn(MethodVisitor mv, String descriptor) {
        switch (effectiveDescriptor(descriptor)) {
            case "V" -> mv.visitInsn(RETURN);
            case "J" -> mv.visitInsn(LRETURN);
            case "F" -> mv.visitInsn(FRETURN);
            case "D" -> mv.visitInsn(DRETURN);
            case "B", "C", "S", "I", "Z" -> mv.visitInsn(IRETURN);
            default -> mv.visitInsn(ARETURN);
        }
    }

    private void emitArrayLoad(MethodVisitor mv, String componentDescriptor) {
        switch (effectiveDescriptor(componentDescriptor)) {
            case "Z", "B" -> mv.visitInsn(BALOAD);
            case "C" -> mv.visitInsn(CALOAD);
            case "S" -> mv.visitInsn(SALOAD);
            case "I" -> mv.visitInsn(IALOAD);
            case "J" -> mv.visitInsn(LALOAD);
            case "F" -> mv.visitInsn(FALOAD);
            case "D" -> mv.visitInsn(DALOAD);
            default -> mv.visitInsn(AALOAD);
        }
    }

    private void emitArrayStore(MethodVisitor mv, String componentDescriptor) {
        switch (effectiveDescriptor(componentDescriptor)) {
            case "Z", "B" -> mv.visitInsn(BASTORE);
            case "C" -> mv.visitInsn(CASTORE);
            case "S" -> mv.visitInsn(SASTORE);
            case "I" -> mv.visitInsn(IASTORE);
            case "J" -> mv.visitInsn(LASTORE);
            case "F" -> mv.visitInsn(FASTORE);
            case "D" -> mv.visitInsn(DASTORE);
            default -> mv.visitInsn(AASTORE);
        }
    }

    private void popIfNeeded(MethodVisitor mv, String descriptor) {
        switch (effectiveDescriptor(descriptor)) {
            case "V" -> {
            }
            case "J", "D" -> mv.visitInsn(POP2);
            default -> mv.visitInsn(POP);
        }
    }

    private int sizeOf(String descriptor) {
        return switch (effectiveDescriptor(descriptor)) {
            case "J", "D" -> 2;
            case "V" -> 0;
            default -> 1;
        };
    }

    private static String arithmeticResultDescriptor(String leftDescriptor, String rightDescriptor) {
        String left = unboxedDescriptor(leftDescriptor);
        String right = unboxedDescriptor(rightDescriptor);
        if (left.equals("D") || right.equals("D")) {
            return "D";
        }
        if (left.equals("F") || right.equals("F")) {
            return "F";
        }
        if (left.equals("J") || right.equals("J")) {
            return "J";
        }
        return "I";
    }

    private int arithmeticOpcode(String operator, String descriptor) {
        return switch (descriptor) {
            case "J" -> switch (operator) {
                case "+" -> LADD;
                case "-" -> LSUB;
                case "*" -> LMUL;
                case "/" -> LDIV;
                case "%" -> LREM;
                default -> throw new UnsupportedDirectCode("Unsupported arithmetic operator: " + operator);
            };
            case "F" -> switch (operator) {
                case "+" -> FADD;
                case "-" -> FSUB;
                case "*" -> FMUL;
                case "/" -> FDIV;
                case "%" -> FREM;
                default -> throw new UnsupportedDirectCode("Unsupported arithmetic operator: " + operator);
            };
            case "D" -> switch (operator) {
                case "+" -> DADD;
                case "-" -> DSUB;
                case "*" -> DMUL;
                case "/" -> DDIV;
                case "%" -> DREM;
                default -> throw new UnsupportedDirectCode("Unsupported arithmetic operator: " + operator);
            };
            default -> switch (operator) {
                case "+" -> IADD;
                case "-" -> ISUB;
                case "*" -> IMUL;
                case "/" -> IDIV;
                case "%" -> IREM;
                default -> throw new UnsupportedDirectCode("Unsupported arithmetic operator: " + operator);
            };
        };
    }

    private String appendDescriptor(String descriptor) {
        return switch (effectiveDescriptor(descriptor)) {
            case "Z" -> "(Z)Ljava/lang/StringBuilder;";
            case "C" -> "(C)Ljava/lang/StringBuilder;";
            case "B", "S", "I" -> "(I)Ljava/lang/StringBuilder;";
            case "J" -> "(J)Ljava/lang/StringBuilder;";
            case "F" -> "(F)Ljava/lang/StringBuilder;";
            case "D" -> "(D)Ljava/lang/StringBuilder;";
            default -> "(Ljava/lang/Object;)Ljava/lang/StringBuilder;";
        };
    }

    private record ValueType(String descriptor, List<ValueType> arguments) {
        static ValueType raw(String descriptor) {
            return new ValueType(descriptor, List.of());
        }

        ValueType firstArgumentOrObject() {
            return arguments.isEmpty() ? raw("Ljava/lang/Object;") : arguments.get(0);
        }
    }

    private interface ExprNode {
        String descriptor();

        default ValueType valueType() {
            return ValueType.raw(descriptor());
        }

        void emit(MethodVisitor mv, MethodState state);
    }

    private interface AssignableNode extends ExprNode {
        boolean mutable();

        void emitStore(MethodVisitor mv, MethodState state, ExprNode value);
    }

    private record ConstantNode(ConstantValue value, String descriptor) implements ExprNode {
        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            state.emitter().pushConstant(mv, value, descriptor);
        }
    }

    private record ThisNode(String descriptor) implements ExprNode {
        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            mv.visitVarInsn(ALOAD, 0);
        }
    }

    private record LocalNode(LocalVar local) implements AssignableNode {
        @Override
        public String descriptor() {
            return local.descriptor();
        }

        @Override
        public ValueType valueType() {
            return local.valueType();
        }

        @Override
        public boolean mutable() {
            return local.mutable();
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            state.emitter().loadVariable(mv, local.descriptor(), local.slot());
        }

        @Override
        public void emitStore(MethodVisitor mv, MethodState state, ExprNode value) {
            if (!mutable()) {
                throw new UnsupportedDirectCode("Cannot assign to immutable local: " + local.name());
            }
            if (!state.emitter().emitConverted(value, local.descriptor(), mv, state)) {
                throw new UnsupportedDirectCode("Unsupported local assignment conversion");
            }
            if (state.emitter().sizeOf(local.descriptor()) == 2) {
                mv.visitInsn(DUP2);
            } else {
                mv.visitInsn(DUP);
            }
            state.emitter().storeVariable(mv, local.descriptor(), local.slot());
            local.markInitialized();
        }
    }

    private record FieldAccessNode(ExprNode receiver,
                                   String ownerInternalName,
                                   String name,
                                   String descriptor,
                                   ValueType valueType,
                                   boolean staticField,
                                   boolean mutable) implements AssignableNode {
        @Override
        public ValueType valueType() {
            return valueType;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            receiver.emit(mv, state);
            mv.visitFieldInsn(GETFIELD, ownerInternalName, name, descriptor);
        }

        @Override
        public void emitStore(MethodVisitor mv, MethodState state, ExprNode value) {
            if (!mutable) {
                throw new UnsupportedDirectCode("Cannot assign to immutable field: " + name);
            }
            receiver.emit(mv, state);
            if (!state.emitter().emitConverted(value, descriptor, mv, state)) {
                throw new UnsupportedDirectCode("Unsupported field assignment conversion");
            }
            if (state.emitter().sizeOf(descriptor) == 2) {
                mv.visitInsn(DUP2_X1);
            } else {
                mv.visitInsn(DUP_X1);
            }
            mv.visitFieldInsn(PUTFIELD, ownerInternalName, name, descriptor);
        }
    }

    private record StaticFieldNode(String ownerInternalName,
                                   String name,
                                   String descriptor,
                                   ValueType valueType,
                                   boolean mutable) implements AssignableNode {
        @Override
        public ValueType valueType() {
            return valueType;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            mv.visitFieldInsn(GETSTATIC, ownerInternalName, name, descriptor);
        }

        @Override
        public void emitStore(MethodVisitor mv, MethodState state, ExprNode value) {
            if (!mutable) {
                throw new UnsupportedDirectCode("Cannot assign to immutable field: " + name);
            }
            if (!state.emitter().emitConverted(value, descriptor, mv, state)) {
                throw new UnsupportedDirectCode("Unsupported static field assignment conversion");
            }
            if (state.emitter().sizeOf(descriptor) == 2) {
                mv.visitInsn(DUP2);
            } else {
                mv.visitInsn(DUP);
            }
            mv.visitFieldInsn(PUTSTATIC, ownerInternalName, name, descriptor);
        }
    }

    private record TypeRefNode(ResolvedType type) implements ExprNode {
        @Override
        public String descriptor() {
            return "Ljava/lang/Class;";
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            throw new UnsupportedDirectCode("Type references are only valid in static member access or constructor calls");
        }
    }

    private record LambdaParam(String name, String explicitType) {
    }

    private record LambdaNode(List<LambdaParam> parameters, List<Token> bodyTokens) implements ExprNode {
        @Override
        public String descriptor() {
            return LAMBDA_DESCRIPTOR;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            throw new UnsupportedDirectCode("Lambdas require a functional interface target");
        }
    }

    private record UnaryNode(String operator, ExprNode operand) implements ExprNode {
        @Override
        public String descriptor() {
            if (operator.equals("!") || operator.equals("not")) {
                return "Z";
            }
            return statefulNumericDescriptor(operand.descriptor());
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            String actual = state.emitter().unboxedDescriptor(operand.descriptor());
            if (operator.equals("!") || operator.equals("not")) {
                if (!actual.equals("Z") && !state.emitter().canRuntimeUnboxReference(operand.descriptor(), "Z")) {
                    throw new UnsupportedDirectCode("Logical not expects a boolean operand");
                }
                operand.emit(mv, state);
                if (state.emitter().isReferenceDescriptor(operand.descriptor())) {
                    state.emitter().unboxToPrimitive(mv, operand.descriptor(), "Z");
                }
                Label trueLabel = new Label();
                Label endLabel = new Label();
                mv.visitJumpInsn(IFEQ, trueLabel);
                mv.visitInsn(ICONST_0);
                mv.visitJumpInsn(GOTO, endLabel);
                mv.visitLabel(trueLabel);
                mv.visitInsn(ICONST_1);
                mv.visitLabel(endLabel);
                return;
            }
            if (!state.emitter().isNumericPrimitive(actual) && !state.emitter().isIntLike(actual)
                    && !state.emitter().canRuntimeUnboxReference(operand.descriptor(), "I")) {
                throw new UnsupportedDirectCode("Unary numeric operator expects a numeric operand");
            }
            operand.emit(mv, state);
            String runtimeDescriptor = actual;
            if (state.emitter().isReferenceDescriptor(operand.descriptor())) {
                if (!state.emitter().isNumericPrimitive(actual) && !state.emitter().isIntLike(actual)) {
                    runtimeDescriptor = "I";
                }
                state.emitter().unboxToPrimitive(mv, operand.descriptor(), runtimeDescriptor);
            }
            switch (runtimeDescriptor) {
                case "J" -> mv.visitInsn(LNEG);
                case "F" -> mv.visitInsn(FNEG);
                case "D" -> mv.visitInsn(DNEG);
                default -> mv.visitInsn(INEG);
            }
        }

        private String statefulNumericDescriptor(String descriptor) {
            String value = switch (descriptor) {
                case "Ljava/lang/Object;", "Ljava/lang/Number;" -> "I";
                case "Ljava/lang/Byte;", "Ljava/lang/Character;", "Ljava/lang/Short;", "Ljava/lang/Integer;" -> "I";
                case "Ljava/lang/Long;" -> "J";
                case "Ljava/lang/Float;" -> "F";
                case "Ljava/lang/Double;" -> "D";
                default -> descriptor;
            };
            return value;
        }
    }

    private record ArithmeticNode(String operator, ExprNode left, ExprNode right) implements ExprNode {
        @Override
        public String descriptor() {
            return arithmeticResultDescriptor(left.descriptor(), right.descriptor());
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            String target = descriptor();
            emitOperand(mv, state, left, target);
            emitOperand(mv, state, right, target);
            mv.visitInsn(state.emitter().arithmeticOpcode(operator, target));
        }

        private void emitOperand(MethodVisitor mv, MethodState state, ExprNode node, String target) {
            String actual = state.emitter().unboxedDescriptor(node.descriptor());
            if (!state.emitter().isNumericPrimitive(actual) && !state.emitter().isIntLike(actual)
                    && !state.emitter().canRuntimeUnboxReference(node.descriptor(), target)) {
                throw new UnsupportedDirectCode("Arithmetic expects numeric operands");
            }
            node.emit(mv, state);
            String runtimeDescriptor = actual;
            if (state.emitter().isReferenceDescriptor(node.descriptor())) {
                if (!state.emitter().isNumericPrimitive(actual) && !state.emitter().isIntLike(actual)) {
                    runtimeDescriptor = target;
                }
                state.emitter().unboxToPrimitive(mv, node.descriptor(), runtimeDescriptor);
            }
            state.emitter().widenNumeric(mv, runtimeDescriptor, target);
        }
    }

    private record LogicalNode(String operator, ExprNode left, ExprNode right) implements ExprNode {
        @Override
        public String descriptor() {
            return "Z";
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            Label shortCircuit = new Label();
            Label end = new Label();
            if (operator.equals("and")) {
                state.emitter().emitBooleanJump(mv, state, left, shortCircuit, false);
                state.emitter().emitBooleanJump(mv, state, right, shortCircuit, false);
                mv.visitInsn(ICONST_1);
                mv.visitJumpInsn(GOTO, end);
                mv.visitLabel(shortCircuit);
                mv.visitInsn(ICONST_0);
            } else {
                state.emitter().emitBooleanJump(mv, state, left, shortCircuit, true);
                state.emitter().emitBooleanJump(mv, state, right, shortCircuit, true);
                mv.visitInsn(ICONST_0);
                mv.visitJumpInsn(GOTO, end);
                mv.visitLabel(shortCircuit);
                mv.visitInsn(ICONST_1);
            }
            mv.visitLabel(end);
        }
    }

    private record ComparisonNode(String operator, ExprNode left, ExprNode right) implements ExprNode {
        @Override
        public String descriptor() {
            return "Z";
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            String leftDesc = state.emitter().unboxedDescriptor(left.descriptor());
            String rightDesc = state.emitter().unboxedDescriptor(right.descriptor());
            Label trueLabel = new Label();
            Label endLabel = new Label();
            boolean leftNumeric = state.emitter().isNumericPrimitive(leftDesc) || state.emitter().isIntLike(leftDesc)
                    || state.emitter().canRuntimeUnboxReference(left.descriptor(), "I");
            boolean rightNumeric = state.emitter().isNumericPrimitive(rightDesc) || state.emitter().isIntLike(rightDesc)
                    || state.emitter().canRuntimeUnboxReference(right.descriptor(), "I");
            if (leftNumeric && rightNumeric) {
                String target = state.emitter().arithmeticResultDescriptor(leftDesc, rightDesc);
                emitNumericOperand(mv, state, left, target);
                emitNumericOperand(mv, state, right, target);
                switch (target) {
                    case "J" -> {
                        mv.visitInsn(LCMP);
                        emitIntComparisonJump(mv, operator, trueLabel);
                    }
                    case "F" -> {
                        mv.visitInsn(FCMPL);
                        emitIntComparisonJump(mv, operator, trueLabel);
                    }
                    case "D" -> {
                        mv.visitInsn(DCMPL);
                        emitIntComparisonJump(mv, operator, trueLabel);
                    }
                    default -> emitIntBinaryComparisonJump(mv, operator, trueLabel);
                }
            } else {
                left.emit(mv, state);
                if (state.emitter().isReferenceDescriptor(left.descriptor()) && !NULL_DESCRIPTOR.equals(left.descriptor()) && !left.descriptor().equals(state.emitter().effectiveDescriptor(left.descriptor()))) {
                    // no-op placeholder
                }
                right.emit(mv, state);
                if (state.emitter().isReferenceDescriptor(left.descriptor()) && state.emitter().isReferenceDescriptor(right.descriptor())) {
                    mv.visitJumpInsn(operator.equals("==") ? IF_ACMPEQ : IF_ACMPNE, trueLabel);
                } else {
                    throw new UnsupportedDirectCode("Unsupported comparison operands");
                }
            }
            mv.visitInsn(ICONST_0);
            mv.visitJumpInsn(GOTO, endLabel);
            mv.visitLabel(trueLabel);
            mv.visitInsn(ICONST_1);
            mv.visitLabel(endLabel);
        }

        private void emitNumericOperand(MethodVisitor mv, MethodState state, ExprNode node, String target) {
            String actual = state.emitter().unboxedDescriptor(node.descriptor());
            node.emit(mv, state);
            String runtimeDescriptor = actual;
            if (state.emitter().isReferenceDescriptor(node.descriptor())) {
                if (!state.emitter().isNumericPrimitive(actual) && !state.emitter().isIntLike(actual)) {
                    runtimeDescriptor = target;
                }
                state.emitter().unboxToPrimitive(mv, node.descriptor(), runtimeDescriptor);
            }
            state.emitter().widenNumeric(mv, runtimeDescriptor, target);
        }

        private void emitIntComparisonJump(MethodVisitor mv, String operator, Label trueLabel) {
            switch (operator) {
                case "==" -> mv.visitJumpInsn(IFEQ, trueLabel);
                case "!=" -> mv.visitJumpInsn(IFNE, trueLabel);
                case "<" -> mv.visitJumpInsn(IFLT, trueLabel);
                case ">" -> mv.visitJumpInsn(IFGT, trueLabel);
                case "<=" -> mv.visitJumpInsn(IFLE, trueLabel);
                case ">=" -> mv.visitJumpInsn(IFGE, trueLabel);
                default -> throw new UnsupportedDirectCode("Unsupported comparison operator: " + operator);
            }
        }

        private void emitIntBinaryComparisonJump(MethodVisitor mv, String operator, Label trueLabel) {
            switch (operator) {
                case "==" -> mv.visitJumpInsn(IF_ICMPEQ, trueLabel);
                case "!=" -> mv.visitJumpInsn(IF_ICMPNE, trueLabel);
                case "<" -> mv.visitJumpInsn(IF_ICMPLT, trueLabel);
                case ">" -> mv.visitJumpInsn(IF_ICMPGT, trueLabel);
                case "<=" -> mv.visitJumpInsn(IF_ICMPLE, trueLabel);
                case ">=" -> mv.visitJumpInsn(IF_ICMPGE, trueLabel);
                default -> throw new UnsupportedDirectCode("Unsupported comparison operator: " + operator);
            }
        }
    }

    private record StringConcatNode(List<ExprNode> parts) implements ExprNode {
        @Override
        public String descriptor() {
            return "Ljava/lang/String;";
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            mv.visitTypeInsn(NEW, "java/lang/StringBuilder");
            mv.visitInsn(DUP);
            mv.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
            for (ExprNode part : flattened()) {
                part.emit(mv, state);
                if (NULL_DESCRIPTOR.equals(part.descriptor())) {
                    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/Object;)Ljava/lang/StringBuilder;", false);
                } else {
                    String descriptor = part.descriptor();
                    if (state.emitter().isReferenceDescriptor(descriptor) && !descriptor.equals("Ljava/lang/String;")) {
                        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/Object;)Ljava/lang/StringBuilder;", false);
                    } else {
                        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", state.emitter().appendDescriptor(descriptor), false);
                    }
                }
            }
            mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
        }

        private List<ExprNode> flattened() {
            List<ExprNode> values = new ArrayList<>();
            for (ExprNode part : parts) {
                if (part instanceof StringConcatNode concat) {
                    values.addAll(concat.flattened());
                } else {
                    values.add(part);
                }
            }
            return values;
        }
    }

    private record InterpolatedStringNode(List<Object> parts) implements ExprNode {
        @Override
        public String descriptor() {
            return "Ljava/lang/String;";
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            mv.visitTypeInsn(NEW, "java/lang/StringBuilder");
            mv.visitInsn(DUP);
            mv.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
            for (Object part : parts) {
                if (part instanceof String text) {
                    mv.visitLdcInsn(text);
                    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
                } else {
                    ExprNode expr = (ExprNode) part;
                    expr.emit(mv, state);
                    String descriptor = expr.descriptor();
                    if (NULL_DESCRIPTOR.equals(descriptor)) {
                        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/Object;)Ljava/lang/StringBuilder;", false);
                    } else if (state.emitter().isReferenceDescriptor(descriptor) && !descriptor.equals("Ljava/lang/String;")) {
                        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/Object;)Ljava/lang/StringBuilder;", false);
                    } else {
                        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", state.emitter().appendDescriptor(descriptor), false);
                    }
                }
            }
            mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
        }
    }

    private record ConstructorCallNode(ResolvedType type, ConstructorInfo constructor, List<ExprNode> args) implements ExprNode {
        @Override
        public String descriptor() {
            return type.descriptor();
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            mv.visitTypeInsn(NEW, type.internalName());
            mv.visitInsn(DUP);
            for (int i = 0; i < args.size(); i++) {
                ExprNode arg = args.get(i);
                String expected = constructor.parameterDescriptors().get(i);
                if (!state.emitter().emitConverted(arg, expected, mv, state)) {
                    throw new UnsupportedDirectCode("Unsupported constructor argument conversion");
                }
            }
            mv.visitMethodInsn(INVOKESPECIAL, type.internalName(), "<init>", constructor.descriptor(), false);
        }
    }

    private record VarargsStaticArrayCallNode(String ownerInternalName,
                                              String name,
                                              ValueType componentType,
                                              String returnDescriptor,
                                              ValueType returnType,
                                              boolean interfaceOwner,
                                              List<ExprNode> args) implements ExprNode {
        @Override
        public String descriptor() {
            return returnType.descriptor();
        }

        @Override
        public ValueType valueType() {
            return returnType;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            String componentDescriptor = componentType.descriptor();
            if (!state.emitter().isReferenceDescriptor(componentDescriptor)) {
                throw new UnsupportedDirectCode("Only reference varargs factories are supported");
            }
            state.emitter().pushIntConstant(mv, args.size());
            mv.visitTypeInsn(ANEWARRAY, componentDescriptor.substring(1, componentDescriptor.length() - 1));
            for (int i = 0; i < args.size(); i++) {
                mv.visitInsn(DUP);
                state.emitter().pushIntConstant(mv, i);
                if (!state.emitter().emitConverted(args.get(i), componentType, mv, state)) {
                    throw new UnsupportedDirectCode("Unsupported varargs factory argument conversion");
                }
                mv.visitInsn(AASTORE);
            }
            mv.visitMethodInsn(INVOKESTATIC, ownerInternalName, name, "([" + componentDescriptor + ")" + returnDescriptor, interfaceOwner);
            if (!returnDescriptor.equals(returnType.descriptor()) && !"V".equals(returnDescriptor)) {
                if (!state.emitter().adaptValue(mv, returnDescriptor, returnType.descriptor())) {
                    throw new UnsupportedDirectCode("Unsupported varargs factory return adaptation");
                }
            }
        }
    }

    private record StaticCallNode(MethodInfo method, List<ExprNode> args, ValueType returnType, List<ValueType> parameterTypes) implements ExprNode {
        @Override
        public String descriptor() {
            return returnType.descriptor();
        }

        @Override
        public ValueType valueType() {
            return returnType;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            for (int i = 0; i < args.size(); i++) {
                ExprNode arg = args.get(i);
                ValueType expected = parameterTypes.get(i);
                if (!state.emitter().emitConverted(arg, expected, mv, state)) {
                    throw new UnsupportedDirectCode("Unsupported static call argument conversion");
                }
            }
            mv.visitMethodInsn(INVOKESTATIC, method.ownerInternalName(), method.name(), method.descriptor(), method.interfaceMethod());
            if (!method.returnDescriptor().equals(returnType.descriptor()) && !"V".equals(method.returnDescriptor())) {
                if (!state.emitter().adaptValue(mv, method.returnDescriptor(), returnType.descriptor())) {
                    throw new UnsupportedDirectCode("Unsupported static return adaptation");
                }
            }
        }
    }

    private record InstanceCallNode(ExprNode receiver, MethodInfo method, List<ExprNode> args, ValueType returnType, List<ValueType> parameterTypes) implements ExprNode {
        @Override
        public String descriptor() {
            return returnType.descriptor();
        }

        @Override
        public ValueType valueType() {
            return returnType;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            receiver.emit(mv, state);
            if (state.emitter().isReferenceDescriptor(receiver.descriptor()) && !receiver.descriptor().equals('L' + method.ownerInternalName() + ';')
                    && !receiver.descriptor().equals("Ljava/lang/Object;") && !receiver.descriptor().startsWith("[")) {
                // keep the receiver as-is when the static type is broader or equal; javac would handle bridge dispatch.
            }
            for (int i = 0; i < args.size(); i++) {
                ExprNode arg = args.get(i);
                ValueType expected = parameterTypes.get(i);
                if (!state.emitter().emitConverted(arg, expected, mv, state)) {
                    throw new UnsupportedDirectCode("Unsupported instance call argument conversion");
                }
            }
            int opcode = method.interfaceMethod() ? INVOKEINTERFACE : INVOKEVIRTUAL;
            mv.visitMethodInsn(opcode, method.ownerInternalName(), method.name(), method.descriptor(), method.interfaceMethod());
            if (!method.returnDescriptor().equals(returnType.descriptor()) && !"V".equals(method.returnDescriptor())) {
                if (!state.emitter().adaptValue(mv, method.returnDescriptor(), returnType.descriptor())) {
                    throw new UnsupportedDirectCode("Unsupported instance return adaptation");
                }
            }
        }
    }

    private record AssignmentNode(AssignableNode target, ExprNode value) implements ExprNode {
        @Override
        public String descriptor() {
            return target.descriptor();
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            target.emitStore(mv, state, value);
        }
    }

    private record CompoundAssignmentNode(AssignableNode target, String operator, ExprNode value) implements ExprNode {
        @Override
        public String descriptor() {
            return target.descriptor();
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            ExprNode left = target;
            ArithmeticNode arithmetic = new ArithmeticNode(operator, left, value);
            target.emitStore(mv, state, arithmetic);
        }
    }

    private record InstanceOfNode(ExprNode value, ResolvedType type) implements ExprNode {
        @Override
        public String descriptor() {
            return "Z";
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            value.emit(mv, state);
            if (!state.emitter().isReferenceDescriptor(value.descriptor()) && !NULL_DESCRIPTOR.equals(value.descriptor())) {
                throw new UnsupportedDirectCode("instanceof requires a reference operand");
            }
            mv.visitTypeInsn(INSTANCEOF, type.internalName());
        }
    }

    private record ArrayIndexNode(ExprNode array, ExprNode index, String componentDescriptor) implements AssignableNode {
        @Override
        public String descriptor() {
            return componentDescriptor;
        }

        @Override
        public boolean mutable() {
            return true;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            array.emit(mv, state);
            index.emit(mv, state);
            if (!state.emitter().adaptValue(mv, index.descriptor(), "I")) {
                throw new UnsupportedDirectCode("Array index must be an int");
            }
            state.emitter().emitArrayLoad(mv, componentDescriptor);
        }

        @Override
        public void emitStore(MethodVisitor mv, MethodState state, ExprNode value) {
            array.emit(mv, state);
            index.emit(mv, state);
            if (!state.emitter().adaptValue(mv, index.descriptor(), "I")) {
                throw new UnsupportedDirectCode("Array index must be an int");
            }
            if (!state.emitter().emitConverted(value, componentDescriptor, mv, state)) {
                throw new UnsupportedDirectCode("Unsupported array assignment conversion");
            }
            if (state.emitter().sizeOf(componentDescriptor) == 2) {
                mv.visitInsn(DUP2_X2);
            } else {
                mv.visitInsn(DUP_X2);
            }
            state.emitter().emitArrayStore(mv, componentDescriptor);
        }
    }

    private record ArrayLengthNode(ExprNode array) implements ExprNode {
        @Override
        public String descriptor() {
            return "I";
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            array.emit(mv, state);
            mv.visitInsn(ARRAYLENGTH);
        }
    }

    private record BuiltinMethod(String ownerInternalName, String name, List<String> parameters, String returnDescriptor, boolean varargs) {
        static BuiltinMethod fixed(String ownerInternalName, String name, List<String> parameters, String returnDescriptor) {
            return new BuiltinMethod(ownerInternalName, name, parameters, returnDescriptor, false);
        }

        static BuiltinMethod varargs(String ownerInternalName, String name, String returnDescriptor) {
            return new BuiltinMethod(ownerInternalName, name, List.of("[Ljava/lang/Object;"), returnDescriptor, true);
        }

        ExprNode toCall(List<ExprNode> args) {
            return toCall(args, ValueType.raw(returnDescriptor));
        }

        ExprNode toCall(List<ExprNode> args, ValueType returnType) {
            if (varargs) {
                return new VarArgsBuiltinCallNode(this, args, returnType);
            }
            if (parameters.size() != args.size()) {
                throw new UnsupportedDirectCode("Wrong number of arguments for builtin " + name);
            }
            MethodInfo methodInfo = new MethodInfo(ownerInternalName, name, parameters, parameters.stream().map(ValueType::raw).toList(), returnDescriptor, returnType, true, false, AccessLevel.PUBLIC);
            return new StaticCallNode(methodInfo, args, returnType, parameters.stream().map(ValueType::raw).toList());
        }
    }

    private record VarArgsBuiltinCallNode(BuiltinMethod builtin, List<ExprNode> args, ValueType returnType) implements ExprNode {
        @Override
        public String descriptor() {
            return returnType.descriptor();
        }

        @Override
        public ValueType valueType() {
            return returnType;
        }

        @Override
        public void emit(MethodVisitor mv, MethodState state) {
            state.emitter().pushIntConstant(mv, args.size());
            mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
            for (int i = 0; i < args.size(); i++) {
                mv.visitInsn(DUP);
                state.emitter().pushIntConstant(mv, i);
                ExprNode arg = args.get(i);
                arg.emit(mv, state);
                if (!state.emitter().adaptValue(mv, arg.descriptor(), "Ljava/lang/Object;")) {
                    throw new UnsupportedDirectCode("Unsupported varargs builtin conversion");
                }
                mv.visitInsn(AASTORE);
            }
            mv.visitMethodInsn(INVOKESTATIC, builtin.ownerInternalName(), builtin.name(), "([Ljava/lang/Object;)" + builtin.returnDescriptor(), false);
        }
    }

    private sealed interface TypedStmt permits TypedBlock, TypedIf, TypedWhile, TypedForEach, TypedForRaw, TypedReturn, TypedThrow, TypedBreak, TypedContinue, TypedVarDecl, TypedExprStmt {
        boolean terminal();
    }

    private record TypedExpr(ExprNode node, ValueType valueType) {
        String descriptor() {
            return valueType.descriptor();
        }
    }

    private record TypedBlock(List<TypedStmt> statements) implements TypedStmt {
        @Override
        public boolean terminal() {
            return !statements.isEmpty() && statements.get(statements.size() - 1).terminal();
        }
    }

    private record TypedIf(TypedExpr condition, TypedBlock thenBranch, TypedStmt elseBranch) implements TypedStmt {
        @Override
        public boolean terminal() {
            return elseBranch != null && thenBranch.terminal() && elseBranch.terminal();
        }
    }

    private record TypedWhile(TypedExpr condition, TypedBlock body) implements TypedStmt {
        @Override
        public boolean terminal() {
            return false;
        }
    }

    private record TypedForEach(TypedExpr iterable, LocalVar loopVar, TypedBlock body) implements TypedStmt {
        @Override
        public boolean terminal() {
            return false;
        }
    }

    private record TypedForRaw(TypedStmt initializer, TypedExpr condition, TypedExpr update, TypedBlock body) implements TypedStmt {
        @Override
        public boolean terminal() {
            return false;
        }
    }

    private record TypedReturn(TypedExpr expression) implements TypedStmt {
        @Override
        public boolean terminal() {
            return true;
        }
    }

    private record TypedThrow(TypedExpr expression) implements TypedStmt {
        @Override
        public boolean terminal() {
            return true;
        }
    }

    private record TypedBreak() implements TypedStmt {
        @Override
        public boolean terminal() {
            return true;
        }
    }

    private record TypedContinue() implements TypedStmt {
        @Override
        public boolean terminal() {
            return true;
        }
    }

    private record TypedVarDecl(LocalVar local, TypedExpr initializer) implements TypedStmt {
        @Override
        public boolean terminal() {
            return false;
        }
    }

    private record TypedExprStmt(TypedExpr expression) implements TypedStmt {
        @Override
        public boolean terminal() {
            return false;
        }
    }

    private static final class UnsupportedDirectCode extends RuntimeException {
        UnsupportedDirectCode(String message) {
            super(message);
        }
    }

    private static final class LocalVar {
        private final String name;
        private final ValueType valueType;
        private final int slot;
        private final boolean mutable;
        private boolean initialized;

        LocalVar(String name, ValueType valueType, int slot, boolean mutable, boolean initialized) {
            this.name = name;
            this.valueType = valueType;
            this.slot = slot;
            this.mutable = mutable;
            this.initialized = initialized;
        }

        String name() {
            return name;
        }

        String descriptor() {
            return valueType.descriptor();
        }

        ValueType valueType() {
            return valueType;
        }

        int slot() {
            return slot;
        }

        boolean mutable() {
            return mutable;
        }

        boolean initialized() {
            return initialized;
        }

        void markInitialized() {
            this.initialized = true;
        }
    }

    private static final class Scope {
        private final Scope parent;
        private final Map<String, LocalVar> locals = new LinkedHashMap<>();

        Scope(Scope parent) {
            this.parent = parent;
        }

        void declare(LocalVar local) {
            locals.put(local.name(), local);
        }

        LocalVar lookup(String name) {
            if (locals.containsKey(name)) {
                return locals.get(name);
            }
            return parent == null ? null : parent.lookup(name);
        }

        void collectVisible(Map<String, LocalVar> target) {
            if (parent != null) {
                parent.collectVisible(target);
            }
            target.putAll(locals);
        }
    }

    private static final class MethodState {
        private final NativeBodyEmitter emitter;
        private final OwnerInfo owner;
        private final boolean staticContext;
        private final String returnDescriptor;
        private final Deque<LoopLabels> loops = new ArrayDeque<>();
        private Scope scope;
        private int nextSlot;

        private MethodState(NativeBodyEmitter emitter, OwnerInfo owner, boolean staticContext, String returnDescriptor) {
            this.emitter = emitter;
            this.owner = owner;
            this.staticContext = staticContext;
            this.returnDescriptor = returnDescriptor;
            this.scope = new Scope(null);
            this.nextSlot = staticContext ? 0 : 1;
        }

        static MethodState forFieldInitializer(NativeBodyEmitter emitter, OwnerInfo owner, boolean staticContext) {
            return new MethodState(emitter, owner, staticContext, "V");
        }

        static MethodState forMethod(NativeBodyEmitter emitter, OwnerInfo owner,
                                     boolean staticContext,
                                     Ast.MethodDecl method,
                                     Ast.SourceFile file,
                                     Set<String> localTypeNames,
                                     TypeResolver types) {
            String returnDescriptor = types.descriptor(file, method.returnType(), localTypeNames, true);
            MethodState state = new MethodState(emitter, owner, staticContext, returnDescriptor);
            for (Ast.Param param : method.params()) {
                ValueType valueType = emitter.valueTypeFromSource(param.type(), false);
                LocalVar local = new LocalVar(param.name(), valueType, state.nextSlot, param.mutable(), true);
                state.declare(local);
                state.nextSlot += parameterSize(valueType.descriptor());
            }
            return state;
        }

        static MethodState forLambda(NativeBodyEmitter emitter,
                                     OwnerInfo owner,
                                     boolean staticContext,
                                     String returnDescriptor,
                                     List<LocalCapture> captures,
                                     List<LambdaParam> parameters,
                                     List<ValueType> parameterTypes) {
            MethodState state = new MethodState(emitter, owner, staticContext, returnDescriptor);
            for (LocalCapture capture : captures) {
                LocalVar local = new LocalVar(capture.name(), ValueType.raw(capture.descriptor()), state.nextSlot, false, true);
                state.declare(local);
                state.nextSlot += parameterSize(capture.descriptor());
            }
            for (int i = 0; i < parameters.size(); i++) {
                LambdaParam parameter = parameters.get(i);
                ValueType valueType = parameterTypes.get(i);
                LocalVar local = new LocalVar(parameter.name(), valueType, state.nextSlot, false, true);
                state.declare(local);
                state.nextSlot += parameterSize(valueType.descriptor());
            }
            return state;
        }

        NativeBodyEmitter emitter() {
            return emitter;
        }

        OwnerInfo owner() {
            return owner;
        }

        boolean staticContext() {
            return staticContext;
        }

        String returnDescriptor() {
            return returnDescriptor;
        }

        Scope scope() {
            return scope;
        }

        void pushScope() {
            scope = new Scope(scope);
        }

        void popScope() {
            scope = scope.parent;
        }

        void popScope(Scope previous) {
            scope = previous;
        }

        void declare(LocalVar local) {
            scope.declare(local);
        }

        LocalVar lookup(String name) {
            return scope.lookup(name);
        }

        List<LocalVar> visibleLocals() {
            Map<String, LocalVar> visible = new LinkedHashMap<>();
            scope.collectVisible(visible);
            List<LocalVar> locals = new ArrayList<>();
            for (LocalVar local : visible.values()) {
                if (local.initialized()) {
                    locals.add(local);
                }
            }
            return locals;
        }

        int allocateSlot(String descriptor) {
            int slot = nextSlot;
            nextSlot += parameterSize(descriptor);
            return slot;
        }

        void pushLoop(LoopLabels labels) {
            loops.push(labels);
        }

        void popLoop() {
            loops.pop();
        }

        LoopLabels currentLoop() {
            return loops.peek();
        }

        private static int parameterSize(String descriptor) {
            return switch (descriptor) {
                case "J", "D" -> 2;
                default -> 1;
            };
        }
    }

    private record LoopLabels(Label breakLabel, Label continueLabel) {
    }

    private record ResolvedType(String displayName,
                                String descriptor,
                                String internalName,
                                boolean interfaceLike,
                                OwnerInfo localOwner,
                                Optional<Class<?>> reflectionClass) {
    }

    private record LocalCapture(String name, String descriptor, int slot) {
    }

    private record FunctionalInterfaceInfo(String interfaceDescriptor,
                                           String ownerInternalName,
                                           String samMethodName,
                                           List<String> parameterDescriptors,
                                           String samReturnDescriptor) {
        String samDescriptor() {
            return methodDescriptor(parameterDescriptors, samReturnDescriptor);
        }
    }

    private record FunctionalTarget(List<ValueType> parameterTypes) {
    }

    private record MethodCallShape(ValueType returnType, List<ValueType> parameterTypes) {
    }

    private record LambdaImplementation(String ownerSimpleName,
                                        String ownerInternalName,
                                        boolean staticMethod,
                                        boolean interfaceOwner,
                                        String methodName,
                                        List<LocalCapture> captures,
                                        List<LambdaParam> parameters,
                                        List<String> parameterDescriptors,
                                        String samReturnDescriptor,
                                        List<Token> bodyTokens,
                                        Ast.BlockStmt blockBody) {
        String implementationDescriptor() {
            List<String> allParameters = new ArrayList<>();
            for (LocalCapture capture : captures) {
                allParameters.add(capture.descriptor());
            }
            allParameters.addAll(parameterDescriptors);
            return methodDescriptor(allParameters, samReturnDescriptor);
        }
    }

    private record ConstructorInfo(String ownerInternalName,
                                   List<String> parameterDescriptors,
                                   List<ValueType> parameterTypes,
                                   AccessLevel accessLevel) {
        String descriptor() {
            StringBuilder builder = new StringBuilder();
            builder.append('(');
            for (String parameter : parameterDescriptors) {
                builder.append(parameter);
            }
            builder.append(")V");
            return builder.toString();
        }
    }

    private record MethodInfo(String ownerInternalName,
                              String name,
                              List<String> parameterDescriptors,
                              List<ValueType> parameterTypes,
                              String returnDescriptor,
                              ValueType returnType,
                              boolean staticMethod,
                              boolean interfaceMethod,
                              AccessLevel accessLevel) {
        String descriptor() {
            StringBuilder builder = new StringBuilder();
            builder.append('(');
            for (String parameter : parameterDescriptors) {
                builder.append(parameter);
            }
            builder.append(')').append(returnDescriptor);
            return builder.toString();
        }

        MethodInfo withInvokeOwner(String ownerInternalName, boolean interfaceMethod) {
            return new MethodInfo(ownerInternalName, name, parameterDescriptors, parameterTypes, returnDescriptor, returnType, staticMethod, interfaceMethod, accessLevel);
        }
    }

    private record FieldInfo(String ownerInternalName,
                             String name,
                             String descriptor,
                             ValueType valueType,
                             boolean staticField,
                             boolean mutable,
                             AccessLevel accessLevel) {
    }

    private static final class SourceModel {
        private final Map<String, OwnerInfo> ownersBySimpleName = new LinkedHashMap<>();
        private final Map<String, OwnerInfo> ownersByDescriptor = new LinkedHashMap<>();
        private final OwnerInfo moduleOwner;

        SourceModel(Ast.SourceFile file, Set<String> localTypeNames, TypeResolver types) {
            for (Ast.TopLevelType type : file.topLevelTypes()) {
                OwnerInfo owner = switch (type) {
                    case Ast.ClassDecl classDecl -> OwnerInfo.fromClass(file, classDecl, localTypeNames, types);
                    case Ast.InterfaceDecl interfaceDecl -> OwnerInfo.fromInterface(file, interfaceDecl, localTypeNames, types);
                    case Ast.RecordDecl recordDecl -> OwnerInfo.fromRecord(file, recordDecl, localTypeNames, types);
                    case Ast.ObjectDecl objectDecl -> OwnerInfo.fromObject(file, objectDecl, localTypeNames, types);
                };
                ownersBySimpleName.put(owner.simpleName(), owner);
                ownersByDescriptor.put(owner.descriptor(), owner);
            }
            if (!file.moduleMembers().isEmpty()) {
                moduleOwner = OwnerInfo.forModule(file, localTypeNames, types);
                ownersBySimpleName.put(moduleOwner.simpleName(), moduleOwner);
                ownersByDescriptor.put(moduleOwner.descriptor(), moduleOwner);
            } else {
                moduleOwner = null;
            }
        }

        OwnerInfo requireOwner(String simpleName) {
            OwnerInfo owner = ownersBySimpleName.get(simpleName);
            if (owner == null) {
                throw new IllegalArgumentException("Unknown owner: " + simpleName);
            }
            return owner;
        }

        OwnerInfo ownerByDescriptor(String descriptor) {
            return ownersByDescriptor.get(descriptor);
        }

        OwnerInfo moduleOwner() {
            return moduleOwner;
        }
    }

    private static final class OwnerInfo {
        private final Ast.SourceFile file;
        private final String simpleName;
        private final String internalName;
        private final String descriptor;
        private final boolean interfaceLike;
        private final boolean implicitlyStatic;
        private final Map<String, FieldInfo> instanceFields;
        private final Map<String, FieldInfo> staticFields;
        private final Map<String, List<MethodInfo>> instanceMethods;
        private final Map<String, List<MethodInfo>> staticMethods;
        private final List<ConstructorInfo> constructors;
        private final String superDescriptor;
        private final List<String> interfaceDescriptors;

        private OwnerInfo(Ast.SourceFile file,
                          String simpleName,
                          String internalName,
                          boolean interfaceLike,
                          boolean implicitlyStatic,
                          Map<String, FieldInfo> instanceFields,
                          Map<String, FieldInfo> staticFields,
                          Map<String, List<MethodInfo>> instanceMethods,
                          Map<String, List<MethodInfo>> staticMethods,
                          List<ConstructorInfo> constructors,
                          String superDescriptor,
                          List<String> interfaceDescriptors) {
            this.file = file;
            this.simpleName = simpleName;
            this.internalName = internalName;
            this.descriptor = 'L' + internalName + ';';
            this.interfaceLike = interfaceLike;
            this.implicitlyStatic = implicitlyStatic;
            this.instanceFields = instanceFields;
            this.staticFields = staticFields;
            this.instanceMethods = instanceMethods;
            this.staticMethods = staticMethods;
            this.constructors = constructors;
            this.superDescriptor = superDescriptor;
            this.interfaceDescriptors = interfaceDescriptors;
        }

        static OwnerInfo fromClass(Ast.SourceFile file, Ast.ClassDecl decl, Set<String> localTypeNames, TypeResolver types) {
            String internalName = internalName(file.packageName(), decl.name());
            Map<String, FieldInfo> instanceFields = new LinkedHashMap<>();
            Map<String, FieldInfo> staticFields = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> instanceMethods = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> staticMethods = new LinkedHashMap<>();
            for (Ast.Param param : decl.constructorParams()) {
                String descriptor = types.descriptor(file, param.type(), localTypeNames, false);
                ValueType valueType = toValueType(TypeShape.fromSource(types, file, localTypeNames, param.type(), false));
                instanceFields.put(param.name(), new FieldInfo(internalName, param.name(), descriptor, valueType, false, param.mutable(), AccessLevel.PUBLIC));
            }
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                    ValueType valueType = toValueType(TypeShape.fromSource(types, file, localTypeNames, field.type(), false));
                    FieldInfo info = new FieldInfo(internalName, field.name(), descriptor, valueType, field.modifiers().contains("static"), field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true));
                    if (field.modifiers().contains("static")) {
                        staticFields.put(field.name(), info);
                    } else {
                        instanceFields.put(field.name(), info);
                    }
                } else if (member instanceof Ast.MethodDecl method) {
                    MethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, method.modifiers().contains("static"), false);
                    addMethod(method.modifiers().contains("static") ? staticMethods : instanceMethods, info);
                }
            }
            List<String> constructorParams = new ArrayList<>();
            List<ValueType> constructorTypes = new ArrayList<>();
            for (Ast.Param param : decl.constructorParams()) {
                constructorParams.add(types.descriptor(file, param.type(), localTypeNames, false));
                constructorTypes.add(toValueType(TypeShape.fromSource(types, file, localTypeNames, param.type(), false)));
            }
            List<ConstructorInfo> constructors = List.of(new ConstructorInfo(internalName, constructorParams, constructorTypes, AccessLevel.fromModifiers(decl.modifiers(), true)));
            String superDescriptor = decl.extendsType() == null || decl.extendsType().isBlank()
                    ? "Ljava/lang/Object;"
                    : types.descriptor(file, decl.extendsType(), localTypeNames, false);
            List<String> interfaces = new ArrayList<>();
            for (String value : decl.implementsTypes()) {
                interfaces.add(types.descriptor(file, value, localTypeNames, false));
            }
            return new OwnerInfo(file, decl.name(), internalName, false, false, instanceFields, staticFields, instanceMethods, staticMethods, constructors, superDescriptor, interfaces);
        }

        static OwnerInfo fromInterface(Ast.SourceFile file, Ast.InterfaceDecl decl, Set<String> localTypeNames, TypeResolver types) {
            String internalName = internalName(file.packageName(), decl.name());
            Map<String, FieldInfo> staticFields = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> instanceMethods = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> staticMethods = new LinkedHashMap<>();
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                    ValueType valueType = toValueType(TypeShape.fromSource(types, file, localTypeNames, field.type(), false));
                    staticFields.put(field.name(), new FieldInfo(internalName, field.name(), descriptor, valueType, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
                } else if (member instanceof Ast.MethodDecl method) {
                    boolean staticMethod = method.modifiers().contains("static") || method.modifiers().contains("private");
                    MethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, staticMethod, !staticMethod);
                    addMethod(staticMethod ? staticMethods : instanceMethods, info);
                }
            }
            List<String> interfaces = new ArrayList<>();
            for (String value : decl.extendsTypes()) {
                interfaces.add(types.descriptor(file, value, localTypeNames, false));
            }
            return new OwnerInfo(file, decl.name(), internalName, true, false, Map.of(), staticFields, instanceMethods, staticMethods, List.of(), null, interfaces);
        }

        static OwnerInfo fromRecord(Ast.SourceFile file, Ast.RecordDecl decl, Set<String> localTypeNames, TypeResolver types) {
            String internalName = internalName(file.packageName(), decl.name());
            Map<String, FieldInfo> instanceFields = new LinkedHashMap<>();
            Map<String, FieldInfo> staticFields = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> instanceMethods = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> staticMethods = new LinkedHashMap<>();
            List<String> constructorParams = new ArrayList<>();
            List<ValueType> constructorTypes = new ArrayList<>();
            for (Ast.Param component : decl.components()) {
                String descriptor = types.descriptor(file, component.type(), localTypeNames, false);
                ValueType valueType = toValueType(TypeShape.fromSource(types, file, localTypeNames, component.type(), false));
                instanceFields.put(component.name(), new FieldInfo(internalName, component.name(), descriptor, valueType, false, false, AccessLevel.PRIVATE));
                constructorParams.add(descriptor);
                constructorTypes.add(valueType);
                addMethod(instanceMethods, new MethodInfo(internalName, component.name(), List.of(), List.of(), descriptor, valueType, false, false, AccessLevel.PUBLIC));
            }
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                    ValueType valueType = toValueType(TypeShape.fromSource(types, file, localTypeNames, field.type(), false));
                    staticFields.put(field.name(), new FieldInfo(internalName, field.name(), descriptor, valueType, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
                } else if (member instanceof Ast.MethodDecl method) {
                    MethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, method.modifiers().contains("static"), false);
                    addMethod(method.modifiers().contains("static") ? staticMethods : instanceMethods, info);
                }
            }
            List<String> interfaces = new ArrayList<>();
            for (String value : decl.implementsTypes()) {
                interfaces.add(types.descriptor(file, value, localTypeNames, false));
            }
            return new OwnerInfo(file, decl.name(), internalName, false, false, instanceFields, staticFields, instanceMethods, staticMethods,
                    List.of(new ConstructorInfo(internalName, constructorParams, constructorTypes, AccessLevel.fromModifiers(decl.modifiers(), true))), "Ljava/lang/Record;", interfaces);
        }

        static OwnerInfo fromObject(Ast.SourceFile file, Ast.ObjectDecl decl, Set<String> localTypeNames, TypeResolver types) {
            String internalName = internalName(file.packageName(), decl.name());
            Map<String, FieldInfo> staticFields = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> staticMethods = new LinkedHashMap<>();
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                    ValueType valueType = toValueType(TypeShape.fromSource(types, file, localTypeNames, field.type(), false));
                    staticFields.put(field.name(), new FieldInfo(internalName, field.name(), descriptor, valueType, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
                } else if (member instanceof Ast.MethodDecl method) {
                    MethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, true, false);
                    addMethod(staticMethods, info);
                }
            }
            return new OwnerInfo(file, decl.name(), internalName, false, true, Map.of(), staticFields, Map.of(), staticMethods, List.of(), "Ljava/lang/Object;", List.of());
        }

        static OwnerInfo forModule(Ast.SourceFile file, Set<String> localTypeNames, TypeResolver types) {
            String internalName = internalName(file.packageName(), file.moduleName());
            Map<String, FieldInfo> staticFields = new LinkedHashMap<>();
            Map<String, List<MethodInfo>> staticMethods = new LinkedHashMap<>();
            for (Ast.Member member : file.moduleMembers()) {
                if (member instanceof Ast.FieldDecl field) {
                    String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                    ValueType valueType = toValueType(TypeShape.fromSource(types, file, localTypeNames, field.type(), false));
                    staticFields.put(field.name(), new FieldInfo(internalName, field.name(), descriptor, valueType, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
                } else if (member instanceof Ast.MethodDecl method) {
                    MethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, true, false);
                    addMethod(staticMethods, info);
                }
            }
            return new OwnerInfo(file, file.moduleName(), internalName, false, true, Map.of(), staticFields, Map.of(), staticMethods, List.of(), "Ljava/lang/Object;", List.of());
        }

        private static MethodInfo methodInfo(Ast.SourceFile file,
                                             String ownerInternalName,
                                             Ast.MethodDecl method,
                                             Set<String> localTypeNames,
                                             TypeResolver types,
                                             boolean staticMethod,
                                             boolean interfaceMethod) {
            List<String> params = new ArrayList<>();
            List<ValueType> parameterTypes = new ArrayList<>();
            for (Ast.Param param : method.params()) {
                params.add(types.descriptor(file, param.type(), localTypeNames, false));
                parameterTypes.add(toValueType(TypeShape.fromSource(types, file, localTypeNames, param.type(), false)));
            }
            String returnDescriptor = types.descriptor(file, method.returnType(), localTypeNames, true);
            ValueType returnType = toValueType(TypeShape.fromSource(types, file, localTypeNames, method.returnType(), true));
            return new MethodInfo(ownerInternalName, method.name(), params, parameterTypes, returnDescriptor, returnType, staticMethod, interfaceMethod, AccessLevel.fromModifiers(method.modifiers(), true));
        }

        private static void addMethod(Map<String, List<MethodInfo>> target, MethodInfo method) {
            target.computeIfAbsent(method.name(), key -> new ArrayList<>()).add(method);
        }

        static String internalName(String packageName, String simpleName) {
            return packageName == null || packageName.isBlank() ? simpleName : packageName.replace('.', '/') + '/' + simpleName;
        }


        Ast.SourceFile file() {
            return file;
        }

        String simpleName() {
            return simpleName;
        }

        String internalName() {
            return internalName;
        }

        String descriptor() {
            return descriptor;
        }

        boolean interfaceLike() {
            return interfaceLike;
        }

        boolean implicitlyStatic() {
            return implicitlyStatic;
        }

        Map<String, FieldInfo> instanceFields() {
            return instanceFields;
        }

        Map<String, FieldInfo> staticFields() {
            return staticFields;
        }

        Map<String, List<MethodInfo>> instanceMethods() {
            return instanceMethods;
        }

        Map<String, List<MethodInfo>> staticMethods() {
            return staticMethods;
        }

        List<ConstructorInfo> constructors() {
            return constructors;
        }

        String superDescriptor() {
            return superDescriptor;
        }

        List<String> interfaceDescriptors() {
            return interfaceDescriptors;
        }
    }

}
