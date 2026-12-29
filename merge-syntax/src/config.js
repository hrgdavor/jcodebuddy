/**
 * Per-merge configuration.
 *
 * A user can tune how the resolver behaves for a merge scenario without touching the rules:
 * enable or disable an individual strategy, choose different defaults for it (currently the
 * union ORDER: branch 1 first or branch 2 first), or escalate/downgrade the verdict the rule
 * returns. Configuration is keyed three ways that all resolve to the same effect, because the
 * three identities are stable for different reasons:
 *
 *   - `mcc`       the reference code people search by (mccNNNN). Codes are append-only and stable
 *                 (test/case-codes.test.js pins them: a new scenario takes the next code, no
 *                 existing code ever changes), so an mcc key is durable, not a position that shifts.
 *   - `scenarios` the scenario key (the example id without its language suffix, e.g.
 *                 'statement-insertion'). Stable across renumbering by construction.
 *   - `strategies` the resolver rule name (e.g. 'STATEMENT_UNION'). The engine's own unit; a
 *                 strategy entry configures that rule everywhere, in every scenario that uses it.
 *
 * Precedence, least to most specific: `defaults` < `strategies[name]` < `scenarios[key]` <
 * `mcc[code]`. A more specific entry overrides the fields it sets; `enabled: false` at any level
 * disables the rule for that scope. `resolveMerge` accepts a registry plus an optional `mcc` or
 * `scenario` scope, so a caller can say "apply mcc0007's settings to this merge".
 *
 * This module is engine-side: it knows the knob vocabulary and the verdict order, but it does NOT
 * import the catalog, so it never needs to know which strategies a given mcc uses. The caller
 * supplies the scope; the resolver gates by the strategy it is about to run.
 */

/** Verdict kinds in ascending order of human involvement. Escalation moves along this list. */
export const VERDICT_ORDER = ['UNSUPPORTED', 'MANUAL', 'REVIEW', 'SUGGESTION', 'AUTO']

/** The knob vocabulary one config entry may set. Unknown keys are rejected, not silently dropped. */
const ENTRY_KEYS = new Set(['enabled', 'options', 'verdict'])
const OPTION_KEYS = new Set(['order'])
const ORDER_VALUES = new Set(['ours-first', 'theirs-first'])

/** The canonical empty configuration: every rule enabled, engine defaults, no verdict changes. */
export const DEFAULT_CONFIG = Object.freeze({
  defaults: Object.freeze({}),
  strategies: Object.freeze({}),
  scenarios: Object.freeze({}),
  mcc: Object.freeze({}),
})

