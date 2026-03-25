/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static jaylang.compiler.Token.TokenType;

public final class Parser {
    private static final Set<String> JAVA_MODIFIERS = Set.of(
            "public", "private", "protected", "static", "abstract", "final",
            "native", "synchronized", "strictfp", "transient", "volatile", "default"
    );
    private static final Set<String> STATEMENT_TERMINATORS = Set.of(";", "}");
    private static final Set<String> CLASS_FIELD_TERMINATORS = Set.of(";", "}");

    private final List<Token> tokens;
    private final String originalFileName;
    private final String baseName;
    private int current;

    private Parser(String originalFileName, List<Token> tokens) {
        this.originalFileName = originalFileName;
        this.baseName = stripExtension(originalFileName);
        this.tokens = tokens;
    }

    public static Ast.SourceFile parse(Path sourcePath, String source) {
        return new Parser(sourcePath.getFileName().toString(), Tokenizer.tokenize(source)).parseSourceFile();
    }

    public static Ast.SourceFile parse(String fileName, String source) {
        return new Parser(fileName, Tokenizer.tokenize(source)).parseSourceFile();
    }

    private Ast.SourceFile parseSourceFile() {
        String packageName = null;
        List<Ast.ImportDecl> imports = new ArrayList<>();
        List<Ast.TopLevelType> types = new ArrayList<>();
        List<Ast.Member> moduleMembers = new ArrayList<>();

        skipTerminators();
        if (match("package")) {
            packageName = parseQualifiedName(false);
            consumeOptionalTerminator();
        }

        skipTerminators();
        while (match("import")) {
            boolean isStatic = match("static");
            StringBuilder qualifiedNameBuilder = new StringBuilder();
            qualifiedNameBuilder.append(expectIdentifier("Expected qualified name").text());
            boolean wildcard = false;
            while (match(".")) {
                if (check("*")) {
                    wildcard = true;
                    break;
                }
                qualifiedNameBuilder.append('.').append(expectIdentifier("Expected identifier after .").text());
            }
            if (wildcard) {
                expect("*", "Expected * after . in import declaration");
            }
            imports.add(new Ast.ImportDecl(isStatic, qualifiedNameBuilder.toString(), wildcard));
            consumeOptionalTerminator();
            skipTerminators();
        }

        while (!isAtEnd()) {
            skipTerminators();
            if (isAtEnd()) {
                break;
            }
            ModifierInfo modifiers = parseModifiers();
            if (match("class")) {
                types.add(parseClassDecl(modifiers));
            } else if (match("interface")) {
                types.add(parseInterfaceDecl(modifiers));
            } else if (match("record")) {
                types.add(parseRecordDecl(modifiers));
            } else if (match("object")) {
                types.add(parseObjectDecl(modifiers));
            } else if (match("fn")) {
                moduleMembers.add(parseMethodDecl(modifiers, Context.MODULE));
            } else if (check("let") || check("var")) {
                moduleMembers.add(parseFieldDecl(modifiers, Context.MODULE));
            } else {
                throw error(peek(), "Expected a top-level declaration");
            }
            skipTerminators();
        }

        String moduleName = chooseModuleName(types);
        return new Ast.SourceFile(packageName, imports, types, moduleMembers, moduleName, originalFileName);
    }

    private String chooseModuleName(List<Ast.TopLevelType> types) {
        String preferred = baseName + "Module";
        Set<String> used = new HashSet<>();
        for (Ast.TopLevelType type : types) {
            used.add(type.name());
        }
        if (!used.contains(preferred)) {
            return preferred;
        }
        String fallback = baseName + "JayModule";
        if (!used.contains(fallback)) {
            return fallback;
        }
        int counter = 2;
        while (used.contains(fallback + counter)) {
            counter++;
        }
        return fallback + counter;
    }

