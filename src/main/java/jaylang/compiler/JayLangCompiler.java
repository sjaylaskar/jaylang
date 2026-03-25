/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import jaylang.compiler.resolve.SymbolResolver;
import jaylang.compiler.javasrc.JavaSourceIndex;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class JayLangCompiler {
    private static final String INCREMENTAL_FINGERPRINT_VERSION = "jaylang-cache-v2";
    private static final Pattern JAVA_PACKAGE_PATTERN = Pattern.compile("(?m)^\\s*package\\s+([\\w.]+)\\s*;");
    private static final Pattern JAVA_MAIN_PATTERN = Pattern.compile("(?s)\\bstatic\\s+void\\s+main\\s*\\(\\s*String\\s*\\[\\s*]\\s*\\w*");

    private final JavaEmitter emitter = new JavaEmitter();
    private final JayOptimizer optimizer = new JayOptimizer();
    private final BytecodePostProcessor postProcessor = new BytecodePostProcessor();

    public CompilationResult compile(List<Path> sources, Path outputDirectory, String userClassPath, Path generatedJavaDirectory) {
        return compile(sources, outputDirectory, userClassPath, generatedJavaDirectory, BackendMode.DIRECT);
    }

    public CompilationResult compile(List<Path> sources,
                                     Path outputDirectory,
                                     String userClassPath,
                                     Path generatedJavaDirectory,
                                     BackendMode backendMode) {
        return compile(sources, outputDirectory, new CompilerOptions(userClassPath, null, null, null, false, false), generatedJavaDirectory, backendMode);
    }

    public CompilationResult compile(List<Path> sources,
                                     Path outputDirectory,
                                     CompilerOptions options,
                                     Path generatedJavaDirectory,
                                     BackendMode backendMode) {
        CompilerOptions effectiveOptions = options == null ? CompilerOptions.defaults() : options;
        try {
            Files.createDirectories(outputDirectory);
            Path javaOutDir = generatedJavaDirectory != null
                    ? generatedJavaDirectory
                    : Files.createTempDirectory("jaylang-java-");
            Files.createDirectories(javaOutDir);

            boolean incrementalEnabled = effectiveOptions.incremental() && generatedJavaDirectory == null;
            if (effectiveOptions.incremental() && generatedJavaDirectory != null && effectiveOptions.verbose()) {
                System.err.println("[jaylang] incremental cache disabled because --emit-java requires fresh generated sources");
            }

            List<GeneratedSource> generatedSources = new ArrayList<>();
            List<String> mainCandidates = new ArrayList<>();
            List<Path> regularJavaSourceFiles = new ArrayList<>();
            Map<Path, String> userJavaSourceTexts = new LinkedHashMap<>();
            Map<Path, String> jaySourceTexts = new LinkedHashMap<>();
            Map<Path, Ast.SourceFile> jaySources = new LinkedHashMap<>();

            for (Path source : sources) {
                Path readableSource = requireReadableSource(source);
                String fileName = readableSource.getFileName().toString();
                Path normalized = readableSource.toAbsolutePath().normalize();
                if (fileName.endsWith(".jl")) {
                    String text = Files.readString(readableSource, StandardCharsets.UTF_8);
                    jaySourceTexts.put(normalized, text);
                    jaySources.put(normalized, optimizer.optimize(Parser.parse(readableSource, text)));
                } else if (fileName.endsWith(".java")) {
                    String javaText = Files.readString(readableSource, StandardCharsets.UTF_8);
                    regularJavaSourceFiles.add(normalized);
                    userJavaSourceTexts.put(normalized, javaText);
                    detectJavaMainCandidate(fileName, javaText).ifPresent(mainCandidates::add);
                } else {
                    throw new CompilationException("Unsupported source file: " + readableSource);
                }
            }

            ProjectTypeIndex projectTypes = ProjectTypeIndex.fromSources(jaySources.values());
            JavaSourceIndex javaSources = JavaSourceIndex.fromSourcePaths(regularJavaSourceFiles, effectiveOptions.verbose());
            try (SymbolResolver symbols = new SymbolResolver(projectTypes, javaSources, effectiveOptions.classPath(), effectiveOptions.modulePath(), effectiveOptions.effectiveAddModules(), effectiveOptions.verbose())) {
                validateExplicitImports(jaySources, symbols, effectiveOptions);
                TypeResolver types = new TypeResolver(projectTypes, symbols);
                ProjectModel projectModel = ProjectModel.fromSources(jaySources.values(), types);
                String projectAbiFingerprint = projectAbiFingerprint(projectModel);
                String javaInputFingerprint = javaInputFingerprint(userJavaSourceTexts);
                String optionsFingerprint = optionsFingerprint(effectiveOptions, backendMode);
                IncrementalCompilationCache cache = incrementalEnabled ? new IncrementalCompilationCache(outputDirectory) : null;
                DirectBytecodeBackend directBackend = new DirectBytecodeBackend(types, projectModel, symbols, effectiveOptions.effectiveRelease(), effectiveOptions.verbose());

                List<Path> nestHelperSourceFiles = new ArrayList<>();
                List<GeneratedSource> nestHelperGeneratedSources = new ArrayList<>();
                List<JaySourceBuild> dirtyJaySources = new ArrayList<>();

                for (Map.Entry<Path, Ast.SourceFile> entry : jaySources.entrySet()) {
                    Path sourcePath = entry.getKey();
                    Ast.SourceFile parsed = entry.getValue();
                    String sourceHash = sha256Hex(jaySourceTexts.get(sourcePath));

                    if (cache != null) {
                        IncrementalCompilationCache.Probe probe = cache.probe(sourcePath, sourceHash, optionsFingerprint, projectAbiFingerprint, javaInputFingerprint);
                        if (probe.hit()) {
                            cache.restore(probe);
                            mainCandidates.addAll(probe.mainCandidates());
                            if (effectiveOptions.verbose()) {
                                System.err.println("[jaylang] incremental cache hit: " + sourcePath);
                            }
                            continue;
                        }
                        cache.deleteOutputs(probe.outputFiles());
                        if (effectiveOptions.verbose()) {
                            System.err.println("[jaylang] incremental cache miss: " + sourcePath);
                        }
                    }

                    boolean directSupported = directBackend.supports(parsed);
                    if (backendMode == BackendMode.DIRECT) {
                        if (!directSupported) {
                            throw new CompilationException("Source is not supported by the native JayLang backend: " + sourcePath);
                        }
                        if (effectiveOptions.verbose()) {
                            System.err.println("[jaylang] direct backend: " + sourcePath);
                        }
                        DirectBytecodeBackend.DirectCompileResult directResult = directBackend.emit(parsed, outputDirectory, javaOutDir);
                        generatedSources.addAll(directResult.helperSources());
                        mainCandidates.addAll(directResult.mainCandidates());
                        dirtyJaySources.add(new JaySourceBuild(
                                sourcePath,
                                sourceHash,
                                directOutputFiles(parsed, directResult.helperSources()),
                                List.copyOf(directResult.mainCandidates())
                        ));
                    } else {
                        if (effectiveOptions.verbose()) {
                            System.err.println("[jaylang] java backend: " + sourcePath);
                        }
                        List<GeneratedSource> emitted = emitter.emit(parsed);
                        generatedSources.addAll(emitted);
                        List<String> sourceMainCandidates = new ArrayList<>();
                        for (GeneratedSource generated : emitted) {
                            Path target = javaOutDir.resolve(generated.relativePath());
                            writeGeneratedSource(target, generated, javaOutDir);
                            regularJavaSourceFiles.add(target);
                            if (generated.hasMain()) {
                                sourceMainCandidates.add(generated.fullyQualifiedName());
                                mainCandidates.add(generated.fullyQualifiedName());
                            }
                        }
                        dirtyJaySources.add(new JaySourceBuild(
                                sourcePath,
                                sourceHash,
                                javaOutputFiles(emitted),
                                List.copyOf(sourceMainCandidates)
                        ));
                    }
                }

                if (!regularJavaSourceFiles.isEmpty()) {
                    compileJavaSources(regularJavaSourceFiles,
                            outputDirectory,
                            effectiveOptions,
                            outputDirectory.toAbsolutePath().toString(),
                            "Java backend");
                }
                if (!nestHelperSourceFiles.isEmpty()) {
                    Path helperOutputDirectory = Files.createTempDirectory("jaylang-nest-");
                    compileJavaSources(nestHelperSourceFiles,
                            helperOutputDirectory,
                            effectiveOptions,
                            outputDirectory.toAbsolutePath().toString(),
                            "Nest helper");
                    postProcessor.installNestHelpers(helperOutputDirectory, outputDirectory, nestHelperGeneratedSources);
                }

                if (cache != null) {
                    for (JaySourceBuild build : dirtyJaySources) {
                        cache.store(build.sourcePath(),
                                build.sourceHash(),
                                optionsFingerprint,
                                projectAbiFingerprint,
                                javaInputFingerprint,
                                build.outputFiles(),
                                build.mainCandidates());
                    }
                }
            }

            return new CompilationResult(generatedSources, new ArrayList<>(new LinkedHashSet<>(mainCandidates)), outputDirectory, javaOutDir);
        } catch (NoSuchFileException ex) {
            throw new CompilationException("Source file not found: " + ex.getFile(), ex);
        } catch (IOException ex) {
            throw new CompilationException("JayLang compilation failed: " + ex.getMessage(), ex);
        }
    }

    private Path requireReadableSource(Path source) {
        if (!Files.exists(source)) {
            throw new CompilationException("Source file not found: " + source);
        }
        if (!Files.isRegularFile(source)) {
            throw new CompilationException("Source path is not a regular file: " + source);
        }
        if (!Files.isReadable(source)) {
            throw new CompilationException("Source file is not readable: " + source);
        }
        return source;
    }

    private void ensureGeneratedSourceExists(Path target, GeneratedSource generated, Path javaOutDir) throws IOException {
        if (Files.exists(target)) {
            return;
        }
        writeGeneratedSource(target, generated, javaOutDir);
    }

    private void writeGeneratedSource(Path target, GeneratedSource generated, Path defaultDirectory) throws IOException {
        Path parent = target.getParent();
        Files.createDirectories(parent == null ? defaultDirectory : parent);
        Files.writeString(target, generated.source(), StandardCharsets.UTF_8);
    }

    private List<String> directOutputFiles(Ast.SourceFile sourceFile, List<GeneratedSource> helperSources) {
        List<String> outputFiles = new ArrayList<>();
        for (Ast.TopLevelType type : sourceFile.topLevelTypes()) {
            outputFiles.add(relativeClassFile(qualify(sourceFile.packageName(), type.name())));
        }
        if (!sourceFile.moduleMembers().isEmpty()) {
            outputFiles.add(relativeClassFile(qualify(sourceFile.packageName(), sourceFile.moduleName())));
        }
        for (GeneratedSource helperSource : helperSources) {
            outputFiles.add(relativeClassFile(helperSource.nestHelperFullyQualifiedName()));
        }
        return List.copyOf(outputFiles);
    }

    private List<String> javaOutputFiles(List<GeneratedSource> generatedSources) {
        List<String> outputFiles = new ArrayList<>(generatedSources.size());
        for (GeneratedSource generated : generatedSources) {
            outputFiles.add(relativeClassFile(generated.fullyQualifiedName()));
        }
        return List.copyOf(outputFiles);
    }

    private String qualify(String packageName, String simpleName) {
        return packageName == null || packageName.isBlank() ? simpleName : packageName + '.' + simpleName;
    }

    private String relativeClassFile(String fullyQualifiedName) {
        return fullyQualifiedName.replace('.', '/') + ".class";
    }

    private void compileJavaSources(List<Path> javaSourceFiles,
                                    Path outputDirectory,
                                    CompilerOptions options,
                                    String prependClassPath,
                                    String phaseName) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new CompilationException("No system Java compiler found. Install a full JDK.");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> compilationUnits = fileManager.getJavaFileObjectsFromPaths(javaSourceFiles);
            List<String> optionsList = new ArrayList<>();
            optionsList.add("-d");
            optionsList.add(outputDirectory.toAbsolutePath().toString());
            String classPath = mergeClassPath(prependClassPath, options.classPath());
            if (!classPath.isBlank()) {
                optionsList.add("-classpath");
                optionsList.add(classPath);
            }
            if (options.hasModulePath()) {
                optionsList.add("--module-path");
                optionsList.add(options.modulePath());
                String addModules = options.effectiveAddModules();
                if (addModules != null && !addModules.isBlank()) {
                    optionsList.add("--add-modules");
                    optionsList.add(addModules);
                }
            }
            if (options.release() != null) {
                optionsList.add("--release");
                optionsList.add(Integer.toString(options.release()));
            }
            optionsList.add("-parameters");
            if (options.verbose()) {
                System.err.println("[jaylang] javac (" + phaseName + ") options: " + String.join(" ", optionsList));
            }
            JavaCompiler.CompilationTask task = compiler.getTask(null, fileManager, diagnostics, optionsList, null, compilationUnits);
            Boolean ok = task.call();
            if (!Boolean.TRUE.equals(ok)) {
                StringBuilder message = new StringBuilder(phaseName).append(" compilation failed:\n");
                for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
                    message.append(formatDiagnostic(diagnostic)).append('\n');
                }
                throw new CompilationException(message.toString());
            }
        }
    }

    private String mergeClassPath(String prependClassPath, String userClassPath) {
        String separator = System.getProperty("path.separator");
        List<String> entries = new ArrayList<>();
        if (prependClassPath != null && !prependClassPath.isBlank()) {
            entries.add(prependClassPath);
        }
        if (userClassPath != null && !userClassPath.isBlank()) {
            entries.add(userClassPath);
        }
        String current = System.getProperty("java.class.path", "");
        if (!current.isBlank()) {
            entries.add(current);
        }
        return String.join(separator, entries);
    }

    private void validateExplicitImports(Map<Path, Ast.SourceFile> jaySources,
                                         SymbolResolver symbols,
                                         CompilerOptions options) {
        for (Map.Entry<Path, Ast.SourceFile> entry : jaySources.entrySet()) {
            Path sourcePath = entry.getKey();
            Ast.SourceFile sourceFile = entry.getValue();
            for (Ast.ImportDecl importDecl : sourceFile.imports()) {
                if (importDecl.isStatic() || importDecl.wildcard()) {
                    continue;
                }
                String qualifiedName = importDecl.qualifiedName();
                try {
                    if (symbols.classExists(qualifiedName)) {
                        continue;
                    }
                } catch (CompilationException ex) {
                    throw new CompilationException("Import resolution failed in " + sourcePath + ": " + ex.getMessage(), ex);
                }
                throw new CompilationException(buildUnresolvedImportMessage(sourcePath, qualifiedName, symbols, options));
            }
        }
    }

    private String buildUnresolvedImportMessage(Path sourcePath,
                                                String qualifiedName,
                                                SymbolResolver symbols,
                                                CompilerOptions options) {
        String packageName = packageName(qualifiedName);
        List<String> exportingModules = new ArrayList<>(symbols.modulesExportingPackage(packageName));
        exportingModules.sort(String::compareTo);
        List<String> unresolvedModules = new ArrayList<>();
        for (String moduleName : exportingModules) {
            if (!symbols.resolvedModules().contains(moduleName)) {
                unresolvedModules.add(moduleName);
            }
        }

        StringBuilder message = new StringBuilder("Unresolved imported type in ")
                .append(sourcePath)
                .append(": ")
                .append(qualifiedName)
                .append(". Provide this class via source input, --cp, or --module-path.");

        if (!exportingModules.isEmpty()) {
            message.append(" Module(s) on --module-path exporting package ")
                    .append(packageName)
                    .append(": ")
                    .append(String.join(", ", exportingModules))
                    .append('.');
        } else if (options.hasModulePath()) {
            message.append(" No module on the configured --module-path exports package ")
                    .append(packageName)
                    .append('.');
        }

        if (!unresolvedModules.isEmpty()) {
            message.append(" Add ")
                    .append(String.join(", ", unresolvedModules))
                    .append(" with --add-modules ")
                    .append(String.join(",", unresolvedModules))
                    .append('.');
        } else if (!options.hasModulePath()) {
            message.append(" If this type comes from a Java module, add the compiled module directory or jar to --module-path");
            if (!exportingModules.isEmpty()) {
                message.append(" and use --add-modules ").append(String.join(",", exportingModules));
            }
            message.append('.');
        }

        if (qualifiedName.startsWith("demo.modulelib.")) {
            message.append(" Packaged module example: jlr --module-path mods --add-modules demo.lib examples/modules/UseModule.jl.");
        }

        return message.toString();
    }

    private String packageName(String qualifiedName) {
        int index = qualifiedName.lastIndexOf('.');
        return index < 0 ? "" : qualifiedName.substring(0, index);
    }

    private String projectAbiFingerprint(ProjectModel projectModel) {
        List<String> lines = new ArrayList<>();
        for (ProjectOwnerInfo owner : projectModel.owners()) {
            List<String> interfaces = new ArrayList<>(owner.interfaceDescriptors());
            interfaces.sort(String::compareTo);
            lines.add("owner|" + owner.internalName()
                    + '|' + owner.interfaceLike()
                    + '|' + owner.implicitlyStatic()
                    + '|' + nullToEmpty(owner.superDescriptor())
                    + '|' + String.join(",", interfaces));
            owner.instanceFields().values().stream()
                    .filter(field -> field.accessLevel() != AccessLevel.PRIVATE)
                    .sorted(Comparator.comparing(ProjectFieldInfo::name).thenComparing(ProjectFieldInfo::descriptor))
                    .forEach(field -> lines.add("field|instance|" + owner.internalName()
                            + '|' + field.accessLevel()
                            + '|' + field.name()
                            + '|' + field.descriptor()
                            + '|' + field.mutable()));
            owner.staticFields().values().stream()
                    .filter(field -> field.accessLevel() != AccessLevel.PRIVATE)
                    .sorted(Comparator.comparing(ProjectFieldInfo::name).thenComparing(ProjectFieldInfo::descriptor))
                    .forEach(field -> lines.add("field|static|" + owner.internalName()
                            + '|' + field.accessLevel()
                            + '|' + field.name()
                            + '|' + field.descriptor()
                            + '|' + field.mutable()));
            owner.instanceMethods().values().stream()
                    .flatMap(List::stream)
                    .filter(method -> method.accessLevel() != AccessLevel.PRIVATE)
                    .sorted(Comparator.comparing(ProjectMethodInfo::name)
                            .thenComparing(method -> String.join(",", method.parameterDescriptors()))
                            .thenComparing(ProjectMethodInfo::returnDescriptor))
                    .forEach(method -> lines.add("method|instance|" + owner.internalName()
                            + '|' + method.accessLevel()
                            + '|' + method.name()
                            + '|' + String.join(",", method.parameterDescriptors())
                            + '|' + method.returnDescriptor()
                            + '|' + method.interfaceMethod()));
            owner.staticMethods().values().stream()
                    .flatMap(List::stream)
                    .filter(method -> method.accessLevel() != AccessLevel.PRIVATE)
                    .sorted(Comparator.comparing(ProjectMethodInfo::name)
                            .thenComparing(method -> String.join(",", method.parameterDescriptors()))
                            .thenComparing(ProjectMethodInfo::returnDescriptor))
                    .forEach(method -> lines.add("method|static|" + owner.internalName()
                            + '|' + method.accessLevel()
                            + '|' + method.name()
                            + '|' + String.join(",", method.parameterDescriptors())
                            + '|' + method.returnDescriptor()
                            + '|' + method.interfaceMethod()));
            owner.constructors().stream()
                    .filter(constructor -> constructor.accessLevel() != AccessLevel.PRIVATE)
                    .sorted(Comparator.comparing(constructor -> String.join(",", constructor.parameterDescriptors())))
                    .forEach(constructor -> lines.add("ctor|" + owner.internalName()
                            + '|' + constructor.accessLevel()
                            + '|' + String.join(",", constructor.parameterDescriptors())));
        }
        lines.sort(String::compareTo);
        return sha256Hex(String.join("\n", lines));
    }

    private String javaInputFingerprint(Map<Path, String> javaSources) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<Path, String> entry : javaSources.entrySet()) {
            lines.add(entry.getKey().toString() + '=' + sha256Hex(entry.getValue()));
        }
        lines.sort(String::compareTo);
        return sha256Hex(String.join("\n", lines));
    }

    private String optionsFingerprint(CompilerOptions options, BackendMode backendMode) {
        String value = String.join("\n",
                INCREMENTAL_FINGERPRINT_VERSION,
                "backend=" + backendMode.name(),
                "release=" + options.effectiveRelease(),
                "classpath=" + nullToEmpty(options.classPath()),
                "modulePath=" + nullToEmpty(options.modulePath()),
                "addModules=" + nullToEmpty(options.effectiveAddModules()));
        return sha256Hex(value);
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    private java.util.Optional<String> detectJavaMainCandidate(String fileName, String text) {
        Matcher mainMatcher = JAVA_MAIN_PATTERN.matcher(text);
        if (!mainMatcher.find()) {
            return java.util.Optional.empty();
        }
        Matcher packageMatcher = JAVA_PACKAGE_PATTERN.matcher(text);
        String packageName = packageMatcher.find() ? packageMatcher.group(1) : null;
        String simpleName = fileName.endsWith(".java") ? fileName.substring(0, fileName.length() - 5) : fileName;
        return java.util.Optional.of(packageName == null || packageName.isBlank() ? simpleName : packageName + '.' + simpleName);
    }

    private String formatDiagnostic(Diagnostic<? extends JavaFileObject> diagnostic) {
        String location = diagnostic.getSource() == null
                ? "<unknown>"
                : Path.of(diagnostic.getSource().toUri()).toString();
        return location + ':' + diagnostic.getLineNumber() + ':' + diagnostic.getColumnNumber() + ' ' + diagnostic.getKind() + ' ' + diagnostic.getMessage(Locale.ROOT);
    }

    private record JaySourceBuild(Path sourcePath,
                                  String sourceHash,
                                  List<String> outputFiles,
                                  List<String> mainCandidates) {
    }
}
