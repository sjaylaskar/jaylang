/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.ArrayList;
import java.util.List;

import static jaylang.compiler.Token.TokenType;

public final class Tokenizer {
    private static final String[] MULTI_CHAR_SYMBOLS = {
            ">>>=", "<<=", ">>=", "...", "->", "::", "==", "!=", "<=", ">=",
            "&&", "||", "+=", "-=", "*=", "/=", "%=", "++", "--", "<<", ">>", ">>>",
            "=>", "??", "?."
    };

    private final String source;
    private final int length;
    private final List<Token> tokens = new ArrayList<>();
    private int index;
    private int line = 1;
    private int column = 1;

    private Tokenizer(String source) {
        this.source = source;
        this.length = source.length();
    }

    public static List<Token> tokenize(String source) {
        return new Tokenizer(source).scan();
    }

    private List<Token> scan() {
        while (!isAtEnd()) {
            char ch = peek();
            if (ch == ' ' || ch == '\t' || ch == '\f') {
                advance();
                continue;
            }
            if (ch == '\r') {
                advance();
                if (!isAtEnd() && peek() == '\n') {
                    advance();
                }
                tokens.add(new Token(TokenType.NEWLINE, "\n", line - 1, 1));
                continue;
            }
            if (ch == '\n') {
                int currentLine = line;
                advance();
                tokens.add(new Token(TokenType.NEWLINE, "\n", currentLine, 1));
                continue;
            }
            if (ch == '/' && peekNext() == '/') {
                skipLineComment();
                continue;
            }
            if (ch == '/' && peekNext() == '*') {
                skipBlockComment();
                continue;
            }
            if (ch == '"') {
                tokens.add(readStringLiteral());
                continue;
            }
            if (ch == '\'') {
                tokens.add(readCharacterLiteral());
                continue;
            }
            if (Character.isJavaIdentifierStart(ch) || ch == '_') {
                tokens.add(readIdentifier());
                continue;
            }
            if (Character.isDigit(ch)) {
                tokens.add(readNumber());
                continue;
            }
            tokens.add(readSymbol());
        }
        tokens.add(new Token(TokenType.EOF, "<eof>", line, column));
        return tokens;
    }

    private boolean isAtEnd() {
        return index >= length;
    }

    private char peek() {
        return source.charAt(index);
    }

    private char peekNext() {
        return index + 1 < length ? source.charAt(index + 1) : '\0';
    }

    private char advance() {
        char ch = source.charAt(index++);
        if (ch == '\n') {
            line++;
            column = 1;
        } else {
            column++;
        }
        return ch;
    }

    private void skipLineComment() {
        while (!isAtEnd() && peek() != '\n' && peek() != '\r') {
            advance();
        }
    }

    private void skipBlockComment() {
        advance();
        advance();
        while (!isAtEnd()) {
            if (peek() == '*' && peekNext() == '/') {
                advance();
                advance();
                return;
            }
            advance();
        }
    }

    private Token readStringLiteral() {
        int startLine = line;
        int startColumn = column;
        StringBuilder builder = new StringBuilder();
        builder.append(advance());
        boolean escaped = false;
        while (!isAtEnd()) {
            char ch = advance();
            builder.append(ch);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                escaped = true;
                continue;
            }
            if (ch == '"') {
                return new Token(TokenType.STRING, builder.toString(), startLine, startColumn);
            }
        }
        throw error(startLine, startColumn, "Unterminated string literal");
    }

    private Token readCharacterLiteral() {
        int startLine = line;
        int startColumn = column;
        StringBuilder builder = new StringBuilder();
        builder.append(advance());
        boolean escaped = false;
        while (!isAtEnd()) {
            char ch = advance();
            builder.append(ch);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\') {
                escaped = true;
                continue;
            }
            if (ch == '\'') {
                return new Token(TokenType.CHARACTER, builder.toString(), startLine, startColumn);
            }
        }
        throw error(startLine, startColumn, "Unterminated character literal");
    }

    private Token readIdentifier() {
        int start = index;
        int startLine = line;
        int startColumn = column;
        advance();
        while (!isAtEnd()) {
            char ch = peek();
            if (Character.isJavaIdentifierPart(ch) || ch == '_') {
                advance();
            } else {
                break;
            }
        }
        return new Token(TokenType.IDENTIFIER, source.substring(start, index), startLine, startColumn);
    }

    private Token readNumber() {
        int start = index;
        int startLine = line;
        int startColumn = column;
        advance();
        while (!isAtEnd()) {
            char ch = peek();
            if (Character.isLetterOrDigit(ch) || ch == '_' || ch == '.') {
                advance();
            } else {
                break;
            }
        }
        return new Token(TokenType.NUMBER, source.substring(start, index), startLine, startColumn);
    }

    private Token readSymbol() {
        int startLine = line;
        int startColumn = column;
        for (String symbol : MULTI_CHAR_SYMBOLS) {
            if (matches(symbol)) {
                for (int i = 0; i < symbol.length(); i++) {
                    advance();
                }
                return new Token(TokenType.SYMBOL, symbol, startLine, startColumn);
            }
        }
        return new Token(TokenType.SYMBOL, String.valueOf(advance()), startLine, startColumn);
    }

    private boolean matches(String value) {
        return source.regionMatches(index, value, 0, value.length());
    }

    private IllegalArgumentException error(int line, int column, String message) {
        return new IllegalArgumentException("[line " + line + ", column " + column + "] " + message);
    }
}
