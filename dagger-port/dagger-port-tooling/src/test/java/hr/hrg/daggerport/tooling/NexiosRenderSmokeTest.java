package hr.hrg.daggerport.tooling;

import hr.hrg.daggerport.tooling.DaggerPortGenerator.OutputFile;
import hr.hrg.daggerport.tooling.DaggerPortGenerator.RenderResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Temporary: smoke-renders the real nexios tree and reports per-component stats. */
class NexiosRenderSmokeTest {

    @Test
    void smokeRender() throws Exception {
        assumeTrue(NexiosRealTree.present(),
                "nexios-server tree not present: " + NexiosRealTree.NEXIOS_SRC);
        long started = System.currentTimeMillis();
        RenderResult result = NexiosRealTree.render();
        long elapsed = System.currentTimeMillis() - started;

        System.out.println("render in " + elapsed + "ms; refused=" + result.refused()
                + " components=" + result.components() + " factories=" + result.factories()
                + " files=" + result.files().size()
                + " divergences=" + result.divergences().size());
        for (String divergence : result.divergences().stream().limit(20).toList()) {
            System.out.println("  divergence: " + divergence);
        }
        for (OutputFile file : result.files()) {
            String name = file.path().getFileName().toString();
            if (name.startsWith("Dagger")) {
                long lines = file.text().lines().count();
                System.out.println("  component file: " + name + " (" + lines + " lines)");
            }
        }
    }
}