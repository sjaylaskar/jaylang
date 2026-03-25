/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public final class ProjectModel {
    private final Map<String, ProjectOwnerInfo> ownersByDescriptor;

    private ProjectModel(Map<String, ProjectOwnerInfo> ownersByDescriptor) {
        this.ownersByDescriptor = Map.copyOf(ownersByDescriptor);
    }

    public static ProjectModel empty() {
        return new ProjectModel(Map.of());
    }

    public static ProjectModel fromSources(Collection<Ast.SourceFile> sources, TypeResolver types) {
        Map<String, ProjectOwnerInfo> owners = new LinkedHashMap<>();
        for (Ast.SourceFile source : sources) {
            Set<String> localTypeNames = localTypeNames(source);
            for (Ast.TopLevelType type : source.topLevelTypes()) {
                ProjectOwnerInfo owner = switch (type) {
                    case Ast.ClassDecl classDecl -> ProjectOwnerInfo.fromClass(source, classDecl, localTypeNames, types);
                    case Ast.InterfaceDecl interfaceDecl -> ProjectOwnerInfo.fromInterface(source, interfaceDecl, localTypeNames, types);
                    case Ast.RecordDecl recordDecl -> ProjectOwnerInfo.fromRecord(source, recordDecl, localTypeNames, types);
                    case Ast.ObjectDecl objectDecl -> ProjectOwnerInfo.fromObject(source, objectDecl, localTypeNames, types);
                };
                owners.put(owner.descriptor(), owner);
            }
            if (!source.moduleMembers().isEmpty()) {
                ProjectOwnerInfo owner = ProjectOwnerInfo.forModule(source, localTypeNames, types);
                owners.put(owner.descriptor(), owner);
            }
        }
        return new ProjectModel(owners);
    }

    public ProjectOwnerInfo ownerByDescriptor(String descriptor) {
        return ownersByDescriptor.get(descriptor);
    }

    public java.util.Collection<ProjectOwnerInfo> owners() {
        return ownersByDescriptor.values();
    }

    private static Set<String> localTypeNames(Ast.SourceFile file) {
        Set<String> values = new LinkedHashSet<>();
        for (Ast.TopLevelType type : file.topLevelTypes()) {
            values.add(type.name());
        }
        if (!file.moduleMembers().isEmpty()) {
            values.add(file.moduleName());
        }
        return values;
    }
}
