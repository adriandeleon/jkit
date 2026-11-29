package dev.jkit.cli;

import static org.assertj.core.api.Assertions.assertThat;

import dev.jkit.core.Installed;
import dev.jkit.model.Tool;
import dev.jkit.model.Vendor;
import dev.jkit.model.Version;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class CurrentLinksTest {
    private static Installed jdk(String version, String vendor, boolean fx) {
        return new Installed(Tool.JDK, Version.parse(version), Vendor.of(vendor),
                Path.of("/h/tools/jdk/" + version + "-" + vendor + (fx ? "-fx" : "")), fx);
    }

    @Test
    void eachJdkReleaseLinksItsNewestBuildPerVendorAndForTheDefaultVendor() {
        // newest first, as Store.list gives them
        List<Installed> installs = List.of(jdk("25-ea+30", "temurin", false), jdk("21.0.9+10", "zulu", false),
                jdk("21.0.9+10", "zulu", true), jdk("21.0.5+11", "temurin", false), jdk("21.0.4+7", "temurin", false),
                jdk("17.0.13+11", "graalvm-ce", false), jdk("17.0.12+7", "zulu", false));
        assertThat(CurrentLinks.wanted(Tool.JDK, installs, Vendor.of("temurin"))).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of(
                        "21-zulu", Path.of("/h/tools/jdk/21.0.9+10-zulu"),
                        "21-zulu-fx", Path.of("/h/tools/jdk/21.0.9+10-zulu-fx"),
                        "21-temurin", Path.of("/h/tools/jdk/21.0.5+11-temurin"),
                        "21", Path.of("/h/tools/jdk/21.0.5+11-temurin"), // the default vendor's, though older
                        "17-graalvm-ce", Path.of("/h/tools/jdk/17.0.13+11-graalvm-ce"),
                        "17-zulu", Path.of("/h/tools/jdk/17.0.12+7-zulu"),
                        "17", Path.of("/h/tools/jdk/17.0.12+7-zulu"))); // a plain JDK before GraalVM; no EA link
    }

    @Test
    void buildToolsLinkTheNewestOfEachRelease() {
        List<Installed> gradle = List.of(
                new Installed(Tool.GRADLE, Version.parse("8.14.3"), null, Path.of("/h/g/8.14.3"), false),
                new Installed(Tool.GRADLE, Version.parse("8.14.2"), null, Path.of("/h/g/8.14.2"), false),
                new Installed(Tool.GRADLE, Version.parse("8.10"), null, Path.of("/h/g/8.10"), false));
        assertThat(CurrentLinks.wanted(Tool.GRADLE, gradle, null)).containsExactly(
                java.util.Map.entry("8.14", Path.of("/h/g/8.14.3")), java.util.Map.entry("8.10", Path.of("/h/g/8.10")));
    }

    @org.junit.jupiter.api.io.TempDir
    Path tmp;

    @Test
    @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void refreshLeavesTheUsersOwnEntriesAlone() throws Exception {
        Path home = tmp.resolve(".jkit");
        TestInstalls.install(home, "jdk", "21.0.5+11-temurin", "version=21.0.5+11\nvendor=temurin\n");
        Path dir = java.nio.file.Files.createDirectories(home.resolve("current/jdk"));
        Path system = java.nio.file.Files.createSymbolicLink(dir.resolve("system"), tmp);  // the user's
        Path named = java.nio.file.Files.createSymbolicLink(dir.resolve("21"), tmp);       // the user's, a release's name
        Path sidecar = java.nio.file.Files.writeString(dir.resolve(".21-temurin.target"), "x"); // Windows' junction note
        Path zulu = TestInstalls.install(home, "jdk", "17.0.13+11-zulu", "version=17.0.13+11\nvendor=zulu\n");
        Path temurin17 = TestInstalls.install(home, "jdk", "17.0.12+7-temurin", "version=17.0.12+7\nvendor=temurin\n");
        // the user's own link into tools/, under a name jkit doesn't give
        Path stable = java.nio.file.Files.createSymbolicLink(dir.resolve("stable"), zulu);
        Path stable17 = java.nio.file.Files.createSymbolicLink(dir.resolve("17-stable"), zulu); // a name like jkit's
        // one shell's JKIT_JDK_VENDOR doesn't move the machine's links: config.toml (here: none) decides
        Context ctx = Context.forEnv(java.util.Map.of("JKIT_HOME", home.toString(), "HOME", tmp.toString(),
                "JKIT_JDK_VENDOR", "zulu"));
        Changes report = new Changes(ctx);
        CurrentLinks.refresh(ctx, report);
        assertThat(java.nio.file.Files.readSymbolicLink(system)).isEqualTo(tmp);
        assertThat(java.nio.file.Files.readSymbolicLink(named)).isEqualTo(tmp);
        assertThat(sidecar).exists();
        assertThat(java.nio.file.Files.isSymbolicLink(dir.resolve("21-temurin"))).isTrue();
        assertThat(java.nio.file.Files.readSymbolicLink(stable)).isEqualTo(zulu);
        assertThat(java.nio.file.Files.readSymbolicLink(stable17)).isEqualTo(zulu);
        assertThat(CurrentLinks.fits("21", Path.of("/t/21.0.8+9-temurin"))).isTrue();
        assertThat(CurrentLinks.fits("21-zulu-fx", Path.of("/t/21.0.5+11-zulu-fx"))).isTrue();
        assertThat(CurrentLinks.fits("3.9", Path.of("/t/3.9.9"))).isTrue();
        assertThat(CurrentLinks.fits("21-stable", Path.of("/t/21.0.8+9-temurin"))).isFalse();
        assertThat(CurrentLinks.fits("21-fx", Path.of("/t/21.0.5+11-zulu-fx"))).isFalse(); // a user's own alias
        assertThat(CurrentLinks.fits("21-ce", Path.of("/t/21.0.2-graalvm-ce"))).isFalse();
        assertThat(CurrentLinks.fits("21-graalvm-ce", Path.of("/t/21.0.2-graalvm-ce"))).isTrue();
        assertThat(CurrentLinks.fits("21", Path.of("/t/21.0.5+11-zulu-fx"))).isFalse(); // jkit's 21 is never fx
        assertThat(CurrentLinks.fits("1", Path.of("/t/1.10.7"))).isTrue();
        assertThat(CurrentLinks.fits("2", Path.of("/t/21.0.8+9-temurin"))).isFalse();
        assertThat(dir.resolve("17").toRealPath()).isEqualTo(temurin17.toRealPath()); // temurin, the file's default
        assertThat(CurrentLinks.outOfDate(ctx)).isEmpty();
    }
}
