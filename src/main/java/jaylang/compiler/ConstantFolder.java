/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static jaylang.compiler.Token.TokenType;

public final class ConstantFolder {
    public java.util.Optional<ConstantValue> tryEvaluate(List<Token> input) {
        List<Token> tokens = trim(input);
        if (tokens.isEmpty()) {
            return java.util.Optional.empty();
        }
        ParserState state = new ParserState(tokens);
        java.util.Optional<ConstantValue> value = parseExpression(state);
        if (value.isPresent() && state.isAtEnd()) {
            return value;
        }
        return java.util.Optional.empty();
    }

    public List<Token> fold(List<Token> input) {
        java.util.Optional<ConstantValue> value = tryEvaluate(input);
        if (value.isEmpty()) {
            return input;
        }
        Token anchor = firstSignificant(input);
        return List.of(toToken(value.get(), anchor == null ? 1 : anchor.line(), anchor == null ? 1 : anchor.column()));
    }

    private java.util.Optional<ConstantValue> parseExpression(ParserState state) {
        return parseOr(state);
    }

    private java.util.Optional<ConstantValue> parseOr(ParserState state) {
        java.util.Optional<ConstantValue> left = parseAnd(state);
        while (match(state, "or") || match(state, "||")) {
            String operator = state.previous().text();
            java.util.Optional<ConstantValue> right = parseAnd(state);
            left = combineLogical(left, right, operator, false);
        }
        return left;
    }

    private java.util.Optional<ConstantValue> parseAnd(ParserState state) {
        java.util.Optional<ConstantValue> left = parseEquality(state);
        while (match(state, "and") || match(state, "&&")) {
            String operator = state.previous().text();
            java.util.Optional<ConstantValue> right = parseEquality(state);
            left = combineLogical(left, right, operator, true);
        }
        return left;
    }

    private java.util.Optional<ConstantValue> parseEquality(ParserState state) {
        java.util.Optional<ConstantValue> left = parseComparison(state);
        while (match(state, "==") || match(state, "!=")) {
            String operator = state.previous().text();
            java.util.Optional<ConstantValue> right = parseComparison(state);
            if (left.isEmpty() || right.isEmpty()) {
                left = java.util.Optional.empty();
                continue;
            }
            boolean equal = equalsConstant(left.get(), right.get());
            left = java.util.Optional.of(ConstantValue.ofBoolean(operator.equals("==") ? equal : !equal));
        }
        return left;
    }

    private java.util.Optional<ConstantValue> parseComparison(ParserState state) {
        java.util.Optional<ConstantValue> left = parseAdditive(state);
        while (match(state, "<") || match(state, ">") || match(state, "<=") || match(state, ">=")) {
            String operator = state.previous().text();
            java.util.Optional<ConstantValue> right = parseAdditive(state);
            if (left.isEmpty() || right.isEmpty() || !left.get().isNumeric() || !right.get().isNumeric()) {
                left = java.util.Optional.empty();
                continue;
            }
            double a = left.get().asDouble();
            double b = right.get().asDouble();
            boolean result = switch (operator) {
                case "<" -> a < b;
                case ">" -> a > b;
                case "<=" -> a <= b;
                case ">=" -> a >= b;
                default -> throw new IllegalStateException(operator);
            };
            left = java.util.Optional.of(ConstantValue.ofBoolean(result));
        }
        return left;
    }

    private java.util.Optional<ConstantValue> parseAdditive(ParserState state) {
        java.util.Optional<ConstantValue> left = parseMultiplicative(state);
        while (match(state, "+") || match(state, "-")) {
            String operator = state.previous().text();
            java.util.Optional<ConstantValue> right = parseMultiplicative(state);
            left = combineArithmetic(left, right, operator);
        }
        return left;
    }

    private java.util.Optional<ConstantValue> parseMultiplicative(ParserState state) {
        java.util.Optional<ConstantValue> left = parseUnary(state);
        while (match(state, "*") || match(state, "/") || match(state, "%")) {
            String operator = state.previous().text();
            java.util.Optional<ConstantValue> right = parseUnary(state);
            left = combineArithmetic(left, right, operator);
        }
        return left;
    }

    private java.util.Optional<ConstantValue> parseUnary(ParserState state) {
        if (match(state, "not") || match(state, "!")) {
            java.util.Optional<ConstantValue> value = parseUnary(state);
            if (value.isEmpty() || !value.get().isBoolean()) {
                return java.util.Optional.empty();
            }
            return java.util.Optional.of(ConstantValue.ofBoolean(!value.get().asBoolean()));
        }
        if (match(state, "-")) {
            java.util.Optional<ConstantValue> value = parseUnary(state);
            if (value.isEmpty() || !value.get().isNumeric()) {
                return java.util.Optional.empty();
            }
            ConstantValue constant = value.get();
            return java.util.Optional.of(switch (constant.kind()) {
                case INT, CHAR -> ConstantValue.ofInt(-constant.asInt());
                case LONG -> ConstantValue.ofLong(-constant.asLong());
                case FLOAT -> ConstantValue.ofFloat(-constant.asFloat());
                case DOUBLE -> ConstantValue.ofDouble(-constant.asDouble());
                default -> throw new IllegalStateException(String.valueOf(constant.kind()));
            });
        }
        if (match(state, "+")) {
            java.util.Optional<ConstantValue> value = parseUnary(state);
            if (value.isEmpty() || !value.get().isNumeric()) {
                return java.util.Optional.empty();
            }
            return value;
        }
        return parsePrimary(state);
    }

