package com.codebuddy.merge;

import hr.hrg.wyhash.Wyhash64;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The repository's one content identity for text that merge-java persists or uses to name a
 * fixture. WyHash64, seed 0, over the caller's canonical UTF-8 bytes, as 16 lowercase hex digits.
 *
 * <p>Callers that hash source text normalise it first; this class deliberately does not guess a
 * second normalisation. {@link ConflictSignature#normalise(String)} is the canonical branch-text
 * form. A fixture-run identity is not source content and hashes the exact identity string it is
 * given.</p>
 */
final class ContentIdentity {

    private ContentIdentity() {
    }

    static String hash(String canonicalText) {
        return String.format(Locale.ROOT, "%016x",
            Wyhash64.hash(0, canonicalText.getBytes(StandardCharsets.UTF_8)));
    }
}
