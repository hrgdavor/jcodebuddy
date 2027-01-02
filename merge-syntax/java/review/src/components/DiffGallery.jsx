import { DIFF_RULES, lineDiff } from '../moves.js'
import { DiffPane } from './DiffPane.jsx'

/**
 * The reading inventory as a gallery: one card per rule of the inventory - its id, the scenario
 * it decides, the mode it defaults to and why - with the scenario's own example rendered in both
 * readings side by side, so the rule is read against what it decides and not against a paragraph.
 * Opened from the toolbar's `diff rules` button; the panes inside are the page's real ones, so
 * what the gallery shows is what the page would show for that change.
 */
export function DiffGallery({ onClose }) {
  return (
    <div class="diffgallery" role="dialog" aria-label="diff reading rules">
      <div class="diffgalleryhead">
        <span class="diffgallerytitle">the reading inventory</span>
        <span class="note">
          auto asks these rules per change; the ribbon icon on a change overrides its rule alone
        </span>
        <button type="button" class="diffgalleryclose" onclick={() => onClose?.()}>close</button>
      </div>
      {DIFF_RULES.map((rule) => (
        <div class="diffrule" key={rule.id}>
          <div class="diffrulehead">
            <code>{rule.id}</code>
            <span class={`diffrulemode ${rule.mode}`}>{rule.mode === 'word' ? 'word reading' : 'line reading'}</span>
          </div>
          <div class="diffrulescenario">{rule.scenario}</div>
          <div class="note">{rule.why}</div>
          <div class="diffrulepanes">
            <DiffPane
              title={`${rule.id} - word reading`}
              aLabel="merge base"
              bLabel="the other side"
              ops={lineDiff(rule.example.a, rule.example.b)}
              collapse={false}
              mode="on"
            />
            <DiffPane
              title={`${rule.id} - line reading`}
              aLabel="merge base"
              bLabel="the other side"
              ops={lineDiff(rule.example.a, rule.example.b)}
              collapse={false}
              mode="off"
            />
          </div>
        </div>
      ))}
    </div>
  )
}