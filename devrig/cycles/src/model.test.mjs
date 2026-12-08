#!/usr/bin/env bun
/**
 * The model's two views, tested where they are pure functions.
 *
 * <p>P1.2's extraction test is historical (the extracted code was compared against the committed page's model
 * in all three grouping modes, byte for byte); what this file pins is the behaviour the page and the planner
 * depend on from now on:</p>
 *
 * <ul>
 *   <li>{@link buildModel} finds an SCC from the page's own edge sources and layers it;</li>
 *   <li>{@link plan} counts units, edges, self-edges and external references the way P1.3 defines them;</li>
 *   <li>the plan's four invariants hold — one group per unit, no dependency on a same or later layer, an SCC
 *       never split, {@code estimatedWallMs} the sum of layer maxima — including when the group cap forces
 *       merges;</li>
 *   <li>two runs, and a reordered input, give the same plan (the P1 gate's determinism requirement).</li>
 * </ul>
 */
import { describe, expect, test } from 'bun:test'
import { buildModel, ESTIMATE_DEFAULTS, plan } from './model.mjs'

// ── fixtures ─────────────────────────────────────────────────────────────────────────────────────

/** One indexed module: `{ index, typeRefs }` in the shapes the page fetches and the indexer writes. */
function module(name, types, sites = []) {
  const classes = {}
  for (const [fqn, path, size] of types) classes[fqn] = { path, size, kind: 'class' }
  return {
    moduleName: name,
    modulePrefix: name,
    index: { format: 1, module: name, classes },
    imports: {},
    typeRefs: { format: 1, module: name, sites },
  }
}

/** One resolved reference site: the owner type names the resolved type. */
function ref(owner, resolved, status = 'RESOLVED') {
  return { owner, member: '', role: 'return', reference: { written: resolved, resolved, status, via: 'import', arguments: [] } }
}

/** A unit of one module: its type FQN, its file, its size. */
function type(fqn, path, size = 1000) {
  return [fqn, path, size]
}

/** A two-file cycle plus a dependent, an independent file, and one external and one unresolved reference. */
function coreModel() {
  return module('core', [
    type('a.A', 'src/main/java/a/A.java', 2000),
    type('b.B', 'src/main/java/b/B.java', 1000),
    type('c.C', 'src/main/java/c/C.java', 3000),
    type('d.D', 'src/main/java/d/D.java', 500),
  ], [
    ref('a.A', 'b.B'),
    ref('b.B', 'a.A'),
    ref('c.C', 'a.A'),
    ref('c.C', 'java.util.List'),
    { owner: 'c.C', member: '', role: 'return', reference: { written: 'Missing', resolved: null, status: 'UNRESOLVED', via: '', arguments: [] } },
  ])
}

// ── the page's model ────────────────────────────────────────────────────────────────────────────

describe('buildModel', () => {
  test('a mutually referencing pair is one cycle with a shared layer', () => {
    // The page's edge sources are a file's imports, its relations and its member types — not type-refs, which
    // it does not fetch. So the fixture is a relation pair, as the page would read one.
    const page = {
      moduleName: 'core',
      modulePrefix: 'core',
      imports: {},
      index: {
        format: 1,
        module: 'core',
        classes: {
          'a.A': { path: 'a/A.java', size: 2000, kind: 'interface', relations: [{ name: 'b.B', kind: 'extends' }] },
          'b.B': { path: 'b/B.java', size: 1000, kind: 'interface', relations: [{ name: 'a.A', kind: 'extends' }] },
        },
      },
    }

    const model = buildModel([page], 'Dependency cycles')

    expect(model.summary.cycles).toBe(1)
    expect(model.cycles[0].nodes.map((node) => node.fqn)).toEqual(['a.A', 'b.B'])
    expect(model.layers.length).toBe(1)
    expect(model.summary.edges).toBe(2)
    expect(model.graph.nodes.size).toBe(2)
  })
})

// ── the planner ─────────────────────────────────────────────────────────────────────────────────

