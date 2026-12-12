package hr.hrg.hipster.sql.tooling.orphans;

import hr.hrg.hipster.sql.tooling.ledger.OrdinalLedger;
import hr.hrg.hipster.sql.tooling.options.GenerationConfig;
import hr.hrg.jcodebuddy.generator.SourceLister;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Orphan reconciliation for a hipster-sql pass (port plan § 9.3, follow-up F2).
 *
 * <p>The pass only ever iterates over what it discovers, so an entity that is deleted or renamed
 * leaves everything it ever produced behind: generated {@code .java} files, the ledger file, the
 * metadata document. This scan names them. It never deletes anything on its own — {@code
 * --prune-metadata} is the explicit opt-in for metadata documents, and a tracked ledger is never
 * pruned by any flag.</p>
 *
 * <p>Three divergence kinds, in DEC-022's format:</p>
 * <ul>
 *   <li>{@code orphan_metadata} — a ledger or metadata document whose FQN is no longer discovered
 *       in the source root;</li>
 *   <li>{@code ledger_missing} — an FQN the previous manifest listed but whose ledger file is gone:
 *       the pass refuses to bootstrap ordinals for it (port plan § 9.3: "refuse to guess") and
 *       writes nothing for that entity this pass;</li>
 *   <li>{@code orphan_artifact} — a {@code .java} file under {@code --java-out} that carries this
 *       generator's DEC-035 file marker but that no discovered entity owns any more.</li>
 * </ul>
 *
 * <p>The "previous view" is assembled from what the pass is given: the previous {@code
 * manifest.json} when {@code --metadata-out} is used, and the ledger/metadata directories themselves.
 * A missing, unreadable or malformed manifest is an empty previous view — a fresh checkout must not
 * fail on it, and a genuinely new entity bootstraps normally. A {@code --packages}-filtered pass
 * cannot conclude that anything is an orphan, so ownership is judged against the <em>full</em>
 * discovery set: an entity that exists but is filtered out of this pass is not an orphan.</p>
 */
public final class OrphanScan {

    /**
     * The DEC-035 file-marker prefix every artifact of this generator carries on its first line. A
     * file under {@code --java-out} with this prefix belongs to this generator, whatever its name;
     * a file with another generator's marker is not this pass's to judge.
     */
    public static final String MARKER_PREFIX =
            "// @generated file hr.hrg.hipster.sql.tooling.HipsterSqlGenerator";

    private OrphanScan() {
    }

    /**
     * What a scan found: the divergences to report, plus the files a caller may act on. {@link
     * #orphanArtifacts()} are the stale generated sources (the agent tool proposes their deletion);
     * {@link #orphanMetadataDocuments()} are the prunable metadata documents ({@code
     * --prune-metadata} deletes exactly these, never a ledger).
     */
    public record Scan(List<String> divergences, List<Path> orphanArtifacts,
                       List<Path> orphanMetadataDocuments) {
        public Scan {
            divergences = List.copyOf(divergences);
            orphanArtifacts = List.copyOf(orphanArtifacts);
            orphanMetadataDocuments = List.copyOf(orphanMetadataDocuments);
        }
    }

    /**
     * Everything the scan needs to know about this pass's view of the tree.
     *
     * @param discoveredFqns     every FQN discovery found, before any {@code --packages} filter
     * @param ownedTypeNames     the artifact base names a discovered entity owns: its simple name
     *                           with each emitter suffix, and its visitor name
     * @param discoveredPackages the packages of the discovered entities, for {@code
     *                           AllEntitiesInPackage} ownership
     * @param javaOut            where generated source goes, or {@code null}
     * @param ledgerOut          where the ledger goes, or {@code null}
     * @param metadataOut        where metadata goes, or {@code null}
     * @param emittedJava        the {@code .java} paths this pass emits, relativized against {@code
     *                           javaOut} with forward slashes
     */
    public record Inputs(Set<String> discoveredFqns, Set<String> ownedTypeNames,
                         Set<String> discoveredPackages, Path javaOut, Path ledgerOut,
                         Path metadataOut, Set<String> emittedJava) {
    }

