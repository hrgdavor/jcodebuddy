/**
 * What each class badge's tooltip says: the class in the reviewer's words. One small shared
 * vocabulary: the summary's file list (SummaryFiles) and the detail view's jump dropdown
 * (DetailBar) both badge a file's changes with classCounts, and the two lists must say the same
 * thing in the same colours (classes.js).
 */
export const CLASS_HINTS = {
  trivial: 'git merged these silently — trivial changes, no decision needed',
  tool: 'our tooling resolved or proposed these — the work is done, the decision is yours',
  conflict: 'still conflict — a person must decide these',
}