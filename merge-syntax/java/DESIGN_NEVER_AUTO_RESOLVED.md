# Why structural, API and three-way body conflicts are never auto-resolved

This is a **design constraint, not a backlog item**. It is the boundary that makes
the rest of the module trustworthy, so it is written down explicitly and enforced
by tests rather than left to reviewer vigilance.

Referenced from [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md) and
[`IMPROVEMENT_PROPOSAL.md`](IMPROVEMENT_PROPOSAL.md) §6. If a future change wants
to cross this line, it must first argue with this document.

---

## 1. The three excluded cases

| Case                   | Conflict types                      | What the module does today                                                             |
| ---------------------- | ----------------------------------- | -------------------------------------------------------------------------------------- |
| Structural change      | `STRUCTURAL_CHANGE`                 | Always `MANUAL`; summarises what each side does that the other does not                |
| Public contract change | `API_INCOMPATIBILITY`               | Always `MANUAL`; names exactly which contract element moved                            |
| Overlapping body edits | `METHOD_BODY_CHANGE` (overlap only) | Combines **disjoint** edits for `REVIEW`; overlapping edits are reported, never merged |

---

## 2. The governing asymmetry

The module's whole value rests on classifying a conflict by the *kind of change*
it is, and treating two kinds oppositely:

**Additive change** — both sides add, neither removes or replaces. Import lists,
comment blocks, constant sets, distinct overloads. The union is a function of the
two inputs; there is no judgement to make. If the tool is wrong here, it is wrong
in a way that a compiler catches immediately.

**Substitutive change** — a side removes or replaces something the other side
also touched. One of two competing intentions must be discarded, or a third
created that neither author wrote. The correct answer depends on intent that
exists only in a person's head.

Structural, API and overlapping-body conflicts are all substitutive. Automatic
resolution of a substitutive conflict does not *merge*: it **discards one author's
work and reports success**. That is categorically worse than refusing, because
the refusal is visible and the discard is not.

The tool's promise is narrow and testable: *additive changes are resolved;
everything else is explained.* A tool that crosses this line cannot be trusted on
the cases it gets right, because the caller can no longer predict which those are.

---

## 3. Why "structural" cannot be inferred syntactically

The difference between "both branches changed the method" and "both branches
replaced the method" is not visible in text.

```java
// base
void process() { validate(); }

// branch 1: extended            // branch 2: replaced
void process() {                 void process() {
    validate();                      check();
    audit();                     }
}
```

Both sides touched the same member. A line-level diff cannot distinguish
*extended* from *replaced* without understanding that `validate()` and `check()`
are not the same call. Treating this as additive would produce
`validate(); audit(); check();` — code that no author wrote, that may not compile,
and that if it compiles, does something none of the three versions did.

A concrete instance of the same trap: if branch 1 renames a private helper and
branch 2 adds a call to the old name, the union produces a call to a method that
no longer exists. Structurally the change looks additive — nothing was removed
*textually* — but semantically branch 1 removed a symbol branch 2 depends on.
Detecting this requires resolved symbols across both trees, which is precisely
the capability the module does not have today.

**The honest position:** without resolved symbols we cannot tell these apart, so
we refuse all of them. Refusing the safe ones costs a reviewer a few minutes.
Accepting the unsafe ones costs a silent regression.

---

## 4. Why "public contract" cannot be inferred from the repository

`API_INCOMPATIBILITY` is different in kind from every other type: **the callers are
not in the merge.**

```java
// base
public void process() throws IOException { }

// branch 1                    // branch 2
public void process() { }      public long process() { return 0L; }
```

Branch 1 drops a checked exception; branch 2 changes the return type. Both are
source-compatible with their own branch and both may be perfectly reasonable.
Their effect is on code *outside* the conflict:

- Callers in other modules that catch `IOException` from `process()` stop
  compiling — at least that one is loud.
- Callers that relied on the `void` return and are updated mechanically by an
  IDE refactor may silently change behaviour.
- Reflection, service loaders, serialization frameworks, and published API
  surface have consumers the static analysis cannot enumerate at all.

None of this is visible to a tool that sees one repository, and much of it is not
visible even to one that sees all of it. A merge tool cannot be the arbiter of an
API compatibility decision, because the information required to make the decision
is not in its input.

There is also a process argument. A breaking contract change is normally a
*deliberate* act with a deprecation cycle: keep the old signature, add the new
one, migrate callers, remove the old one later. An auto-resolver that picks a
winner silently collapses that cycle into a single commit, destroying the
migration path for every consumer.

