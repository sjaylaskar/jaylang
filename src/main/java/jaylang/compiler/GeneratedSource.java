/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

public record GeneratedSource(String packageName,
                              String simpleName,
                              String declaredSimpleName,
                              String source,
                              boolean hasMain,
                              GeneratedSourceKind kind) {
    public static GeneratedSource topLevel(String packageName, String simpleName, String source, boolean hasMain) {
        return new GeneratedSource(packageName, simpleName, simpleName, source, hasMain, GeneratedSourceKind.TOP_LEVEL);
    }

    public static GeneratedSource nestHelperStub(String packageName, String sourceFileSimpleName, String nestHostSimpleName, String source) {
        return new GeneratedSource(packageName, sourceFileSimpleName, nestHostSimpleName, source, false, GeneratedSourceKind.NEST_HELPER_STUB);
    }

    public String fullyQualifiedName() {
        return qualify(packageName, declaredSimpleName);
    }

    public String relativePath() {
        String fileName = simpleName + ".java";
        if (packageName == null || packageName.isBlank()) {
            return fileName;
        }
        return packageName.replace('.', '/') + "/" + fileName;
    }

    public boolean isNestHelperStub() {
        return kind == GeneratedSourceKind.NEST_HELPER_STUB;
    }

    public String nestHostFullyQualifiedName() {
        if (!isNestHelperStub()) {
            throw new IllegalStateException("Not a nest helper stub: " + simpleName);
        }
        return qualify(packageName, declaredSimpleName);
    }

    public String nestHelperBinaryName() {
        if (!isNestHelperStub()) {
            throw new IllegalStateException("Not a nest helper stub: " + simpleName);
        }
        return declaredSimpleName + "$JlBody";
    }

    public String nestHelperFullyQualifiedName() {
        if (!isNestHelperStub()) {
            throw new IllegalStateException("Not a nest helper stub: " + simpleName);
        }
        return qualify(packageName, nestHelperBinaryName());
    }

    private static String qualify(String packageName, String simpleName) {
        return packageName == null || packageName.isBlank() ? simpleName : packageName + "." + simpleName;
    }
}
