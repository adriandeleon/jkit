package dev.jkit.core;

import dev.jkit.model.Vendor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The build tools' toolchain files that can list jkit's JDKs: Maven's {@code ~/.m2/toolchains.xml}
 * and Gradle's {@code gradle.properties}. Works out what a file should say ({@link #plan}) and
 * writes it ({@link #apply}); the editing itself is in {@link MavenToolchains} and
 * {@link GradleToolchains}.
 */
public final class Toolchains {
    private Toolchains() { }

    /** A build tool with a toolchains file. */
    public enum BuildTool {
        MAVEN("maven", "--maven"), GRADLE("gradle", "--gradle");

        private final String id;
        private final String flag;

        BuildTool(String id, String flag) {
            this.id = id;
            this.flag = flag;
        }

        public String id() {
            return id;
        }

        /** The {@code jkit toolchains} flag that writes this tool's file. */
        public String flag() {
            return flag;
        }
    }

    /** What to do with a file. */
    public enum Op { WRITE, REMOVE }

    /**
     * Where the build tool reads its toolchains from: {@code ~/.m2/toolchains.xml}, and
     * {@code $GRADLE_USER_HOME/gradle.properties} or {@code ~/.gradle/gradle.properties}.
     */
    public static Path file(BuildTool tool, Map<String, String> env, Path userHome) {
        return switch (tool) {
            case MAVEN -> userHome.resolve(".m2").resolve("toolchains.xml");
            case GRADLE -> {
                Path gradleHome = Fs.path(env.get("GRADLE_USER_HOME"));
                yield (gradleHome != null && gradleHome.isAbsolute() ? gradleHome : userHome.resolve(".gradle"))
                        .resolve("gradle.properties");
            }
        };
    }

    /**
     * The JDKs in the order a build tool should try them: newest feature release first; within one,
     * the default vendor's, then plain before JavaFX, then the newest build. Maven takes the first
     * entry that matches, so a build asking for 21 gets what {@code jkit use jdk@21} would pick.
     */
    public static List<Installed> order(List<Installed> jdks, Vendor defaultVendor) {
        List<Installed> sorted = new ArrayList<>(jdks);
        // a JDK filed under a garbled version (v0.6.0's 25.4.4.1 graalvm-ce) after every real one,
        // as jkit use takes it
        sorted.sort(Comparator.comparing((Installed i) -> !Store.plausible(i))
                .thenComparing(Comparator.comparingInt(Installed::major).reversed())
                .thenComparing(i -> !Objects.equals(i.vendor(), defaultVendor))
                .thenComparing(Installed::fx)
                .thenComparing(Installed::version, Comparator.reverseOrder())
                .thenComparing(i -> i.vendor() == null ? "" : i.vendor().name()));
        return sorted;
    }

    /**
     * A file as it is and as it would be. {@code before} is null for a file that isn't there;
     * {@code after} is what {@code op} makes of it (equal to {@code before} when nothing changes).
     * {@code managed} says whether it has jkit's marker now; {@code warnings} are for entries jkit
     * leaves alone.
     */
    public record Plan(BuildTool tool, Path file, String before, String after, boolean managed,
                       List<Installed> jdks, List<String> warnings) {
        public boolean exists() {
            return before != null;
        }

        public boolean changes() {
            return after != null && !after.equals(before);
        }

        /** {@code create}, {@code update} or {@code none}. */
        public String action() {
            return !changes() ? "none" : before == null ? "create" : "update";
        }
    }

    /** Reads {@code file} and works out what {@code op} makes of it; null {@code op} only looks. */
    public static Plan plan(BuildTool tool, Path file, List<Installed> all, Path jdkRoot, Op op) throws IOException {
        // Maven gets no early-access JDK: as <version>28</version>, first in the file, a 28-ea would
        // match a [17,) requirement ahead of the releases. Gradle matches language versions
        // exactly, so its list keeps them. plan.jdks() is what the file lists, for the counts
        List<Installed> jdks = tool == BuildTool.MAVEN
                ? all.stream().filter(j -> !j.version().isPreRelease()).toList() : all;
        String before = Files.exists(file) ? TextFiles.text(file) : null;
        boolean managed = before != null && switch (tool) {
            case MAVEN -> MavenToolchains.managed(before);
            case GRADLE -> GradleToolchains.managed(before);
        };
        List<String> warnings = new ArrayList<>();
        String after;
        if (op == Op.REMOVE) {
            after = before == null ? null : switch (tool) {
                case MAVEN -> MavenToolchains.remove(file, before);
                case GRADLE -> GradleToolchains.remove(before, jdkRoot);
            };
        } else {
            // also for a look: whether the file is current is whether writing would change it
            after = switch (tool) {
                case MAVEN -> before != null || op == Op.WRITE ? MavenToolchains.update(file, before, jdks) : null;
                case GRADLE -> before != null || op == Op.WRITE ? GradleToolchains.update(before, jdks, jdkRoot) : null;
            };
        }
        if (before != null) {
            warnings.addAll(warnings(tool, file, before, jdks, jdkRoot));
        }
        return new Plan(tool, file, before, after, managed, List.copyOf(jdks), List.copyOf(warnings));
    }

    private static List<String> warnings(BuildTool tool, Path file, String text, List<Installed> jdks, Path jdkRoot) {
        List<String> out = new ArrayList<>();
        if (tool == BuildTool.MAVEN) {
            for (MavenToolchains.HandWritten h : MavenToolchains.handWritten(text, jdkRoot)) {
                boolean listed = jdks.stream().anyMatch(j -> j.home().toAbsolutePath().normalize().equals(h.path()));
                if (!Files.isDirectory(h.path())) {
                    out.add(file + " has an entry of your own for " + h.jdkHome()
                            + ", which no longer exists: remove that <toolchain>");
                } else if (listed) {
                    out.add(file + " has an entry of your own for " + h.jdkHome()
                            + (h.beforeBlock() ? ", ahead of jkit's, so Maven picks it first" : "")
                            + "; jkit's entries list it too, so you can remove yours");
                }
            }
        } else {
            GradleToolchains.Current current = GradleToolchains.read(text);
            if (current.times() > 1) {
                out.add(file + " sets " + GradleToolchains.KEY + " " + current.times()
                        + " times; Gradle uses the last, which is the one jkit edits");
            }
        }
        return out;
    }

    /** Writes the plan's text, in the file's own encoding and with its permissions; creates the folder if needed. */
    public static void apply(Plan plan) throws IOException {
        if (!plan.changes()) {
            return;
        }
        Path dir = plan.file().toAbsolutePath().getParent();
        if (dir != null && !Files.isDirectory(AtomicFile.resolve(dir))) {
            Files.createDirectories(dir);
        }
        TextFiles.write(plan.file(), plan.after(), true);
    }
}