function isPlainObject(value) {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

/**
 * Validate one entry's shape. Throws with a precise message rather than dropping a typo silently,
 * because a config knob that is silently ignored is worse than one that is refused.
 */
function validateEntry(entry, where) {
  if (!isPlainObject(entry)) {
    throw new TypeError(`config ${where}: expected an object with enabled/options/verdict`)
  }
  for (const key of Object.keys(entry)) {
    if (!ENTRY_KEYS.has(key)) {
      throw new TypeError(`config ${where}: unknown knob '${key}' (expected enabled, options, verdict)`)
    }
  }
  if (entry.enabled !== undefined && typeof entry.enabled !== 'boolean') {
    throw new TypeError(`config ${where}: 'enabled' must be a boolean`)
  }
  if (entry.verdict !== undefined) {
    if (!VERDICT_ORDER.includes(entry.verdict)) {
      throw new TypeError(
        `config ${where}: unknown verdict '${entry.verdict}' `
          + `(expected one of ${VERDICT_ORDER.join(', ')})`,
      )
    }
  }
  if (entry.options !== undefined) {
    if (!isPlainObject(entry.options)) {
      throw new TypeError(`config ${where}: 'options' must be an object`)
    }
    for (const key of Object.keys(entry.options)) {
      if (!OPTION_KEYS.has(key)) {
        throw new TypeError(`config ${where}: unknown option '${key}' (expected: order)`)
      }
    }
    if (entry.options.order !== undefined && !ORDER_VALUES.has(entry.options.order)) {
      throw new TypeError(
        `config ${where}: option 'order' must be one of ${[...ORDER_VALUES].join(', ')}`,
      )
    }
  }
  return entry
}

function validateMap(map, where, keyPattern, keyLabel) {
  if (map === undefined) return {}
  if (!isPlainObject(map)) {
    throw new TypeError(`config ${where}: expected an object keyed by ${keyLabel}`)
  }
  const out = {}
  for (const [key, entry] of Object.entries(map)) {
    if (keyPattern && !keyPattern.test(key)) {
      throw new TypeError(`config ${where}: '${key}' is not a valid ${keyLabel}`)
    }
    out[key] = validateEntry(entry, `${where}.${key}`)
  }
  return out
}

/**
 * Normalize a user-supplied configuration into the canonical registry shape. Accepts `undefined`
 * (the empty default), a partial registry, or a full one. Every level is validated; a bad knob is
 * a thrown TypeError naming the exact path, never a silent ignore.
 *
 * @param {object|undefined} input a config registry, or undefined for the default
 * @returns {{defaults: object, strategies: object, scenarios: object, mcc: object}} the registry
 */
export function normalizeConfig(input) {
  if (input === undefined || input === null) return { ...DEFAULT_CONFIG }
  if (!isPlainObject(input)) {
    throw new TypeError('config: expected an object with defaults/strategies/scenarios/mcc')
  }
  for (const key of Object.keys(input)) {
    if (!['defaults', 'strategies', 'scenarios', 'mcc'].includes(key)) {
      throw new TypeError(`config: unknown level '${key}' (expected defaults, strategies, scenarios, mcc)`)
    }
  }
  return {
    defaults: validateEntry(input.defaults ?? {}, 'config.defaults'),
    strategies: validateMap(input.strategies, 'config.strategies', null, 'strategy name'),
    scenarios: validateMap(input.scenarios, 'config.scenarios', null, 'scenario key'),
    mcc: validateMap(input.mcc, 'config.mcc', /^mcc\d{4}$/, 'mcc code (mccNNNN)'),
  }
}

/** Merge `override` over `base` for one entry: options deep-merge, scalars override by precedence. */
function mergeEntry(base, override) {
  if (!base) return override ? { ...override } : undefined
  if (!override) return { ...base }
  const merged = { ...base }
  if (override.enabled !== undefined) merged.enabled = override.enabled
  if (override.verdict !== undefined) merged.verdict = override.verdict
  if (override.options !== undefined) {
    merged.options = { ...(base.options ?? {}), ...override.options }
  }
  return merged
}

/**
 * Resolve the effective settings for one strategy within an optional mcc/scenario scope.
 *
 * @param {object} registry a normalized config registry (see normalizeConfig)
 * @param {object} scope `{ mcc?, scenario?, strategy? }`; any may be omitted
 * @returns {{enabled: boolean, options: object, verdict: string|undefined}} the effective knobs
 */
export function configFor(registry, { mcc, scenario, strategy } = {}) {
  const cfg = registry ?? DEFAULT_CONFIG
  // Least to most specific. A scope key that is not present contributes nothing.
  const layers = [
    cfg.defaults,
    strategy ? cfg.strategies?.[strategy] : undefined,
    scenario ? cfg.scenarios?.[scenario] : undefined,
    mcc ? cfg.mcc?.[mcc] : undefined,
  ].filter(Boolean)
  let merged
  for (const layer of layers) merged = mergeEntry(merged, layer)
  return {
    enabled: merged?.enabled !== false,
    options: { ...(merged?.options ?? {}) },
    verdict: merged?.verdict,
  }
}

/** True when the strategy is enabled in this scope (a disabled rule is skipped, not errored). */
export function strategyEnabled(registry, scope, strategy) {
  return configFor(registry, { ...scope, strategy }).enabled
}

/** The effective options object for a strategy in this scope (e.g. `{ order: 'theirs-first' }`). */
export function strategyOptions(registry, scope, strategy) {
  return configFor(registry, { ...scope, strategy }).options
}

/**
 * Apply a configured verdict override to a result. Escalation relabels the kind the rule returned;
 * it does not recompute the merge or fabricate a candidate. A relabel that moves toward AUTO adds a
 * diagnostic so the result never looks like the engine vouched for it when a user did.
 *
 * @param {object} registry a normalized config registry
 * @param {object} scope `{ mcc?, scenario? }`
 * @param {object} result the resolver result (mutated copy returned)
 * @returns {object} the result with `kind` remapped when config sets a verdict for it
 */
export function applyVerdictConfig(registry, scope, result) {
  if (!result) return result
  const strategy = typeof result.strategy === 'string' ? result.strategy : undefined
  const effective = configFor(registry, { ...scope, strategy })
  if (!effective.verdict || effective.verdict === result.kind) return result
  const diagnostics = [...(result.diagnostics ?? []),
    `config: verdict relabelled ${result.kind} -> ${effective.verdict} by configuration `
      + `(the merge itself was not recomputed)`,
  ]
  return { ...result, kind: effective.verdict, diagnostics }
}