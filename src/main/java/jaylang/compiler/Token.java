/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

public record Token(TokenType type, String text, int line, int column) {
    public enum TokenType {
        IDENTIFIER,
        NUMBER,
        STRING,
        CHARACTER,
        SYMBOL,
        NEWLINE,
        EOF
    }

    @Override
    public String toString() {
        return type + "('" + text + "')@" + line + ':' + column;
    }
}
