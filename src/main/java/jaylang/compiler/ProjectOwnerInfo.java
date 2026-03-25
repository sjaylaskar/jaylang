/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ProjectOwnerInfo {
    private final Ast.SourceFile file;
    private final String simpleName;
    private final String internalName;
    private final String descriptor;
    private final boolean interfaceLike;
    private final boolean implicitlyStatic;
    private final Map<String, ProjectFieldInfo> instanceFields;
    private final Map<String, ProjectFieldInfo> staticFields;
    private final Map<String, List<ProjectMethodInfo>> instanceMethods;
    private final Map<String, List<ProjectMethodInfo>> staticMethods;
    private final List<ProjectConstructorInfo> constructors;
    private final String superDescriptor;
    private final List<String> interfaceDescriptors;

    private ProjectOwnerInfo(Ast.SourceFile file,
                             String simpleName,
                             String internalName,
                             boolean interfaceLike,
                             boolean implicitlyStatic,
                             Map<String, ProjectFieldInfo> instanceFields,
                             Map<String, ProjectFieldInfo> staticFields,
                             Map<String, List<ProjectMethodInfo>> instanceMethods,
                             Map<String, List<ProjectMethodInfo>> staticMethods,
                             List<ProjectConstructorInfo> constructors,
                             String superDescriptor,
                             List<String> interfaceDescriptors) {
        this.file = file;
        this.simpleName = simpleName;
        this.internalName = internalName;
        this.descriptor = 'L' + internalName + ';';
        this.interfaceLike = interfaceLike;
        this.implicitlyStatic = implicitlyStatic;
        this.instanceFields = Map.copyOf(instanceFields);
        this.staticFields = Map.copyOf(staticFields);
        this.instanceMethods = freezeMethods(instanceMethods);
        this.staticMethods = freezeMethods(staticMethods);
        this.constructors = List.copyOf(constructors);
        this.superDescriptor = superDescriptor;
        this.interfaceDescriptors = List.copyOf(interfaceDescriptors);
    }

    private static Map<String, List<ProjectMethodInfo>> freezeMethods(Map<String, List<ProjectMethodInfo>> input) {
        Map<String, List<ProjectMethodInfo>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, List<ProjectMethodInfo>> entry : input.entrySet()) {
            frozen.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return Map.copyOf(frozen);
    }

    static ProjectOwnerInfo fromClass(Ast.SourceFile file, Ast.ClassDecl decl, Set<String> localTypeNames, TypeResolver types) {
        String internalName = internalName(file.packageName(), decl.name());
        Map<String, ProjectFieldInfo> instanceFields = new LinkedHashMap<>();
        Map<String, ProjectFieldInfo> staticFields = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> instanceMethods = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> staticMethods = new LinkedHashMap<>();
        for (Ast.Param param : decl.constructorParams()) {
            String descriptor = types.descriptor(file, param.type(), localTypeNames, false);
            TypeShape shape = TypeShape.fromSource(types, file, localTypeNames, param.type(), false);
            instanceFields.put(param.name(), new ProjectFieldInfo(internalName, param.name(), descriptor, shape, false, param.mutable(), AccessLevel.PUBLIC));
        }
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                TypeShape shape = TypeShape.fromSource(types, file, localTypeNames, field.type(), false);
                ProjectFieldInfo info = new ProjectFieldInfo(internalName, field.name(), descriptor, shape, field.modifiers().contains("static"), field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true));
                if (field.modifiers().contains("static")) {
                    staticFields.put(field.name(), info);
                } else {
                    instanceFields.put(field.name(), info);
                }
            } else if (member instanceof Ast.MethodDecl method) {
                ProjectMethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, method.modifiers().contains("static"), false, AccessLevel.fromModifiers(method.modifiers(), true));
                addMethod(method.modifiers().contains("static") ? staticMethods : instanceMethods, info);
            }
        }
        List<String> constructorParams = new ArrayList<>();
        List<TypeShape> constructorShapes = new ArrayList<>();
        for (Ast.Param param : decl.constructorParams()) {
            constructorParams.add(types.descriptor(file, param.type(), localTypeNames, false));
            constructorShapes.add(TypeShape.fromSource(types, file, localTypeNames, param.type(), false));
        }
        List<ProjectConstructorInfo> constructors = List.of(new ProjectConstructorInfo(internalName, constructorParams, constructorShapes, AccessLevel.fromModifiers(decl.modifiers(), true)));
        String superDescriptor = decl.extendsType() == null || decl.extendsType().isBlank()
                ? "Ljava/lang/Object;"
                : types.descriptor(file, decl.extendsType(), localTypeNames, false);
        List<String> interfaces = new ArrayList<>();
        for (String value : decl.implementsTypes()) {
            interfaces.add(types.descriptor(file, value, localTypeNames, false));
        }
        return new ProjectOwnerInfo(file, decl.name(), internalName, false, false, instanceFields, staticFields, instanceMethods, staticMethods, constructors, superDescriptor, interfaces);
    }

    static ProjectOwnerInfo fromInterface(Ast.SourceFile file, Ast.InterfaceDecl decl, Set<String> localTypeNames, TypeResolver types) {
        String internalName = internalName(file.packageName(), decl.name());
        Map<String, ProjectFieldInfo> staticFields = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> instanceMethods = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> staticMethods = new LinkedHashMap<>();
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                TypeShape shape = TypeShape.fromSource(types, file, localTypeNames, field.type(), false);
                staticFields.put(field.name(), new ProjectFieldInfo(internalName, field.name(), descriptor, shape, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
            } else if (member instanceof Ast.MethodDecl method) {
                boolean staticMethod = method.modifiers().contains("static") || method.modifiers().contains("private");
                ProjectMethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, staticMethod, !staticMethod, AccessLevel.fromModifiers(method.modifiers(), true));
                addMethod(staticMethod ? staticMethods : instanceMethods, info);
            }
        }
        List<String> interfaces = new ArrayList<>();
        for (String value : decl.extendsTypes()) {
            interfaces.add(types.descriptor(file, value, localTypeNames, false));
        }
        return new ProjectOwnerInfo(file, decl.name(), internalName, true, false, Map.of(), staticFields, instanceMethods, staticMethods, List.of(), null, interfaces);
    }

    static ProjectOwnerInfo fromRecord(Ast.SourceFile file, Ast.RecordDecl decl, Set<String> localTypeNames, TypeResolver types) {
        String internalName = internalName(file.packageName(), decl.name());
        Map<String, ProjectFieldInfo> instanceFields = new LinkedHashMap<>();
        Map<String, ProjectFieldInfo> staticFields = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> instanceMethods = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> staticMethods = new LinkedHashMap<>();
        List<String> constructorParams = new ArrayList<>();
        List<TypeShape> constructorShapes = new ArrayList<>();
        for (Ast.Param component : decl.components()) {
            String descriptor = types.descriptor(file, component.type(), localTypeNames, false);
            TypeShape shape = TypeShape.fromSource(types, file, localTypeNames, component.type(), false);
            instanceFields.put(component.name(), new ProjectFieldInfo(internalName, component.name(), descriptor, shape, false, false, AccessLevel.PRIVATE));
            constructorParams.add(descriptor);
            constructorShapes.add(shape);
            addMethod(instanceMethods, new ProjectMethodInfo(internalName, component.name(), List.of(), List.of(), descriptor, shape, false, false, AccessLevel.PUBLIC));
        }
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                TypeShape shape = TypeShape.fromSource(types, file, localTypeNames, field.type(), false);
                staticFields.put(field.name(), new ProjectFieldInfo(internalName, field.name(), descriptor, shape, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
            } else if (member instanceof Ast.MethodDecl method) {
                ProjectMethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, method.modifiers().contains("static"), false, AccessLevel.fromModifiers(method.modifiers(), true));
                addMethod(method.modifiers().contains("static") ? staticMethods : instanceMethods, info);
            }
        }
        List<String> interfaces = new ArrayList<>();
        for (String value : decl.implementsTypes()) {
            interfaces.add(types.descriptor(file, value, localTypeNames, false));
        }
        return new ProjectOwnerInfo(file, decl.name(), internalName, false, false, instanceFields, staticFields, instanceMethods, staticMethods,
                List.of(new ProjectConstructorInfo(internalName, constructorParams, constructorShapes, AccessLevel.fromModifiers(decl.modifiers(), true))), "Ljava/lang/Record;", interfaces);
    }

    static ProjectOwnerInfo fromObject(Ast.SourceFile file, Ast.ObjectDecl decl, Set<String> localTypeNames, TypeResolver types) {
        String internalName = internalName(file.packageName(), decl.name());
        Map<String, ProjectFieldInfo> staticFields = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> staticMethods = new LinkedHashMap<>();
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                TypeShape shape = TypeShape.fromSource(types, file, localTypeNames, field.type(), false);
                staticFields.put(field.name(), new ProjectFieldInfo(internalName, field.name(), descriptor, shape, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
            } else if (member instanceof Ast.MethodDecl method) {
                ProjectMethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, true, false, AccessLevel.fromModifiers(method.modifiers(), true));
                addMethod(staticMethods, info);
            }
        }
        return new ProjectOwnerInfo(file, decl.name(), internalName, false, true, Map.of(), staticFields, Map.of(), staticMethods, List.of(), "Ljava/lang/Object;", List.of());
    }

    static ProjectOwnerInfo forModule(Ast.SourceFile file, Set<String> localTypeNames, TypeResolver types) {
        String internalName = internalName(file.packageName(), file.moduleName());
        Map<String, ProjectFieldInfo> staticFields = new LinkedHashMap<>();
        Map<String, List<ProjectMethodInfo>> staticMethods = new LinkedHashMap<>();
        for (Ast.Member member : file.moduleMembers()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                TypeShape shape = TypeShape.fromSource(types, file, localTypeNames, field.type(), false);
                staticFields.put(field.name(), new ProjectFieldInfo(internalName, field.name(), descriptor, shape, true, field.mutable(), AccessLevel.fromModifiers(field.modifiers(), true)));
            } else if (member instanceof Ast.MethodDecl method) {
                ProjectMethodInfo info = methodInfo(file, internalName, method, localTypeNames, types, true, false, AccessLevel.fromModifiers(method.modifiers(), true));
                addMethod(staticMethods, info);
            }
        }
        return new ProjectOwnerInfo(file, file.moduleName(), internalName, false, true, Map.of(), staticFields, Map.of(), staticMethods, List.of(), "Ljava/lang/Object;", List.of());
    }

    private static ProjectMethodInfo methodInfo(Ast.SourceFile file,
                                                String ownerInternalName,
                                                Ast.MethodDecl method,
                                                Set<String> localTypeNames,
                                                TypeResolver types,
                                                boolean staticMethod,
                                                boolean interfaceMethod,
                                                AccessLevel accessLevel) {
        List<String> params = new ArrayList<>();
        List<TypeShape> parameterShapes = new ArrayList<>();
        for (Ast.Param param : method.params()) {
            params.add(types.descriptor(file, param.type(), localTypeNames, false));
            parameterShapes.add(TypeShape.fromSource(types, file, localTypeNames, param.type(), false));
        }
        String returnDescriptor = types.descriptor(file, method.returnType(), localTypeNames, true);
        TypeShape returnShape = TypeShape.fromSource(types, file, localTypeNames, method.returnType(), true);
        return new ProjectMethodInfo(ownerInternalName, method.name(), params, parameterShapes, returnDescriptor, returnShape, staticMethod, interfaceMethod, accessLevel);
    }

    private static void addMethod(Map<String, List<ProjectMethodInfo>> target, ProjectMethodInfo method) {
        target.computeIfAbsent(method.name(), key -> new ArrayList<>()).add(method);
    }

    static String internalName(String packageName, String simpleName) {
        return packageName == null || packageName.isBlank() ? simpleName : packageName.replace('.', '/') + '/' + simpleName;
    }

    public Ast.SourceFile file() {
        return file;
    }

    public String simpleName() {
        return simpleName;
    }

    public String internalName() {
        return internalName;
    }

    public String descriptor() {
        return descriptor;
    }

    public boolean interfaceLike() {
        return interfaceLike;
    }

    public boolean implicitlyStatic() {
        return implicitlyStatic;
    }

    public Map<String, ProjectFieldInfo> instanceFields() {
        return instanceFields;
    }

    public Map<String, ProjectFieldInfo> staticFields() {
        return staticFields;
    }

    public Map<String, List<ProjectMethodInfo>> instanceMethods() {
        return instanceMethods;
    }

    public Map<String, List<ProjectMethodInfo>> staticMethods() {
        return staticMethods;
    }

    public List<ProjectConstructorInfo> constructors() {
        return constructors;
    }

    public String superDescriptor() {
        return superDescriptor;
    }

    public List<String> interfaceDescriptors() {
        return interfaceDescriptors;
    }
}
