/**
 * The cycle and compile-plan model: everything the dependency-cycles page and the parallel-compile planner
 * derive from JCodeBuddy's class index.
 *
 * <p>This module is deliberately **pure**: no DOM, no `window`, no `fetch`, no `node:fs`. It takes already
 * fetched index documents and returns plain data, so the same code runs in the page bundle, in
 * `scripts/compile-plan.js`, and in `bun test` without a browser or a fixture server. P1.2 of
 * [`plans/ecj-parallel-compile.md`](../../../plans/ecj-parallel-compile.md) is the extraction: the page used
 * to carry this code, and the planner needed the same graph.</p>
 *
 * <h2>Two views of the same input</h2>
 *
 * <p>{@link buildModel} is the page's view: a type-level graph, its strongly connected components, the simple
 * loops inside them, fan-in/fan-out and compile layers. It resolves names from each file's imports, its
 * relations and its member types.</p>
 *
 * <p>{@link plan} is the planner's view (P1.3): a **compilation-unit** graph (a unit is one source file),
 * whose edges come from the resolved reference table `type-refs.json` rather than from an import heuristic —
 * so an edge exists when a reference actually resolved to a type in the index, and an unresolved or external
 * reference contributes no edge and is counted instead. On top of that graph it computes SCCs, per-module
 * layers and dependency-ordered groups, which is the thing a parallel compiler schedules.</p>
 *
 * <p>The inputs are the shapes the page's `fetchIndex` produces, so both functions take the same array:
 * `{ index, imports, typeRefs?, moduleName, modulePrefix }`, where `index` is a parsed `classes.json`,
 * `imports` its `imports.json` sidecar (`path → import lines`) and `typeRefs` an optional parsed
 * `type-refs.json`. `plan` requires `typeRefs`: a compile plan must not be computed from a heuristic.</p>
 */

// ── shared helpers ────────────────────────────────────────────────────────────────────────────────

/**
 * A written type name reduced to the type it names: generics, array brackets and annotations stripped,
 * whitespace collapsed. The one normalisation both views use, so a name compares the same way everywhere.
 */
export function normalizeType(type) {
  if (!type) return ''
  return String(type).trim()
    .replace(/<.*>/g, '')
    .replace(/\[\]/g, '')
    .replace(/^@[\w.]+\s*/, '')
    .replace(/\s+/g, ' ')
}

/**
 * Tarjan's SCCs over one graph, in the order the algorithm closes them.
 *
 * <p>Shared by both views so the page and the planner cannot disagree about what a cycle is: one
 * implementation of Tarjan, called twice with different graphs.</p>
 *
 * @param nodes keys of the graph (a Map or a Set, iterated for node order)
 * @param edges node → Set of targets; a target that is not a node is ignored, never invented
 */
export function stronglyConnectedComponents(nodes, edges) {
  let index = 0
  const indexes = new Map()
  const low = new Map()
  const onStack = new Set()
  const stack = []
  const components = []
  const visit = (node) => {
    indexes.set(node, index)
    low.set(node, index)
    index++
    stack.push(node)
    onStack.add(node)
    for (const target of edges.get(node) || []) {
      if (!nodes.has(target)) continue
      if (!indexes.has(target)) {
        visit(target)
        low.set(node, Math.min(low.get(node), low.get(target)))
      } else if (onStack.has(target)) {
        low.set(node, Math.min(low.get(node), indexes.get(target)))
      }
    }
    if (low.get(node) === indexes.get(node)) {
      const component = []
      let current
      do {
        current = stack.pop()
        onStack.delete(current)
        component.push(current)
      } while (current !== node)
      components.push(component)
    }
  }
  for (const node of nodes.keys()) if (!indexes.has(node)) visit(node)
  return components
}

/**
 * The simple loops through {@code component}: a depth-first walk that only leaves a node in the component's
 * own order, capped so a pathological SCC cannot hang the page.
 */
export function findSimpleCycles(component, edges, limit = 300) {
  const order = new Map(component.map((fqn, index) => [fqn, index]))
  const loops = []
  let truncated = false
  const visit = (start, current, path, visited) => {
    for (const target of edges.get(current) || []) {
      const targetIndex = order.get(target)
      if (targetIndex === undefined) continue
      if (target === start) {
        if (path.length > 1) {
          loops.push([...path])
          if (loops.length >= limit) {
            truncated = true
            return true
          }
        }
        continue
      }
      if (targetIndex < order.get(start) || visited.has(target)) continue
      visited.add(target)
      path.push(target)
      if (visit(start, target, path, visited)) return true
      path.pop()
      visited.delete(target)
    }
    return false
  }
  for (let index = 0; index < component.length && !truncated; index++) {
    const start = component[index]
    visit(start, start, [start], new Set([start]))
  }
  return { loops, truncated }
}

/**
 * The SCC condensation in topological order: each layer holds the components whose dependencies are all in
 * earlier layers, so a layer can be built after the previous one and the components inside it in parallel.
 */
export function buildLayers(components, edges) {
  const componentOf = new Map()
  components.forEach((component, index) => component.forEach((node) => componentOf.set(node, index)))
  const dependencies = components.map(() => new Set())
  const dependents = components.map(() => new Set())
  for (const [from, targets] of edges) {
    for (const to of targets) {
      const a = componentOf.get(from)
      const b = componentOf.get(to)
      if (a === undefined || b === undefined || a === b) continue
      dependencies[b].add(a)
      dependents[a].add(b)
    }
  }
  const remaining = dependencies.map((set) => set.size)
  let ready = components.map((_, index) => index).filter((index) => remaining[index] === 0)
  const layers = []
  while (ready.length > 0) {
    layers.push(ready)
    const next = []
    for (const component of ready) {
      for (const dependent of dependents[component]) {
        remaining[dependent]--
        if (remaining[dependent] === 0) next.push(dependent)
      }
    }
    ready = next
  }
  return layers.map((layer) => layer.flatMap((index) => components[index]))
}

function groupKey(node, mode) {
  if (mode === 'module') return node.module
  if (mode === 'packages') return `${node.module}:${node.package || '(default)'}`
  return node.fqn
}

function groupLabel(node, mode) {
  if (mode === 'module') return node.module
  if (mode === 'packages') return node.package || '(default)'
  return node.fqn
}