    private java.util.Optional<ConstantValue> parsePrimary(ParserState state) {
        if (match(state, "(")) {
            java.util.Optional<ConstantValue> value = parseExpression(state);
            if (!match(state, ")")) {
                return java.util.Optional.empty();
            }
            return value;
        }
        if (state.isAtEnd()) {
            return java.util.Optional.empty();
        }
        Token token = state.advance();
        return switch (token.type()) {
            case NUMBER -> java.util.Optional.of(parseNumber(token.text()));
            case STRING -> parseString(token.text());
            case CHARACTER -> java.util.Optional.of(ConstantValue.ofChar(parseChar(token.text())));
            case IDENTIFIER -> parseIdentifierConstant(token.text());
            default -> java.util.Optional.empty();
        };
    }

    private java.util.Optional<ConstantValue> parseIdentifierConstant(String text) {
        return switch (text) {
            case "true" -> java.util.Optional.of(ConstantValue.ofBoolean(true));
            case "false" -> java.util.Optional.of(ConstantValue.ofBoolean(false));
            case "nil", "null" -> java.util.Optional.of(ConstantValue.nullValue());
            default -> java.util.Optional.empty();
        };
    }

    private java.util.Optional<ConstantValue> parseString(String text) {
        if (text.contains("${")) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(ConstantValue.ofString(decodeJavaEscapes(text.substring(1, text.length() - 1))));
    }

    private ConstantValue parseNumber(String text) {
        String normalized = text.replace("_", "");
        if (normalized.endsWith("L") || normalized.endsWith("l")) {
            return ConstantValue.ofLong(Long.parseLong(normalized.substring(0, normalized.length() - 1)));
        }
        if (normalized.endsWith("F") || normalized.endsWith("f")) {
            return ConstantValue.ofFloat(Float.parseFloat(normalized.substring(0, normalized.length() - 1)));
        }
        if (normalized.endsWith("D") || normalized.endsWith("d")) {
            return ConstantValue.ofDouble(Double.parseDouble(normalized.substring(0, normalized.length() - 1)));
        }
        if (normalized.contains(".") || normalized.contains("e") || normalized.contains("E")) {
            return ConstantValue.ofDouble(Double.parseDouble(normalized));
        }
        return ConstantValue.ofInt(Integer.parseInt(normalized));
    }

    private java.util.Optional<ConstantValue> combineLogical(java.util.Optional<ConstantValue> left,
                                                             java.util.Optional<ConstantValue> right,
                                                             String operator,
                                                             boolean andOperator) {
        if (left.isEmpty() || right.isEmpty()) {
            return java.util.Optional.empty();
        }
        if (!left.get().isBoolean() || !right.get().isBoolean()) {
            return java.util.Optional.empty();
        }
        boolean result = andOperator
                ? left.get().asBoolean() && right.get().asBoolean()
                : left.get().asBoolean() || right.get().asBoolean();
        return java.util.Optional.of(ConstantValue.ofBoolean(result));
    }

    private java.util.Optional<ConstantValue> combineArithmetic(java.util.Optional<ConstantValue> left,
                                                                java.util.Optional<ConstantValue> right,
                                                                String operator) {
        if (left.isEmpty() || right.isEmpty()) {
            return java.util.Optional.empty();
        }
        ConstantValue a = left.get();
        ConstantValue b = right.get();
        if (operator.equals("+") && (a.isString() || b.isString())) {
            return java.util.Optional.of(ConstantValue.ofString(a.asString() + b.asString()));
        }
        if (!a.isNumeric() || !b.isNumeric()) {
            return java.util.Optional.empty();
        }
        ConstantValue widened = a.widenNumeric(b);
        return switch (widened.kind()) {
            case DOUBLE -> java.util.Optional.of(ConstantValue.ofDouble(applyDouble(a.asDouble(), b.asDouble(), operator)));
            case FLOAT -> java.util.Optional.of(ConstantValue.ofFloat((float) applyDouble(a.asFloat(), b.asFloat(), operator)));
            case LONG -> java.util.Optional.of(ConstantValue.ofLong(applyLong(a.asLong(), b.asLong(), operator)));
            case INT -> java.util.Optional.of(ConstantValue.ofInt(applyInt(a.asInt(), b.asInt(), operator)));
            default -> java.util.Optional.empty();
        };
    }

    private int applyInt(int a, int b, String operator) {
        return switch (operator) {
            case "+" -> a + b;
            case "-" -> a - b;
            case "*" -> a * b;
            case "/" -> a / b;
            case "%" -> a % b;
            default -> throw new IllegalStateException(operator);
        };
    }