    /**
     * The previous pass's view, read from {@code manifest.json} before this pass overwrites it. A
     * missing, unreadable or malformed manifest is an empty previous view.
     */
    public static Set<String> previousManifestFqns(Path metadataOut) {
        if (metadataOut == null) {
            return Set.of();
        }
        Path manifest = metadataOut.resolve("manifest.json");
        if (!Files.isRegularFile(manifest)) {
            return Set.of();
        }
        try {
            JsonMapper mapper = GenerationConfig.json5();
            JsonNode root = mapper.readTree(Files.readString(manifest, StandardCharsets.UTF_8));
            JsonNode entities = root == null ? null : root.path("entities");
            Set<String> fqns = new LinkedHashSet<>();
            if (entities != null && entities.isArray()) {
                for (JsonNode entity : entities) {
                    JsonNode fqn = entity.path("fqn");
                    if (fqn.isString() && !fqn.asString().isBlank()) {
                        fqns.add(fqn.asString());
                    }
                }
            }
            return fqns;
        } catch (IOException | RuntimeException unreadable) {
            return Set.of();
        }
    }

    /**
     * The FQNs whose ledger file is gone although the previous manifest listed them and the entity
     * is still discovered: the pass refuses to bootstrap ordinals for them and writes nothing for
     * those entities. An FQN the previous manifest listed but that is <em>not</em> discovered is not
     * reported here — the directory scan reports it as {@code orphan_metadata} instead.
     */
    public static Set<String> ledgerMissingFqns(Set<String> previousFqns, Set<String> discoveredFqns,
                                                Path ledgerOut) {
        if (ledgerOut == null || previousFqns.isEmpty()) {
            return Set.of();
        }
        Set<String> missing = new LinkedHashSet<>();
        for (String fqn : previousFqns) {
            if (!discoveredFqns.contains(fqn)) {
                continue;
            }
            if (!Files.isRegularFile(OrdinalLedger.fileFor(ledgerOut, fqn))) {
                missing.add(fqn);
            }
        }
        return missing;
    }

    /** The divergence line for one {@code ledger_missing} entity. */
    public static String ledgerMissingLine(String fqn) {
        return "kind=ledger_missing, location=" + fqn
                + ", cause=the previous manifest listed the entity, but its ledger file is gone,"
                + " so its persisted ordinals cannot be recovered"
                + ", current=no ledger"
                + ", canonical=a ledger carrying the entity's slots"
                + ", action=restore the ledger file from git (it is tracked) and re-run, or delete"
                + " the stale manifest entry and accept a rebaseline: this pass refuses to bootstrap"
                + " ordinals for an entity the previous pass saw, and writes nothing for it";
    }

    /** True for the divergence kinds that mean the tree is not clean: stale output, not drift. */
    public static boolean isOrphanDivergence(String divergence) {
        return divergence.startsWith("kind=orphan_metadata")
                || divergence.startsWith("kind=orphan_artifact")
                || divergence.startsWith("kind=ledger_missing");
    }

    /** Scan the directories this pass was given. Never throws on a missing directory. */
    public static Scan scan(Inputs inputs) throws IOException {
        List<String> divergences = new ArrayList<>();
        List<Path> orphanArtifacts = new ArrayList<>();
        List<Path> orphanMetadataDocuments = new ArrayList<>();

        scanMetadataDirectory(inputs.ledgerOut(), ".ledger.json", inputs.discoveredFqns(),
                false, divergences, List.of());
        scanMetadataDirectory(inputs.metadataOut(), ".metadata.json", inputs.discoveredFqns(),
                true, divergences, orphanMetadataDocuments);
        scanArtifacts(inputs, divergences, orphanArtifacts);

        return new Scan(divergences, orphanArtifacts, orphanMetadataDocuments);
    }

