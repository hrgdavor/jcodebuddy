/**
 * The headless half of the parallel-compile planner: index a project's modules into the engine's class index,
 * so a dependency-aware compile plan can be computed from <strong>resolved type references</strong> rather
 * than from imports or file counts.
 *
 * <p>The entry point is {@link hr.hrg.jcodebuddy.compile.plan.IndexProjectMain}, driven by
 * {@code scripts/compile-plan.js}. The reusable half is
 * {@link hr.hrg.jcodebuddy.compile.plan.ProjectIndexer}: {@code index(projectRoot, modules, outRoot)} walks
 * each module's production source roots, writes the three tables under {@code <out>/index/<module>/}, and
 * reports every file it could not read.</p>
 *
 * <p>What each table is for, and why the set is three plus one:</p>
 *
 * <ul>
 *   <li>{@code classes.json} — one row per type, keyed by FQN: the declaring file, its content identity, its
 *       relations and members (DEC-029).</li>
 *   <li>{@code imports.json} — each file's import lines, so a name resolves without a second parse.</li>
 *   <li>{@code type-refs.json} — every written type name resolved against the module's own index; this is the
 *       compile-graph edge source (P1.3).</li>
 *   <li>{@code module.json} — the <em>complete</em> compilation-unit list with sizes, which is what makes a
 *       {@code package-info.java} a unit: the class index is keyed by FQN and a file that declares no type has
 *       no key.</li>
 * </ul>
 *
 * <p>This package reads Java only through {@code SourceReader} (§ R1), writes only derived output under the
 * caller's {@code --out}, and never touches the project's own {@code .jcodebuddy/index/} — a measurement run
 * must not replace the table a project's generator maintains ({@code ClassIndex.forPassAt}). It is not part of
 * the IntelliJ bundle; the compiler it plans for ({@code jcodebuddy-compile}) stays ECJ-only (§ R2).</p>
 */
package hr.hrg.jcodebuddy.compile.plan;
