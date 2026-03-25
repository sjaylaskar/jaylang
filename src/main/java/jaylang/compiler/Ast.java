/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.List;

public final class Ast {
    private Ast() {
    }

    public record SourceFile(
            String packageName,
            List<ImportDecl> imports,
            List<TopLevelType> topLevelTypes,
            List<Member> moduleMembers,
            String moduleName,
            String originalFileName
    ) {
    }

    public record ImportDecl(boolean isStatic, String qualifiedName, boolean wildcard) {
    }

    public sealed interface TopLevelType permits ClassDecl, InterfaceDecl, RecordDecl, ObjectDecl {
        String name();

        List<String> modifiers();
    }

    public sealed interface Member permits FieldDecl, MethodDecl {
        List<String> modifiers();
    }

    public record ClassDecl(
            List<String> modifiers,
            String name,
            List<Param> constructorParams,
            String extendsType,
            List<String> implementsTypes,
            List<Member> members
    ) implements TopLevelType {
    }

    public record InterfaceDecl(
            List<String> modifiers,
            String name,
            List<String> extendsTypes,
            List<Member> members
    ) implements TopLevelType {
    }

    public record RecordDecl(
            List<String> modifiers,
            String name,
            List<Param> components,
            List<String> implementsTypes,
            List<Member> members
    ) implements TopLevelType {
    }

    public record ObjectDecl(
            List<String> modifiers,
            String name,
            List<Member> members
    ) implements TopLevelType {
    }

    public record Param(String name, String type, boolean mutable) {
    }

    public record FieldDecl(
            List<String> modifiers,
            boolean mutable,
            String name,
            String type,
            Expr initializer
    ) implements Member {
    }

    public record MethodDecl(
            List<String> modifiers,
            boolean override,
            String name,
            List<Param> params,
            String returnType,
            MethodBody body
    ) implements Member {
    }

    public sealed interface MethodBody permits BlockBody, ExprBody, EmptyBody {
    }

    public record BlockBody(BlockStmt block) implements MethodBody {
    }

    public record ExprBody(Expr expression) implements MethodBody {
    }

    public record EmptyBody() implements MethodBody {
    }

    public record Expr(List<Token> tokens) {
    }

    public sealed interface Stmt permits BlockStmt, IfStmt, WhileStmt, ForEachStmt, ForRawStmt,
            ReturnStmt, ThrowStmt, BreakStmt, ContinueStmt, VarDeclStmt, ExprStmt {
    }

    public record BlockStmt(List<Stmt> statements) implements Stmt {
    }

    public record IfStmt(Expr condition, BlockStmt thenBranch, Stmt elseBranch) implements Stmt {
    }

    public record WhileStmt(Expr condition, BlockStmt body) implements Stmt {
    }

    public record ForEachStmt(String variableName, String declaredType, Expr iterable, BlockStmt body) implements Stmt {
    }

    public record ForRawStmt(String rawHeader, BlockStmt body) implements Stmt {
    }

    public record ReturnStmt(Expr expression) implements Stmt {
    }

    public record ThrowStmt(Expr expression) implements Stmt {
    }

    public record BreakStmt() implements Stmt {
    }

    public record ContinueStmt() implements Stmt {
    }

    public record VarDeclStmt(boolean mutable, String name, String declaredType, Expr initializer) implements Stmt {
    }

    public record ExprStmt(Expr expression) implements Stmt {
    }
}