function transitiveCounts(nodes, edges) {
  const order = new Map([...nodes.keys()].map((key, index) => [key, index]))
  const adjacency = [...nodes.keys()].map((key) => [...(edges.get(key) || [])]
    .map((target) => order.get(target)).filter((index) => index !== undefined))
  const marks = new Int32Array(nodes.size)
  const counts = new Map()
  let stamp = 0
  const stack = []
  for (const [start, startIndex] of order) {
    stamp++
    stack.length = 0
    for (const target of adjacency[startIndex]) stack.push(target)
    let count = 0
    while (stack.length > 0) {
      const current = stack.pop()
      if (marks[current] === stamp) continue
      marks[current] = stamp
      if (current === startIndex) continue
      count++
      for (const target of adjacency[current]) stack.push(target)
    }
    counts.set(start, count)
  }
  return counts
}

/**
 * The page's model: the type graph, its SCCs and their loops, fan-in/fan-out, boundaries and compile layers.
 *
 * <p>The returned object is what the page renders. It also carries {@code graph} — the type-level nodes and
 * edges it built — because {@link plan} needs the same type→file mapping and the page pays for the build
 * once; nothing in the page reads it.</p>
 */
export function buildModel(models, title, mode = 'classes') {
  const nodes = new Map()
  const byFile = new Map()
  for (const model of models) {
    for (const [fqn, entry] of Object.entries(model.index.classes)) {
      const node = {
        fqn,
        module: model.moduleName,
        modulePrefix: model.modulePrefix,
        path: entry.path || '',
        line: entry.line || 0,
        kind: entry.kind || 'type',
        package: fqn.includes('.') ? fqn.slice(0, fqn.lastIndexOf('.')) : '',
        imports: model.imports[entry.path] || [],
        entry,
      }
      nodes.set(fqn, node)
      const key = `${model.moduleName}|${entry.path}`
      if (!byFile.has(key)) byFile.set(key, [])
      byFile.get(key).push(node)
    }
  }

  const edges = new Map([...nodes.keys()].map((fqn) => [fqn, new Set()]))
  const resolveName = (name, from) => {
    const type = normalizeType(name)
    if (!type) return null
    if (nodes.has(type)) return type
    const simple = type.includes('.') ? type.slice(type.lastIndexOf('.') + 1) : type
    for (const imported of from.imports) {
      const match = /^import\s+(?:static\s+)?([\w.]+)\s*;/.exec(imported)
      if (!match) continue
      if (match[1] === type || match[1].endsWith('.' + simple)) return nodes.has(match[1]) ? match[1] : null
    }
    const samePackage = `${from.package}.${simple}`
    return nodes.has(samePackage) ? samePackage : null
  }

  for (const fileNodes of byFile.values()) {
    const from = fileNodes[0]
    for (const imported of from.imports) {
      const match = /^import\s+(?:static\s+)?([\w.]+)\s*;/.exec(imported)
      if (match && nodes.has(match[1])) {
        for (const node of fileNodes) if (node.fqn !== match[1]) edges.get(node.fqn).add(match[1])
      }
    }
    for (const node of fileNodes) {
      for (const relation of node.entry.relations || []) {
        const target = resolveName(relation.name, node)
        if (target && target !== node.fqn) edges.get(node.fqn).add(target)
      }
      for (const member of node.entry.members || []) {
        const target = resolveName(member.type, node)
        if (target && target !== node.fqn) edges.get(node.fqn).add(target)
        for (const parameter of member.parameters || []) {
          const parameterTarget = resolveName(parameter.type, node)
          if (parameterTarget && parameterTarget !== node.fqn) edges.get(node.fqn).add(parameterTarget)
        }
      }
    }
  }

  const edgeWeights = new Map()
  for (const [from, targets] of edges) for (const to of targets) edgeWeights.set(`${from}\u0000${to}`, 1)
  const weightOf = (from, to) => edgeWeights.get(`${from}\u0000${to}`) || 1

  // The raw type graph, before any grouping: a caller that needs the types rather than their groups.
  const rawGraph = { nodes, edges }

  let graphNodes = nodes
  let graphEdges = edges
  if (mode !== 'classes') {
    const classToGroup = new Map()
    graphNodes = new Map()
    for (const node of nodes.values()) {
      const key = groupKey(node, mode)
      classToGroup.set(node.fqn, key)
      const existing = graphNodes.get(key)
      if (existing) {
        existing.members++
      } else {
        graphNodes.set(key, {
          fqn: key,
          label: groupLabel(node, mode),
          module: mode === 'module' ? node.module : '',
          kind: mode,
          members: 1,
        })
      }
    }
    graphEdges = new Map([...graphNodes.keys()].map((key) => [key, new Set()]))
    const groupWeights = new Map()
    for (const [from, targets] of edges) {
      const fromKey = classToGroup.get(from)
      for (const to of targets) {
        const toKey = classToGroup.get(to)
        if (!fromKey || !toKey || fromKey === toKey) continue
        graphEdges.get(fromKey).add(toKey)
        const key = `${fromKey}\u0000${toKey}`
        groupWeights.set(key, (groupWeights.get(key) || 0) + 1)
      }
    }
    for (const [key, weight] of groupWeights) edgeWeights.set(key, weight)
  }

  const components = stronglyConnectedComponents(graphNodes, graphEdges)

  const cycles = components
    .filter((component) => component.length > 1)
    .map((component) => {
      const members = new Set(component)
      const internal = []
      for (const from of component) {
        for (const to of graphEdges.get(from) || []) {
          if (members.has(to)) internal.push({ from, to, weight: weightOf(from, to) })
        }
      }
      const { loops, truncated } = findSimpleCycles(component, graphEdges)
      const participation = new Map()
      for (const loop of loops) {
        for (let at = 0; at < loop.length; at++) {
          const from = loop[at]
          const to = loop[(at + 1) % loop.length]
          const key = `${from}\u0000${to}`
          participation.set(key, (participation.get(key) || 0) + 1)
        }
      }
      return {
        nodes: component.sort().map((key) => {
          const node = graphNodes.get(key)
          return {
            fqn: key,
            label: node.label || key,
            module: node.module,
            kind: node.kind,
            line: node.line || 0,
            members: node.members,
          }
        }),
        edges: internal,
        cutEdges: [...internal]
          .map((edge) => ({ ...edge, loops: participation.get(`${edge.from}\u0000${edge.to}`) || 0 }))
          .sort((left, right) => left.weight - right.weight || left.loops - right.loops),
        loops,
        loopsTruncated: truncated,
      }
    })
    .sort((left, right) => right.nodes.length - left.nodes.length)

  const fanIn = new Map([...graphNodes.keys()].map((key) => [key, 0]))
  for (const targets of graphEdges.values()) for (const target of targets) fanIn.set(target, (fanIn.get(target) || 0) + 1)
  const rank = (map) => [...map].sort((left, right) => right[1] - left[1]).slice(0, 20)
    .map(([key, count]) => ({ fqn: key, label: graphNodes.get(key)?.label || key, count }))

  const componentOf = new Map()
  components.forEach((component, componentIndex) => {
    for (const key of component) componentOf.set(key, componentIndex)
  })
  const boundary = []
  for (const [from, targets] of graphEdges) {
    for (const to of targets) {
      if (componentOf.get(from) === componentOf.get(to)) continue
      boundary.push({
        from,
        to,
        fromLabel: graphNodes.get(from)?.label || from,
        toLabel: graphNodes.get(to)?.label || to,
        weight: weightOf(from, to),
      })
    }
  }
  boundary.sort((left, right) => left.weight - right.weight)
  const layers = buildLayers(components, graphEdges).map((layer) => (
    layer.map((key) => ({ fqn: key, label: graphNodes.get(key)?.label || key }))
  ))
  const transitive = transitiveCounts(graphNodes, graphEdges)
  const hubs = [...graphNodes.keys()].map((key) => {
    const node = graphNodes.get(key)
    return {
      fqn: key,
      label: node.label || key,
      kind: node.kind,
      module: node.module,
      direct: graphEdges.get(key)?.size || 0,
      transitive: transitive.get(key) || 0,
    }
  }).sort((left, right) => right.transitive - left.transitive || right.direct - left.direct)
  const labels = Object.fromEntries([...graphNodes].map(([key, node]) => [key, node.label || key]))
  const adjacency = Object.fromEntries([...graphEdges].map(([key, targets]) => [key, [...targets]]))

  return {
    title,
    mode,
    unit: mode === 'classes' ? 'types' : mode === 'module' ? 'modules' : 'packages',
    summary: {
      types: graphNodes.size,
      edges: [...graphEdges.values()].reduce((total, targets) => total + targets.size, 0),
      cycles: cycles.length,
      largest: cycles[0]?.nodes.length ?? 0,
    },
    cycles,
    fanIn: rank(fanIn),
    fanOut: rank(new Map([...graphEdges].map(([key, targets]) => [key, targets.size]))),
    boundary: boundary.slice(0, 40),
    layers,
    hubs,
    labels,
    adjacency,
    graph: rawGraph,
  }
}

