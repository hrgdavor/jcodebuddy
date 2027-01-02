import { signal } from '@jsx6/signal'

/**
 * The page-wide reading of the diffs, and the cycle its control walks. The reading is a property
 * of the page - like the renderer, the dimming and the line alignment - but its control lives
 * inside the diff components (a pane's head, a hunk's head), not in a toolbar far from the rows:
 * the reviewer changes how a diff reads while looking at that diff, and a view that renders a
 * diff owns its control. A link may open the page on a mode (?compact=off), the way ?diffrules
 * opens the gallery.
 */
const requested = new URL(location.href).searchParams.get('compact')
export const $diffMode = signal(['auto', 'on', 'off'].includes(requested) ? requested : 'auto')

/** The cycle the head's control button walks: auto - on - off - auto. */
export function cycleDiffMode() {
  $diffMode($diffMode() === 'auto' ? 'on' : $diffMode() === 'on' ? 'off' : 'auto')
}