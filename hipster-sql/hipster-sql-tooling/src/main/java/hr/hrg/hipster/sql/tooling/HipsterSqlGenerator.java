package hr.hrg.hipster.sql.tooling;

import hr.hrg.hipster.sql.tooling.coop.CooperativePass;
import hr.hrg.hipster.sql.tooling.emit.AllEntitiesEmitter;
import hr.hrg.hipster.sql.tooling.emit.BuilderEmitter;
import hr.hrg.hipster.sql.tooling.emit.ImmutableEmitter;
import hr.hrg.hipster.sql.tooling.emit.MetaEmitter;
import hr.hrg.hipster.sql.tooling.emit.UpdateEmitter;
import hr.hrg.hipster.sql.tooling.emit.VisitorEmitter;
import hr.hrg.hipster.sql.tooling.ledger.OrdinalLedger;
import hr.hrg.hipster.sql.tooling.metadata.EntityMetadataWriter;
import hr.hrg.hipster.sql.tooling.metadata.ModelDump;
import hr.hrg.hipster.sql.tooling.model.EntityModel;
import hr.hrg.hipster.sql.tooling.options.GenOptions;
import hr.hrg.hipster.sql.tooling.options.GenerationConfig;
import hr.hrg.hipster.sql.tooling.options.GenerationOptions;
import hr.hrg.hipster.sql.tooling.orphans.OrphanScan;
import hr.hrg.hipster.sql.tooling.read.EntityDiscovery;
import hr.hrg.hipster.sql.tooling.read.TypeOracle;
import hr.hrg.jcodebuddy.engine.MetadataJson;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The hipster-sql generator.
 *
 * <p>There are two entry points over the same pass. {@link #render(RenderRequest)} reads the source
 * tree and returns every file it would write, without touching the disk; the CLI writes or compares
 * those files. That split is what lets the JCodeBuddy agent tool propose exactly what the CLI would
 * write, through the write coordinator, instead of maintaining a second generator.</p>
 *
 * <p>Options follow the legacy processor's precedence: entity {@code @HipsterEntity}, then
 * {@code package-info.java}, then the CLI/{@code --config} defaults, then the built-in values. The
 * built-in default keeps {@code genMeta} on, as the processor did.</p>
 */
public final class HipsterSqlGenerator {

    public static final String VERSION = "0.3.0-tool";

    private HipsterSqlGenerator() {
    }

    /**
     * One generation request. Every path is used as given; a caller that needs absolute paths (the
     * agent tool does) resolves them first.
     *
     * @param force force mode for the cooperative pass: emit the canonical text for every generated
     *              file and report the members it discards, instead of carrying the developer's own
     *              additions through. Off by default, because losing a developer's edit silently is
     *              the one thing cooperative codegen exists to prevent.
     */
    public record RenderRequest(
            Path sourceRoot,
            Path javaOut,
            Path metadataOut,
            Path ledgerOut,
            boolean allowReorder,
            GenOptions cliOptions,
            List<String> packages,
            TypeOracle oracle,
            Path modelDump,
            boolean force) {

        public RenderRequest {
            cliOptions = cliOptions == null ? GenOptions.NONE : cliOptions;
            packages = List.copyOf(packages == null ? List.of() : packages);
            oracle = oracle == null ? TypeOracle.empty() : oracle;
        }

        /** A request without a model dump and without force mode. */
        public RenderRequest(Path sourceRoot, Path javaOut, Path metadataOut, Path ledgerOut,
                             boolean allowReorder, GenOptions cliOptions, List<String> packages,
                             TypeOracle oracle) {
            this(sourceRoot, javaOut, metadataOut, ledgerOut, allowReorder, cliOptions, packages,
                    oracle, null, false);
        }

        /** The minimal request: source in, generated Java out, built-in defaults. */
        public RenderRequest(Path sourceRoot, Path javaOut) {
            this(sourceRoot, javaOut, null, null, false, GenOptions.NONE, List.of(),
                    TypeOracle.empty(), null, false);
        }
    }

    /** One file the pass would write. The path is not created by {@link #render}. */
    public record OutputFile(Path path, String text) {
    }

    /**
     * The whole pass result.
     *
     * @param files       the files to write, in deterministic order; empty when {@code refused}
     * @param divergences every condition the pass would not guess about
     * @param entities    the number of entities the pass generated
     * @param refused     a ledger problem stopped the whole pass, so nothing may be written
     * @param orphanArtifacts    stale generated sources the scan named (the tool proposes their
     *                           deletion; the CLI never deletes one on its own)
     * @param orphanMetadataDocuments the prunable metadata documents {@code --prune-metadata}
     *                           deletes; a ledger is reported but never pruned
     */
    public record RenderResult(List<OutputFile> files, List<String> divergences, int entities,
                               boolean refused, List<Path> orphanArtifacts,
                               List<Path> orphanMetadataDocuments) {
        public RenderResult {
            files = List.copyOf(files);
            divergences = List.copyOf(divergences);
            orphanArtifacts = List.copyOf(orphanArtifacts);
            orphanMetadataDocuments = List.copyOf(orphanMetadataDocuments);
        }
    }

    public static void main(String[] args) {
        int exit;
        try {
            exit = run(args);
        } catch (Exception e) {
            System.err.println("[gen] " + e.getMessage());
            exit = 2;
        }
        System.exit(exit);
    }

    /** The CLI as a function, so tests can run it without exiting the JVM. */
    public static int run(String[] args) throws IOException {
        Path sourceRoot = null;
        Path javaOut = null;
        Path metadataOut = null;
        Path ledgerOut = null;
        Path modelDump = null;
        Path configFile = null;
        Path runRecord = null;
        boolean check = false;
        boolean allowReorder = false;
        boolean force = false;
        boolean prune = false;
        Boolean genUpdate = null;
        Boolean genBuilder = null;
        Boolean genMeta = null;
        Boolean genVisitor = null;
        Boolean genJson = null;
        Boolean genSql = null;
        Boolean genMongo = null;
        Boolean genAnnotations = null;
        Boolean inspectChange = null;
        Boolean mongoSkipNull = null;
        Boolean mongoUseFieldName = null;
        String classpath = null;
        List<String> packages = List.of();

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--source-root" -> {
                    if (++i >= args.length) return usage("--source-root needs a value");
                    sourceRoot = Path.of(args[i]);
                }
                case "--java-out" -> {
                    if (++i >= args.length) return usage("--java-out needs a value");
                    javaOut = Path.of(args[i]);
                }
                case "--metadata-out" -> {
                    if (++i >= args.length) return usage("--metadata-out needs a value");
                    metadataOut = Path.of(args[i]);
                }
                case "--ledger-out" -> {
                    if (++i >= args.length) return usage("--ledger-out needs a value");
                    ledgerOut = Path.of(args[i]);
                }
                case "--model-dump" -> {
                    if (++i >= args.length) return usage("--model-dump needs a value");
                    modelDump = Path.of(args[i]);
                }
                case "--run-record" -> {
                    if (++i >= args.length) return usage("--run-record needs a value");
                    runRecord = Path.of(args[i]);
                }
                case "--config" -> {
                    if (++i >= args.length) return usage("--config needs a value");
                    configFile = Path.of(args[i]);
                }
                case "--classpath" -> {
                    if (++i >= args.length) return usage("--classpath needs a value");
                    classpath = args[i];
                }
                case "--packages" -> {
                    if (++i >= args.length) return usage("--packages needs a value");
                    packages = List.of(args[i].split(","));
                }
                case "--check" -> check = true;
                case "--allow-reorder" -> allowReorder = true;
                case "--force" -> force = true;
                case "--prune-metadata" -> prune = true;
                case "--gen-update" -> genUpdate = true;
                case "--gen-builder" -> genBuilder = true;
                case "--gen-meta" -> genMeta = true;
                case "--gen-visitor" -> genVisitor = true;
                case "--gen-json" -> genJson = true;
                case "--gen-sql" -> genSql = true;
                case "--gen-mongo" -> genMongo = true;
                case "--gen-annotations" -> genAnnotations = true;
                case "--inspect-change" -> inspectChange = true;
                case "--mongo-skip-null" -> mongoSkipNull = true;
                case "--mongo-use-field-name" -> mongoUseFieldName = true;
                case "--no-gen-update" -> genUpdate = false;
                case "--no-gen-builder" -> genBuilder = false;
                case "--no-gen-meta" -> genMeta = false;
                case "--no-gen-visitor" -> genVisitor = false;
                case "--no-gen-json" -> genJson = false;
                case "--no-gen-sql" -> genSql = false;
                case "--no-gen-mongo" -> genMongo = false;
                case "--no-gen-annotations" -> genAnnotations = false;
                case "--no-inspect-change" -> inspectChange = false;
                case "--no-mongo-skip-null" -> mongoSkipNull = false;
                case "--no-mongo-use-field-name" -> mongoUseFieldName = false;
                case "--version" -> {
                    System.out.println("hipster-sql-tooling " + VERSION);
                    return 0;
                }
                case "--help", "-h" -> {
                    printUsage();
                    return 0;
                }
                default -> {
                    return usage("unknown argument: " + args[i]);
                }
            }
        }

        if (sourceRoot == null || javaOut == null) {
            return usage("both --source-root and --java-out are required");
        }

        Path ledgerDir = ledgerOut != null
                ? ledgerOut
                : (metadataOut != null ? metadataOut.resolve("ledger") : null);
        List<String> effectivePackages = packages;
        long startedAt = System.currentTimeMillis();
        String status = "ok";
        String failure = null;
        Integer entities = null;
        Integer written = null;
        Integer unchanged = null;
        Integer differing = null;
        Integer pruned = null;
        List<String> divergences = null;
        try {
            GenerationConfig config = configFile == null
                    ? GenerationConfig.none() : GenerationConfig.read(configFile);
            GenOptions cli = new GenOptions(genJson, genMeta, genUpdate, genBuilder, genVisitor, genSql,
                    genMongo, genAnnotations, inspectChange, mongoSkipNull, mongoUseFieldName, null);
            GenOptions defaults = config.defaults().overlay(cli);
            effectivePackages = packages.isEmpty() ? config.packages() : packages;

            TypeOracle oracle = oracleOf(classpath);

            RenderResult result = render(new RenderRequest(sourceRoot, javaOut, metadataOut, ledgerDir,
                    allowReorder, defaults, effectivePackages, oracle, modelDump, force));
            entities = result.entities();
            divergences = result.divergences();
            if (result.refused()) {
                status = "failed";
                failure = "refused: " + String.join("; ", result.divergences());
                for (String divergence : result.divergences()) {
                    System.err.println("[gen] divergence: " + divergence);
                }
                System.out.println("[gen] entities=0 written=0 unchanged=0"
                        + (check ? " differing=0" : "")
                        + " divergences=" + divergences.size()
                        + " status=refused");
                written = 0;
                unchanged = 0;
                differing = 0;
                return 1;
            }

            written = 0;
            unchanged = 0;
            differing = 0;
            for (OutputFile file : result.files()) {
                Status fileStatus = writeOrCompare(file.path(), file.text(), check);
                written += fileStatus.written;
                unchanged += fileStatus.unchanged;
                differing += fileStatus.differing;
            }
            for (String divergence : result.divergences()) {
                System.err.println("[gen] divergence: " + divergence);
            }
            pruned = 0;
            if (prune && !check && metadataOut != null) {
                for (Path orphan : result.orphanMetadataDocuments()) {
                    if (Files.deleteIfExists(orphan)) {
                        pruned++;
                        System.out.println("[gen] pruned: " + orphan);
                    }
                }
            }
            System.out.println("[gen] entities=" + result.entities()
                    + " written=" + written
                    + " unchanged=" + unchanged
                    + (check ? " differing=" + differing : "")
                    + (prune ? " pruned=" + pruned : "")
                    + " divergences=" + result.divergences().size());
            // A tree with stale output is not a clean tree: orphan divergence kinds fail --check even
            // when every emitted file is byte-identical. Benign reporting divergences do not.
            boolean orphan = result.divergences().stream().anyMatch(OrphanScan::isOrphanDivergence);
            return check && (differing > 0 || orphan) ? 1 : 0;
        } catch (IOException | RuntimeException failed) {
            // The run record is written for a failed pass as well as a successful one — the failure
            // is the run somebody will want to read — and the exception still reaches main.
            status = "failed";
            failure = failed.getMessage() != null ? failed.getMessage() : failed.toString();
            throw failed;
        } finally {
            writeRunRecord(runRecord, status, failure, sourceRoot, javaOut, metadataOut, ledgerDir,
                    modelDump, check, prune, force, allowReorder, effectivePackages, args,
                    entities, written, unchanged, differing, pruned, divergences, startedAt);
        }
    }

    /**
     * The opt-in run record ({@code --run-record <file>}) — what this pass ran with and what it
     * reported, written for a successful pass and a failed one alike. It is opt-in, so a pass
     * without the flag writes nothing and every existing caller is unaffected.
     *
     * <p>{@code --check} never compares the record: the check compares rendered outputs, and the
     * record is not one — it is excluded from every comparison by construction (port plan § 9.3).</p>
     */
    private static void writeRunRecord(Path recordFile, String status, String failure,
                                       Path sourceRoot, Path javaOut, Path metadataOut, Path ledgerDir,
                                       Path modelDump, boolean check, boolean prune, boolean force,
                                       boolean allowReorder, List<String> packages, String[] args,
                                       Integer entities, Integer written, Integer unchanged,
                                       Integer differing, Integer pruned, List<String> divergences,
                                       long startedAt) throws IOException {
        if (recordFile == null) {
            return;
        }
        List<String> fields = new ArrayList<>();
        fields.add("\"generator\": " + quote(HipsterSqlGenerator.class.getName()));
        fields.add("\"version\": " + quote(VERSION));
        fields.add("\"status\": " + quote(status));
        fields.add("\"failure\": " + (failure == null ? "null" : quote(failure)));
        fields.add("\"startedAt\": " + quote(Instant.ofEpochMilli(startedAt).toString()));
        fields.add("\"durationMs\": " + (System.currentTimeMillis() - startedAt));
        fields.add("\"check\": " + check);
        fields.add("\"pruneMetadata\": " + prune);
        fields.add("\"force\": " + force);
        fields.add("\"allowReorder\": " + allowReorder);
        fields.add("\"sourceRoot\": " + quoteOrNull(sourceRoot));
        fields.add("\"javaOut\": " + quoteOrNull(javaOut));
        fields.add("\"metadataOut\": " + quoteOrNull(metadataOut));
        fields.add("\"ledgerOut\": " + quoteOrNull(ledgerDir));
        fields.add("\"modelDump\": " + quoteOrNull(modelDump));
        fields.add("\"packages\": " + quoteList(packages));
        fields.add("\"args\": " + quoteList(List.of(args)));
        fields.add("\"entities\": " + (entities == null ? "null" : entities.toString()));
        fields.add("\"written\": " + (written == null ? "null" : written.toString()));
        fields.add("\"unchanged\": " + (unchanged == null ? "null" : unchanged.toString()));
        fields.add("\"differing\": " + (check && differing != null ? differing.toString() : "null"));
        fields.add("\"pruned\": " + (prune && pruned != null ? pruned.toString() : "null"));
        fields.add("\"divergences\": " + (divergences == null ? "null" : quoteList(divergences)));
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < fields.size(); i++) {
            out.append(i == 0 ? "{\n" : ",\n").append("  ").append(fields.get(i));
        }
        out.append("\n}\n");
        if (recordFile.getParent() != null) {
            Files.createDirectories(recordFile.getParent());
        }
        Files.writeString(recordFile, out.toString(), StandardCharsets.UTF_8);
    }

    private static String quote(String value) {
        return "\"" + MetadataJson.escape(value) + "\"";
    }

    private static String quoteOrNull(Path path) {
        return path == null ? "null" : quote(path.toString());
    }

    private static String quoteList(List<String> values) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            out.append(i == 0 ? "" : ", ").append(quote(values.get(i)));
        }
        return out.append("]").toString();
    }

    /** Read the tree and return every output, without writing anything. */
    public static RenderResult render(RenderRequest request) throws IOException {
        EntityDiscovery.Result discovered = EntityDiscovery.discover(request.sourceRoot(),
                request.oracle());
        List<String> divergences = new ArrayList<>(discovered.divergences());
        List<EntityModel> sourceEntities = discovered.entities();

        // The orphan scan's view of the tree: every discovered entity, before the --packages filter
        // narrows what this pass emits. A filtered-out entity still exists, so it is never an
        // orphan; ownership is judged against this full set.
        Set<String> discoveredFqns = new LinkedHashSet<>();
        Set<String> ownedTypeNames = new LinkedHashSet<>();
        Set<String> discoveredPackages = new LinkedHashSet<>();
        for (EntityModel entity : discovered.entities()) {
            discoveredFqns.add(entity.fqn());
            discoveredPackages.add(entity.packageName());
            ownedTypeNames.add(entity.simpleName() + "Immutable");
            ownedTypeNames.add(entity.simpleName() + "Update");
            ownedTypeNames.add(entity.simpleName() + "Builder");
            ownedTypeNames.add(entity.simpleName() + "Meta");
            ownedTypeNames.add(entity.visitorName());
        }
        // The previous pass's view, read before this pass overwrites the manifest: an FQN it listed
        // whose ledger file is gone must not be bootstrapped over (port plan § 9.3).
        Set<String> ledgerMissingFqns = OrphanScan.ledgerMissingFqns(
                OrphanScan.previousManifestFqns(request.metadataOut()), discoveredFqns,
                request.ledgerOut());

        if (!request.packages().isEmpty()) {
            sourceEntities = sourceEntities.stream()
                    .filter(entity -> request.packages().stream().anyMatch(pkg ->
                            entity.packageName().equals(pkg)
                                    || entity.packageName().startsWith(pkg + ".")))
                    .toList();
        }

        List<Prepared> prepared = new ArrayList<>();
        Map<String, GenerationOptions> optionsByFqn = new LinkedHashMap<>();
        boolean failed = false;
        for (EntityModel entity : sourceEntities) {
            if (ledgerMissingFqns.contains(entity.fqn())) {
                divergences.add(OrphanScan.ledgerMissingLine(entity.fqn()));
                continue;
            }
            GenOptions packageOptions = discovered.packageOptions()
                    .getOrDefault(entity.sourcePackage(), GenOptions.NONE);
            GenerationOptions options = GenerationOptions.resolve(request.cliOptions(),
                    packageOptions, entity.options());
            optionsByFqn.put(entity.fqn(), options);

            EntityModel effective = entity;
            OrdinalLedger.Ledger nextLedger = OrdinalLedger.Ledger.empty();
            if (request.ledgerOut() != null) {
                try {
                    OrdinalLedger.Assigned assigned = OrdinalLedger.assign(entity,
                            OrdinalLedger.read(request.ledgerOut(), entity.fqn()),
                            request.allowReorder());
                    effective = assigned.entity();
                    nextLedger = assigned.next();
                    divergences.addAll(assigned.divergences());
                    if (assigned.rejected()) {
                        failed = true;
                        continue;
                    }
                } catch (IOException e) {
                    divergences.add("ledger_unreadable, location=" + entity.fqn()
                            + ", cause=" + e.getMessage() + ", action=pass stopped, no renumbering");
                    failed = true;
                    continue;
                }
            }
            prepared.add(new Prepared(effective, options, nextLedger));
        }
        if (failed) {
            return new RenderResult(List.of(), divergences, 0, true, List.of(), List.of());
        }

        List<OutputFile> files = new ArrayList<>();
        List<EntityModel> entities = new ArrayList<>();
        for (Prepared item : prepared) {
            EntityModel entity = item.entity();
            GenerationOptions options = item.options();
            entities.add(entity);
            Path packageDir = request.javaOut().resolve(entity.packageName().replace('.', '/'));

            if (options.genVisitor()) {
                files.add(new OutputFile(packageDir.resolve(entity.visitorName() + ".java"),
                        VisitorEmitter.render(entity)));
            }
            files.add(new OutputFile(packageDir.resolve(entity.simpleName() + "Immutable.java"),
                    ImmutableEmitter.render(entity, options.genJson())));
            if (options.emitsUpdate()) {
                files.add(new OutputFile(packageDir.resolve(entity.simpleName() + "Update.java"),
                        UpdateEmitter.render(entity, options)));
            }
            if (options.genBuilder()) {
                files.add(new OutputFile(packageDir.resolve(entity.simpleName() + "Builder.java"),
                        BuilderEmitter.render(entity, options)));
            }
            if (options.genMeta()) {
                files.add(new OutputFile(packageDir.resolve(entity.simpleName() + "Meta.java"),
                        MetaEmitter.render(entity, options)));
            }
            if (request.ledgerOut() != null) {
                files.add(new OutputFile(OrdinalLedger.fileFor(request.ledgerOut(), entity.fqn()),
                        OrdinalLedger.render(entity.fqn(), item.nextLedger())));
            }
            if (request.metadataOut() != null) {
                files.add(new OutputFile(EntityMetadataWriter.fileFor(request.metadataOut(),
                        entity.fqn()), EntityMetadataWriter.render(entity, options,
                                request.sourceRoot(), request.javaOut())));
            }
        }

        Map<String, List<EntityModel>> metaByPackage = new LinkedHashMap<>();
        for (EntityModel entity : entities) {
            // The legacy processor emits the package registry for top-level entities only; a nested
            // entity lives in its own pkg_ package and does not get one.
            if (optionsByFqn.get(entity.fqn()).genMeta() && !entity.nested()) {
                metaByPackage.computeIfAbsent(entity.packageName(), key -> new ArrayList<>())
                        .add(entity);
            }
        }
        for (Map.Entry<String, List<EntityModel>> entry : metaByPackage.entrySet()) {
            String packageName = entry.getKey();
            files.add(new OutputFile(request.javaOut().resolve(packageName.replace('.', '/'))
                    .resolve("AllEntitiesInPackage.java"),
                    AllEntitiesEmitter.render(packageName, entry.getValue())));
        }
        if (request.metadataOut() != null) {
            files.add(new OutputFile(request.metadataOut().resolve("manifest.json"),
                    EntityMetadataWriter.renderManifest(entities, optionsByFqn,
                            request.javaOut())));
        }
        if (request.modelDump() != null) {
            files.add(new OutputFile(request.modelDump(),
                    ModelDump.render(entities, optionsByFqn)));
        }

        // Orphan reconciliation (port plan § 9.3): name what earlier passes left behind for
        // entities this pass no longer sees. The pass never deletes anything on its own — the
        // agent tool proposes the stale sources' deletion, --prune-metadata deletes the metadata
        // documents, and a tracked ledger is only ever reported.
        Set<String> emittedJava = new LinkedHashSet<>();
        for (OutputFile file : files) {
            String fileName = file.path().getFileName().toString();
            if (fileName.endsWith(".java")) {
                emittedJava.add(request.javaOut().relativize(file.path())
                        .toString().replace('\\', '/'));
            }
        }
        OrphanScan.Scan scan = OrphanScan.scan(new OrphanScan.Inputs(discoveredFqns, ownedTypeNames,
                discoveredPackages, request.javaOut(), request.ledgerOut(), request.metadataOut(),
                emittedJava));
        divergences.addAll(scan.divergences());

        // The cooperative pass (DEC-020/DEC-021): every generated .java that already exists on disk
        // is reconciled with what this pass would emit — the developer's own members carried through
        // verbatim, edited generated members reported, a frozen (enabled:false) file left alone. The
        // JSON outputs are out of scope: DEC-020 governs Java source.
        List<OutputFile> reconciled = new ArrayList<>(files.size());
        for (OutputFile file : files) {
            String fileName = file.path().getFileName().toString();
            if (!fileName.endsWith(".java")) {
                reconciled.add(file);
                continue;
            }
            String topLevelName = fileName.substring(0, fileName.length() - ".java".length());
            CooperativePass.Reconciled result = CooperativePass.reconcile(file.path(), topLevelName,
                    file.text(), request.force());
            divergences.addAll(result.divergences());
            reconciled.add(new OutputFile(file.path(), result.source()));
        }
        return new RenderResult(reconciled, divergences, entities.size(), false,
                scan.orphanArtifacts(), scan.orphanMetadataDocuments());
    }

    private static TypeOracle oracleOf(String classpath) throws IOException {
        if (classpath == null || classpath.isBlank()) {
            return TypeOracle.empty();
        }
        List<Path> entries = new ArrayList<>();
        for (String entry : classpath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank()) {
                entries.add(Path.of(entry));
            }
        }
        return TypeOracle.of(entries);
    }

    private record Prepared(EntityModel entity, GenerationOptions options,
                            OrdinalLedger.Ledger nextLedger) {
    }

    private record Status(int written, int unchanged, int differing) {
    }

    private static Status writeOrCompare(Path target, String text, boolean check) throws IOException {
        boolean same = Files.isRegularFile(target) && Files.readString(target).equals(text);
        if (check) {
            if (same) {
                return new Status(0, 1, 0);
            }
            System.out.println("[check] differs: " + target);
            return new Status(0, 0, 1);
        }
        if (same) {
            return new Status(0, 1, 0);
        }
        Files.createDirectories(target.getParent());
        Files.writeString(target, text, StandardCharsets.UTF_8);
        return new Status(1, 0, 0);
    }

    private static int usage(String problem) {
        System.err.println("[gen] " + problem);
        printUsage();
        return 2;
    }

    private static void printUsage() {
        System.err.println("""
                usage: HipsterSqlGenerator --source-root <dir> --java-out <dir>
                       [--metadata-out <dir>] [--ledger-out <dir>] [--model-dump <file>] [--check] [--allow-reorder]
                       [--config <file>] [--force] [--prune-metadata] [--run-record <file>]
                       [--gen-update] [--gen-builder] [--gen-meta] [--gen-visitor] [--gen-json]
                       [--gen-sql] [--gen-mongo] [--gen-annotations] [--inspect-change]
                       [--mongo-skip-null] [--mongo-use-field-name]
                       [--no-gen-update] [--no-gen-builder] [--no-gen-meta] [--no-gen-visitor]
                       [--no-gen-json] [--no-gen-sql] [--no-gen-mongo] [--no-gen-annotations]
                       [--no-inspect-change] [--no-mongo-skip-null] [--no-mongo-use-field-name]
                       [--classpath <path>] [--packages <list>] [--version]

                  --source-root   the source tree to read
                  --java-out      where generated .java is written
                  --metadata-out  where the entity metadata + manifest is written
                  --ledger-out    where the ordinal ledger is written (default <metadata-out>/ledger)
                  --model-dump    write the portable resolved-model JSON (for model-parity checks)
                  --config        JSON5 defaults + package filter (DEC-021 subset)
                  --check         compare instead of writing; exit 1 on a difference
                  --allow-reorder permit a field removal and renumber the ledger densely
                  --force         skip cooperative preservation and emit the canonical text, reporting
                                   every member it discards (a frozen file is still left alone)
                  --prune-metadata delete the metadata documents of entities no longer discovered;
                                   a tracked ledger is never pruned, and --check never prunes
                  --run-record <file> also write what this pass ran with (status, roots, flags,
                                   counts, divergences) as JSON; a failed pass records too
                  --gen-visitor   emit <Entity>Visitor
                  --gen-update    also emit <Entity>Update
                  --gen-builder   also emit <Entity>Update and <Entity>Builder
                  --gen-meta      also emit <Entity>Meta and AllEntitiesInPackage (default on)
                  --gen-sql       emit Meta's fromResultSet/visitResult and type handlers
                  --gen-json      add the direct Jackson serializer to Immutable and Meta's mapper
                  --gen-mongo     make Meta a MongoEntityMeta with encode/decode
                  --gen-annotations add written accessor annotations to Meta's ColumnMeta
                  --inspect-change Update setters skip an unchanged value
                  --mongo-skip-null   Mongo encode omits a null field
                  --mongo-use-field-name  Mongo uses the property name, not the column name
                  --classpath     jars/dirs used by the simple-name type oracle
                  --packages      comma-separated packages to include
                  --version       print the generator identity
                """);
    }
}
