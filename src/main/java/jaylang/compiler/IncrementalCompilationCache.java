/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Properties;

public final class IncrementalCompilationCache {
    private static final int SCHEMA_VERSION = 1;

    private final Path outputDirectory;
    private final Path cacheRoot;
    private final Path metadataDirectory;
    private final Path artifactsDirectory;

    public IncrementalCompilationCache(Path outputDirectory) throws IOException {
        this.outputDirectory = outputDirectory.toAbsolutePath().normalize();
        this.cacheRoot = this.outputDirectory.resolve(".jaylang-cache");
        this.metadataDirectory = cacheRoot.resolve("metadata");
        this.artifactsDirectory = cacheRoot.resolve("artifacts");
        Files.createDirectories(metadataDirectory);
        Files.createDirectories(artifactsDirectory);
    }

    public Probe probe(Path sourcePath,
                       String sourceHash,
                       String optionsFingerprint,
                       String projectAbiFingerprint,
                       String javaInputFingerprint) throws IOException {
        String key = sourceKey(sourcePath);
        Metadata metadata = readMetadata(key);
        if (metadata == null) {
            return Probe.miss(key, List.of(), List.of());
        }
        boolean valid = metadata.schemaVersion == SCHEMA_VERSION
                && Objects.equals(metadata.sourceHash, sourceHash)
                && Objects.equals(metadata.optionsFingerprint, optionsFingerprint)
                && Objects.equals(metadata.projectAbiFingerprint, projectAbiFingerprint)
                && Objects.equals(metadata.javaInputFingerprint, javaInputFingerprint)
                && artifactsPresent(key, metadata.outputFiles);
        return new Probe(key, valid, metadata.outputFiles, metadata.mainCandidates);
    }

    public void restore(Probe probe) throws IOException {
        Path artifactRoot = artifactDirectory(probe.key());
        for (String relativeOutput : probe.outputFiles()) {
            Path source = artifactRoot.resolve(relativeOutput);
            if (!Files.exists(source)) {
                throw new CompilationException("Missing cached artifact: " + source);
            }
            Path target = outputDirectory.resolve(relativeOutput);
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public void deleteOutputs(List<String> outputFiles) throws IOException {
        for (String relativeOutput : outputFiles) {
            Path target = outputDirectory.resolve(relativeOutput);
            Files.deleteIfExists(target);
            pruneEmptyParents(target.getParent());
        }
    }

    public void store(Path sourcePath,
                      String sourceHash,
                      String optionsFingerprint,
                      String projectAbiFingerprint,
                      String javaInputFingerprint,
                      List<String> outputFiles,
                      List<String> mainCandidates) throws IOException {
        String key = sourceKey(sourcePath);
        Path artifactRoot = artifactDirectory(key);
        deleteTree(artifactRoot);
        Files.createDirectories(artifactRoot);
        for (String relativeOutput : outputFiles) {
            Path source = outputDirectory.resolve(relativeOutput);
            if (!Files.exists(source)) {
                throw new CompilationException("Missing output for incremental cache store: " + source);
            }
            Path target = artifactRoot.resolve(relativeOutput);
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
        writeMetadata(key, new Metadata(
                SCHEMA_VERSION,
                sourceHash,
                optionsFingerprint,
                projectAbiFingerprint,
                javaInputFingerprint,
                List.copyOf(outputFiles),
                List.copyOf(mainCandidates)
        ));
    }

    private boolean artifactsPresent(String key, List<String> outputFiles) {
        Path artifactRoot = artifactDirectory(key);
        for (String relativeOutput : outputFiles) {
            if (!Files.exists(artifactRoot.resolve(relativeOutput))) {
                return false;
            }
        }
        return true;
    }

    private String sourceKey(Path sourcePath) {
        return JayLangCompiler.sha256Hex(sourcePath.toAbsolutePath().normalize().toString());
    }

    private Path metadataPath(String key) {
        return metadataDirectory.resolve(key + ".properties");
    }

    private Path artifactDirectory(String key) {
        return artifactsDirectory.resolve(key);
    }

    private Metadata readMetadata(String key) throws IOException {
        Path path = metadataPath(key);
        if (!Files.exists(path)) {
            return null;
        }
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(path)) {
            properties.load(input);
        }
        int schemaVersion = Integer.parseInt(properties.getProperty("schema", "0"));
        String sourceHash = properties.getProperty("sourceHash", "");
        String optionsFingerprint = properties.getProperty("optionsFingerprint", "");
        String projectAbiFingerprint = properties.getProperty("projectAbiFingerprint", "");
        String javaInputFingerprint = properties.getProperty("javaInputFingerprint", "");
        List<String> outputFiles = readList(properties, "outputFiles");
        List<String> mainCandidates = readList(properties, "mainCandidates");
        return new Metadata(schemaVersion, sourceHash, optionsFingerprint, projectAbiFingerprint, javaInputFingerprint, outputFiles, mainCandidates);
    }

    private void writeMetadata(String key, Metadata metadata) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("schema", Integer.toString(metadata.schemaVersion));
        properties.setProperty("sourceHash", metadata.sourceHash);
        properties.setProperty("optionsFingerprint", metadata.optionsFingerprint);
        properties.setProperty("projectAbiFingerprint", metadata.projectAbiFingerprint);
        properties.setProperty("javaInputFingerprint", metadata.javaInputFingerprint);
        writeList(properties, "outputFiles", metadata.outputFiles);
        writeList(properties, "mainCandidates", metadata.mainCandidates);
        Path path = metadataPath(key);
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (OutputStream output = Files.newOutputStream(path)) {
            properties.store(output, "JayLang incremental compilation cache");
        }
    }

    private List<String> readList(Properties properties, String key) {
        int count = Integer.parseInt(properties.getProperty(key + ".count", "0"));
        List<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(properties.getProperty(key + '.' + i, ""));
        }
        return List.copyOf(values);
    }

