package dev.jkit.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.jkit.model.JkitException;
import dev.jkit.model.Perms;
import dev.jkit.model.Tool;
import dev.jkit.model.Vendor;
import dev.jkit.model.Version;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.io.StringReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Maven's toolchains.xml and Gradle's gradle.properties listing jkit's JDKs. */
class ToolchainsTest {
    /** Not a real folder: the editing is text only. Absolute on every OS. */
    private static final Path ROOT = Path.of("").toAbsolutePath().resolve("u").resolve(".jkit").resolve("tools").resolve("jdk");
    private static final Path FILE = ROOT.resolveSibling("toolchains.xml");

    private static Installed jdk(String version, String vendor, boolean fx) {
        Vendor v = Vendor.fromFoojay(vendor);
        Version ver = Version.parse(version);
        return new Installed(Tool.JDK, ver, v, ROOT.resolve(Installed.dirName(ver, v, fx)), fx);
    }

    private static final Installed T21 = jdk("21.0.9+10", "temurin", false);
    private static final Installed Z17 = jdk("17.0.17+10", "zulu", false);

    private static String home(Installed i) {
        return i.home().toString();
    }

    private static String entry(String indent, Installed i) {
        String i2 = indent + indent;
        String i3 = i2 + indent;
        return indent + "<toolchain>\n" + i2 + "<type>jdk</type>\n" + i2 + "<provides>\n"
                + i3 + "<version>" + i.major() + "</version>\n" + i3 + "<vendor>" + i.vendor().name() + "</vendor>\n"
                + i2 + "</provides>\n" + i2 + "<configuration>\n" + i3 + "<jdkHome>" + home(i) + "</jdkHome>\n"
                + i2 + "</configuration>\n" + indent + "</toolchain>\n";
    }

    private static String block(String indent, Installed... jdks) {
        StringBuilder b = new StringBuilder(indent + MavenToolchains.BEGIN_COMMENT + "\n");
        for (Installed i : jdks) {
            b.append(entry(indent, i));
        }
        return b.append(indent).append(MavenToolchains.END_COMMENT).append("\n").toString();
    }

    // --- order

    @Test
    void newestReleaseFirstThenTheDefaultVendorThenPlainThenNewestBuild() {
        Installed z21 = jdk("21.0.9+10", "zulu", false);
        Installed t21old = jdk("21.0.8+9", "temurin", false);
        Installed z21fx = jdk("21.0.9+10", "zulu", true);
        Installed t25 = jdk("25.0.1+8", "temurin", false);
        List<Installed> sorted = Toolchains.order(List.of(Z17, z21fx, t21old, z21, T21, t25), Vendor.of("zulu"));
        assertThat(sorted).containsExactly(t25, z21, z21fx, T21, t21old, Z17);
    }

    @Test
    void aJdkFiledUnderAGarbledVersionComesAfterEveryRealOne() {
        // v0.6.0 installed GraalVM CE 25i4 as 25.4.4.1: Maven takes the first 25, which must be a real one
        Installed garbled = jdk("25.4.4.1", "graalvm_community", false);
        Installed real = jdk("25.0.2", "graalvm_community", false);
        assertThat(Toolchains.order(List.of(garbled, real, T21), Vendor.of("graalvm-ce")))
                .containsExactly(real, T21, garbled);
    }

    // --- Maven

    @Test
    void aNewMavenFileHasTheHeaderAndTheBlock() {
        String text = MavenToolchains.update(FILE, null, List.of(T21, Z17));
        assertThat(text).startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<toolchains xmlns=")
                .contains(block("  ", T21, Z17))
                .endsWith("</toolchains>\n");
        assertThat(MavenToolchains.managed(text)).isTrue();
    }

    @Test
    void thePlanListsWhatEachFileGets(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        List<Installed> all = List.of(jdk("28-ea+5", "temurin", false), T21, Z17);
        assertThat(Toolchains.plan(Toolchains.BuildTool.MAVEN, dir.resolve("toolchains.xml"), all, dir,
                Toolchains.Op.WRITE).jdks()).containsExactly(T21, Z17);
        assertThat(Toolchains.plan(Toolchains.BuildTool.GRADLE, dir.resolve("gradle.properties"), all, dir,
                Toolchains.Op.WRITE).jdks()).hasSize(3); // Gradle matches exact language versions
    }

