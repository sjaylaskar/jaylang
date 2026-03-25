/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.compiler;

import java.nio.file.Path;
import java.util.List;

public record CompilationResult(
        List<GeneratedSource> generatedSources,
        List<String> mainCandidates,
        Path outputDirectory,
        Path generatedJavaDirectory
) {
}
