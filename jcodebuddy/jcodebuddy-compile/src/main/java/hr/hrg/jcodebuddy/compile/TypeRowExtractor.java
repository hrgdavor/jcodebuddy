// SPDX-License-Identifier: LicenseRef-GPL-3.0-with-Commons-Clause
// Copyright (c) 2026 Davor Hrg
package hr.hrg.jcodebuddy.compile;

import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeDeclaration;
import org.eclipse.jdt.internal.compiler.ast.TypeReference;

import java.util.ArrayList;
import java.util.List;

/**
 * The type rows one compiled unit proves, read from ECJ's own AST — the compile describing the source it just
 * accepted, not a second parse of it.
 *
 * <p>What a class file cannot say and this can: the **source span** of a declaration, the supertypes as they were
 * written, and the nested-type structure. That is the part of DEC-029's row a generator or a report links to, and
 * it is available here because the compiler parsed the file anyway.</p>
 *
 * <p>Deliberately narrow for now: types only (kind, modifiers, supertypes, span). Members, annotations and
 * {@code permits} are the next slice, and the guardrail is a consistency test against the source index's
 * {@code classes.json}.</p>
 */
public final class TypeRowExtractor {

    private TypeRowExtractor() {
    }

    /** Every type declared by the unit, outermost first, nested types after their enclosing type. */
    public static List<CompiledUnitListener.TypeRow> rows(CompilationUnitDeclaration unit) {
        if (unit == null || unit.types == null) {
            return List.of();
        }
        String packageName = packageOf(unit);
        char[] contents = contentsOf(unit);
        List<CompiledUnitListener.TypeRow> rows = new ArrayList<>();
        for (TypeDeclaration type : unit.types) {
            add(type, packageName, "", contents, rows);
        }
        return List.copyOf(rows);
    }

    private static void add(TypeDeclaration type, String packageName, String enclosing, char[] contents,
                            List<CompiledUnitListener.TypeRow> rows) {
        if (type == null || type.name == null) {
            return;
        }
        String name = new String(type.name);
        // `enclosing` is the enclosing type's FQN, so a nested type's name is simply appended to it.
        String fqn = enclosing.isEmpty()
                ? (packageName.isEmpty() ? name : packageName + "." + name)
                : enclosing + "." + name;
        int start = type.declarationSourceStart > 0 ? type.declarationSourceStart : type.sourceStart;
        int end = type.declarationSourceEnd > 0 ? type.declarationSourceEnd : type.sourceEnd;
        int[] startPosition = lineAndColumn(contents, start);
        int[] endPosition = lineAndColumn(contents, end);
        rows.add(new CompiledUnitListener.TypeRow(fqn, enclosing, kindOf(type), modifiersOf(type.modifiers),
                supertypesOf(type), annotationsOf(type.annotations), permitsOf(type.permittedTypes),
                membersOf(type, contents), start, end, startPosition[0], startPosition[1], endPosition[0],
                endPosition[1]));
        if (type.memberTypes != null) {
            for (TypeDeclaration nested : type.memberTypes) {
                add(nested, packageName, fqn, contents, rows);
            }
        }
    }

    /** {@code class}, {@code interface}, {@code enum}, {@code record} or {@code annotation}. */
    private static String kindOf(TypeDeclaration type) {
        // ECJ keeps every type kind in one AST class and classifies it from the modifier/kind bits.
        return switch (TypeDeclaration.kind(type.modifiers)) {
            case TypeDeclaration.INTERFACE_DECL -> "interface";
            case TypeDeclaration.ENUM_DECL -> "enum";
            case TypeDeclaration.ANNOTATION_TYPE_DECL -> "annotation";
            case TypeDeclaration.RECORD_DECL -> "record";
            default -> "class";
        };
    }

    /** Modifiers as the names {@code classes.json} uses, in a fixed order. */
    private static List<String> modifiersOf(int modifiers) {
        List<String> names = new ArrayList<>();
        if ((modifiers & java.lang.reflect.Modifier.PUBLIC) != 0) {
            names.add("public");
        }
        if ((modifiers & java.lang.reflect.Modifier.PROTECTED) != 0) {
            names.add("protected");
        }
        if ((modifiers & java.lang.reflect.Modifier.PRIVATE) != 0) {
            names.add("private");
        }
        if ((modifiers & java.lang.reflect.Modifier.ABSTRACT) != 0) {
            names.add("abstract");
        }
        if ((modifiers & java.lang.reflect.Modifier.STATIC) != 0) {
            names.add("static");
        }
        if ((modifiers & java.lang.reflect.Modifier.FINAL) != 0) {
            names.add("final");
        }
        if ((modifiers & java.lang.reflect.Modifier.STRICT) != 0) {
            names.add("strictfp");
        }
        return List.copyOf(names);
    }

    /** The annotations as written, with the leading {@code @}. */
    private static List<String> annotationsOf(org.eclipse.jdt.internal.compiler.ast.Annotation[] annotations) {
        if (annotations == null || annotations.length == 0) {
            return List.of();
        }
        List<String> names = new ArrayList<>(annotations.length);
        for (org.eclipse.jdt.internal.compiler.ast.Annotation annotation : annotations) {
            if (annotation != null && annotation.type != null) {
                names.add("@" + written(annotation.type));
            }
        }
        return List.copyOf(names);
    }