    @Test
    void anEarlyAccessJdkIsNotListedForMaven() {
        // <version>28</version> would match [17,) ahead of the releases
        String text = MavenToolchains.update(FILE, null, List.of(jdk("28-ea+5", "temurin", false), T21, Z17));
        assertThat(text).contains(block("  ", T21, Z17)).doesNotContain("28-ea").doesNotContain("<version>28<");
    }

    @Test
    void theBlockGoesBeforeTheClosingTagAndTheUsersEntriesStay() {
        String mine = "<?xml version=\"1.0\"?>\n<!-- mine -->\n<toolchains>\n    <toolchain>\n        <type>jdk</type>\n"
                + "        <configuration><jdkHome>/opt/jdk8</jdkHome></configuration>\n    </toolchain>\n</toolchains>\n";
        String text = MavenToolchains.update(FILE, mine, List.of(T21));
        assertThat(text).isEqualTo(mine.replace("</toolchains>\n", block("    ", T21) + "</toolchains>\n"));
    }

    @Test
    void anUpdateReplacesOnlyTheBlock() {
        String before = "<toolchains>\r\n  <!-- before -->\r\n" + block("  ", T21).replace("\n", "\r\n")
                + "  <!-- after -->\r\n</toolchains>";
        String after = MavenToolchains.update(FILE, before, List.of(Z17));
        assertThat(after).isEqualTo("<toolchains>\r\n  <!-- before -->\r\n" + block("  ", Z17).replace("\n", "\r\n")
                + "  <!-- after -->\r\n</toolchains>");
        assertThat(MavenToolchains.update(FILE, after, List.of(Z17))).isEqualTo(after);
    }

    @Test
    void noJdksLeavesTheMarkersSoTheFileStaysManaged() {
        String text = MavenToolchains.update(FILE, "<toolchains>\n" + block("  ", T21) + "</toolchains>\n", List.of());
        assertThat(text).isEqualTo("<toolchains>\n" + block("  ") + "</toolchains>\n");
        assertThat(MavenToolchains.managed(text)).isTrue();
    }

    @Test
    void removeTakesTheBlockOutAndNothingElse() {
        String mine = "<toolchains>\n  <!-- mine -->\n</toolchains>\n";
        String text = MavenToolchains.update(FILE, mine, List.of(T21, Z17));
        assertThat(MavenToolchains.remove(FILE, text)).isEqualTo(mine);
        assertThat(MavenToolchains.remove(FILE, mine)).isEqualTo(mine);
    }

    @Test
    void aClosingTagOrMarkersInsideACommentDontCount() {
        String mine = "<toolchains>\n  <!-- </toolchains> -->\n  <![CDATA[ <!-- jkit toolchains: end --> ]]>\n</toolchains>\n";
        String text = MavenToolchains.update(FILE, mine, List.of(T21));
        assertThat(text).isEqualTo(mine.substring(0, mine.length() - "</toolchains>\n".length())
                + block("  ", T21) + "</toolchains>\n");
    }

    @Test
    void aFileJkitCantPlaceItsEntriesInIsRefused() {
        assertThatThrownBy(() -> MavenToolchains.update(FILE, "<toolchains/>\n", List.of(T21)))
                .isInstanceOf(JkitException.class).hasMessageContaining("no </toolchains>");
        String onlyBegin = "<toolchains>\n  " + MavenToolchains.BEGIN_COMMENT + "\n</toolchains>\n";
        assertThatThrownBy(() -> MavenToolchains.update(FILE, onlyBegin, List.of(T21)))
                .isInstanceOf(JkitException.class).hasMessageContaining("only one of jkit's two markers");
        String twice = "<toolchains>\n" + block("  ", T21) + block("  ", T21) + "</toolchains>\n";
        assertThatThrownBy(() -> MavenToolchains.update(FILE, twice, List.of(T21)))
                .isInstanceOf(JkitException.class).hasMessageContaining("twice");
        assertThat(MavenToolchains.managed(twice)).isTrue(); // so a refresh tries, and warns
    }