// ── the planner's view (P1.3) ─────────────────────────────────────────────────────────────────────

/**
 * The estimate's three constants, in **milliseconds per unit of the noun**: `filesPerMs` is ms per file and
 * `bytesPerMs` is ms per byte, so `overheadMs + filesPerMs * files + bytesPerMs * bytes` is milliseconds.
 *
 * <p>P1.4 asks for three constants fitted from P0 and says the bench replaces them with measured numbers.
 * Two one-batch points are measured now (2026-11-27): this repository's `jcodebuddy-core`, 57 files at 305 ms,
 * and a 3,042-file module at 4,446 ms — a slope of 1.39 ms per file and a fixed ~226 ms per ECJ batch. A
 * per-byte cost is still not separable from two points, so `bytesPerMs` stays 0 rather than an invented fit,
 * and the shape is kept so P2's group-size curve can fit all three. The defaults are:</p>
 *
 * <ul>
 *   <li>{@code overheadMs: 226} — fitted from the two measured batches (a group is one batch).</li>
 *   <li>{@code filesPerMs: 1.39} — ms per file, fitted from the same two points. The earlier 3.68 came from
 *       a log that included the benchmark's own overhead, and it over-estimated the 3,042-file module by
 *       2.4× (10.8 s predicted, 4.4 s measured).</li>
 *   <li>{@code bytesPerMs: 0} — not separable from two points; see above.</li>
 * </ul>
 *
 * <p>It is a **planning hint**, clearly labelled as one: it orders groups and estimates a wall time, and the
 * bench's measured numbers replace it. A plan that reads like a measurement would be the confident wrong
 * answer this project keeps rejecting.</p>
 */
export const ESTIMATE_DEFAULTS = Object.freeze({ overheadMs: 226, filesPerMs: 1.39, bytesPerMs: 0 })

/** The plan's defaults; every one is a flag on `scripts/compile-plan.js plan`, named in its help. */
export const PLAN_DEFAULTS = Object.freeze({
  maxGroups: 200,
  minGroupFiles: 25,
  maxGroupFiles: 400,
  maxScc: 200,
  ...ESTIMATE_DEFAULTS,
})

/**
 * The compile plan for a set of indexed modules — P1.3 and P1.4.
 *
 * <h3>Units, not types</h3>
 * <p>A unit is a **compilation unit**: one source file ({@code classes.json}'s {@code path}), however many
 * types it declares. An edge {@code A → B} means A's file depends on B's file, taken from
 * {@code type-refs.json}: {@code owner} FQN → {@code reference.resolved} with status {@code RESOLVED}, and
 * the target must be a type this index set declares. A reference to a JDK or library type resolves through
 * its import but has no unit here, so it contributes **no edge** and is counted as an external reference. A
 * same-file reference is a self-edge: dropped, and counted.</p>
 *
 * <h3>Layers</h3>
 * <p>An SCC of the unit graph cannot be split by scheduling — its members are mutually dependent — so the
 * layers are computed on the **condensation**: {@code layer(component) = 0} when it has no dependency,
 * otherwise {@code 1 + max(layer(dep))}. Every unit of one SCC shares its layer, which is the honest answer:
 * they compile together.</p>
 *
 * <h3>Groups</h3>
 * <p>Inside one layer, SCCs are bin-packed (LPT, largest first, by source bytes) into groups of at most
 * {@code maxGroupFiles}; then a group below {@code minGroupFiles} is merged into a neighbour in the same
 * layer when that neighbour still fits. An SCC is never split. An SCC larger than {@code maxScc} becomes its
 * own group and is reported in {@code needsStubs} (P2.3 tries signature stubs for it); an SCC larger than
 * {@code maxGroupFiles} but not {@code maxScc} also becomes its own group, because splitting it would be a
 * lie — the group table shows its size against the cap.</p>
 *
 * <h3>What it refuses</h3>
 * <p>{@code plan} fails rather than returning a plan that cannot be executed: a type declared by two units, a
 * unit in two groups, a unit in no group, or a same-module dependency on a group in the same or a later
 * layer. Cross-module dependencies are not ordered here — that is P2.1's module scheduling — and the count
 * is reported so P2.1 has the number.</p>
 *
 * @param models  the indexed modules (`{ index, typeRefs, moduleName, files? }`); {@code typeRefs} is
 *                required, because a compile edge must be a resolved reference, never an import heuristic,
 *                and {@code files} (the indexer's {@code module.json}) is what makes a file that declares no
 *                type a unit of the plan
 * @param options see {@link PLAN_DEFAULTS}; keys it does not know are ignored deliberately, so a newer
 *                caller's option does not break an older one
 */
