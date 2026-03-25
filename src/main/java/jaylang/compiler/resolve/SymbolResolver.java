/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler.resolve;

import jaylang.compiler.CompilationException;
import jaylang.compiler.ProjectTypeIndex;
import jaylang.compiler.classpath.ClasspathIndex;
import jaylang.compiler.javasrc.JavaSourceIndex;
import jaylang.compiler.javasrc.JavaSourceIndex.JavaSourceOwnerInfo;
import jaylang.compiler.modulepath.ModulePathIndex;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class SymbolResolver implements AutoCloseable {
    private final ProjectTypeIndex projectTypes;
    private final JavaSourceIndex javaSources;
    private final ClasspathIndex classpathIndex;
    private final ModulePathIndex modulePathIndex;
    private final boolean verbose;
    private final Map<String, Optional<Class<?>>> classCache = new ConcurrentHashMap<>();

    public SymbolResolver(ProjectTypeIndex projectTypes, String classPath, String modulePath, String addModules, boolean verbose) {
        this(projectTypes, JavaSourceIndex.empty(), classPath, modulePath, addModules, verbose);
    }

    public SymbolResolver(ProjectTypeIndex projectTypes,
                          JavaSourceIndex javaSources,
                          String classPath,
                          String modulePath,
                          String addModules,
                          boolean verbose) {
        this.projectTypes = projectTypes == null ? ProjectTypeIndex.empty() : projectTypes;
        this.javaSources = javaSources == null ? JavaSourceIndex.empty() : javaSources;
        this.modulePathIndex = new ModulePathIndex(modulePath, addModules);
        this.classpathIndex = new ClasspathIndex(classPath, modulePathIndex.loader());
        this.verbose = verbose;
    }

    public boolean classExists(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return false;
        }
        if (projectTypes.contains(qualifiedName) || javaSources.contains(qualifiedName)) {
            return true;
        }
        return loadClass(qualifiedName).isPresent();
    }

    public Optional<Class<?>> loadClass(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return Optional.empty();
        }
        return classCache.computeIfAbsent(qualifiedName, this::loadClassUncached);
    }

    public Optional<Class<?>> loadClassFromDescriptor(String descriptor) {
        if (descriptor == null || descriptor.isBlank()) {
            return Optional.empty();
        }
        return switch (descriptor) {
            case "V", "Z", "B", "C", "S", "I", "J", "F", "D" -> Optional.empty();
            default -> loadClass(className(descriptor));
        };
    }

    public Optional<JavaSourceOwnerInfo> javaSourceOwnerByQualifiedName(String qualifiedName) {
        return javaSources.ownerByQualifiedName(qualifiedName);
    }

    public Optional<JavaSourceOwnerInfo> javaSourceOwnerByDescriptor(String descriptor) {
        return javaSources.ownerByDescriptor(descriptor);
    }

    public Set<String> modulesExportingPackage(String packageName) {
        return modulePathIndex.modulesExportingPackage(packageName);
    }

    public Set<String> availableModules() {
        return modulePathIndex.availableModules();
    }

    public Set<String> resolvedModules() {
        return modulePathIndex.resolvedModules();
    }

    private Optional<Class<?>> loadClassUncached(String qualifiedName) {
        Optional<Class<?>> fromClasspath = classpathIndex.tryLoadClass(qualifiedName);
        if (fromClasspath.isPresent()) {
            return fromClasspath;
        }

        Optional<Class<?>> fromModulePath = modulePathIndex.tryLoadClass(qualifiedName);
        if (fromModulePath.isPresent()) {
            Class<?> cls = fromModulePath.get();
            if (!modulePathIndex.isExportedToUnnamedModule(cls)) {
                throw new CompilationException("Package " + packageName(qualifiedName) + " is not exported from module " + cls.getModule().getName());
            }
            return fromModulePath;
        }

        if (isRuntimeAccessiblePrefix(qualifiedName)) {
            try {
                return Optional.of(Class.forName(qualifiedName, false, SymbolResolver.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError ex) {
                return Optional.empty();
            }
        }
        if (verbose) {
            System.err.println("[jaylang] unresolved external type: " + qualifiedName);
        }
        return Optional.empty();
    }

    private boolean isRuntimeAccessiblePrefix(String qualifiedName) {
        return qualifiedName.startsWith("java.")
                || qualifiedName.startsWith("javax.")
                || qualifiedName.startsWith("jdk.")
                || qualifiedName.startsWith("com.sun.")
                || qualifiedName.startsWith("org.w3c.")
                || qualifiedName.startsWith("org.xml.")
                || qualifiedName.startsWith("sun.")
                || qualifiedName.startsWith("jaylang.");
    }

    private static String packageName(String qualifiedName) {
        int index = qualifiedName.lastIndexOf('.');
        return index < 0 ? "" : qualifiedName.substring(0, index);
    }

    private static String className(String descriptor) {
        if (descriptor.startsWith("[")) {
            return descriptor.replace('/', '.');
        }
        if (descriptor.startsWith("L") && descriptor.endsWith(";")) {
            return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
        }
        return descriptor;
    }

    @Override
    public void close() throws IOException {
        classpathIndex.close();
    }
}