    @Test
    void pathsAreEscaped() {
        Installed odd = new Installed(Tool.JDK, Version.parse("21.0.9+10"), Vendor.fromFoojay("temurin"),
                ROOT.resolve("a&b"), false);
        assertThat(MavenToolchains.update(FILE, null, List.of(odd))).contains("<jdkHome>" + home(odd).replace("&", "&amp;") + "</jdkHome>");
    }

    @Test
    void handWrittenEntriesIntoJkitsFolderAreFound() {
        String text = "<toolchains>\n  <toolchain><configuration><jdkHome> " + home(Z17)
                + " </jdkHome></configuration></toolchain>\n  <toolchain><configuration><jdkHome>/opt/jdk8</jdkHome>"
                + "</configuration></toolchain>\n" + block("  ", T21) + "</toolchains>\n";
        assertThat(MavenToolchains.handWritten(text, ROOT))
                .containsExactly(new MavenToolchains.HandWritten(home(Z17), Z17.home(), true));
    }

    // --- Gradle

    private static String gradlePaths(String text) throws Exception {
        Properties p = new Properties();
        p.load(new StringReader(text));
        return p.getProperty(GradleToolchains.KEY);
    }

    @Test
    void aNewGradleFileHasTheMarkerAndTheProperty() throws Exception {
        String text = GradleToolchains.update(null, List.of(T21, Z17), ROOT);
        assertThat(text).startsWith(GradleToolchains.MARKER);
        assertThat(gradlePaths(text)).isEqualTo(home(T21) + "," + home(Z17));
        assertThat(GradleToolchains.managed(text)).isTrue();
    }

    @Test
    void theUsersOwnPathsAndLinesStayAndJkitsAreReplaced() throws Exception {
        String before = "org.gradle.daemon=true\n" + GradleToolchains.KEY + " = /opt/jdk-17 , \\\n    "
                + GradleToolchains.escape(home(Z17)) + "\n# end\n";
        String after = GradleToolchains.update(before, List.of(T21), ROOT);
        assertThat(after).startsWith("org.gradle.daemon=true\n" + GradleToolchains.marker(ROOT) + "\n" + GradleToolchains.KEY + "=")
                .endsWith("\n# end\n");
        assertThat(gradlePaths(after)).isEqualTo("/opt/jdk-17," + home(T21));
        assertThat(GradleToolchains.update(after, List.of(T21), ROOT)).isEqualTo(after);
    }

    @Test
    void aFileWithoutTheMarkerIsNotManaged() {
        assertThat(GradleToolchains.managed(GradleToolchains.KEY + "=" + GradleToolchains.escape(home(T21)) + "\n")).isFalse();
    }

    @Test
    void theLastOfTwoSettingsIsTheOneEdited() throws Exception {
        String before = GradleToolchains.KEY + "=/first\nx=1\n" + GradleToolchains.KEY + "=/second\n";
        String after = GradleToolchains.update(before, List.of(T21), ROOT);
        assertThat(after).startsWith(GradleToolchains.KEY + "=/first\nx=1\n" + GradleToolchains.MARKER);
        assertThat(gradlePaths(after)).isEqualTo("/second," + home(T21));
        assertThat(GradleToolchains.read(after).times()).isEqualTo(2);
    }

    @Test
    void noJdksAndNoOtherPathsDropsThePropertyButKeepsTheMarker() {
        String text = GradleToolchains.update("a=1", List.of(T21), ROOT);
        assertThat(text).startsWith("a=1\n" + GradleToolchains.MARKER);
        String empty = GradleToolchains.update(text, List.of(), ROOT);
        assertThat(empty).isEqualTo("a=1\n" + GradleToolchains.marker(ROOT) + "\n");
        assertThat(GradleToolchains.update(empty, List.of(Z17), ROOT)).isEqualTo(GradleToolchains.update(text, List.of(Z17), ROOT));
    }