---

## 5. Why three-way body merges cannot be made safe

This is the case most likely to tempt a "just do it" implementation, so it needs
the most careful argument.

### 5.1 Two correct edits do not compose

Both branches made a change that is correct **in isolation**. Combining them can
produce code that is incorrect.

```java
// base
int read(Reader r) {
    return r.read();
}

// branch 1: handle the null case       // branch 2: handle the close case
int read(Reader r) {                    int read(Reader r) {
    if (r == null) {                        int value = r.read();
        return -1;                          r.close();
    }                                       return value;
    return r.read();                    }
}
```

A text-level union of these two edits can produce a method that returns `-1`
before closing anything, drops the `close()`, or closes a reader it never used.
Each branch's intent is defensible; the combination is not a function of the two
intents. The result may compile and may even pass the tests that exist, because
the bug appears only in the interaction — exactly the situation that tests are
worst at catching.

### 5.2 "Disjoint statements" is not a semantic guarantee

The module currently combines body edits when the two sets of changed statements
are disjoint, and reports the result as `REVIEW`, not `AUTO`. That is the right
level of confidence, and it is deliberately not an auto-apply:

- Disjoint changed lines can still interact through shared local variables,
  ordering, control flow, or side effects.
- A branch may have moved code rather than edited it, which looks like a deletion
  plus an addition and defeats line-level disjointness.
- The two edits may each assume the *other's* change has not happened.

The confidence the tool has here is *syntactic* ("these statements do not
textually overlap"), which is strictly weaker than *semantic* ("these changes
cannot affect each other"). Reporting that as `REVIEW` is honest; reporting it as
`AUTO` would be overclaiming.

### 5.3 The failure mode is invisible and attributable to the tool

This is the decisive argument. When the module gets an additive resolution wrong,
the result is a compile error on the next build — loud, immediate, cheap, and
obviously the tool's fault.

When a body merge is wrong, the result is behaviour that no author intended. It
compiles. It may pass CI. It surfaces as a production incident weeks later, and
the merge tool's contribution is buried in history. The module would be trading a
visible inconvenience for an invisible liability.

---

## 6. Why tests and verification do not rescue this

A natural objection: "verify the resolution compiles, then apply it." That helps,
and WS3 adds exactly that gate — but it does not change the conclusion:

- Compilation proves *well-formedness*, not *intent*. Every dangerous example in
  §5 compiles.
- Test suites encode the cases their authors thought of. The failure modes above
  live in the interactions authors did not think of.
- A verifier can downgrade a resolution, which is useful, but it cannot upgrade
  an auto-resolution into a safe one. Verification is a floor, not a proof.

So the verification gate makes the automatic cases safer. It does not make the
excluded cases automatic.

---

## 7. How the constraint is enforced

Not by convention — by construction:

| Mechanism                                                                                  | Effect                                                                     |
| ------------------------------------------------------------------------------------------ | -------------------------------------------------------------------------- |
| `ConflictType.STRUCTURAL_CHANGE` and `API_INCOMPATIBILITY` declare `Handling.MANUAL`       | The type's policy, not a per-resolver choice                               |
| `AbstractResolverTest.kindAgreesWithStrategy`                                              | A `MANUAL` strategy producing anything but a `MANUAL` kind fails the suite |
| `StructuralChangeConflictResolver` / `ApiIncompatibilityConflictResolver` return `null` from `doResolve` unconditionally | They cannot resolve even by accident         |
| `AbstractConflictResolver.resolve` converts `null` and exceptions into the manual fallback | A future resolver cannot fail *into* an auto-resolution                    |
| `ConflictResolversTest.everyConflictTypeIsHandled`                                         | A new type must declare a policy; it cannot be left unclassified           |
| `AbstractResolverTest.resolutionCarriesFixPathsWhenNotAuto`                                | A refusal must still be actionable                                         |
| `ResolverExtensionTest`                                                                    | The worked example is an *additive-only* body resolver that declines every removal, demonstrating the boundary in executable form |

The last row matters most: the extension pattern's own worked example encodes this
rule. A contributor copying it inherits the conservative behaviour rather than
having to rediscover why it is necessary.

---

## 8. What we do instead

Refusing to automate is not refusing to help. For these three cases the module's
job is to make the human decision **fast and well-informed**:

- **Name what moved.** `ApiIncompatibilityConflictResolver` reports the exact
  contract elements that differ — visibility, modifiers, return type, parameters,
  declared exceptions — relative to base, instead of a generic "conflict".
- **Quantify the loss.** `StructuralChangeConflictResolver` reports how many lines
  are unique to each side, so a reviewer can see the cost of either choice before
  making it.
- **Warn about blast radius.** The API fix paths state explicitly that callers
  outside the merge may break and must be searched for, and offer the
  compatibility-bridge option rather than a binary winner.
- **Never write anything.** These resolutions carry
  `ConflictResolution.MANUAL_MARKER` as their resolved code, so no caller can
  apply one by mistake, and `isReplayable()` is false, so a one-off decision can
  never become silent policy on the next update.

---

## 9. If the boundary is ever revisited

The constraint is about *insufficient information*, not about automation being
wrong in principle. So the test for revisiting it is not "is the analysis better?"
but:

1. Does the analysis have **resolved symbols on both sides** plus the call sites
   affected by the change?
2. Can it distinguish additive from substitutive changes on **every** case, with
   evidence rather than heuristics?
3. Is the failure mode **loud** when it is wrong?

Only if all three hold may a case move. And even then, the first step is not
`AUTO` — it is a better-informed `REVIEW` with the reasoning shown. Promotion to
`AUTO` should require evidence from real merges, because the cost of the two error
directions is not symmetric:

- Refusing a resolvable conflict costs **reviewer minutes**.
- Resolving an unresolvable one costs **a silent behavioural regression**.

Until that evidence exists, the answer is no, and this document is why.

---

## 2026-12-28 revisit: sibling statement additions (`STATEMENT_ADD`) now auto-resolve with base evidence

The module owner's directive, on the real shape that asked for it (sample-repo's
`DispatchModule.handlerTable`, two `conf.add` lines inserted at one spot in a default-style
block): "this type of conflict must be resolvable structurally without compiler." This section
records what was decided, what evidence the decision rests on, and what it still cannot prove —
the § 9 test is NOT fully satisfied, and the crossing is deliberate and bounded, not an oversight.

