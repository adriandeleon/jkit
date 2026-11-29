package dev.jkit.core;

import dev.jkit.model.JkitException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * jkit's entries in Maven's {@code ~/.m2/toolchains.xml}: one {@code <toolchain>} per JDK, between
 * two marker comments. Edited as text, so everything outside the markers (the user's own entries,
 * comments, formatting) stays byte for byte as it was.
 */
public final class MavenToolchains {
    /** How jkit's begin marker starts; the rest of the comment is for people reading the file. */
    static final String BEGIN = "<!-- jkit toolchains: begin";
    static final String BEGIN_COMMENT = BEGIN + ". jkit rewrites the entries from here to the end marker -->";
    static final String END_COMMENT = "<!-- jkit toolchains: end -->";
    private static final String CLOSE = "</toolchains>";
    private static final Pattern JDK_HOME = Pattern.compile("<jdkHome>\\s*([^<]*?)\\s*</jdkHome>");

    private MavenToolchains() { }

    /**
     * Whether the text has jkit's begin marker, so later installs and removals keep the block
     * current (or, for a block someone broke, warn about it).
     */
    public static boolean managed(String text) {
        return text != null && markers(null, text).begin >= 0;
    }

    /**
     * The text with jkit's block listing {@code jdks}, in that order: the block replaced where it
     * is, else added just before {@code </toolchains>}; a whole new file for a null text.
     */
    public static String update(Path file, String text, List<Installed> jdks) {
        if (text == null) {
            String nl = "\n";
            return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" + nl
                    + "<toolchains xmlns=\"http://maven.apache.org/TOOLCHAINS/1.1.0\"" + nl
                    + "    xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"" + nl
                    + "    xsi:schemaLocation=\"http://maven.apache.org/TOOLCHAINS/1.1.0"
                    + " https://maven.apache.org/xsd/toolchains-1.1.0.xsd\">" + nl
                    + block(jdks, "  ", nl)
                    + CLOSE + nl;
        }
        String nl = Lines.ending(text);
        Markers m = markers(file, text);
        if (m.begin >= 0) {
            int from = lineStart(text, m.begin);
            int to = lineEnd(text, m.endEnd);
            String before = text.substring(from, m.begin);
            if (before.isBlank() && to > m.endEnd) {
                return text.substring(0, from) + block(jdks, before, nl) + text.substring(to);
            }
            // other text on the markers' lines: replace just the markers and what is between them
            String indent = indent(text);
            String b = block(jdks, indent, nl);
            return text.substring(0, m.begin) + b.substring(indent.length(), b.length() - nl.length())
                    + text.substring(m.endEnd);
        }
        int from = lineStart(text, m.close);
        String indent = indent(text);
        if (text.substring(from, m.close).isBlank()) {
            return text.substring(0, from) + block(jdks, indent, nl) + text.substring(from);
        }
        return text.substring(0, m.close) + nl + block(jdks, indent, nl) + text.substring(m.close);
    }

    /** The text without jkit's block (and the line breaks around it); the text itself when it has none. */
    public static String remove(Path file, String text) {
        Markers m = markers(file, text);
        if (m.begin < 0) {
            return text;
        }
        int from = lineStart(text, m.begin);
        int to = lineEnd(text, m.endEnd);
        if (text.substring(from, m.begin).isBlank() && to > m.endEnd) {
            return text.substring(0, from) + text.substring(to);
        }
        return text.substring(0, m.begin) + text.substring(m.endEnd);
    }

    /**
     * The {@code jdkHome}s outside jkit's block that are under {@code jdkRoot} (jkit's JDK folder):
     * entries a user wrote by hand, as jkit's docs once said to. {@code beforeBlock} is true when
     * one comes before jkit's block, so Maven tries it first.
     */
    public record HandWritten(String jdkHome, Path path, boolean beforeBlock) { }

    public static List<HandWritten> handWritten(String text, Path jdkRoot) {
        Markers m = markers(null, text);
        String masked = mask(text);
        List<HandWritten> found = new ArrayList<>();
        Matcher matcher = JDK_HOME.matcher(masked);
        while (matcher.find()) {
            if (m.begin >= 0 && matcher.start() > m.begin && matcher.start() < m.endEnd) {
                continue;
            }
            String value = unescape(text.substring(matcher.start(1), matcher.end(1)));
            try {
                Path path = Path.of(value).toAbsolutePath().normalize();
                if (path.startsWith(jdkRoot.toAbsolutePath().normalize())) {
                    found.add(new HandWritten(value, path, m.begin < 0 || matcher.start() < m.begin));
                }
            } catch (InvalidPathException e) {
                // not a path on this system: nothing jkit wrote or can check
            }
        }
        return found;
    }

