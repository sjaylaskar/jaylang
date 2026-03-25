/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

public record CompilerOptions(
        String classPath,
        String modulePath,
        String addModules,
        Integer release,
        boolean verbose,
        boolean incremental
) {
    public static final int DEFAULT_RELEASE = Runtime.version().feature();

    public CompilerOptions {
        if (release != null && release < 8) {
            throw new IllegalArgumentException("--release must be 8 or newer");
        }
    }

    public int effectiveRelease() {
        return release != null ? release : DEFAULT_RELEASE;
    }

    public boolean hasClassPath() {
        return classPath != null && !classPath.isBlank();
    }

    public boolean hasModulePath() {
        return modulePath != null && !modulePath.isBlank();
    }

    public boolean hasAddModules() {
        return addModules != null && !addModules.isBlank();
    }

    public String effectiveAddModules() {
        if (hasAddModules()) {
            return addModules;
        }
        return hasModulePath() ? "ALL-MODULE-PATH" : null;
    }

    public static CompilerOptions defaults() {
        return new CompilerOptions(null, null, null, null, false, false);
    }
}
