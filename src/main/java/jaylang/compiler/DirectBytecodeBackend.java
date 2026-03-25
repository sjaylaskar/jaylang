/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import jaylang.compiler.resolve.SymbolResolver;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.objectweb.asm.Opcodes.*;

public final class DirectBytecodeBackend {
    private final TypeResolver types;
    private final ProjectModel projectModel;
    private final SymbolResolver symbols;
    private final int classFileVersion;
    private final boolean verbose;
    private final HelperJavaEmitter helperEmitter = new HelperJavaEmitter();
    private final ConstantFolder constants = new ConstantFolder();

    public DirectBytecodeBackend(TypeResolver types, ProjectModel projectModel, SymbolResolver symbols, int release, boolean verbose) {
        this.types = types == null ? new TypeResolver() : types;
        this.projectModel = projectModel == null ? ProjectModel.empty() : projectModel;
        this.symbols = symbols;
        this.classFileVersion = classFileVersion(release);
        this.verbose = verbose;
    }

    public DirectCompileResult emit(Ast.SourceFile sourceFile, Path outputDirectory, Path generatedJavaDirectory) throws IOException {
        Set<String> localTypeNames = localTypeNames(sourceFile);
        NativeBodyEmitter nativeEmitter = new NativeBodyEmitter(sourceFile, localTypeNames, projectModel, symbols, types);
        Set<String> helperOwners = new LinkedHashSet<>();
        List<String> mainCandidates = new ArrayList<>();
        for (Ast.TopLevelType type : sourceFile.topLevelTypes()) {
            switch (type) {
                case Ast.ClassDecl classDecl -> {
                    emitClass(sourceFile, classDecl, localTypeNames, outputDirectory, nativeEmitter, helperOwners);
                    collectMainCandidates(sourceFile, classDecl.name(), classDecl.members(), false, mainCandidates);
                }
                case Ast.InterfaceDecl interfaceDecl -> {
                    emitInterface(sourceFile, interfaceDecl, localTypeNames, outputDirectory, nativeEmitter, helperOwners);
                    collectMainCandidates(sourceFile, interfaceDecl.name(), interfaceDecl.members(), false, mainCandidates);
                }
                case Ast.RecordDecl recordDecl -> {
                    emitRecord(sourceFile, recordDecl, localTypeNames, outputDirectory, nativeEmitter, helperOwners);
                    collectMainCandidates(sourceFile, recordDecl.name(), recordDecl.members(), false, mainCandidates);
                }
                case Ast.ObjectDecl objectDecl -> {
                    emitObject(sourceFile, objectDecl, localTypeNames, outputDirectory, nativeEmitter, helperOwners);
                    collectMainCandidates(sourceFile, objectDecl.name(), objectDecl.members(), true, mainCandidates);
                }
            }
        }
        if (!sourceFile.moduleMembers().isEmpty()) {
            emitModule(sourceFile, localTypeNames, outputDirectory, nativeEmitter, helperOwners);
            collectMainCandidates(sourceFile, sourceFile.moduleName(), sourceFile.moduleMembers(), true, mainCandidates);
        }

        if (generatedJavaDirectory != null) {
            Files.createDirectories(generatedJavaDirectory);
        }
        return new DirectCompileResult(List.of(), mainCandidates);
    }

    public boolean supports(Ast.SourceFile sourceFile) {
        if (containsUnsupportedToken(sourceFile, "super")) {
            return false;
        }
        if (hasUnsupportedTopLevelAccess(sourceFile)) {
            return false;
        }
        for (Ast.TopLevelType type : sourceFile.topLevelTypes()) {
            if (type instanceof Ast.ClassDecl classDecl && hasStaticInstanceMethodNameCollision(classDecl.members())) {
                return false;
            }
            if (type instanceof Ast.RecordDecl recordDecl && hasStaticInstanceMethodNameCollision(recordDecl.members())) {
                return false;
            }
            if (type instanceof Ast.InterfaceDecl interfaceDecl && hasStaticInstanceMethodNameCollision(interfaceDecl.members())) {
                return false;
            }
        }
        return true;
    }