    /** One {@code <toolchain>} per JDK between the markers, each line indented by {@code indent}. */
    static String block(List<Installed> jdks, String indent, String nl) {
        String i1 = indent;
        String i2 = indent + indent;
        String i3 = i2 + indent;
        StringBuilder b = new StringBuilder();
        b.append(i1).append(BEGIN_COMMENT).append(nl);
        for (Installed jdk : jdks) {
            if (jdk.version().isPreRelease()) {
                // <version>28</version> for 28-ea would come first and match [17,): Maven would
                // build with an early-access JDK that nothing asked for
                continue;
            }
            b.append(i1).append("<toolchain>").append(nl)
                    .append(i2).append("<type>jdk</type>").append(nl)
                    .append(i2).append("<provides>").append(nl)
                    .append(i3).append("<version>").append(jdk.major()).append("</version>").append(nl);
            if (jdk.vendor() != null) {
                b.append(i3).append("<vendor>").append(escape(jdk.vendor().name())).append("</vendor>").append(nl);
            }
            b.append(i2).append("</provides>").append(nl)
                    .append(i2).append("<configuration>").append(nl)
                    .append(i3).append("<jdkHome>").append(escape(jdk.home().toAbsolutePath().toString()))
                    .append("</jdkHome>").append(nl)
                    .append(i2).append("</configuration>").append(nl)
                    .append(i1).append("</toolchain>").append(nl);
        }
        b.append(i1).append(END_COMMENT).append(nl);
        return b.toString();
    }

    /**
     * Where jkit's markers and the closing tag are, outside comments and CDATA; -1 for none. A
     * null {@code file} never fails; otherwise a block jkit can't edit safely is refused.
     */
    private record Markers(int begin, int endEnd, int close) { }

    private static Markers markers(Path file, String text) {
        int begin = -1;
        int endStart = -1;
        int endEnd = -1;
        int close = -1;
        int i = 0;
        while (i < text.length()) {
            if (text.startsWith("<!--", i)) {
                int stop = text.indexOf("-->", i + 4);
                int after = stop < 0 ? text.length() : stop + 3;
                String comment = text.substring(i, after);
                if (comment.startsWith(BEGIN)) {
                    if (begin >= 0 && file != null) {
                        throw broken(file, "has jkit's begin marker twice");
                    }
                    begin = begin >= 0 ? begin : i;
                } else if (comment.equals(END_COMMENT)) {
                    if (endStart >= 0 && file != null) {
                        throw broken(file, "has jkit's end marker twice");
                    }
                    endStart = endStart >= 0 ? endStart : i;
                    endEnd = endEnd >= 0 ? endEnd : after;
                }
                i = after;
            } else if (text.startsWith("<![CDATA[", i)) {
                int stop = text.indexOf("]]>", i);
                i = stop < 0 ? text.length() : stop + 3;
            } else {
                if (text.startsWith(CLOSE, i)) {
                    close = i;
                }
                i++;
            }
        }
        if (file == null) {
            return new Markers(begin, endEnd, close); // lenient: only whether there is a begin marker
        }
        if (begin >= 0 != endStart >= 0 || begin >= 0 && endStart < begin) {
            throw broken(file, "has only one of jkit's two markers, or the end before the begin");
        }
        if (close < 0) {
            throw new JkitException(file + " has no </toolchains>, so jkit can't tell where its entries go;"
                    + " nothing changed", "fix the file, or move it away and run the command again");
        }
        if (begin >= 0 && close < endEnd) {
            throw broken(file, "has jkit's entries after </toolchains>");
        }
        return new Markers(begin, endEnd, close);
    }

    private static JkitException broken(Path file, String what) {
        return new JkitException(file + " " + what + "; nothing changed",
                "remove the lines between \"" + BEGIN + "\" and \"" + END_COMMENT + "\" and the markers, then run the command again");
    }

    /** The text with comments and CDATA blanked out (same length), so searches skip them. */
    private static String mask(String text) {
        StringBuilder b = new StringBuilder(text);
        int i = 0;
        while (i < text.length()) {
            int stop;
            if (text.startsWith("<!--", i)) {
                stop = text.indexOf("-->", i + 4);
                stop = stop < 0 ? text.length() : stop + 3;
            } else if (text.startsWith("<![CDATA[", i)) {
                stop = text.indexOf("]]>", i);
                stop = stop < 0 ? text.length() : stop + 3;
            } else {
                i++;
                continue;
            }
            for (int j = i; j < stop; j++) {
                b.setCharAt(j, ' ');
            }
            i = stop;
        }
        return b.toString();
    }

    /** The indentation of the file's first {@code <toolchain>}, else two spaces. */
    private static String indent(String text) {
        Matcher m = Pattern.compile("(?m)^([ \\t]+)<toolchain[\\s>]").matcher(mask(text));
        return m.find() ? m.group(1) : "  ";
    }

    private static int lineStart(String text, int at) {
        int i = at;
        while (i > 0 && text.charAt(i - 1) != '\n' && text.charAt(i - 1) != '\r') {
            i--;
        }
        return i;
    }

    /** Past the line break after {@code at} if only blanks come before it; else {@code at}. */
    private static int lineEnd(String text, int at) {
        int i = at;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        if (i == text.length()) {
            return i;
        }
        if (text.startsWith("\r\n", i)) {
            return i + 2;
        }
        if (text.charAt(i) == '\n' || text.charAt(i) == '\r') {
            return i + 1;
        }
        return at;
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&amp;", "&");
    }
}