export function plan(models, options = {}) {
  const settings = { ...PLAN_DEFAULTS, ...options }
  for (const [name, value] of Object.entries({
    maxGroups: settings.maxGroups,
    maxGroupFiles: settings.maxGroupFiles,
    maxScc: settings.maxScc,
  })) {
    if (!Number.isInteger(value) || value < 1) throw new Error(`plan: ${name} must be a positive integer, got ${value}`)
  }
  if (!Number.isInteger(settings.minGroupFiles) || settings.minGroupFiles < 1) {
    throw new Error(`plan: minGroupFiles must be a positive integer, got ${settings.minGroupFiles}`)
  }
  if (settings.minGroupFiles > settings.maxGroupFiles) {
    throw new Error(`plan: minGroupFiles (${settings.minGroupFiles}) is larger than maxGroupFiles `
      + `(${settings.maxGroupFiles}), so no group could satisfy both`)
  }

  const ordered = [...(models || [])]
    .map((model, order) => ({ model, order }))
    .sort((left, right) => String(left.model.moduleName).localeCompare(String(right.model.moduleName))
      || left.order - right.order)
    .map((entry) => entry.model)

  // ── units and the unit graph ─────────────────────────────────────────────────────────────────
  const units = new Map()
  const typeToUnit = new Map()
  const typeToUnitByModule = new Map()
  const duplicateDeclarations = new Map()
  const sameModuleDuplicates = []
  let ambiguousSites = 0
  const unreadablePackages = new Set()
  let indexBytes = 0
  const moduleStats = new Map()
  for (const model of ordered) {
    const moduleName = String(model.moduleName)
    if (Number.isFinite(model.indexBytes)) indexBytes += model.indexBytes
    for (const packageName of model.unreadablePackages || []) {
      // A file the indexer could not parse: its types are missing from the graph, so its package is carried
      // forward instead of its name — the report says which area is under-measured, not which file.
      unreadablePackages.add(`${moduleName}: ${packageName || '(default)'}`)
    }
    const stats = moduleStats.get(moduleName)
      || {
        files: 0,
        types: 0,
        external: new Set(),
        unresolved: 0,
        // The module's own place in the project and its production roots: `module.json` records both, and an
        // executor needs them to resolve a module-relative unit path back to a file. An empty string is the
        // project root itself for a single-module project, and is kept rather than defaulted away.
        root: typeof model.root === 'string' ? model.root : moduleName,
        sourceRoots: Array.isArray(model.sourceRoots) ? [...model.sourceRoots] : [],
      }
    moduleStats.set(moduleName, stats)
    for (const [fqn, entry] of Object.entries(model.index.classes || {})) {
      const path = entry.path || ''
      const key = `${moduleName}\u0000${path}`
      let unit = units.get(key)
      if (!unit) {
        unit = {
          key,
          module: moduleName,
          path,
          // The package, never the path or the type: a report may name the area a group covers, and the
          // project's own file and type names do not leave it.
          packageName: packageOfPath(path, stats.sourceRoots),
          bytes: Number.isFinite(entry.size) ? entry.size : 0,
          types: [],
        }
        units.set(key, unit)
        stats.files++
      }
      unit.types.push(fqn)
      stats.types++
      // A type is resolved **within its module first**: two modules may each declare the same FQN (alternative
      // implementations, a debug module, a duplicated package), and that is a legal multi-module project — each
      // module compiles on its own. Only a FQN declared twice in the *same* module is broken, and the index
      // writer already refuses that per module; here it is still detected so two indexes for one module cannot
      // slip through.
      const moduleTypes = typeToUnitByModule.get(moduleName) || new Map()
      typeToUnitByModule.set(moduleName, moduleTypes)
      if (moduleTypes.has(fqn)) {
        sameModuleDuplicates.push(`${fqn} in module ${moduleName}`)
      } else {
        moduleTypes.set(fqn, key)
      }
      const declarations = duplicateDeclarations.get(fqn) || []
      declarations.push({ module: moduleName, path })
      duplicateDeclarations.set(fqn, declarations)
    }
    // `module.json` lists every compilation unit the indexer walked, including the ones that declare no type
    // (`package-info.java`, `module-info.java`). Those are compiled into the module's output like any other
    // file, so they are units of the plan; the class index cannot carry them because it is keyed by FQN.
    for (const file of model.files || []) {
      const path = String(file.path || '')
      if (!path) continue
      const key = `${moduleName}\u0000${path}`
      let unit = units.get(key)
      if (!unit) {
        unit = { key, module: moduleName, path, packageName: packageOfPath(path, stats.sourceRoots), bytes: 0, types: [] }
        units.set(key, unit)
        stats.files++
      }
      if (Number.isFinite(file.bytes) && file.bytes >= 0) unit.bytes = file.bytes
    }
  }

  // FQNs declared by exactly one module resolve across modules; a FQN declared by several is ambiguous from
  // another module's point of view — each module's own declaration was found first above — so it contributes
  // no cross-module edge and is counted instead of failing the plan (a multi-module project may legitimately
  // have the same FQN in two modules).
  const ambiguousFqns = new Set()
  for (const [fqn, declarations] of duplicateDeclarations) {
    if (declarations.length === 1) {
      typeToUnit.set(fqn, `${declarations[0].module}\u0000${declarations[0].path}`)
    } else if (new Set(declarations.map((entry) => entry.module)).size > 1) {
      ambiguousFqns.add(fqn)
    }
  }

  const edges = new Map([...units.keys()].map((key) => [key, new Set()]))
  const weights = new Map()
  let selfEdges = 0
  let crossModuleEdges = 0
  let unresolvedSites = 0
  const externalTypes = new Set()
  for (const model of ordered) {
    const moduleName = String(model.moduleName)
    const stats = moduleStats.get(moduleName)
    if (!model.typeRefs || !Array.isArray(model.typeRefs.sites)) {
      throw new Error(`${moduleName}: plan() needs type-refs.json (run the \`index\` step first); a compile `
        + 'plan computed from imports would be a guess about which references resolved')
    }
    for (const site of model.typeRefs.sites) {
      const from = (typeToUnitByModule.get(moduleName) || new Map()).get(site.owner)
      if (!from) continue
      const reference = site.reference || {}
      const resolved = reference.resolved
      if (reference.status !== 'RESOLVED') {
        stats.unresolved++
        unresolvedSites++
        continue
      }
      if (!resolved) {
        // RESOLVED with no FQN is how the extractor records a primitive (`via: "primitive"`): it names no
        // type, so it is neither an edge nor an external reference, and counting it as unresolved would
        // overstate what the index could not resolve.
        continue
      }
      const to = (typeToUnitByModule.get(moduleName) || new Map()).get(resolved)
        ?? typeToUnit.get(resolved)
      if (!to) {
        // A FQN more than one module declares: the referrer does not declare it itself, so there is no honest
        // single target — counted, no edge. (Cross-module ordering is P2.1's job anyway.)
        if (ambiguousFqns.has(resolved)) {
          ambiguousSites++
          continue
        }
        // Resolved, but not a type any indexed module declares (a JDK type, a library, a module that was not
        // indexed): there is no unit to depend on, so no edge — counted, never invented.
        stats.external.add(resolved)
        externalTypes.add(resolved)
        continue
      }
      if (from === to) {
        selfEdges++
        continue
      }
      edges.get(from).add(to)
      const key = `${from}\u0000${to}`
      weights.set(key, (weights.get(key) || 0) + 1)
    }
  }

  // ── per-module SCCs and layers ───────────────────────────────────────────────────────────────
  const unitsOfModule = new Map()
  for (const unit of units.values()) {
    if (!unitsOfModule.has(unit.module)) unitsOfModule.set(unit.module, [])
    unitsOfModule.get(unit.module).push(unit.key)
  }

  const sccRecords = []
  const modulePlans = []
  for (const moduleName of [...unitsOfModule.keys()].sort()) {
    const members = unitsOfModule.get(moduleName)
      .sort((left, right) => unitPath(units, left).localeCompare(unitPath(units, right)))
    // A file that declares no type has no row in the class index, so it has no references in type-refs and no
    // edge in this graph either. It is still a compilation unit of the module, so it is scheduled — but it
    // joins its module's LAST layer: nothing depends on it (it declares nothing), and by the last layer every
    // type a `package-info.java` annotation names has already been compiled.
    const typed = members.filter((key) => unitOf(units, key).types.length > 0)
    const typeLess = members.filter((key) => unitOf(units, key).types.length === 0)
    const moduleNodes = new Set(typed)
    const moduleEdges = new Map(typed.map((key) => [key, new Set()]))
    for (const key of typed) {
      for (const target of edges.get(key)) {
        if (moduleNodes.has(target)) moduleEdges.get(key).add(target)
        else crossModuleEdges++
      }
    }
    const sccs = stronglyConnectedComponents(moduleNodes, moduleEdges)
      .map((component) => component.sort((left, right) => unitPath(units, left).localeCompare(unitPath(units, right))))
      .sort((left, right) => unitPath(units, left[0]).localeCompare(unitPath(units, right[0])))
    // Incoming edges per unit, so an SCC's `entryEdges` ("dependencies from outside into the SCC") is a sum
    // over its members rather than a second scan of the whole module graph per SCC.
    const incoming = new Map(typed.map((key) => [key, []]))
    for (const [from, targets] of moduleEdges) {
      for (const to of targets) incoming.get(to).push(from)
    }
    sccs.forEach((component, sccIndex) => {
      const unitSet = new Set(component)
      let internalEdges = 0
      let entryEdges = 0
      let bytes = 0
      for (const key of component) {
        bytes += unitOf(units, key).bytes
        for (const target of moduleEdges.get(key)) {
          if (unitSet.has(target)) internalEdges++
        }
        for (const source of incoming.get(key)) {
          if (!unitSet.has(source)) entryEdges++
        }
      }
      sccRecords.push({
        module: moduleName,
        index: sccIndex,
        size: component.length,
        internalEdges,
        entryEdges,
        bytes,
        units: component,
      })
    })

    // The condensation: which component depends on which. Its edges point the same way as the unit edges.
    const sccOfUnit = new Map()
    sccs.forEach((component, sccIndex) => component.forEach((key) => sccOfUnit.set(key, sccIndex)))
    const componentEdges = new Map(sccs.map((_, sccIndex) => [sccIndex, new Set()]))
    for (const [from, targets] of moduleEdges) {
      for (const to of targets) {
        const a = sccOfUnit.get(from)
        const b = sccOfUnit.get(to)
        if (a !== b) componentEdges.get(a).add(b)
      }
    }
    const dependents = new Map(sccs.map((_, sccIndex) => [sccIndex, []]))
    for (const [from, targets] of componentEdges) {
      for (const to of targets) dependents.get(to).push(from)
    }
    const remaining = sccs.map((_, sccIndex) => componentEdges.get(sccIndex).size)
    let ready = sccs.map((_, sccIndex) => sccIndex).filter((sccIndex) => remaining[sccIndex] === 0)
    const layerOfScc = new Map()
    let layer = 0
    while (ready.length > 0) {
      for (const sccIndex of ready) layerOfScc.set(sccIndex, layer)
      const next = new Set()
      for (const sccIndex of ready) {
        for (const dependent of dependents.get(sccIndex)) {
          remaining[dependent]--
          if (remaining[dependent] === 0) next.add(dependent)
        }
      }
      ready = [...next].sort((left, right) => left - right)
      layer++
    }
    if (layerOfScc.size !== sccs.length) {
      // The condensation of SCCs is acyclic; if this ever fires, the SCC step is broken and a silent partial
      // layer table would hide it behind a plausible plan.
      throw new Error(`${moduleName}: ${sccs.length - layerOfScc.size} component(s) never reached a layer`)
    }
    const lastLayer = layerOfScc.size === 0 ? 0 : Math.max(...layerOfScc.values())
    modulePlans.push({ module: moduleName, sccs, layerOfScc, typeLess, lastLayer })
  }

  // ── groups inside each layer ─────────────────────────────────────────────────────────────────
  const groups = []
  const needsStubs = []
  for (const modulePlan of modulePlans) {
    const byLayer = new Map()
    modulePlan.sccs.forEach((component, sccIndex) => {
      const layer = modulePlan.layerOfScc.get(sccIndex)
      if (!byLayer.has(layer)) byLayer.set(layer, [])
      byLayer.get(layer).push(sccIndex)
    })
    for (const layer of [...byLayer.keys()].sort((left, right) => left - right)) {
      const sccIndexes = byLayer.get(layer)
      const components = sccIndexes.map((sccIndex) => modulePlan.sccs[sccIndex])
      for (const packed of packGroups(components, sccIndexes, units, settings)) {
        const stubs = packed.sccIndexes.length === 1 && packed.files > settings.maxScc
        const group = {
          module: modulePlan.module,
          layer,
          units: packed.units,
          sccIndexes: packed.sccIndexes,
          files: packed.files,
          bytes: packed.bytes,
          kind: stubs ? 'stubs' : packed.sccIndexes.length === 1 ? 'scc' : 'mixed',
        }
        groups.push(group)
        if (stubs) needsStubs.push(group)
      }
    }
    if (modulePlan.typeLess.length > 0) {
      // Files that declare no type join the module's last layer; see the `typed`/`typeLess` split above.
      groups.push({
        module: modulePlan.module,
        layer: modulePlan.lastLayer,
        units: modulePlan.typeLess,
        sccIndexes: [],
        files: modulePlan.typeLess.length,
        bytes: modulePlan.typeLess.reduce((total, key) => total + unitOf(units, key).bytes, 0),
        kind: 'files',
      })
    }
  }

  // `--max-groups` is the plan report's bound (§ 4.3, at most 200 groups). It is met by **failing**, never by
  // dropping units or by splitting an SCC: a plan that silently left a file out would compile a module that is
  // missing classes. A group is never larger than the cap either, so the only lever that fits a real module
  // into fewer groups is a larger `--max-group-files` (fewer, bigger groups) — the message names both.
  if (groups.length > settings.maxGroups) {
    throw new Error(`plan: ${groups.length} groups exceed --max-groups ${settings.maxGroups}; raise `
      + `--max-groups (report every group) or raise --max-group-files (currently `
      + `${settings.maxGroupFiles}; fewer, larger groups)`)
  }

  // ── ids, dependency edges, estimates ────────────────────────────────────────────────────────
  const buckets = new Map()
  for (const group of groups) {
    const key = `${group.module}\u0000${group.layer}`
    if (!buckets.has(key)) buckets.set(key, [])
    buckets.get(key).push(group)
  }
  for (const bucket of buckets.values()) {
    bucket.sort((left, right) => right.bytes - left.bytes || right.files - left.files
      || groupPath(left, units).localeCompare(groupPath(right, units)))
    bucket.forEach((group, index) => {
      group.id = `${group.module}-L${group.layer}-g${index + 1}`
    })
  }

  const groupOfUnit = new Map()
  for (const group of groups) for (const unit of group.units) groupOfUnit.set(unit, group)
  for (const group of groups) group.dependsOn = new Set()
  for (const [from, targets] of edges) {
    const fromGroup = groupOfUnit.get(from)
    if (!fromGroup) continue
    for (const to of targets) {
      const toGroup = groupOfUnit.get(to)
      if (!toGroup || toGroup === fromGroup || toGroup.module !== fromGroup.module) continue
      fromGroup.dependsOn.add(toGroup.id)
    }
  }

  const estimateOf = (group) => Math.round(settings.overheadMs + settings.filesPerMs * group.files
    + settings.bytesPerMs * group.bytes)
  for (const group of groups) {
    group.estimatedMs = estimateOf(group)
    group.dependsOn = [...group.dependsOn].sort()
  }

  // ── the invariants the P1 gate asserts ─────────────────────────────────────────────────────
  const problems = []
  for (const duplicate of [...new Set(sameModuleDuplicates)].sort()) {
    // Only a duplicate inside ONE module is broken: Java allows one type per name per compilation, and the
    // index writer refuses it. A duplicate across modules is legal (resolved per module above, counted as
    // ambiguous when another module refers to it) and must not fail the plan.
    problems.push(`${duplicate}: two units of one module declare it, so every edge into it is ambiguous`)
  }
  const seenUnits = new Map()
  for (const group of groups) {
    for (const unit of group.units) {
      if (seenUnits.has(unit)) {
        problems.push(`${unitPath(units, unit)} is in two groups: ${seenUnits.get(unit)} and ${group.id}`)
      }
      seenUnits.set(unit, group.id)
    }
  }
  for (const key of [...units.keys()].sort()) {
    if (!seenUnits.has(key)) problems.push(`${unitPath(units, key)} is in no group`)
  }
  const groupById = new Map(groups.map((group) => [group.id, group]))
  for (const group of groups) {
    for (const dependency of group.dependsOn) {
      const target = groupById.get(dependency)
      if (!target) {
        problems.push(`${group.id} depends on ${dependency}, which is not a group`)
        continue
      }
      if (target.layer >= group.layer) {
        problems.push(`${group.id} (layer ${group.layer}) depends on ${target.id} (layer ${target.layer}): `
          + 'a group may only depend on an earlier layer')
      }
    }
  }
  if (problems.length > 0) {
    throw new Error(`the plan is not executable: ${problems.slice(0, 5).join('; ')}`
      + (problems.length > 5 ? ` (and ${problems.length - 5} more)` : ''))
  }

  // ── the report's grouping section (§ 4.3) ──────────────────────────────────────────────────
  const layerIndexes = [...new Set(groups.map((group) => group.layer))].sort((left, right) => left - right)
  const layerTable = layerIndexes.map((layer) => {
    const inLayer = groups.filter((group) => group.layer === layer)
    return {
      layer,
      groups: inLayer.length,
      files: inLayer.reduce((total, group) => total + group.files, 0),
      maxGroupFiles: inLayer.reduce((max, group) => Math.max(max, group.files), 0),
      // Σ_layer max(estimatedMs): a layer can only start when its slowest group is done.
      wallMs: inLayer.reduce((max, group) => Math.max(max, group.estimatedMs), 0),
    }
  })
  const maxParallelWidth = layerTable.reduce((max, layer) => Math.max(max, layer.groups), 0)

  const sizes = {}
  for (const record of sccRecords) sizes[String(record.size)] = (sizes[String(record.size)] || 0) + 1
  const largest = sccRecords
    .filter((record) => record.size > 1)
    .sort((left, right) => right.size - left.size || right.internalEdges - left.internalEdges
      || unitPath(units, left.units[0]).localeCompare(unitPath(units, right.units[0])))
    .slice(0, 10)
    .map((record, position) => {
      const packages = [...new Set(record.units.map((unit) => unitOf(units, unit).packageName
        || '(default)'))].sort()
      return {
        size: record.size,
        internalEdges: record.internalEdges,
        entryEdges: record.entryEdges,
        internalBytes: record.bytes,
        // Packages, not type names: the cycle is in an area of the project, and naming the types would name
        // the files. `packageCount` keeps the summary honest when the first three are not the whole story.
        packages: packages.slice(0, 3),
        packageCount: packages.length,
        ...(position < 3 ? { thinEdges: thinEdgesOf(record, units, edges, weights) } : {}),
      }
    })

  const depth = new Map()
  for (const group of topologicalOrder(groups)) {
    let deepest = 0
    for (const dependency of group.dependsOn) deepest = Math.max(deepest, depth.get(dependency) || 0)
    depth.set(group.id, deepest + 1)
  }
  const criticalPathGroups = depth.size === 0 ? 0 : Math.max(...depth.values())

  const grouped = [...groups].sort((left, right) => left.layer - right.layer
    || right.estimatedMs - left.estimatedMs
    || left.id.localeCompare(right.id))

  return {
    modules: [...moduleStats.keys()].sort().map((name) => {
      const stats = moduleStats.get(name)
      return {
        name,
        // Where the module sits relative to the project, and its production roots — what an executor needs to
        // turn a module-relative unit path back into a file (P3's `CompileGroup`).
        root: stats.root,
        sourceRoots: stats.sourceRoots,
        files: stats.files,
        types: stats.types,
        externalRefs: stats.external.size,
        unresolved: stats.unresolved,
      }
    }),
    graph: {
      units: units.size,
      edges: [...edges.values()].reduce((total, targets) => total + targets.size, 0),
      selfEdges,
      crossModuleEdges,
    },
    scc: {
      count: sccRecords.length,
      cyclicCount: sccRecords.filter((record) => record.size > 1).length,
      sizes: Object.fromEntries(Object.entries(sizes).sort(([left], [right]) => Number(left) - Number(right))),
      largest,
    },
    layers: {
      count: layerTable.length,
      maxParallelWidth,
      table: layerTable,
    },
    groups: grouped.map((group) => ({
      id: group.id,
      module: group.module,
      layer: group.layer,
      kind: group.kind,
      files: group.files,
      bytes: group.bytes,
      // The unit paths are what an executor compiles. They belong in plan.json (the executor's input) and
      // are dropped from report.json (the pasteable artefact, § 4.3), which carries counts only.
      paths: group.units.map((key) => unitPath(units, key)).sort(),
      dependsOn: group.dependsOn,
      estimatedMs: group.estimatedMs,
    })),
    planning: {
      maxGroups: settings.maxGroups,
      minGroupFiles: settings.minGroupFiles,
      maxGroupFiles: settings.maxGroupFiles,
      maxScc: settings.maxScc,
      // Always 0: the cap is met by failing (see above), never by removing a group. The field is in § 4.3's
      // contract, so it is emitted with the answer that is actually true.
      truncatedGroups: 0,
      estimatedWallMs: layerTable.reduce((total, layer) => total + layer.wallMs, 0),
      criticalPathGroups,
      maxParallelWidth,
      needsStubs: [...new Set(needsStubs.map((group) => group.id))].sort(),
      estimate: {
        overheadMs: settings.overheadMs,
        filesPerMs: settings.filesPerMs,
        bytesPerMs: settings.bytesPerMs,
      },
      externalTypes: externalTypes.size,
      unresolvedSites,
      // A FQN declared by more than one module: legal, resolved per module, but a reference to it from a module
      // that does not declare it has no single target, so it contributes no edge and is counted here. The list
      // carries the modules, never a path — the planner's side file has the paths for whoever has to fix it.
      ambiguousTypes: ambiguousFqns.size,
      ambiguousSites,
      duplicateTypes: [...ambiguousFqns].sort().map((fqn) => ({
        fqn,
        modules: [...new Set(duplicateDeclarations.get(fqn).map((entry) => entry.module))].sort(),
      })),
      unreadablePackages: [...unreadablePackages].sort(),
      unreadableCount: unreadablePackages.size,
      // The two volumes a caching decision reads: how much source text the module has, and how much the index
      // tables that describe it weigh. An index kept in RAM or memory-mapped is `indexBytes` per module.
      sourceBytes: [...units.values()].reduce((total, unit) => total + (unit.bytes > 0 ? unit.bytes : 0), 0),
      indexBytes,
    },
  }
}