    private void emitClass(Ast.SourceFile file, Ast.ClassDecl decl, Set<String> localTypeNames, Path outputDirectory, NativeBodyEmitter nativeEmitter, Set<String> helperOwners) throws IOException {
        String ownerInternal = internalName(file.packageName(), decl.name());
        String helperInternal = internalName(file.packageName(), decl.name() + "$JlBody");
        String superInternal = decl.extendsType() == null || decl.extendsType().isBlank()
                ? "java/lang/Object"
                : types.internalName(file, decl.extendsType(), localTypeNames);
        String[] interfaces = resolveInterfaces(file, decl.implementsTypes(), localTypeNames);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(classFileVersion, classAccess(decl.modifiers(), false, false), ownerInternal, null, superInternal, interfaces);
        writer.visitSource(file.originalFileName(), null);

        OwnerLayout layout = new OwnerLayout(ownerInternal, helperInternal, decl.name(), false, false, false);
        Map<String, String> instanceFieldDescriptors = new LinkedHashMap<>();
        Map<String, String> staticFieldDescriptors = new LinkedHashMap<>();
        List<FieldPlan> instanceFieldPlans = new ArrayList<>();
        List<FieldPlan> staticFieldPlans = new ArrayList<>();

        for (Ast.Param param : decl.constructorParams()) {
            String descriptor = types.descriptor(file, param.type(), localTypeNames, false);
            instanceFieldDescriptors.put(param.name(), descriptor);
            writer.visitField(fieldAccess(List.of(), false, false, !param.mutable()), param.name(), descriptor, null, null).visitEnd();
        }

        int instanceFieldIndex = 0;
        int staticFieldIndex = 0;
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                boolean isStatic = field.modifiers().contains("static");
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                if (isStatic) {
                    staticFieldDescriptors.put(field.name(), descriptor);
                    writer.visitField(fieldAccess(field.modifiers(), true, false, !field.mutable()), field.name(), descriptor, null, null).visitEnd();
                    if (field.initializer() != null) {
                        staticFieldPlans.add(new FieldPlan(field.name(), descriptor, true, field, staticFieldIndex++, constants.tryEvaluate(field.initializer().tokens()).orElse(null)));
                    }
                } else {
                    instanceFieldDescriptors.put(field.name(), descriptor);
                    writer.visitField(fieldAccess(field.modifiers(), false, false, !field.mutable()), field.name(), descriptor, null, null).visitEnd();
                    if (field.initializer() != null) {
                        instanceFieldPlans.add(new FieldPlan(field.name(), descriptor, false, field, instanceFieldIndex++, constants.tryEvaluate(field.initializer().tokens()).orElse(null)));
                    }
                }
            }
        }

        emitClassConstructor(writer, file, localTypeNames, layout, superInternal, decl.constructorParams(), instanceFieldPlans, nativeEmitter, helperOwners);
        emitStaticInitializer(writer, layout, staticFieldPlans, nativeEmitter, helperOwners);
        emitDeclaredMethods(writer, file, localTypeNames, layout, decl.members(), instanceFieldDescriptors, staticFieldDescriptors, false, nativeEmitter, helperOwners);
        nativeEmitter.emitPendingLambdaMethods(writer, layout.simpleName());
        writer.visitEnd();
        writeClass(outputDirectory, ownerInternal, writer.toByteArray());
    }

    private void emitInterface(Ast.SourceFile file, Ast.InterfaceDecl decl, Set<String> localTypeNames, Path outputDirectory, NativeBodyEmitter nativeEmitter, Set<String> helperOwners) throws IOException {
        String ownerInternal = internalName(file.packageName(), decl.name());
        String helperInternal = internalName(file.packageName(), decl.name() + "$JlBody");
        String[] interfaces = resolveInterfaces(file, decl.extendsTypes(), localTypeNames);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(classFileVersion, interfaceAccess(decl.modifiers()), ownerInternal, null, "java/lang/Object", interfaces);
        writer.visitSource(file.originalFileName(), null);

        OwnerLayout layout = new OwnerLayout(ownerInternal, helperInternal, decl.name(), false, true, false);
        Map<String, String> staticFieldDescriptors = new LinkedHashMap<>();
        List<FieldPlan> staticFieldPlans = new ArrayList<>();
        int staticFieldIndex = 0;
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                staticFieldDescriptors.put(field.name(), descriptor);
                writer.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, field.name(), descriptor, null, null).visitEnd();
                if (field.initializer() != null) {
                    staticFieldPlans.add(new FieldPlan(field.name(), descriptor, true, field, staticFieldIndex++, constants.tryEvaluate(field.initializer().tokens()).orElse(null)));
                }
            }
        }
        emitStaticInitializer(writer, layout, staticFieldPlans, nativeEmitter, helperOwners);
        emitDeclaredMethods(writer, file, localTypeNames, layout, decl.members(), Map.of(), staticFieldDescriptors, false, nativeEmitter, helperOwners);
        nativeEmitter.emitPendingLambdaMethods(writer, layout.simpleName());
        writer.visitEnd();
        writeClass(outputDirectory, ownerInternal, writer.toByteArray());
    }

    private void emitRecord(Ast.SourceFile file, Ast.RecordDecl decl, Set<String> localTypeNames, Path outputDirectory, NativeBodyEmitter nativeEmitter, Set<String> helperOwners) throws IOException {
        String ownerInternal = internalName(file.packageName(), decl.name());
        String helperInternal = internalName(file.packageName(), decl.name() + "$JlBody");
        String[] interfaces = resolveInterfaces(file, decl.implementsTypes(), localTypeNames);
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(classFileVersion, recordAccess(decl.modifiers()), ownerInternal, null, "java/lang/Record", interfaces);
        writer.visitSource(file.originalFileName(), null);

        OwnerLayout layout = new OwnerLayout(ownerInternal, helperInternal, decl.name(), true, false, false);
        Map<String, String> instanceFieldDescriptors = new LinkedHashMap<>();
        Map<String, String> staticFieldDescriptors = new LinkedHashMap<>();
        List<FieldPlan> staticFieldPlans = new ArrayList<>();
        int staticFieldIndex = 0;

        for (Ast.Param component : decl.components()) {
            String descriptor = types.descriptor(file, component.type(), localTypeNames, false);
            instanceFieldDescriptors.put(component.name(), descriptor);
            writer.visitRecordComponent(component.name(), descriptor, null).visitEnd();
            writer.visitField(ACC_PRIVATE | ACC_FINAL, component.name(), descriptor, null, null).visitEnd();
        }
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                staticFieldDescriptors.put(field.name(), descriptor);
                writer.visitField(fieldAccess(field.modifiers(), true, false, !field.mutable()), field.name(), descriptor, null, null).visitEnd();
                if (field.initializer() != null) {
                    staticFieldPlans.add(new FieldPlan(field.name(), descriptor, true, field, staticFieldIndex++, constants.tryEvaluate(field.initializer().tokens()).orElse(null)));
                }
            }
        }

        emitRecordConstructor(writer, layout, decl.components(), instanceFieldDescriptors);
        emitStaticInitializer(writer, layout, staticFieldPlans, nativeEmitter, helperOwners);
        emitRecordAccessors(writer, layout, decl.components(), instanceFieldDescriptors);
        emitRecordEquals(writer, layout, decl.components(), instanceFieldDescriptors);
        emitRecordHashCode(writer, layout, decl.components(), instanceFieldDescriptors);
        emitRecordToString(writer, layout, decl.components(), instanceFieldDescriptors);
        emitDeclaredMethods(writer, file, localTypeNames, layout, decl.members(), instanceFieldDescriptors, staticFieldDescriptors, true, nativeEmitter, helperOwners);
        nativeEmitter.emitPendingLambdaMethods(writer, layout.simpleName());
        writer.visitEnd();
        writeClass(outputDirectory, ownerInternal, writer.toByteArray());
    }

    private void emitObject(Ast.SourceFile file, Ast.ObjectDecl decl, Set<String> localTypeNames, Path outputDirectory, NativeBodyEmitter nativeEmitter, Set<String> helperOwners) throws IOException {
        String ownerInternal = internalName(file.packageName(), decl.name());
        String helperInternal = internalName(file.packageName(), decl.name() + "$JlBody");
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(classFileVersion, classAccess(forceFinal(decl.modifiers()), false, true), ownerInternal, null, "java/lang/Object", null);
        writer.visitSource(file.originalFileName(), null);

        OwnerLayout layout = new OwnerLayout(ownerInternal, helperInternal, decl.name(), false, false, true);
        Map<String, String> staticFieldDescriptors = new LinkedHashMap<>();
        List<FieldPlan> staticFieldPlans = new ArrayList<>();
        int staticFieldIndex = 0;
        for (Ast.Member member : decl.members()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                staticFieldDescriptors.put(field.name(), descriptor);
                writer.visitField(fieldAccess(field.modifiers(), true, true, !field.mutable()), field.name(), descriptor, null, null).visitEnd();
                if (field.initializer() != null) {
                    staticFieldPlans.add(new FieldPlan(field.name(), descriptor, true, field, staticFieldIndex++, constants.tryEvaluate(field.initializer().tokens()).orElse(null)));
                }
            }
        }
        emitPrivateNoArgConstructor(writer, ownerInternal, decl.name());
        emitStaticInitializer(writer, layout, staticFieldPlans, nativeEmitter, helperOwners);
        emitDeclaredMethods(writer, file, localTypeNames, layout, decl.members(), Map.of(), staticFieldDescriptors, false, nativeEmitter, helperOwners);
        nativeEmitter.emitPendingLambdaMethods(writer, layout.simpleName());
        writer.visitEnd();
        writeClass(outputDirectory, ownerInternal, writer.toByteArray());
    }

    private void emitModule(Ast.SourceFile file, Set<String> localTypeNames, Path outputDirectory, NativeBodyEmitter nativeEmitter, Set<String> helperOwners) throws IOException {
        String ownerInternal = internalName(file.packageName(), file.moduleName());
        String helperInternal = internalName(file.packageName(), file.moduleName() + "$JlBody");
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        writer.visit(classFileVersion, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, ownerInternal, null, "java/lang/Object", null);
        writer.visitSource(file.originalFileName(), null);

        OwnerLayout layout = new OwnerLayout(ownerInternal, helperInternal, file.moduleName(), false, false, true);
        Map<String, String> staticFieldDescriptors = new LinkedHashMap<>();
        List<FieldPlan> staticFieldPlans = new ArrayList<>();
        int staticFieldIndex = 0;
        for (Ast.Member member : file.moduleMembers()) {
            if (member instanceof Ast.FieldDecl field) {
                String descriptor = types.descriptor(file, field.type(), localTypeNames, false);
                staticFieldDescriptors.put(field.name(), descriptor);
                writer.visitField(fieldAccess(field.modifiers(), true, true, !field.mutable()), field.name(), descriptor, null, null).visitEnd();
                if (field.initializer() != null) {
                    staticFieldPlans.add(new FieldPlan(field.name(), descriptor, true, field, staticFieldIndex++, constants.tryEvaluate(field.initializer().tokens()).orElse(null)));
                }
            }
        }
        emitPrivateNoArgConstructor(writer, ownerInternal, file.moduleName());
        emitStaticInitializer(writer, layout, staticFieldPlans, nativeEmitter, helperOwners);
        emitDeclaredMethods(writer, file, localTypeNames, layout, file.moduleMembers(), Map.of(), staticFieldDescriptors, false, nativeEmitter, helperOwners);
        nativeEmitter.emitPendingLambdaMethods(writer, layout.simpleName());
        writer.visitEnd();
        writeClass(outputDirectory, ownerInternal, writer.toByteArray());
    }

    private void emitClassConstructor(ClassWriter writer,
                                      Ast.SourceFile file,
                                      Set<String> localTypeNames,
                                      OwnerLayout layout,
                                      String superInternal,
                                      List<Ast.Param> constructorParams,
                                      List<FieldPlan> instanceFieldPlans,
                                      NativeBodyEmitter nativeEmitter,
                                      Set<String> helperOwners) {
        List<String> descriptors = new ArrayList<>();
        for (Ast.Param param : constructorParams) {
            descriptors.add(types.descriptor(file, param.type(), localTypeNames, false));
        }
        String descriptor = methodDescriptor(descriptors, "V");
        MethodVisitor mv = writer.visitMethod(ACC_PUBLIC, "<init>", descriptor, null, null);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitMethodInsn(INVOKESPECIAL, superInternal, "<init>", "()V", false);
        int slot = 1;
        for (int i = 0; i < constructorParams.size(); i++) {
            Ast.Param param = constructorParams.get(i);
            String fieldDescriptor = descriptors.get(i);
            mv.visitVarInsn(ALOAD, 0);
            loadVariable(mv, fieldDescriptor, slot);
            mv.visitFieldInsn(PUTFIELD, layout.ownerInternalName(), param.name(), fieldDescriptor);
            slot += types.parameterSize(fieldDescriptor);
        }
        for (FieldPlan plan : instanceFieldPlans) {
            mv.visitVarInsn(ALOAD, 0);
            emitFieldValue(mv, layout, plan, nativeEmitter, helperOwners);
            mv.visitFieldInsn(PUTFIELD, layout.ownerInternalName(), plan.name(), plan.descriptor());
        }
        mv.visitInsn(RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private void emitRecordConstructor(ClassWriter writer, OwnerLayout layout, List<Ast.Param> components, Map<String, String> componentDescriptors) {
        List<String> paramDescriptors = new ArrayList<>();
        for (Ast.Param component : components) {
            paramDescriptors.add(componentDescriptors.get(component.name()));
        }
        String descriptor = methodDescriptor(paramDescriptors, "V");
        MethodVisitor mv = writer.visitMethod(ACC_PUBLIC, "<init>", descriptor, null, null);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitMethodInsn(INVOKESPECIAL, "java/lang/Record", "<init>", "()V", false);
        int slot = 1;
        for (Ast.Param component : components) {
            String fieldDescriptor = componentDescriptors.get(component.name());
            mv.visitVarInsn(ALOAD, 0);
            loadVariable(mv, fieldDescriptor, slot);
            mv.visitFieldInsn(PUTFIELD, layout.ownerInternalName(), component.name(), fieldDescriptor);
            slot += types.parameterSize(fieldDescriptor);
        }
        mv.visitInsn(RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private void emitRecordAccessors(ClassWriter writer, OwnerLayout layout, List<Ast.Param> components, Map<String, String> componentDescriptors) {
        for (Ast.Param component : components) {
            String descriptor = componentDescriptors.get(component.name());
            MethodVisitor mv = writer.visitMethod(ACC_PUBLIC | ACC_FINAL, component.name(), "()" + descriptor, null, null);
            mv.visitCode();
            mv.visitVarInsn(ALOAD, 0);
            mv.visitFieldInsn(GETFIELD, layout.ownerInternalName(), component.name(), descriptor);
            emitReturn(mv, descriptor);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
    }

    private void emitRecordEquals(ClassWriter writer, OwnerLayout layout, List<Ast.Param> components, Map<String, String> componentDescriptors) {
        MethodVisitor mv = writer.visitMethod(ACC_PUBLIC | ACC_FINAL, "equals", "(Ljava/lang/Object;)Z", null, null);
        mv.visitCode();
        Label notSame = new Label();
        Label nonNull = new Label();
        Label sameClass = new Label();
        Label returnFalse = new Label();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitJumpInsn(IF_ACMPNE, notSame);
        mv.visitInsn(ICONST_1);
        mv.visitInsn(IRETURN);
        mv.visitLabel(notSame);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitJumpInsn(IFNONNULL, nonNull);
        mv.visitInsn(ICONST_0);
        mv.visitInsn(IRETURN);
        mv.visitLabel(nonNull);
        mv.visitVarInsn(ALOAD, 0);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        mv.visitJumpInsn(IF_ACMPEQ, sameClass);
        mv.visitInsn(ICONST_0);
        mv.visitInsn(IRETURN);
        mv.visitLabel(sameClass);
        mv.visitVarInsn(ALOAD, 1);
        mv.visitTypeInsn(CHECKCAST, layout.ownerInternalName());
        mv.visitVarInsn(ASTORE, 2);
        for (Ast.Param component : components) {
            String descriptor = componentDescriptors.get(component.name());
            emitComponentEquality(mv, layout.ownerInternalName(), component.name(), descriptor, returnFalse);
        }
        mv.visitInsn(ICONST_1);
        mv.visitInsn(IRETURN);
        mv.visitLabel(returnFalse);
        mv.visitInsn(ICONST_0);
        mv.visitInsn(IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private void emitComponentEquality(MethodVisitor mv, String ownerInternal, String fieldName, String descriptor, Label returnFalse) {
        switch (descriptor) {
            case "J" -> {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitVarInsn(ALOAD, 2);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitInsn(LCMP);
                mv.visitJumpInsn(IFNE, returnFalse);
            }
            case "F" -> {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitVarInsn(ALOAD, 2);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitMethodInsn(INVOKESTATIC, "java/lang/Float", "compare", "(FF)I", false);
                mv.visitJumpInsn(IFNE, returnFalse);
            }
            case "D" -> {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitVarInsn(ALOAD, 2);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitMethodInsn(INVOKESTATIC, "java/lang/Double", "compare", "(DD)I", false);
                mv.visitJumpInsn(IFNE, returnFalse);
            }
            case "Z", "B", "C", "S", "I" -> {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitVarInsn(ALOAD, 2);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitJumpInsn(IF_ICMPNE, returnFalse);
            }
            default -> {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitVarInsn(ALOAD, 2);
                mv.visitFieldInsn(GETFIELD, ownerInternal, fieldName, descriptor);
                mv.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
                mv.visitJumpInsn(IFEQ, returnFalse);
            }
        }
    }

    private void emitRecordHashCode(ClassWriter writer, OwnerLayout layout, List<Ast.Param> components, Map<String, String> componentDescriptors) {
        MethodVisitor mv = writer.visitMethod(ACC_PUBLIC | ACC_FINAL, "hashCode", "()I", null, null);
        mv.visitCode();
        pushIntConstant(mv, components.size());
        mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
        for (int i = 0; i < components.size(); i++) {
            Ast.Param component = components.get(i);
            String descriptor = componentDescriptors.get(component.name());
            mv.visitInsn(DUP);
            pushIntConstant(mv, i);
            mv.visitVarInsn(ALOAD, 0);
            mv.visitFieldInsn(GETFIELD, layout.ownerInternalName(), component.name(), descriptor);
            boxIfNeeded(mv, descriptor);
            mv.visitInsn(AASTORE);
        }
        mv.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "hash", "([Ljava/lang/Object;)I", false);
        mv.visitInsn(IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private void emitRecordToString(ClassWriter writer, OwnerLayout layout, List<Ast.Param> components, Map<String, String> componentDescriptors) {
        MethodVisitor mv = writer.visitMethod(ACC_PUBLIC | ACC_FINAL, "toString", "()Ljava/lang/String;", null, null);
        mv.visitCode();
        mv.visitTypeInsn(NEW, "java/lang/StringBuilder");
        mv.visitInsn(DUP);
        mv.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
        mv.visitLdcInsn(layout.simpleName() + "[");
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
        for (int i = 0; i < components.size(); i++) {
            Ast.Param component = components.get(i);
            if (i > 0) {
                mv.visitLdcInsn(", ");
                mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
            }
            mv.visitLdcInsn(component.name() + "=");
            mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
            mv.visitVarInsn(ALOAD, 0);
            String descriptor = componentDescriptors.get(component.name());
            mv.visitFieldInsn(GETFIELD, layout.ownerInternalName(), component.name(), descriptor);
            mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", appendDescriptor(descriptor), false);
        }
        mv.visitLdcInsn("]");
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
        mv.visitInsn(ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private void emitPrivateNoArgConstructor(ClassWriter writer, String ownerInternal, String simpleName) {
        MethodVisitor mv = writer.visitMethod(ACC_PRIVATE, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(ALOAD, 0);
        mv.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private void emitStaticInitializer(ClassWriter writer, OwnerLayout layout, List<FieldPlan> fieldPlans, NativeBodyEmitter nativeEmitter, Set<String> helperOwners) {
        if (fieldPlans.isEmpty()) {
            return;
        }
        MethodVisitor mv = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        for (FieldPlan plan : fieldPlans) {
            emitFieldValue(mv, layout, plan, nativeEmitter, helperOwners);
            mv.visitFieldInsn(PUTSTATIC, layout.ownerInternalName(), plan.name(), plan.descriptor());
        }
        mv.visitInsn(RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private void emitFieldValue(MethodVisitor mv, OwnerLayout layout, FieldPlan plan, NativeBodyEmitter nativeEmitter, Set<String> helperOwners) {
        if (plan.constantValue() != null) {
            pushConstant(mv, plan.constantValue(), plan.descriptor());
            return;
        }
        String fieldReason = fieldDirectUnsupportedReason(nativeEmitter, layout, plan);
        if (fieldReason == null) {
            boolean emitted = nativeEmitter.emitFieldInitializer(mv, layout.simpleName(), plan.field(), plan.isStatic());
            if (!emitted) {
                throw new CompilationException("Native field initializer probe mismatch for " + layout.simpleName() + "." + plan.name());
            }
            return;
        }
        throw new CompilationException(formatUnsupportedDirectMessage("field initializer", layout.simpleName(), plan.name(), fieldReason));
    }

    private String fieldDirectUnsupportedReason(NativeBodyEmitter nativeEmitter, OwnerLayout layout, FieldPlan plan) {
        ClassWriter probeWriter = new ClassWriter(0);
        MethodVisitor probe = probeWriter.visitMethod(ACC_STATIC, "__probeField", "()V", null, null);
        probe.visitCode();
        NativeBodyEmitter probeEmitter = nativeEmitter.fork();
        boolean supported = probeEmitter.emitFieldInitializer(probe, layout.simpleName(), plan.field(), plan.isStatic());
        probe.visitEnd();
        return supported ? null : probeEmitter.lastUnsupportedReason();
    }

    private String methodDirectUnsupportedReason(NativeBodyEmitter nativeEmitter, OwnerLayout layout, Ast.MethodDecl method, boolean staticMethod) {
        ClassWriter probeWriter = new ClassWriter(0);
        MethodVisitor probe = probeWriter.visitMethod(ACC_PUBLIC | (staticMethod ? ACC_STATIC : 0), "__probeMethod", "()V", null, null);
        probe.visitCode();
        NativeBodyEmitter probeEmitter = nativeEmitter.fork();
        boolean supported = probeEmitter.emitMethodBody(probe, layout.simpleName(), method, staticMethod);
        probe.visitEnd();
        return supported ? null : probeEmitter.lastUnsupportedReason();
    }

    private String formatUnsupportedDirectMessage(String kind, String ownerSimpleName, String memberName, String reason) {
        StringBuilder message = new StringBuilder("Direct backend cannot emit ")
                .append(kind)
                .append(" natively: ")
                .append(ownerSimpleName)
                .append('.')
                .append(memberName);
        if (reason != null && !reason.isBlank()) {
            message.append(" (reason: ").append(reason).append(')');
        }
        return message.toString();
    }

    private void emitDeclaredMethods(ClassWriter writer,
                                     Ast.SourceFile file,
                                     Set<String> localTypeNames,
                                     OwnerLayout layout,
                                     List<Ast.Member> members,
                                     Map<String, String> instanceFieldDescriptors,
                                     Map<String, String> staticFieldDescriptors,
                                     boolean recordLike,
                                     NativeBodyEmitter nativeEmitter,
                                     Set<String> helperOwners) {
        int methodIndex = 0;
        for (Ast.Member member : members) {
            if (member instanceof Ast.MethodDecl method) {
                emitDeclaredMethod(writer, file, localTypeNames, layout, method, methodIndex, instanceFieldDescriptors, staticFieldDescriptors, recordLike, nativeEmitter, helperOwners);
                methodIndex++;
            }
        }
    }

    private void emitDeclaredMethod(ClassWriter writer,
                                    Ast.SourceFile file,
                                    Set<String> localTypeNames,
                                    OwnerLayout layout,
                                    Ast.MethodDecl method,
                                    int methodIndex,
                                    Map<String, String> instanceFieldDescriptors,
                                    Map<String, String> staticFieldDescriptors,
                                    boolean recordLike,
                                    NativeBodyEmitter nativeEmitter,
                                    Set<String> helperOwners) {
        boolean staticMethod = layout.implicitlyStatic() || method.modifiers().contains("static") || (layout.interfaceLike() && method.modifiers().contains("static"));
        int access = methodAccess(method.modifiers(), layout, method);
        List<String> parameterDescriptors = new ArrayList<>();
        for (Ast.Param param : method.params()) {
            parameterDescriptors.add(types.descriptor(file, param.type(), localTypeNames, false));
        }
        String returnDescriptor = types.descriptor(file, method.returnType(), localTypeNames, true);
        String descriptor = methodDescriptor(parameterDescriptors, returnDescriptor);
        MethodVisitor mv = writer.visitMethod(access, method.name(), descriptor, null, null);
        if (method.body() instanceof Ast.EmptyBody) {
            if ((access & (ACC_ABSTRACT | ACC_NATIVE)) == 0 && !layout.interfaceLike()) {
                throw new CompilationException("Methods without bodies must be abstract or native: " + layout.simpleName() + "." + method.name());
            }
            mv.visitEnd();
            return;
        }

        String methodReason = methodDirectUnsupportedReason(nativeEmitter, layout, method, staticMethod);
        if (methodReason == null) {
            mv.visitCode();
            boolean emitted = nativeEmitter.emitMethodBody(mv, layout.simpleName(), method, staticMethod);
            if (!emitted) {
                throw new CompilationException("Native method probe mismatch for " + layout.simpleName() + "." + method.name());
            }
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            return;
        }

        throw new CompilationException(formatUnsupportedDirectMessage("method body", layout.simpleName(), method.name(), methodReason));
    }

    private boolean emitDirectSimpleMethod(MethodVisitor mv, Ast.Expr expression, SimpleMethodContext context) {
        Ast.Expr folded = new Ast.Expr(constants.fold(expression.tokens()));
        List<Token> tokens = trimTokens(folded.tokens());
        if (tokens.isEmpty()) {
            return false;
        }
        mv.visitCode();
        if (tokens.size() == 1) {
            Operand operand = resolveOperand(tokens.get(0), context);
            if (operand == null || !canReturn(operand.descriptor(), context.returnDescriptor())) {
                return false;
            }
            operand.emit(mv);
            emitReturn(mv, context.returnDescriptor());
            return true;
        }
        if (tokens.size() == 2 && (tokens.get(0).text().equals("-") || tokens.get(0).text().equals("!") || tokens.get(0).text().equals("not"))) {
            Operand operand = resolveOperand(tokens.get(1), context);
            if (operand == null) {
                return false;
            }
            String operator = tokens.get(0).text();
            if ((operator.equals("!") || operator.equals("not")) && !"Z".equals(operand.descriptor())) {
                return false;
            }
            if (operator.equals("-") && !isNumericDescriptor(operand.descriptor())) {
                return false;
            }
            operand.emit(mv);
            if (operator.equals("!") || operator.equals("not")) {
                Label trueLabel = new Label();
                Label endLabel = new Label();
                mv.visitJumpInsn(IFEQ, trueLabel);
                mv.visitInsn(ICONST_0);
                mv.visitJumpInsn(GOTO, endLabel);
                mv.visitLabel(trueLabel);
                mv.visitInsn(ICONST_1);
                mv.visitLabel(endLabel);
                emitReturn(mv, context.returnDescriptor());
                return canReturn("Z", context.returnDescriptor());
            }
            switch (operand.descriptor()) {
                case "I", "B", "C", "S", "Z" -> mv.visitInsn(INEG);
                case "J" -> mv.visitInsn(LNEG);
                case "F" -> mv.visitInsn(FNEG);
                case "D" -> mv.visitInsn(DNEG);
                default -> {
                    return false;
                }
            }
            emitReturn(mv, context.returnDescriptor());
            return canReturn(promoteIntLike(operand.descriptor()), context.returnDescriptor());
        }
        if (tokens.size() == 3) {
            Operand left = resolveOperand(tokens.get(0), context);
            Operand right = resolveOperand(tokens.get(2), context);
            if (left == null || right == null) {
                return false;
            }
            String operator = tokens.get(1).text();
            if ((operator.equals("&&") || operator.equals("and") || operator.equals("||") || operator.equals("or"))
                    && "Z".equals(left.descriptor()) && "Z".equals(right.descriptor())) {
                left.emit(mv);
                right.emit(mv);
                mv.visitInsn(operator.equals("&&") || operator.equals("and") ? IAND : IOR);
                if (!canReturn("Z", context.returnDescriptor())) {
                    return false;
                }
                emitReturn(mv, context.returnDescriptor());
                return true;
            }
            if (isNumericDescriptor(left.descriptor()) && isNumericDescriptor(right.descriptor()) && isArithmetic(operator)) {
                String target = numericPromotion(left.descriptor(), right.descriptor());
                left.emit(mv);
                widenIfNeeded(mv, left.descriptor(), target);
                right.emit(mv);
                widenIfNeeded(mv, right.descriptor(), target);
                mv.visitInsn(arithmeticOpcode(operator, target));
                if (!canReturn(target, context.returnDescriptor())) {
                    return false;
                }
                emitReturn(mv, context.returnDescriptor());
                return true;
            }
            if (isComparison(operator)) {
                String result = emitComparison(mv, left, right, operator);
                if (result != null && canReturn(result, context.returnDescriptor())) {
                    emitReturn(mv, context.returnDescriptor());
                    return true;
                }
            }
        }
        return false;
    }

    private String emitComparison(MethodVisitor mv, Operand left, Operand right, String operator) {
        if (isNumericDescriptor(left.descriptor()) && isNumericDescriptor(right.descriptor())) {
            String target = numericPromotion(left.descriptor(), right.descriptor());
            left.emit(mv);
            widenIfNeeded(mv, left.descriptor(), target);
            right.emit(mv);
            widenIfNeeded(mv, right.descriptor(), target);
            Label trueLabel = new Label();
            Label endLabel = new Label();
            switch (target) {
                case "J" -> {
                    mv.visitInsn(LCMP);
                    emitIntComparisonJump(mv, operator, trueLabel);
                }
                case "F" -> {
                    mv.visitInsn(FCMPL);
                    emitIntComparisonJump(mv, operator, trueLabel);
                }
                case "D" -> {
                    mv.visitInsn(DCMPL);
                    emitIntComparisonJump(mv, operator, trueLabel);
                }
                default -> emitIntBinaryComparisonJump(mv, operator, trueLabel);
            }
            mv.visitInsn(ICONST_0);
            mv.visitJumpInsn(GOTO, endLabel);
            mv.visitLabel(trueLabel);
            mv.visitInsn(ICONST_1);
            mv.visitLabel(endLabel);
            return "Z";
        }
        if ("==".equals(operator) || "!=".equals(operator)) {
            Label trueLabel = new Label();
            Label endLabel = new Label();
            left.emit(mv);
            right.emit(mv);
            if (isReferenceDescriptor(left.descriptor()) && isReferenceDescriptor(right.descriptor())) {
                mv.visitJumpInsn(operator.equals("==") ? IF_ACMPEQ : IF_ACMPNE, trueLabel);
            } else if (isIntLike(left.descriptor()) && isIntLike(right.descriptor())) {
                mv.visitJumpInsn(operator.equals("==") ? IF_ICMPEQ : IF_ICMPNE, trueLabel);
            } else {
                return null;
            }
            mv.visitInsn(ICONST_0);
            mv.visitJumpInsn(GOTO, endLabel);
            mv.visitLabel(trueLabel);
            mv.visitInsn(ICONST_1);
            mv.visitLabel(endLabel);
            return "Z";
        }
        return null;
    }

    private Operand resolveOperand(Token token, SimpleMethodContext context) {
        return switch (token.type()) {
            case NUMBER -> {
                ConstantValue value = constants.tryEvaluate(List.of(token)).orElse(null);
                if (value == null) {
                    yield null;
                }
                String descriptor = switch (value.kind()) {
                    case LONG -> "J";
                    case FLOAT -> "F";
                    case DOUBLE -> "D";
                    case INT, CHAR -> "I";
                    default -> null;
                };
                if (descriptor == null) {
                    yield null;
                }
                yield new Operand(descriptor, mv -> pushConstant(mv, value, descriptor));
            }
            case STRING -> {
                ConstantValue value = constants.tryEvaluate(List.of(token)).orElse(null);
                if (value == null) {
                    yield null;
                }
                yield new Operand("Ljava/lang/String;", mv -> pushConstant(mv, value, "Ljava/lang/String;"));
            }
            case CHARACTER -> {
                ConstantValue value = constants.tryEvaluate(List.of(token)).orElse(null);
                if (value == null) {
                    yield null;
                }
                yield new Operand("I", mv -> pushConstant(mv, value, "I"));
            }
            case IDENTIFIER -> {
                ConstantValue value = constants.tryEvaluate(List.of(token)).orElse(null);
                if (value != null) {
                    String descriptor = switch (value.kind()) {
                        case BOOLEAN -> "Z";
                        case NULL -> "Ljava/lang/Object;";
                        default -> null;
                    };
                    if (descriptor != null) {
                        yield new Operand(descriptor, mv -> pushConstant(mv, value, descriptor));
                    }
                }
                if (context.parameterSlots().containsKey(token.text())) {
                    int slot = context.parameterSlots().get(token.text());
                    String descriptor = context.parameterDescriptors().get(token.text());
                    yield new Operand(descriptor, mv -> loadVariable(mv, descriptor, slot));
                }
                if (!context.staticMethod() && context.instanceFieldDescriptors().containsKey(token.text())) {
                    String descriptor = context.instanceFieldDescriptors().get(token.text());
                    yield new Operand(descriptor, mv -> {
                        mv.visitVarInsn(ALOAD, 0);
                        mv.visitFieldInsn(GETFIELD, context.ownerInternalName(), token.text(), descriptor);
                    });
                }
                if (context.staticFieldDescriptors().containsKey(token.text())) {
                    String descriptor = context.staticFieldDescriptors().get(token.text());
                    yield new Operand(descriptor, mv -> mv.visitFieldInsn(GETSTATIC, context.ownerInternalName(), token.text(), descriptor));
                }
                yield null;
            }
            default -> null;
        };
    }

    private Ast.Expr extractDirectExpression(Ast.MethodBody body) {
        if (body instanceof Ast.ExprBody exprBody) {
            return exprBody.expression();
        }
        if (body instanceof Ast.BlockBody blockBody && blockBody.block().statements().size() == 1) {
            Ast.Stmt stmt = blockBody.block().statements().get(0);
            if (stmt instanceof Ast.ReturnStmt returnStmt && returnStmt.expression() != null) {
                return returnStmt.expression();
            }
        }
        return null;
    }

    private void pushConstant(MethodVisitor mv, ConstantValue value, String descriptor) {
        switch (value.kind()) {
            case NULL -> mv.visitInsn(ACONST_NULL);
            case BOOLEAN -> pushIntConstant(mv, value.asBoolean() ? 1 : 0);
            case CHAR -> pushIntConstant(mv, value.asInt());
            case INT -> pushIntConstant(mv, value.asInt());
            case LONG -> mv.visitLdcInsn(value.asLong());
            case FLOAT -> mv.visitLdcInsn(value.asFloat());
            case DOUBLE -> mv.visitLdcInsn(value.asDouble());
            case STRING -> mv.visitLdcInsn(value.asString());
        }
    }

    private void pushIntConstant(MethodVisitor mv, int value) {
        switch (value) {
            case -1 -> mv.visitInsn(ICONST_M1);
            case 0 -> mv.visitInsn(ICONST_0);
            case 1 -> mv.visitInsn(ICONST_1);
            case 2 -> mv.visitInsn(ICONST_2);
            case 3 -> mv.visitInsn(ICONST_3);
            case 4 -> mv.visitInsn(ICONST_4);
            case 5 -> mv.visitInsn(ICONST_5);
            default -> mv.visitLdcInsn(value);
        }
    }

    private void loadVariable(MethodVisitor mv, String descriptor, int slot) {
        switch (descriptor) {
            case "J" -> mv.visitVarInsn(LLOAD, slot);
            case "F" -> mv.visitVarInsn(FLOAD, slot);
            case "D" -> mv.visitVarInsn(DLOAD, slot);
            case "B", "C", "S", "I", "Z" -> mv.visitVarInsn(ILOAD, slot);
            default -> mv.visitVarInsn(ALOAD, slot);
        }
    }

    private void emitReturn(MethodVisitor mv, String descriptor) {
        switch (descriptor) {
            case "V" -> mv.visitInsn(RETURN);
            case "J" -> mv.visitInsn(LRETURN);
            case "F" -> mv.visitInsn(FRETURN);
            case "D" -> mv.visitInsn(DRETURN);
            case "B", "C", "S", "I", "Z" -> mv.visitInsn(IRETURN);
            default -> mv.visitInsn(ARETURN);
        }
    }

    private boolean canReturn(String producedDescriptor, String returnDescriptor) {
        if (returnDescriptor.equals(producedDescriptor)) {
            return true;
        }
        if (isIntLike(producedDescriptor) && isIntLike(returnDescriptor)) {
            return true;
        }
        return isReferenceDescriptor(producedDescriptor) && isReferenceDescriptor(returnDescriptor);
    }

    private boolean isReferenceDescriptor(String descriptor) {
        return descriptor.startsWith("L") || descriptor.startsWith("[");
    }

    private boolean isIntLike(String descriptor) {
        return switch (descriptor) {
            case "B", "C", "S", "I", "Z" -> true;
            default -> false;
        };
    }

    private boolean isNumericDescriptor(String descriptor) {
        return switch (promoteIntLike(descriptor)) {
            case "I", "J", "F", "D" -> true;
            default -> false;
        };
    }

    private String promoteIntLike(String descriptor) {
        return isIntLike(descriptor) ? "I" : descriptor;
    }

    private String numericPromotion(String left, String right) {
        String a = promoteIntLike(left);
        String b = promoteIntLike(right);
        if ("D".equals(a) || "D".equals(b)) {
            return "D";
        }
        if ("F".equals(a) || "F".equals(b)) {
            return "F";
        }
        if ("J".equals(a) || "J".equals(b)) {
            return "J";
        }
        return "I";
    }

    private void widenIfNeeded(MethodVisitor mv, String source, String target) {
        String from = promoteIntLike(source);
        if (from.equals(target)) {
            return;
        }
        switch (from + "->" + target) {
            case "I->J" -> mv.visitInsn(I2L);
            case "I->F" -> mv.visitInsn(I2F);
            case "I->D" -> mv.visitInsn(I2D);
            case "J->F" -> mv.visitInsn(L2F);
            case "J->D" -> mv.visitInsn(L2D);
            case "F->D" -> mv.visitInsn(F2D);
            default -> throw new IllegalStateException("Unsupported numeric widening: " + from + " -> " + target);
        }
    }

    private boolean isArithmetic(String operator) {
        return switch (operator) {
            case "+", "-", "*", "/", "%" -> true;
            default -> false;
        };
    }

    private boolean isComparison(String operator) {
        return switch (operator) {
            case "==", "!=", "<", ">", "<=", ">=" -> true;
            default -> false;
        };
    }

    private int arithmeticOpcode(String operator, String descriptor) {
        return switch (descriptor) {
            case "J" -> switch (operator) {
                case "+" -> LADD;
                case "-" -> LSUB;
                case "*" -> LMUL;
                case "/" -> LDIV;
                case "%" -> LREM;
                default -> throw new IllegalStateException(operator);
            };
            case "F" -> switch (operator) {
                case "+" -> FADD;
                case "-" -> FSUB;
                case "*" -> FMUL;
                case "/" -> FDIV;
                case "%" -> FREM;
                default -> throw new IllegalStateException(operator);
            };
            case "D" -> switch (operator) {
                case "+" -> DADD;
                case "-" -> DSUB;
                case "*" -> DMUL;
                case "/" -> DDIV;
                case "%" -> DREM;
                default -> throw new IllegalStateException(operator);
            };
            default -> switch (operator) {
                case "+" -> IADD;
                case "-" -> ISUB;
                case "*" -> IMUL;
                case "/" -> IDIV;
                case "%" -> IREM;
                default -> throw new IllegalStateException(operator);
            };
        };
    }

    private void emitIntComparisonJump(MethodVisitor mv, String operator, Label trueLabel) {
        switch (operator) {
            case "==" -> mv.visitJumpInsn(IFEQ, trueLabel);
            case "!=" -> mv.visitJumpInsn(IFNE, trueLabel);
            case "<" -> mv.visitJumpInsn(IFLT, trueLabel);
            case ">" -> mv.visitJumpInsn(IFGT, trueLabel);
            case "<=" -> mv.visitJumpInsn(IFLE, trueLabel);
            case ">=" -> mv.visitJumpInsn(IFGE, trueLabel);
            default -> throw new IllegalStateException(operator);
        }
    }

    private void emitIntBinaryComparisonJump(MethodVisitor mv, String operator, Label trueLabel) {
        switch (operator) {
            case "==" -> mv.visitJumpInsn(IF_ICMPEQ, trueLabel);
            case "!=" -> mv.visitJumpInsn(IF_ICMPNE, trueLabel);
            case "<" -> mv.visitJumpInsn(IF_ICMPLT, trueLabel);
            case ">" -> mv.visitJumpInsn(IF_ICMPGT, trueLabel);
            case "<=" -> mv.visitJumpInsn(IF_ICMPLE, trueLabel);
            case ">=" -> mv.visitJumpInsn(IF_ICMPGE, trueLabel);
            default -> throw new IllegalStateException(operator);
        }
    }

    private void boxIfNeeded(MethodVisitor mv, String descriptor) {
        switch (descriptor) {
            case "Z" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;", false);
            case "B" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Byte", "valueOf", "(B)Ljava/lang/Byte;", false);
            case "C" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Character", "valueOf", "(C)Ljava/lang/Character;", false);
            case "S" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Short", "valueOf", "(S)Ljava/lang/Short;", false);
            case "I" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false);
            case "J" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Long", "valueOf", "(J)Ljava/lang/Long;", false);
            case "F" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Float", "valueOf", "(F)Ljava/lang/Float;", false);
            case "D" -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Double", "valueOf", "(D)Ljava/lang/Double;", false);
            default -> {
            }
        }
    }

    private String appendDescriptor(String descriptor) {
        return switch (descriptor) {
            case "Z" -> "(Z)Ljava/lang/StringBuilder;";
            case "C" -> "(C)Ljava/lang/StringBuilder;";
            case "B", "S", "I" -> "(I)Ljava/lang/StringBuilder;";
            case "J" -> "(J)Ljava/lang/StringBuilder;";
            case "F" -> "(F)Ljava/lang/StringBuilder;";
            case "D" -> "(D)Ljava/lang/StringBuilder;";
            default -> "(Ljava/lang/Object;)Ljava/lang/StringBuilder;";
        };
    }

    private String[] resolveInterfaces(Ast.SourceFile file, List<String> names, Set<String> localTypeNames) {
        String[] interfaces = new String[names.size()];
        for (int i = 0; i < names.size(); i++) {
            interfaces[i] = types.internalName(file, names.get(i), localTypeNames);
        }
        return interfaces;
    }

    private String methodDescriptor(List<String> parameterDescriptors, String returnDescriptor) {
        StringBuilder builder = new StringBuilder();
        builder.append('(');
        for (String descriptor : parameterDescriptors) {
            builder.append(descriptor);
        }
        builder.append(')').append(returnDescriptor);
        return builder.toString();
    }

    private List<String> prependOwner(String ownerInternalName, List<String> parameterDescriptors) {
        List<String> values = new ArrayList<>();
        values.add('L' + ownerInternalName + ';');
        values.addAll(parameterDescriptors);
        return values;
    }

    private int classAccess(List<String> modifiers, boolean defaultFinal, boolean forceFinal) {
        int access = ACC_SUPER;
        List<String> values = ensureTypeAccess(modifiers);
        for (String modifier : values) {
            access |= modifierAccess(modifier);
        }
        if (defaultFinal || forceFinal) {
            access |= ACC_FINAL;
        }
        return access;
    }

    private int interfaceAccess(List<String> modifiers) {
        int access = ACC_INTERFACE | ACC_ABSTRACT;
        for (String modifier : ensureTypeAccess(modifiers)) {
            if (!modifier.equals("abstract")) {
                access |= modifierAccess(modifier);
            }
        }
        return access;
    }

    private int recordAccess(List<String> modifiers) {
        int access = ACC_SUPER | ACC_FINAL | ACC_RECORD;
        for (String modifier : ensureTypeAccess(modifiers)) {
            if (!modifier.equals("final")) {
                access |= modifierAccess(modifier);
            }
        }
        return access;
    }

    private int fieldAccess(List<String> modifiers, boolean forceStatic, boolean forceStaticForOwner, boolean forceFinal) {
        int access = 0;
        boolean hasAccess = modifiers.contains("public") || modifiers.contains("private") || modifiers.contains("protected");
        if (!hasAccess) {
            access |= ACC_PUBLIC;
        }
        for (String modifier : modifiers) {
            access |= modifierAccess(modifier);
        }
        if (forceStatic || forceStaticForOwner) {
            access |= ACC_STATIC;
        }
        if (forceFinal) {
            access |= ACC_FINAL;
        }
        return access;
    }

    private int methodAccess(List<String> modifiers, OwnerLayout layout, Ast.MethodDecl method) {
        int access = 0;
        boolean hasAccess = modifiers.contains("public") || modifiers.contains("private") || modifiers.contains("protected");
        if (!hasAccess) {
            access |= layout.interfaceLike() ? ACC_PUBLIC : ACC_PUBLIC;
        }
        for (String modifier : modifiers) {
            access |= modifierAccess(modifier);
        }
        if (layout.implicitlyStatic() && (access & ACC_STATIC) == 0) {
            access |= ACC_STATIC;
        }
        if (layout.interfaceLike() && !(method.body() instanceof Ast.EmptyBody) && (access & ACC_STATIC) == 0 && (access & ACC_PRIVATE) == 0) {
            access |= ACC_PUBLIC;
            access &= ~ACC_ABSTRACT;
        }
        if (layout.interfaceLike() && method.body() instanceof Ast.EmptyBody && (access & ACC_STATIC) == 0) {
            access |= ACC_ABSTRACT | ACC_PUBLIC;
        }
        return access;
    }

    private int modifierAccess(String modifier) {
        return switch (modifier) {
            case "public" -> ACC_PUBLIC;
            case "private" -> ACC_PRIVATE;
            case "protected" -> ACC_PROTECTED;
            case "static" -> ACC_STATIC;
            case "final" -> ACC_FINAL;
            case "abstract" -> ACC_ABSTRACT;
            case "native" -> ACC_NATIVE;
            case "synchronized" -> ACC_SYNCHRONIZED;
            case "strictfp" -> ACC_STRICT;
            case "transient" -> ACC_TRANSIENT;
            case "volatile" -> ACC_VOLATILE;
            default -> 0;
        };
    }

    private List<String> ensureTypeAccess(List<String> modifiers) {
        if (modifiers.contains("public") || modifiers.contains("private") || modifiers.contains("protected")) {
            return modifiers;
        }
        List<String> values = new ArrayList<>(modifiers);
        values.add(0, "public");
        return values;
    }

    private List<String> forceFinal(List<String> modifiers) {
        List<String> values = new ArrayList<>(modifiers);
        if (!values.contains("final")) {
            values.add("final");
        }
        return values;
    }

    private void collectMainCandidates(Ast.SourceFile file, String simpleName, List<Ast.Member> members, boolean implicitlyStatic, List<String> mainCandidates) {
        for (Ast.Member member : members) {
            if (member instanceof Ast.MethodDecl method && isMainMethod(method, implicitlyStatic)) {
                mainCandidates.add(file.packageName() == null || file.packageName().isBlank() ? simpleName : file.packageName() + '.' + simpleName);
            }
        }
    }

    private boolean isMainMethod(Ast.MethodDecl method, boolean implicitlyStatic) {
        if (!method.name().equals("main")) {
            return false;
        }
        if (!implicitlyStatic && !method.modifiers().contains("static")) {
            return false;
        }
        String returnType = types.stripGenerics(new JavaEmitter().emitType(method.returnType(), true)).replace(" ", "");
        if (!returnType.equals("void") && !returnType.equals("Void")) {
            return false;
        }
        if (method.params().size() != 1) {
            return false;
        }
        String paramType = new JavaEmitter().emitType(method.params().get(0).type(), false).replace(" ", "");
        return paramType.equals("String[]") || paramType.equals("java.lang.String[]");
    }

    private Set<String> localTypeNames(Ast.SourceFile file) {
        Set<String> values = new LinkedHashSet<>();
        for (Ast.TopLevelType type : file.topLevelTypes()) {
            values.add(type.name());
        }
        if (!file.moduleMembers().isEmpty()) {
            values.add(file.moduleName());
        }
        return values;
    }

    private int classFileVersion(int release) {
        if (release < 8) {
            throw new IllegalArgumentException("--release must be 8 or newer");
        }
        return 44 + release;
    }

    private boolean hasUnsupportedTopLevelAccess(Ast.SourceFile file) {
        for (Ast.TopLevelType type : file.topLevelTypes()) {
            if (type.modifiers().contains("private") || type.modifiers().contains("protected")) {
                return true;
            }
        }
        return false;
    }

    private boolean hasStaticInstanceMethodNameCollision(List<Ast.Member> members) {
        Set<String> instanceNames = new LinkedHashSet<>();
        Set<String> staticNames = new LinkedHashSet<>();
        for (Ast.Member member : members) {
            if (member instanceof Ast.MethodDecl method) {
                if (method.modifiers().contains("static")) {
                    staticNames.add(method.name());
                } else {
                    instanceNames.add(method.name());
                }
            }
        }
        for (String name : instanceNames) {
            if (staticNames.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsUnsupportedToken(Ast.SourceFile file, String text) {
        for (Ast.TopLevelType type : file.topLevelTypes()) {
            if (containsUnsupportedToken(type, text)) {
                return true;
            }
        }
        for (Ast.Member member : file.moduleMembers()) {
            if (containsUnsupportedToken(member, text)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsUnsupportedToken(Ast.TopLevelType type, String text) {
        List<Ast.Member> members = switch (type) {
            case Ast.ClassDecl classDecl -> classDecl.members();
            case Ast.InterfaceDecl interfaceDecl -> interfaceDecl.members();
            case Ast.RecordDecl recordDecl -> recordDecl.members();
            case Ast.ObjectDecl objectDecl -> objectDecl.members();
        };
        for (Ast.Member member : members) {
            if (containsUnsupportedToken(member, text)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsUnsupportedToken(Ast.Member member, String text) {
        if (member instanceof Ast.FieldDecl field) {
            return containsUnsupportedToken(field.initializer(), text);
        }
        Ast.MethodDecl method = (Ast.MethodDecl) member;
        return switch (method.body()) {
            case Ast.EmptyBody ignored -> false;
            case Ast.ExprBody exprBody -> containsUnsupportedToken(exprBody.expression(), text);
            case Ast.BlockBody blockBody -> containsUnsupportedToken(blockBody.block(), text);
        };
    }

    private boolean containsUnsupportedToken(Ast.BlockStmt block, String text) {
        for (Ast.Stmt stmt : block.statements()) {
            if (containsUnsupportedToken(stmt, text)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsUnsupportedToken(Ast.Stmt stmt, String text) {
        return switch (stmt) {
            case Ast.BlockStmt block -> containsUnsupportedToken(block, text);
            case Ast.IfStmt ifStmt -> containsUnsupportedToken(ifStmt.condition(), text)
                    || containsUnsupportedToken(ifStmt.thenBranch(), text)
                    || (ifStmt.elseBranch() != null && containsUnsupportedToken(ifStmt.elseBranch(), text));
            case Ast.WhileStmt whileStmt -> containsUnsupportedToken(whileStmt.condition(), text) || containsUnsupportedToken(whileStmt.body(), text);
            case Ast.ForEachStmt forEachStmt -> containsUnsupportedToken(forEachStmt.iterable(), text) || containsUnsupportedToken(forEachStmt.body(), text);
            case Ast.ForRawStmt ignored -> false;
            case Ast.ReturnStmt returnStmt -> containsUnsupportedToken(returnStmt.expression(), text);
            case Ast.ThrowStmt throwStmt -> containsUnsupportedToken(throwStmt.expression(), text);
            case Ast.BreakStmt ignoredBreak -> false;
            case Ast.ContinueStmt ignoredContinue -> false;
            case Ast.VarDeclStmt varDeclStmt -> containsUnsupportedToken(varDeclStmt.initializer(), text);
            case Ast.ExprStmt exprStmt -> containsUnsupportedToken(exprStmt.expression(), text);
        };
    }

    private boolean containsUnsupportedToken(Ast.Expr expr, String text) {
        if (expr == null) {
            return false;
        }
        for (Token token : expr.tokens()) {
            if (token.text().equals(text)) {
                return true;
            }
        }
        return false;
    }

    private List<Token> trimTokens(List<Token> tokens) {
        List<Token> result = new ArrayList<>();
        for (Token token : tokens) {
            if (token.type() != Token.TokenType.NEWLINE && token.type() != Token.TokenType.EOF) {
                result.add(token);
            }
        }
        return result;
    }

    private String internalName(String packageName, String simpleName) {
        if (packageName == null || packageName.isBlank()) {
            return simpleName;
        }
        return packageName.replace('.', '/') + '/' + simpleName;
    }

    private void writeClass(Path outputDirectory, String internalName, byte[] bytes) throws IOException {
        Path target = outputDirectory.resolve(internalName + ".class");
        Files.createDirectories(target.getParent());
        Files.write(target, bytes);
    }

    public record DirectCompileResult(List<GeneratedSource> helperSources, List<String> mainCandidates) {
    }

    private record OwnerLayout(String ownerInternalName,
                               String helperInternalName,
                               String simpleName,
                               boolean recordLike,
                               boolean interfaceLike,
                               boolean implicitlyStatic) {
    }

    private record FieldPlan(String name,
                             String descriptor,
                             boolean isStatic,
                             Ast.FieldDecl field,
                             int helperIndex,
                             ConstantValue constantValue) {
    }

    private record SimpleMethodContext(String ownerInternalName,
                                       boolean staticMethod,
                                       String returnDescriptor,
                                       List<String> orderedParameterDescriptors,
                                       List<Ast.Param> params,
                                       Map<String, String> instanceFieldDescriptors,
                                       Map<String, String> staticFieldDescriptors,
                                       Map<String, Integer> parameterSlots,
                                       Map<String, String> parameterDescriptors) {
        SimpleMethodContext(String ownerInternalName,
                            boolean staticMethod,
                            String returnDescriptor,
                            List<String> orderedParameterDescriptors,
                            List<Ast.Param> params,
                            Map<String, String> instanceFieldDescriptors,
                            Map<String, String> staticFieldDescriptors) {
            this(ownerInternalName,
                    staticMethod,
                    returnDescriptor,
                    orderedParameterDescriptors,
                    params,
                    instanceFieldDescriptors,
                    staticFieldDescriptors,
                    buildParameterSlots(staticMethod, orderedParameterDescriptors, params),
                    buildParameterDescriptors(params, orderedParameterDescriptors));
        }

        private static Map<String, Integer> buildParameterSlots(boolean staticMethod, List<String> descriptors, List<Ast.Param> params) {
            Map<String, Integer> slots = new HashMap<>();
            int slot = staticMethod ? 0 : 1;
            TypeResolver resolver = new TypeResolver();
            for (int i = 0; i < params.size(); i++) {
                slots.put(params.get(i).name(), slot);
                slot += resolver.parameterSize(descriptors.get(i));
            }
            return slots;
        }

        private static Map<String, String> buildParameterDescriptors(List<Ast.Param> params, List<String> descriptors) {
            Map<String, String> values = new HashMap<>();
            for (int i = 0; i < params.size(); i++) {
                values.put(params.get(i).name(), descriptors.get(i));
            }
            return values;
        }
    }

    @FunctionalInterface
    private interface Emitter {
        void emit(MethodVisitor mv);
    }

    private record Operand(String descriptor, Emitter emitter) {
        void emit(MethodVisitor mv) {
            emitter.emit(mv);
        }
    }
}
