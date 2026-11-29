package dev.jkit.core;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * jkit's JDKs in Gradle's {@code gradle.properties}: the paths under jkit's JDK folder in
 * {@code org.gradle.java.installations.paths}, with a marker comment above the property. Other
 * paths in it stay, in their order; every other line of the file stays as it was.
 */
public final class GradleToolchains {
    public static final String KEY = "org.gradle.java.installations.paths";
    static final String MARKER = "# jkit toolchains:";

    private GradleToolchains() { }

    /** What the file says now: the property's paths (the last one, which Gradle uses) and how often it is set. */
    public record Current(List<String> paths, int times, boolean managed) { }

    public static Current read(String text) {
        Parsed p = parse(text);
        return new Current(p.last() == null ? List.of() : p.last().paths(), p.properties().size(), !p.markers().isEmpty());
    }

    /** Whether the file has jkit's marker, so later installs and removals keep it current. */
    public static boolean managed(String text) {
        return text != null && !parse(text).markers().isEmpty();
    }

    /**
     * The text with the property listing the paths it has that aren't under {@code jdkRoot},
     * then {@code jdks}; a new file for a null text. With no path left, the property line goes
     * and the marker stays.
     */
    public static String update(String text, List<Installed> jdks, Path jdkRoot) {
        List<String> paths = new ArrayList<>();
        Parsed p = parse(text == null ? "" : text);
        if (p.last() != null) {
            p.last().paths().stream().filter(s -> !under(s, jdkRoot)).forEach(paths::add);
        }
        for (Installed jdk : jdks) {
            paths.add(jdk.home().toAbsolutePath().toString());
        }
        return edit(text == null ? "" : text, p, paths, marker(jdkRoot));
    }

    /** The text without jkit's marker and its paths: the property stays if other paths are left. */
    public static String remove(String text, Path jdkRoot) {
        Parsed p = parse(text);
        if (p.last() == null && p.markers().isEmpty()) {
            return text;
        }
        List<String> paths = p.last() == null ? List.of()
                : p.last().paths().stream().filter(s -> !under(s, jdkRoot)).toList();
        return edit(text, p, paths, null);
    }

    static String marker(Path jdkRoot) {
        return MARKER + " jkit rewrites the paths under " + jdkRoot.toAbsolutePath()
                + " on the next line; your own paths stay";
    }

    /** Whether a path from the property is under jkit's JDK folder (so jkit's to replace). */
    static boolean under(String path, Path jdkRoot) {
        try {
            return Path.of(path).toAbsolutePath().normalize().startsWith(jdkRoot.toAbsolutePath().normalize());
        } catch (InvalidPathException e) {
            return false;
        }
    }

    /**
     * Rebuilds the text: the marker lines out, and at the last property (else at the first
     * marker, else at the end) the marker (if any) and the property (if it has paths).
     */
    private static String edit(String text, Parsed p, List<String> paths, String marker) {
        List<Lines.Line> lines = Lines.of(text);
        String nl = Lines.ending(text);
        String insert = (marker == null ? "" : marker + nl) + (paths.isEmpty() ? "" : KEY + "=" + escape(String.join(",", paths)) + nl);
        int at = p.last() != null ? p.last().first() : !p.markers().isEmpty() ? p.markers().getFirst() : lines.size();
        int skipTo = p.last() != null ? p.last().last() : -1;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            Lines.Line line = lines.get(i);
            if (i == at) {
                b.append(insert);
            }
            if (p.markers().contains(i) || i >= at && i <= skipTo) {
                continue;
            }
            b.append(text, line.start(), line.next());
            if (i == lines.size() - 1 && line.next() == line.end() && at == lines.size() && !insert.isEmpty()) {
                b.append(nl); // the last line had no line break: give it one before the added lines
            }
        }
        if (at == lines.size()) {
            b.append(insert);
        }
        return b.toString();
    }

    /** A logical line setting the property: physical lines {@code first..last}, and its paths. */
    private record Property(int first, int last, List<String> paths) { }

    private record Parsed(List<Property> properties, List<Integer> markers) {
        Property last() {
            return properties.isEmpty() ? null : properties.getLast();
        }
    }

    /**
     * The property's logical lines and jkit's marker lines, as {@link Properties#load} reads the
     * file: a line ending in an odd number of backslashes goes on, comments ({@code #}, {@code !})
     * and blank lines don't.
     */
    private static Parsed parse(String text) {
        List<Lines.Line> lines = Lines.of(text);
        List<Property> props = new ArrayList<>();
        List<Integer> markers = new ArrayList<>();
        int i = 0;
        while (i < lines.size()) {
            String line = lines.get(i).text().stripLeading();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("!")) {
                if (line.startsWith(MARKER)) {
                    markers.add(i);
                }
                i++;
                continue;
            }
            int first = i;
            StringBuilder logical = new StringBuilder(lines.get(i).text());
            while (continues(lines.get(i).text()) && i + 1 < lines.size()) {
                i++;
                logical.append('\n').append(lines.get(i).text());
            }
            Properties one = new Properties();
            try {
                one.load(new StringReader(logical.toString()));
            } catch (IOException e) {
                throw new UncheckedIOException(e); // a StringReader doesn't fail
            } catch (IllegalArgumentException e) {
                i++;
                continue; // a malformed \\u escape: Gradle can't read the file either, and this line isn't jkit's
            }
            if (one.containsKey(KEY)) {
                List<String> paths = new ArrayList<>();
                for (String s : one.getProperty(KEY).split(",")) {
                    if (!s.isBlank()) {
                        paths.add(s.strip());
                    }
                }
                props.add(new Property(first, i, paths));
            }
            i++;
        }
        return new Parsed(props, markers);
    }

    private static boolean continues(String line) {
        int n = 0;
        for (int j = line.length() - 1; j >= 0 && line.charAt(j) == '\\'; j--) {
            n++;
        }
        return n % 2 == 1;
    }

    /**
     * A value as {@link Properties#load} reads it back: backslashes doubled (Windows paths), a
     * leading space kept, and characters outside ASCII as {@code \}{@code uXXXX}, which reads the
     * same whether the file is read as UTF-8 or as Latin-1.
     */
    static String escape(String value) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') {
                b.append("\\\\");
            } else if (c == ' ' && i == 0) {
                b.append("\\ ");
            } else if (c < 0x20 || c > 0x7e) {
                b.append(String.format("\\u%04X", (int) c));
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }
}
