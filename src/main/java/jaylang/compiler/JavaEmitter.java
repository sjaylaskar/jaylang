/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static jaylang.compiler.Token.TokenType;

public final class JavaEmitter {
    public List<GeneratedSource> emit(Ast.SourceFile sourceFile) {
        List<GeneratedSource> generated = new ArrayList<>();
        for (Ast.TopLevelType type : sourceFile.topLevelTypes()) {
            generated.add(switch (type) {
                case Ast.ClassDecl classDecl -> emitClass(sourceFile, classDecl);
                case Ast.InterfaceDecl interfaceDecl -> emitInterface(sourceFile, interfaceDecl);
                case Ast.RecordDecl recordDecl -> emitRecord(sourceFile, recordDecl);
                case Ast.ObjectDecl objectDecl -> emitObject(sourceFile, objectDecl);
            });
        }
        if (!sourceFile.moduleMembers().isEmpty()) {
            generated.add(emitModule(sourceFile));
        }
        return generated;
    }

    private GeneratedSource emitClass(Ast.SourceFile file, Ast.ClassDecl decl) {
        StringBuilder builder = filePreamble(file, decl.name());
        boolean hasMain = false;
        List<Ast.FieldDecl> instanceFields = new ArrayList<>();
        List<Ast.FieldDecl> staticFields = new ArrayList<>();
        List<Ast.MethodDecl> methods = new ArrayList<>();
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                if (field.modifiers().contains("static")) {
                    staticFields.add(field);
                } else {
                    instanceFields.add(field);
                }
            } else if (member instanceof Ast.MethodDecl method) {
                methods.add(method);
                hasMain |= isMainMethod(method, false);
            }
        }
        hasMain |= false;

        builder.append(modifiersWithDefaultTopLevelAccess(decl.modifiers()))
                .append("class ")
                .append(decl.name());
        if (decl.extendsType() != null && !decl.extendsType().isBlank()) {
            builder.append(" extends ").append(emitType(decl.extendsType(), false));
        }
        if (!decl.implementsTypes().isEmpty()) {
            builder.append(" implements ").append(joinTypes(decl.implementsTypes()));
        }
        builder.append(" {\n");

        for (Ast.Param param : decl.constructorParams()) {
            builder.append(indent(1))
                    .append("public ")
                    .append(param.mutable() ? "" : "final ")
                    .append(emitType(param.type(), false))
                    .append(' ')
                    .append(param.name())
                    .append(";\n");
        }

        for (Ast.FieldDecl field : staticFields) {
            emitField(builder, field, 1, FieldContext.CLASS, false, false);
        }

        boolean hasPrimaryConstructor = !decl.constructorParams().isEmpty();
        boolean deferInstanceInitializers = hasPrimaryConstructor;
        for (Ast.FieldDecl field : instanceFields) {
            emitField(builder, field, 1, FieldContext.CLASS, deferInstanceInitializers, false);
        }

        if (hasPrimaryConstructor || deferInstanceInitializers) {
            builder.append('\n');
            builder.append(indent(1)).append("public ").append(decl.name()).append('(');
            builder.append(joinParameters(decl.constructorParams()));
            builder.append(") {\n");
            for (Ast.Param param : decl.constructorParams()) {
                builder.append(indent(2)).append("this.").append(param.name()).append(" = ").append(param.name()).append(";\n");
            }
            if (deferInstanceInitializers) {
                for (Ast.FieldDecl field : instanceFields) {
                    if (field.initializer() != null) {
                        builder.append(indent(2))
                                .append("this.")
                                .append(field.name())
                                .append(" = ")
                                .append(emitExpr(field.initializer().tokens()))
                                .append(";\n");
                    }
                }
            }
            builder.append(indent(1)).append("}\n");
        }

        if (!methods.isEmpty()) {
            builder.append('\n');
        }
        for (int i = 0; i < methods.size(); i++) {
            emitMethod(builder, methods.get(i), 1, MemberContext.CLASS);
            if (i < methods.size() - 1) {
                builder.append('\n');
            }
        }

        builder.append("}\n");
        return GeneratedSource.topLevel(file.packageName(), decl.name(), builder.toString(), hasMain);
    }

    private GeneratedSource emitInterface(Ast.SourceFile file, Ast.InterfaceDecl decl) {
        StringBuilder builder = filePreamble(file, decl.name());
        boolean hasMain = false;
        builder.append(modifiersWithDefaultTopLevelAccess(decl.modifiers()))
                .append("interface ")
                .append(decl.name());
        if (!decl.extendsTypes().isEmpty()) {
            builder.append(" extends ").append(joinTypes(decl.extendsTypes()));
        }
        builder.append(" {\n");

        List<Ast.Member> members = decl.members();
        for (int i = 0; i < members.size(); i++) {
            Ast.Member member = members.get(i);
            if (member instanceof Ast.FieldDecl field) {
                emitField(builder, field, 1, FieldContext.INTERFACE, false, false);
            } else if (member instanceof Ast.MethodDecl method) {
                hasMain |= isMainMethod(method, false);
                emitMethod(builder, method, 1, MemberContext.INTERFACE);
            }
            if (i < members.size() - 1) {
                builder.append('\n');
            }
        }
        builder.append("}\n");
        return GeneratedSource.topLevel(file.packageName(), decl.name(), builder.toString(), hasMain);
    }

    private GeneratedSource emitRecord(Ast.SourceFile file, Ast.RecordDecl decl) {
        StringBuilder builder = filePreamble(file, decl.name());
        boolean hasMain = false;
        builder.append(modifiersWithDefaultTopLevelAccess(decl.modifiers()))
                .append("record ")
                .append(decl.name())
                .append('(')
                .append(joinRecordComponents(decl.components()))
                .append(')');
        if (!decl.implementsTypes().isEmpty()) {
            builder.append(" implements ").append(joinTypes(decl.implementsTypes()));
        }
        builder.append(" {\n");

        List<Ast.Member> members = decl.members();
        for (int i = 0; i < members.size(); i++) {
            Ast.Member member = members.get(i);
            if (member instanceof Ast.FieldDecl field) {
                if (!field.modifiers().contains("static")) {
                    throw new IllegalArgumentException("Record fields must be declared static: " + decl.name() + "." + field.name());
                }
                emitField(builder, field, 1, FieldContext.RECORD, false, false);
            } else if (member instanceof Ast.MethodDecl method) {
                hasMain |= isMainMethod(method, false);
                emitMethod(builder, method, 1, MemberContext.RECORD);
            }
            if (i < members.size() - 1) {
                builder.append('\n');
            }
        }

        builder.append("}\n");
        return GeneratedSource.topLevel(file.packageName(), decl.name(), builder.toString(), hasMain);
    }

    private GeneratedSource emitObject(Ast.SourceFile file, Ast.ObjectDecl decl) {
        StringBuilder builder = filePreamble(file, decl.name());
        boolean hasMain = false;
        builder.append(modifiersWithDefaultTopLevelAccess(forceFinal(decl.modifiers())))
                .append("class ")
                .append(decl.name())
                .append(" {\n");
        builder.append(indent(1)).append("private ").append(decl.name()).append("() {}\n");
        if (!decl.members().isEmpty()) {
            builder.append('\n');
        }
        for (int i = 0; i < decl.members().size(); i++) {
            Ast.Member member = decl.members().get(i);
            if (member instanceof Ast.FieldDecl field) {
                emitField(builder, field, 1, FieldContext.OBJECT, false, true);
            } else if (member instanceof Ast.MethodDecl method) {
                hasMain |= isMainMethod(method, true);
                emitMethod(builder, method, 1, MemberContext.OBJECT);
            }
            if (i < decl.members().size() - 1) {
                builder.append('\n');
            }
        }
        builder.append("}\n");
        return GeneratedSource.topLevel(file.packageName(), decl.name(), builder.toString(), hasMain);
    }

    private GeneratedSource emitModule(Ast.SourceFile file) {
        StringBuilder builder = filePreamble(file, file.moduleName());
        boolean hasMain = false;
        builder.append("public final class ").append(file.moduleName()).append(" {\n");
        builder.append(indent(1)).append("private ").append(file.moduleName()).append("() {}\n");
        if (!file.moduleMembers().isEmpty()) {
            builder.append('\n');
        }
        for (int i = 0; i < file.moduleMembers().size(); i++) {
            Ast.Member member = file.moduleMembers().get(i);
            if (member instanceof Ast.FieldDecl field) {
                emitField(builder, field, 1, FieldContext.MODULE, false, true);
            } else if (member instanceof Ast.MethodDecl method) {
                hasMain |= isMainMethod(method, true);
                emitMethod(builder, method, 1, MemberContext.MODULE);
            }
            if (i < file.moduleMembers().size() - 1) {
                builder.append('\n');
            }
        }
        builder.append("}\n");
        return GeneratedSource.topLevel(file.packageName(), file.moduleName(), builder.toString(), hasMain);
    }

    private StringBuilder filePreamble(Ast.SourceFile file, String currentSimpleName) {
        StringBuilder builder = new StringBuilder();
        builder.append("/**\n * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.\n */\n");
        builder.append("// Generated by JayLang\n");
        if (file.packageName() != null && !file.packageName().isBlank()) {
            builder.append("package ").append(file.packageName()).append(";\n\n");
        }
        Set<String> imports = new LinkedHashSet<>();
        imports.add("import jaylang.lang.*;");
        imports.add("import java.util.*;");
        imports.add("import java.util.concurrent.*;");
        imports.add("import java.util.concurrent.atomic.*;");
        imports.add("import java.util.concurrent.locks.*;");
        for (Ast.ImportDecl importDecl : file.imports()) {
            StringBuilder line = new StringBuilder("import ");
            if (importDecl.isStatic()) {
                line.append("static ");
            }
            line.append(importDecl.qualifiedName());
            if (importDecl.wildcard()) {
                line.append(".*");
            }
            line.append(';');
            imports.add(line.toString());
        }
        if (!file.moduleMembers().isEmpty() && !file.moduleName().equals(currentSimpleName)) {
            String moduleFqcn = file.packageName() == null || file.packageName().isBlank()
                    ? file.moduleName()
                    : file.packageName() + "." + file.moduleName();
            imports.add("import static " + moduleFqcn + ".*;");
        }
        if (!imports.isEmpty()) {
            for (String value : imports) {
                builder.append(value).append('\n');
            }
            builder.append('\n');
        }
        return builder;
    }

    private void emitField(StringBuilder builder, Ast.FieldDecl field, int level, FieldContext context,
                           boolean deferInitializer, boolean forceStatic) {
        List<String> modifiers = new ArrayList<>(field.modifiers());
        if (context == FieldContext.INTERFACE) {
            modifiers.remove("private");
            modifiers.remove("protected");
            if (!modifiers.contains("public")) {
                modifiers.add(0, "public");
            }
            if (!modifiers.contains("static")) {
                modifiers.add("static");
            }
            if (!modifiers.contains("final")) {
                modifiers.add("final");
            }
        } else {
            ensureAccessible(modifiers);
            if (forceStatic && !modifiers.contains("static")) {
                modifiers.add("static");
            }
            if (!field.mutable() && !modifiers.contains("final")) {
                modifiers.add("final");
            }
        }
        builder.append(indent(level)).append(joinModifiers(modifiers));
        builder.append(emitType(field.type(), false)).append(' ').append(field.name());
        boolean allowInlineInitializer = field.initializer() != null && !deferInitializer;
        if (allowInlineInitializer) {
            builder.append(" = ").append(emitExpr(field.initializer().tokens()));
        }
        builder.append(";\n");
    }

    private void emitMethod(StringBuilder builder, Ast.MethodDecl method, int level, MemberContext context) {
        List<String> modifiers = new ArrayList<>(method.modifiers());
        if (method.override()) {
            builder.append(indent(level)).append("@Override\n");
        }
        switch (context) {
            case MODULE, OBJECT -> {
                ensureAccessible(modifiers);
                if (!modifiers.contains("static")) {
                    modifiers.add("static");
                }
            }
            case CLASS, RECORD -> ensureAccessible(modifiers);
            case INTERFACE -> {
                modifiers.remove("abstract");
                modifiers.remove("final");
                if (method.body() instanceof Ast.BlockBody || method.body() instanceof Ast.ExprBody) {
                    if (!modifiers.contains("static") && !modifiers.contains("private") && !modifiers.contains("default")) {
                        modifiers.add(0, "default");
                    }
                } else if (!modifiers.contains("private") && !modifiers.contains("static") && !modifiers.contains("public")) {
                    modifiers.add(0, "public");
                }
            }
        }

        builder.append(indent(level)).append(joinModifiers(modifiers));
        builder.append(emitType(method.returnType(), true)).append(' ')
                .append(method.name())
                .append('(')
                .append(joinParameters(method.params()))
                .append(')');

        if (method.body() instanceof Ast.EmptyBody) {
            builder.append(";\n");
            return;
        }

        builder.append(" {\n");
        if (method.body() instanceof Ast.ExprBody exprBody) {
            String expr = emitExpr(exprBody.expression().tokens());
            if (isVoidType(method.returnType())) {
                builder.append(indent(level + 1)).append(expr).append(";\n");
            } else {
                builder.append(indent(level + 1)).append("return ").append(expr).append(";\n");
            }
        } else if (method.body() instanceof Ast.BlockBody blockBody) {
            emitBlockContents(builder, blockBody.block(), level + 1);
        }
        builder.append(indent(level)).append("}\n");
    }

    private void emitBlockContents(StringBuilder builder, Ast.BlockStmt block, int level) {
        for (Ast.Stmt stmt : block.statements()) {
            emitStatement(builder, stmt, level);
        }
    }

    private void emitStatement(StringBuilder builder, Ast.Stmt stmt, int level) {
        switch (stmt) {
            case Ast.BlockStmt block -> {
                builder.append(indent(level)).append("{\n");
                emitBlockContents(builder, block, level + 1);
                builder.append(indent(level)).append("}\n");
            }
            case Ast.IfStmt ifStmt -> {
                builder.append(indent(level))
                        .append("if (")
                        .append(stripOuterParens(emitExpr(ifStmt.condition().tokens())))
                        .append(") ");
                emitInlineBlock(builder, ifStmt.thenBranch(), level);
                if (ifStmt.elseBranch() != null) {
                    if (ifStmt.elseBranch() instanceof Ast.IfStmt nestedIf) {
                        builder.append(indent(level)).append("else ");
                        emitNestedIf(builder, nestedIf, level);
                    } else if (ifStmt.elseBranch() instanceof Ast.BlockStmt elseBlock) {
                        builder.append(indent(level)).append("else ");
                        emitInlineBlock(builder, elseBlock, level);
                    }
                }
            }
            case Ast.WhileStmt whileStmt -> {
                builder.append(indent(level))
                        .append("while (")
                        .append(stripOuterParens(emitExpr(whileStmt.condition().tokens())))
                        .append(") ");
                emitInlineBlock(builder, whileStmt.body(), level);
            }
            case Ast.ForEachStmt forEach -> {
                String loopType = forEach.declaredType() == null ? "var" : emitType(forEach.declaredType(), false);
                builder.append(indent(level))
                        .append("for (")
                        .append(loopType)
                        .append(' ')
                        .append(forEach.variableName())
                        .append(" : ")
                        .append(emitExpr(forEach.iterable().tokens()))
                        .append(") ");
                emitInlineBlock(builder, forEach.body(), level);
            }
            case Ast.ForRawStmt forRaw -> {
                builder.append(indent(level))
                        .append("for (")
                        .append(forRaw.rawHeader())
                        .append(") ");
                emitInlineBlock(builder, forRaw.body(), level);
            }
            case Ast.ReturnStmt returnStmt -> {
                builder.append(indent(level)).append("return");
                if (returnStmt.expression() != null) {
                    builder.append(' ').append(emitExpr(returnStmt.expression().tokens()));
                }
                builder.append(";\n");
            }
            case Ast.ThrowStmt throwStmt -> builder.append(indent(level))
                    .append("throw ")
                    .append(emitExpr(throwStmt.expression().tokens()))
                    .append(";\n");
            case Ast.BreakStmt ignored -> builder.append(indent(level)).append("break;\n");
            case Ast.ContinueStmt ignored -> builder.append(indent(level)).append("continue;\n");
            case Ast.VarDeclStmt varDecl -> {
                builder.append(indent(level));
                if (varDecl.declaredType() != null) {
                    if (!varDecl.mutable()) {
                        builder.append("final ");
                    }
                    builder.append(emitType(varDecl.declaredType(), false));
                } else {
                    builder.append(varDecl.mutable() ? "var" : "final var");
                }
                builder.append(' ').append(varDecl.name());
                if (varDecl.initializer() != null) {
                    builder.append(" = ").append(emitExpr(varDecl.initializer().tokens()));
                }
                builder.append(";\n");
            }
            case Ast.ExprStmt exprStmt -> builder.append(indent(level))
                    .append(emitExpr(exprStmt.expression().tokens()))
                    .append(";\n");
        }
    }

    private void emitNestedIf(StringBuilder builder, Ast.IfStmt ifStmt, int level) {
        builder.append("if (")
                .append(stripOuterParens(emitExpr(ifStmt.condition().tokens())))
                .append(") ");
        emitInlineBlock(builder, ifStmt.thenBranch(), level);
        if (ifStmt.elseBranch() != null) {
            if (ifStmt.elseBranch() instanceof Ast.IfStmt nestedIf) {
                builder.append(indent(level)).append("else ");
                emitNestedIf(builder, nestedIf, level);
            } else if (ifStmt.elseBranch() instanceof Ast.BlockStmt elseBlock) {
                builder.append(indent(level)).append("else ");
                emitInlineBlock(builder, elseBlock, level);
            }
        }
    }

    private void emitInlineBlock(StringBuilder builder, Ast.BlockStmt block, int level) {
        builder.append("{\n");
        emitBlockContents(builder, block, level + 1);
        builder.append(indent(level)).append("}\n");
    }

    private String joinParameters(List<Ast.Param> params) {
        List<String> rendered = new ArrayList<>();
        for (Ast.Param param : params) {
            rendered.add(emitType(param.type(), false) + " " + param.name());
        }
        return String.join(", ", rendered);
    }

    private String joinRecordComponents(List<Ast.Param> components) {
        List<String> rendered = new ArrayList<>();
        for (Ast.Param component : components) {
            rendered.add(emitType(component.type(), false) + " " + component.name());
        }
        return String.join(", ", rendered);
    }

    private String joinTypes(List<String> types) {
        List<String> rendered = new ArrayList<>();
        for (String type : types) {
            rendered.add(emitType(type, false));
        }
        return String.join(", ", rendered);
    }

    public String emitType(String rawType, boolean allowVoid) {
        if (rawType == null || rawType.isBlank()) {
            return allowVoid ? "void" : "Object";
        }
        List<Token> tokens = Tokenizer.tokenize(rawType);
        List<String> out = new ArrayList<>();
        for (Token token : tokens) {
            if (token.type() == TokenType.EOF || token.type() == TokenType.NEWLINE) {
                continue;
            }
            if (token.type() == TokenType.IDENTIFIER) {
                out.add(mapTypeIdentifier(token.text(), allowVoid));
            } else {
                out.add(token.text());
            }
        }
        return joinTokens(out);
    }

    private String mapTypeIdentifier(String value, boolean allowVoid) {
        return switch (value) {
            case "Unit" -> allowVoid ? "void" : "Void";
            case "Any" -> "Object";
            case "Bool" -> "Boolean";
            case "Int" -> "Integer";
            case "Char" -> "Character";
            case "Str" -> "String";
            case "Seq" -> "Seq";
            case "Promise" -> "CompletableFuture";
            case "Future" -> "CompletableFuture";
            case "ScheduledExecutor" -> "ScheduledExecutorService";
            case "AtomicInt" -> "AtomicInteger";
            case "AtomicBool" -> "AtomicBoolean";
            case "AtomicRef" -> "AtomicReference";
            case "bool" -> "boolean";
            default -> value;
        };
    }

    public String emitExpr(List<Token> tokens) {
        List<Token> normalizedTokens = eraseLambdaParameterTypes(trimEof(tokens));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < normalizedTokens.size(); i++) {
            Token token = normalizedTokens.get(i);
            if (token.type() == TokenType.NEWLINE) {
                continue;
            }
            if (token.type() == TokenType.STRING) {
                out.add(translateStringLiteral(token.text()));
                continue;
            }
            if (token.type() == TokenType.IDENTIFIER) {
                String text = token.text();
                if (isBuiltinCall(text, normalizedTokens, i) && !isMemberAccess(normalizedTokens, i)) {
                    out.add(switch (text) {
                        case "println" -> "jaylang.lang.Jay.println";
                        case "print" -> "jaylang.lang.Jay.print";
                        case "list" -> "jaylang.lang.Jay.list";
                        case "mutableList" -> "jaylang.lang.Jay.mutableList";
                        case "set" -> "jaylang.lang.Jay.set";
                        case "range" -> "jaylang.lang.Jay.range";
                        case "seq" -> "jaylang.lang.Seq.of";
                        case "spawn" -> "jaylang.lang.JayThreads.spawn";
                        case "spawnVirtual" -> "jaylang.lang.JayThreads.spawnVirtual";
                        case "async" -> "jaylang.lang.JayThreads.async";
                        case "await" -> "jaylang.lang.JayThreads.await";
                        case "join" -> "jaylang.lang.JayThreads.join";
                        case "sleep" -> "jaylang.lang.JayThreads.sleep";
                        case "fixedPool" -> "jaylang.lang.JayThreads.fixedPool";
                        case "cachedPool" -> "jaylang.lang.JayThreads.cachedPool";
                        case "singlePool" -> "jaylang.lang.JayThreads.singlePool";
                        case "virtualPool" -> "jaylang.lang.JayThreads.virtualPool";
                        case "scheduledPool" -> "jaylang.lang.JayThreads.scheduledPool";
                        case "lock" -> "jaylang.lang.JayThreads.lock";
                        case "concurrentMap" -> "jaylang.lang.JayConcurrent.concurrentMap";
                        case "concurrentSet" -> "jaylang.lang.JayConcurrent.concurrentSet";
                        case "copyOnWriteList" -> "jaylang.lang.JayConcurrent.copyOnWriteList";
                        case "queue" -> "jaylang.lang.JayConcurrent.queue";
                        case "deque" -> "jaylang.lang.JayConcurrent.deque";
                        case "blockingQueue" -> "jaylang.lang.JayConcurrent.blockingQueue";
                        case "atomicInt" -> "jaylang.lang.JayConcurrent.atomicInt";
                        case "atomicLong" -> "jaylang.lang.JayConcurrent.atomicLong";
                        case "atomicBool" -> "jaylang.lang.JayConcurrent.atomicBool";
                        case "atomicRef" -> "jaylang.lang.JayConcurrent.atomicRef";
                        case "reentrantLock" -> "jaylang.lang.JayConcurrent.reentrantLock";
                        case "readWriteLock" -> "jaylang.lang.JayConcurrent.readWriteLock";
                        default -> text;
                    });
                    continue;
                }
                if (text.equals("and")) {
                    out.add("&&");
                    continue;
                }
                if (text.equals("or")) {
                    out.add("||");
                    continue;
                }
                if (text.equals("not")) {
                    out.add("!");
                    continue;
                }
                if (text.equals("is")) {
                    out.add("instanceof");
                    continue;
                }
                if (text.equals("nil")) {
                    out.add("null");
                    continue;
                }
                if (startsWithUppercase(text) && nextText(normalizedTokens, i).equals("(") && shouldInsertNew(normalizedTokens, i)) {
                    out.add("new");
                    out.add(text);
                    continue;
                }
            }
            out.add(token.text());
        }
        return joinTokens(out);
    }

    private List<Token> eraseLambdaParameterTypes(List<Token> tokens) {
        List<Token> normalized = new ArrayList<>();
        int index = 0;
        while (index < tokens.size()) {
            Token token = tokens.get(index);
            if ("(".equals(token.text())) {
                int close = findLambdaParameterListEnd(tokens, index);
                if (close > index && isLambdaArrowAfter(tokens, close)) {
                    normalized.add(token);
                    int cursor = index + 1;
                    while (cursor < close) {
                        Token current = tokens.get(cursor);
                        if (current.type() == TokenType.IDENTIFIER) {
                            normalized.add(current);
                            cursor++;
                            int next = nextSignificantIndex(tokens, cursor);
                            if (next >= 0 && next < close && ":".equals(tokens.get(next).text())) {
                                cursor = skipLambdaParameterType(tokens, next + 1, close);
                                continue;
                            }
                            continue;
                        }
                        if (current.type() == TokenType.NEWLINE || ",".equals(current.text())) {
                            normalized.add(current);
                        }
                        cursor++;
                    }
                    normalized.add(tokens.get(close));
                    index = close + 1;
                    continue;
                }
            }
            normalized.add(token);
            index++;
        }
        return normalized;
    }

    private int findLambdaParameterListEnd(List<Token> tokens, int openIndex) {
        int depth = 0;
        for (int i = openIndex; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.type() == TokenType.NEWLINE) {
                continue;
            }
            if ("(".equals(token.text())) {
                depth++;
            } else if (")".equals(token.text())) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private boolean isLambdaArrowAfter(List<Token> tokens, int closeIndex) {
        int next = nextSignificantIndex(tokens, closeIndex + 1);
        return next >= 0 && "->".equals(tokens.get(next).text());
    }

    private int skipLambdaParameterType(List<Token> tokens, int index, int closeIndex) {
        int angleDepth = 0;
        int bracketDepth = 0;
        int parenDepth = 0;
        int cursor = index;
        while (cursor < closeIndex) {
            Token token = tokens.get(cursor);
            if (token.type() == TokenType.NEWLINE) {
                cursor++;
                continue;
            }
            if (angleDepth == 0 && bracketDepth == 0 && parenDepth == 0 && (",".equals(token.text()) || ")".equals(token.text()))) {
                break;
            }
            if ("<".equals(token.text())) {
                angleDepth++;
            } else if (">".equals(token.text())) {
                angleDepth = Math.max(0, angleDepth - 1);
            } else if ("[".equals(token.text())) {
                bracketDepth++;
            } else if ("]".equals(token.text())) {
                bracketDepth = Math.max(0, bracketDepth - 1);
            } else if ("(".equals(token.text())) {
                parenDepth++;
            } else if (")".equals(token.text()) && parenDepth > 0) {
                parenDepth--;
            }
            cursor++;
        }
        return cursor;
    }

    private int nextSignificantIndex(List<Token> tokens, int index) {
        for (int i = index; i < tokens.size(); i++) {
            if (tokens.get(i).type() != TokenType.NEWLINE) {
                return i;
            }
        }
        return -1;
    }

    private boolean isBuiltinCall(String text, List<Token> tokens, int index) {
        if (!Set.of(
                "println", "print", "list", "mutableList", "set", "range", "seq",
                "spawn", "spawnVirtual", "async", "await", "join", "sleep",
                "fixedPool", "cachedPool", "singlePool", "virtualPool", "scheduledPool", "lock",
                "concurrentMap", "concurrentSet", "copyOnWriteList", "queue", "deque", "blockingQueue",
                "atomicInt", "atomicLong", "atomicBool", "atomicRef", "reentrantLock", "readWriteLock"
        ).contains(text)) {
            return false;
        }
        return nextText(tokens, index).equals("(");
    }

    private boolean isMemberAccess(List<Token> tokens, int index) {
        int previous = previousSignificantIndex(tokens, index - 1);
        return previous >= 0 && tokens.get(previous).text().equals(".");
    }

    private boolean shouldInsertNew(List<Token> tokens, int index) {
        int previous = previousSignificantIndex(tokens, index - 1);
        if (previous < 0) {
            return true;
        }
        String previousText = tokens.get(previous).text();
        return Set.of("(", "[", "{", ",", "=", "+", "-", "*", "/", "%", "&&", "||", "!", "?", ":",
                "return", "throw", "->", "new", "else", ";").contains(previousText)
                || tokens.get(previous).type() == TokenType.NEWLINE;
    }

    private int previousSignificantIndex(List<Token> tokens, int index) {
        for (int i = index; i >= 0; i--) {
            if (tokens.get(i).type() != TokenType.NEWLINE) {
                return i;
            }
        }
        return -1;
    }

    private String nextText(List<Token> tokens, int index) {
        for (int i = index + 1; i < tokens.size(); i++) {
            if (tokens.get(i).type() != TokenType.NEWLINE) {
                return tokens.get(i).text();
            }
        }
        return "";
    }

    private String translateStringLiteral(String literal) {
        if (!literal.contains("${")) {
            return literal;
        }
        String content = literal.substring(1, literal.length() - 1);
        List<String> parts = new ArrayList<>();
        StringBuilder plain = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '$' && i + 1 < content.length() && content.charAt(i + 1) == '{' && !isEscaped(content, i)) {
                if (!plain.isEmpty()) {
                    parts.add(quoteJavaString(decodeJavaEscapes(plain.toString())));
                    plain.setLength(0);
                }
                int end = findInterpolationEnd(content, i + 2);
                String expression = content.substring(i + 2, end);
                String rendered = emitExpr(trimEof(Tokenizer.tokenize(expression)));
                parts.add("(" + rendered + ")");
                i = end;
            } else {
                plain.append(ch);
            }
        }
        if (!plain.isEmpty()) {
            parts.add(quoteJavaString(decodeJavaEscapes(plain.toString())));
        }
        if (parts.isEmpty()) {
            return "\"\"";
        }
        return "(" + String.join(" + ", parts) + ")";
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
        throw new IllegalArgumentException("Unclosed string interpolation in: " + literalPreview(content));
    }

    private String literalPreview(String content) {
        return content.length() <= 40 ? content : content.substring(0, 40) + "...";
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
                case '"' -> decoded.append('"');
                case '\'' -> decoded.append('\'');
                case '\\' -> decoded.append('\\');
                case 'u' -> {
                    int end = Math.min(i + 4, value.length() - 1);
                    if (i + 4 <= value.length() - 1) {
                        String hex = value.substring(i + 1, i + 5);
                        decoded.append((char) Integer.parseInt(hex, 16));
                        i += 4;
                    } else {
                        decoded.append('u');
                    }
                }
                default -> decoded.append(next);
            }
        }
        return decoded.toString();
    }

    private String quoteJavaString(String value) {
        StringBuilder builder = new StringBuilder();
        builder.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '\\' -> builder.append("\\\\");
                case '"' -> builder.append("\\\"");
                case '\n' -> builder.append("\\n");
                case '\r' -> builder.append("\\r");
                case '\t' -> builder.append("\\t");
                case '\b' -> builder.append("\\b");
                case '\f' -> builder.append("\\f");
                default -> builder.append(ch);
            }
        }
        builder.append('"');
        return builder.toString();
    }

    private List<Token> trimEof(List<Token> tokens) {
        List<Token> trimmed = new ArrayList<>();
        for (Token token : tokens) {
            if (token.type() != TokenType.EOF && token.type() != TokenType.NEWLINE) {
                trimmed.add(token);
            }
        }
        return trimmed;
    }

    private String modifiersWithDefaultTopLevelAccess(List<String> modifiers) {
        List<String> values = new ArrayList<>(modifiers);
        ensureAccessible(values);
        return joinModifiers(values);
    }

    private List<String> forceFinal(List<String> modifiers) {
        List<String> values = new ArrayList<>(modifiers);
        if (!values.contains("final")) {
            values.add("final");
        }
        return values;
    }

    private void ensureAccessible(List<String> modifiers) {
        if (!modifiers.contains("public") && !modifiers.contains("private") && !modifiers.contains("protected")) {
            modifiers.add(0, "public");
        }
    }

    private String joinModifiers(List<String> modifiers) {
        if (modifiers.isEmpty()) {
            return "";
        }
        return String.join(" ", modifiers) + ' ';
    }

    private boolean isMainMethod(Ast.MethodDecl method, boolean implicitlyStatic) {
        if (!method.name().equals("main")) {
            return false;
        }
        boolean staticMethod = implicitlyStatic || method.modifiers().contains("static");
        if (!staticMethod) {
            return false;
        }
        if (!isVoidType(method.returnType())) {
            return false;
        }
        if (method.params().size() != 1) {
            return false;
        }
        String type = emitType(method.params().get(0).type(), false).replace(" ", "");
        return type.equals("String[]") || type.equals("java.lang.String[]");
    }

    private boolean isVoidType(String type) {
        String rendered = emitType(type, true).replace(" ", "");
        return rendered.equals("void") || rendered.equals("Void");
    }

    private String stripOuterParens(String value) {
        String trimmed = value.trim();
        if (trimmed.startsWith("(") && trimmed.endsWith(")")) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private boolean startsWithUppercase(String value) {
        return !value.isEmpty() && Character.isUpperCase(value.charAt(0));
    }

    private String indent(int level) {
        return "    ".repeat(Math.max(0, level));
    }

    private String joinTokens(List<String> tokens) {
        StringBuilder builder = new StringBuilder();
        String previous = null;
        for (String token : tokens) {
            if (token == null || token.isBlank()) {
                continue;
            }
            if (previous != null && needsSpace(previous, token)) {
                builder.append(' ');
            }
            builder.append(token);
            previous = token;
        }
        return builder.toString();
    }

    private boolean needsSpace(String previous, String current) {
        if (Set.of("(", "[", "{", ".", "::", "@").contains(previous)) {
            return false;
        }
        if (Set.of(")", "]", "}", ",", ";", ".", "::").contains(current)) {
            return false;
        }
        return true;
    }

    private enum FieldContext {
        CLASS,
        MODULE,
        OBJECT,
        INTERFACE,
        RECORD
    }

    private enum MemberContext {
        CLASS,
        MODULE,
        OBJECT,
        INTERFACE,
        RECORD
    }
}
