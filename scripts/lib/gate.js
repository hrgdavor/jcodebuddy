/**
 * The recorded gate, as a value: the module set, the flag that keeps it honest, and how an argument list becomes a
 * Maven command line.
 *
 * It lives in its own file because three scripts need exactly this and used to spell it out separately
 * (`mvn-jdk25.cmd`, `gen.cmd`, `run-demo.cmd`), which is how a gate drifts: the follow-up notes' D-21 added
 * `clean` to one launcher and not its POSIX twin, and the "gate" quietly stopped being the gate. One definition,
 * imported by all three, is the structural fix; `GateContractTest` asserts the constants below are still what the
 * notes recorded.
 */

/**
 * The module set the `hipster-entity` shortcut expands to. A Maven profile cannot narrow a reactor, so
 * `-pl` is the mechanism.
 *
 * `jcodebuddy-core` is named rather than left to arrive transitively through `hipster-entity-tooling`'s
 * dependency on it. It would be built either way, but a module reached only as a dependency is one whose
 * tests nobody chose to run — and this module is the engine every consumer reads. Being in the gate is a
 * decision, so it is written down.
 *
 * `jcodebuddy-generated` is named for the same reason, and it is the sharpest case of it: it holds the
 * generated-code vocabulary and its parser (DEC-035), the one thing in this reactor that a tool outside the
 * reactor reads without wanting anything else. Step 3.0l made it a leaf so that stays true; the gate keeps
 * its tests running now that it is no longer a package inside a module that is already in the set.
 *
 * **Step 3.0k added the migrated consumers, and the test for whether a module belongs here is whether it holds
 * part of the engine's contract:**
 *
 * - `jcodebuddy-meta` owns the provider contract every metadata client reads
 *   (`MetadataProvider`/`CacheEntry`), and since 3.0j its `parse` default is the engine-backed one — a change
 *   that breaks the engine's parse or the provider's shape must fail here rather than in a consumer's build.
 * - `jcodebuddy-meta-mcp` is the MCP tool surface over that provider, which is what a client actually calls.
 * - `jcodebuddy-ipc` owns the live-tool socket contract (DEC-053): the `.jcodebuddy/ipc/` convention, the
 *   descriptor a host discovers, and the newline-delimited JSON-RPC framing. A change to that framing or to a
 *   descriptor field is a change every endpoint and every proxy has to follow, so its round-trip tests belong to
 *   the gate rather than to whichever consumer notices first.
 * - `devrig` is the dev-time pass, and since 3.0j it is the first caller of the per-file cache
 *   (DEC-041) — the module where "a warm rebuild parses nothing" stops being an engine-level claim.
 * - `hipster-ioc-api` and `hipster-ioc-tooling` are the generator's API and its model-driven implementation
 *   (step 3.0e part two): the generator parses nothing now, so the tooling's tests are the ones that notice if
 *   the model stops answering what it used to. **`hipster-ioc-api` has no test classes** and is here for its
 *   build: it is the API the generated source implements against.
 * - `hipster-ioc-test` has no test classes either, and is in the set for its **compile**: it is where generated
 *   context source lands, so a generator change that emits something that does not compile fails here. Two
 *   modules in for their compile is a deliberate price, not an oversight — a module that only builds still fails
 *   the gate when the code it holds stops compiling.
 * - `fs-meta` is **not** in this set (2026-10-23): the project moved to its own repository,
 *   https://github.com/hrgdavor/fs-meta, and is consumed the way `wyhash` is — an artifact, or a checkout — so
 *   this gate no longer builds it. Its own gate runs the same contract and publishes it.
 * - `wyhash` is **not** in this set, and that is a decision rather than an omission (DEC-050): the hash every
 *   table here is written with has its own repository and is consumed as the artifact `hr.hrg:wyhash`. A change
 *   to its values is caught by that project's own `bun check-ports.mjs`, which re-runs the generator and holds
 *   all three ports to the same generated vectors — a stronger check than a member of this gate would be.
 *
 * **The cost, stated rather than implied:** a larger gate is a slower gate. These were chosen because a change
 * that breaks them is a change to the engine's contract, not because they compile — the webview, watch,
 * the `merge-syntax/java` add-on and arena families stay out for exactly that reason, and so do the two `jcodebuddy-builder*`
 * codegen modules that step 3.0n renamed into the family: a JCodeBuddy name is not the test, holding the engine's
 * contract is.
 */
export const GATE_MODULES = [
  'jcodebuddy-core',
  'jcodebuddy-generated',
  'jcodebuddy-watch',
  'jcodebuddy-ipc',
  'jcodebuddy-compile',
  'jcodebuddy-compile-plan',
  'jcodebuddy-meta',
  'jcodebuddy-meta-mcp',
  'jcodebuddy-generator-core',
  'hipster-entity-api',
  'hipster-entity-core',
  'hipster-entity-tooling',
  'hipster-sql-tooling',
  'hipster-entity-jackson',
  'hipster-entity-test',
  'hipster-entity-example',
  'hipster-ioc-api',
  'hipster-ioc-tooling',
  'hipster-ioc-test',
  'devrig',
].join(',');