    private void writeList(Properties properties, String key, List<String> values) {
        properties.setProperty(key + ".count", Integer.toString(values.size()));
        for (int i = 0; i < values.size(); i++) {
            properties.setProperty(key + '.' + i, values.get(i));
        }
    }

    private void pruneEmptyParents(Path directory) throws IOException {
        Path current = directory;
        while (current != null && !current.equals(outputDirectory) && !current.equals(cacheRoot)) {
            if (!Files.isDirectory(current)) {
                current = current.getParent();
                continue;
            }
            try (var stream = Files.list(current)) {
                if (stream.findAny().isPresent()) {
                    return;
                }
            }
            Files.deleteIfExists(current);
            current = current.getParent();
        }
    }

    private void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var paths = Files.walk(root)) {
            paths.sorted((left, right) -> Integer.compare(right.getNameCount(), left.getNameCount()))
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ex) {
                            throw new RuntimeIOException(ex);
                        }
                    });
        } catch (RuntimeIOException ex) {
            throw ex.getCause();
        }
    }

    public record Probe(String key, boolean hit, List<String> outputFiles, List<String> mainCandidates) {
        static Probe miss(String key, List<String> outputFiles, List<String> mainCandidates) {
            return new Probe(key, false, List.copyOf(outputFiles), List.copyOf(mainCandidates));
        }
    }

    private record Metadata(int schemaVersion,
                            String sourceHash,
                            String optionsFingerprint,
                            String projectAbiFingerprint,
                            String javaInputFingerprint,
                            List<String> outputFiles,
                            List<String> mainCandidates) {
    }

    private static final class RuntimeIOException extends RuntimeException {
        private RuntimeIOException(IOException cause) {
            super(cause);
        }

        @Override
        public IOException getCause() {
            return (IOException) super.getCause();
        }
    }
}
