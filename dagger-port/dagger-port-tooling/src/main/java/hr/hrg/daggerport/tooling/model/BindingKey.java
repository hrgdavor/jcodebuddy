package hr.hrg.daggerport.tooling.model;

import hr.hrg.daggerport.tooling.read.DaggerDiscovery.QualifierSource;

/**
 * A binding key: a type plus its optional qualifier — the identity Dagger matches a request
 * against. Constructor bindings, plain {@code @Provides} and {@code @Binds} are unqualified;
 * qualifiers appear on {@code @BindsInstance} parameters and on injected parameters.
 *
 * <p>Type text is the engine-normalised FQN form (no space after a comma inside type
 * arguments), so a contribution's derived key and a consumer's written key compare equal.</p>
 */
public record BindingKey(String typeFqn, String qualifierFqn, String qualifierValue)
        implements Comparable<BindingKey> {

    public static BindingKey of(String typeFqn) {
        return new BindingKey(typeFqn, null, null);
    }

    public static BindingKey of(String typeFqn, QualifierSource qualifier) {
        return qualifier == null
                ? new BindingKey(typeFqn, null, null)
                : new BindingKey(typeFqn, qualifier.annotationFqn(), qualifier.value());
    }

    public boolean qualified() {
        return qualifierFqn != null;
    }

    /** The key as it reads in a divergence line. */
    public String display() {
        if (qualifierFqn == null) {
            return typeFqn;
        }
        return typeFqn + " @" + qualifierFqn
                + (qualifierValue == null ? "" : "(\"" + qualifierValue + "\")");
    }

    @Override
    public int compareTo(BindingKey other) {
        int byType = typeFqn.compareTo(other.typeFqn);
        if (byType != 0) {
            return byType;
        }
        if (qualifierFqn == null) {
            return other.qualifierFqn == null ? 0 : -1;
        }
        if (other.qualifierFqn == null) {
            return 1;
        }
        int byAnnotation = qualifierFqn.compareTo(other.qualifierFqn);
        return byAnnotation != 0 ? byAnnotation
                : String.valueOf(qualifierValue).compareTo(String.valueOf(other.qualifierValue));
    }
}