### What the shape rests on — both halves compiler-free

1. **Parse-only structural independence** (OpenRewrite's parser, no classpath, no javac): every
   added line must be exactly one complete statement — a fragment (annotation, signature, brace,
   keyword, comment) declines; the two sides must introduce no shared name, and neither side may
   read a name the other introduces (which is what would make the union's order observable); a
   shared call name AND a shared string literal declines — § 5.2's own
   `conf.add("k", a)` against `conf.add("k", b)`.
   The union itself is also proven safe to emit: it is one linear block, so a top-level return on
   branch 1 makes branch 2's remainder unreachable (declined — the measured case was two VERSIONS
   of one return in the generated Dagger code, not two sibling returns), and the same assignment
   target on both sides is one assignment in two versions (declined — the union would run it twice
   and the second's arguments would silently win).
2. **Base membership, decided by git**: the merge base's file (the index's stage-1 entry mid-merge,
   or the merge style's base section) answers "did this line already exist" — which is exactly the
   one thing disjoint lines cannot prove (§ 5.2's moved-code case). An "added" line the base file
   already carried declines: the union would resurrect a removal.

### The tiering, and why the no-evidence case is still REVIEW

With base evidence and no resurrected line, the proven union is `AUTO` and applied. With **no**
base evidence at all, the same proven union stays a `REVIEW` suggestion: the parse-only proof
covers the lines, not their history, and the tool does not guess a history it cannot read. § 9's
"first step across the line is a better-informed REVIEW" is honoured where the evidence is thin.

### What the proof still cannot prove

- **Type-level interaction.** Two statements can touch one resolved type without sharing a simple
  name — an overload picked by argument types, a receiver whose method behaves differently per
  argument. Proving that apart needs a compiler; this shape is decided without one. § 5.2's
  semantic argument stands at this level; the crossing is bounded by the independence checks and
  the base evidence, and the residual is recorded here rather than hidden.
- **Receiver order is the accepted assumption.** The same call on the same receiver in both sides
  is not declined — "most of the time order is not important" is the ask's own measured judgement,
  and the union renders branch 1's first deterministically.
- **Different chains, same storage.** `foo = a();` against `this.foo = b();` — the parser reads two
  identifier chains, the compiler knows one storage. Not declined; the residual is recorded here
  rather than papered over with a heuristic that would guess which chains meet.
- **§ 9's tests, honestly:** (1) no resolved symbols and no call-site analysis — the evidence is
  names and literals, not types; (2) additive-vs-substitutive is decided with evidence, not
  heuristics — base membership is git's own fact; (3) the failure mode is NOT loud for
  type-level interaction — it is a silent behavioural regression, which is why the tiering keeps
  the no-evidence case a suggestion and the key-collision and resurrection checks decline rather
  than guess.

### What declines (and where it goes)

An empty side, one side adding nothing past the shared prefix, a line both sides added, a removed
base line, a union `SideUnion` refuses, a line that is not one complete statement, names that
cross between the sides, a shared call-and-key pair, a top-level return on branch 1, a shared
assignment target, or an "addition" the base file already carried. Declining routes to the
structural residual — a human's decision, which is where § 5's argument still holds. The worked form of every clause above is in
[`docs/resolvers/statement-add-conflict-resolver/README.md`](docs/resolvers/statement-add-conflict-resolver/README.md)
and its tests (`StatementAddConflictResolverTest`).

## 2026-12-28 revisit: one-sided insertions (`ONE_SIDE_ADD`) now auto-resolve with base evidence

The same directive, the second shape of the same day's one-sided-insertion merge: the HEAD side of a block
was **empty** — that branch changed no structure here — and DEV inserted one complete method
(`canPong`) at the same point. Git's line merge has no notion of members, so the insertion
fused with whatever the other branch touched nearby into one marked region; and this module's own
residual declined it outright ("both sides must have changed something" — the empty side changed
nothing), landing the block **unclassified**: no answer, no explanation. "A method was simply
added, nothing fancy, and ours did not change any structure — even if that new method has no
chance of being an actual conflict."

### What the shape rests on — both halves compiler-free

1. **Parse-only completeness** (OpenRewrite's parser, no classpath): strip the lines the two sides
   share (prefix and suffix) — exactly one remainder may survive, the insertion — and that
   remainder must parse as complete content: whole members in a class body or whole statements in a
   method body. Three guards: an erroneous node is a parse failure in disguise (OpenRewrite recovers
   a dangling `@Override` into one recovered statement — declined); the inserted lines' own braces
   must balance (the wrapper's closing braces complete a signature without its body — declined); a
   comment-only insertion is not content.
2. **Base membership, decided by git** — the same evidence as `STATEMENT_ADD`'s, and the same one
   ambiguity it covers: **resurrection in its other clothes**, the empty side reading as "the other
   branch removed content this side kept". An "inserted" line the base file already carried
   declines.

### The tiering

Mirrors `STATEMENT_ADD` exactly: base evidence and no resurrected line → `AUTO`, applied; no base
evidence at all → the same proven insertion stays a `REVIEW` suggestion. The corpus case
`one-side-method-insert` pins the applied tier end to end — `MergeCaseTool` now stages
an optional `base.java` as the case repository's stage-1 entry, the base evidence a real mid-merge
repository carries.

### What the proof still cannot prove

- **Type-level interaction.** The inserted method may reference a type or constant the other branch
  changed elsewhere in the file. Proving that apart needs a compiler; the crossing is bounded by
  the completeness guards and the base evidence, and the residual is recorded here rather than
  hidden.
- **§ 9's tests, honestly:** (1) no resolved symbols — the evidence is structure and membership,
  not types; (2) additive-vs-substitutive is decided with evidence — base membership is git's own
  fact; (3) the failure mode is a silent behavioural regression at the type level, which is why the
  tiering keeps the no-evidence case a suggestion and the resurrection check declines rather than
  guess.

The worked form of every clause above is in
[`docs/resolvers/one-side-add-conflict-resolver/README.md`](docs/resolvers/one-side-add-conflict-resolver/README.md)
and its tests (`OneSideAddConflictResolverTest`).

---

## Does a model proposing an answer cross this line?

No - and the reason is structural rather than a promise. Plan step 4.4 added an optional `ConflictProposer`, and a
proposal reaches a file the same way any other fix path does: it is attached to an escalated resolution's list of
fix paths and to nothing else, so the code path that carries it cannot make it the resolution. It is verified as if
it were an automatic answer (the gate only verifies those, since review, manual and replayed answers are already in
front of a person), and the verdict travels with it, so a refused proposal is shown as refused instead of applied.

What the proposer changes is how much a reviewer has to read, never who decides. That is the whole point of the
asymmetry in § 2: for a substitutive conflict the missing input is intent, and intent exists in a person's head -
a model that has not met either author does not have it either. See [`docs/LLM_PROPOSER.md`](docs/LLM_PROPOSER.md).
