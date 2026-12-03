/**
 * Patch 0002 — a parse-only dependency scan of a source set.
 *
 * <p>Patch 0001 added {@code parse(...)}, which calls {@code beginToCompile} and therefore also builds type
 * bindings: useful, but not what a layered build needs first, because it pays resolve. This patch adds
 * <strong>{@code parseOnly(...)}</strong>, which runs ECJ's parser and nothing else, walks the returned declarations
 * for the type names they mention, and throws the declarations away. That gives a clean build its dependency order
 * for the price of one parse, with no second read of the sources and no resolution.</p>
 */
export const description = 'Compiler.parseOnly — parse and collect type names, without resolving'

const COMPILER = 'org/eclipse/jdt/internal/compiler/Compiler.java'
const MARKER = 'org/eclipse/jdt/internal/compiler/CustomBuild.java'

export function apply(files) {
  files.replace(MARKER, `    private CustomBuild() {
    }`,
    `    private CustomBuild() {
    }

    /** Collects every type name and import a compilation unit mentions. */
    static java.util.Set<String> namesOf(org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration unit) {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        if (unit == null) {
            return names;
        }
        DependencyVisitor visitor = new DependencyVisitor(names);
        try {
            unit.traverse(visitor, unit.scope);
        } catch (RuntimeException partial) {
            // A unit the parser recovered around still contributes the names it managed to walk.
        }
        return names;
    }

    private static final class DependencyVisitor extends org.eclipse.jdt.internal.compiler.ASTVisitor {
        private final java.util.Set<String> names;

        DependencyVisitor(java.util.Set<String> names) {
            super();
            this.names = names;
        }

        private void add(org.eclipse.jdt.internal.compiler.ast.TypeReference reference) {
            char[][] compound = reference == null ? null : reference.getTypeName();
            if (compound == null || compound.length == 0) {
                return;
            }
            StringBuilder name = new StringBuilder();
            for (char[] part : compound) {
                name.append(name.length() == 0 ? "" : ".").append(part);
            }
            if (name.length() > 0) {
                this.names.add(name.toString());
            }
        }

        private void add(org.eclipse.jdt.internal.compiler.ast.ImportReference reference) {
            if (reference == null || reference.tokens == null || reference.tokens.length == 0) {
                return;
            }
            StringBuilder name = new StringBuilder();
            for (char[] token : reference.tokens) {
                name.append(name.length() == 0 ? "" : ".").append(token);
            }
            if (name.length() > 0) {
                this.names.add(name.toString());
            }
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ImportReference reference,
                org.eclipse.jdt.internal.compiler.lookup.CompilationUnitScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.SingleTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.BlockScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.SingleTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.ClassScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.BlockScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.QualifiedTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.ClassScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.BlockScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ArrayTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.ClassScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.BlockScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ArrayQualifiedTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.ClassScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.BlockScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ParameterizedSingleTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.ClassScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.BlockScope scope) {
            add(reference);
        }

        @Override
        public void endVisit(org.eclipse.jdt.internal.compiler.ast.ParameterizedQualifiedTypeReference reference,
                org.eclipse.jdt.internal.compiler.lookup.ClassScope scope) {
            add(reference);
        }
    }`)

  files.insertBefore(COMPILER, `	public CompilationUnitDeclaration[] parse(ICompilationUnit[] sourceUnits) {`,
    `	/**
	 * Parses the supplied units and returns, per file name, the type names and imports its syntax tree mentions.
	 *
	 * <p>Nothing is resolved and no binding is built: each unit is parsed, walked and discarded, so the cost is one
	 * parse of the sources and the walk. A layered build uses this to compute its order from the sources it is
	 * about to compile anyway, without reading any of them twice and without trusting cached state.</p>
	 *
	 * @param sourceUnits the units to scan
	 * @return file name to the type names that file mentions
	 */
	public java.util.Map<String, java.util.Set<String>> parseOnly(ICompilationUnit[] sourceUnits) {
		this.stats.startTime = System.currentTimeMillis();
		java.util.Map<String, java.util.Set<String>> dependencies = new java.util.LinkedHashMap<>();
		for (int i = 0; i < sourceUnits.length; i++) {
			ICompilationUnit sourceUnit = sourceUnits[i];
			if (sourceUnit == null) {
				continue;
			}
			CompilationResult result = new CompilationResult(sourceUnit, i, sourceUnits.length,
					this.options.maxProblemsPerUnit);
			try {
				CompilationUnitDeclaration parsed = this.parser.parse(sourceUnit, result);
				dependencies.put(String.valueOf(sourceUnit.getFileName()), CustomBuild.namesOf(parsed));
				if (parsed != null) {
					parsed.cleanUp();
				}
			} catch (RuntimeException unparsable) {
				dependencies.put(String.valueOf(sourceUnit.getFileName()), java.util.Set.of());
			}
		}
		return dependencies;
	}

`)
}
