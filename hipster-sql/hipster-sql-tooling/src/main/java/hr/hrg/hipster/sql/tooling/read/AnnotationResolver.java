package hr.hrg.hipster.sql.tooling.read;

import hr.hrg.hipster.sql.tooling.model.AnnotationModel;

import java.util.List;
import java.util.Map;

/**
 * Resolves a written annotation to the exact annotation type the generator means.
 *
 * <p>The legacy processor asked javac for a specific class, so a project-local {@code @Id} or
 * {@code @Transient} was never mistaken for the JPA one. Text-first discovery has to do that
 * resolution itself: an explicit single-type import wins, then a wildcard package, then the same
 * package. A simple name only matches when one of those candidates equals an expected FQN; it is
 * never matched by spelling alone.</p>
 */
public final class AnnotationResolver {

    private final String packageName;
    private final Map<String, String> imports;
    private final List<String> wildcardPackages;

    private AnnotationResolver(String packageName, Map<String, String> imports,
                               List<String> wildcardPackages) {
        this.packageName = packageName == null ? "" : packageName;
        this.imports = imports == null ? Map.of() : imports;
        this.wildcardPackages = wildcardPackages == null ? List.of() : wildcardPackages;
    }

    public static AnnotationResolver of(String packageName, Map<String, String> imports,
                                        List<String> wildcardPackages) {
        return new AnnotationResolver(packageName, imports, wildcardPackages);
    }

    /** The first annotation whose resolved FQN is one of {@code expectedFqns}, or {@code null}. */
    public AnnotationModel find(List<AnnotationModel> annotations, String... expectedFqns) {
        for (AnnotationModel annotation : annotations) {
            if (matches(annotation.name(), expectedFqns)) {
                return annotation;
            }
        }
        return null;
    }

    /** True when the written name resolves to any expected FQN. */
    public boolean matches(String writtenName, String... expectedFqns) {
        if (writtenName == null || writtenName.isEmpty()) {
            return false;
        }
        for (String expected : expectedFqns) {
            if (writtenName.equals(expected)) {
                return true;
            }
            if (!writtenName.contains(".")) {
                if (expected.equals(imports.get(writtenName))) {
                    return true;
                }
                for (String wildcard : wildcardPackages) {
                    if (expected.equals(wildcard + "." + writtenName)) {
                        return true;
                    }
                }
                if (!packageName.isEmpty() && expected.equals(packageName + "." + writtenName)) {
                    return true;
                }
            } else if (Character.isUpperCase(writtenName.charAt(0))
                    && !packageName.isEmpty()
                    && expected.equals(packageName + "." + writtenName)) {
                // A qualified nested annotation such as Outer.HipsterEntity, declared in this package.
                return true;
            }
        }
        return false;
    }
}
