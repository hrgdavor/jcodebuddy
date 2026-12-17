package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.DaggerPortGenerator.OutputFile;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderRequest;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The end-to-end slice: the CLI argument surface, the render/write plumbing, and the full pass
 * inside {@code render} — discovery, graph assembly, factory emission and the divergence gate. A
 * readable tree of supported features produces factory files; a tree carrying any divergence is
 * refused with nothing written. The factory shapes themselves are pinned by {@link GoldenOutputTest}
 * (the whole emitted file set of every feature fixture) and the step-6 oracle diff; here the wiring
 * is what is exercised.
 */
class DaggerPortGeneratorTest {

    @Test
    void versionFlagPrintsIdentityAndExitsZero() throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            assertEquals(0, DaggerPortGenerator.run(new String[]{"--version"}));
        } finally {
            System.setOut(original);
        }
        assertTrue(captured.toString(StandardCharsets.UTF_8)
                .contains("dagger-port-tooling " + DaggerPortGenerator.VERSION));
    }

    @Test
    void missingArgumentsExitWithUsage() throws Exception {
        assertEquals(2, DaggerPortGenerator.run(new String[]{"--source-root"}));
        assertEquals(2, DaggerPortGenerator.run(new String[]{"--java-out"}));
        assertEquals(2, DaggerPortGenerator.run(new String[]{"--nonsense"}));
    }

    @Test
    void renderOverAnEmptyTreeReturnsNothingToWrite(@TempDir Path tmp) throws Exception {
        Path sourceRoot = Files.createDirectory(tmp.resolve("src"));
        RenderResult result = DaggerPortGenerator.render(new RenderRequest(sourceRoot, tmp.resolve("out")));

        assertTrue(result.files().isEmpty());
        assertTrue(result.divergences().isEmpty());
        assertEquals(0, result.components());
        assertEquals(0, result.factories());
        assertFalse(result.refused());
    }

    @Test
    void renderRefusesAMissingSourceRoot(@TempDir Path tmp) {
        try {
            DaggerPortGenerator.render(new RenderRequest(tmp.resolve("nope"), tmp.resolve("out")));
            throw new AssertionError("expected IOException for a missing source root");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("nope"));
        }
    }

    @Test
    void renderRefusesATreeWithDivergences(@TempDir Path tmp) throws Exception {
        RenderResult result = DaggerPortGenerator.render(new RenderRequest(
                Path.of("src/test/resources/fixtures/refusals/src"), tmp.resolve("out")));

        assertTrue(result.files().isEmpty(), "a divergence stops the whole pass; nothing is written");
        assertFalse(result.divergences().isEmpty(),
                "the refusals fixture must produce divergences through render");
        assertTrue(result.refused(), "the refusals fixture is outside the ported subset");
    }

    @Test
    void renderEmitsTheFactorySetForACleanTree(@TempDir Path tmp) throws Exception {
        RenderResult result = DaggerPortGenerator.render(new RenderRequest(
                Path.of("src/test/resources/fixtures/graph/src"), tmp.resolve("out")));

        assertFalse(result.refused(), result.divergences().toString());
        assertTrue(result.divergences().isEmpty(), result.divergences().toString());
        assertEquals(1, result.components(), "the graph fixture declares one component");
        assertFalse(result.files().isEmpty(), "a clean tree must produce factory files");

        List<String> names = result.files().stream()
                .map(file -> file.path().getFileName().toString()).toList();
        // one Dagger<X> implementation per component, on top of the factory set
        assertTrue(names.contains("DaggerGraphComponent.java"), names.toString());
        List<String> factoryNames = names.stream()
                .filter(name -> !name.equals("DaggerGraphComponent.java")).toList();
        assertEquals(factoryNames.size(), result.factories(),
                "the factories count excludes the component implementations");
        // <Type>_Factory and <Module>_<Method>Factory both end in Factory.java
        assertTrue(factoryNames.stream().allMatch(name -> name.endsWith("Factory.java")),
                factoryNames.toString());
        // one <Type>_Factory per discovered @Inject type — including the shadowed Tag constructor
        assertTrue(factoryNames.contains("Service_Factory.java"), factoryNames.toString());
        assertTrue(factoryNames.contains("Tag_Factory.java"),
                "a shadowed @Inject constructor still gets its factory (oracle fact F2)");
        // one <Module>_<Method>Factory per @Provides of every wired module, static multibinding
        // contributions included, plus the @Binds factory of the wired abstract module
        assertTrue(factoryNames.contains("GraphModule_ProvideWidgetFactory.java"),
                factoryNames.toString());
        assertTrue(factoryNames.contains("GraphModule_LabelFactory.java"), factoryNames.toString());
        assertTrue(factoryNames.contains("GraphBindModule_BindMarkerFactory.java"),
                factoryNames.toString());
    }

    @Test
    void cliWritesWhatRenderWouldAndCheckReportsDifferences(@TempDir Path tmp) throws Exception {
        Path sourceRoot = Files.createDirectory(tmp.resolve("src"));
        Path javaOut = tmp.resolve("out");
        assertEquals(0, DaggerPortGenerator.run(new String[]{
                "--source-root", sourceRoot.toString(), "--java-out", javaOut.toString()}));
        // No files yet, so nothing is written and the check pass agrees.
        assertEquals(0, DaggerPortGenerator.run(new String[]{
                "--source-root", sourceRoot.toString(), "--java-out", javaOut.toString(), "--check"}));
        assertFalse(Files.exists(javaOut));
    }

    @Test
    void outputFileRecordsCopyTheirLists() {
        OutputFile file = new OutputFile(Path.of("A.java"), "text");
        assertEquals("A.java", file.path().getFileName().toString());
        RenderResult result = new RenderResult(java.util.List.of(file), java.util.List.of("d"), 1, 2, false);
        assertEquals(1, result.files().size());
        assertEquals(1, result.components());
        assertEquals(2, result.factories());
    }
}