package hr.hrg.jcodebuddy.watch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The adapter's own logic, now that {@code hr.hrg:fs-meta} owns the wire.
 *
 * <p>The protocol decoding, the subscribe forms and the replay-refusal frames are the artifact's tests; what is still
 * this module's is the translation on top, and the one behaviour that translation must not lose: a refusal names the
 * newest batch, and resuming there is the only valid retry.</p>
 */
class FsMetaClientAdapterTest {

    @Test
    void protocolRefusalCarriesTheNewestBatchItNames() {
        FsMetaClient.ProtocolException refusal = new FsMetaClient.ProtocolException(
                FsMetaClient.ERROR_PROTOCOL,
                "protocol: from_batch 461 is newer than the newest batch 454");
        assertEquals(454, refusal.newestBatch(),
                "the watcher resumes at the archived batch instead of reconnecting at the invalid generation");
        assertEquals(-1, new FsMetaClient.ProtocolException(FsMetaClient.ERROR_PROTOCOL, "protocol: bad hello")
                .newestBatch());
    }

    @Test
    void theReplayRefusalsAreTheFullReadOnes() {
        assertTrue(new FsMetaClient.ProtocolException(FsMetaClient.ERROR_BATCH_TOO_OLD, "x").needsFullRead());
        assertTrue(new FsMetaClient.ProtocolException(FsMetaClient.ERROR_BATCH_GAP, "x").needsFullRead());
        assertFalse(new FsMetaClient.ProtocolException(FsMetaClient.ERROR_PROTOCOL, "x").needsFullRead());
    }

    @Test
    void theAdapterSpeaksTheArtifactProtocol() {
        assertEquals(hr.hrg.fsmeta.FsMetaDaemonClient.PROTOCOL, FsMetaClient.PROTOCOL,
                "one protocol version, from the artifact that implements it");
    }
}
