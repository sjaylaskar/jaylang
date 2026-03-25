/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.ArrayList;
import java.util.List;

public final class JayOptimizer {
    private final ConstantFolder constantFolder = new ConstantFolder();

    public Ast.SourceFile optimize(Ast.SourceFile sourceFile) {
        List<Ast.TopLevelType> types = new ArrayList<>();
        for (Ast.TopLevelType type : sourceFile.topLevelTypes()) {
            types.add(optimizeType(type));
        }
        List<Ast.Member> moduleMembers = new ArrayList<>();
        for (Ast.Member member : sourceFile.moduleMembers()) {
            moduleMembers.add(optimizeMember(member));
        }
        return new Ast.SourceFile(
                sourceFile.packageName(),
                sourceFile.imports(),
                types,
                moduleMembers,
                sourceFile.moduleName(),
                sourceFile.originalFileName()
        );
    }

    private Ast.TopLevelType optimizeType(Ast.TopLevelType type) {
        return switch (type) {
            case Ast.ClassDecl classDecl -> new Ast.ClassDecl(
                    classDecl.modifiers(),
                    classDecl.name(),
                    classDecl.constructorParams(),
                    classDecl.extendsType(),
                    classDecl.implementsTypes(),
                    optimizeMembers(classDecl.members())
            );
            case Ast.InterfaceDecl interfaceDecl -> new Ast.InterfaceDecl(
                    interfaceDecl.modifiers(),
                    interfaceDecl.name(),
                    interfaceDecl.extendsTypes(),
                    optimizeMembers(interfaceDecl.members())
            );
            case Ast.RecordDecl recordDecl -> new Ast.RecordDecl(
                    recordDecl.modifiers(),
                    recordDecl.name(),
                    recordDecl.components(),
                    recordDecl.implementsTypes(),
                    optimizeMembers(recordDecl.members())
            );
            case Ast.ObjectDecl objectDecl -> new Ast.ObjectDecl(
                    objectDecl.modifiers(),
                    objectDecl.name(),
                    optimizeMembers(objectDecl.members())
            );
        };
    }

    private List<Ast.Member> optimizeMembers(List<Ast.Member> members) {
        List<Ast.Member> optimized = new ArrayList<>();
        for (Ast.Member member : members) {
            optimized.add(optimizeMember(member));
        }
        return optimized;
    }

    private Ast.Member optimizeMember(Ast.Member member) {
        return switch (member) {
            case Ast.FieldDecl field -> new Ast.FieldDecl(
                    field.modifiers(),
                    field.mutable(),
                    field.name(),
                    field.type(),
                    optimizeExpr(field.initializer())
            );
            case Ast.MethodDecl method -> new Ast.MethodDecl(
                    method.modifiers(),
                    method.override(),
                    method.name(),
                    method.params(),
                    method.returnType(),
                    optimizeBody(method.body())
            );
        };
    }

    private Ast.MethodBody optimizeBody(Ast.MethodBody body) {
        return switch (body) {
            case Ast.EmptyBody ignored -> new Ast.EmptyBody();
            case Ast.ExprBody exprBody -> new Ast.ExprBody(optimizeExpr(exprBody.expression()));
            case Ast.BlockBody blockBody -> new Ast.BlockBody(optimizeBlock(blockBody.block()));
        };
    }

    private Ast.BlockStmt optimizeBlock(Ast.BlockStmt block) {
        List<Ast.Stmt> optimized = new ArrayList<>();
        for (Ast.Stmt statement : block.statements()) {
            Ast.Stmt stmt = optimizeStmt(statement);
            appendFlattened(optimized, stmt);
            if (isTerminal(stmt)) {
                break;
            }
        }
        return new Ast.BlockStmt(optimized);
    }

    private void appendFlattened(List<Ast.Stmt> statements, Ast.Stmt stmt) {
        if (stmt instanceof Ast.BlockStmt block && block.statements().isEmpty()) {
            return;
        }
        if (stmt instanceof Ast.BlockStmt block) {
            statements.addAll(block.statements());
            return;
        }
        statements.add(stmt);
    }