    @Test
    void removeKeepsTheUsersPaths() throws Exception {
        String text = GradleToolchains.update("# mine\n" + GradleToolchains.KEY + "=/opt/jdk-17\n", List.of(T21), ROOT);
        String removed = GradleToolchains.remove(text, ROOT);
        assertThat(removed).isEqualTo("# mine\n" + GradleToolchains.KEY + "=/opt/jdk-17\n");
        String onlyJkit = GradleToolchains.update("# mine\n", List.of(T21), ROOT);
        assertThat(GradleToolchains.remove(onlyJkit, ROOT)).isEqualTo("# mine\n");
        assertThat(GradleToolchains.remove("# mine\n", ROOT)).isEqualTo("# mine\n");
    }

    @Test
    void valuesAreEscapedSoPropertiesReadsThemBack() throws Exception {
        String value = "C:\\Users\\Jos\u00e9\\.jkit\\tools\\jdk\\21";
        String escaped = GradleToolchains.escape(value);
        assertThat(escaped).isEqualTo("C:\\\\Users\\\\Jos\\u00E9\\\\.jkit\\\\tools\\\\jdk\\\\21");
        assertThat(gradlePaths(GradleToolchains.KEY + "=" + escaped)).isEqualTo(value);
    }

    // --- files

    @Test
    void whereTheFilesAre(@TempDir Path tmp) {
        assertThat(Toolchains.file(Toolchains.BuildTool.MAVEN, Map.of(), tmp)).isEqualTo(tmp.resolve(".m2/toolchains.xml"));
        assertThat(Toolchains.file(Toolchains.BuildTool.GRADLE, Map.of(), tmp)).isEqualTo(tmp.resolve(".gradle/gradle.properties"));
        Path gradleHome = tmp.resolve("gh");
        assertThat(Toolchains.file(Toolchains.BuildTool.GRADLE, Map.of("GRADLE_USER_HOME", gradleHome.toString()), tmp))
                .isEqualTo(gradleHome.resolve("gradle.properties"));
        assertThat(Toolchains.file(Toolchains.BuildTool.GRADLE, Map.of("GRADLE_USER_HOME", "relative"), tmp))
                .isEqualTo(tmp.resolve(".gradle/gradle.properties"));
    }

    @Test
    void applyCreatesTheFolderAndKeepsAFilesPermissions(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve(".m2/toolchains.xml");
        Toolchains.Plan plan = Toolchains.plan(Toolchains.BuildTool.MAVEN, file, List.of(T21), ROOT, Toolchains.Op.WRITE);
        assertThat(plan.action()).isEqualTo("create");
        Toolchains.apply(plan);
        assertThat(Files.readString(file)).contains(home(T21));
        Toolchains.Plan again = Toolchains.plan(Toolchains.BuildTool.MAVEN, file, List.of(T21), ROOT, Toolchains.Op.WRITE);
        assertThat(again.managed()).isTrue();
        assertThat(again.action()).isEqualTo("none");

        assumeTrue(Perms.posix());
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        Toolchains.apply(Toolchains.plan(Toolchains.BuildTool.MAVEN, file, List.of(Z17), ROOT, Toolchains.Op.WRITE));
        assertThat(Files.readString(file)).contains(home(Z17)).doesNotContain(home(T21));
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
    }

    @Test
    void aLookAtAMissingFileWritesNothing(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve(".gradle/gradle.properties");
        Toolchains.Plan plan = Toolchains.plan(Toolchains.BuildTool.GRADLE, file, List.of(T21), ROOT, null);
        assertThat(plan.exists()).isFalse();
        assertThat(plan.changes()).isFalse();
        Toolchains.apply(plan);
        assertThat(tmp.resolve(".gradle")).doesNotExist();
    }

    @Test
    void staleHandWrittenEntriesAreWarnedAbout(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve(".jkit/tools/jdk");
        Path gone = root.resolve("17.0.1+12-temurin");
        Path file = tmp.resolve("toolchains.xml");
        Files.writeString(file, "<toolchains>\n  <toolchain><configuration><jdkHome>" + gone
                + "</jdkHome></configuration></toolchain>\n</toolchains>\n");
        Toolchains.Plan plan = Toolchains.plan(Toolchains.BuildTool.MAVEN, file, List.of(), root, null);
        assertThat(plan.managed()).isFalse();
        assertThat(plan.warnings()).singleElement().asString().contains(gone.toString()).contains("no longer exists");
    }
}
