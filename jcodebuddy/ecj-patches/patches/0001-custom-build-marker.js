/**
 * Patch 0001 — a marker for the custom build and a parse-only entry point on the compiler.
 *
 * <p>The marker lets a client detect at runtime whether it is running against the patched compiler, without a
 * compile-time dependency on it (see {@code CustomEcj} in {@code jcodebuddy-compile}).</p>
 *
 * <p>The parse-only entry point is the first half of the layered-build API: a driver wants to parse every unit once,
 * derive the file dependency graph from the syntax trees (which is exactly what the patched
 * {@code CompilationUnitDeclaration[]} allows without a second read of the sources), and only then compile the units
 * in dependency order. The second half — compiling a subset of already parsed units — is patch 0002, because it has
 * to reproduce {@code beginToCompile}'s environment set-up and is not safe to bolt on.</p>
 */
export const description = 'custom-build marker + Compiler.parse (parse only, ASTs retained)'

const COMPILER = 'org/eclipse/jdt/internal/compiler/Compiler.java'
const MARKER = 'org/eclipse/jdt/internal/compiler/CustomBuild.java'

export function apply(files) {
  files.write(MARKER, `// SPDX-License-Identifier: EPL-2.0
// Copyright (c) 2026 Davor Hrg
package org.eclipse.jdt.internal.compiler;

/**
 * Marker of the JCodeBuddy ECJ patch set.
 *
 * <p>A client that runs against this build can detect it with {@code Class.forName} and use the extra entry points;
 * against an unpatched release the same client must fall back to the public API. {@link #PATCH_SET} names the patch
 * set so the client can refuse a build it does not know.</p>
 */
public final class CustomBuild {

    /** The patch-set generation, bumped whenever an entry point changes shape. */
    public static final String PATCH_SET = "1";

    /** The ECJ release this build started from. */
    public static final String BASE_VERSION = "3.46.100";

    private CustomBuild() {
    }
}
`)

  files.insertBefore(COMPILER, `	public void compile(ICompilationUnit[] sourceUnits) {\n\t\tcompile(sourceUnits, false);\n\t}\n`,
    `
	/**
	 * Parses the supplied units and returns their declarations without resolving or generating anything.
	 *
	 * <p>Every unit is parsed exactly once, and the returned declarations are the ones
	 * {@code beginToCompile} produced, so a driver can inspect their syntax trees — a dependency graph, a type row —
	 * and then choose the order in which the work proceeds, without reading the sources a second time.</p>
	 *
	 * <p>The returned units are valid only until this compiler is reset or compiled again.</p>
	 *
	 * @param sourceUnits the units to parse
	 * @return the parsed declarations, in the order they were recorded
	 */
	public CompilationUnitDeclaration[] parse(ICompilationUnit[] sourceUnits) {
		this.stats.startTime = System.currentTimeMillis();
		beginToCompile(sourceUnits);
		return java.util.Arrays.copyOf(this.unitsToProcess, this.totalUnits);
	}
`)
}
