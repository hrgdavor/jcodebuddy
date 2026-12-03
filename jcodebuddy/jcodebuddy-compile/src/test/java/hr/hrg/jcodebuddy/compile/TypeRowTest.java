// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The declaration rows come from ECJ's own AST, in the same pass that compiles — so the compile describes the
 * source it accepted instead of a second parse describing it later.
 */
class TypeRowTest {

    @TempDir
    Path temp;

    private Path source(String packageName, String name, String body) throws IOException {
        Path file = temp.resolve("src/main/java").resolve(packageName.replace('.', '/')).resolve(name + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package " + packageName + ";\n\n" + body + "\n", StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void rowsCarryKindModifiersSupertypesAnnotationsPermitsMembersAndSpans() throws Exception {
        source("demo", "Base", "public class Base {}");
        source("demo", "Marker", "public interface Marker {}");
        source("demo", "Kind", "public enum Kind { A, B }");
        source("demo", "Point", "public record Point(int x, int y) {}");
        source("demo", "Api", "public @interface Api {}");
        Path impl = source("demo", "Impl", "@Deprecated\n"
                + "public sealed abstract class Impl extends Base implements Marker permits Impl.Leaf {\n"
                + "    private final int count;\n"
                + "    protected Impl(int count) { this.count = count; }\n"
                + "    public int count(int delta) { return count + delta; }\n"
                + "    public static final class Leaf extends Impl { Leaf() { super(0); } }\n"
                + "}");

        Path binDir = temp.resolve("classes");
        Files.createDirectories(binDir);
        Map<Path, List<CompiledUnitListener.TypeRow>> rowsByFile = new LinkedHashMap<>();
        EcjIncrementalCompiler compiler = new EcjIncrementalCompiler(
                List.of(temp.resolve("src/main/java")), binDir, "");
        compiler.setUnitListener(new CompiledUnitListener() {
            @Override
            public void unit(Path source, List<CompiledClass> classes, List<String> errors) {
            }

            @Override
            public void typeRows(Path source, List<TypeRow> rows) {
                rowsByFile.put(source, new ArrayList<>(rows));
            }
        });
        Assertions.assertTrue(compiler.compile(new LinkedHashSet<>(List.of(
                temp.resolve("src/main/java/demo/Base.java"),
                temp.resolve("src/main/java/demo/Marker.java"),
                temp.resolve("src/main/java/demo/Kind.java"),
                temp.resolve("src/main/java/demo/Point.java"),
                temp.resolve("src/main/java/demo/Api.java"),
                impl))), "fixture must compile: " + compiler.lastErrors());

        Map<String, CompiledUnitListener.TypeRow> byFqn = new LinkedHashMap<>();
        rowsByFile.values().forEach(rows -> rows.forEach(row -> byFqn.put(row.fqn(), row)));

        Assertions.assertEquals(Set.of("demo.Base", "demo.Marker", "demo.Kind", "demo.Point", "demo.Api",
                "demo.Impl", "demo.Impl.Leaf"), byFqn.keySet());
        Assertions.assertEquals("class", byFqn.get("demo.Base").kind());
        Assertions.assertEquals("interface", byFqn.get("demo.Marker").kind());
        Assertions.assertEquals("enum", byFqn.get("demo.Kind").kind());
        Assertions.assertEquals("record", byFqn.get("demo.Point").kind());
        Assertions.assertEquals("annotation", byFqn.get("demo.Api").kind());

        CompiledUnitListener.TypeRow implRow = byFqn.get("demo.Impl");
        Assertions.assertTrue(implRow.modifiers().contains("public"), implRow.modifiers().toString());
        Assertions.assertTrue(implRow.modifiers().contains("abstract"), implRow.modifiers().toString());
        Assertions.assertEquals(List.of("Base", "Marker"), implRow.supertypes());
        Assertions.assertTrue(implRow.startLine() >= 3, "the declaration's line, not line 1: " + implRow.startLine());
        Assertions.assertTrue(implRow.endLine() >= implRow.startLine());
        Assertions.assertEquals("demo.Impl", byFqn.get("demo.Impl.Leaf").enclosing());

        Assertions.assertEquals(List.of("Impl.Leaf"), implRow.permits());
        Assertions.assertEquals(List.of("@Deprecated"), implRow.annotations());

        Map<String, CompiledUnitListener.MemberRow> members = new LinkedHashMap<>();
        implRow.members().forEach(member -> members.put(member.kind() + ":" + member.name(), member));
        Assertions.assertEquals(Set.of("field:count", "constructor:<init>", "method:count"), members.keySet());

        CompiledUnitListener.MemberRow field = members.get("field:count");
        Assertions.assertEquals("int", field.writtenType());
        Assertions.assertTrue(field.modifiers().contains("private"), field.modifiers().toString());
        Assertions.assertTrue(field.modifiers().contains("final"), field.modifiers().toString());
        Assertions.assertEquals(List.of(), field.parameterTypes());

        CompiledUnitListener.MemberRow method = members.get("method:count");
        Assertions.assertEquals("int", method.writtenType());
        Assertions.assertEquals(List.of("int"), method.parameterTypes());
        Assertions.assertTrue(method.modifiers().contains("public"), method.modifiers().toString());
        Assertions.assertTrue(method.startLine() > implRow.startLine(), "a member's span is its own");

        CompiledUnitListener.MemberRow constructor = members.get("constructor:<init>");
        Assertions.assertEquals(List.of("int"), constructor.parameterTypes());
        Assertions.assertTrue(constructor.modifiers().contains("protected"), constructor.modifiers().toString());
    }

    @Test
    void anEmptyUnitHasNoRows() {
        Assertions.assertEquals(List.of(), TypeRowExtractor.rows(null));
    }
}
