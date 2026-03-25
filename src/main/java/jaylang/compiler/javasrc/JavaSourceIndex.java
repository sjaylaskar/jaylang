/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler.javasrc;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ModifiersTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import jaylang.compiler.AccessLevel;
import jaylang.compiler.CompilationException;
import jaylang.compiler.TypeShape;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import javax.lang.model.element.Modifier;

public final class JavaSourceIndex {
    private final Map<String, JavaSourceOwnerInfo> ownersByQualifiedName;
    private final Map<String, JavaSourceOwnerInfo> ownersByDescriptor;

    private JavaSourceIndex(Map<String, JavaSourceOwnerInfo> ownersByQualifiedName) {
        this.ownersByQualifiedName = Map.copyOf(ownersByQualifiedName);
        Map<String, JavaSourceOwnerInfo> descriptors = new LinkedHashMap<>();
        for (JavaSourceOwnerInfo owner : ownersByQualifiedName.values()) {
            descriptors.put(owner.descriptor(), owner);
        }
        this.ownersByDescriptor = Map.copyOf(descriptors);
    }

    public static JavaSourceIndex empty() {
        return new JavaSourceIndex(Map.of());
    }

    public static JavaSourceIndex fromSourcePaths(Iterable<Path> sourceFiles, boolean verbose) {
        List<Path> paths = new ArrayList<>();
        for (Path path : sourceFiles) {
            if (path != null && path.getFileName().toString().endsWith(".java")) {
                paths.add(path.toAbsolutePath().normalize());
            }
        }
        if (paths.isEmpty()) {
            return empty();
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new CompilationException("No system Java compiler available to parse Java sources");
        }
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromPaths(paths);
            JavacTask task = (JavacTask) compiler.getTask(null, fileManager, null, List.of("-proc:none"), null, units);
            Iterable<? extends CompilationUnitTree> parsed = task.parse();
            List<CompilationUnitTree> compilationUnits = new ArrayList<>();
            for (CompilationUnitTree unit : parsed) {
                compilationUnits.add(unit);
            }
            Map<CompilationUnitTree, UnitContext> contexts = new LinkedHashMap<>();
            Set<String> knownTypes = new LinkedHashSet<>();
            for (CompilationUnitTree unit : compilationUnits) {
                UnitContext context = UnitContext.from(unit);
                contexts.put(unit, context);
                for (Tree typeDecl : unit.getTypeDecls()) {
                    if (typeDecl instanceof ClassTree classTree) {
                        knownTypes.add(context.qualifiedName(classTree.getSimpleName().toString()));
                    }
                }
            }
            Map<String, JavaSourceOwnerInfo> owners = new LinkedHashMap<>();
            for (CompilationUnitTree unit : compilationUnits) {
                UnitContext context = contexts.get(unit).withKnownTypes(knownTypes);
                for (Tree typeDecl : unit.getTypeDecls()) {
                    if (!(typeDecl instanceof ClassTree classTree)) {
                        continue;
                    }
                    JavaSourceOwnerInfo owner = ownerFromClass(context, classTree, verbose);
                    owners.put(owner.qualifiedName(), owner);
                }
            }
            return new JavaSourceIndex(owners);
        } catch (IOException ex) {
            throw new CompilationException("Failed to parse Java sources: " + ex.getMessage(), ex);
        }
    }

    public Optional<JavaSourceOwnerInfo> ownerByQualifiedName(String qualifiedName) {
        return Optional.ofNullable(ownersByQualifiedName.get(qualifiedName));
    }

    public Optional<JavaSourceOwnerInfo> ownerByDescriptor(String descriptor) {
        return Optional.ofNullable(ownersByDescriptor.get(descriptor));
    }

    public boolean contains(String qualifiedName) {
        return ownersByQualifiedName.containsKey(qualifiedName);
    }

    private static JavaSourceOwnerInfo ownerFromClass(UnitContext context, ClassTree classTree, boolean verbose) {
        String simpleName = classTree.getSimpleName().toString();
        String qualifiedName = context.qualifiedName(simpleName);
        String internalName = qualifiedName.replace('.', '/');
        boolean interfaceLike = switch (classTree.getKind()) {
            case INTERFACE, ANNOTATION_TYPE -> true;
            default -> false;
        };
        boolean implicitlyStatic = false;
        Map<String, JavaSourceFieldInfo> instanceFields = new LinkedHashMap<>();
        Map<String, JavaSourceFieldInfo> staticFields = new LinkedHashMap<>();
        Map<String, List<JavaSourceMethodInfo>> instanceMethods = new LinkedHashMap<>();
        Map<String, List<JavaSourceMethodInfo>> staticMethods = new LinkedHashMap<>();
        List<JavaSourceConstructorInfo> constructors = new ArrayList<>();

        Set<String> ownerTypeParameters = new LinkedHashSet<>();
        classTree.getTypeParameters().forEach(tp -> ownerTypeParameters.add(tp.getName().toString()));
        UnitContext ownerContext = context.withTypeParameters(ownerTypeParameters);

        for (Tree member : classTree.getMembers()) {
            if (member instanceof VariableTree variableTree) {
                String name = variableTree.getName().toString();
                if (name == null || name.isBlank() || "<error>".equals(name)) {
                    continue;
                }
                EnumSet<Modifier> modifiers = modifiersOf(variableTree.getModifiers());
                boolean isStatic = modifiers.contains(Modifier.STATIC);
                TypeShape shape = ownerContext.resolveType(variableTree.getType() == null ? "Object" : variableTree.getType().toString(), false);
                JavaSourceFieldInfo info = new JavaSourceFieldInfo(internalName, name, shape.descriptor(), shape, isStatic, !modifiers.contains(Modifier.FINAL), accessLevel(modifiers, true));
                if (isStatic) {
                    staticFields.put(name, info);
                } else {
                    instanceFields.put(name, info);
                }
            } else if (member instanceof MethodTree methodTree) {
                EnumSet<Modifier> modifiers = modifiersOf(methodTree.getModifiers());
                Set<String> methodTypeParameters = new LinkedHashSet<>(ownerTypeParameters);
                methodTree.getTypeParameters().forEach(tp -> methodTypeParameters.add(tp.getName().toString()));
                UnitContext methodContext = context.withTypeParameters(methodTypeParameters);
                List<String> parameterDescriptors = new ArrayList<>();
                List<TypeShape> parameterShapes = new ArrayList<>();
                for (VariableTree parameter : methodTree.getParameters()) {
                    String rawType = parameter.getType() == null ? "Object" : parameter.getType().toString();
                    if (parameter.toString().contains("...")) {
                        rawType = rawType + "[]";
                    }
                    TypeShape parameterShape = methodContext.resolveType(rawType, false);
                    parameterDescriptors.add(parameterShape.descriptor());
                    parameterShapes.add(parameterShape);
                }
                if (methodTree.getName().contentEquals("<init>")) {
                    constructors.add(new JavaSourceConstructorInfo(internalName, parameterDescriptors, parameterShapes, accessLevel(modifiers, true)));
                    continue;
                }
                boolean staticMethod = modifiers.contains(Modifier.STATIC);
                boolean interfaceMethod = interfaceLike && !staticMethod;
                String returnTypeExpr = methodTree.getReturnType() == null ? "void" : methodTree.getReturnType().toString();
                TypeShape returnShape = methodContext.resolveType(returnTypeExpr, true);
                JavaSourceMethodInfo info = new JavaSourceMethodInfo(internalName,
                        methodTree.getName().toString(),
                        parameterDescriptors,
                        parameterShapes,
                        returnShape.descriptor(),
                        returnShape,
                        staticMethod,
                        interfaceMethod,
                        accessLevel(modifiers, true));
                (staticMethod ? staticMethods : instanceMethods)
                        .computeIfAbsent(info.name(), key -> new ArrayList<>())
                        .add(info);
            }
        }
        if (constructors.isEmpty() && !interfaceLike) {
            constructors.add(new JavaSourceConstructorInfo(internalName, List.of(), List.of(), AccessLevel.PUBLIC));
        }
        String superDescriptor = null;
        if (classTree.getExtendsClause() != null) {
            superDescriptor = ownerContext.resolveType(classTree.getExtendsClause().toString(), false).descriptor();
        } else if (!interfaceLike && classTree.getKind() != Tree.Kind.RECORD) {
            superDescriptor = "Ljava/lang/Object;";
        } else if (classTree.getKind() == Tree.Kind.RECORD) {
            superDescriptor = "Ljava/lang/Record;";
        }
        List<String> interfaceDescriptors = new ArrayList<>();
        for (Tree impl : classTree.getImplementsClause()) {
            interfaceDescriptors.add(ownerContext.resolveType(impl.toString(), false).descriptor());
        }
        if (interfaceLike) {
            classTree.getImplementsClause().forEach(tree -> interfaceDescriptors.add(ownerContext.resolveType(tree.toString(), false).descriptor()));
            classTree.getExtendsClause();
        }
        if (verbose) {
            // intentionally quiet by default; verbose path keeps the hook for future diagnostics
        }
        return new JavaSourceOwnerInfo(qualifiedName,
                simpleName,
                internalName,
                interfaceLike,
                implicitlyStatic,
                instanceFields,
                staticFields,
                freezeMethods(instanceMethods),
                freezeMethods(staticMethods),
                List.copyOf(constructors),
                superDescriptor,
                List.copyOf(interfaceDescriptors));
    }

    private static Map<String, List<JavaSourceMethodInfo>> freezeMethods(Map<String, List<JavaSourceMethodInfo>> values) {
        Map<String, List<JavaSourceMethodInfo>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, List<JavaSourceMethodInfo>> entry : values.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Map.copyOf(frozen);
    }

    private static EnumSet<Modifier> modifiersOf(ModifiersTree modifiersTree) {
        return modifiersTree == null ? EnumSet.noneOf(Modifier.class) : EnumSet.copyOf(modifiersTree.getFlags());
    }

    private static AccessLevel accessLevel(Set<Modifier> modifiers, boolean defaultPublic) {
        List<String> values = new ArrayList<>();
        for (Modifier modifier : modifiers) {
            values.add(modifier.name().toLowerCase(Locale.ROOT));
        }
        return AccessLevel.fromModifiers(values, defaultPublic);
    }

    private record UnitContext(String packageName,
                               Map<String, String> explicitImports,
                               List<String> wildcardImports,
                               Set<String> knownTypes,
                               Set<String> typeParameters) {
        static UnitContext from(CompilationUnitTree unit) {
            String packageName = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
            Map<String, String> explicitImports = new LinkedHashMap<>();
            List<String> wildcardImports = new ArrayList<>();
            for (ImportTree importTree : unit.getImports()) {
                if (importTree.isStatic()) {
                    continue;
                }
                String value = importTree.getQualifiedIdentifier().toString();
                if (value.endsWith(".*")) {
                    wildcardImports.add(value.substring(0, value.length() - 2));
                } else {
                    int index = value.lastIndexOf('.');
                    explicitImports.put(index >= 0 ? value.substring(index + 1) : value, value);
                }
            }
            return new UnitContext(packageName, Map.copyOf(explicitImports), List.copyOf(wildcardImports), Set.of(), Set.of());
        }

        UnitContext withKnownTypes(Set<String> knownTypes) {
            return new UnitContext(packageName, explicitImports, wildcardImports, Set.copyOf(knownTypes), typeParameters);
        }

        UnitContext withTypeParameters(Set<String> typeParameters) {
            return new UnitContext(packageName, explicitImports, wildcardImports, knownTypes, Set.copyOf(typeParameters));
        }

        String qualifiedName(String simpleName) {
            return packageName == null || packageName.isBlank() ? simpleName : packageName + '.' + simpleName;
        }

        TypeShape resolveType(String rawType, boolean allowVoid) {
            String cleaned = stripAnnotations(rawType == null ? "Object" : rawType).trim();
            if (cleaned.endsWith("...")) {
                cleaned = cleaned.substring(0, cleaned.length() - 3).trim() + "[]";
            }
            int dimensions = 0;
            while (cleaned.endsWith("[]")) {
                dimensions++;
                cleaned = cleaned.substring(0, cleaned.length() - 2).trim();
            }
            cleaned = TypeShape.stripWildcardType(cleaned);
            int genericStart = cleaned.indexOf('<');
            int genericEnd = cleaned.lastIndexOf('>');
            String base = genericStart < 0 ? cleaned : cleaned.substring(0, genericStart).trim();
            String descriptor = descriptorOf(base, allowVoid);
            if (dimensions > 0) {
                descriptor = "[".repeat(dimensions) + descriptor;
                return TypeShape.raw(descriptor);
            }
            if (genericStart < 0 || genericEnd <= genericStart) {
                return TypeShape.raw(descriptor);
            }
            List<TypeShape> arguments = new ArrayList<>();
            String inside = cleaned.substring(genericStart + 1, genericEnd);
            for (String part : TypeShape.splitTopLevelTypes(inside)) {
                arguments.add(TypeShape.box(resolveType(part, false)));
            }
            return new TypeShape(descriptor, arguments);
        }

        private String descriptorOf(String base, boolean allowVoid) {
            return switch (base) {
                case "void" -> allowVoid ? "V" : "Ljava/lang/Void;";
                case "boolean" -> "Z";
                case "byte" -> "B";
                case "char" -> "C";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float" -> "F";
                case "double" -> "D";
                default -> {
                    if (typeParameters.contains(base)) {
                        yield "Ljava/lang/Object;";
                    }
                    String qualified = resolveQualifiedName(base);
                    yield 'L' + qualified.replace('.', '/') + ';';
                }
            };
        }

        private String resolveQualifiedName(String simpleOrQualifiedName) {
            if (simpleOrQualifiedName.contains(".")) {
                return simpleOrQualifiedName;
            }
            String explicit = explicitImports.get(simpleOrQualifiedName);
            if (explicit != null) {
                return explicit;
            }
            if (knownTypes.contains(qualifiedName(simpleOrQualifiedName))) {
                return qualifiedName(simpleOrQualifiedName);
            }
            for (String pkg : wildcardImports) {
                String candidate = pkg + '.' + simpleOrQualifiedName;
                if (knownTypes.contains(candidate) || runtimeClassExists(candidate)) {
                    return candidate;
                }
            }
            for (String pkg : List.of(packageName, "java.lang", "java.util", "java.util.stream", "java.util.function", "java.util.concurrent", "java.util.concurrent.atomic", "java.util.concurrent.locks", "jaylang.lang")) {
                if (pkg == null || pkg.isBlank()) {
                    continue;
                }
                String candidate = pkg + '.' + simpleOrQualifiedName;
                if (knownTypes.contains(candidate) || runtimeClassExists(candidate)) {
                    return candidate;
                }
            }
            return packageName == null || packageName.isBlank()
                    ? simpleOrQualifiedName
                    : packageName + '.' + simpleOrQualifiedName;
        }

        private boolean runtimeClassExists(String qualifiedName) {
            try {
                Class.forName(qualifiedName, false, JavaSourceIndex.class.getClassLoader());
                return true;
            } catch (ClassNotFoundException | LinkageError ex) {
                return false;
            }
        }

        private String stripAnnotations(String value) {
            StringBuilder builder = new StringBuilder();
            int i = 0;
            while (i < value.length()) {
                char ch = value.charAt(i);
                if (ch == '@') {
                    i++;
                    while (i < value.length()) {
                        char next = value.charAt(i);
                        if (Character.isWhitespace(next)) {
                            break;
                        }
                        if (next == '(') {
                            int depth = 1;
                            i++;
                            while (i < value.length() && depth > 0) {
                                char inner = value.charAt(i);
                                if (inner == '(') depth++;
                                else if (inner == ')') depth--;
                                i++;
                            }
                            break;
                        }
                        i++;
                    }
                    while (i < value.length() && Character.isWhitespace(value.charAt(i))) {
                        i++;
                    }
                    continue;
                }
                builder.append(ch);
                i++;
            }
            return builder.toString();
        }
    }

    public record JavaSourceOwnerInfo(String qualifiedName,
                                      String simpleName,
                                      String internalName,
                                      boolean interfaceLike,
                                      boolean implicitlyStatic,
                                      Map<String, JavaSourceFieldInfo> instanceFields,
                                      Map<String, JavaSourceFieldInfo> staticFields,
                                      Map<String, List<JavaSourceMethodInfo>> instanceMethods,
                                      Map<String, List<JavaSourceMethodInfo>> staticMethods,
                                      List<JavaSourceConstructorInfo> constructors,
                                      String superDescriptor,
                                      List<String> interfaceDescriptors) {
        public String descriptor() {
            return 'L' + internalName + ';';
        }
    }

    public record JavaSourceFieldInfo(String ownerInternalName,
                                      String name,
                                      String descriptor,
                                      TypeShape shape,
                                      boolean staticField,
                                      boolean mutable,
                                      AccessLevel accessLevel) {
    }

    public record JavaSourceMethodInfo(String ownerInternalName,
                                       String name,
                                       List<String> parameterDescriptors,
                                       List<TypeShape> parameterShapes,
                                       String returnDescriptor,
                                       TypeShape returnShape,
                                       boolean staticMethod,
                                       boolean interfaceMethod,
                                       AccessLevel accessLevel) {
    }

    public record JavaSourceConstructorInfo(String ownerInternalName,
                                            List<String> parameterDescriptors,
                                            List<TypeShape> parameterShapes,
                                            AccessLevel accessLevel) {
    }
}
