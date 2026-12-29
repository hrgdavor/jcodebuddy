// {@link com.codebuddy.merge.MethodRenameConflictResolver} Resolves method rename conflicts.
// {enabled:true, blockMarker: "implicit"}
package com.codebuddy.merge;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves conflicts where the same method was renamed differently on each
 * branch.
 *
 * <p>The method-level twin of {@link RenameConflictResolver}, and it argues the
 * same way: a rename is a choice, not a fact, so this resolver never applies
 * one silently. It identifies the competing names through {@link DeclarationScanner} —
 * the same declaration view every other method-shaped detector reads, so the two
 * cannot disagree about what is declared — offers both as fix paths, and records
 * the reviewer's pick as a <em>sticky decision</em> so the same rename is applied
 * automatically on the next base-branch update. The replay rides the machinery
 * {@code MergeConflictResolver} already has: the resolution is sticky and
 * replayable, and {@link ConflictSignature} keys it by type, so a recorded pick
 * comes back on a later update without this class knowing anything about it.
 *
 * <h2>The pattern is conservative, like the variable one</h2>
 *
 * <p>A method counts as renamed only when <em>all</em> of these hold, and each is
 * a way the shape could be something other than a rename:
 *
 * <ul>
 *   <li>the base side declares the method, and <b>neither branch does any
 *       more</b> — a side that still declares the base signature did not rename
 *       it, and a one-sided rename is an ordinary merge, not a conflict;</li>
 *   <li>each branch declares <b>exactly one</b> method with the base parameter
 *       list under a different name — two candidates is an ambiguity, and an
 *       ambiguity is a human's;</li>
 *   <li>the new names are not members the base already declared — a name the
 *       base had under the same signature was not created by this rename;</li>
 *   <li>the two branches' new names <b>differ</b> — both sides renaming to the
 *       same name is agreement, not a conflict;</li>
 *   <li>the file holds <b>at most one</b> such rename — two methods renamed
 *       differently on both sides is two decisions, and this conflict carries
 *       one. The shape stays in the structural residual rather than guessing
 *       which decision it is.</li>
 * </ul>
 *
 * <p>An overload addition — the same name under different parameter lists — is
 * {@link ConflictType#OVERLOAD_ADD}'s shape, never this one: the parameter
 * list is the line between them, which is why a candidate must match the base
 * list exactly.
 */
public final class MethodRenameConflictResolver extends AbstractConflictResolver {

    /**
     * One recognised rename: the base method and the two competing names.
     *
     * @param baseName    the method's name on the base side
     * @param parameters  the normalised parameter list, identical on all three sides
     * @param branch1Name the name branch 1 renamed it to
     * @param branch2Name the name branch 2 renamed it to
     */
    record MethodRename(String baseName, String parameters, String branch1Name, String branch2Name) {

        String baseSignature() {
            return baseName + "(" + parameters + ")";
        }

        String branch1Signature() {
            return branch1Name + "(" + parameters + ")";
        }

        String branch2Signature() {
            return branch2Name + "(" + parameters + ")";
        }
    }

    @Override
    public ConflictType supportedType() {
        return ConflictType.METHOD_RENAME;
    }

    /**
     * {@link AnalysisLevel#TEXT_LOCAL}: the declarations of the hunk, read by
     * pattern through {@link DeclarationScanner}. The names are the whole of
     * what this conflict is about.
     */
    @Override
    public AnalysisLevel maxAnalysisLevel() {
        return AnalysisLevel.TEXT_LOCAL;
    }

    /**
     * A rename is a user intent, so the answer must be reusable next time —
     * exactly as the variable case argues.
     */
    @Override
    protected boolean stickyByDefault() {
        return true;
    }

    @Override
    protected ConflictResolution doResolve(Conflict conflict) {
        Optional<MethodRename> rename = renamedMethod(conflict.getBaseCode(),
            conflict.getBranch1Code(), conflict.getBranch2Code());
        if (rename.isEmpty()) {
            return null;
        }
        MethodRename shape = rename.get();

        return reviewResolution(conflict, ConflictResolution.ResolutionStrategy.MERGE_SAFE)
            .resolvedCode(conflict.getBranch1Code())
            .explanation("Both branches renamed the same method: '"
                + shape.branch1Signature() + "' (branch 1) vs '"
                + shape.branch2Signature() + "' (branch 2)"
                + "; base was '" + shape.baseSignature() + "'"
                + ". One name must win for the codebase to stay consistent.")
            .alternativePaths(describeOptions(conflict))
            .build();
    }

    @Override
    protected List<FixPath> describeOptions(Conflict conflict) {
        Optional<MethodRename> rename = renamedMethod(conflict.getBaseCode(),
            conflict.getBranch1Code(), conflict.getBranch2Code());
        if (rename.isEmpty()) {
            // Not this shape: the base class appends the manual escape hatch,
            // which is the honest answer for a conflict whose names are unknown.
            return List.of();
        }
        MethodRename shape = rename.get();

        String keepBranch1 = "Rename to '" + shape.branch1Signature() + "' everywhere";
        String keepBranch2 = "Rename to '" + shape.branch2Signature() + "' everywhere";
        String keepBase = "Keep the base method '" + shape.baseSignature() + "'";

        // Detection only produces this conflict when both sides renamed, so
        // there is no base-compatible side to minimise the diff against; the
        // recommendation is branch 1's name, for determinism.
        FixPath.Builder primary = newFixPath(conflict)
            .description("Adopt one method name for both branches")
            .options(keepBranch1, keepBranch2, keepBase)
            .recommended(keepBranch1)
            .justification("A rename conflict is resolved by picking a single spelling; "
                + "the choice is recorded and replayed on later updates.")
            .impact("Renames every reference at the merge site; callers outside the "
                + "hunk must already use the chosen name or be updated.");

        return List.of(
            primary.build(),
            newFixPath(conflict)
                .description("Make the rename decision sticky")
                .options("Remember my choice for this method", "Ask me again next time")
                .justification("Recording the decision removes the same conflict from "
                    + "every future base-branch update on this branch.")
                .impact("Later merges apply the recorded rename without prompting.")
                .build()
        );
    }

    /**
     * The one unambiguous method rename shared by the three sides, if any —
     * empty when no side renamed, when a side still declares the base
     * signature, when a side holds two candidates, when both branches agree on
     * a name, or when the file holds more than one rename.
     *
     * <p>Package-private and static because detection ({@code
     * ConflictDetectionService}) asks the same question the resolver asks: the
     * two must not be able to disagree about what counts as a rename, the way
     * every consumer of {@link DeclarationScanner} agrees about what is
     * declared.
     */
    static Optional<MethodRename> renamedMethod(String baseCode, String branch1Code, String branch2Code) {
        List<DeclarationScanner.MethodDeclaration> baseDecls =
            DeclarationScanner.declarationsIn(baseCode);
        List<DeclarationScanner.MethodDeclaration> decls1 =
            DeclarationScanner.declarationsIn(branch1Code);
        List<DeclarationScanner.MethodDeclaration> decls2 =
            DeclarationScanner.declarationsIn(branch2Code);

        Set<String> baseSignatures = new LinkedHashSet<>();
        for (DeclarationScanner.MethodDeclaration declaration : baseDecls) {
            baseSignatures.add(declaration.signature());
        }

        List<MethodRename> found = new ArrayList<>();
        for (DeclarationScanner.MethodDeclaration baseDecl : baseDecls) {
            // A side that still declares the base signature did not rename it.
            if (declaresSignature(decls1, baseDecl.signature())
                || declaresSignature(decls2, baseDecl.signature())) {
                continue;
            }
            List<DeclarationScanner.MethodDeclaration> candidates1 =
                candidatesUnderDifferentName(decls1, baseDecl, baseSignatures);
            List<DeclarationScanner.MethodDeclaration> candidates2 =
                candidatesUnderDifferentName(decls2, baseDecl, baseSignatures);
            if (candidates1.size() != 1 || candidates2.size() != 1) {
                continue;
            }
            MethodRename rename = new MethodRename(
                baseDecl.name(), baseDecl.parameters(),
                candidates1.get(0).name(), candidates2.get(0).name());
            if (rename.branch1Name().equals(rename.branch2Name())) {
                continue; // agreement, not a conflict
            }
            found.add(rename);
        }
        // More than one rename is more than one decision; this conflict
        // carries one, and the shape stays in the structural residual.
        return found.size() == 1 ? Optional.of(found.get(0)) : Optional.empty();
    }

    private static boolean declaresSignature(List<DeclarationScanner.MethodDeclaration> declarations,
                                             String signature) {
        for (DeclarationScanner.MethodDeclaration declaration : declarations) {
            if (declaration.signature().equals(signature)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The declarations of one side that carry the base parameter list under a
     * different name, excluding names the base already declared — those were
     * not created by this rename.
     */
    private static List<DeclarationScanner.MethodDeclaration> candidatesUnderDifferentName(
            List<DeclarationScanner.MethodDeclaration> declarations,
            DeclarationScanner.MethodDeclaration baseDecl,
            Set<String> baseSignatures) {
        List<DeclarationScanner.MethodDeclaration> candidates = new ArrayList<>();
        for (DeclarationScanner.MethodDeclaration declaration : declarations) {
            if (declaration.parameters().equals(baseDecl.parameters())
                && !declaration.name().equals(baseDecl.name())
                && !baseSignatures.contains(declaration.signature())) {
                candidates.add(declaration);
            }
        }
        return candidates;
    }
}