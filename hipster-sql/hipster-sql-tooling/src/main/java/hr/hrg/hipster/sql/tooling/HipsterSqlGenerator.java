package hr.hrg.hipster.sql.tooling;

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
import hr.hrg.hipster.sql.tooling.read.EntityDiscovery;
import hr.hrg.hipster.sql.tooling.read.TypeOracle;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
            Path modelDump) {

        public RenderRequest {
            cliOptions = cliOptions == null ? GenOptions.NONE : cliOptions;
            packages = List.copyOf(packages == null ? List.of() : packages);
            oracle = oracle == null ? TypeOracle.empty() : oracle;
        }

        /** A request without a model dump. */
        public RenderRequest(Path sourceRoot, Path javaOut, Path metadataOut, Path ledgerOut,
                             boolean allowReorder, GenOptions cliOptions, List<String> packages,
                             TypeOracle oracle) {
            this(sourceRoot, javaOut, metadataOut, ledgerOut, allowReorder, cliOptions, packages,
                    oracle, null);
        }

        /** The minimal request: source in, generated Java out, built-in defaults. */
        public RenderRequest(Path sourceRoot, Path javaOut) {
            this(sourceRoot, javaOut, null, null, false, GenOptions.NONE, List.of(),
                    TypeOracle.empty(), null);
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
     */
    public record RenderResult(List<OutputFile> files, List<String> divergences, int entities,
                               boolean refused) {
        public RenderResult {
            files = List.copyOf(files);
            divergences = List.copyOf(divergences);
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
        boolean check = false;
        boolean allowReorder = false;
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

        GenerationConfig config = configFile == null
                ? GenerationConfig.none() : GenerationConfig.read(configFile);
        GenOptions cli = new GenOptions(genJson, genMeta, genUpdate, genBuilder, genVisitor, genSql,
                genMongo, genAnnotations, inspectChange, mongoSkipNull, mongoUseFieldName, null);
        GenOptions defaults = config.defaults().overlay(cli);
        List<String> effectivePackages = packages.isEmpty() ? config.packages() : packages;

        Path ledgerDir = ledgerOut != null
                ? ledgerOut
                : (metadataOut != null ? metadataOut.resolve("ledger") : null);
        TypeOracle oracle = oracleOf(classpath);

        RenderResult result = render(new RenderRequest(sourceRoot, javaOut, metadataOut, ledgerDir,
                allowReorder, defaults, effectivePackages, oracle, modelDump));
        if (result.refused()) {
            for (String divergence : result.divergences()) {
                System.err.println("[gen] divergence: " + divergence);
            }
            System.out.println("[gen] entities=0 written=0 unchanged=0"
                    + (check ? " differing=0" : "")
                    + " divergences=" + result.divergences().size()
                    + " status=refused");
            return 1;
        }

        int written = 0;
        int unchanged = 0;
        int differing = 0;
        for (OutputFile file : result.files()) {
            Status status = writeOrCompare(file.path(), file.text(), check);
            written += status.written;
            unchanged += status.unchanged;
            differing += status.differing;
        }
        for (String divergence : result.divergences()) {
            System.err.println("[gen] divergence: " + divergence);
        }
        System.out.println("[gen] entities=" + result.entities()
                + " written=" + written
                + " unchanged=" + unchanged
                + (check ? " differing=" + differing : "")
                + " divergences=" + result.divergences().size());
        return check && differing > 0 ? 1 : 0;
    }

    /** Read the tree and return every output, without writing anything. */
    public static RenderResult render(RenderRequest request) throws IOException {
        EntityDiscovery.Result discovered = EntityDiscovery.discover(request.sourceRoot(),
                request.oracle());
        List<String> divergences = new ArrayList<>(discovered.divergences());
        List<EntityModel> sourceEntities = discovered.entities();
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
            return new RenderResult(List.of(), divergences, 0, true);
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
        return new RenderResult(files, divergences, entities.size(), false);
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
                       [--config <file>]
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