    /**
     * One metadata-shaped output directory: every file whose name maps back to an FQN that this pass
     * no longer discovers is an orphan. {@code prunable} marks the metadata documents {@code
     * --prune-metadata} may delete; a ledger is reported but never pruned.
     */
    private static void scanMetadataDirectory(Path directory, String suffix,
                                              Set<String> discoveredFqns, boolean prunable,
                                              List<String> divergences, List<Path> pruned)
            throws IOException {
        if (directory == null || !Files.isDirectory(directory)) {
            return;
        }
        // The one lister: the metadata documents under the directory, pattern-selected — `*` + suffix is a
        // basename-at-any-depth wildmatch pattern, the lister's pattern face, not a code-side suffix test.
        List<Path> files = SourceLister.files(directory, "*" + suffix);
        for (Path file : files) {
            String fqn = fqnOf(directory, file, suffix);
            if (fqn == null || discoveredFqns.contains(fqn)) {
                continue;
            }
            divergences.add(orphanMetadataLine(file, fqn, prunable));
            if (prunable) {
                pruned.add(file);
            }
        }
    }

    /**
     * The generated tree: every {@code .java} file that carries this generator's marker, is not
     * emitted by this pass, and is not owned by any discovered entity, is a stale artifact.
     */
    private static void scanArtifacts(Inputs inputs, List<String> divergences,
                                      List<Path> orphanArtifacts) throws IOException {
        Path javaOut = inputs.javaOut();
        if (javaOut == null || !Files.isDirectory(javaOut)) {
            return;
        }
        // The one lister: the generated tree's .java files. The walk root is the output directory itself,
        // so target/-shaped names above it are never in a relative path — the exclusion cannot bite here.
        List<Path> files = SourceLister.javaFiles(javaOut);
        for (Path file : files) {
            String relative = javaOut.relativize(file).toString().replace('\\', '/');
            if (inputs.emittedJava().contains(relative) || !isOurMarker(file)) {
                continue;
            }
            if (isOwned(inputs, javaOut, file)) {
                continue;
            }
            String fileName = file.getFileName().toString();
            String typeName = fileName.substring(0, fileName.length() - ".java".length());
            divergences.add("kind=orphan_artifact, location=" + relative
                    + ", cause=the file carries this generator's file marker, but no discovered"
                    + " entity owns " + typeName + " any more (the entity was deleted or renamed)"
                    + ", current=the file left by an earlier pass"
                    + ", canonical=absent: this pass emits no such file"
                    + ", action=delete the file (the agent tool proposes the deletion); a rename"
                    + " you meant to keep is a manual move of the file");
            orphanArtifacts.add(file);
        }
    }

    private static String fqnOf(Path directory, Path file, String suffix) {
        String relative = directory.relativize(file).toString().replace('\\', '/');
        return relative.substring(0, relative.length() - suffix.length()).replace('/', '.');
    }

    private static String orphanMetadataLine(Path file, String fqn, boolean prunable) {
        String kind = prunable
                ? ", current=the metadata document left by an earlier pass"
                        + ", action=--prune-metadata deletes this document explicitly; the pass never"
                        + " deletes it on its own"
                : ", current=the ledger file left by an earlier pass"
                        + ", action=the tracked ledger is never deleted automatically: delete it by"
                        + " hand once you are sure the entity is gone for good";
        return "kind=orphan_metadata, location=" + file
                + ", cause=the entity " + fqn + " it belongs to is no longer discovered"
                + ", canonical=absent: this pass emits nothing for " + fqn
                + kind;
    }

    private static boolean isOurMarker(Path file) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String first = reader.readLine();
            return first != null && first.startsWith(MARKER_PREFIX);
        } catch (IOException unreadable) {
            return false;
        }
    }

    /**
     * Whether a discovered entity could own the file: an artifact named after one of their simple
     * names, or a package registry of a package that still has discovered entities. Ownership is
     * judged by name, not by package, so the same simple name in two packages keeps both files'
     * history — a false orphan would delete the wrong thing.
     */
    private static boolean isOwned(Inputs inputs, Path javaOut, Path file) {
        String fileName = file.getFileName().toString();
        String baseName = fileName.substring(0, fileName.length() - ".java".length());
        if ("AllEntitiesInPackage".equals(baseName)) {
            String packageDir = javaOut.relativize(file.getParent()).toString().replace('\\', '/');
            String packageName = packageDir.isEmpty() ? "" : packageDir.replace('/', '.');
            return inputs.discoveredPackages().contains(packageName);
        }
        return inputs.ownedTypeNames().contains(baseName);
    }
}