describe('plan: the unit graph', () => {
  test('a unit is a file, an edge is a resolved reference, and the rest is counted', () => {
    const result = plan([coreModel()])

    expect(result.graph.units).toBe(4)
    expect(result.graph.edges).toBe(3)
    expect(result.graph.selfEdges).toBe(0)
    expect(result.graph.crossModuleEdges).toBe(0)
    expect(result.modules).toEqual([
      { name: 'core', root: 'core', sourceRoots: [], files: 4, types: 4, externalRefs: 1, unresolved: 1 },
    ])
    // The unit paths travel in the plan (the executor compiles them) and not in the pasteable report.
    expect(result.groups.flatMap((group) => group.paths).sort()).toEqual([
      'src/main/java/a/A.java', 'src/main/java/b/B.java', 'src/main/java/c/C.java', 'src/main/java/d/D.java',
    ])
  })

  test('a file that declares no type is still a unit, scheduled into the last layer', () => {
    const indexed = module('m', [type('a.A', 'a/A.java', 100), type('b.B', 'b/B.java', 200)], [ref('a.A', 'b.B')])
    indexed.files = [
      { path: 'a/A.java', bytes: 100 },
      { path: 'b/B.java', bytes: 200 },
      { path: 'a/package-info.java', bytes: 50 },
    ]
    indexed.root = 'm'
    indexed.sourceRoots = ['src/main/java']

    const result = plan([indexed])

    expect(result.graph.units).toBe(3)
    expect(result.modules[0]).toEqual({
      name: 'm',
      root: 'm',
      sourceRoots: ['src/main/java'],
      files: 3,
      types: 2,
      externalRefs: 0,
      unresolved: 0,
    })
    const metadata = result.groups.find((group) => group.kind === 'files')
    expect(metadata).toBeDefined()
    expect(metadata.files).toBe(1)
    expect(metadata.layer).toBe(1)
    expect(result.groups.reduce((total, group) => total + group.files, 0)).toBe(3)
  })

  test('a primitive is resolved-with-no-type: not an edge, not external, not unresolved', () => {
    const model = module('p', [type('a.A', 'a/A.java', 100)], [
      { owner: 'a.A', member: '', role: 'return', reference: { written: 'int', resolved: null, status: 'RESOLVED', via: 'primitive', arguments: [] } },
    ])

    const result = plan([model])

    expect(result.graph.edges).toBe(0)
    expect(result.modules[0]).toMatchObject({ name: 'p', files: 1, types: 1, externalRefs: 0, unresolved: 0 })
  })

  test('an unreadable package is carried as a package, never as a file name', () => {
    const indexed = module('m', [type('a.A', 'src/main/java/a/A.java', 10)])
    indexed.unreadablePackages = ['a', 'b.c']

    const result = plan([indexed])

    expect(result.planning.unreadablePackages).toEqual(['m: a', 'm: b.c'])
    expect(result.planning.unreadableCount).toBe(2)
  })

  test('an SCC reports the packages it spans, not its type names', () => {
    const cycle = module('cycle', [
      type('a.A', 'src/main/java/a/A.java', 10),
      type('a.B', 'src/main/java/a/B.java', 10),
      type('b.C', 'src/main/java/b/C.java', 10),
    ], [ref('a.A', 'a.B'), ref('a.B', 'b.C'), ref('b.C', 'a.A')])

    const result = plan([cycle])

    expect(result.scc.largest[0].size).toBe(3)
    expect(result.scc.largest[0].packages).toEqual(['a', 'b'])
    expect(result.scc.largest[0].packageCount).toBe(2)
  })

  test('a reference inside one file is a self-edge: dropped and counted', () => {
    const model = module('solo', [type('a.A', 'a/A.java', 100), type('a.A.Inner', 'a/A.java', 100)], [
      ref('a.A', 'a.A.Inner'),
    ])

    const result = plan([model])

    expect(result.graph.units).toBe(1)
    expect(result.graph.edges).toBe(0)
    expect(result.graph.selfEdges).toBe(1)
  })

  test('a resolved reference to another module is an edge, and is counted as cross-module', () => {
    const util = module('util', [type('u.U', 'u/U.java', 100)])
    const app = module('app', [type('a.A', 'a/A.java', 100)], [ref('a.A', 'u.U')])

    const result = plan([util, app])

    expect(result.graph.edges).toBe(1)
    expect(result.graph.crossModuleEdges).toBe(1)
    expect(result.modules.map((row) => row.name)).toEqual(['app', 'util'])
  })

  test('a type declared by two modules is legal and resolves per module', () => {
    const left = module('left', [type('x.Dup', 'x/Dup.java', 100)])
    const right = module('right', [type('x.Dup', 'gen/Dup.java', 100)])
    const app = module('app', [type('a.A', 'a/A.java', 100)], [ref('a.A', 'x.Dup')])

    const result = plan([left, right, app])

    expect(result.planning.ambiguousTypes).toBe(1)
    expect(result.planning.ambiguousSites).toBe(1)
    expect(result.planning.duplicateTypes).toEqual([{ fqn: 'x.Dup', modules: ['left', 'right'] }])
    expect(result.graph.edges).toBe(0, 'no single target, so no edge')
    expect(result.modules.map((row) => row.name)).toEqual(['app', 'left', 'right'])
  })

  test('a type declared twice in one module is refused', () => {
    // Two indexes for the same module (two source roots built separately) can produce this even though the
    // index writer refuses duplicates inside one pass. Per module it is never legal.
    const first = module('m', [type('x.Dup', 'x/Dup.java', 100)])
    const second = module('m', [type('x.Dup', 'gen/Dup.java', 100)])

    expect(() => plan([first, second])).toThrow(/two units of one module/)
  })

  test('a module without type-refs is refused: the plan may not guess from imports', () => {
    const model = coreModel()
    delete model.typeRefs

    expect(() => plan([model])).toThrow(/needs type-refs\.json/)
  })
})

