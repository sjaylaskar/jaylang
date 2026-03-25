/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static org.objectweb.asm.Opcodes.ASM9;
import static org.objectweb.asm.Opcodes.ACC_FINAL;
import static org.objectweb.asm.Opcodes.ACC_PUBLIC;
import static org.objectweb.asm.Opcodes.ACC_STATIC;

public final class BytecodePostProcessor {
    public void installNestHelpers(Path helperClassesDirectory, Path outputDirectory, Iterable<GeneratedSource> generatedSources) throws IOException {
        for (GeneratedSource generated : generatedSources) {
            if (!generated.isNestHelperStub()) {
                continue;
            }
            String hostInternalName = generated.nestHostFullyQualifiedName().replace('.', '/');
            String helperInternalName = generated.nestHelperFullyQualifiedName().replace('.', '/');
            Path helperClassFile = helperClassesDirectory.resolve(helperInternalName + ".class");
            if (!Files.exists(helperClassFile)) {
                throw new CompilationException("Missing compiled helper class: " + helperClassFile);
            }
            Path targetHelperClass = outputDirectory.resolve(helperInternalName + ".class");
            Path parent = targetHelperClass.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(helperClassFile, targetHelperClass, StandardCopyOption.REPLACE_EXISTING);

            Path ownerClassFile = outputDirectory.resolve(hostInternalName + ".class");
            if (!Files.exists(ownerClassFile)) {
                throw new CompilationException("Missing owner class for helper nest patch: " + ownerClassFile);
            }
            int innerAccess = readInnerClassAccess(helperClassFile, helperInternalName, hostInternalName);
            patchOwnerClass(ownerClassFile, helperInternalName, hostInternalName, innerAccess);
        }
    }

    private int readInnerClassAccess(Path helperClassFile, String helperInternalName, String hostInternalName) throws IOException {
        byte[] bytes = Files.readAllBytes(helperClassFile);
        final int[] access = {ACC_STATIC | ACC_FINAL};
        ClassReader reader = new ClassReader(bytes);
        reader.accept(new ClassVisitor(ASM9) {
            @Override
            public void visitInnerClass(String name, String outerName, String innerName, int innerAccess) {
                if (helperInternalName.equals(name) && hostInternalName.equals(outerName) && "JlBody".equals(innerName)) {
                    access[0] = innerAccess;
                }
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return access[0];
    }

    private void patchOwnerClass(Path ownerClassFile, String helperInternalName, String hostInternalName, int helperInnerAccess) throws IOException {
        byte[] original = Files.readAllBytes(ownerClassFile);
        ClassReader reader = new ClassReader(original);
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new ClassVisitor(ASM9, writer) {
            private boolean hasNestMember;
            private boolean hasInnerClassEntry;

            @Override
            public void visitNestMember(String nestMember) {
                if (helperInternalName.equals(nestMember)) {
                    hasNestMember = true;
                }
                super.visitNestMember(nestMember);
            }

            @Override
            public void visitInnerClass(String name, String outerName, String innerName, int access) {
                if (helperInternalName.equals(name) && hostInternalName.equals(outerName) && "JlBody".equals(innerName)) {
                    hasInnerClassEntry = true;
                }
                super.visitInnerClass(name, outerName, innerName, access);
            }

            @Override
            public void visitEnd() {
                if (!hasNestMember) {
                    super.visitNestMember(helperInternalName);
                }
                if (!hasInnerClassEntry) {
                    int access = helperInnerAccess == 0 ? ACC_STATIC | ACC_FINAL : helperInnerAccess;
                    super.visitInnerClass(helperInternalName, hostInternalName, "JlBody", access);
                }
                super.visitEnd();
            }
        }, 0);
        Files.write(ownerClassFile, writer.toByteArray());
    }

    public static int defaultInnerAccess(boolean interfaceHost) {
        return (interfaceHost ? ACC_PUBLIC : 0) | ACC_STATIC | ACC_FINAL;
    }
}
