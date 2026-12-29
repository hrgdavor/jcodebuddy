package hr.hrg.jetbrains.jcodebuddy.incremental;

import org.junit.Test;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * ECJ reports a missing type in two shapes, and both are the same cascade: the file that declares the type is the one
 * to fix, so the diagnostics in its users must be recognisable as consequences.
 */
public class DiagnosticTriageTest {

    private static final Map<String, Path> PROJECT_TYPES = Map.of(
            "ServiceInstanceManager", Path.of("D:/p/src/ServiceInstanceManager.java"),
            "OrgComponent", Path.of("D:/p/src/OrgComponent.java"));

    @Test
    public void aMemberReferringToAMissingTypeNamesThatType() {
        String message = "The method getServiceInstanceManager() from the type OrgComponent refers to the missing type "
                + "ServiceInstanceManager";
        assertEquals("ServiceInstanceManager", DiagnosticTriage.unresolvedType(message));
        assertEquals(Path.of("D:/p/src/ServiceInstanceManager.java"),
                DiagnosticTriage.declaringFile(message, PROJECT_TYPES));
    }

    @Test
    public void anImportOfAMissingTypeNamesThatType() {
        String message = "The import com.hrg.demo.server.core.ServiceInstanceManager cannot be resolved";
        assertEquals(Path.of("D:/p/src/ServiceInstanceManager.java"),
                DiagnosticTriage.declaringFile(message, PROJECT_TYPES));
    }

    @Test
    public void aTypeTheProjectDoesNotDeclareIsNotACascade() {
        String message = "The import com.acme.Missing cannot be resolved";
        assertNull(DiagnosticTriage.declaringFile(message, PROJECT_TYPES));
    }

    @Test
    public void anOrdinaryMistakeNamesNoType() {
        assertNull(DiagnosticTriage.declaringFile("Syntax error on token \";\", expected \"{\"", PROJECT_TYPES));
    }
}
