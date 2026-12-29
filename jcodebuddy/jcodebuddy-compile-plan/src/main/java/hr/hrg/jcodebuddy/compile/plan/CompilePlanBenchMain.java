package hr.hrg.jcodebuddy.compile.plan;

import hr.hrg.jcodebuddy.compile.CompiledLedger;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler;
import hr.hrg.jcodebuddy.compile.EcjIncrementalCompiler.IoStats;
import hr.hrg.jcodebuddy.engine.MetadataJson;
import hr.hrg.jcodebuddy.engine.index.ClassIndex;
import hr.hrg.jcodebuddy.engine.index.ClassRecord;
import hr.hrg.jcodebuddy.engine.index.ContentHash;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;

public final class CompilePlanBenchMain {
   private static final String USAGE = String.join("\n", "usage: CompilePlanBenchMain --project <dir> --plan <plan.json> --out <dir>", "                           --classpaths <classpaths.json>", "                           [--iterations 3] [--modes one-batch,sequential-groups] [--cold] [--quiet]");
   private static final List<String> MODES = List.of("one-batch", "sequential-groups");
   private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9._-]");

   private CompilePlanBenchMain() {
   }

   public static void main(String[] args) {
      Options options;
      try {
         options = CompilePlanBenchMain.Options.parse(args);
      } catch (IllegalArgumentException invalid) {
         System.err.println(invalid.getMessage());
         System.err.println(USAGE);
         System.exit(2);
         return;
      }

      try {
         (new Run(options)).execute();
      } catch (RuntimeException | IOException failed) {
         System.err.println("compile-plan bench failed: " + ((Exception)failed).getMessage());
         System.exit(4);
      }

   }

   private static String firstDiagnostics(List diagnostics) {
      if (diagnostics.isEmpty()) {
         return "no diagnostics were recorded";
      } else {
         String var10000 = String.join("; ", diagnostics.subList(0, Math.min(3, diagnostics.size())));
         return var10000 + (diagnostics.size() > 3 ? " (+" + (diagnostics.size() - 3) + " more)" : "");
      }
   }

   private static long processCpuNanos() {
      OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
      if (bean instanceof com.sun.management.OperatingSystemMXBean sun) {
         long nanos = sun.getProcessCpuTime();
         return nanos < 0L ? 0L : nanos;
      } else {
         return 0L;
      }
   }

   private static int countClasses(Path binDir) throws IOException {
      if (!Files.isDirectory(binDir, new LinkOption[0])) {
         return 0;
      } else {
         Stream<Path> walk = Files.walk(binDir);

         int var2;
         try {
            var2 = (int)walk.filter((path) -> Files.isRegularFile(path, new LinkOption[0]) && path.toString().endsWith(".class")).count();
         } catch (Throwable var5) {
            if (walk != null) {
               try {
                  walk.close();
               } catch (Throwable var4) {
                  var5.addSuppressed(var4);
               }
            }

            throw var5;
         }

         if (walk != null) {
            walk.close();
         }

         return var2;
      }
   }

   private static Map classHashes(Path binDir) throws IOException {
      Map<String, String> hashes = new TreeMap();
      if (!Files.isDirectory(binDir, new LinkOption[0])) {
         return hashes;
      } else {
         Stream<Path> walk = Files.walk(binDir);

         try {
            for(Path file : walk.filter((path) -> Files.isRegularFile(path, new LinkOption[0]) && path.toString().endsWith(".class")).toList()) {
               hashes.put(binDir.relativize(file).toString().replace('\\', '/'), contentHash(file));
            }
         } catch (Throwable var6) {
            if (walk != null) {
               try {
                  walk.close();
               } catch (Throwable var5) {
                  var6.addSuppressed(var5);
               }
            }

            throw var6;
         }

         if (walk != null) {
            walk.close();
         }

         return hashes;
      }
   }

   /**
    * The content identity of a class file: {@link ContentHash}, the engine's WyHash identity (AGENTS.md Â§ 0.1).
    * It replaces a SHA-256 helper that made these comparisons a second, incompatible identity.
    */
   private static String contentHash(Path file) throws IOException {
      return ContentHash.of(file);
   }

   private static void deleteTree(Path root) throws IOException {
      if (Files.exists(root, new LinkOption[0])) {
         Stream<Path> walk = Files.walk(root);

         try {
            for(Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
               Files.deleteIfExists(path);
            }
         } catch (Throwable var5) {
            if (walk != null) {
               try {
                  walk.close();
               } catch (Throwable var4) {
                  var5.addSuppressed(var4);
               }
            }

            throw var5;
         }

         if (walk != null) {
            walk.close();
         }

      }
   }

   private static final class Run {
      private final Options options;
      private final List<ModuleSpec> modules = new ArrayList<>();
      private int unreadableCount;
      private List<String> unreadablePackages = List.of();

      Run(Options options) {
         this.options = options;
      }

      void execute() throws IOException {
         this.readPlan();
         if (this.unreadableCount > 0) {
            int var10001 = this.unreadableCount;
            System.err.println("bench: " + var10001 + " package(s) have files the index could not parse: " + String.join(", ", this.unreadablePackages) + " - a grouped compile may fail on a reference to their types (the one-batch mode does not depend on the grouping)");
         }

         List<ModeResult> results = new ArrayList();

         for(String mode : this.options.modes) {
            results.add(this.measure(mode));
         }

         Verification verification = this.verify(results);

         for(ModeResult result : results) {
            Files.writeString(this.options.out.resolve("bench-" + result.mode() + ".json"), this.toJson(result, verification), StandardCharsets.UTF_8);
         }

         Path markdown = this.options.out.resolve("bench.md");
         Files.writeString(markdown, this.toMarkdown(results, verification), StandardCharsets.UTF_8);
         this.writeCompiledLedger(verification);
         if (!this.options.quiet) {
            for(ModeResult result : results) {
               EcjIncrementalCompiler.PhaseTimings phases = result.phases();
               PrintStream var10000 = System.out;
               String var12 = result.mode();
               var10000.println(var12 + ": wall " + result.medianWallMs() + " ms, cpu " + result.medianCpuMs() + " ms, " + result.classes() + " classes, parse " + phases.parseMs() + " resolve " + phases.resolveMs() + " analyze " + phases.analyzeMs() + " generate " + phases.generateMs());
            }

            PrintStream var11 = System.out;
            boolean var13 = verification.classBytesEqual();
            var11.println("verification: classBytesEqual=" + var13 + ", diagnosticsEqual=" + verification.diagnosticsEqual() + " (" + verification.classesCompared() + " classes compared)");
            System.out.println("wrote " + String.valueOf(markdown));
         }

         if (!verification.classBytesEqual() || !verification.diagnosticsEqual()) {
            System.err.println("bench: the groups do not reproduce the one-batch output (see " + String.valueOf(markdown) + ") â€” a faster compile that emits different classes is not accepted (R3)");
            System.exit(3);
         }

      }

      private void readPlan() throws IOException {
         JsonNode root = MetadataJson.mapper().readTree(Files.readString(this.options.plan, StandardCharsets.UTF_8));
         JsonNode grouping = root.has("grouping") ? root.path("grouping") : root;
         JsonNode planning = grouping.path("planning");
         this.unreadableCount = planning.path("unreadableCount").asInt(0);
         List<String> packages = new ArrayList();

         for(JsonNode entry : planning.path("unreadablePackages")) {
            packages.add(entry.asText(""));
         }

         this.unreadablePackages = List.copyOf(packages);
         Map<String, JsonNode> moduleRows = new LinkedHashMap();

         for(JsonNode row : grouping.path("modules")) {
            moduleRows.put(row.path("name").asText(""), row);
         }

         Map<String, List<GroupSpec>> groupsByModule = new LinkedHashMap();

         for(JsonNode row : grouping.path("groups")) {
            String module = row.path("module").asText("");
            List<String> paths = new ArrayList();

            for(JsonNode path : row.path("paths")) {
               paths.add(path.asText(""));
            }

            if (paths.isEmpty()) {
               JsonNode var10002 = row.path("id");
               throw new IOException("group " + var10002.asText("") + " carries no paths: plan.json must be written by `compile-plan.js plan`, which records each group's units");
            }

            ((List)groupsByModule.computeIfAbsent(module, (__) -> new ArrayList())).add(new GroupSpec(row.path("id").asText(""), row.path("layer").asInt(0), List.copyOf(paths)));
         }

         for(Map.Entry entry : moduleRows.entrySet()) {
            String name = (String)entry.getKey();
            JsonNode row = (JsonNode)entry.getValue();
            String relative = row.path("root").asText(name);
            Path moduleRoot = this.options.project.resolve(relative).normalize();
            if (!Files.isDirectory(moduleRoot, new LinkOption[0])) {
               throw new IOException("module " + name + "'s root is not a directory: " + String.valueOf(moduleRoot) + " (plan.json says root='" + relative + "')");
            }

            List<Path> sourceRoots = new ArrayList();

            for(JsonNode sourceRoot : row.path("sourceRoots")) {
               Path resolved = moduleRoot.resolve(sourceRoot.asText("")).normalize();
               if (!Files.isDirectory(resolved, new LinkOption[0])) {
                  throw new IOException("module " + name + "'s source root is not a directory: " + String.valueOf(resolved));
               }

               sourceRoots.add(resolved);
            }

            List<GroupSpec> groups = (List)groupsByModule.getOrDefault(name, List.of());
            if (groups.isEmpty()) {
               throw new IOException("module " + name + " has no groups in " + String.valueOf(this.options.plan));
            }

            List<GroupSpec> ordered = new ArrayList(groups);
            ordered.sort(Comparator.comparingInt(GroupSpec::layer).thenComparing(GroupSpec::id));

            for(GroupSpec group : ordered) {
               for(String path : group.paths()) {
                  Path file = moduleRoot.resolve(path).normalize();
                  if (!Files.isRegularFile(file, new LinkOption[0])) {
                     String var34 = group.id();
                     throw new IOException("group " + var34 + " names a file that is not there: " + String.valueOf(file) + " â€” the plan is stale; re-run the `index` step");
                  }
               }
            }

            this.modules.add(new ModuleSpec(name, moduleRoot, List.copyOf(sourceRoots), List.copyOf(ordered)));
         }

      }

      private void writeCompiledLedger(Verification verification) {
         if (this.options.ledger != null && this.options.indexRoot != null && Files.isDirectory(this.options.indexRoot, new LinkOption[0])) {
            Path classesRoot = this.options.out.resolve("classes").resolve("one-batch");
            int index = 0;
            Map<String, String> host = new LinkedHashMap();
            host.put("jdk", System.getProperty("java.version"));
            host.put("ecj", "3.46.100");
            host.put("source", "compile");
            host.put("root", this.joinedRoots());
            host.put("sourceRoots", this.joinedSourceRoots());
            host.put("classBytesEqual", Boolean.toString(verification.classBytesEqual()));

            try {
               Files.createDirectories(this.options.ledger);

               for(ModuleSpec module : this.modules) {
                  Path moduleIndex = this.options.indexRoot.resolve(module.name()).resolve("classes.json");
                  ClassIndex classIndex = Files.isRegularFile(moduleIndex, new LinkOption[0]) ? ClassIndex.readAt(moduleIndex, module.root(), (List)null) : null;
                  if (classIndex != null) {
                     String var10001 = CompilePlanBenchMain.UNSAFE.matcher(module.name()).replaceAll("_");
                     Path classes = classesRoot.resolve(var10001 + "-" + index++);
                     Map<String, List<CompiledLedger.ClassFacts>> bySource = new TreeMap();

                     for(GroupSpec group : module.groups()) {
                        for(String path : group.paths()) {
                           bySource.putIfAbsent(path, new ArrayList());
                        }
                     }

                     for(Path classFile : CompiledLedger.classFiles(classes)) {
                        CompiledLedger.ClassFacts facts = CompiledLedger.facts(classFile);
                        ClassRecord row = facts.fqn().isEmpty() ? null : classIndex.row(facts.fqn());
                        if (row != null) {
                           ((List)bySource.computeIfAbsent(row.path(), (key) -> new ArrayList())).add(facts);
                        }
                     }

                     Map<String, String> checksums = new TreeMap();

                     for(String path : bySource.keySet()) {
                        checksums.put(path, ContentHash.of(module.root().resolve(path)));
                     }

                     List<CompiledLedger.Entry> entries = CompiledLedger.entries(module.root(), bySource, Map.of(), checksums);
                     Path var10000 = this.options.ledger;
                     Matcher var26 = CompilePlanBenchMain.UNSAFE.matcher(module.name());
                     Path file = var10000.resolve(var26.replaceAll("_") + ".json");
                     CompiledLedger.write(file, module.name(), entries, host);
                     if (!this.options.quiet) {
                        PrintStream var25 = System.out;
                        String var27 = module.name();
                        var25.println("ledger: " + var27 + ": " + entries.size() + " file(s) with status and checksum, written to " + String.valueOf(file));
                     }
                  }
               }
            } catch (RuntimeException | IOException unwritable) {
               System.err.println("bench: the compiled ledger could not be written (" + ((Exception)unwritable).getMessage() + "); the measurement is unaffected");
            }

         }
      }

      private String joinedRoots() {
         StringBuilder text = new StringBuilder();

         for(ModuleSpec module : this.modules) {
            text.append(text.length() == 0 ? "" : "|").append(this.projectRelative(module.root()));
         }

         return text.toString();
      }

      private String joinedSourceRoots() {
         StringBuilder text = new StringBuilder();

         for(ModuleSpec module : this.modules) {
            for(Path root : module.sourceRoots()) {
               text.append(text.length() == 0 ? "" : ",").append(this.projectRelative(root));
            }
         }

         return text.toString();
      }

      private String projectRelative(Path path) {
         Path project = this.options.project.toAbsolutePath().normalize();
         Path absolute = path.toAbsolutePath().normalize();

         try {
            return project.relativize(absolute).toString().replace('\\', '/');
         } catch (IllegalArgumentException var5) {
            return absolute.toString().replace('\\', '/');
         }
      }

      private ModeResult measure(String mode) throws IOException {
         List<ModuleResult> perModule = new ArrayList();
         Map<String, Map<String, String>> hashes = new TreeMap();
         long wall = 0L;
         long cpu = 0L;
         int index = 0;

         for(ModuleSpec module : this.modules) {
            ModuleResult result = this.measureModule(module, mode, index++);
            perModule.add(result);
            hashes.put(module.name(), ((Iteration)result.runs().get(result.runs().size() - 1)).classHashes());
            wall += result.medianWallNanos();
            cpu += result.medianCpuNanos();
         }

         return new ModeResult(mode, List.copyOf(perModule), wall, cpu, hashes);
      }

      private ModuleResult measureModule(ModuleSpec module, String mode, int index) throws IOException {
         boolean grouped = mode.equals("sequential-groups");
         Path var10000 = this.options.out.resolve("classes").resolve(mode);
         String var10001 = CompilePlanBenchMain.UNSAFE.matcher(module.name()).replaceAll("_");
         Path binDir = var10000.resolve(var10001 + "-" + index);
         CompilePlanBenchMain.deleteTree(binDir);
         Files.createDirectories(binDir);
         String classpath = (String)this.options.classpaths.get(module.name());
         if (classpath == null) {
            String var58 = module.name();
            throw new IOException("no classpath for module " + var58 + " in " + String.valueOf(this.options.classpathFile) + " â€” the launcher derives one per module from the POM");
         } else {
            EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(module.sourceRoots(), binDir, classpath);
            compiler.index();
            if (!this.options.quiet) {
               int fileCount = module.groups().stream().mapToInt((groupx) -> groupx.paths().size()).sum();
               int groups = module.groups().size();
               System.err.println("bench " + mode + " " + module.name() + ": " + fileCount + " file(s)" + (grouped && groups > 1 ? " in " + groups + " group(s)" : ""));
            }

            List<Path> all = new ArrayList();

            for(GroupSpec group : module.groups()) {
               for(String path : group.paths()) {
                  all.add(module.root().resolve(path).normalize());
               }
            }

            Map<String, Integer> groupClasses = new LinkedHashMap();
            if (this.options.cold) {
               // Cold mode: no warm-up, so the one measured run is the first compile of this process.
               for (GroupSpec group : module.groups()) {
                  groupClasses.put(group.id(), 0);
               }
            } else if (grouped) {
               for(GroupSpec group : module.groups()) {
                  int before = CompilePlanBenchMain.countClasses(binDir);
                  compiler.compile(Set.of(this.files(module, group)));
                  groupClasses.put(group.id(), CompilePlanBenchMain.countClasses(binDir) - before);
               }
            } else {
               compiler.compile(new LinkedHashSet(all));
            }

            List<Iteration> runs = new ArrayList();

            for(int i = 0; i < this.options.iterations; ++i) {
               long cpuStart = CompilePlanBenchMain.processCpuNanos();
               long start = System.nanoTime();
               Map<String, Long> groupNanos = new LinkedHashMap();
               Map<String, Integer> groupDiagnostics = new LinkedHashMap();
               List<String> diagnostics = new ArrayList();
               EcjIncrementalCompiler.IoStats io = IoStats.NONE;
               int classes = 0;
               int changed = 0;
               int unchanged = 0;
               int written = 0;
               long parse = 0L;
               long resolve = 0L;
               long analyze = 0L;
               long generate = 0L;
               if (!grouped) {
                  boolean ok = compiler.compile(new LinkedHashSet(all));
                  io = compiler.lastIoStats();
                  EcjIncrementalCompiler.WriteStats writes = compiler.lastWriteStats();
                  classes = writes.classes();
                  changed = writes.changed();
                  unchanged = writes.unchanged();
                  written = writes.written();
                  diagnostics.addAll(compiler.lastErrors());
                  EcjIncrementalCompiler.PhaseTimings timings = compiler.lastPhaseTimings();
                  parse = timings.parseMs();
                  resolve = timings.resolveMs();
                  analyze = timings.analyzeMs();
                  generate = timings.generateMs();
                  if (!ok) {
                     String var57 = module.name();
                     throw new IOException("the one-batch compile of " + var57 + " did not succeed (" + compiler.lastErrors().size() + " diagnostic(s)): " + CompilePlanBenchMain.firstDiagnostics(compiler.lastErrors()));
                  }
               } else {
                  for(GroupSpec group : module.groups()) {
                     long groupStart = System.nanoTime();
                     boolean ok = compiler.compile(Set.of(this.files(module, group)));
                     groupNanos.put(group.id(), System.nanoTime() - groupStart);
                     io = io.plus(compiler.lastIoStats());
                     EcjIncrementalCompiler.WriteStats writes = compiler.lastWriteStats();
                     classes += writes.classes();
                     changed += writes.changed();
                     unchanged += writes.unchanged();
                     written += writes.written();
                     List<String> problems = compiler.lastErrors();
                     groupDiagnostics.merge(group.id(), problems.size(), Integer::sum);

                     for(String problem : problems) {
                        var10001 = group.id();
                        diagnostics.add(var10001 + ": " + problem);
                     }

                     EcjIncrementalCompiler.PhaseTimings timings = compiler.lastPhaseTimings();
                     parse += timings.parseMs();
                     resolve += timings.resolveMs();
                     analyze += timings.analyzeMs();
                     generate += timings.generateMs();
                     if (!ok) {
                        String var10002 = group.id();
                        throw new IOException("group " + var10002 + " of module " + module.name() + " did not compile (" + problems.size() + " diagnostic(s)): " + CompilePlanBenchMain.firstDiagnostics(problems));
                     }
                  }
               }

               long wallNanos = System.nanoTime() - start;
               long cpuNanos = CompilePlanBenchMain.processCpuNanos() - cpuStart;
               if (!this.options.quiet) {
                  System.err.println("bench " + mode + " " + module.name() + ": run " + (i + 1) + "/" + this.options.iterations + " " + wallNanos / 1000000L + " ms (io " + (io.readSourceNanos() + io.writeClassNanos()) / 1000000L + " ms, " + io.sourceBytes() + " B in, " + io.classBytes() + " B out)");
               }

               runs.add(new Iteration(wallNanos, cpuNanos, groupNanos, List.copyOf(diagnostics), groupDiagnostics, new EcjIncrementalCompiler.PhaseTimings(parse, resolve, analyze, generate, parse + resolve + analyze + generate), CompilePlanBenchMain.classHashes(binDir), io, new Output(classes, changed, unchanged, written)));
            }

            return new ModuleResult(module.name(), List.copyOf(runs), groupClasses);
         }
      }

      private Path[] files(ModuleSpec module, GroupSpec group) {
         Path[] files = new Path[group.paths().size()];

         for(int at = 0; at < files.length; ++at) {
            files[at] = module.root().resolve((String)group.paths().get(at)).normalize();
         }

         return files;
      }

      private Verification verify(List<ModeResult> results) {
         if (results.isEmpty()) {
            return new Verification(true, true, 0, 0, 0);
         } else {
            ModeResult baseline = (ModeResult)results.get(0);
            TreeSet<String> baselineDiagnostics = new TreeSet(baseline.diagnostics());
            boolean equal = true;
            boolean diagnosticsEqual = true;
            int compared = 0;
            int missing = 0;
            int extra = 0;

            for(ModeResult result : results) {
               if (!baselineDiagnostics.equals(new TreeSet(result.diagnostics()))) {
                  diagnosticsEqual = false;
               }

               for (Map.Entry<String, Map<String, String>> module : baseline.hashes().entrySet()) {
                  Map<String, String> actual = result.hashes().getOrDefault(module.getKey(), Map.of());

                  for (Map.Entry<String, String> entry : module.getValue().entrySet()) {
                     ++compared;
                     String value = (String)actual.get(entry.getKey());
                     if (value == null) {
                        ++missing;
                        equal = false;
                     } else if (!value.equals(entry.getValue())) {
                        equal = false;
                     }
                  }

                  for(String key : actual.keySet()) {
                     if (!((Map)module.getValue()).containsKey(key)) {
                        ++extra;
                        equal = false;
                     }
                  }
               }
            }

            return new Verification(equal, diagnosticsEqual, compared, missing, extra);
         }
      }

      private String toJson(ModeResult result, Verification verification) {
         StringBuilder json = new StringBuilder();
         json.append("{\n  \"mode\": \"").append(result.mode()).append("\",\n");
         json.append("  \"threads\": 1,\n");
         json.append("  \"iterations\": ").append(this.options.iterations).append(",\n");
         json.append("  \"jdk\": \"").append(System.getProperty("java.version")).append("\",\n");
         json.append("  \"cpus\": ").append(Runtime.getRuntime().availableProcessors()).append(",\n");
         json.append("  \"wallMs\": ").append(result.medianWallMs()).append(",\n");
         json.append("  \"cpuMs\": ").append(result.medianCpuMs()).append(",\n");
         EcjIncrementalCompiler.PhaseTimings phases = result.phases();
         json.append("  \"phasesMs\": { \"parse\": ").append(phases.parseMs()).append(", \"resolve\": ").append(phases.resolveMs()).append(", \"analyze\": ").append(phases.analyzeMs()).append(", \"generate\": ").append(phases.generateMs()).append(" },\n");
         EcjIncrementalCompiler.IoStats io = result.io();
         json.append("  \"io\": { \"sourceBytes\": ").append(io.sourceBytes()).append(", \"classBytes\": ").append(io.classBytes()).append(", \"readSourceMs\": ").append(io.readSourceNanos() / 1000000L).append(", \"setupMs\": ").append(io.setupNanos() / 1000000L).append(", \"compareClassesMs\": ").append(io.compareClassNanos() / 1000000L).append(", \"writeClassesMs\": ").append(io.writeClassNanos() / 1000000L).append(" },\n");
         Output output = result.output();
         json.append("  \"output\": { \"classes\": ").append(output.classes()).append(", \"changed\": ").append(output.changed()).append(", \"unchanged\": ").append(output.unchanged()).append(", \"written\": ").append(output.written()).append(" },\n");
         json.append("  \"modules\": [");

         for(int i = 0; i < result.modules().size(); ++i) {
            ModuleResult module = (ModuleResult)result.modules().get(i);
            json.append(i == 0 ? "\n" : ",\n");
            json.append("    { \"module\": \"").append(MetadataJson.escape(module.name())).append("\", ").append("\"wallMs\": ").append(module.medianWallNanos() / 1000000L).append(", ").append("\"cpuMs\": ").append(module.medianCpuNanos() / 1000000L).append(", ").append("\"classes\": ").append(module.classes()).append(", ").append("\"diagnostics\": ").append(module.diagnostics().size()).append(" }");
         }

         json.append(result.modules().isEmpty() ? "],\n" : "\n  ],\n");
         json.append("  \"groups\": [");
         List<GroupTiming> groups = result.slowestGroups(20);

         for(int i = 0; i < groups.size(); ++i) {
            GroupTiming group = (GroupTiming)groups.get(i);
            json.append(i == 0 ? "\n" : ",\n");
            json.append("    { \"id\": \"").append(MetadataJson.escape(group.id())).append("\", ").append("\"mode\": \"").append(result.mode()).append("\", ").append("\"threads\": 1, ").append("\"wallMs\": ").append(group.nanos() / 1000000L).append(", ").append("\"diagnostics\": ").append(group.diagnostics()).append(", ").append("\"classes\": ").append(group.classes()).append(" }");
         }

         json.append(groups.isEmpty() ? "],\n" : "\n  ],\n");
         json.append("  \"verification\": { \"classBytesEqual\": ").append(verification.classBytesEqual()).append(", \"diagnosticsEqual\": ").append(verification.diagnosticsEqual()).append(", \"classesCompared\": ").append(verification.classesCompared()).append(", \"missingClasses\": ").append(verification.missingClasses()).append(", \"extraClasses\": ").append(verification.extraClasses()).append(" }\n}\n");
         return json.toString();
      }

      private String toMarkdown(List<ModeResult> results, Verification verification) {
         StringBuilder md = new StringBuilder();
         md.append("# Compile-plan bench â€” ").append(this.options.plan.getFileName()).append("\n\n");
         md.append("jdk ").append(System.getProperty("java.version")).append(" Â· ").append(Runtime.getRuntime().availableProcessors()).append(" cpus Â· median of ").append(this.options.iterations).append(" runs after one warm-up\n\n");
         md.append("| mode | wall ms | cpu ms | parse | resolve | analyze | generate | classes |\n");
         md.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |\n");

         for(ModeResult result : results) {
            EcjIncrementalCompiler.PhaseTimings phases = result.phases();
            md.append("| ").append(result.mode()).append(" | ").append(result.medianWallMs()).append(" | ").append(result.medianCpuMs()).append(" | ").append(phases.parseMs()).append(" | ").append(phases.resolveMs()).append(" | ").append(phases.analyzeMs()).append(" | ").append(phases.generateMs()).append(" | ").append(result.classes()).append(" |\n");
         }

         md.append("\n| mode | source bytes | class bytes | read source ms | setup ms | compare classes ms | write classes ms | classes changed/written |\n");
         md.append("| --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |\n");

         for(ModeResult result : results) {
            EcjIncrementalCompiler.IoStats io = result.io();
            Output output = result.output();
            md.append("| ").append(result.mode()).append(" | ").append(io.sourceBytes()).append(" | ").append(io.classBytes()).append(" | ").append(io.readSourceNanos() / 1000000L).append(" | ").append(io.setupNanos() / 1000000L).append(" | ").append(io.compareClassNanos() / 1000000L).append(" | ").append(io.writeClassNanos() / 1000000L).append(" | ").append(output.changed()).append('/').append(output.written()).append(" of ").append(output.classes()).append(" |\n");
         }

         if (results.size() > 1 && ((ModeResult)results.get(0)).medianWallMs() > 0L) {
            md.append("\nspeedup vs one batch: ");
            long baseline = ((ModeResult)results.get(0)).medianWallMs();

            for(int i = 1; i < results.size(); ++i) {
               md.append(((ModeResult)results.get(i)).mode()).append(' ').append(String.format(Locale.ROOT, "%.2fÃ—", (double)baseline / (double)Math.max(1L, ((ModeResult)results.get(i)).medianWallMs()))).append(i + 1 < results.size() ? ", " : "");
            }

            md.append('\n');
         }

         List<GroupTiming> groups = results.isEmpty() ? List.of() : ((ModeResult)results.get(results.size() - 1)).slowestGroups(10);
         if (!groups.isEmpty()) {
            md.append("\nslowest groups:\n\n| group | ms | classes |\n| --- | ---: | ---: |\n");

            for(GroupTiming group : groups) {
               md.append("| ").append(group.id()).append(" | ").append(group.nanos() / 1000000L).append(" | ").append(group.classes()).append(" |\n");
            }
         }

         md.append("\nverification: classBytesEqual=").append(verification.classBytesEqual()).append(", diagnosticsEqual=").append(verification.diagnosticsEqual()).append(", classesCompared=").append(verification.classesCompared()).append(", missing=").append(verification.missingClasses()).append(", extra=").append(verification.extraClasses()).append('\n');
         return md.toString();
      }
   }

   private static record GroupSpec(String id, int layer, List<String> paths) {
   }

   private static record ModuleSpec(String name, Path root, List<Path> sourceRoots, List<GroupSpec> groups) {
   }

   private static record Verification(boolean classBytesEqual, boolean diagnosticsEqual, int classesCompared, int missingClasses, int extraClasses) {
   }

   private static record GroupTiming(String id, long nanos, int diagnostics, int classes) {
   }

   private static record Iteration(long wallNanos, long cpuNanos, Map<String, Long> groupNanos,
            List<String> diagnostics, Map<String, Integer> groupDiagnostics,
            EcjIncrementalCompiler.PhaseTimings phases, Map<String, String> classHashes,
            EcjIncrementalCompiler.IoStats io, Output output) {
   }

   private static record Output(int classes, int changed, int unchanged, int written) {
      Output plus(Output other) {
         return new Output(this.classes + other.classes, this.changed + other.changed, this.unchanged + other.unchanged, this.written + other.written);
      }
   }

   private static record ModuleResult(String name, List<Iteration> runs, Map<String, Integer> groupClasses) {
      Iteration median() {
         return (Iteration)this.runs.stream().sorted(Comparator.comparingLong(Iteration::wallNanos)).toList().get(this.runs.size() / 2);
      }

      long medianWallNanos() {
         return this.median().wallNanos();
      }

      long medianCpuNanos() {
         return this.median().cpuNanos();
      }

      List diagnostics() {
         return this.median().diagnostics();
      }

      int classes() {
         return this.runs.isEmpty() ? 0 : ((Iteration)this.runs.get(this.runs.size() - 1)).classHashes().size();
      }

      EcjIncrementalCompiler.IoStats io() {
         return this.median().io();
      }

      Output output() {
         return this.median().output();
      }
   }

   private static record ModeResult(String mode, List<ModuleResult> modules, long wallNanos, long cpuNanos,
            Map<String, Map<String, String>> hashes) {
      boolean grouped() {
         return this.mode.equals("sequential-groups");
      }

      long medianWallMs() {
         return this.wallNanos / 1000000L;
      }

      long medianCpuMs() {
         return this.cpuNanos / 1000000L;
      }

      EcjIncrementalCompiler.PhaseTimings phases() {
         long parse = 0L;
         long resolve = 0L;
         long analyze = 0L;
         long generate = 0L;

         for(ModuleResult module : this.modules) {
            EcjIncrementalCompiler.PhaseTimings timings = module.median().phases();
            parse += timings.parseMs();
            resolve += timings.resolveMs();
            analyze += timings.analyzeMs();
            generate += timings.generateMs();
         }

         return new EcjIncrementalCompiler.PhaseTimings(parse, resolve, analyze, generate, 0L);
      }

      int classes() {
         int total = 0;

         for (Map<String, String> module : this.hashes.values()) {
            total += module.size();
         }

         return total;
      }

      EcjIncrementalCompiler.IoStats io() {
         EcjIncrementalCompiler.IoStats total = IoStats.NONE;

         for(ModuleResult module : this.modules) {
            total = total.plus(module.io());
         }

         return total;
      }

      Output output() {
         Output total = new Output(0, 0, 0, 0);

         for(ModuleResult module : this.modules) {
            total = total.plus(module.output());
         }

         return total;
      }

      List diagnostics() {
         List<String> all = new ArrayList();

         for(ModuleResult module : this.modules) {
            all.addAll(module.diagnostics());
         }

         return List.copyOf(all);
      }

      List slowestGroups(int limit) {
         List<GroupTiming> groups = new ArrayList();

         for(ModuleResult module : this.modules) {
            Iteration last = (Iteration)module.runs().get(module.runs().size() - 1);

            for(Map.Entry entry : last.groupNanos().entrySet()) {
               groups.add(new GroupTiming((String)entry.getKey(), (Long)entry.getValue(), (Integer)last.groupDiagnostics().getOrDefault(entry.getKey(), 0), (Integer)module.groupClasses().getOrDefault(entry.getKey(), 0)));
            }
         }

         groups.sort(Comparator.comparingLong(GroupTiming::nanos).reversed().thenComparing(GroupTiming::id));
         return groups.subList(0, Math.min(limit, groups.size()));
      }
   }

   private static final class Options {
      Path project;
      Path plan;
      Path out;
      Path ledger;
      Path indexRoot;
      Path classpathFile;
      Map<String, String> classpaths = Map.of();
      int iterations = 3;
      List<String> modes;
      boolean quiet;
      /** Skip the warm-up: measure the first compile of the process, JIT included. */
      boolean cold;

      private Options() {
         this.modes = CompilePlanBenchMain.MODES;
      }

      static Options parse(String[] args) {
         Options options = new Options();
         Path project = null;
         Path plan = null;
         Path out = null;
         Path classpaths = null;

         for(int i = 0; i < args.length; ++i) {
            switch (args[i]) {
               case "--project":
                  ++i;
                  project = Path.of(required(args, i, "--project"));
                  break;
               case "--plan":
                  ++i;
                  plan = Path.of(required(args, i, "--plan"));
                  break;
               case "--out":
                  ++i;
                  out = Path.of(required(args, i, "--out"));
                  break;
               case "--ledger":
                  ++i;
                  options.ledger = Path.of(required(args, i, "--ledger"));
                  break;
               case "--index":
                  ++i;
                  options.indexRoot = Path.of(required(args, i, "--index"));
                  break;
               case "--classpaths":
                  ++i;
                  classpaths = Path.of(required(args, i, "--classpaths"));
                  break;
               case "--iterations":
                  ++i;
                  options.iterations = Integer.parseInt(required(args, i, "--iterations"));
                  break;
               case "--modes":
                  ++i;
                  options.modes = List.of(required(args, i, "--modes").split(","));
                  break;
               case "--quiet":
                  options.quiet = true;
                  break;
               case "--cold":
                  options.cold = true;
                  break;
               case "--help":
               case "-h":
                  System.out.println(CompilePlanBenchMain.USAGE);
                  System.exit(0);
                  break;
               default:
                  throw new IllegalArgumentException("unknown argument: " + args[i]);
            }
         }

         if (project != null && plan != null && out != null && classpaths != null) {
            if (options.iterations < 1) {
               throw new IllegalArgumentException("--iterations must be at least 1");
            } else {
               List<String> modes = new ArrayList();

               for(String mode : options.modes) {
                  String trimmed = mode.trim();
                  if (!trimmed.isEmpty()) {
                     if (!CompilePlanBenchMain.MODES.contains(trimmed)) {
                        throw new IllegalArgumentException("unsupported mode '" + trimmed + "': this build measures " + String.valueOf(CompilePlanBenchMain.MODES) + ". Thread counts (parallel-t2/t4/â€¦) arrive with P3's executor");
                     }

                     modes.add(trimmed);
                  }
               }

               options.modes = List.copyOf(modes);
               options.project = project.toAbsolutePath().normalize();
               options.plan = plan.toAbsolutePath().normalize();
               options.out = out.toAbsolutePath().normalize();
               options.classpathFile = classpaths.toAbsolutePath().normalize();

               try {
                  Files.createDirectories(options.out);
                  options.classpaths = readClasspaths(options.classpathFile);
                  return options;
               } catch (IOException unreadable) {
                  throw new IllegalArgumentException("cannot read --classpaths " + String.valueOf(options.classpathFile) + ": " + unreadable.getMessage(), unreadable);
               }
            }
         } else {
            throw new IllegalArgumentException("--project, --plan, --out and --classpaths are required");
         }
      }

      private static Map readClasspaths(Path file) throws IOException {
         JsonNode root = MetadataJson.mapper().readTree(Files.readString(file, StandardCharsets.UTF_8));
         Map<String, String> classpaths = new LinkedHashMap();

         for(Map.Entry entry : root.properties()) {
            classpaths.put((String)entry.getKey(), ((JsonNode)entry.getValue()).asText(""));
         }

         return classpaths;
      }

      private static String required(String[] args, int index, String flag) {
         if (index < args.length && !args[index].startsWith("--")) {
            return args[index];
         } else {
            throw new IllegalArgumentException(flag + " needs a value");
         }
      }
   }
}