describe('plan: cycles, layers and groups', () => {
  test('a cycle collapses to one layer and a dependent waits for the next', () => {
    const result = plan([coreModel()])

    expect(result.scc.count).toBe(3)
    expect(result.scc.cyclicCount).toBe(1)
    expect(result.scc.sizes).toEqual({ 1: 2, 2: 1 })
    expect(result.scc.largest[0].size).toBe(2)
    expect(result.scc.largest[0].internalEdges).toBe(2)
    expect(result.scc.largest[0].entryEdges).toBe(1)

    const layerOf = Object.fromEntries(result.groups.map((group) => [group.id, group.layer]))
    const cycleGroup = result.groups.find((group) => group.files >= 3 && group.layer === 0)
    expect(cycleGroup).toBeDefined()
    expect(result.groups.some((group) => group.layer === 1)).toBe(true)
    // C depends on the cycle's group, so it is alone in the next layer and depends on an earlier one.
    const dependent = result.groups.find((group) => group.layer === 1)
    expect(dependent.dependsOn.every((dependency) => layerOf[dependency] < dependent.layer)).toBe(true)
  })

  test('a chain of three files produces three layers, one per dependency step', () => {
    const model = module('chain', [
      type('a.A', 'a/A.java', 100),
      type('a.B', 'a/B.java', 100),
      type('a.C', 'a/C.java', 100),
    ], [ref('a.A', 'a.B'), ref('a.B', 'a.C')])

    const result = plan([model])

    const layers = result.groups.map((group) => group.layer).sort((left, right) => left - right)
    expect(layers).toEqual([0, 1, 2])
    expect(result.layers.count).toBe(3)
    expect(result.layers.maxParallelWidth).toBe(1)
    expect(result.planning.criticalPathGroups).toBe(3)
  })

  test('an SCC above --max-scc becomes one stubs group and is never split', () => {
    const model = module('big', [
      type('a.A', 'a/A.java', 100),
      type('a.B', 'a/B.java', 100),
      type('a.C', 'a/C.java', 100),
    ], [ref('a.A', 'a.B'), ref('a.B', 'a.C'), ref('a.C', 'a.A')])

    const result = plan([model], { maxScc: 2 })

    expect(result.planning.needsStubs.length).toBe(1)
    const stub = result.groups.find((group) => group.id === result.planning.needsStubs[0])
    expect(stub.kind).toBe('stubs')
    expect(stub.files).toBe(3)
    expect(result.groups.length).toBe(1)
  })

  test('independent units are packed up to the cap, not one group each', () => {
    const types = []
    for (let index = 0; index < 40; index++) types.push(type(`p.C${index}`, `p/C${index}.java`, 1000))
    const model = module('many', types)

    const result = plan([model], { maxGroupFiles: 5, minGroupFiles: 1 })

    for (const group of result.groups) expect(group.files).toBeLessThanOrEqual(5)
    expect(result.groups.length).toBe(8)
    expect(result.planning.truncatedGroups).toBe(0)
  })

  test('a group cap that cannot be met is refused, naming the flag that changes it', () => {
    // A chain of 30 files is 30 layers; no merge may cross a layer, so no cap can fold it into 3 groups. The
    // plan says so instead of dropping units or quietly returning more groups than asked for.
    const types = []
    const sites = []
    for (let index = 0; index < 30; index++) {
      types.push(type(`p.C${index}`, `p/C${index}.java`, 1000))
      if (index > 0) sites.push(ref(`p.C${index}`, `p.C${index - 1}`))
    }

    expect(() => plan([module('many', types, sites)], { maxGroups: 3 })).toThrow(/--max-groups/)
  })

  test('the wall estimate is the sum of the layer maxima, from the stated constants', () => {
    const result = plan([coreModel()])
    const expected = result.layers.table.reduce((total, layer) => {
      const inLayer = result.groups.filter((group) => group.layer === layer.layer)
      return total + Math.max(...inLayer.map((group) => group.estimatedMs))
    }, 0)

    expect(result.planning.estimatedWallMs).toBe(expected)
    expect(result.planning.estimate).toEqual(ESTIMATE_DEFAULTS)
    const group = result.groups[0]
    expect(group.estimatedMs).toBe(Math.round(
      ESTIMATE_DEFAULTS.overheadMs
      + ESTIMATE_DEFAULTS.filesPerMs * group.files
      + ESTIMATE_DEFAULTS.bytesPerMs * group.bytes,
    ))
  })

  test('the plan is deterministic, and independent of the order the modules are given in', () => {
    const util = module('util', [type('u.U', 'u/U.java', 100)])
    const app = module('app', [type('a.A', 'a/A.java', 100), type('a.B', 'a/B.java', 900)], [
      ref('a.A', 'u.U'),
      ref('a.B', 'a.A'),
    ])

    const first = plan([app, util])
    expect(plan([app, util])).toEqual(first)
    expect(plan([util, app])).toEqual(first)
  })
})