    private Ast.Stmt optimizeStmt(Ast.Stmt stmt) {
        return switch (stmt) {
            case Ast.BlockStmt block -> optimizeBlock(block);
            case Ast.IfStmt ifStmt -> optimizeIf(ifStmt);
            case Ast.WhileStmt whileStmt -> optimizeWhile(whileStmt);
            case Ast.ForEachStmt forEachStmt -> new Ast.ForEachStmt(
                    forEachStmt.variableName(),
                    forEachStmt.declaredType(),
                    optimizeExpr(forEachStmt.iterable()),
                    optimizeBlock(forEachStmt.body())
            );
            case Ast.ForRawStmt forRawStmt -> new Ast.ForRawStmt(forRawStmt.rawHeader(), optimizeBlock(forRawStmt.body()));
            case Ast.ReturnStmt returnStmt -> new Ast.ReturnStmt(optimizeExpr(returnStmt.expression()));
            case Ast.ThrowStmt throwStmt -> new Ast.ThrowStmt(optimizeExpr(throwStmt.expression()));
            case Ast.BreakStmt ignored -> new Ast.BreakStmt();
            case Ast.ContinueStmt ignored -> new Ast.ContinueStmt();
            case Ast.VarDeclStmt varDeclStmt -> new Ast.VarDeclStmt(
                    varDeclStmt.mutable(),
                    varDeclStmt.name(),
                    varDeclStmt.declaredType(),
                    optimizeExpr(varDeclStmt.initializer())
            );
            case Ast.ExprStmt exprStmt -> new Ast.ExprStmt(optimizeExpr(exprStmt.expression()));
        };
    }

    private Ast.Stmt optimizeIf(Ast.IfStmt ifStmt) {
        Ast.Expr optimizedCondition = optimizeExpr(ifStmt.condition());
        Ast.BlockStmt thenBranch = optimizeBlock(ifStmt.thenBranch());
        Ast.Stmt elseBranch = ifStmt.elseBranch() == null ? null : optimizeStmt(ifStmt.elseBranch());
        java.util.Optional<ConstantValue> constant = optimizedCondition == null
                ? java.util.Optional.empty()
                : constantFolder.tryEvaluate(optimizedCondition.tokens());
        if (constant.isPresent() && constant.get().isBoolean()) {
            if (constant.get().asBoolean()) {
                return thenBranch;
            }
            return elseBranch == null ? new Ast.BlockStmt(List.of()) : elseBranch;
        }
        return new Ast.IfStmt(optimizedCondition, thenBranch, elseBranch);
    }

    private Ast.Stmt optimizeWhile(Ast.WhileStmt whileStmt) {
        Ast.Expr optimizedCondition = optimizeExpr(whileStmt.condition());
        Ast.BlockStmt body = optimizeBlock(whileStmt.body());
        java.util.Optional<ConstantValue> constant = optimizedCondition == null
                ? java.util.Optional.empty()
                : constantFolder.tryEvaluate(optimizedCondition.tokens());
        if (constant.isPresent() && constant.get().isBoolean() && !constant.get().asBoolean()) {
            return new Ast.BlockStmt(List.of());
        }
        return new Ast.WhileStmt(optimizedCondition, body);
    }

    private Ast.Expr optimizeExpr(Ast.Expr expr) {
        if (expr == null) {
            return null;
        }
        return new Ast.Expr(constantFolder.fold(expr.tokens()));
    }

    private boolean isTerminal(Ast.Stmt stmt) {
        return switch (stmt) {
            case Ast.ReturnStmt ignoredReturn -> true;
            case Ast.ThrowStmt ignoredThrow -> true;
            case Ast.BreakStmt ignoredBreak -> true;
            case Ast.ContinueStmt ignoredContinue -> true;
            case Ast.BlockStmt block -> !block.statements().isEmpty() && isTerminal(block.statements().get(block.statements().size() - 1));
            case Ast.IfStmt ifStmt -> ifStmt.elseBranch() != null && isTerminal(ifStmt.thenBranch()) && isTerminal(ifStmt.elseBranch());
            default -> false;
        };
    }
}
