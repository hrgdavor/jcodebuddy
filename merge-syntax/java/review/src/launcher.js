/**
 * The review launcher's contract: what a review request needs before it may leave the page.
 *
 * <p>Kept out of the component because it is a rule about the payload rather than about rendering, and a
 * rule about a payload is testable without a DOM — the same reason {@link save.js} exists. One of the two
 * is required: the folder, or a classpath file — a lock is written into the module it classifies, so the
 * file alone names the folder and the server reviews its directory. An empty field of either kind is
 * absent from the payload rather than an empty string the server would have to interpret.
 */

/**
 * The payload a review request carries, or the reason it cannot be sent.
 *
 * @param folder       the repository folder to review, as typed; optional when a classpath file is given
 * @param classpathFile a file of classpath entries, as typed; optional
 * @returns {{folder: string, classpathFile?: string}}
 * @throws {Error} when both are missing, in the words the status line should show
 */
export function analyzePayload(folder, classpathFile) {
  const trimmedFolder = String(folder ?? '').trim()
  const trimmedClasspath = String(classpathFile ?? '').trim()
  if (!trimmedFolder && !trimmedClasspath) {
    throw new Error("give the folder to review, or a classpath file: the folder defaults to the file's directory")
  }
  return trimmedClasspath
    ? { folder: trimmedFolder, classpathFile: trimmedClasspath }
    : { folder: trimmedFolder }
}
