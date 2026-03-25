/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler.classpath;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public final class ClasspathIndex implements AutoCloseable {
    private final List<Path> entries;
    private final URLClassLoader loader;

    public ClasspathIndex(String classPath, ClassLoader parent) {
        this.entries = List.copyOf(expand(classPath));
        this.loader = entries.isEmpty()
                ? null
                : new URLClassLoader(entries.stream().map(ClasspathIndex::toUrl).toArray(URL[]::new), parent);
    }

    public List<Path> entries() {
        return entries;
    }

    public Optional<Class<?>> tryLoadClass(String qualifiedName) {
        if (loader == null || qualifiedName == null || qualifiedName.isBlank()) {
            return Optional.empty();
        }
        try {
            Class<?> cls = Class.forName(qualifiedName, false, loader);
            return owns(cls) ? Optional.of(cls) : Optional.empty();
        } catch (ClassNotFoundException | LinkageError ex) {
            return Optional.empty();
        }
    }

    public ClassLoader loader() {
        return loader;
    }

    private boolean owns(Class<?> cls) {
        ClassLoader value = cls.getClassLoader();
        while (value != null) {
            if (value == loader) {
                return true;
            }
            value = value.getParent();
        }
        return false;
    }

    private static List<Path> expand(String classPath) {
        if (classPath == null || classPath.isBlank()) {
            return List.of();
        }
        String separator = System.getProperty("path.separator");
        Set<Path> values = new LinkedHashSet<>();
        for (String rawEntry : classPath.split(java.util.regex.Pattern.quote(separator))) {
            if (rawEntry == null || rawEntry.isBlank()) {
                continue;
            }
            if (rawEntry.equals("*")) {
                values.addAll(expandWildcard(Path.of(".")));
                continue;
            }
            if (rawEntry.endsWith("/*") || rawEntry.endsWith("\\*")) {
                String prefix = rawEntry.substring(0, rawEntry.length() - 2);
                values.addAll(expandWildcard(Path.of(prefix)));
                continue;
            }
            values.add(Path.of(rawEntry).toAbsolutePath().normalize());
        }
        return new ArrayList<>(values);
    }

    private static List<Path> expandWildcard(Path directory) {
        List<Path> values = new ArrayList<>();
        if (!Files.isDirectory(directory)) {
            return values;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, entry -> Files.isRegularFile(entry)
                && entry.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar"))) {
            for (Path entry : stream) {
                values.add(entry.toAbsolutePath().normalize());
            }
        } catch (IOException ignored) {
            // Best effort expansion keeps the CLI forgiving like the Java launcher.
        }
        values.sort(java.util.Comparator.comparing(Path::toString));
        return values;
    }

    private static URL toUrl(Path path) {
        try {
            return path.toUri().toURL();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid classpath entry: " + path, ex);
        }
    }

    @Override
    public void close() throws IOException {
        if (loader != null) {
            loader.close();
        }
    }
}
