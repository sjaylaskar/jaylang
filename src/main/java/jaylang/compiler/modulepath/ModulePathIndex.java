/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler.modulepath;

import java.lang.module.Configuration;
import java.lang.module.FindException;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ResolutionException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class ModulePathIndex {
    private final List<Path> entries;
    private final Set<String> availableModules;
    private final Map<String, Set<String>> exportedPackageModules;
    private final Set<String> rootModules;
    private final Set<String> resolvedModules;
    private final ModuleLayer layer;
    private final ClassLoader loader;

    public ModulePathIndex(String modulePath, String addModules) {
        this.entries = List.copyOf(split(modulePath));
        if (entries.isEmpty()) {
            this.availableModules = Set.of();
            this.exportedPackageModules = Map.of();
            this.rootModules = Set.of();
            this.resolvedModules = Set.of();
            this.layer = null;
            this.loader = ClassLoader.getPlatformClassLoader();
            return;
        }
        try {
            ModuleFinder finder = ModuleFinder.of(entries.toArray(Path[]::new));
            Set<String> available = new LinkedHashSet<>();
            Map<String, Set<String>> packageModules = new LinkedHashMap<>();
            finder.findAll().forEach(reference -> {
                ModuleDescriptor descriptor = reference.descriptor();
                String moduleName = descriptor.name();
                available.add(moduleName);
                for (ModuleDescriptor.Exports exports : descriptor.exports()) {
                    if (exports.isQualified()) {
                        continue;
                    }
                    packageModules.computeIfAbsent(exports.source(), ignored -> new LinkedHashSet<>()).add(moduleName);
                }
            });
            Set<String> roots = computeRoots(addModules, available);
            Configuration configuration = ModuleLayer.boot().configuration().resolveAndBind(finder, ModuleFinder.of(), roots);
            ModuleLayer.Controller controller = ModuleLayer.defineModulesWithOneLoader(configuration, List.of(ModuleLayer.boot()), ClassLoader.getPlatformClassLoader());
            this.availableModules = Set.copyOf(available);
            this.exportedPackageModules = freezePackageModules(packageModules);
            this.rootModules = Set.copyOf(roots);
            Set<String> resolved = new LinkedHashSet<>();
            controller.layer().modules().forEach(module -> resolved.add(module.getName()));
            this.resolvedModules = Set.copyOf(resolved);
            this.layer = controller.layer();
            this.loader = controller.layer().modules().stream()
                    .findFirst()
                    .map(module -> controller.layer().findLoader(module.getName()))
                    .orElse(ClassLoader.getPlatformClassLoader());
        } catch (FindException | ResolutionException ex) {
            throw new IllegalArgumentException("Invalid module path: " + ex.getMessage(), ex);
        }
    }

    public List<Path> entries() {
        return entries;
    }

    public Set<String> availableModules() {
        return availableModules;
    }

    public Set<String> rootModules() {
        return rootModules;
    }

    public Set<String> resolvedModules() {
        return resolvedModules;
    }

    public Set<String> modulesExportingPackage(String packageName) {
        if (packageName == null || packageName.isBlank()) {
            return Set.of();
        }
        return exportedPackageModules.getOrDefault(packageName, Set.of());
    }

    public Optional<Class<?>> tryLoadClass(String qualifiedName) {
        if (layer == null || qualifiedName == null || qualifiedName.isBlank()) {
            return Optional.empty();
        }
        try {
            Class<?> cls = Class.forName(qualifiedName, false, loader);
            Module module = cls.getModule();
            if (module.getLayer() == layer && resolvedModules.contains(module.getName())) {
                return Optional.of(cls);
            }
            return Optional.empty();
        } catch (ClassNotFoundException | LinkageError ex) {
            return Optional.empty();
        }
    }

    public boolean isExportedToUnnamedModule(Class<?> cls) {
        if (layer == null) {
            return true;
        }
        Module module = cls.getModule();
        if (module.getLayer() != layer) {
            return true;
        }
        Package pkg = cls.getPackage();
        String packageName = pkg == null ? "" : pkg.getName();
        return module.isExported(packageName, ModulePathIndex.class.getModule());
    }

    public ClassLoader loader() {
        return loader;
    }

    private static Map<String, Set<String>> freezePackageModules(Map<String, Set<String>> source) {
        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : source.entrySet()) {
            frozen.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        return Map.copyOf(frozen);
    }

    private static Set<String> computeRoots(String addModules, Set<String> available) {
        if (available.isEmpty()) {
            return Set.of();
        }
        if (addModules == null || addModules.isBlank()) {
            return Set.copyOf(available);
        }
        Set<String> requested = new LinkedHashSet<>();
        for (String token : addModules.split(",")) {
            String value = token.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.equals("ALL-MODULE-PATH")) {
                return Set.copyOf(available);
            }
            requested.add(value);
        }
        if (requested.isEmpty()) {
            return Set.copyOf(available);
        }
        return Set.copyOf(requested);
    }

    private static List<Path> split(String modulePath) {
        if (modulePath == null || modulePath.isBlank()) {
            return List.of();
        }
        String separator = System.getProperty("path.separator");
        Set<Path> values = new LinkedHashSet<>();
        for (String rawEntry : modulePath.split(java.util.regex.Pattern.quote(separator))) {
            if (rawEntry == null || rawEntry.isBlank()) {
                continue;
            }
            values.add(Path.of(rawEntry).toAbsolutePath().normalize());
        }
        return new ArrayList<>(values);
    }
}