    private Ast.ClassDecl parseClassDecl(ModifierInfo modifiers) {
        String name = expectIdentifier("Expected class name").text();
        List<Ast.Param> constructorParams = List.of();
        if (match("(")) {
            constructorParams = parseParameterList(true);
            expect(")", "Expected ) after constructor parameter list");
        }
        String extendsType = null;
        if (match("extends")) {
            extendsType = parseType(Set.of("implements", "{"));
        }
        List<String> implementsTypes = new ArrayList<>();
        if (match("implements")) {
            do {
                implementsTypes.add(parseType(Set.of(",", "{")));
            } while (match(","));
        }
        expect("{", "Expected { after class header");
        List<Ast.Member> members = new ArrayList<>();
        while (!check("}") && !isAtEnd()) {
            skipTerminators();
            if (check("}")) {
                break;
            }
            ModifierInfo memberModifiers = parseModifiers();
            if (match("fn")) {
                members.add(parseMethodDecl(memberModifiers, Context.CLASS));
            } else if (check("let") || check("var")) {
                members.add(parseFieldDecl(memberModifiers, Context.CLASS));
            } else {
                throw error(peek(), "Expected class member declaration");
            }
            skipTerminators();
        }
        expect("}", "Expected } after class body");
        return new Ast.ClassDecl(modifiers.javaModifiers, name, constructorParams, extendsType, implementsTypes, members);
    }

    private Ast.InterfaceDecl parseInterfaceDecl(ModifierInfo modifiers) {
        String name = expectIdentifier("Expected interface name").text();
        List<String> extendsTypes = new ArrayList<>();
        if (match("extends")) {
            do {
                extendsTypes.add(parseType(Set.of(",", "{")));
            } while (match(","));
        }
        expect("{", "Expected { after interface header");
        List<Ast.Member> members = new ArrayList<>();
        while (!check("}") && !isAtEnd()) {
            skipTerminators();
            if (check("}")) {
                break;
            }
            ModifierInfo memberModifiers = parseModifiers();
            if (match("fn")) {
                members.add(parseMethodDecl(memberModifiers, Context.INTERFACE));
            } else if (check("let") || check("var")) {
                members.add(parseFieldDecl(memberModifiers, Context.INTERFACE));
            } else {
                throw error(peek(), "Expected interface member declaration");
            }
            skipTerminators();
        }
        expect("}", "Expected } after interface body");
        return new Ast.InterfaceDecl(modifiers.javaModifiers, name, extendsTypes, members);
    }

    private Ast.RecordDecl parseRecordDecl(ModifierInfo modifiers) {
        String name = expectIdentifier("Expected record name").text();
        expect("(", "Expected ( after record name");
        List<Ast.Param> components = parseParameterList(false);
        expect(")", "Expected ) after record component list");
        List<String> implementsTypes = new ArrayList<>();
        if (match("implements")) {
            do {
                implementsTypes.add(parseType(Set.of(",", "{")));
            } while (match(","));
        }
        expect("{", "Expected { after record header");
        List<Ast.Member> members = new ArrayList<>();
        while (!check("}") && !isAtEnd()) {
            skipTerminators();
            if (check("}")) {
                break;
            }
            ModifierInfo memberModifiers = parseModifiers();
            if (match("fn")) {
                members.add(parseMethodDecl(memberModifiers, Context.RECORD));
            } else if (check("let") || check("var")) {
                members.add(parseFieldDecl(memberModifiers, Context.RECORD));
            } else {
                throw error(peek(), "Expected record member declaration");
            }
            skipTerminators();
        }
        expect("}", "Expected } after record body");
        return new Ast.RecordDecl(modifiers.javaModifiers, name, components, implementsTypes, members);
    }

    private Ast.ObjectDecl parseObjectDecl(ModifierInfo modifiers) {
        String name = expectIdentifier("Expected object name").text();
        expect("{", "Expected { after object name");
        List<Ast.Member> members = new ArrayList<>();
        while (!check("}") && !isAtEnd()) {
            skipTerminators();
            if (check("}")) {
                break;
            }
            ModifierInfo memberModifiers = parseModifiers();
            if (match("fn")) {
                members.add(parseMethodDecl(memberModifiers, Context.OBJECT));
            } else if (check("let") || check("var")) {
                members.add(parseFieldDecl(memberModifiers, Context.OBJECT));
            } else {
                throw error(peek(), "Expected object member declaration");
            }
            skipTerminators();
        }
        expect("}", "Expected } after object body");
        return new Ast.ObjectDecl(modifiers.javaModifiers, name, members);
    }