/**
 * F-47's other half: `clean` removes yesterday's class files, and this stops the compiler plugin from deciding
 * *within* one run that a module's sources are up to date. A gate that can be satisfied by a previous revision's
 * classes is worth less than the seconds it costs.
 */
export const INCREMENTAL_OFF = '-Dmaven.compiler.useIncrementalCompilation=false';

/**
 * **The gate does NOT disable the build cache** (`.mvn/extensions.xml`), and that is a decision rather than an
 * omission — the maintainer's, on 2026-10-03: the cache checksums a module together with all of its dependencies
 * and invalidates the whole module when anything in that closure changes, so a hit means "these exact inputs were
 * already built and tested", which is evidence rather than a shortcut. Disabling it "just in case" throws away
 * what makes the build fast for no gain.
 *
 * What the gate *does* owe is that its inputs are complete, and that is a separate question with its own home: the
 * final plan step (9.7) examines what the cache can and cannot see, and `.mvn/maven-build-cache-config.xml` carries
 * the inputs added on assumption until then.
 */
export const BUILD_CACHE_NOTE =
  'the build cache stays ON for the gate (see .mvn/maven-build-cache-config.xml)';

/**
 * The `-pl` selector list for a module-name list.
 *
 * The modules moved into group folders (`hipster-entity/hipster-entity-api`, `jcodebuddy/jcodebuddy-core`),
 * so a bare directory name no longer resolves from the root. `-pl` accepts `[groupId]:artifactId`, which is
 * location-independent — and it keeps `GATE_MODULES` the recorded list of *names* that `GateContractTest`
 * asserts, rather than turning a list of modules into a list of paths that every move invalidates.
 */
export function moduleSelectors(modules) {
  return modules.split(',').map((name) => `:${name}`).join(',');
}

/**
 * The recorded default goal list: the gate is `clean package`, and `clean` is not optional.
 *
 * `package` rather than `test` is a quiet correction with a loud reason, learned the hard way once the build cache
 * was in use: the cache key does **not** include the goal list, so an entry saved by a `clean test` run (which
 * produces no JAR) can answer a later build that needs one — and the dependent module then fails to compile against
 * a sibling that is present and class-less (`cannot find symbol: HipsterContext` while the module exists on disk).
 * `package` runs the tests exactly as `test` does and leaves a JAR behind, so every entry and every consumer agree
 * on what a built module is. `GateContractTest` asserts this list.
 */
export const DEFAULT_GOALS = ['clean', 'package'];

/** A `-D` token with no `=` means a shell split a property before the script saw it. */
export function splitProperty(args) {
  return args.find((arg) => arg.startsWith('-D') && !arg.includes('='));
}

/** The message that refusal prints, kept next to the rule so the two cannot disagree. */
export function splitPropertyAdvice(script, fragment) {
  return [
    `[${script}] ERROR: '${fragment}' is a -D token with no value: a shell split the property`,
    `[${script}]   before this script saw it. Quote it at the call site, and give boolean properties a value:`,
    `[${script}]     bun scripts/mvn-jdk25.js hipster-entity test "-Dtest=SomeTest"`,
    `[${script}]     bun scripts/mvn-jdk25.js hipster-entity package "-DskipTests=true"`,
    `[${script}]   Refusing to run rather than silently building the whole reactor.`,
  ].join('\n');
}

/**
 * Turns a script's arguments into a Maven argument list.
 *
 * @param {string[]} argv the arguments after the script name
 * @param {object} [options] `modules` overrides the set; `defaultGoals` overrides `clean test`
 * @returns {{args: string[], shortcut: boolean, error: string|null}}
 */
export function buildGateArgs(argv, options = {}) {
  const modules = options.modules ?? GATE_MODULES;
  const defaultGoals = options.defaultGoals ?? DEFAULT_GOALS;

  const shortcut = argv.length === 0 || argv[0] === 'hipster-entity';
  if (!shortcut) {
    // Free-form: the caller's own arguments, with the JDK pinned and the incremental path disabled. The build
    // cache is left on — see BUILD_CACHE_NOTE.
    const bad = splitProperty(argv);
    return bad
      ? { args: [], shortcut, error: bad }
      : { args: [INCREMENTAL_OFF, ...argv], shortcut, error: null };
  }

  const rest = argv[0] === 'hipster-entity' ? argv.slice(1) : argv;
  const bad = splitProperty(rest);
  if (bad) {
    return { args: [], shortcut, error: bad };
  }
  const goals = rest.length === 0 ? defaultGoals : rest;
  return {
    args: ['-o', '-pl', moduleSelectors(modules), '-am', INCREMENTAL_OFF, ...goals],
    shortcut,
    error: null,
  };
}
