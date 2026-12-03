// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

/**
 * Detects whether this compile module runs against the upstream ECJ or the JCodeBuddy patched build.
 *
 * <p>The patch set ({@code jcodebuddy/ecj-patches/}) adds entry points that the plugin uses when they are there and
 * ignores when they are not, so the same plugin jar works with either compiler. Detection is by reflection on the
 * patched build's marker class: the module compiles against the public ECJ API only, which is what keeps the normal
 * release a supported target rather than a fallback nobody tests.</p>
 */
public final class CustomEcj {

    /** The patch set the patched build reports, or {@code null} when the compiler is upstream. */
    private static final String PATCH_SET = readStaticString("PATCH_SET");

    /** The upstream release the patched build was made from, or {@code null} for an upstream jar. */
    private static final String BASE_VERSION = readStaticString("BASE_VERSION");

    /** The upstream version this module was written against, used when the patched build reports nothing. */
    public static final String EXPECTED_BASE_VERSION = "3.46.100";

    private CustomEcj() {
    }

    /** Whether the JCodeBuddy patch set is in use. */
    public static boolean available() {
        return PATCH_SET != null;
    }

    /** The patch-set generation, or {@code null} when the compiler is upstream. */
    public static String patchSet() {
        return PATCH_SET;
    }

    /** The upstream release the patched build started from, or {@code null} when the compiler is upstream. */
    public static String baseVersion() {
        return BASE_VERSION;
    }

    /**
     * Whether this compiler has the parse-only dependency scan ({@code Compiler.parseOnly}, patch 0002).
     *
     * <p>A layered build is only worth attempting when this answers {@code true}: the scan is what gives it a
     * dependency order without resolving and without reading the sources twice. A patch set that has the marker but
     * not the scan leaves the plugin on its single-batch path.</p>
     */
    public static boolean supportsDependencyScan() {
        if (!available()) {
            return false;
        }
        try {
            Class.forName("org.eclipse.jdt.internal.compiler.Compiler")
                    .getMethod("parseOnly", org.eclipse.jdt.internal.compiler.env.ICompilationUnit[].class);
            return true;
        } catch (ReflectiveOperationException | NoClassDefFoundError absent) {
            return false;
        }
    }

    /** One line that says which compiler this process is using, for the build log. */
    public static String describe() {
        if (!available()) {
            return "ECJ: upstream " + EXPECTED_BASE_VERSION;
        }
        String base = BASE_VERSION == null ? EXPECTED_BASE_VERSION : BASE_VERSION;
        return "ECJ: custom build (patches " + PATCH_SET + " on " + base + ")";
    }

    private static String readStaticString(String field) {
        try {
            Class<?> marker = Class.forName("org.eclipse.jdt.internal.compiler.CustomBuild");
            Object value = marker.getField(field).get(null);
            return value instanceof String text ? text : null;
        } catch (ReflectiveOperationException | LinkageError absent) {
            // Upstream ECJ: the marker class does not exist, which is the normal case for the released artifact.
            return null;
        }
    }
}
