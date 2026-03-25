/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class HelperJavaEmitter {
    private final JavaEmitter syntax = new JavaEmitter();

    public List<GeneratedSource> emit(Ast.SourceFile sourceFile) {
        return emit(sourceFile, null);
    }

    public List<GeneratedSource> emit(Ast.SourceFile sourceFile, Set<String> ownerNames) {
        List<GeneratedSource> generated = new ArrayList<>();
        Set<String> localTypes = new LinkedHashSet<>();
        for (Ast.TopLevelType type : sourceFile.topLevelTypes()) {
            localTypes.add(type.name());
        }
        if (!sourceFile.moduleMembers().isEmpty()) {
            localTypes.add(sourceFile.moduleName());
        }

        for (Ast.TopLevelType type : sourceFile.topLevelTypes()) {
            OwnerInfo owner = OwnerInfo.from(sourceFile, type, localTypes);
            if (ownerNames != null && !ownerNames.contains(owner.simpleName())) {
                continue;
            }
            GeneratedSource helper = emitOwnerHelper(sourceFile, owner, type);
            if (helper != null) {
                generated.add(helper);
            }
        }
        if (!sourceFile.moduleMembers().isEmpty()) {
            OwnerInfo moduleOwner = OwnerInfo.forModule(sourceFile, localTypes);
            if (ownerNames == null || ownerNames.contains(moduleOwner.simpleName())) {
                GeneratedSource helper = emitModuleHelper(sourceFile, moduleOwner);
                if (helper != null) {
                    generated.add(helper);
                }
            }
        }
        return generated;
    }

    private GeneratedSource emitOwnerHelper(Ast.SourceFile file, OwnerInfo owner, Ast.TopLevelType sourceType) {
        StringBuilder helperBody = new StringBuilder();
        boolean emittedAny = false;

        int instanceFieldIndex = 0;
        int staticFieldIndex = 0;
        int methodIndex = 0;

        List<Ast.Member> members = owner.members();
        for (Ast.Member member : members) {
            if (member instanceof Ast.FieldDecl field) {
                boolean isStatic = owner.isImplicitlyStatic() || field.modifiers().contains("static") || owner.kind() == OwnerKind.INTERFACE;
                if (field.initializer() == null) {
                    continue;
                }
                helperBody.append('\n');
                emitFieldInitMethod(helperBody, owner, field, isStatic, isStatic ? staticFieldIndex++ : instanceFieldIndex++, 2);
                emittedAny = true;
            } else if (member instanceof Ast.MethodDecl method) {
                if (method.body() instanceof Ast.EmptyBody) {
                    methodIndex++;
                    continue;
                }
                helperBody.append('\n');
                emitMethodHelper(helperBody, owner, method, methodIndex, 2);
                emittedAny = true;
                methodIndex++;
            }
        }

        if (!emittedAny) {
            return null;
        }

        StringBuilder builder = helperPreamble(file, owner);
        emitOwnerNestStub(builder, owner, sourceType, helperBody.toString());
        return GeneratedSource.nestHelperStub(file.packageName(), owner.nestSourceSimpleName(), owner.simpleName(), builder.toString());
    }

    private GeneratedSource emitModuleHelper(Ast.SourceFile file, OwnerInfo owner) {
        StringBuilder helperBody = new StringBuilder();
        boolean emittedAny = false;

        int staticFieldIndex = 0;
        int methodIndex = 0;
        for (Ast.Member member : file.moduleMembers()) {
            if (member instanceof Ast.FieldDecl field) {
                if (field.initializer() == null) {
                    continue;
                }
                helperBody.append('\n');
                emitFieldInitMethod(helperBody, owner, field, true, staticFieldIndex++, 2);
                emittedAny = true;
            } else if (member instanceof Ast.MethodDecl method) {
                if (method.body() instanceof Ast.EmptyBody) {
                    methodIndex++;
                    continue;
                }
                helperBody.append('\n');
                emitMethodHelper(helperBody, owner, method, methodIndex, 2);
                emittedAny = true;
                methodIndex++;
            }
        }

        if (!emittedAny) {
            return null;
        }

        StringBuilder builder = helperPreamble(file, owner);
        emitModuleNestStub(builder, owner, file.moduleMembers(), helperBody.toString());
        return GeneratedSource.nestHelperStub(file.packageName(), owner.nestSourceSimpleName(), owner.simpleName(), builder.toString());
    }

    private void emitOwnerNestStub(StringBuilder builder, OwnerInfo owner, Ast.TopLevelType sourceType, String helperBody) {
        switch (sourceType) {
            case Ast.ClassDecl classDecl -> emitClassNestStub(builder, owner, classDecl, helperBody);
            case Ast.InterfaceDecl interfaceDecl -> emitInterfaceNestStub(builder, owner, interfaceDecl, helperBody);
            case Ast.RecordDecl recordDecl -> emitRecordNestStub(builder, owner, recordDecl, helperBody);
            case Ast.ObjectDecl objectDecl -> emitObjectNestStub(builder, owner, objectDecl, helperBody);
        }
    }

    private void emitClassNestStub(StringBuilder builder, OwnerInfo owner, Ast.ClassDecl decl, String helperBody) {
        builder.append("class ").append(owner.simpleName()).append(" {\n");
        for (Ast.Param param : decl.constructorParams()) {
            emitFieldStub(builder, List.of(), param.type(), param.name(), false, !param.mutable(), 1, false);
        }
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                emitFieldStub(builder, field.modifiers(), field.type(), field.name(), false, !field.mutable(), 1, false);
            }
        }
        builder.append('\n');
        emitConstructorStub(builder, owner.simpleName(), decl.constructorParams(), 1, false);
        emitMethodStubs(builder, owner, decl.members(), 1);
        emitNestedHelperClass(builder, helperBody, 1, false);
        builder.append("}\n");
    }

    private void emitInterfaceNestStub(StringBuilder builder, OwnerInfo owner, Ast.InterfaceDecl decl, String helperBody) {
        builder.append("interface ").append(owner.simpleName()).append(" {\n");
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                emitFieldStub(builder, field.modifiers(), field.type(), field.name(), true, true, 1, true);
            }
        }
        emitMethodStubs(builder, owner, decl.members(), 1);
        emitNestedHelperClass(builder, helperBody, 1, true);
        builder.append("}\n");
    }

    private void emitRecordNestStub(StringBuilder builder, OwnerInfo owner, Ast.RecordDecl decl, String helperBody) {
        builder.append("class ").append(owner.simpleName()).append(" {\n");
        for (Ast.Param component : decl.components()) {
            emitFieldStub(builder, List.of("private", "final"), component.type(), component.name(), false, true, 1, false);
        }
        for (Ast.Param component : decl.components()) {
            emitRecordAccessorStub(builder, component, 1);
        }
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                emitFieldStub(builder, field.modifiers(), field.type(), field.name(), true, !field.mutable(), 1, false);
            }
        }
        builder.append('\n');
        emitConstructorStub(builder, owner.simpleName(), decl.components(), 1, false);
        emitMethodStubs(builder, owner, decl.members(), 1);
        emitNestedHelperClass(builder, helperBody, 1, false);
        builder.append("}\n");
    }

    private void emitObjectNestStub(StringBuilder builder, OwnerInfo owner, Ast.ObjectDecl decl, String helperBody) {
        builder.append("class ").append(owner.simpleName()).append(" {\n");
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                emitFieldStub(builder, field.modifiers(), field.type(), field.name(), true, !field.mutable(), 1, false);
            }
        }
        builder.append('\n');
        builder.append(indent(1)).append("private ").append(owner.simpleName()).append("() {}\n");
        emitMethodStubs(builder, owner, decl.members(), 1);
        emitNestedHelperClass(builder, helperBody, 1, false);
        builder.append("}\n");
    }

    private void emitModuleNestStub(StringBuilder builder, OwnerInfo owner, List<Ast.Member> members, String helperBody) {
        builder.append("class ").append(owner.simpleName()).append(" {\n");
        for (Ast.Member member : members) {
            if (member instanceof Ast.FieldDecl field) {
                emitFieldStub(builder, field.modifiers(), field.type(), field.name(), true, !field.mutable(), 1, false);
            }
        }
        builder.append('\n');
        builder.append(indent(1)).append("private ").append(owner.simpleName()).append("() {}\n");
        emitMethodStubs(builder, owner, members, 1);
        emitNestedHelperClass(builder, helperBody, 1, false);
        builder.append("}\n");
    }

    private void emitFieldStub(StringBuilder builder,
                               List<String> modifiers,
                               String type,
                               String name,
                               boolean forceStatic,
                               boolean forceFinal,
                               int level,
                               boolean interfaceOwner) {
        builder.append(indent(level));
        String prefix = interfaceOwner
                ? "public static final"
                : stubFieldModifiers(modifiers, forceStatic, forceFinal);
        if (!prefix.isBlank()) {
            builder.append(prefix).append(' ');
        }
        builder.append(syntax.emitType(type, false)).append(' ').append(name);
        String defaultValue = defaultValue(type, false);
        if (defaultValue != null) {
            builder.append(" = ").append(defaultValue);
        }
        builder.append(";\n");
    }

    private void emitConstructorStub(StringBuilder builder, String simpleName, List<Ast.Param> params, int level, boolean privateConstructor) {
        builder.append(indent(level));
        if (privateConstructor) {
            builder.append("private ");
        }
        builder.append(simpleName).append('(');
        List<String> rendered = new ArrayList<>();
        for (Ast.Param param : params) {
            rendered.add(syntax.emitType(param.type(), false) + " " + param.name());
        }
        builder.append(String.join(", ", rendered)).append(") {}\n");
    }

    private void emitRecordAccessorStub(StringBuilder builder, Ast.Param component, int level) {
        builder.append(indent(level))
                .append(syntax.emitType(component.type(), false))
                .append(' ')
                .append(component.name())
                .append("() { return ")
                .append(defaultValue(component.type(), false))
                .append("; }\n");
    }

    private void emitMethodStubs(StringBuilder builder, OwnerInfo owner, List<Ast.Member> members, int level) {
        for (Ast.Member member : members) {
            if (member instanceof Ast.MethodDecl method) {
                emitMethodStub(builder, owner, method, level);
            }
        }
    }

    private void emitMethodStub(StringBuilder builder, OwnerInfo owner, Ast.MethodDecl method, int level) {
        builder.append(indent(level));
        String prefix = stubMethodModifiers(owner, method);
        if (!prefix.isBlank()) {
            builder.append(prefix).append(' ');
        }
        builder.append(syntax.emitType(method.returnType(), true))
                .append(' ')
                .append(method.name())
                .append('(');
        List<String> params = new ArrayList<>();
        for (Ast.Param param : method.params()) {
            params.add(syntax.emitType(param.type(), false) + " " + param.name());
        }
        builder.append(String.join(", ", params)).append(") {");
        String defaultValue = defaultValue(method.returnType(), true);
        if (defaultValue != null) {
            builder.append(" return ").append(defaultValue).append(';');
        }
        builder.append(" }\n");
    }

    private String stubFieldModifiers(List<String> modifiers, boolean forceStatic, boolean forceFinal) {
        List<String> values = new ArrayList<>();
        if (modifiers.contains("public")) {
            values.add("public");
        } else if (modifiers.contains("private")) {
            values.add("private");
        } else if (modifiers.contains("protected")) {
            values.add("protected");
        }
        if (forceStatic || modifiers.contains("static")) {
            values.add("static");
        }
        if (forceFinal || modifiers.contains("final")) {
            values.add("final");
        }
        if (modifiers.contains("volatile")) {
            values.add("volatile");
        }
        if (modifiers.contains("transient")) {
            values.add("transient");
        }
        return String.join(" ", values);
    }

    private String stubMethodModifiers(OwnerInfo owner, Ast.MethodDecl method) {
        if (owner.kind() == OwnerKind.INTERFACE) {
            if (method.modifiers().contains("static")) {
                return "static";
            }
            if (method.modifiers().contains("private")) {
                return "private";
            }
            return "default";
        }
        List<String> values = new ArrayList<>();
        if (method.modifiers().contains("public")) {
            values.add("public");
        } else if (method.modifiers().contains("private")) {
            values.add("private");
        } else if (method.modifiers().contains("protected")) {
            values.add("protected");
        }
        if (owner.isImplicitlyStatic() || method.modifiers().contains("static")) {
            values.add("static");
        }
        if (method.modifiers().contains("final")) {
            values.add("final");
        }
        if (method.modifiers().contains("synchronized")) {
            values.add("synchronized");
        }
        if (method.modifiers().contains("strictfp")) {
            values.add("strictfp");
        }
        return String.join(" ", values);
    }

    private String defaultValue(String type, boolean allowVoid) {
        String rendered = syntax.emitType(type, allowVoid).replace(" ", "");
        String normalized = rendered.contains("<") ? rendered.substring(0, rendered.indexOf('<')) : rendered;
        return switch (normalized) {
            case "void", "Void" -> null;
            case "boolean", "Boolean" -> "false";
            case "byte", "short", "int", "Byte", "Short", "Integer" -> "0";
            case "long", "Long" -> "0L";
            case "float", "Float" -> "0.0f";
            case "double", "Double" -> "0.0d";
            case "char", "Character" -> "'\\0'";
            default -> "null";
        };
    }

    private void emitNestedHelperClass(StringBuilder builder, String helperBody, int level, boolean interfaceOwner) {
        builder.append('\n');
        builder.append(indent(level)).append(interfaceOwner ? "public static final class JlBody {\n" : "static final class JlBody {\n");
        builder.append(indent(level + 1)).append("private JlBody() {}\n");
        builder.append(helperBody);
        builder.append(indent(level)).append("}\n");
    }

    private void emitFieldInitMethod(StringBuilder builder, OwnerInfo owner, Ast.FieldDecl field, boolean isStatic, int helperIndex, int level) {
        Scope scope = new Scope();
        builder.append(indent(level)).append("public static ")
                .append(syntax.emitType(field.type(), false))
                .append(' ')
                .append(fieldHelperName(isStatic, helperIndex))
                .append('(');
        if (!isStatic) {
            builder.append(owner.simpleName()).append(" ").append(owner.selfName());
            scope.declare(owner.selfName());
        }
        builder.append(") {\n");
        builder.append(indent(level + 1)).append("return ")
                .append(renderExpression(field.initializer(), owner, !isStatic, scope))
                .append(";\n");
        builder.append(indent(level)).append("}\n");
    }

    private void emitMethodHelper(StringBuilder builder, OwnerInfo owner, Ast.MethodDecl method, int helperIndex, int level) {
        boolean instanceContext = !owner.isImplicitlyStatic() && !method.modifiers().contains("static");
        Scope scope = new Scope();
        builder.append(indent(level)).append("public static ")
                .append(syntax.emitType(method.returnType(), true))
                .append(' ')
                .append(methodHelperName(helperIndex))
                .append('(');
        List<String> params = new ArrayList<>();
        if (instanceContext) {
            params.add(owner.simpleName() + " " + owner.selfName());
            scope.declare(owner.selfName());
        }
        for (Ast.Param param : method.params()) {
            params.add(syntax.emitType(param.type(), false) + " " + param.name());
            scope.declare(param.name());
        }
        builder.append(String.join(", ", params));
        builder.append(") {\n");
        if (method.body() instanceof Ast.ExprBody exprBody) {
            String expr = renderExpression(exprBody.expression(), owner, instanceContext, scope);
            if (isVoidType(method.returnType())) {
                builder.append(indent(level + 1)).append(expr).append(";\n");
            } else {
                builder.append(indent(level + 1)).append("return ").append(expr).append(";\n");
            }
        } else if (method.body() instanceof Ast.BlockBody blockBody) {
            emitBlockContents(builder, blockBody.block(), owner, instanceContext, scope, level + 1);
        }
        builder.append(indent(level)).append("}\n");
    }

    private void emitBlockContents(StringBuilder builder, Ast.BlockStmt block, OwnerInfo owner, boolean instanceContext, Scope scope, int level) {
        Scope blockScope = scope.child();
        for (Ast.Stmt stmt : block.statements()) {
            emitStatement(builder, stmt, owner, instanceContext, blockScope, level);
        }
    }

    private void emitStatement(StringBuilder builder, Ast.Stmt stmt, OwnerInfo owner, boolean instanceContext, Scope scope, int level) {
        switch (stmt) {
            case Ast.BlockStmt block -> {
                builder.append(indent(level)).append("{\n");
                emitBlockContents(builder, block, owner, instanceContext, scope, level + 1);
                builder.append(indent(level)).append("}\n");
            }
            case Ast.IfStmt ifStmt -> {
                builder.append(indent(level)).append("if (")
                        .append(stripOuterParens(renderExpression(ifStmt.condition(), owner, instanceContext, scope)))
                        .append(") ");
                emitInlineBlock(builder, ifStmt.thenBranch(), owner, instanceContext, scope, level);
                if (ifStmt.elseBranch() != null) {
                    builder.append(indent(level)).append("else ");
                    if (ifStmt.elseBranch() instanceof Ast.BlockStmt elseBlock) {
                        emitInlineBlock(builder, elseBlock, owner, instanceContext, scope, level);
                    } else if (ifStmt.elseBranch() instanceof Ast.IfStmt nestedIf) {
                        builder.append("{\n");
                        emitStatement(builder, nestedIf, owner, instanceContext, scope, level + 1);
                        builder.append(indent(level)).append("}\n");
                    }
                }
            }
            case Ast.WhileStmt whileStmt -> {
                builder.append(indent(level)).append("while (")
                        .append(stripOuterParens(renderExpression(whileStmt.condition(), owner, instanceContext, scope)))
                        .append(") ");
                emitInlineBlock(builder, whileStmt.body(), owner, instanceContext, scope, level);
            }
            case Ast.ForEachStmt forEachStmt -> {
                builder.append(indent(level)).append("for (")
                        .append(forEachStmt.declaredType() == null ? "var" : syntax.emitType(forEachStmt.declaredType(), false))
                        .append(' ')
                        .append(forEachStmt.variableName())
                        .append(" : ")
                        .append(renderExpression(forEachStmt.iterable(), owner, instanceContext, scope))
                        .append(") ");
                Scope loopScope = scope.child();
                loopScope.declare(forEachStmt.variableName());
                emitInlineBlock(builder, forEachStmt.body(), owner, instanceContext, loopScope, level);
            }
            case Ast.ForRawStmt forRawStmt -> {
                builder.append(indent(level)).append("for (")
                        .append(forRawStmt.rawHeader())
                        .append(") ");
                emitInlineBlock(builder, forRawStmt.body(), owner, instanceContext, scope, level);
            }
            case Ast.ReturnStmt returnStmt -> {
                builder.append(indent(level)).append("return");
                if (returnStmt.expression() != null) {
                    builder.append(' ').append(renderExpression(returnStmt.expression(), owner, instanceContext, scope));
                }
                builder.append(";\n");
            }
            case Ast.ThrowStmt throwStmt -> builder.append(indent(level)).append("throw ")
                    .append(renderExpression(throwStmt.expression(), owner, instanceContext, scope))
                    .append(";\n");
            case Ast.BreakStmt ignored -> builder.append(indent(level)).append("break;\n");
            case Ast.ContinueStmt ignored -> builder.append(indent(level)).append("continue;\n");
            case Ast.VarDeclStmt varDeclStmt -> {
                builder.append(indent(level));
                if (varDeclStmt.declaredType() != null) {
                    if (!varDeclStmt.mutable()) {
                        builder.append("final ");
                    }
                    builder.append(syntax.emitType(varDeclStmt.declaredType(), false));
                } else {
                    builder.append(varDeclStmt.mutable() ? "var" : "final var");
                }
                builder.append(' ').append(varDeclStmt.name());
                if (varDeclStmt.initializer() != null) {
                    builder.append(" = ").append(renderExpression(varDeclStmt.initializer(), owner, instanceContext, scope));
                }
                builder.append(";\n");
                scope.declare(varDeclStmt.name());
            }
            case Ast.ExprStmt exprStmt -> builder.append(indent(level))
                    .append(renderExpression(exprStmt.expression(), owner, instanceContext, scope))
                    .append(";\n");
        }
    }

    private void emitInlineBlock(StringBuilder builder, Ast.BlockStmt block, OwnerInfo owner, boolean instanceContext, Scope scope, int level) {
        builder.append("{\n");
        emitBlockContents(builder, block, owner, instanceContext, scope, level + 1);
        builder.append(indent(level)).append("}\n");
    }

    private String renderExpression(Ast.Expr expression, OwnerInfo owner, boolean instanceContext, Scope scope) {
        if (expression == null) {
            return "";
        }
        return syntax.emitExpr(rewriteTokens(expression.tokens(), owner, instanceContext, scope));
    }

    private List<Token> rewriteTokens(List<Token> tokens, OwnerInfo owner, boolean instanceContext, Scope scope) {
        List<Token> rewritten = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (token.type() == Token.TokenType.STRING && token.text().contains("${")) {
                rewritten.add(new Token(Token.TokenType.STRING, rewriteStringLiteral(token.text(), owner, instanceContext, scope), token.line(), token.column()));
                continue;
            }
            if (token.type() != Token.TokenType.IDENTIFIER) {
                rewritten.add(token);
                continue;
            }
            String text = token.text();
            if (text.equals("this") && instanceContext) {
                rewritten.add(copy(token, owner.selfName()));
                continue;
            }
            if (text.equals("super")) {
                rewritten.add(token);
                continue;
            }
            if (scope.contains(text) || isQualifiedAccess(tokens, i)) {
                rewritten.add(token);
                continue;
            }
            String next = nextText(tokens, i);
            if (instanceContext && owner.recordAccessorFields().contains(text) && !next.equals("(")) {
                rewritten.add(copy(token, owner.selfName()));
                rewritten.add(symbol(token, "."));
                rewritten.add(copy(token, text));
                rewritten.add(symbol(token, "("));
                rewritten.add(symbol(token, ")"));
                continue;
            }
            if (instanceContext && owner.instanceFields().contains(text)) {
                rewritten.add(copy(token, owner.selfName()));
                rewritten.add(symbol(token, "."));
                rewritten.add(copy(token, text));
                continue;
            }
            if (instanceContext && owner.instanceMethods().contains(text) && next.equals("(")) {
                rewritten.add(copy(token, owner.selfName()));
                rewritten.add(symbol(token, "."));
                rewritten.add(copy(token, text));
                continue;
            }
            if (owner.staticFields().contains(text) || (owner.staticMethods().contains(text) && next.equals("("))) {
                rewritten.add(copy(token, owner.simpleName()));
                rewritten.add(symbol(token, "."));
                rewritten.add(copy(token, text));
                continue;
            }
            rewritten.add(token);
        }
        return rewritten;
    }

    private boolean isQualifiedAccess(List<Token> tokens, int index) {
        for (int i = index - 1; i >= 0; i--) {
            if (tokens.get(i).type() == Token.TokenType.NEWLINE) {
                continue;
            }
            return tokens.get(i).text().equals(".") || tokens.get(i).text().equals("::");
        }
        return false;
    }

    private String rewriteStringLiteral(String literal, OwnerInfo owner, boolean instanceContext, Scope scope) {
        String content = literal.substring(1, literal.length() - 1);
        StringBuilder builder = new StringBuilder();
        builder.append('"');
        int start = 0;
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '$' && i + 1 < content.length() && content.charAt(i + 1) == '{' && !isEscaped(content, i)) {
                builder.append(content, start, i);
                int end = findInterpolationEnd(content, i + 2);
                String expression = content.substring(i + 2, end);
                List<Token> inner = trimEof(Tokenizer.tokenize(expression));
                List<Token> rewritten = rewriteTokens(inner, owner, instanceContext, scope);
                builder.append("${").append(joinTokenTexts(rewritten)).append('}');
                i = end;
                start = end + 1;
            }
        }
        builder.append(content.substring(start));
        builder.append('"');
        return builder.toString();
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
        throw new IllegalArgumentException("Unclosed string interpolation: " + literalPreview(content));
    }

    private String literalPreview(String content) {
        return content.length() <= 40 ? content : content.substring(0, 40) + "...";
    }

    private List<Token> trimEof(List<Token> tokens) {
        List<Token> result = new ArrayList<>();
        for (Token token : tokens) {
            if (token.type() != Token.TokenType.EOF && token.type() != Token.TokenType.NEWLINE) {
                result.add(token);
            }
        }
        return result;
    }

    private String joinTokenTexts(List<Token> tokens) {
        StringBuilder builder = new StringBuilder();
        Token previous = null;
        for (Token token : tokens) {
            if (token.type() == Token.TokenType.NEWLINE || token.type() == Token.TokenType.EOF) {
                continue;
            }
            if (previous != null && needsSpace(previous.text(), token.text())) {
                builder.append(' ');
            }
            builder.append(token.text());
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

    private String nextText(List<Token> tokens, int index) {
        for (int i = index + 1; i < tokens.size(); i++) {
            if (tokens.get(i).type() != Token.TokenType.NEWLINE) {
                return tokens.get(i).text();
            }
        }
        return "";
    }

    private StringBuilder helperPreamble(Ast.SourceFile file, OwnerInfo owner) {
        StringBuilder builder = new StringBuilder();
        builder.append("/**\n * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.\n */\n");
        builder.append("// Generated by JayLang direct backend\n");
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
        if (!file.moduleMembers().isEmpty() && !file.moduleName().equals(owner.simpleName())) {
            String moduleFqcn = file.packageName() == null || file.packageName().isBlank()
                    ? file.moduleName()
                    : file.packageName() + "." + file.moduleName();
            imports.add("import static " + moduleFqcn + ".*;");
        }
        for (String value : imports) {
            builder.append(value).append('\n');
        }
        builder.append('\n');
        return builder;
    }

    private boolean isVoidType(String type) {
        String rendered = syntax.emitType(type, true).replace(" ", "");
        return rendered.equals("void") || rendered.equals("Void");
    }

    public String methodHelperName(int index) {
        return "__m$" + index;
    }

    public String fieldHelperName(boolean isStatic, int index) {
        return (isStatic ? "__sf$" : "__if$") + index;
    }

    private Token copy(Token source, String text) {
        return new Token(source.type(), text, source.line(), source.column());
    }

    private Token symbol(Token source, String text) {
        return new Token(Token.TokenType.SYMBOL, text, source.line(), source.column());
    }

    private String stripOuterParens(String value) {
        String trimmed = value.trim();
        if (trimmed.startsWith("(") && trimmed.endsWith(")")) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    private String indent(int level) {
        return "    ".repeat(Math.max(0, level));
    }

    private record OwnerInfo(
            OwnerKind kind,
            Ast.SourceFile file,
            String simpleName,
            String helperSimpleName,
            List<Ast.Member> members,
            Set<String> instanceFields,
            Set<String> recordAccessorFields,
            Set<String> staticFields,
            Set<String> instanceMethods,
            Set<String> staticMethods,
            Set<String> localTypes
    ) {
        static OwnerInfo from(Ast.SourceFile file, Ast.TopLevelType type, Set<String> localTypes) {
            return switch (type) {
                case Ast.ClassDecl classDecl -> fromClass(file, classDecl, localTypes);
                case Ast.InterfaceDecl interfaceDecl -> fromInterface(file, interfaceDecl, localTypes);
                case Ast.RecordDecl recordDecl -> fromRecord(file, recordDecl, localTypes);
                case Ast.ObjectDecl objectDecl -> fromObject(file, objectDecl, localTypes);
            };
        }

        static OwnerInfo forModule(Ast.SourceFile file, Set<String> localTypes) {
            Set<String> staticFields = new LinkedHashSet<>();
            Set<String> staticMethods = new LinkedHashSet<>();
            for (Ast.Member member : file.moduleMembers()) {
                if (member instanceof Ast.FieldDecl field) {
                    staticFields.add(field.name());
                } else if (member instanceof Ast.MethodDecl method) {
                    staticMethods.add(method.name());
                }
            }
            return new OwnerInfo(
                    OwnerKind.MODULE,
                    file,
                    file.moduleName(),
                    file.moduleName() + "$JlBody",
                    file.moduleMembers(),
                    Set.of(),
                    Set.of(),
                    staticFields,
                    Set.of(),
                    staticMethods,
                    localTypes
            );
        }

        static OwnerInfo fromClass(Ast.SourceFile file, Ast.ClassDecl decl, Set<String> localTypes) {
            Set<String> instanceFields = new LinkedHashSet<>();
            Set<String> staticFields = new LinkedHashSet<>();
            Set<String> instanceMethods = new LinkedHashSet<>();
            Set<String> staticMethods = new LinkedHashSet<>();
            for (Ast.Param param : decl.constructorParams()) {
                instanceFields.add(param.name());
            }
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    if (field.modifiers().contains("static")) {
                        staticFields.add(field.name());
                    } else {
                        instanceFields.add(field.name());
                    }
                } else if (member instanceof Ast.MethodDecl method) {
                    if (method.modifiers().contains("static")) {
                        staticMethods.add(method.name());
                    } else {
                        instanceMethods.add(method.name());
                    }
                }
            }
            return new OwnerInfo(OwnerKind.CLASS, file, decl.name(), decl.name() + "$JlBody", decl.members(), instanceFields, Set.of(), staticFields, instanceMethods, staticMethods, localTypes);
        }

        static OwnerInfo fromInterface(Ast.SourceFile file, Ast.InterfaceDecl decl, Set<String> localTypes) {
            Set<String> staticFields = new LinkedHashSet<>();
            Set<String> instanceMethods = new LinkedHashSet<>();
            Set<String> staticMethods = new LinkedHashSet<>();
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    staticFields.add(field.name());
                } else if (member instanceof Ast.MethodDecl method) {
                    if (method.modifiers().contains("static") || method.modifiers().contains("private")) {
                        staticMethods.add(method.name());
                    } else {
                        instanceMethods.add(method.name());
                    }
                }
            }
            return new OwnerInfo(OwnerKind.INTERFACE, file, decl.name(), decl.name() + "$JlBody", decl.members(), Set.of(), Set.of(), staticFields, instanceMethods, staticMethods, localTypes);
        }

        static OwnerInfo fromRecord(Ast.SourceFile file, Ast.RecordDecl decl, Set<String> localTypes) {
            Set<String> componentNames = new LinkedHashSet<>();
            Set<String> staticFields = new LinkedHashSet<>();
            Set<String> instanceMethods = new LinkedHashSet<>();
            Set<String> staticMethods = new LinkedHashSet<>();
            for (Ast.Param component : decl.components()) {
                componentNames.add(component.name());
                instanceMethods.add(component.name());
            }
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    staticFields.add(field.name());
                } else if (member instanceof Ast.MethodDecl method) {
                    if (method.modifiers().contains("static")) {
                        staticMethods.add(method.name());
                    } else {
                        instanceMethods.add(method.name());
                    }
                }
            }
            return new OwnerInfo(OwnerKind.RECORD, file, decl.name(), decl.name() + "$JlBody", decl.members(), componentNames, componentNames, staticFields, instanceMethods, staticMethods, localTypes);
        }

        static OwnerInfo fromObject(Ast.SourceFile file, Ast.ObjectDecl decl, Set<String> localTypes) {
            Set<String> staticFields = new LinkedHashSet<>();
            Set<String> staticMethods = new LinkedHashSet<>();
            for (Ast.Member member : decl.members()) {
                if (member instanceof Ast.FieldDecl field) {
                    staticFields.add(field.name());
                } else if (member instanceof Ast.MethodDecl method) {
                    staticMethods.add(method.name());
                }
            }
            return new OwnerInfo(OwnerKind.OBJECT, file, decl.name(), decl.name() + "$JlBody", decl.members(), Set.of(), Set.of(), staticFields, Set.of(), staticMethods, localTypes);
        }

        boolean isImplicitlyStatic() {
            return kind == OwnerKind.OBJECT || kind == OwnerKind.MODULE;
        }

        String selfName() {
            return "__jl$self";
        }

        String nestSourceSimpleName() {
            return simpleName + "$JlNest";
        }
    }

    private enum OwnerKind {
        CLASS,
        INTERFACE,
        RECORD,
        OBJECT,
        MODULE
    }

    private static final class Scope {
        private final Deque<Set<String>> frames = new ArrayDeque<>();

        private Scope() {
            frames.push(new LinkedHashSet<>());
        }

        private Scope(Deque<Set<String>> source) {
            for (Set<String> frame : source) {
                frames.addLast(new LinkedHashSet<>(frame));
            }
        }

        void declare(String name) {
            frames.peek().add(name);
        }

        boolean contains(String name) {
            for (Set<String> frame : frames) {
                if (frame.contains(name)) {
                    return true;
                }
            }
            return false;
        }

        Scope child() {
            Scope scope = new Scope(frames);
            scope.frames.push(new LinkedHashSet<>());
            return scope;
        }
    }
}
