package hr.hrg.jcodebuddy.compile;

import java.nio.file.Path;
import java.util.Objects;

/**
 * One problem ECJ reported, with its position and severity intact.
 *
 * <p>This is the compiler's own answer, taken from the {@code IProblem} it produced: a file, a line, a column, a
 * message and whether it is an error. Nothing downstream parses error text. Formatting a diagnostic for a log line is
 * still possible, but it is a rendering of this value, never the source of the position again.</p>
 */
public record CompileProblem(Path file, int line, int column, int endLine, String message, boolean error) {

    public CompileProblem {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(message, "message");
    }

    /** {@code file:line:column  message}, the form a log wants. */
    public String format() {
        return file + ":" + line + ":" + column + "  " + message;
    }
}