// ── planner helpers ──────────────────────────────────────────────────────────────────────────────

function unitOf(units, key) {
  return units.get(key)
}

/** A unit's module-relative path: the tie-breaker everywhere, because it is the one stable, unique key. */
function unitPath(units, key) {
  return unitOf(units, key)?.path || String(key)
}

/** The group's smallest unit path — a tie-breaker that does not depend on map iteration order. */
function groupPath(group, units) {
  return group.units.map((key) => unitPath(units, key)).sort()[0] || ''
}

/**
 * LPT bin-packing of one layer's SCCs into groups: largest SCC first, each placed in the group with the
 * fewest bytes that still fits, then a second pass merging groups below the minimum file count.
 *
 * <p>Two things it will not do: split an SCC, and put an SCC bigger than the cap in a group with anything
 * else (it gets a group of its own, which the caller reports).</p>
 *
 * @param components the layer's SCCs, each an array of unit keys
 * @param sccIndexes the SCC index of each component, carried through so the caller does not have to search
 */
function packGroups(components, sccIndexes, units, settings) {
  const entries = components.map((component, localPosition) => {
    let bytes = 0
    for (const key of component) bytes += unitOf(units, key).bytes
    return {
      sccIndex: sccIndexes[localPosition],
      units: [...component],
      files: component.length,
      bytes,
    }
  }).sort((left, right) => right.bytes - left.bytes || right.files - left.files
    || firstPathOf(units, left.units).localeCompare(firstPathOf(units, right.units)))

  const groups = []
  for (const entry of entries) {
    if (entry.files > settings.maxGroupFiles) {
      // An SCC that cannot fit the cap is not split: it becomes its own group, and the group table shows it.
      groups.push({ units: [...entry.units], sccIndexes: [entry.sccIndex], files: entry.files, bytes: entry.bytes })
      continue
    }
    const fitting = groups
      .filter((group) => group.files + entry.files <= settings.maxGroupFiles)
      .sort((left, right) => left.bytes - right.bytes || left.files - right.files
        || firstPathOf(units, left.units).localeCompare(firstPathOf(units, right.units)))
    if (fitting.length === 0) {
      groups.push({ units: [...entry.units], sccIndexes: [entry.sccIndex], files: entry.files, bytes: entry.bytes })
      continue
    }
    const target = fitting[0]
    target.units.push(...entry.units)
    target.sccIndexes.push(entry.sccIndex)
    target.files += entry.files
    target.bytes += entry.bytes
  }

  // Merge a group below the minimum into the neighbour that still fits, smallest group first.
  const belowMinimum = [...groups].sort((left, right) => left.files - right.files || left.bytes - right.bytes
    || firstPathOf(units, left.units).localeCompare(firstPathOf(units, right.units)))
  for (const group of belowMinimum) {
    if (group.files >= settings.minGroupFiles) continue
    if (!groups.includes(group)) continue
    const fitting = groups
      .filter((candidate) => candidate !== group && candidate.files + group.files <= settings.maxGroupFiles)
      .sort((left, right) => left.bytes - right.bytes || left.files - right.files
        || firstPathOf(units, left.units).localeCompare(firstPathOf(units, right.units)))
    if (fitting.length === 0) continue
    const target = fitting[0]
    target.units.push(...group.units)
    target.sccIndexes.push(...group.sccIndexes)
    target.files += group.files
    target.bytes += group.bytes
    groups.splice(groups.indexOf(group), 1)
  }
  return groups
}

