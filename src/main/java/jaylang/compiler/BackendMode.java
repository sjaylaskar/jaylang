/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

public enum BackendMode {
    DIRECT,
    JAVA;

    public static BackendMode parse(String value) {
        if (value == null || value.isBlank()) {
            return DIRECT;
        }
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "direct", "bytecode", "hybrid", "auto" -> DIRECT;
            case "java", "javac" -> JAVA;
            default -> throw new IllegalArgumentException("Unknown backend: " + value + ". Expected direct or java.");
        };
    }
}
