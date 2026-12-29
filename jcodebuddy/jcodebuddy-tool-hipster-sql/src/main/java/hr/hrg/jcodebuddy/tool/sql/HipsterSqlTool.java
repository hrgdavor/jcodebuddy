package hr.hrg.jcodebuddy.tool.sql;

import hr.hrg.hipster.sql.tooling.HipsterSqlGenerator;
import hr.hrg.hipster.sql.tooling.options.GenOptions;
import hr.hrg.hipster.sql.tooling.options.GenerationConfig;
import hr.hrg.hipster.sql.tooling.read.TypeOracle;
import hr.hrg.jcodebuddy.tool.FileProposal;
import hr.hrg.jcodebuddy.tool.Tool;
import hr.hrg.jcodebuddy.tool.ToolProposal;
import hr.hrg.jcodebuddy.tool.ToolRefusal;
import hr.hrg.jcodebuddy.tool.ToolRequest;
import hr.hrg.jcodebuddy.tool.WriteCoordinator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * hipster-sql as a JCodeBuddy tool.
 *
 * <p>It calls {@link HipsterSqlGenerator#render} — the same pass the CLI uses — and turns every file
 * that would change into a coordinator proposal. Previewing therefore cannot write the module, its
 * ledger or its metadata, and applying is the existing write protocol: review, accept, revert, batch.</p>
 *
 * <p>Defaults are the ones the project would commit: generated Java under {@code src/main/java}, the
 * ordinal ledger under {@code .jcodebuddy/conf/hipster-sql} (tracked, per DEC-026), and the metadata
 * left out unless {@code metadataOut} is passed because it is derived output. The optional config is
 * {@code .jcodebuddy/conf/hipster-sql.json5}.</p>
 */
public final class HipsterSqlTool implements Tool {

    public static final String ID = "hipster-sql";

    /** The committed default location of the optional JSON5 config. */
    public static final String CONFIG = ".jcodebuddy/conf/hipster-sql.json5";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String title() {
        return "hipster-sql generated source";
    }

    @Override
    public String version() {
        return "1";
    }

    @Override
    public ToolProposal preview(ToolRequest request) throws ToolRefusal {
        Path moduleRoot = moduleRoot(request);
        Path sourceRoot = path(request, moduleRoot, "sourceRoot", "src/main/java");
        Path javaOut = path(request, moduleRoot, "javaOut", "src/main/java");
        Path ledgerOut = path(request, moduleRoot, "ledgerOut", ".jcodebuddy/conf/hipster-sql");
        Path metadataOut = optionalPath(request, moduleRoot, "metadataOut");
        requireInside(moduleRoot, sourceRoot, "sourceRoot");
        requireInside(moduleRoot, javaOut, "javaOut");
        requireInside(moduleRoot, ledgerOut, "ledgerOut");
        if (metadataOut != null) {
            requireInside(moduleRoot, metadataOut, "metadataOut");
        }
        if (!Files.isDirectory(sourceRoot)) {
            throw new ToolRefusal("no source root at " + sourceRoot);
        }
        try {
            GenerationConfig config = config(request, moduleRoot);
            GenOptions cli = overrides(request);
            TypeOracle oracle = oracle(request.string("classpath", ""));
            HipsterSqlGenerator.RenderResult result = HipsterSqlGenerator.render(
                    new HipsterSqlGenerator.RenderRequest(sourceRoot, javaOut, metadataOut, ledgerOut,
                            false, config.defaults().overlay(cli), config.packages(), oracle, null,
                            Boolean.TRUE.equals(bool(request, "force"))));
            if (result.refused()) {
                throw new ToolRefusal("hipster-sql pass refused: "
                        + String.join("; ", result.divergences()));
            }

            List<FileProposal> files = new ArrayList<>();
            for (HipsterSqlGenerator.OutputFile generated : result.files()) {
                Path target = generated.path().toAbsolutePath().normalize();
                if (!target.startsWith(moduleRoot)) {
                    throw new ToolRefusal("generated file escapes the module: " + target);
                }
                boolean exists = Files.isRegularFile(target);
                String before = exists ? Files.readString(target) : "";
                if (before.equals(generated.text())) {
                    continue;
                }
                String key = WriteCoordinator.hash(ID + ":" + target + ":"
                        + WriteCoordinator.hash(before));
                FileProposal proposal = exists
                        ? FileProposal.change(target, WriteCoordinator.hash(before), before,
                                generated.text(), key).owned("hipster-sql-tooling")
                        : new FileProposal(target, "", "", generated.text(),
                                FileProposal.ChangeType.ADD, key, null, "hipster-sql-tooling");
                files.add(proposal);
            }

            // Orphan reconciliation (port plan § 9.3): a stale generated source — one carrying this
            // generator's marker whose entity no longer exists — is proposed for deletion, through
            // the same coordinator. The pass itself never deletes; the accept/revert protocol stays
            // the agent's. Ledgers and metadata documents are reported as divergences, never
            // proposed: a tracked ledger belongs to the project.
            for (Path orphan : result.orphanArtifacts()) {
                Path target = orphan.toAbsolutePath().normalize();
                if (!target.startsWith(moduleRoot)) {
                    throw new ToolRefusal("generated file escapes the module: " + target);
                }
                if (!Files.isRegularFile(target)) {
                    continue;
                }
                String before = Files.readString(target);
                String key = WriteCoordinator.hash(ID + ":delete:" + target + ":"
                        + WriteCoordinator.hash(before));
                files.add(new FileProposal(target, WriteCoordinator.hash(before), before, null,
                        FileProposal.ChangeType.DELETE, key, null, "hipster-sql-tooling"));
            }

            long deletes = files.stream()
                    .filter(file -> file.changeType() == FileProposal.ChangeType.DELETE).count();
            return new ToolProposal(ID, title(), version(), files,
                    Map.of("entities", result.entities(), "divergences", result.divergences(),
                            "generatedFiles", result.files().size(),
                            "orphanArtifacts", result.orphanArtifacts().size()),
                    "hipster-sql generation: " + result.entities() + " entit"
                            + (result.entities() == 1 ? "y" : "ies") + ", "
                            + (files.size() - deletes) + " changed file"
                            + (files.size() - deletes == 1 ? "" : "s")
                            + (deletes == 0 ? "" : ", " + deletes + " orphan file"
                                    + (deletes == 1 ? "" : "s") + " to delete"),
                    files.stream().map(file -> (file.changeType() == FileProposal.ChangeType.DELETE
                            ? "Deleted " : "Updated ")
                            + request.root().relativize(file.path())
                            .toString().replace('\\', '/')).toList());
        } catch (IOException failed) {
            throw new ToolRefusal("hipster-sql preview failed: " + failed.getMessage(), failed);
        }
    }

    private static GenerationConfig config(ToolRequest request, Path moduleRoot) throws IOException {
        String explicit = request.string("config", "");
        if (!explicit.isBlank()) {
            return GenerationConfig.read(moduleRoot.resolve(explicit).normalize());
        }
        Path conventional = moduleRoot.resolve(CONFIG);
        return Files.isRegularFile(conventional)
                ? GenerationConfig.read(conventional) : GenerationConfig.none();
    }

    /** Per-request option overrides, the same names as the tool's config defaults. */
    private static GenOptions overrides(ToolRequest request) {
        return new GenOptions(
                bool(request, "genJson"), bool(request, "genMeta"), bool(request, "genUpdate"),
                bool(request, "genBuilder"), bool(request, "genVisitor"), bool(request, "genSql"),
                bool(request, "genMongo"), bool(request, "genAnnotations"),
                bool(request, "inspectChange"), bool(request, "mongoSkipNull"),
                bool(request, "mongoUseFieldName"), null);
    }

    private static Boolean bool(ToolRequest request, String key) {
        Object value = request.params().get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text && !text.isBlank()) {
            return Boolean.parseBoolean(text);
        }
        return null;
    }

    private static TypeOracle oracle(String classpath) throws IOException {
        if (classpath == null || classpath.isBlank()) {
            return TypeOracle.empty();
        }
        List<Path> entries = new ArrayList<>();
        for (String entry : classpath.split(java.util.regex.Pattern.quote(
                java.io.File.pathSeparator))) {
            if (!entry.isBlank()) {
                entries.add(Path.of(entry));
            }
        }
        return TypeOracle.of(entries);
    }

    private static Path path(ToolRequest request, Path moduleRoot, String key, String fallback) {
        String value = request.string(key, fallback);
        return moduleRoot.resolve(value).toAbsolutePath().normalize();
    }

    private static Path optionalPath(ToolRequest request, Path moduleRoot, String key) {
        String value = request.string(key, "");
        return value.isBlank() ? null : moduleRoot.resolve(value).toAbsolutePath().normalize();
    }

    private static void requireInside(Path moduleRoot, Path path, String label) throws ToolRefusal {
        if (!path.startsWith(moduleRoot)) {
            throw new ToolRefusal(label + " escapes the module: " + path);
        }
    }

    private static Path moduleRoot(ToolRequest request) throws ToolRefusal {
        String explicit = request.string("moduleRoot", null);
        if (explicit != null && !explicit.isBlank()) {
            Path resolved = request.root().resolve(explicit).toAbsolutePath().normalize();
            if (!resolved.startsWith(request.root().toAbsolutePath().normalize())) {
                throw new ToolRefusal("moduleRoot escapes the project: " + explicit);
            }
            return resolved;
        }
        Path candidate = request.file() == null ? request.root() : request.file();
        while (candidate != null) {
            if (Files.isRegularFile(candidate.resolve("pom.xml"))) {
                return candidate.toAbsolutePath().normalize();
            }
            candidate = candidate.getParent();
        }
        throw new ToolRefusal("no pom.xml above " + request.file() + " (pass moduleRoot explicitly)");
    }
}
