# Marking Code for Navigation — the Workhorse Annotation

> **Status:** brainstorm. No decision, no implementation, no agreed vocabulary. This document exists to
> put the options on the table and to say which one a decision would have to argue against.
>
> **Driving case:** a controller method resolves parameters and checks rights, does nothing of substance,
> and calls a service method that does all the work. The service class should say so at that method, so a
> reader who lands in the middle of the call graph knows what they are looking at.
>
> **What the annotation holds:** a copy of the **RPC method string** (`"users.get"`) — the wire label the
> controller's `@RpcMethod` already declares. Not the controller's Java method name. § 6 keeps those two
> apart, because one of them is safe to copy and the other is not.
>
> **Who writes the copy:** a codebuddy matching pass, not the developer. The developer only opts in by
> annotating the method; the pass matches the workhorse to the entry that calls it and keeps the label
> current (§ 7).
>
> **Scope:** the workhorse is the driving case. § 13 generalises the same pass to other Java relations —
> config keys, emitted names, tests, private helpers — and gives the filter for choosing one. § 14 adds the
> other direction: declared contracts (IntelliJ's `@Contract`) that the pass verifies rather than derives,
> and fixes JSpecify as the nullness vocabulary to adopt.
>
> **One-line thesis:** the path from an entry point to the work already exists in this repository and is
> already navigable; a marker's job is to be a **signpost when you enter from the middle**, and a signpost
> is only worth its line if a tool keeps it pointing at what it says.

## 1. The case

The shape is ordinary and good:

```java
// UserController.java — a shell with three jobs: resolve, check, delegate
@RpcMethod("users.get")
public JsonRpcResponse getUser(JsonRpcRequest req) {
    UserId id = req.param("id").asUserId();                     // resolve
    rights.require(READ_USERS, id);                             // check
    return JsonRpcResponse.ok(userService.loadUser(id));        // delegate
}
```

```java
// UserService.java — the work
public User loadUser(UserId id) {
    ...
}
```

Three readers arrive at this code, and each one is missing something different.

**Reader A is in `UserService`.** They are about to change `loadUser` and need to know what depends on it.
Find-usages answers "everyone who calls it" — a test, an admin tool, another service — but not "which of
these is an RPC entry, and which entry". The distinction that matters is invisible.

**Reader B is in `UserController`.** They see the shell. The work is one click away, so navigation is
fine. What is missing is the answer to the reverse question: is this shell all there is, or is there a
second path into the same work?

**Reader C arrives from a stack trace, a profile, or a log line.** They are inside `loadUser` and do not
know which entry they are under. The call stack has the answer only if it was captured; the source does
not.

Note what this is *not*. The controller is not too thin, and the service is not too fat. Thin entry
points are how authorization stays in one place. The only defect is that the **link between the two
halves is implicit**, and implicit is exactly what a reader cannot see.

### 1.1 Why the obvious answers are not quite enough

| Answer                             | What it gives                                                    | Where it falls short                                                                        |
| ---------------------------------- | ---------------------------------------------------------------- | ------------------------------------------------------------------------------------------- |
| Find-usages on the workhorse       | every caller, exactly                                            | no classification: a test caller and an RPC entry look the same                             |
| Click into the call from the entry | forward navigation                                               | answers nothing when you start at the workhorse or in a stack frame                         |
| Javadoc `{@link}` / `@see`         | a clickable, resolvable member reference                         | ad hoc, no schema, no class-level story, and nothing fails when it goes stale               |
| Naming convention                  | free; `getUser` in the controller and `getUser` in the service   | breaks at the first generic service method, the first collision, or the first rename        |
| `@RpcMethod` on the service too    | the label is visible                                             | duplicates the wire contract at a second place, where it can rot; and it is the wrong claim |

The last row is the tempting one, and it is the one to reject first: `@RpcMethod` says "the dispatcher
routes this label here", but a workhorse is not where the label routes. A second `@RpcMethod` makes the
dispatcher's contract ambiguous and turns a marker into a competing source of truth.

## 2. A signpost, not a road

It is worth being precise about what the marker can and cannot do, because it changes the design.

The chain from the wire to the work **already exists** and is already navigable:

```text
"users.get"  ──(generated switch, DEC-019)──▶  UserController.getUser  ──▶  UserService.loadUser
     string              direct method call              direct method call
```

Each arrow is a language-level reference: the generated `case "users.get" -> userController.getUser(req)`
arm is a direct call, and the controller's `userService.loadUser(id)` is a direct call. An IDE can follow
both. **No marker is needed to navigate this chain.**

What is missing is orientation when you *enter in the middle*: at the workhorse, or at a frame that names
only the workhorse. On that view, the marker is the only thing that can tell you "this method's reason to
exist is `users.get`, whose entry is `UserController.getUser`".

So the marker is a **signpost, not a road**: it does not create navigability, it labels it. Two
consequences follow, and they run through everything below:

- The marker can never violate § 1 / DEC-019 by itself, because the wiring it describes is already
  committed source and it adds no behaviour. It is legal in a way that a routing annotation is not.
- The marker can **lie**. The call edge is the truth; the marker is a denormalised index of it. Like any
  denormalised index, it needs something that invalidates it.

The point of the design below is that the **pass derives the marker from the road**, rather than a
developer maintaining the copy by hand. That is what makes the copy safe: the tool reads the call edge
and writes the signpost, so the two cannot diverge without the next run putting them back together.

So the real question is not "annotation or comment". It is **"what is the source of truth, and what
detects when the signpost no longer matches the road?"**

### 2.1 Three families of markers, and where this one fits

The repository already has two marker families. The one proposed here is a third, and mixing them up is
the main way this idea goes wrong.

| Family                        | Existing example                               | Read by                    | Implies behaviour? | Source of truth  |
| ----------------------------- | ---------------------------------------------- | -------------------------- | ------------------ | ---------------- |
| Generated-code ownership      | `// @generated member <generator>` (DEC-035)   | parsers, agents, reviewers | no (ownership)     | the generator    |
| Behaviour / architecture      | `@CoreChange`, `@BusinessProcess` (DEC-019)    | generators, the loop guard | **yes**            | generated wiring |
| Navigation (this document)    | a hypothetical `@RpcWorkhorse`                 | humans, IDE, tools         | **no**             | the call graph   |

The first two say "this code is produced", or "this code does something". A navigation marker says
neither: it says "this method is the work for that entry", which is a fact the source already contains in
its calls. That is why a navigation marker is cheap, and why it is the one marker family that is purely
**descriptive** — and therefore the one most able to rot silently.

## 3. Constraints the repository already imposes

Five rules decide most of the design space before any preference is expressed.

### 3.1 DEC-019: an annotation may label, never wire

The marker must not be read at startup to build a `Map<String, Method>`, and it must not be the thing that
makes the call happen. The call is already there, so this is easy to satisfy — **provided** the marker's
retention does not invite a framework to scan it. See § 3.5.

### 3.2 DEC-022: which name is safe to copy

DEC-022 splits every name into two contracts:

- **refactor-sensitive** — derived from a Java identifier (a method name, a type name). A rename refactor
  must be able to reach it, so it must be a resolvable reference, not a string.
- **refactor-insensitive** — an explicit API name (`"users.get"`, an audit event name). It must *not*
  change when a Java identifier does.

The annotation is meant to carry a copy of the **RPC method string** — `"users.get"` — not the
controller's Java method name `getUser`. Those fall on opposite sides of the split:

- The label is the **second** contract: an explicit API name, which is exactly what a `String` annotation
  element is for. Copying it is legitimate, provided something derives or checks the copy (§ 7).
- `getUser` is a Java identifier and therefore the **first** contract. It must never be copied into a
  string, because no rename refactor can see it.

So the tension is narrower than it first looks: the question is not *whether* to copy a name, but *which*
name — and then what keeps the copy honest. § 6 works through it.

### 3.3 DEC-035: do not squat on `@generated`

DEC-035 closes the generated-code marker vocabulary at four keywords (`file`, `member`, `region`, `block`)
and makes any `@generated <other>` an *unknown marker* that a parser MUST report rather than treat as
hand-written. A navigation marker is not an ownership claim, so it must not be spelled `@generated`, and
if it is a comment it needs its own prefix and its own rules. Reusing `@generated member` above a
hand-written method would be the worst outcome available: a parser would conclude the method is generated
and an edit would be lost on the next pass.

### 3.4 What a Java annotation can actually hold

The constraint decides the annotation's shape, so it belongs early.

JLS § 9.6.1: an annotation element may be a primitive, `String`, `Class`, an enum constant, another
annotation, or an array of those. **There is no method-reference type.** An annotation can name a method
only as text:

```java
@RpcWorkhorse("users.get")        // the wire label: a String element, by design
@RpcWorkhorse(controller = "getUser")   // the Java method name: wrong as designed
```

The first is what the annotation is for, and it is not a workaround: the wire label *is* a string
contract, declared refactor-insensitive in DEC-022, so a `String` element carries it exactly. The second
is the mistake — it copies a Java identifier into a place no rename refactor can reach.

The only rename-safe anchors an annotation offers are the **type** (`UserController.class`) and the
**annotation's own position** (which method it is attached to). A method *pointer* in Java source exists
in exactly one form the language resolves: a Javadoc reference (`{@link Type#member}`, `@see
Type#member`).

That single fact suggests the shape of the answer: **let the annotation carry the wire label (a string
that is supposed to be stable), and let Javadoc carry the clickable method pointer.**

One caveat, stated as an open question rather than an assumption: whether an IDE's rename refactor
treats a `@see`/`{@link}` target as a reference (and therefore updates it) depends on the IDE, its
version, and its "search in comments and strings" setting. This has not been measured here. The design
below does not depend on it; the matching pass (§ 7) is what supplies the guarantee, and a developer who
relies on the click should verify the IDE behaviour first.

### 3.5 Retention should be `SOURCE`

A descriptive marker has no business at runtime. `RetentionPolicy.SOURCE` keeps it out of the class file
entirely, which is the strongest possible statement that it is not wiring: a framework *cannot* scan what
is not there. It also makes the compiler the first reader, so the annotation is checked for target and
element types before any tool sees it.

(The neighbouring `RpcMethod` is `RUNTIME`, because it predates DEC-019 and is what the legacy reflective
`RpcDispatcher` in `jcodebuddy-meta` scans. Copying that choice for a navigation marker would copy the
mistake.)

## 4. Candidate shapes

Each shape is evaluated on three questions: *what does the reader at the workhorse get*, *what survives a
rename*, and *what can go stale without anyone noticing*.

### A. `@RpcMethod` mirrored onto the workhorse

```java
@RpcMethod("users.get")
public User loadUser(UserId id) { ... }
```

Reader gets the label; nothing else. Rename-safe (the label is an API name), but it claims the workhorse is
a routing target, so the dispatcher's story now has two answers. **Rejected:** a second source of truth at
a semantically wrong place.

### B. A bare boolean `@Workhorse`

```java
@Workhorse
public User loadUser(UserId id) { ... }
```

Reader learns "this is not an entry point" — a weak partition of the class when the class has three
workhorses and no way to tell which entry uses which. Cheap, never lies about *which* entry (it does not
claim one), but answers half the question. **Insufficient on its own.**

### C. `@RpcWorkhorse("users.get")` — the label only

```java
@RpcWorkhorse("users.get")
public User loadUser(UserId id) { ... }
```

Reader gets the label and can search for it. The label is refactor-insensitive by design, so a Java rename
cannot make it wrong; a copy drifts only if the wire label changes or the copy is mistyped, and both are
what the pass (§ 7) is for. No click, and no controller method named. **The shape to start with.**

### D. `@RpcWorkhorse(value = "users.get", entry = UserController.class)`

```java
@RpcWorkhorse(value = "users.get", entry = UserController.class)
public User loadUser(UserId id) { ... }
```

Adds a rename-safe class anchor and a local scope for a check: given the label and the class, exactly one
`@RpcMethod`-annotated method must match. The class literal is the one thing in the annotation a rename
refactor can follow. It also adds a second link that can go stale when the entry method moves, so it is an
upgrade to buy deliberately, not the default. **Optional upgrade; § 5 treats it as such.**

### E. `@DelegatesTo(...)` on the controller

```java
@RpcMethod("users.get")
@DelegatesTo(UserService.class)
public JsonRpcResponse getUser(JsonRpcRequest req) { ... }
```

Answers the forward question only, and at class granularity. The reader who needs the marker is at the
workhorse, not the shell. **Rejected as the primary marker**; it is a different question.

### F. Javadoc only

```java
/**
 * The work behind {@code users.get}.
 *
 * @see UserController#getUser
 */
public User loadUser(UserId id) { ... }
```

The only form that carries a **resolvable method pointer**: the IDE can click it, and javadoc tooling can
verify the target exists. No dependency, no retention question, no annotation to justify. But it is
invisible to any machine reader that is not a Javadoc/Java parser, and it has no schema — `@see` says
"related", not "workhorse for". **Necessary as the click; insufficient as the classification.**

### G. A generated index class

```java
// @generated file hr.hrg.app.devrig.RpcWorkhorseIndex — entry → workhorse index.
// {enabled:true}
package hr.hrg.app.devrig;

/**
 * <ul>
 *   <li>{@code users.get}: {@link hr.hrg.app.user.UserController#getUser}
 *       → {@link hr.hrg.app.user.UserService#loadUser}</li>
 * </ul>
 */
public final class RpcWorkhorseIndex {
    private RpcWorkhorseIndex() {}
}
```

One committed, generated, navigable file listing every pair. It cannot drift (it is regenerated from the
call graph), it needs no annotation at all, and every element is a resolvable reference. What it does not
do is show at the method when you open `UserService`. A uniform runtime index of method *handles* is not
practical — workhorse signatures vary, so the only uniform representation is Javadoc references or a
per-entry functional interface. **The best machine-facing form; does not replace the signpost.**

### H. Naming convention only

No marker. `getUser` in the controller, `getUser` in the service, and a reviewer's memory. Free, and the
first casualty of a generic service method or two entries that share a name. **Not a design; a habit that
the other options should be able to coexist with.**

### 4.1 Comparison

| Shape                  | Reader at workhorse learns | Rename-safe pointer | Goes stale silently     | Cost                      |
| ---------------------- | -------------------------- | ------------------- | ----------------------- | ------------------------- |
| A: `@RpcMethod` mirror | the label, wrong claim     | label yes           | yes                     | low, and actively harmful |
| B: `@Workhorse`        | "not an entry"             | n/a                 | no (claims nothing)     | very low, half the answer |
| C: label only          | which entry                | label no            | on label change only    | low                       |
| D: label + class       | which entry and where      | class yes           | on label change or move | low; checkable            |
| E: `@DelegatesTo`      | nothing (wrong end)        | class yes           | yes                     | low, wrong question       |
| F: Javadoc only        | the entry, clickably       | **method yes**      | yes                     | very low, no schema       |
| G: generated index     | nothing at the method      | method yes          | no                      | generator + commit        |
| H: convention only     | a guess                    | n/a                 | yes                     | zero                      |

No single row wins on every column, which is why § 5 combines three of them. The label-only shape (C) is
the one the annotation is for; D is C plus an extra anchor, and the extra anchor has its own drift.

The comparison asks *what the annotation carries*, not *who maintains it*. In the recommendation the
maintainer is the matching pass (§ 7), and that is what turns the copy from a liability into a derived
fact.

## 5. What survives

The recommendation is a **combination**: the label for the machine (written by the pass), Javadoc for the
click, the matching pass for truth. The annotation is deliberately small, and the one fact that matters —
the label — is derived rather than typed.

The developer's whole contribution is the **presence** of the annotation:

```java
// UserService.java — what the developer writes
/**
 * Loads the user for the {@code users.get} entry.
 *
 * @see UserController#getUser
 */
@RpcWorkhorse
public User loadUser(UserId id) {
    ...
}
```

```java
// UserService.java — what the matching pass leaves behind (the Javadoc is untouched)
@RpcWorkhorse("users.get")
public User loadUser(UserId id) {
    ...
}
```

```java
// jcodebuddy-meta (next to RpcMethod)
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.METHOD)
public @interface RpcWorkhorse {

    /** The RPC method string. Maintained by the matching pass; empty means "derive it". */
    String value() default "";

    /**
     * Optional: the class that declares the entry method. Maintained by the pass when present;
     * Object.class means "resolve the label across the module".
     */
    Class<?> entry() default Object.class;
}
```

What each piece is doing, and who owns it:

| Piece                         | Question it answers              | Owner                       | Why it is the right carrier                                                 |
| ----------------------------- | -------------------------------- | --------------------------- | --------------------------------------------------------------------------- |
| presence of `@RpcWorkhorse`   | "this method is a workhorse"     | developer                   | the one fact the pass must not guess                                        |
| `value()`                     | which entry, machine-readably    | **the matching pass**       | derived from the call edge; the wire label is the API string                |
| `entry()`                     | which class, as an anchor        | the pass, when present      | optional; a `Class` is the only way an annotation references code           |
| `@see UserController#getUser` | where exactly, in one click      | developer (optional)        | the only resolvable method pointer Java source has                          |
| the method's own name         | familiarity                      | nobody                      | deliberately **not** stored anywhere (§ 6)                                  |
| the matching pass (§ 7)       | whether all of the above is true | the tool                    | a derived value needs a deriver                                             |

A developer may also write the label by hand — `@RpcWorkhorse("users.get")` — and the pass then treats it
as a claim to verify and correct rather than one to fill. That is the escape hatch for a match the pass
cannot make (§ 7.4), not the recommended path.

Why not put the marker on the controller instead? Because the reader who needs it is at the workhorse.
The controller reader already has the direct call in front of them. Putting it on both would create two
claims that can disagree, which is the drift problem doubled — and the pass would then have to decide
which one is canonical.

Why `@see` in addition to the annotation, rather than making the annotation do it? Because an annotation
cannot name the Java method (§ 3.4), and because a Javadoc reference is the thing the IDE, the javadoc
tool and a human all already understand. The annotation says *what*; the Javadoc says *where*.

## 6. Which name gets synced? — the label, never the Java method

"Method name synced with the actual method from the controller" hides two different names, and they need
opposite answers:

- the **RPC method string** (`"users.get"`) — an API name, safe to copy, and the pass is what copies it;
- the **controller's Java method name** (`getUser`) — an identifier, and the one thing that must never be
  copied into a string.

This section takes the safe case first, because it is the one the annotation is for.

### 6.1 The RPC method string — the pass copies it

The workhorse ends up carrying the label the entry already declares:

```java
@RpcWorkhorse("users.get")
public User loadUser(UserId id) { ... }
```

This is not a workaround for "an annotation cannot hold a method" (§ 3.4). It is the intended use: the
label is a string contract, so a string element represents it exactly. A reader at `loadUser` sees which
entry the method serves without leaving the class, and a search for `users.get` finds both the entry and
its work.

The copy is a **duplication**, and duplication drifts in three ways:

- a typo — `"user.get"` instead of `"users.get"`;
- a label rename — the wire API changes, the copy stays;
- an entry move — the label now belongs to another class, and the workhorse is no longer its work.

None of those is a Java identifier, so no rename refactor can reach them. That is precisely why the copy is
**not** maintained by hand: the matching pass (§ 7) derives the value from the call edge and rewrites it,
and a `--check` run reports any copy it could not keep in step. The duplication the compiler cannot see is
the duplication the pass exists to maintain.

The one thing the copy does not give you is a click to the controller method. That is what the Javadoc
`@see` is for, and why § 5 keeps both.

### 6.2 Copying the controller's Java method name — no

```java
@RpcWorkhorse(label = "users.get", method = "getUser")   // rejected
```

The string is invisible to the rename refactor. Rename `UserController.getUser` to `fetchUser` and
nothing warns you; the marker now names a method that does not exist. Even with a check, the check has to
re-derive the name from the label anyway — at which point the stored string added nothing but a place to
be wrong. **Rejected.**

### 6.3 A same-name convention, enforced by a check

No string is stored; the rule is "the workhorse method must have the same simple name as the entry method
that the label resolves to", and the check fails when it does not. Rename either side and the
check tells you to rename the other; that is a real sync, and it is visible.

The catch is the collision case, and it is not exotic: two controllers may each declare `getUser`
(`UserController` and `AdminUserController`) and both delegate to the same `UserService`. One class cannot
hold two methods both named `getUser`. The rule then needs a disambiguator (`adminGetUser`?), which the
check cannot guess, which means an override attribute, which means the simple rule has become a
configuration surface.

**Viable as a project-level policy with an explicit escape; not a default.**

### 6.4 Deriving the workhorse name from the label

`users.get` → `usersGet`, `orders.list` → `ordersList`: a pure function, checked in one line, no stored
name and no collision (as long as labels are unique, which the dispatcher already requires).

The nice property: for the first time, the name is **synced to the only thing that is not a Java
identifier** — the wire label — so it survives a controller rename, a package move, and a class split. The
controller method can be called anything at all.

The cost: `usersGet` does not read as naturally as `getUser`, and it couples the service class's naming to
the wire API. If the label changes, the workhorse must be renamed — but a label change is a breaking API
change, so that is the right moment to be forced to look.

### 6.5 Recommendation on naming

| Option                    | Stores          | Survives entry rename | Survives label change  | Collision case           | Verdict              |
| ------------------------- | --------------- | --------------------- | ---------------------- | ------------------------ | -------------------- |
| Derived label             | the label       | yes                   | yes, the pass rewrites | none (labels are unique) | **yes** — § 5        |
| Copy the Java method name | the Java name   | no (silent)           | n/a                    | n/a                      | reject               |
| Same-name convention      | nothing         | no (check fails)      | n/a                    | needs override           | policy, not default  |
| Method name from label    | nothing         | yes                   | no (check fails)       | none                     | optional naming rule |
| No name rule              | nothing         | yes                   | yes                    | n/a                      | default              |

The honest summary: **the label is the only name worth syncing, and the pass is what syncs it.** The Java
method name needs no sync at all — not by copying it, and not by a naming convention, unless a project
wants the convenience. The marker's identity is the label (plus the optional entry class), and that is
already enough to find the entry method. A naming rule for the method identifier is a human convenience;
the only one that is both mechanical and collision-free is derivation from the label.

## 7. The matching pass — codebuddy maintains the copy

The copy is not a promise the developer keeps. A devrig pass reads the `@RpcMethod` entries and the call
graph, matches each opt-in workhorse to the entry that calls it, and writes the label. The developer's
contribution is the **presence** of `@RpcWorkhorse`; the label is derived.

This is also why the annotation is worth having at all. Without the pass it is a comment with a
dependency; with the pass it is the committed, human-readable output of a matcher that reads the road
itself.

### 7.1 What the pass reads

- the `@RpcMethod` entries — label, declaring class, method signature — from source;
- the generated dispatcher, when there is one, as the already-materialized label → entry binding
  (DEC-019); the pass still reads `@RpcMethod`, because that is what the dispatcher was generated from;
- the `@RpcWorkhorse` opt-ins — the methods the developer has nominated;
- the entry bodies, as the call graph's first hop;
- the class index (DEC-029) to resolve a receiver's declared type to the file that declares it, then
  `SourceReader` for the method declaration;
- `TreeQueries` / `SourceReader` for the shapes (DEC-030), and `SourceSplicer` for the edit.

### 7.2 Matching, in both directions

Forward (entry → workhorse) is what a discovery or verification pass does:

1. In the entry body, find the **delegation call**: the call inside the returned expression (possibly
   wrapped, as in `ok(svc.load(...))`), or the last call of a `void` entry. Parameter resolution and
   rights checks are the calls whose value is discarded; they are not it.
2. Resolve the receiver's declared type. A field or parameter type is direct; an interface with exactly
   one implementation in the tree resolves; more than one is ambiguous.
3. Resolve the overload by arity and, where types are available, assignability.
4. Find the declaration in the class index; it must have a body.

Reverse (workhorse → entry) is what the maintenance pass needs, and it is the more robust direction:

1. For an opt-in workhorse, scan the entry bodies for a delegation call that resolves to it.
2. If exactly one entry matches, that entry's label is the value to write.
3. If none matches, the marker is **orphaned**.
4. If more than one matches, the workhorse serves several entries (§ 11 question 3).

The reverse direction is why the copy survives renames: the pass matches on the **call edge**, not on the
label or the method name, so renaming the entry method, moving the controller or changing the label does
not break the match — it changes what the pass writes.

### 7.3 What gets written, and what does not

| Situation                                          | Action                                                    |
| -------------------------------------------------- | --------------------------------------------------------- |
| a workhorse has one entry, label differs or empty  | rewrite `value()`; preserve every other element           |
| `entry()` is present and wrong                     | rewrite it; the pass never adds or removes `entry()`      |
| nothing differs                                    | write nothing — the file stays byte-identical             |
| a workhorse has no entry (orphan)                  | report `orphan`; remove only with `--fix-orphans`         |
| the entry now delegates to a different method      | report `moved`; move the marker only with `--fix-moves`   |
| the match is ambiguous                             | report, change nothing                                    |

The asymmetry is deliberate: **a value is safe to rewrite; a marker's location is not.** Changing a string
is local and reversible. Moving the annotation from one method to another changes which method carries the
claim, and that is a decision for the developer, so the pass reports `moved` and waits for `--fix-moves`.

### 7.4 When the match is not obvious

The delegation heuristic is a heuristic. Its limits should be stated in the tool rather than discovered
in a wrong value:

- `return svc.call(...)` — the workhorse.
- `var r = svc.call(...); return r;` — the workhorse (one hop, no intervening use that changes the value).
- `return switch` / `if` with a call in every arm — the workhorse only if every arm resolves to the same
  method; otherwise `ambiguous_delegation`.
- a `void` entry whose last statement is a call — the workhorse.
- calls inside a lambda, a stream, a builder chain, or a condition that decides *whether* to delegate —
  not the workhorse, or ambiguous. Report.
- `this::call` or a method reference returned — the workhorse if it resolves to a declaration.
- reflection or a raw `Method` handle — never a match.

The escape hatch is the hand-written label: if the pass cannot decide, the developer writes
`@RpcWorkhorse("users.get")` themselves. The pass then checks only what it can — that `"users.get"` is a
declared entry — and does **not** overwrite the value, because the call edge is ambiguous. That is the one
place the string is typed by a human, and it is a deliberate trust decision, reported as
`ambiguous_delegation` so it stays visible.

### 7.5 The edit: splice, ownership, idempotence

- **Splice, never reprint.** The edit is the annotation element only (`SourceSplicer`, AGENTS § 2). The
  method body, its Javadoc, its other annotations and its formatting are untouched.
- **Ownership is split.** The annotation's *presence* is the developer's — delete it and the pass does not
  re-add it (opt-out), unless discovery mode is enabled. Its *value* is the pass's — edit it and the next
  run corrects it, which is the point.
- **Idempotent.** A run with nothing to change produces a byte-identical file, so a no-op pass is safe in
  a diff review and does not invalidate the build cache. `--check` performs the same matching and reports
  without writing.
- **Not in the build.** The pass is a dev command (`scripts/gen.js`-style) and a CI check; it does not
  rewrite source during `mvn package`. Build-time source mutation is how a cache entry and a working tree
  start disagreeing.

### 7.6 Report

The pass reuses DEC-022's divergence format, with the kinds this problem needs:

```text
[rpc-workhorse] hr.hrg.app.user.UserService#loadUser
  kind:      orphan
  location:  src/main/java/hr/hrg/app/user/UserService.java:42
  cause:     no @RpcMethod entry delegates to this method
  current:   @RpcWorkhorse("users.get")
  canonical: remove the value, or delete the marker
  action:    delete the marker if the method is no longer a workhorse
```

Kinds: `unknown_label`, `duplicate_label`, `orphan`, `moved`, `ambiguous_delegation`,
`ambiguous_receiver`, `no_delegation`.

### 7.7 What the pass must not do

- It must not require every entry to have a workhorse. `MetadataRpcService` in `jcodebuddy-meta` is the
  counter-example in this repository: each `@RpcMethod` there *is* the work, and marking them would add six
  lines that say nothing.
- It must not guess an ambiguous match. A wrong value is worse than an empty one, because a reader trusts
  it.
- It must not run at runtime. A start-up scan would turn a descriptive marker into a startup dependency and
  would be one `Map<String, Method>` away from the DEC-019 anti-pattern.
- It must not invent a second diagnostic format. DEC-022 § 4 already defines one.

### 7.8 Where the pass lives

- **The matching engine is generic:** entry annotation → call graph → declaration, over `SourceReader` and
  the class index. That belongs in a JCodeBuddy library, because a second project needs the same algorithm
  and not a copy of it.
- **The project's rules are private:** which annotation is the entry, which is the workhorse, which
  packages to scan, whether `--fix-moves` is allowed. That is `devrig` configuration, per the § 1.1
  boundary.
- **Today, before either exists:** a test in the adopting project can assert § 7.2 and § 7.3 in check
  mode. It is the smallest version of the same thing, and it is replaceable by the pass without changing
  the annotation.

## 8. How the copy is kept true

The marker is a cache of the call graph, so there are only a few honest ways to keep it true. The
difference between them is **who writes the value**.

| Tier | Mechanism                                  | Writes the value | Cost                             | When it is right                              |
| ---- | ------------------------------------------ | ---------------- | -------------------------------- | --------------------------------------------- |
| 0    | no marker, convention + find-usages        | —                | zero                             | small codebases, one entry per service        |
| 1    | hand-written label + contract check        | developer        | one line per workhorse, one test | no devrig; the smallest step                  |
| 2    | **opt-in annotation + matching pass**      | **codebuddy**    | the pass (§ 7)                   | **the recommendation; this document**         |
| 3    | discovery: the pass inserts the marker     | codebuddy        | tier 2 plus an insertion policy  | when the convention is trusted project-wide   |
| 4    | generated index class (§ 4 G)              | codebuddy        | generator + commit               | a machine-readable index beside the signposts |

Tier 2 is the design: the pass cannot insert the marker, only fill and correct it. The developer's opt-in
is what makes the matching safe — the pass never has to decide what *is* a workhorse, only which entry a
declared one serves.

### 8.1 Why tier 2 is not "generating into hand-written code"

The trap is a **comment** that claims the method is generated:

```java
// @generated member hr.hrg.devrig.RpcMatcher
@RpcWorkhorse("users.get")
public User loadUser(UserId id) { ... }
```

That is a lie a parser must believe: DEC-035 says a marker claims the declaration it precedes, and this
one claims the method is generated when only the annotation was. It is exactly the failure DEC-035 § 3
forbids, and it would make a generator's edit overwrite hand-written code.

Tier 2 is not that. The pass writes an **annotation element**, not a generated-code marker:

- the annotation is a real Java declaration the compiler type-checks; it carries no claim about who wrote
  the method;
- the pass touches one element of it, by name, and nothing else in the file;
- the ownership split is explicit: presence = developer, value = pass;
- a deleted annotation is respected (opt-out), which is the *opposite* of DEC-020's delete-to-regenerate
  rule for generated blocks — because the value, not the presence, is what is derived.

Tier 3 is deliberately not the recommendation yet. Discovery needs a "what is a workhorse" heuristic, and
a wrong insertion is a wrong claim in a file the developer owns. The opt-in is the cheap way to get ground
truth; tier 3 becomes reasonable once the matching has been exercised and the convention is established.

## 9. A vocabulary, and what not to add

If this becomes a convention, it should be a *closed* one, for the same reason DEC-035 closes the
generated-code vocabulary: a marker set that grows by accretion stops being read.

| Marker          | One job                                          | Notes                                                                              |
| --------------- | ------------------------------------------------ | ---------------------------------------------------------------------------------- |
| `@RpcWorkhorse` | "this method is the work for that entry"         | the subject of this document; `SOURCE` retention; `value()` maintained by the pass |
| (nothing else)  | —                                                | the entry already has `@RpcMethod`                                                 |

Deliberately **not** added, and the reason each would fail:

- `@Workhorse` (bare), as a second marker — two spellings for one idea; the label is what makes it useful.
- `@DelegatesTo` on entry points — a different question, and a class-level answer to a method-level one.
- `@EntryPoint` — `@RpcMethod` already is it; a second name for the same thing invites disagreement.
- per-call-site or per-branch markers — the same noise DEC-035 rejects, for the same reason: the language
  already delimits the call.

### 9.1 Rules for any navigation marker

These are the principles this document would carry into a decision, independent of the RPC case.

1. **A marker is an index, not an authority.** The code already says what calls what; the marker is a
   cache. Every cache needs invalidation — a matching pass or a generator.
2. **Point, don't copy.** Refer to something a tool resolves (type, class literal, Javadoc reference);
   never repeat a name that can change independently.
3. **One job per marker, and a closed set.** A reader must be able to learn the whole vocabulary in a
   minute.
4. **Declaration granularity only.** Never per line, per branch, or per call.
5. **`SOURCE` retention.** If a marker needs to exist at runtime, it is not a marker; it is wiring, and
   § 1 applies.
6. **If it cannot be checked, write a comment, not an annotation.** An annotation promises machine
   semantics; a comment promises prose. Do not let the stronger form make a weaker promise.
7. **A wrong marker is worse than an absent one** — the DEC-035 § 4 argument, applied to navigation: a
   reader who trusts a stale signpost is worse off than one who knows there is none.

## 10. Failure modes, and the alternatives that were rejected

| Failure mode                        | What it looks like                                             | Mitigation                                                                 |
| ----------------------------------- | -------------------------------------------------------------- | -------------------------------------------------------------------------- |
| Noise                               | every service method gets a marker, including private helpers  | mark only the entry's *first* hop; the pass can flag `private` workhorses  |
| Box-ticking                         | an entry with no workhorse is required to have one             | § 7.7: a label without a workhorse is not an error                         |
| The marker becomes the framework    | someone scans `@RpcWorkhorse` at startup "to be helpful"       | `SOURCE` retention makes the scan impossible                               |
| Stale after a refactor              | entry now calls a different method, marker still names the old | the pass (§ 7) — this is its main job                                      |
| Two copies disagree                 | the annotation says one label, the Javadoc `@see` another      | the pass verifies both when both are present                               |
| A marker used for dispatch          | a generated index becomes the request path                     | DEC-019's second acceptance test: no `Method.invoke` on the route path     |

Alternatives considered and rejected, beyond the shapes in § 4:

- **A runtime annotation scanned by a help framework.** Forbidden by DEC-019 and pointless: the
  information is needed at reading time, not run time.
- **A `Map<String, Method>` of workhorses.** The DEC-019 anti-pattern, reached from the other end.
- **Generating the marker into the hand-written class** with a `@generated` comment. § 8.1 explains why the
  annotation-maintenance tier is a different contract.
- **Requiring a marker on every entry.** Turns a useful signpost into a lint tax; see box-ticking.

## 11. Open questions

1. **Name.** `@RpcWorkhorse`? `@WorkhorseFor`? `@EntryWork`? The annotation should read as a noun phrase
   at the use site.
2. **Home.** `hr.hrg.jcodebuddy.meta.rpc`, next to `RpcMethod`, or a separate navigation package once a
   second marker exists?
3. **One workhorse or many?** A request that fans out to three services has three candidates. A repeatable
   `@RpcWorkhorse`, or one "primary" plus the rest implicit? And when the pass finds two entries delegating
   to one workhorse, does it report `ambiguous` or write both? Recommendation to test: one marker, the
   first hop, and report the many-to-one case.
4. **One hop or reachability?** The pass as specified validates a direct call. A controller that goes
   through a facade would fail. Is "the first hop" the right definition, or "reachable in at most N calls"
   (and what is N)?
5. **Does `{@link}`/`@see` survive an IDE rename?** Measure on the target IDE before depending on the
   click; the pass does not depend on it, the developer experience does.
6. **Is the label the right key for non-RPC entries?** A scheduled job or a message consumer has the same
   shape and no RPC label. Either the annotation generalises (`kind` + `name`) or a second marker appears
   — and a second marker is exactly what § 9 argues against.
7. **Who owns the pass in a multi-project world?** A pass per project is duplication; a JCodeBuddy library
   plus project `devrig` config is the § 1.1 answer, but it is a new library surface.
8. **Should the annotation be on the entry instead, with the workhorse derived?** The pass knows the call
   graph and could write both ends; the question is whether the entry-side copy would add a third name
   that can disagree (§ 8.1).
9. **What does this look like for a project that has no dispatcher generator** (hand-written routing
   table)? The pass's "entry" is then a method with `@RpcMethod` but no generated switch; probably fine,
   but worth confirming.
10. **Insertion.** Does the pass ever add `@RpcWorkhorse` where it finds a delegation (tier 3), or only
    maintain one it finds? Default: no insertion; a discovery run reports candidates and the developer
    opts in.
11. **The empty value.** May `@RpcWorkhorse` (no value) be committed, or must `--check` fail on it? A
    marker whose value the pass could not derive is an unfinished derivation, and a silent one is a
    signpost with nothing written on it. Default: `--check` reports it.
12. **`@see` maintenance.** Does the pass verify the Javadoc reference when present, rewrite it, or leave
    it entirely to the developer? Default: verify when present, never add.

## 12. Decision gate

A decision (an ADR) would need to settle, in this order:

1. **Who writes the value.** Developer (tier 1) or matching pass (tier 2)? (§ 8) Everything else follows.
2. **The annotation shape.** `value()` only, or `value()` plus optional `entry`? (§ 4 C vs D)
3. **The method-identifier rule**, separate from the label: none, same-name, or derived from the label?
   (§ 6.5) Default: none.
4. **The matching policy.** Direct delegation only or reachability; ambiguity reports rather than guesses;
   is `--fix-moves` allowed? (§ 7.3, § 7.4)
5. **Insertion.** Does the pass add markers where absent (tier 3), or only maintain an opt-in? Default:
   only maintain.
6. **Enforcement.** Which report kinds fail a `--check` run: a stale value is an error; an entry with no
   workhorse is not. (§ 7.6, § 7.7)
7. **The click.** Whether Javadoc `@see` is part of the convention or optional, once question 5 in § 11 is
   measured.

If the answer to (1) is "the matching pass", the smallest useful change is: the annotation, plus a
check-mode pass that derives the label and reports. Rewrite mode is the same matcher plus a splice, so it
follows the check rather than replacing it — and until the matcher exists, the check-mode test in § 7.8 is
the stand-in.

## 13. Generalising: the same pass, more relations

The driving case is one instance of a shape:

> A Java artifact is bound to a **literal** somewhere else — a label, a key, a name, a topic — the
> compiler cannot connect the two, and a matcher reading the source can.

The marker is that literal written at the definition; the pass derives it from the binding. Nothing in
that is RPC-specific. The engine is the same three steps (§ 7.2 – § 7.5): read the relation, derive the
value, splice the marker. What changes per case is only *which relation is matched*.

### 13.1 The filter: four conditions for a signpost

A case earns a marker only if all four hold:

1. **The relation is in source.** A call, an annotation, a registration, an assignment. If the binding
   lives only in a YAML file or a database, the pass cannot derive it, and the marker is hand-maintained
   — which is a comment with a dependency, not an index.
2. **The IDE does not already navigate it.** "Go to implementation" covers interface → implementation;
   find-usages covers callers. Marking what the IDE already does is noise with a maintenance cost.
3. **A local read does not reveal it.** A string key, a reverse relation, a boundary crossing. If the
   answer is on the next line, skip it.
4. **A pass can keep it true.** Otherwise it is a signpost nobody is checking, which § 9.1 rule 7 rejects.

Every case in § 13.2 passes all four. § 13.5 lists the ones that fail.

### 13.2 The catalogue

| Case                                                | Marker                                                       | What the matcher reads                          | Why the IDE cannot navigate it                                          |
| --------------------------------------------------- | ------------------------------------------------------------ | ----------------------------------------------- | ----------------------------------------------------------------------- |
| RPC / HTTP / CLI / job / consumer entry → work      | `@Workhorse("users.get")` on the workhorse                   | the entry annotation and the call edge          | the label is a string; the reverse is invisible                         |
| config key → field or getter                        | `@ConfigKey("app.checkout.timeoutMs")` on the field          | `config.get("k")` assigned to the field         | the key is a string                                                     |
| emitted event / metric / audit name → emitter       | `@Emits("orders.created")` on the surrounding method         | `bus.emit("e")`, `meter("m")`, `audit("a")`     | the name is a string                                                    |
| event subscription → handler                        | `@Handles("order.created")` on the handler method            | `bus.subscribe("t", this::h)`                   | a registration call is not a declaration                                |
| test → production method                            | `@TestedBy(OrderServiceTest.class)` on the production method | calls in `src/test`                             | find-usages does not separate tests, and says nothing at the definition |
| private helper → public entry                       | `@PartOf("reprice")` on the helper                           | the intra-class call graph                      | the class graph is in the reader's head                                 |
| feature flag → gated method                         | `@GatedBy("new.checkout")` on the gated method               | the condition around the call (`flags.on("f")`) | the key is a string                                                     |
| cache key → cached method                           | `@CachedAs("user:{id}")` on the method                       | `cache.get("k")`                                | the key is a string                                                     |
| error or message code → thrower                     | `@ErrorCode("E42")` on the method                            | `new AppException("E42")`                       | the code is a string                                                    |
| async boundary → offloaded work                     | `@Offloaded` on the method that submits                      | `executor.submit(...)`                          | the thread hop is invisible in source                                   |

Three families hide in that table, and the difference decides the matcher:

- **A label the runtime dispatches on** (entry label, topic, flag, cache key) — the matcher finds a
  registration or a call whose argument is the literal.
- **A name the code writes** (config key, metric, event, error code) — the matcher finds a call whose
  argument is the literal and reports the enclosing declaration.

The third group is structural: `@TestedBy`, `@PartOf`, `@Offloaded` are reverse indexes over the call
graph rather than copies of a literal.

### 13.3 Three that are worth building first

**Config key → field.** The most common Java case, because `config.get*(...)` takes a string and the field
is where the value lives:

```java
// what the developer writes
@ConfigKey
private Duration checkoutTimeout;

// what the pass leaves behind
@ConfigKey("app.checkout.timeoutMs")
private Duration checkoutTimeout;
```

The matcher reads the literal in the `config` call and the assignment target, and writes the key at the
field. The field's declaration now names the property, and grepping the property name in
`application.properties` reaches the code through the annotation. The relation is unambiguous (an
assignment, not a guess), so this is the one case where tier 3 discovery in § 8 is defensible from day
one.

**Emitted name → emitter.** Same literal matcher, different direction:

```java
@Emits("orders.created")
public Order createOrder(CreateOrder request) {
    ...
    events.emit("orders.created", order);   // the literal the pass reads
    ...
}
```

A reader looking at a metric, a log event or an audit entry in production can now find the method that
produces it; a reader of the method knows what it publishes. If a method emits several names, the pass
reports the many-emits case rather than picking one — § 7.4's rule, applied to a one-to-many relation.

**Private helper → public entry.** The "map of a class" case, and the one that most directly extends the
original request ("when I look at my class, I know"):

```java
@PartOf("reprice")
private BigDecimal applyDiscount(BigDecimal total) { ... }
```

The matcher walks the intra-class call graph and asks which public method reaches this helper. One answer
is a marker; several answers are a report, not a guess. For a 500-line service class, this is the
cheapest way to see which private methods belong to which entry — the question find-usages answers badly,
because it is scoped to the class and to "who calls", not "which entry owns".

### 13.4 One engine, N annotations — and why the vocabulary stays closed

Each relation gets its **own annotation type**, not a generic `@Signpost(kind = CONFIG, value = "...")`:

- the reader at the definition needs the semantic name (`@ConfigKey` says more than `kind = CONFIG`);
- the value type differs — a `String` key, a `Class` test, a member reference — and an annotation element
  cannot be polymorphic;
- a single generic marker would break § 9.1 rule 3 ("one job per marker") on day one.

What is shared is the **engine**, and it is one shape: match a relation, derive a value, splice it into
the declaration, report what changed. Adding a relation is a matcher plus an annotation plus a report
kind — configuration, not a framework.

The catalogue is therefore not a list of markers to add. Each project adopts the two or three relations
its readers actually ask about, which keeps that project's vocabulary closed even though the catalogue
is not.

One tension with § 9.1 rule 2 ("point, don't copy") needs stating: every case here **copies a literal**.
The rule's real target is a *Java identifier* copied into a string, because no rename refactor can reach
it. An API literal (a label, a key, a topic) is the exception: DEC-022 already calls it refactor-
insensitive, and the pass is what keeps the copy true. Rule 2 survives, narrowed to "never copy a name
the compiler can resolve; copy only what the pass derives".

### 13.5 What not to mark

| Tempting marker                               | Why not                                                                            |
| --------------------------------------------- | ---------------------------------------------------------------------------------- |
| `@Implements` / `@ImplementedBy`              | "Go to implementation" already exists; the marker adds a line and rots             |
| `@CalledBy(...)` / caller lists               | find-usages is the authoritative and always-current answer                         |
| `@ReplacedBy(...)` for deprecated APIs        | the IDE and `@Deprecated` already carry it                                         |
| a mirror of an existing annotation            | `@Scheduled` + `@Job("...")` is two sources of truth for one fact                  |
| facts of the moment (N callers, line numbers) | the value changes for reasons unrelated to structure, so it is never true for long |
| runtime-discovered wiring                     | forbidden by DEC-019, and a marker cannot make it navigable                        |
| free-form prose ("handles the tricky bit")    | not derivable, so not maintainable, so it rots silently                            |

### 13.6 Ranked next steps

1. **Generalise entry → work** across entry kinds. Same matcher, one more entry annotation per kind
   (`@Scheduled`, `@Command`, a consumer registration). The highest reuse for the least new code.
2. **Config key → field.** Highest frequency in Java, and the assignment makes the match unambiguous.
3. **Emitted names.** The same literal matcher as config, and the name is exactly what a log or dashboard
   search starts from.
4. **Test → production method.** High value at the definition; be explicit that it is a signpost, not a
   coverage number.
5. **Helper → public entry.** Cheap (intra-class), and it answers the original "when I look at my class"
   question more often than RPC does.
6. **Subscription → handler.** Worth it only for a hand-rolled bus; a framework's registry is the
   forbidden shape already.

### 13.7 The lesson

The marker is not the feature. The **derived index** is: a fact the compiler knows and the IDE will not
show, materialised at the declaration that needs it and maintained by the same pass that reads the code.
Once a project has that pass, a new relation is configuration; and the rules that keep it honest do not
change — derive or check, never free-hand; report, never guess; one job per marker; mark the declaration,
not the line.

## 14. Contracts: the other half of the idea

`@Contract` is the closest established thing to the markers in this document, and it is worth separating
what it is from what it is not.

### 14.1 What IntelliJ's `@Contract` is

`org.jetbrains.annotations.Contract` (in JetBrains' `annotations` jar) is a **declared behavioural
contract** on a method or constructor, read by IntelliJ's data-flow analysis:

```java
@Contract("null -> fail; _ -> param1")
public static <T> T requireNonNull(T value) { ... }

@Contract("_, null -> null; _, !null -> !null")
public String orDefault(String value, String fallback) { ... }

@Contract("_ -> this")
public Builder with(String name) { ... }

@Contract(pure = true)
public int length() { ... }
```

The grammar, from the annotation's own Javadoc:

```text
contract ::= (clause ';')* clause
clause   ::= args '->' effect
arg      ::= '_' | 'null' | '!null' | 'false' | 'true'
effect   ::= value-constraint | 'fail' | 'this' | 'new' | 'param<N>'
```

`_` is any value, `fail` means the method throws when the arguments match, `new` means a fresh non-null
object, `this` the receiver, `paramN` a parameter. Two more elements sit beside the string: `pure()` ("no
visible side effects") and `mutates()` (experimental: which receiver or parameters are mutated, or `io`).

Three facts matter for this document:

- **`@Retention(CLASS)`, `@Target({METHOD, CONSTRUCTOR})`.** It lives in the class file, is read by the IDE
  from compiled libraries as well as source, and is not available through reflection. It is not wiring.
  The annotation's Javadoc says it "just describes how the code works and doesn't add any functionality by
  means of code generation" — the same legal status as the navigation markers in § 2.
- **It is a declaration, not a derivation.** The developer writes it (IntelliJ's bundled *external
  annotations* supply the same contracts for JDK and library methods not annotated in their source). A
  wrong clause misleads the analysis; the program is unaffected.
- **It is part of a family.** `@Range`, `@CheckReturnValue`, `@Blocking`/`@NonBlocking`, `@Unmodifiable`,
  `@MustBeInvokedByOverriders`, `@VisibleForTesting`, `@ApiStatus.*` — each is a claim a tool can read, none
  is a framework. The same idea exists outside IntelliJ (Checker Framework's `@Pure`, Kotlin's
  compiler-checked `contract { }`). Nullness specifically now has its own cross-tool standard, which replaces
  JetBrains' `@NotNull`/`@Nullable` for new code: § 14.7.

### 14.2 The difference: derived vs declared

The markers in § 3–§ 13 are **derived**: the pass reads the call graph and writes the label. `@Contract`
is **declared**: the developer states the behaviour. Both are annotations a tool reads, both are
non-runtime and non-wiring; they differ in who writes them and in what "wrong" means.

|                          | Navigation marker (§ 3–§ 13)      | `@Contract`                                    |
| ------------------------ | --------------------------------- | ---------------------------------------------- |
| What it asserts          | a structural relation             | a behavioural relation                         |
| Who writes it            | the matching pass (opt-in)        | the developer                                  |
| Source of truth          | the call graph                    | the intended behaviour; the body is evidence   |
| How it goes wrong        | a stale copy                      | a promise the code does not keep               |
| What a tool can do       | derive, rewrite, report drift     | verify a subset, report mismatch, suggest      |

They are complementary: the pass makes structural facts durable, and can make behavioural claims
trustworthy by checking them.

### 14.3 What codebuddy can do with `@Contract`

Three things, in increasing ambition.

**1. Use contracts as an input to the matching pass.** § 7.2 has to tell the workhorse call from the
wrapper calls. `@Contract` supplies exactly that knowledge:

```java
// the library's declarations
@Contract("null -> fail; _ -> param1")
public static <T> T requireNonNull(T value) { ... }

@Contract("_ -> this")
public Builder with(String name) { ... }

@Contract("_ -> new")
public Thing allocate() { ... }

// so at a call site the matcher may look through these:
T x = requireNonNull(input);    // pass-through: go through it, not to it
Builder b = builder.with(y);    // fluent: not the work
Thing t = allocate();            // allocation: not the work
```

A matcher that understands `param1`, `this` and `new` can look through a pass-through call instead of
reporting it as `ambiguous_delegation`. This is the most immediately useful integration, and it needs no
new annotation — only reading the ones libraries already carry.

**2. Verify the mechanically checkable subset.** A devrig pass can read `@Contract` and the method body and
report:

- a `paramN` / `this` / `new` effect the return statement does not satisfy;
- a `fail` clause with no throw under that argument condition;
- a `null` / `!null` effect on a branch that returns the opposite;
- `pure = true` on a method that writes a field, mutates a parameter, or calls a non-pure method;
- a `mutates` element naming something the body does not mutate, or omitting something it does;
- a null-marked (`@NullMarked` / `@NonNull`) return on a path that returns null, as far as a shallow walk
  can see.

Full data-flow inference is the IDE's job; a pass that claims more than it can prove is worse than none.
The output is DEC-022's format, and the repair is in the source or the annotation — never in a generated
file.

**3. Suggest the clauses the body makes obvious.** For a body that is a single return or a
null-check-and-return, the pass can report `suggested-contract: "null -> null"` and let a human add it.
Writing it automatically would be the tier-3 problem of § 8 again: a behavioural claim the pass cannot
fully prove, written into a developer-owned declaration. Suggest, do not write.

### 14.4 Expanding the concept

The expansion is not a longer `@Contract` string. It is to treat "an annotation a tool reads" as one
category with two halves:

- **Derived contracts** — the pass is the author; the source of truth is the code's structure. The § 13
  catalogue: `@Workhorse`, `@ConfigKey`, `@Emits`, `@TestedBy`, `@PartOf`.
- **Declared contracts** — the developer is the author; the pass is the verifier. `@Contract`, `@NotNull`,
  `@Blocking`, and any project annotation whose meaning a check can test.

The useful additions are the checkable ones:

| Claim                          | Existing carrier                    | Checkable from source?                             |
| ------------------------------ | ----------------------------------- | -------------------------------------------------- |
| no visible side effects        | `@Contract(pure = true)`            | yes, conservatively (writes, non-pure calls)       |
| which argument is mutated      | `@Contract(mutates = "...")`        | yes, conservatively                                |
| returns an argument or `this`  | `@Contract("... -> paramN")`        | yes                                                |
| throws on null                 | `@Contract("null -> fail")`         | yes                                                |
| non-null return                | JSpecify `@NullMarked` / `@NonNull` | partially (shallow paths)                          |
| value range                    | `@Range`                            | partially (literal returns)                        |
| blocks the calling thread      | `@Blocking` / `@NonBlocking`        | yes, as propagation over the call graph            |
| return value must be used      | `@CheckReturnValue`                 | yes (ignored return sites)                         |
| thread safety                  | JSR-305 `@ThreadSafe` (dormant)     | no, not from source alone                          |
| idempotence                    | none standard                       | not in general                                     |
| performance / complexity       | none                                | no                                                 |

Two rules for the expansion:

1. **Do not extend JetBrains' string grammar.** A clause IntelliJ does not parse is ignored or makes the
   IDE's analysis wrong, and a string cannot be type-checked. New claims get new annotation types with
   Java-typed elements.
2. **Only accept claims a pass can hold the code to.** A declared annotation no tool verifies is a comment
   that looks like a contract; a wrong one is worse than none (§ 9.1 rule 7).

### 14.5 Incorporating it into JCodeBuddy itself

There are two concrete places the idea lands, beyond the pass:

- **Generated builders and accessors.** A generator that emits `withX(...) { return this; }` can annotate
  it `@Contract("_ -> this")`, and a generated getter that never returns null can carry `@NotNull`.
  Committed generated source is source like any other, and the `CLASS` retention means an IDE reading the
  consuming project's classes gets the same analysis it would from hand-written code. The generator is
  another author of declared contracts, and its output is visible to the same tools.
- **The metadata and the call graph.** A contract is a fact about a method the call graph already
  records. Recording `pure`, `null` handling and `fail` alongside it turns "is this safe to move out of a
  loop?" and "can this be called without a transaction?" into queries over metadata rather than reading
  each body.

### 14.6 The unified picture

One pass, two verbs:

- **derive** (structural): the pass writes the annotation; the developer opts in by its presence.
- **verify** (behavioural): the developer writes the annotation; the pass checks it and reports.

Both use the same report format, the same "report, never guess", and the same rule that a claim must be
true in the source rather than only in the annotation. That is the general form of the idea this document
started with: **the annotation is the signpost; the pass is what makes the signpost mean something.**

### 14.7 Nullability: JSpecify is the current default

Nullness is the one contract question that has stopped being a per-project choice. Since JSpecify 1.0
(July 2024; 1.0.1 is the current release) there is a vendor-neutral annotation set in
`org.jspecify.annotations`:

| Annotation      | Where                                                    | Meaning                                               |
| --------------- | -------------------------------------------------------- | ----------------------------------------------------- |
| `@Nullable`     | any type use                                             | this usage may be null                                |
| `@NonNull`      | any type use                                             | this usage is not null (rare inside a marked scope)   |
| `@NullMarked`   | package, type, method, constructor, module               | unannotated type uses are non-null by default         |
| `@NullUnmarked` | package, type, method, constructor                       | the escape hatch for legacy code                      |

```java
// package-info.java
@NullMarked
package com.example.user;

// UserService.java
@Nullable User findUser(UserId id) { ... }
void rename(User user, @Nullable String reason) { ... }
```

Why this is the default to adopt:

- **It is the cross-tool standard, not an IDE feature.** The four annotations are finalized; the project's
  members include Google, JetBrains, Oracle, Meta, Microsoft, Uber, Sonar, Broadcom (Spring), Square, PMD
  and EISOP. Spring Framework 7 / Spring Boot 4, Guava 33.4.4, Truth, Log4j, Caffeine and Gradle 9 APIs
  use it; IntelliJ IDEA 2025.2 reads JSpecify as a first-class framework; Kotlin reads it when analyzing
  Java; NullAway/Error Prone and the Checker Framework understand it.
- **It retires the older choices for new code.** JSR-305 is dormant; JetBrains' `@NotNull`/`@Nullable` are
  IDE annotations with no cross-tool specification; Checker Framework annotations remain for richer
  checker-specific contracts. Adding a second nullness vocabulary is the problem JSpecify exists to end.
- **It is type-use.** `List<@Nullable String>`, `Map.@Nullable Entry`, `String @Nullable []` — the placement
  says which type, not just which declaration, may be null.
- **`@NullMarked` makes the quiet case the default.** Mark the package (or class) once; leave non-null
  unannotated; write `@Nullable` only at the exceptions. `@NullUnmarked` wraps legacy code you have not
  converted. A module-level `@NullMarked` only helps users on the module path — jar consumers on the class
  path need package or class marking.
- **Retention is `RUNTIME` and the jar is tiny.** JSpecify recommends keeping it on the runtime classpath
  rather than `provided` or `optional`. It is a declaration, not wiring.

What this changes in this document:

- **The pass reads JSpecify; it never derives it.** Whether a return may be null is an API decision,
  checked by dataflow tools. The pass uses `@Nullable` / `@NonNull` / `@NullMarked` as inputs to the
  contract checks (§ 14.3) and to the matcher: a method with a `@Nullable` return cannot satisfy a
  `"!null"` effect, and a pass-through's nullness must agree with its contract.
- **`@Contract` and JSpecify answer different questions.** JSpecify says what the signature allows;
  `@Contract` says what happens for each input (`null -> fail`, `null -> null`). Both are declared; both are
  verified where a pass can.
- **Generated code should speak JSpecify.** A generated accessor that can return null carries `@Nullable`;
  generated types are covered by the project's `@NullMarked` packages. Do not emit JetBrains
  `@NotNull`/`@Nullable` next to it, and do not let a generator infer nullness — it can annotate what it
  knows (a builder returning `this` is non-null), not what dataflow knows.
- **Adopt incrementally.** Add the dependency, mark new packages `@NullMarked`, wrap legacy with
  `@NullUnmarked`, and let NullAway (or the IDE) fail the build on new violations. A big-bang migration is
  the one way to make the adoption die.

For JCodeBuddy itself the recommendation is the same: depend on `org.jspecify:jspecify:1.0.1` normally,
mark packages `@NullMarked` as they are touched, and have the index read the annotations. The tree already
has one JSpecify import (`TreeQueries`, through OpenRewrite's transitive dependency); making the dependency
direct and adding `@NullMarked` package-info files is the first step. The alternative is to keep writing
IDE-specific nullness annotations and remain the one project an analyzer cannot check.

### 14.8 The typed annotations to add

The typed-annotation idea is not "one annotation with a kind enum" (§ 13.4). It is one annotation per
claim, with elements whose Java types carry the facts, so the compiler helps and the reader sees the word.

- **Derived markers** (the pass writes, the developer opts in by presence): `SOURCE` retention. They are
  not in the class file, so no framework can scan them (DEC-019), and the committed source is the artifact.
- **Declared contracts** (the developer writes, the pass verifies): whatever the standard uses — JSpecify is
  `RUNTIME` and should ship; JetBrains `@Contract` is `CLASS`.
- **No annotation for a claim the pass cannot check** (§ 14.4 rule 2).

The derived prototypes, in a leaf module (no dependencies; the home is open question 2 in § 11):

```java
// jcodebuddy-annotations: derived markers, SOURCE retention
@Documented @Retention(RetentionPolicy.SOURCE) @Target(ElementType.METHOD)
public @interface Workhorse {
    /** The entry label; maintained by the pass. Empty means "derive it". */
    String value() default "";

    /** Optional entry class; maintained when present. */
    Class<?> entry() default Object.class;
}

@Documented @Retention(RetentionPolicy.SOURCE) @Target(ElementType.FIELD)
public @interface ConfigKey {
    /** The property key; maintained by the pass. */
    String value() default "";
}

@Documented @Retention(RetentionPolicy.SOURCE) @Target(ElementType.METHOD)
public @interface Emits {
    /** Event, metric and audit names; maintained by the pass. */
    String[] value() default {};
}

@Documented @Retention(RetentionPolicy.SOURCE) @Target(ElementType.METHOD)
public @interface TestedBy {
    /** Test classes that call this method; maintained by the pass. */
    Class<?>[] value() default {};
}

@Documented @Retention(RetentionPolicy.SOURCE) @Target(ElementType.METHOD)
public @interface PartOf {
    /** The public entry this helper belongs to; maintained by the pass. */
    String value() default "";
}
```

Element-type rules:

- the element's Java type is the fact — a `String` key, a `String[]` of names, a `Class<?>[]` of tests, an
  optional `Class<?>` anchor. No `Object`, no `Map`, no free-form text;
- the default makes the bare annotation the opt-in (`@Workhorse`), and the value is what the pass fills;
- one-to-many facts (`@Emits`, `@TestedBy`) use an array element rather than a repeatable annotation — one
  line in source, and the pass has one declaration to edit;
- `SOURCE` for the derived side; moving one to `CLASS` so jars can carry it is a deliberate decision, not a
  convenience.

Declared contracts should reuse what exists instead of growing the set: JSpecify for nullness, JetBrains
`@Contract`, `@Blocking`/`@NonBlocking`, `@CheckReturnValue`, `@Range`. A new declared annotation is worth
adding only when no standard carries the claim and the pass can verify it — for example a project
precondition:

```java
@RequiresRight("users.read")     // the method performs this check itself
public User loadUser(UserId id) { ... }
```

The pass verifies that the body calls the configured rights check for that right; if it does not, that is a
contract violation, not a stale marker. That is the same shape as `@Contract("null -> fail")`, for a
condition the JVM does not type. It is also the one place the boundary between the two halves is thin: the
annotation is declared, but the evidence is structural.

## See also

- [`AGENTS.md` § 1](../../AGENTS.md) — source-visible, IDE-navigable wiring, the rule this document
  works inside.
- [DEC-019](../architecture/decisions/DEC-019.md) — annotations are markers; transport routing is a direct
  call; the two acceptance tests.
- [DEC-022](../architecture/decisions/DEC-022.md) — refactor-sensitivity, the distinction § 3.2 and § 6
  turn on, and the divergence-reporting format § 7.6 reuses.
- [DEC-029](../architecture/decisions/DEC-029.md) — the class index the pass resolves a receiver type
  through (§ 7.1).
- [DEC-030](../architecture/decisions/DEC-030-openrewrite-source-representation.md) — `SourceReader` /
  `TreeQueries` / `SourceSplicer`, the read and edit contract the pass uses.
- [DEC-035](../architecture/decisions/DEC-035.md) — the generated-code marker vocabulary, and why this
  marker must stay out of it (§ 3.3, § 8.1).
- [DEC-020](../architecture/decisions/DEC-020.md) — cooperative codegen, and the ownership question § 8.1
  answers.
- [DEC-021](../architecture/decisions/DEC-021.md) — the generated-file header used in § 4 G.
- [Cooperative codegen — preserve user tweaks](cooperative-codegen-preserve-user-tweaks.md) — the
  practical reference for the rules § 8.1 applies.
- [Refactor-sensitivity — proposals](dec-022-refactor-sensitivity.md) — the executive summary behind
  DEC-022.
- [JetBrains annotations](https://github.com/JetBrains/java-annotations) — `@Contract`, `@NotNull`, `@Blocking`
  and the family § 14 reads.
- [JSpecify](https://jspecify.dev/) — the nullness standard § 14.7 adopts: `@Nullable`, `@NonNull`,
  `@NullMarked`, `@NullUnmarked`.
- [JSpecify 1.0.0 release](https://jspecify.dev/blog/release-1.0.0/) — the four annotations are finalized.
- [Null-safe applications with Spring Boot 4](https://spring.io/blog/2025/11/12/null-safe-applications-with-spring-boot-4)
  — the 2025 adoption by Spring Framework 7 / Spring Boot 4.
- [IntelliJ IDEA 2025.2 — JSpecify](https://www.jetbrains.com/idea/whatsnew/2025-2/) — JSpecify as a
  first-class nullability framework.
- [NullAway](https://github.com/uber/NullAway) — the Error Prone–based nullness checker that enforces the
  annotations at build time.
