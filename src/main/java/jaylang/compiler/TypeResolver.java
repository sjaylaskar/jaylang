/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import jaylang.compiler.resolve.SymbolResolver;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class TypeResolver {
    private static final Map<String, String> PRIMITIVE_DESCRIPTORS = Map.of(
            "void", "V",
            "boolean", "Z",
            "byte", "B",
            "char", "C",
            "short", "S",
            "int", "I",
            "long", "J",
            "float", "F",
            "double", "D"
    );

    private final JavaEmitter syntax = new JavaEmitter();
    private final ProjectTypeIndex projectTypes;
    private final SymbolResolver symbolResolver;

    public TypeResolver() {
        this(ProjectTypeIndex.empty(), null);
    }

    public TypeResolver(ProjectTypeIndex projectTypes, SymbolResolver symbolResolver) {
        this.projectTypes = projectTypes == null ? ProjectTypeIndex.empty() : projectTypes;
        this.symbolResolver = symbolResolver;
    }

    public String descriptor(Ast.SourceFile file, String rawType, Set<String> localTypeNames, boolean allowVoid) {
        String javaType = syntax.emitType(rawType, allowVoid);
        return descriptorFromJavaType(file, javaType, localTypeNames);
    }

    public String internalName(Ast.SourceFile file, String rawType, Set<String> localTypeNames) {
        String descriptor = descriptor(file, rawType, localTypeNames, false);
        if (descriptor.startsWith("L") && descriptor.endsWith(";")) {
            return descriptor.substring(1, descriptor.length() - 1);
        }
        if (descriptor.startsWith("[")) {
            return descriptor;
        }
        throw new IllegalArgumentException("Type is not a reference type: " + rawType + " -> " + descriptor);
    }

    public String descriptorFromJavaType(Ast.SourceFile file, String javaType, Set<String> localTypeNames) {
        String stripped = stripGenerics(javaType).trim();
        int dimensions = 0;
        while (stripped.endsWith("[]")) {
            dimensions++;
            stripped = stripped.substring(0, stripped.length() - 2).trim();
        }
        String baseDescriptor = PRIMITIVE_DESCRIPTORS.get(stripped);
        if (baseDescriptor == null) {
            String qualified = resolveQualifiedName(file, stripped, localTypeNames);
            baseDescriptor = 'L' + qualified.replace('.', '/') + ';';
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < dimensions; i++) {
            builder.append('[');
        }
        builder.append(baseDescriptor);
        return builder.toString();
    }

    public String resolveQualifiedName(Ast.SourceFile file, String simpleOrQualifiedName, Set<String> localTypeNames) {
        if (simpleOrQualifiedName == null || simpleOrQualifiedName.isBlank()) {
            return "java.lang.Object";
        }
        if (simpleOrQualifiedName.contains(".")) {
            return simpleOrQualifiedName;
        }
        Map<String, String> explicitImports = new HashMap<>();
        List<String> wildcardPackages = new ArrayList<>();
        for (Ast.ImportDecl importDecl : file.imports()) {
            if (importDecl.isStatic()) {
                continue;
            }
            if (importDecl.wildcard()) {
                wildcardPackages.add(importDecl.qualifiedName());
            } else {
                int index = importDecl.qualifiedName().lastIndexOf('.');
                String simple = index >= 0 ? importDecl.qualifiedName().substring(index + 1) : importDecl.qualifiedName();
                explicitImports.put(simple, importDecl.qualifiedName());
            }
        }
        if (explicitImports.containsKey(simpleOrQualifiedName)) {
            return explicitImports.get(simpleOrQualifiedName);
        }
        Set<String> searchPackages = new LinkedHashSet<>();
        if (file.packageName() != null && !file.packageName().isBlank()) {
            searchPackages.add(file.packageName());
        }
        searchPackages.addAll(wildcardPackages);
        searchPackages.add("java.lang");
        searchPackages.add("java.util");
        searchPackages.add("java.util.concurrent");
        searchPackages.add("java.util.concurrent.atomic");
        searchPackages.add("java.util.concurrent.locks");
        searchPackages.add("jaylang.lang");

        if (localTypeNames.contains(simpleOrQualifiedName)) {
            if (file.packageName() == null || file.packageName().isBlank()) {
                return simpleOrQualifiedName;
            }
            return file.packageName() + '.' + simpleOrQualifiedName;
        }

        for (String pkg : searchPackages) {
            if (pkg == null || pkg.isBlank()) {
                continue;
            }
            String candidate = pkg + '.' + simpleOrQualifiedName;
            if (classExists(candidate)) {
                return candidate;
            }
        }
        if (!wildcardPackages.isEmpty()) {
            return wildcardPackages.get(0) + '.' + simpleOrQualifiedName;
        }
        if (file.packageName() != null && !file.packageName().isBlank()) {
            return file.packageName() + '.' + simpleOrQualifiedName;
        }
        return simpleOrQualifiedName;
    }

    public int parameterSize(String descriptor) {
        return switch (descriptor) {
            case "J", "D" -> 2;
            default -> 1;
        };
    }

    public boolean isPrimitiveDescriptor(String descriptor) {
        return descriptor.length() == 1 && !descriptor.equals("L") && !descriptor.equals("[");
    }

    public boolean isVoidDescriptor(String descriptor) {
        return "V".equals(descriptor);
    }

    public boolean isBooleanDescriptor(String descriptor) {
        return "Z".equals(descriptor);
    }

    public boolean isReferenceDescriptor(String descriptor) {
        return descriptor.startsWith("L") || descriptor.startsWith("[");
    }

    public boolean isNumericDescriptor(String descriptor) {
        return switch (descriptor) {
            case "B", "C", "S", "I", "J", "F", "D" -> true;
            default -> false;
        };
    }

    public String stripGenerics(String value) {
        StringBuilder builder = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '<') {
                depth++;
                continue;
            }
            if (ch == '>') {
                depth = Math.max(0, depth - 1);
                continue;
            }
            if (depth == 0) {
                builder.append(ch);
            }
        }
        return builder.toString();
    }

    private boolean classExists(String fqcn) {
        if (projectTypes.contains(fqcn)) {
            return true;
        }
        return symbolResolver != null && symbolResolver.classExists(fqcn);
    }
}