    /** The {@code permits} clause of a sealed type, as written. */
    private static List<String> permitsOf(TypeReference[] permitted) {
        if (permitted == null || permitted.length == 0) {
            return List.of();
        }
        List<String> names = new ArrayList<>(permitted.length);
        for (TypeReference reference : permitted) {
            names.add(written(reference));
        }
        return List.copyOf(names);
    }

    /** Fields, methods and constructors, in source order (fields first, then methods as ECJ stores them). */
    private static List<CompiledUnitListener.MemberRow> membersOf(TypeDeclaration type, char[] contents) {
        List<CompiledUnitListener.MemberRow> members = new ArrayList<>();
        if (type.fields != null) {
            for (org.eclipse.jdt.internal.compiler.ast.FieldDeclaration field : type.fields) {
                if (field == null || field.name == null) {
                    continue;
                }
                members.add(member(new String(field.name), "field",
                        field.type == null ? "" : written(field.type), field.modifiers, List.of(),
                        field.declarationSourceStart, field.declarationSourceEnd > 0
                                ? field.declarationSourceEnd : field.sourceEnd, contents));
            }
        }
        if (type.methods != null) {
            for (org.eclipse.jdt.internal.compiler.ast.AbstractMethodDeclaration method : type.methods) {
                if (method == null) {
                    continue;
                }
                boolean constructor = method.isConstructor();
                String name = constructor ? "<init>" : new String(method.selector == null
                        ? new char[0] : method.selector);
                String writtenType = "";
                if (!constructor && method instanceof org.eclipse.jdt.internal.compiler.ast.MethodDeclaration
                        declaration && declaration.returnType != null) {
                    writtenType = written(declaration.returnType);
                }
                List<String> parameters = new ArrayList<>();
                if (method.arguments != null) {
                    for (org.eclipse.jdt.internal.compiler.ast.Argument argument : method.arguments) {
                        if (argument != null && argument.type != null) {
                            parameters.add(written(argument.type));
                        }
                    }
                }
                members.add(member(name, constructor ? "constructor" : "method", writtenType, method.modifiers,
                        List.copyOf(parameters), method.declarationSourceStart, method.declarationSourceEnd > 0
                                ? method.declarationSourceEnd : method.sourceEnd, contents));
            }
        }
        return List.copyOf(members);
    }

    private static CompiledUnitListener.MemberRow member(String name, String kind, String writtenType,
                                                         int modifiers, List<String> parameters, int start, int end,
                                                         char[] contents) {
        int[] startPosition = lineAndColumn(contents, start);
        int[] endPosition = lineAndColumn(contents, end);
        return new CompiledUnitListener.MemberRow(name, kind, writtenType, modifiersOf(modifiers), parameters,
                startPosition[0], startPosition[1], endPosition[0], endPosition[1]);
    }

    /** The written supertypes: {@code extends} first, then {@code implements}. */
    private static List<String> supertypesOf(TypeDeclaration type) {
        List<String> names = new ArrayList<>();
        if (type.superclass != null) {
            names.add(written(type.superclass));
        }
        if (type.superInterfaces != null) {
            for (TypeReference reference : type.superInterfaces) {
                names.add(written(reference));
            }
        }
        return List.copyOf(names);
    }

    /**
     * A type reference as the source wrote it.
     *
     * <p>{@code TypeReference.toString()} is ECJ's own printer for the source spelling (generics included), which
     * is what a row carries — the same text a reader sees, not the erased binary name.</p>
     */
    private static String written(TypeReference reference) {
        try {
            return String.valueOf(reference);
        } catch (RuntimeException unprintable) {
            // getTypeName() is the *compound* name: one char[] per segment.
            char[][] name = reference.getTypeName();
            if (name == null) {
                return "";
            }
            StringBuilder text = new StringBuilder();
            for (char[] part : name) {
                text.append(text.length() == 0 ? "" : ".").append(new String(part));
            }
            return text.toString();
        }
    }

    private static String packageOf(CompilationUnitDeclaration unit) {
        if (unit.currentPackage == null || unit.currentPackage.tokens == null) {
            return "";
        }
        StringBuilder name = new StringBuilder();
        for (char[] token : unit.currentPackage.tokens) {
            name.append(name.length() == 0 ? "" : ".").append(new String(token));
        }
        return name.toString();
    }

    private static char[] contentsOf(CompilationUnitDeclaration unit) {
        if (unit.compilationResult == null || unit.compilationResult.compilationUnit == null) {
            return new char[0];
        }
        char[] contents = unit.compilationResult.compilationUnit.getContents();
        return contents == null ? new char[0] : contents;
    }

    /** 1-based line and column of a character offset, as an editor counts them. */
    private static int[] lineAndColumn(char[] contents, int offset) {
        int limit = Math.max(0, Math.min(offset, contents.length));
        int line = 1;
        int lineStart = 0;
        for (int at = 0; at < limit; at++) {
            if (contents[at] == '\n') {
                line++;
                lineStart = at + 1;
            }
        }
        return new int[]{line, limit - lineStart + 1};
    }
}
