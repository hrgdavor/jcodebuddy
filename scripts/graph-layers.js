#!/usr/bin/env bun
/**
 * Layering measurement over a compiled ledger.
 *
 * <p>Reads a ledger written by the compiler (`<out>/compiled/<module>.json`), builds the file-level dependency
 * graph from each class's referenced FQNs, condenses it into strongly connected components, layers the
 * condensation, and reports the layer widths and the work share of the largest component. That answers, without
 * touching the compiler, whether a layered parallel build can beat one batch.</p>
 *
 * <p>Usage: bun scripts/graph-layers.js <ledger.json> [--json]</p>
 */
import { readFileSync } from 'node:fs'
import { reportDuration } from './lib/timing.js'

const ledgerPath = process.argv[2]
if (!ledgerPath) {
  console.error('usage: bun scripts/graph-layers.js <ledger.json> [--json]')
  process.exit(2)
}
const started = performance.now()
const ledger = JSON.parse(readFileSync(ledgerPath, 'utf8'))

/** fqn -> file, for every type the ledger names. */
const typeToFile = new Map()
for (const entry of ledger.files ?? []) {
  for (const fqn of entry.classes ?? []) {
    typeToFile.set(typeof fqn === 'string' ? fqn : fqn.fqn, entry.path)
  }
}

/** file -> set of files it references (external references dropped). */
const edges = new Map()
const files = []
for (const entry of ledger.files ?? []) {
  files.push(entry.path)
  const out = edges.get(entry.path) ?? new Set()
  for (const reference of entry.references ?? []) {
    const target = typeToFile.get(reference)
    if (target && target !== entry.path) out.add(target)
  }
  edges.set(entry.path, out)
}

// Tarjan's SCC, iterative to survive the big component.
const index = new Map()
const low = new Map()
const onStack = new Set()
const stack = []
const components = []
let counter = 0
for (const start of files) {
  if (index.has(start)) continue
  const work = [{ file: start, at: 0 }]
  index.set(start, counter)
  low.set(start, counter)
  counter++
  stack.push(start)
  onStack.add(start)
  while (work.length > 0) {
    const frame = work[work.length - 1]
    const targets = [...(edges.get(frame.file) ?? [])]
    if (frame.at < targets.length) {
      const next = targets[frame.at++]
      if (!index.has(next)) {
        index.set(next, counter)
        low.set(next, counter)
        counter++
        stack.push(next)
        onStack.add(next)
        work.push({ file: next, at: 0 })
      } else if (onStack.has(next)) {
        low.set(frame.file, Math.min(low.get(frame.file), index.get(next)))
      }
    } else {
      work.pop()
      if (work.length > 0) {
        const parent = work[work.length - 1].file
        low.set(parent, Math.min(low.get(parent), low.get(frame.file)))
      }
      if (low.get(frame.file) === index.get(frame.file)) {
        const component = []
        let member
        do {
          member = stack.pop()
          onStack.delete(member)
          component.push(member)
        } while (member !== frame.file)
        components.push(component)
      }
    }
  }
}

const componentOf = new Map()
components.forEach((component, id) => component.forEach((file) => componentOf.set(file, id)))
const componentEdges = components.map(() => new Set())
for (const [file, targets] of edges) {
  for (const target of targets) {
    const from = componentOf.get(file)
    const to = componentOf.get(target)
    if (from !== to) componentEdges[from].add(to)
  }
}
// Layer of a component = 1 + max layer of its dependencies.
const layer = new Array(components.length).fill(-1)
const visit = (id) => {
  if (layer[id] >= 0) return layer[id]
  layer[id] = 0
  for (const dependency of componentEdges[id]) layer[id] = Math.max(layer[id], visit(dependency) + 1)
  return layer[id]
}
for (let id = 0; id < components.length; id++) visit(id)

const layers = new Map()
for (let id = 0; id < components.length; id++) {
  const bucket = layers.get(layer[id]) ?? []
  bucket.push(id)
  layers.set(layer[id], bucket)
}
const largest = components.reduce((best, component) => (component.length > best.length ? component : best), [])
const largestId = componentOf.get(largest[0])
const total = files.length
const largestShare = total === 0 ? 0 : largest.length / total
const widths = [...layers.entries()].sort((a, b) => a[0] - b[0]).map(([depth, ids]) => ({
  layer: depth,
  components: ids.length,
  files: ids.reduce((sum, id) => sum + components[id].length, 0),
}))
// Projection with the big component sequential and the other layers parallel over a given width.
const projection = (width) => {
  const sequential = largest.length
  const rest = total - sequential
  return { sequential, rest, projectedFilesOfWork: sequential + rest / width, width }
}

const report = {
  files: total,
  components: components.length,
  largestComponentFiles: largest.length,
  largestComponentShare: Number(largestShare.toFixed(3)),
  layers: widths.length,
  layerWidths: widths,
  projection: [2, 4, 8].map((width) => projection(width)),
}
if (process.argv.includes('--json')) {
  console.log(JSON.stringify(report, null, 2))
} else {
  console.log(`${report.files} files, ${report.components} component(s), ${report.layers} layer(s)`)
  console.log(`largest component ${report.largestComponentFiles} files (${(largestShare * 100).toFixed(0)}%)`)
  for (const entry of widths.slice(0, 24)) {
    console.log(`  layer ${entry.layer}: ${entry.components} component(s), ${entry.files} file(s)`)
  }
  for (const entry of report.projection) {
    const ratio = entry.projectedFilesOfWork / total
    console.log(`  width ${entry.width}: ${entry.projectedFilesOfWork.toFixed(0)} file-equivalents`
      + ` (${(ratio * 100).toFixed(0)}% of the work, speedup ${(total / entry.projectedFilesOfWork).toFixed(2)}x)`)
  }
}
reportDuration('graph layers', started, { files: report.files })