    private Ast.MethodDecl parseMethodDecl(ModifierInfo modifiers, Context context) {
        String name = expectIdentifier("Expected method name").text();
        expect("(", "Expected ( after method name");
        List<Ast.Param> params = parseParameterList(false);
        expect(")", "Expected ) after method parameter list");
        String returnType = "void";
        if (match(":")) {
            returnType = parseType(Set.of("=", "{", ";", "}", "\n"));
        }

        Ast.MethodBody body;
        if (match("=")) {
            Ast.Expr expression = new Ast.Expr(parseExpressionUntilLineEndOr(Set.of("}")));
            body = new Ast.ExprBody(expression);
            consumeOptionalTerminator();
        } else if (check("{")) {
            body = new Ast.BlockBody(parseBlockStatement());
            consumeOptionalTerminator();
        } else {
            body = new Ast.EmptyBody();
            consumeOptionalTerminator();
        }
        return new Ast.MethodDecl(modifiers.javaModifiers, modifiers.override, name, params, returnType, body);
    }

    private Ast.FieldDecl parseFieldDecl(ModifierInfo modifiers, Context context) {
        boolean mutable = match("var");
        if (!mutable) {
            expect("let", "Expected let or var");
        }
        String name = expectIdentifier("Expected field name").text();
        String type = null;
        if (match(":")) {
            type = parseType(Set.of("=", ";", "}", "\n"));
        }
        Ast.Expr initializer = null;
        if (match("=")) {
            initializer = new Ast.Expr(parseExpressionUntilLineEndOr(CLASS_FIELD_TERMINATORS));
        }
        if (context != Context.LOCAL && (type == null || type.isBlank())) {
            throw error(previous(), "Fields require an explicit type");
        }
        consumeOptionalTerminator();
        return new Ast.FieldDecl(modifiers.javaModifiers, mutable, name, type, initializer);
    }

    private List<Ast.Param> parseParameterList(boolean constructorParamsAreFields) {
        List<Ast.Param> params = new ArrayList<>();
        skipTerminators();
        if (check(")")) {
            return params;
        }
        do {
            skipTerminators();
            boolean mutable = false;
            if (constructorParamsAreFields) {
                if (match("var")) {
                    mutable = true;
                } else {
                    match("let");
                }
            }
            String name = expectIdentifier("Expected parameter name").text();
            expect(":", "Expected : after parameter name");
            String type = parseType(Set.of(",", ")"));
            params.add(new Ast.Param(name, type, mutable));
            skipTerminators();
        } while (match(","));
        return params;
    }

    private Ast.BlockStmt parseBlockStatement() {
        expect("{", "Expected { to start block");
        List<Ast.Stmt> statements = new ArrayList<>();
        while (!check("}") && !isAtEnd()) {
            skipTerminators();
            if (check("}")) {
                break;
            }
            statements.add(parseStatement());
            skipTerminators();
        }
        expect("}", "Expected } to end block");
        return new Ast.BlockStmt(statements);
    }

    private Ast.Stmt parseStatement() {
        skipTerminators();
        if (check("{")) {
            return parseBlockStatement();
        }
        if (match("if")) {
            return parseIfStatement();
        }
        if (match("while")) {
            return parseWhileStatement();
        }
        if (match("for")) {
            return parseForStatement();
        }
        if (match("return")) {
            Ast.Expr expression = null;
            if (!atStatementBoundary()) {
                expression = new Ast.Expr(parseExpressionUntilLineEndOr(STATEMENT_TERMINATORS));
            }
            consumeOptionalTerminator();
            return new Ast.ReturnStmt(expression);
        }
        if (match("throw")) {
            Ast.Expr expression = new Ast.Expr(parseExpressionUntilLineEndOr(STATEMENT_TERMINATORS));
            consumeOptionalTerminator();
            return new Ast.ThrowStmt(expression);
        }
        if (match("break")) {
            consumeOptionalTerminator();
            return new Ast.BreakStmt();
        }
        if (match("continue")) {
            consumeOptionalTerminator();
            return new Ast.ContinueStmt();
        }
        if (check("let") || check("var")) {
            return parseLocalVarStatement();
        }
        Ast.Expr expression = new Ast.Expr(parseExpressionUntilLineEndOr(STATEMENT_TERMINATORS));
        consumeOptionalTerminator();
        return new Ast.ExprStmt(expression);
    }

