package hr.hrg.daggerport.tooling.emit;

/**
 * A rendered generated file: where it lands relative to the Java output root and what it says.
 * The generator maps it onto its {@code OutputFile} with the concrete output directory.
 */
public record EmittedFile(String packageName, String fileName, String text) {
}