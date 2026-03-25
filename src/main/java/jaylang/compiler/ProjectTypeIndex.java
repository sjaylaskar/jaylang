/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

public final class ProjectTypeIndex {
    private final Set<String> qualifiedNames;

    private ProjectTypeIndex(Set<String> qualifiedNames) {
        this.qualifiedNames = qualifiedNames;
    }

    public static ProjectTypeIndex empty() {
        return new ProjectTypeIndex(Set.of());
    }

    public static ProjectTypeIndex fromSources(Collection<Ast.SourceFile> sources) {
        Set<String> names = new LinkedHashSet<>();
        for (Ast.SourceFile source : sources) {
            for (Ast.TopLevelType type : source.topLevelTypes()) {
                names.add(qualifiedName(source.packageName(), type.name()));
            }
            if (!source.moduleMembers().isEmpty()) {
                names.add(qualifiedName(source.packageName(), source.moduleName()));
            }
        }
        return new ProjectTypeIndex(Set.copyOf(names));
    }

    public boolean contains(String qualifiedName) {
        return qualifiedNames.contains(qualifiedName);
    }

    private static String qualifiedName(String packageName, String simpleName) {
        return packageName == null || packageName.isBlank() ? simpleName : packageName + '.' + simpleName;
    }
}