    private Ast.IfStmt parseIfStatement() {
        Ast.Expr condition = new Ast.Expr(parseExpressionUntilBlockStart());
        Ast.BlockStmt thenBranch = parseBlockStatement();
        skipTerminators();
        Ast.Stmt elseBranch = null;
        if (match("else")) {
            skipTerminators();
            if (match("if")) {
                elseBranch = parseIfStatement();
            } else {
                elseBranch = parseBlockStatement();
            }
        }
        return new Ast.IfStmt(condition, thenBranch, elseBranch);
    }

    private Ast.WhileStmt parseWhileStatement() {
        Ast.Expr condition = new Ast.Expr(parseExpressionUntilBlockStart());
        Ast.BlockStmt body = parseBlockStatement();
        return new Ast.WhileStmt(condition, body);
    }

    private Ast.Stmt parseForStatement() {
        if (match("(")) {
            List<Token> headerTokens = collectBalancedUntil(")");
            expect(")", "Expected ) after for header");
            Ast.BlockStmt body = parseBlockStatement();
            return new Ast.ForRawStmt(joinTokenTexts(headerTokens), body);
        }
        String variableName = expectIdentifier("Expected loop variable name").text();
        String declaredType = null;
        if (match(":")) {
            declaredType = parseType(Set.of("in"));
        }
        expect("in", "Expected in after loop variable");
        Ast.Expr iterable = new Ast.Expr(parseExpressionUntilBlockStart());
        Ast.BlockStmt body = parseBlockStatement();
        return new Ast.ForEachStmt(variableName, declaredType, iterable, body);
    }

    private Ast.VarDeclStmt parseLocalVarStatement() {
        boolean mutable = match("var");
        if (!mutable) {
            expect("let", "Expected let or var");
        }
        String name = expectIdentifier("Expected variable name").text();
        String declaredType = null;
        if (match(":")) {
            declaredType = parseType(Set.of("=", ";", "}", "\n"));
        }
        Ast.Expr initializer = null;
        if (match("=")) {
            initializer = new Ast.Expr(parseExpressionUntilLineEndOr(STATEMENT_TERMINATORS));
        }
        if (declaredType == null && initializer == null) {
            throw error(previous(), "Local variables need a type, an initializer, or both");
        }
        consumeOptionalTerminator();
        return new Ast.VarDeclStmt(mutable, name, declaredType, initializer);
    }

