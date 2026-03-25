/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.Objects;

public record ConstantValue(Kind kind, Object value) {
    public enum Kind {
        INT,
        LONG,
        FLOAT,
        DOUBLE,
        BOOLEAN,
        CHAR,
        STRING,
        NULL
    }

    public static ConstantValue ofInt(int value) {
        return new ConstantValue(Kind.INT, value);
    }

    public static ConstantValue ofLong(long value) {
        return new ConstantValue(Kind.LONG, value);
    }

    public static ConstantValue ofFloat(float value) {
        return new ConstantValue(Kind.FLOAT, value);
    }

    public static ConstantValue ofDouble(double value) {
        return new ConstantValue(Kind.DOUBLE, value);
    }

    public static ConstantValue ofBoolean(boolean value) {
        return new ConstantValue(Kind.BOOLEAN, value);
    }

    public static ConstantValue ofChar(char value) {
        return new ConstantValue(Kind.CHAR, value);
    }

    public static ConstantValue ofString(String value) {
        return new ConstantValue(Kind.STRING, value);
    }

    public static ConstantValue nullValue() {
        return new ConstantValue(Kind.NULL, null);
    }

    public boolean isNumeric() {
        return switch (kind) {
            case INT, LONG, FLOAT, DOUBLE, CHAR -> true;
            default -> false;
        };
    }

    public boolean isBoolean() {
        return kind == Kind.BOOLEAN;
    }

    public boolean isString() {
        return kind == Kind.STRING;
    }

    public boolean isNull() {
        return kind == Kind.NULL;
    }

    public int asInt() {
        return switch (kind) {
            case INT -> (Integer) value;
            case CHAR -> (Character) value;
            default -> throw new IllegalStateException("Not an int-like constant: " + kind);
        };
    }

    public long asLong() {
        return switch (kind) {
            case INT -> (Integer) value;
            case LONG -> (Long) value;
            case CHAR -> (Character) value;
            default -> throw new IllegalStateException("Not a long-like constant: " + kind);
        };
    }

    public float asFloat() {
        return switch (kind) {
            case INT -> (Integer) value;
            case LONG -> (Long) value;
            case FLOAT -> (Float) value;
            case CHAR -> (Character) value;
            default -> throw new IllegalStateException("Not a float-like constant: " + kind);
        };
    }

    public double asDouble() {
        return switch (kind) {
            case INT -> (Integer) value;
            case LONG -> (Long) value;
            case FLOAT -> (Float) value;
            case DOUBLE -> (Double) value;
            case CHAR -> (Character) value;
            default -> throw new IllegalStateException("Not a double-like constant: " + kind);
        };
    }

    public boolean asBoolean() {
        if (kind != Kind.BOOLEAN) {
            throw new IllegalStateException("Not a boolean constant: " + kind);
        }
        return (Boolean) value;
    }

    public String asString() {
        return switch (kind) {
            case STRING -> (String) value;
            case CHAR -> String.valueOf((Character) value);
            case INT, LONG, FLOAT, DOUBLE, BOOLEAN -> String.valueOf(value);
            case NULL -> "null";
        };
    }

    public ConstantValue widenNumeric(ConstantValue other) {
        if (!isNumeric() || !other.isNumeric()) {
            throw new IllegalStateException("Expected numeric constants");
        }
        if (kind == Kind.DOUBLE || other.kind == Kind.DOUBLE) {
            return ofDouble(asDouble());
        }
        if (kind == Kind.FLOAT || other.kind == Kind.FLOAT) {
            return ofFloat(asFloat());
        }
        if (kind == Kind.LONG || other.kind == Kind.LONG) {
            return ofLong(asLong());
        }
        return ofInt(asInt());
    }

    @Override
    public String toString() {
        return switch (kind) {
            case STRING -> '"' + Objects.toString(value) + '"';
            case CHAR -> '\'' + Objects.toString(value) + '\'';
            case NULL -> "null";
            default -> Objects.toString(value);
        };
    }
}
