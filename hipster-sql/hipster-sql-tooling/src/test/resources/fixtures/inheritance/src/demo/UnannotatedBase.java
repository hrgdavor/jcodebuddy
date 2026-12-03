package demo;

/**
 * An unannotated super-interface: its accessors do not contribute, matching the legacy
 * {@code makeProps} rule.
 */
public interface UnannotatedBase {

    String getIgnored();
}
