package hr.hrg.daggerport.tooling.emit;

/**
 * The emitter refused to guess: a shape outside the ported subset reached it. The generator turns
 * every refusal into a divergence and refuses the whole pass — nothing is written when anything
 * was refused.
 */
public final class EmitRefusal extends RuntimeException {

    private final String kind;

    public EmitRefusal(String kind, String message) {
        super(message);
        this.kind = kind;
    }

    public String kind() {
        return kind;
    }

    /** The divergence line for the report. */
    public String divergence() {
        return kind + ", " + getMessage();
    }
}