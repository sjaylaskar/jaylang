/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.cli;

import jaylang.compiler.BackendMode;
import jaylang.compiler.CompilationException;
import jaylang.compiler.CompilationResult;
import jaylang.compiler.CompilerOptions;
import jaylang.compiler.JayLangCompiler;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import javax.tools.ToolProvider;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class Main {
    public static final String VERSION = "JayLang 0.13.2";
    private static final String JAYLANG_HOME_PROPERTY = "jaylang.home";

    private Main() {
    }

    public static void main(String[] args) {
        int exitCode = new Main().execute(args);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    private int execute(String[] args) {
        try {
            if (args.length == 0 || isHelpFlag(args[0])) {
                printHelp();
                return 0;
            }
            if (isVersionFlag(args[0])) {
                System.out.println(VERSION);
                return 0;
            }
            String command = args[0];
            if (command.equals("version")) {
                System.out.println(VERSION);
                return 0;
            }
            if (command.equals("compile")) {
                return handleCompile(slice(args, 1));
            }
            if (command.equals("run")) {
                return handleRun(slice(args, 1));
            }
            if (command.equals("doctor")) {
                return handleDoctor();
            }
            System.err.println("Unknown command: " + command);
            printHelp();
            return 2;
        } catch (CompilationException ex) {
            System.err.println(ex.getMessage());
            return 1;
        } catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage());
            return 2;
        } catch (IOException ex) {
            System.err.println("I/O error: " + ex.getMessage());
            return 1;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            System.err.println("Run interrupted");
            return 130;
        }
    }

    private int handleCompile(String[] args) throws IOException {
        Path outputDirectory = Path.of("out");
        Path emitJavaDirectory = null;
        String classPath = null;
        String modulePath = null;
        String addModules = null;
        Integer release = null;
        boolean verbose = false;
        boolean incremental = false;
        BackendMode backend = BackendMode.DIRECT;
        List<Path> sources = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "-d" -> outputDirectory = Path.of(requireValue(arg, args, ++i));
                case "-cp", "--cp", "--classpath" -> classPath = resolvePathListAgainstHome(requireValue(arg, args, ++i));
                case "--module-path" -> modulePath = resolvePathListAgainstHome(requireValue(arg, args, ++i));
                case "--add-modules" -> addModules = requireValue(arg, args, ++i);
                case "--release" -> release = parseRelease(requireValue(arg, args, ++i));
                case "--emit-java" -> emitJavaDirectory = Path.of(requireValue(arg, args, ++i));
                case "--backend" -> backend = BackendMode.parse(requireValue(arg, args, ++i));
                case "--verbose" -> verbose = true;
                case "--incremental" -> incremental = true;
                default -> {
                    if (arg.startsWith("--incremental=")) {
                        incremental = parseToggle("--incremental", arg.substring("--incremental=".length()));
                    } else if (arg.startsWith("--add-modules=")) {
                        addModules = arg.substring("--add-modules=".length());
                    } else {
                        sources.add(resolveRequiredSourceArgument(arg));
                    }
                }
            }
        }
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("No source files provided");
        }
        JayLangCompiler compiler = new JayLangCompiler();
        CompilerOptions options = new CompilerOptions(classPath, modulePath, addModules, release, verbose, incremental);
        compiler.compile(sources, outputDirectory, options, emitJavaDirectory, backend);
        System.out.println("Compiled " + sources.size() + " source file(s) to " + outputDirectory.toAbsolutePath() + " using " + backend.name().toLowerCase(Locale.ROOT) + " backend");
        if (emitJavaDirectory != null) {
            System.out.println("Generated Java written to " + emitJavaDirectory.toAbsolutePath());
        }
        return 0;
    }

    private int handleRun(String[] args) throws IOException, InterruptedException {
        Path outputDirectory = Files.createTempDirectory("jaylang-run-");
        Path emitJavaDirectory = null;
        String classPath = null;
        String modulePath = null;
        String addModules = null;
        Integer release = null;
        boolean verbose = false;
        boolean incremental = false;
        String mainClass = null;
        BackendMode backend = BackendMode.DIRECT;
        List<Path> sources = new ArrayList<>();
        List<String> programArgs = new ArrayList<>();
        boolean afterDashDash = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (afterDashDash) {
                programArgs.add(arg);
                continue;
            }
            if (arg.equals("--")) {
                afterDashDash = true;
                continue;
            }
            switch (arg) {
                case "-d" -> outputDirectory = Path.of(requireValue(arg, args, ++i));
                case "-cp", "--cp", "--classpath" -> classPath = resolvePathListAgainstHome(requireValue(arg, args, ++i));
                case "--module-path" -> modulePath = resolvePathListAgainstHome(requireValue(arg, args, ++i));
                case "--add-modules" -> addModules = requireValue(arg, args, ++i);
                case "--release" -> release = parseRelease(requireValue(arg, args, ++i));
                case "--emit-java" -> emitJavaDirectory = Path.of(requireValue(arg, args, ++i));
                case "--main" -> mainClass = requireValue(arg, args, ++i);
                case "--backend" -> backend = BackendMode.parse(requireValue(arg, args, ++i));
                case "--verbose" -> verbose = true;
                case "--incremental" -> incremental = true;
                default -> {
                    if (arg.startsWith("--incremental=")) {
                        incremental = parseToggle("--incremental", arg.substring("--incremental=".length()));
                    } else if (arg.startsWith("--add-modules=")) {
                        addModules = arg.substring("--add-modules=".length());
                    } else {
                        sources.add(resolveRequiredSourceArgument(arg));
                    }
                }
            }
        }
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("No source files provided");
        }
        JayLangCompiler compiler = new JayLangCompiler();
        CompilerOptions options = new CompilerOptions(classPath, modulePath, addModules, release, verbose, incremental);
        CompilationResult result = compiler.compile(sources, outputDirectory, options, emitJavaDirectory, backend);
        String resolvedMain = resolveMainClass(mainClass, result.mainCandidates());
        return runJavaProcess(resolvedMain, outputDirectory, options, programArgs);
    }

    private String resolveMainClass(String explicitMain, List<String> mainCandidates) {
        if (explicitMain != null && !explicitMain.isBlank()) {
            return explicitMain;
        }
        Set<String> unique = new LinkedHashSet<>(mainCandidates);
        if (unique.size() == 1) {
            return unique.iterator().next();
        }
        if (unique.isEmpty()) {
            throw new IllegalArgumentException("Could not infer a main class. Use --main <fully.qualified.Name>.");
        }
        throw new IllegalArgumentException("Multiple main classes found: " + String.join(", ", unique) + ". Use --main <fully.qualified.Name>.");
    }

    private int runJavaProcess(String mainClass, Path outputDirectory, CompilerOptions options, List<String> programArgs)
            throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add("java");
        if (options.hasModulePath()) {
            command.add("--module-path");
            command.add(options.modulePath());
            String addModules = options.effectiveAddModules();
            if (addModules != null && !addModules.isBlank()) {
                command.add("--add-modules");
                command.add(addModules);
            }
        }
        command.add("-cp");
        command.add(buildRuntimeClassPath(outputDirectory, options.classPath()));
        command.add(mainClass);
        command.addAll(programArgs);
        if (options.verbose()) {
            System.err.println("[jaylang] java command: " + String.join(" ", command));
        }
        Process process = new ProcessBuilder(command)
                .inheritIO()
                .start();
        return process.waitFor();
    }

    private String buildRuntimeClassPath(Path outputDirectory, String userClassPath) {
        String separator = System.getProperty("path.separator");
        String current = System.getProperty("java.class.path", "");
        StringBuilder cp = new StringBuilder(outputDirectory.toAbsolutePath().toString());
        if (userClassPath != null && !userClassPath.isBlank()) {
            cp.append(separator).append(userClassPath);
        }
        if (!current.isBlank()) {
            cp.append(separator).append(current);
        }
        return cp.toString();
    }

    private String requireValue(String option, String[] args, int index) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + option);
        }
        return args[index];
    }

    private int parseRelease(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid --release value: " + value);
        }
    }

    private boolean parseToggle(String option, String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "1", "true", "on", "yes" -> true;
            case "0", "false", "off", "no" -> false;
            default -> throw new IllegalArgumentException("Invalid value for " + option + ": " + value + " (expected on/off)");
        };
    }

    private boolean isVersionFlag(String value) {
        return value.equals("-v") || value.equals("--version");
    }

    private boolean isHelpFlag(String value) {
        return value.equals("-h") || value.equals("--help") || value.equals("help");
    }

    private String[] slice(String[] args, int from) {
        String[] values = new String[Math.max(0, args.length - from)];
        System.arraycopy(args, from, values, 0, values.length);
        return values;
    }

    private int handleDoctor() {
        System.out.println(VERSION);
        System.out.println();
        System.out.println("Environment");
        System.out.println("  java.version: " + System.getProperty("java.version"));
        System.out.println("  java.vendor: " + System.getProperty("java.vendor"));
        System.out.println("  java.home: " + System.getProperty("java.home"));
        System.out.println("  os.name: " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        System.out.println("  path.separator: " + System.getProperty("path.separator"));
        System.out.println("  system.compiler: " + (ToolProvider.getSystemJavaCompiler() != null ? "present" : "missing"));
        System.out.println("  asm.available: " + isAsmAvailable());
        jaylangHome().ifPresent(path -> System.out.println("  jaylang.home: " + path));
        locateLauncher().ifPresent(path -> System.out.println("  launcher: " + path));
        return 0;
    }

    private boolean isAsmAvailable() {
        try {
            Class.forName("org.objectweb.asm.ClassWriter", false, Main.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }

    private Path resolveRequiredSourceArgument(String value) {
        Path raw = Path.of(value);
        if (Files.exists(raw)) {
            return raw.toAbsolutePath().normalize();
        }
        Optional<Path> home = jaylangHome();
        if (!raw.isAbsolute() && home.isPresent()) {
            Path candidate = home.get().resolve(raw).normalize();
            if (Files.exists(candidate)) {
                return candidate;
            }
        }
        throw new IllegalArgumentException(buildSourceNotFoundMessage(value, raw, home));
    }

    private String buildSourceNotFoundMessage(String value, Path raw, Optional<Path> home) {
        StringBuilder message = new StringBuilder("Source file not found: ").append(value);
        if (!raw.isAbsolute()) {
            message.append(" (looked in ")
                    .append(Path.of("").toAbsolutePath().normalize());
            home.ifPresent(path -> message.append(" and ").append(path));
            message.append(')');
        }
        return message.toString();
    }

    private String resolvePathListAgainstHome(String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        String separator = System.getProperty("path.separator");
        String[] entries = value.split(Pattern.quote(separator), -1);
        List<String> resolved = new ArrayList<>(entries.length);
        for (String entry : entries) {
            resolved.add(resolvePathEntryAgainstHome(entry));
        }
        return String.join(separator, resolved);
    }

    private String resolvePathEntryAgainstHome(String value) {
        if (value == null || value.isBlank()) {
            return value;
        }
        Optional<Path> home = jaylangHome();
        if (home.isEmpty()) {
            return value;
        }
        boolean wildcard = value.endsWith("*");
        String rawText = wildcard ? value.substring(0, value.length() - 1) : value;
        if (rawText.isBlank()) {
            return value;
        }
        Path raw = Path.of(rawText);
        if (raw.isAbsolute() || Files.exists(raw)) {
            return value;
        }
        Path candidate = home.get().resolve(raw).normalize();
        if (!Files.exists(candidate)) {
            return value;
        }
        if (wildcard) {
            return ensureTrailingSeparator(candidate.toString()) + '*';
        }
        return candidate.toString();
    }

    private String ensureTrailingSeparator(String value) {
        return value.endsWith(File.separator) ? value : value + File.separator;
    }

    private Optional<Path> jaylangHome() {
        String configured = System.getProperty(JAYLANG_HOME_PROPERTY, "").trim();
        if (!configured.isEmpty()) {
            return Optional.of(Path.of(configured).toAbsolutePath().normalize());
        }
        Optional<Path> launcher = locateLauncher();
        if (launcher.isEmpty()) {
            return Optional.empty();
        }
        Path path = launcher.get().toAbsolutePath().normalize();
        Path fileName = path.getFileName();
        if (fileName == null) {
            return Optional.empty();
        }
        String name = fileName.toString();
        if (name.equals("jaylang.jar") || name.equals("jaylang-all.jar")) {
            Path parent = path.getParent();
            if (parent != null) {
                Path libDir = parent.getFileName();
                if (libDir != null && libDir.toString().equals("lib") && parent.getParent() != null) {
                    return Optional.of(parent.getParent().toAbsolutePath().normalize());
                }
            }
        }
        return Optional.empty();
    }

    private Optional<Path> locateLauncher() {
        try {
            CodeSource codeSource = Main.class.getProtectionDomain().getCodeSource();
            if (codeSource == null || codeSource.getLocation() == null) {
                return Optional.empty();
            }
            return Optional.of(Path.of(codeSource.getLocation().toURI()));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private void printHelp() {
        System.out.println(VERSION);
        System.out.println();
        System.out.println("Usage:");
        System.out.println("  jl compile [-d out] [--cp classpath] [--module-path path] [--add-modules list] [--release N] [--emit-java dir] [--backend direct|java] [--incremental[=on|off]] [--verbose] <sources...>");
        System.out.println("  jl run [--main fqcn] [-d out] [--cp classpath] [--module-path path] [--add-modules list] [--release N] [--emit-java dir] [--backend direct|java] [--incremental[=on|off]] [--verbose] <sources...> [-- args...]");
        System.out.println("  jl doctor");
        System.out.println("  jl -v | jl version");
        System.out.println();
        System.out.println("Examples:");
        System.out.println("  jlc -d out --backend direct --release 21 examples/hello/Hello.jl");
        System.out.println("  jlc -d out --incremental --cp lib/* --module-path mods --add-modules demo.lib examples/modules/UseModule.jl");
        System.out.println("  jlr examples/hello/Hello.jl");
        System.out.println("  jlr --backend java examples/functional/Numbers.jl");
        System.out.println("  jlr --module-path mods --add-modules demo.lib examples/modules/UseModule.jl");
        System.out.println("  jlr --main interop.JayApp examples/interop/JayGreeter.jl examples/interop/JavaTools.java examples/interop/JavaCaller.java");
        System.out.println("  jlr examples/network/SimpleHttpServer.jl -- 8088");
        System.out.println("  jlr examples/network/HttpServerApp.jl -- 8091");
        System.out.println("  jlr examples/network/RestClient.jl -- http://127.0.0.1:8092/rest?name=JayLang");
        System.out.println("  jlr examples/database/DatabaseApp.jl");
    }
}