function firstPathOf(units, keys) {
  return keys.map((key) => unitPath(units, key)).sort()[0] || ''
}

/**
 * The Java package of a module-relative source path — the only part of a project's layout a report may
 * print (a file name and a type name are its own). The answer is the path below the source root, minus the
 * file name, with `/` as `.`; a file directly under a root is the default package.
 */
function packageOfPath(path, sourceRoots) {
  const roots = sourceRoots && sourceRoots.length > 0 ? sourceRoots : []
  for (const sourceRoot of roots) {
    const prefix = sourceRoot.endsWith('/') ? sourceRoot : `${sourceRoot}/`
    if (path.startsWith(prefix)) {
      return packageBelow(path.slice(prefix.length))
    }
  }
  // No recorded source root (a model built without `module.json`): the conventional `src/<set>/java/` prefix
  // is still a path fact, and stripping it beats printing `src.main.java.a` as a package.
  const conventional = /(?:^|\/)src\/[^/]+\/java\/(.+)$/.exec(path)
  if (conventional) {
    return packageBelow(conventional[1])
  }
  return packageBelow(path)
}

/** The package of a path already below a source root: its directory part, `.`-separated. */
function packageBelow(below) {
  const slash = below.lastIndexOf('/')
  return slash < 0 ? '' : below.slice(0, slash).replace(/\//g, '.')
}

/** The dependencies of one SCC used by exactly one reference — the page's cut candidates, as package pairs. */
function thinEdgesOf(record, units, edges, weights) {
  const members = new Set(record.units)
  const pairs = new Map()
  for (const from of record.units) {
    for (const to of edges.get(from) || []) {
      if (!members.has(to)) continue
      if ((weights.get(`${from}\u0000${to}`) || 1) !== 1) continue
      const fromPackage = unitOf(units, from).packageName || '(default)'
      const toPackage = unitOf(units, to).packageName || '(default)'
      const key = `${fromPackage}\u0000${toPackage}`
      pairs.set(key, (pairs.get(key) || 0) + 1)
    }
  }
  return [...pairs]
    .map(([key, count]) => {
      const [from, to] = key.split('\u0000')
      return { from, to, count }
    })
    .sort((left, right) => left.from.localeCompare(right.from) || left.to.localeCompare(right.to))
    .slice(0, 5)
}

/** Kahn's algorithm over the group graph; the SCC step leaves it acyclic, so this is a topological sort. */
function topologicalOrder(groups) {
  const byId = new Map(groups.map((group) => [group.id, group]))
  const remaining = new Map(groups.map((group) => [group.id, group.dependsOn.length]))
  const dependents = new Map(groups.map((group) => [group.id, []]))
  for (const group of groups) {
    for (const dependency of group.dependsOn) {
      if (dependents.has(dependency)) dependents.get(dependency).push(group.id)
    }
  }
  let ready = groups.filter((group) => remaining.get(group.id) === 0).map((group) => group.id).sort()
  const order = []
  while (ready.length > 0) {
    const id = ready.shift()
    order.push(byId.get(id))
    const next = []
    for (const dependent of dependents.get(id) || []) {
      remaining.set(dependent, remaining.get(dependent) - 1)
      if (remaining.get(dependent) === 0) next.push(dependent)
    }
    ready = [...ready, ...next].sort()
  }
  return order
}