    private List<Token> parseExpressionUntilLineEndOr(Set<String> stopSymbols) {
        List<Token> tokens = new ArrayList<>();
        int parens = 0;
        int brackets = 0;
        int braces = 0;
        while (!isAtEnd()) {
            Token token = peek();
            if (token.type() == TokenType.NEWLINE && parens == 0 && brackets == 0 && braces == 0) {
                break;
            }
            if (parens == 0 && brackets == 0 && braces == 0 && stopSymbols.contains(token.text())) {
                break;
            }
            if (token.text().equals("(") ) {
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
            tokens.add(advance());
        }
        trimTrailingNewlines(tokens);
        return tokens;
    }

    private List<Token> parseExpressionUntilBlockStart() {
        List<Token> tokens = new ArrayList<>();
        int parens = 0;
        int brackets = 0;
        while (!isAtEnd()) {
            Token token = peek();
            if (parens == 0 && brackets == 0 && token.text().equals("{")) {
                break;
            }
            if (token.type() == TokenType.NEWLINE && parens == 0 && brackets == 0) {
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
            }
            tokens.add(advance());
        }
        trimTrailingNewlines(tokens);
        return tokens;
    }

    private List<Token> collectBalancedUntil(String closingSymbol) {
        List<Token> tokens = new ArrayList<>();
        int parens = 1;
        while (!isAtEnd()) {
            Token token = peek();
            if (token.text().equals("(")) {
                parens++;
            } else if (token.text().equals(")")) {
                parens--;
                if (parens == 0) {
                    break;
                }
            }
            tokens.add(advance());
        }
        return tokens;
    }

    private String parseType(Set<String> stopTokens) {
        List<Token> typeTokens = new ArrayList<>();
        int angleDepth = 0;
        int bracketDepth = 0;
        while (!isAtEnd()) {
            Token token = peek();
            if (token.type() == TokenType.NEWLINE && angleDepth == 0 && bracketDepth == 0) {
                break;
            }
            if (angleDepth == 0 && bracketDepth == 0 && stopTokens.contains(token.text())) {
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
            typeTokens.add(advance());
        }
        if (typeTokens.isEmpty()) {
            throw error(peek(), "Expected type");
        }
        trimTrailingNewlines(typeTokens);
        return joinTokenTexts(typeTokens);
    }

    private String parseQualifiedName(boolean allowTrailingSegmentWildcard) {
        StringBuilder builder = new StringBuilder();
        builder.append(expectIdentifier("Expected qualified name").text());
        while (match(".")) {
            builder.append('.');
            if (allowTrailingSegmentWildcard && check("*")) {
                break;
            }
            builder.append(expectIdentifier("Expected identifier after .").text());
        }
        return builder.toString();
    }

    private ModifierInfo parseModifiers() {
        List<String> modifiers = new ArrayList<>();
        boolean override = false;
        boolean consumed;
        do {
            consumed = false;
            if (checkIdentifier("override")) {
                advance();
                override = true;
                consumed = true;
            } else if (peek().type() == TokenType.IDENTIFIER && JAVA_MODIFIERS.contains(peek().text())) {
                modifiers.add(advance().text());
                consumed = true;
            }
        } while (consumed);
        return new ModifierInfo(modifiers, override);
    }

    private void skipTerminators() {
        while (match(";") || peek().type() == TokenType.NEWLINE) {
            if (peek().type() == TokenType.NEWLINE) {
                advance();
            }
        }
    }

    private void consumeOptionalTerminator() {
        if (match(";")) {
            return;
        }
        while (peek().type() == TokenType.NEWLINE) {
            advance();
        }
    }

    private boolean atStatementBoundary() {
        return check(";") || check("}") || peek().type() == TokenType.NEWLINE || isAtEnd();
    }

    private boolean match(String text) {
        if (check(text)) {
            advance();
            return true;
        }
        return false;
    }

    private boolean check(String text) {
        if (isAtEnd()) {
            return false;
        }
        return peek().text().equals(text);
    }

    private boolean checkIdentifier(String text) {
        if (isAtEnd()) {
            return false;
        }
        return peek().type() == TokenType.IDENTIFIER && peek().text().equals(text);
    }

    private Token expect(String text, String message) {
        if (check(text)) {
            return advance();
        }
        throw error(peek(), message);
    }

    private Token expectIdentifier(String message) {
        if (peek().type() == TokenType.IDENTIFIER) {
            return advance();
        }
        throw error(peek(), message);
    }

    private Token advance() {
        if (!isAtEnd()) {
            current++;
        }
        return previous();
    }

    private boolean isAtEnd() {
        return peek().type() == TokenType.EOF;
    }

    private Token peek() {
        return tokens.get(current);
    }

    private Token previous() {
        return tokens.get(current - 1);
    }

    private IllegalArgumentException error(Token token, String message) {
        return new IllegalArgumentException(originalFileName + ":" + token.line() + ":" + token.column() + " " + message);
    }

    private static String stripExtension(String value) {
        int index = value.lastIndexOf('.');
        return index >= 0 ? value.substring(0, index) : value;
    }

    private static String joinTokenTexts(List<Token> tokens) {
        StringBuilder builder = new StringBuilder();
        Token previous = null;
        for (Token token : tokens) {
            if (token.type() == TokenType.NEWLINE) {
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

    private static boolean needsSpace(String previous, String current) {
        if (previous == null || current == null) {
            return false;
        }
        if (Set.of("(", "[", "{", ".", "::", "@").contains(previous)) {
            return false;
        }
        if (Set.of(")", "]", "}", ",", ";", ".", "::").contains(current)) {
            return false;
        }
        return true;
    }

    private static void trimTrailingNewlines(List<Token> tokens) {
        while (!tokens.isEmpty() && tokens.get(tokens.size() - 1).type() == TokenType.NEWLINE) {
            tokens.remove(tokens.size() - 1);
        }
    }

    private record ModifierInfo(List<String> javaModifiers, boolean override) {
    }

    private enum Context {
        MODULE,
        CLASS,
        INTERFACE,
        RECORD,
        OBJECT,
        LOCAL
    }
}