    private long applyLong(long a, long b, String operator) {
        return switch (operator) {
            case "+" -> a + b;
            case "-" -> a - b;
            case "*" -> a * b;
            case "/" -> a / b;
            case "%" -> a % b;
            default -> throw new IllegalStateException(operator);
        };
    }

    private double applyDouble(double a, double b, String operator) {
        return switch (operator) {
            case "+" -> a + b;
            case "-" -> a - b;
            case "*" -> a * b;
            case "/" -> a / b;
            case "%" -> a % b;
            default -> throw new IllegalStateException(operator);
        };
    }

    private boolean equalsConstant(ConstantValue left, ConstantValue right) {
        if (left.isNull() || right.isNull()) {
            return left.isNull() && right.isNull();
        }
        if (left.isNumeric() && right.isNumeric()) {
            if (left.kind() == ConstantValue.Kind.DOUBLE || right.kind() == ConstantValue.Kind.DOUBLE) {
                return Double.compare(left.asDouble(), right.asDouble()) == 0;
            }
            if (left.kind() == ConstantValue.Kind.FLOAT || right.kind() == ConstantValue.Kind.FLOAT) {
                return Float.compare(left.asFloat(), right.asFloat()) == 0;
            }
            if (left.kind() == ConstantValue.Kind.LONG || right.kind() == ConstantValue.Kind.LONG) {
                return left.asLong() == right.asLong();
            }
            return left.asInt() == right.asInt();
        }
        return Objects.equals(left.value(), right.value());
    }

    private List<Token> trim(List<Token> input) {
        List<Token> result = new ArrayList<>();
        for (Token token : input) {
            if (token.type() != TokenType.EOF && token.type() != TokenType.NEWLINE) {
                result.add(token);
            }
        }
        return result;
    }

    private Token firstSignificant(List<Token> input) {
        for (Token token : input) {
            if (token.type() != TokenType.EOF && token.type() != TokenType.NEWLINE) {
                return token;
            }
        }
        return null;
    }

    private Token toToken(ConstantValue value, int line, int column) {
        return switch (value.kind()) {
            case INT -> new Token(TokenType.NUMBER, Integer.toString((Integer) value.value()), line, column);
            case LONG -> new Token(TokenType.NUMBER, Long.toString((Long) value.value()) + "L", line, column);
            case FLOAT -> new Token(TokenType.NUMBER, Float.toString((Float) value.value()) + "f", line, column);
            case DOUBLE -> new Token(TokenType.NUMBER, Double.toString((Double) value.value()), line, column);
            case BOOLEAN -> new Token(TokenType.IDENTIFIER, Boolean.toString((Boolean) value.value()), line, column);
            case CHAR -> new Token(TokenType.CHARACTER, quoteChar((Character) value.value()), line, column);
            case STRING -> new Token(TokenType.STRING, quoteString((String) value.value()), line, column);
            case NULL -> new Token(TokenType.IDENTIFIER, "nil", line, column);
        };
    }

    private String quoteChar(char value) {
        return '\'' + encodeChar(value) + '\'';
    }

    private String quoteString(String value) {
        StringBuilder builder = new StringBuilder();
        builder.append('"');
        for (int i = 0; i < value.length(); i++) {
            builder.append(encodeChar(value.charAt(i)));
        }
        builder.append('"');
        return builder.toString();
    }

    private String encodeChar(char ch) {
        return switch (ch) {
            case '\\' -> "\\\\";
            case '\'' -> "\\'";
            case '"' -> "\\\"";
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            case '\b' -> "\\b";
            case '\f' -> "\\f";
            default -> String.valueOf(ch);
        };
    }

    private char parseChar(String literal) {
        String value = literal.substring(1, literal.length() - 1);
        String decoded = decodeJavaEscapes(value);
        if (decoded.length() != 1) {
            throw new IllegalArgumentException("Unsupported constant character literal: " + literal);
        }
        return decoded.charAt(0);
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
                    if (i + 4 >= value.length()) {
                        decoded.append('u');
                    } else {
                        String hex = value.substring(i + 1, i + 5);
                        decoded.append((char) Integer.parseInt(hex, 16));
                        i += 4;
                    }
                }
                default -> decoded.append(next);
            }
        }
        return decoded.toString();
    }

    private boolean match(ParserState state, String value) {
        if (state.check(value)) {
            state.advance();
            return true;
        }
        return false;
    }

    private static final class ParserState {
        private final List<Token> tokens;
        private int index;

        private ParserState(List<Token> tokens) {
            this.tokens = tokens;
        }

        private boolean isAtEnd() {
            return index >= tokens.size();
        }

        private boolean check(String value) {
            return !isAtEnd() && Objects.equals(tokens.get(index).text(), value);
        }

        private Token advance() {
            return tokens.get(index++);
        }

        private Token previous() {
            return tokens.get(index - 1);
        }
    }
}
