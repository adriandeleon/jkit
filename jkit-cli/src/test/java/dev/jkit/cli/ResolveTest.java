package dev.jkit.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.jkit.core.Installed;
import dev.jkit.model.JkitException;
import dev.jkit.model.Tool;
import dev.jkit.model.ToolSpec;
import dev.jkit.model.Vendor;
import dev.jkit.model.Version;
import dev.jkit.sources.CachingHttp;
import dev.jkit.sources.FoojaySource;
import dev.jkit.sources.Http;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResolveTest {

    @TempDir
    Path home;

    private void install(String version, boolean fx) throws Exception {
        Path dir = home.resolve("tools").resolve(Tool.JDK.storeDir())
                .resolve(version + "-zulu" + (fx ? "-fx" : ""));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("jkit-install.properties"),
                "version=" + version + "\nvendor=zulu\nfx=" + fx + "\n");
    }

    private List<String> installed(String spec, boolean fx) throws Exception {
        Context ctx = Context.forEnv(Map.of("JKIT_HOME", home.toString()));
        return Resolve.installed(ctx, ToolSpec.parse(spec), Vendor.of("zulu"), "zulu", fx).stream()
                .map(Installed::label).toList();
    }

    @Test
    void aVersionTypedAsAVendorIsABadArgumentWithTheAtForm() {
        // jkit use jdk 21, as sdk use java 21 has it: not "no JDK from vendor 21", exit 3
        Context ctx = Context.forEnv(Map.of("JKIT_HOME", home.toString()));
        for (String typed : List.of("21", "17.0.9", "lts", "latest")) {
            assertThatThrownBy(() -> Resolve.vendor(ctx, new ToolSpec(Tool.JDK, null), typed))
                    .isInstanceOf(JkitException.class)
                    .satisfies(e -> {
                        assertThat(((JkitException) e).exitCode()).isEqualTo(2);
                        assertThat(((JkitException) e).hints()).containsExactly("a version goes after @, not a space: jdk@" + typed);
                    });
        }
        assertThat(Resolve.vendor(ctx, new ToolSpec(Tool.JDK, null), "zulu")).isEqualTo(Vendor.of("zulu"));
    }

    @Test
    void anSdkmanIdTypedAfterASpaceGetsTheFormThatWorks() {
        // jkit use java 21.0.5-tem: jdk@21.0.5 temurin, not jdk@21.0.5-tem, which is refused in turn
        Context ctx = Context.forEnv(Map.of("JKIT_HOME", home.toString()));
        assertThatThrownBy(() -> Resolve.vendor(ctx, new ToolSpec(Tool.JDK, null), "21.0.5-tem"))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("a version goes after @, not a space: jdk@21.0.5 temurin"));
        assertThat(ToolSpec.atForm(Tool.JDK, "21.0.5.fx-zulu")).isEqualTo("jdk@21.0.5 zulu --fx");
        assertThat(ToolSpec.atForm(Tool.MAVEN, "3.9.9")).isEqualTo("maven@3.9.9");
    }

    @Test
    void aMistypedVendorIsAnUnknownVendorOnceTheVendorListIsCached() throws Exception {
        install("21.0.5", false);
        Context ctx = Context.forEnv(Map.of("JKIT_HOME", home.toString()));
        ToolSpec spec = ToolSpec.parse("jdk@21");
        // nothing cached: SDKMAN's names are known all the same, other words get the install hint
        assertThatThrownBy(() -> Resolve.installed(ctx, spec, Vendor.of("amzn"), "amzn", false))
                .satisfies(e -> {
                    assertThat(((JkitException) e).exitCode()).isEqualTo(2);
                    assertThat(((JkitException) e).hints()).containsExactly("SDKMAN's amzn is corretto here: jkit use jdk@21 corretto");
                });
        assertThatThrownBy(() -> Resolve.installed(ctx, spec, Vendor.of("tmeurin"), "tmeurin", false))
                .satisfies(e -> assertThat(((JkitException) e).exitCode()).isEqualTo(JkitException.NOT_INSTALLED));
        String distributions = """
                {"result":[{"api_parameter":"zulu","synonyms":["zulu"]},
                {"api_parameter":"temurin","synonyms":["temurin","adoptium"]},
                {"api_parameter":"corretto","synonyms":["corretto"]}]}""";
        foojay(distributions).requireKnown(Vendor.of("zulu"), "zulu", "");
        assertThatThrownBy(() -> Resolve.installed(ctx, spec, Vendor.of("tmeurin"), "tmeurin", false))
                .satisfies(e -> {
                    assertThat(((JkitException) e).exitCode()).isEqualTo(2);
                    assertThat(e.getMessage()).contains("unknown JDK vendor 'tmeurin'");
                    assertThat(((JkitException) e).hints()).contains("did you mean: temurin?");
                });
        // a known vendor with nothing installed still gets the install hint
        assertThatThrownBy(() -> Resolve.installed(ctx, spec, Vendor.of("corretto"), "corretto", false))
                .satisfies(e -> assertThat(((JkitException) e).hints()).anyMatch(h -> h.contains("jkit install jdk@21 corretto")));
    }

    private FoojaySource foojay(String answerJson) {
        Http answer = new Http() {
            @Override
            public String get(URI uri) {
                return answerJson;
            }

            @Override
            public void download(URI uri, Path target, Progress progress) {
                throw new UnsupportedOperationException();
            }
        };
        return new FoojaySource(new CachingHttp(answer, home.resolve("index"),
                Duration.ofHours(24), Clock.systemUTC(), false, false), FoojaySource.DEFAULT_BASE);
    }

    @Test
    void theCalendarKeepsAnOldListFromCallingARealReleaseUnreleased() {
        java.time.LocalDate april2027 = java.time.LocalDate.of(2027, 4, 1);
        // saved before 28 came out in March: 28 may well be out, so nothing is claimed
        assertThat(Resolve.unreleased(28, List.of(27, 26, 25), april2027)).isNull();
        // 29 has early-access builds then, 30 nothing at all; the newest isn't named from an old list
        assertThat(Resolve.unreleased(29, List.of(27, 26, 25), april2027))
                .isEqualTo("there is no JDK 29 release yet; early-access builds: jkit search jdk@29 --pre");
        assertThat(Resolve.unreleased(30, List.of(27, 26, 25), april2027))
                .isEqualTo("there is no JDK 30 release yet; see them all: jkit search jdk");
        assertThat(Resolve.unreleased(29, List.of(28, 27), april2027))
                .isEqualTo("there is no JDK 29 release yet (the newest is 28); early-access builds: jkit search jdk@29 --pre");
        assertThat(Resolve.unreleased(22, List.of(28, 27, 21), april2027)).startsWith("there is no JDK 22 release;");
    }

    @Test
    void earlyAccessBuildsOfTheReleaseAfterNextStartWhenTheNextOneForks() {
        // in November 2026 27 is out and only 28 is in early access...
        assertThat(Resolve.earlyAccessBy(java.time.LocalDate.of(2026, 11, 29))).isEqualTo(28);
        // ...28 forks in December, so 29's builds start
        assertThat(Resolve.earlyAccessBy(java.time.LocalDate.of(2026, 12, 10))).isEqualTo(29);
        assertThat(Resolve.earlyAccessBy(java.time.LocalDate.of(2027, 2, 28))).isEqualTo(29);
        assertThat(Resolve.earlyAccessBy(java.time.LocalDate.of(2027, 4, 1))).isEqualTo(29);
        assertThat(Resolve.earlyAccessBy(java.time.LocalDate.of(2027, 7, 1))).isEqualTo(30);
        assertThat(Resolve.unreleased(29, List.of(27), java.time.LocalDate.of(2026, 11, 29)))
                .isEqualTo("there is no JDK 29 release yet (the newest is 27); see them all: jkit search jdk");
        assertThat(Resolve.unreleased(28, List.of(27), java.time.LocalDate.of(2026, 11, 29))).endsWith("jdk@28 --pre");
        // offline with nothing cached: only what the calendar rules out
        assertThat(Resolve.unreleased(29, null, java.time.LocalDate.of(2026, 11, 29))).isNotNull();
        assertThat(Resolve.unreleased(28, null, java.time.LocalDate.of(2026, 11, 29))).isNull();
    }

    @Test
    void ltsOfflineIsTheNewestLtsReleaseInstalled() throws Exception {
        Context ctx = Context.forEnv(Map.of("JKIT_HOME", home.toString()));
        assertThatThrownBy(() -> Resolve.lts(ctx, ToolSpec.parse("jdk@lts"), false))
                .isInstanceOf(JkitException.class).hasMessageContaining("no LTS jdk is installed");
        install("17.0.13+11", false);
        install("21.0.9+10", false);
        install("23.0.2+7", false); // newer, but not LTS
        assertThat(Resolve.lts(ctx, ToolSpec.parse("jdk@lts"), false).version()).isEqualTo("21");
        assertThat(Resolve.lts(ctx, ToolSpec.parse("jdk@21"), false).version()).isEqualTo("21"); // others untouched
    }

    private static FoojaySource.Pkg pkg(String vendor, String version, String term) {
        return new FoojaySource.Pkg("id", Vendor.of(vendor), Version.parse(version).part(0),
                Version.parse(version), "jdk.tar.gz", "tar.gz", term, true);
    }

    /** jdk@lts zulu online: zulu's own newest LTS, not one only another vendor has shipped yet. */
    @Test
    void ltsOnlineIsTheVendorsOwnNewestLts() {
        List<FoojaySource.Pkg> builds = List.of(
                pkg("temurin", "25.0.1", "lts"), pkg("temurin", "21.0.9", "lts"), pkg("temurin", "24.0.2", "sts"),
                pkg("zulu", "21.0.9", "lts"), pkg("zulu", "17.0.17", "lts"), pkg("zulu", "24.0.2", "sts"),
                pkg("corretto", "17.0.17", ""), pkg("corretto", "23.0.2", ""));
        assertThat(Resolve.newestLts(builds, Vendor.of("temurin"))).isEqualTo(25);
        assertThat(Resolve.newestLts(builds, Vendor.of("zulu"))).isEqualTo(21);
        assertThat(Resolve.newestLts(builds, Vendor.of("corretto"))).isEqualTo(17); // no term given: the LTS rule
        assertThat(Resolve.newestLts(builds, Vendor.of("liberica"))).isNull();
    }

    @Test
    void plainBuildsWinUnlessFxIsAsked() throws Exception {
        install("21.0.5+11", false);
        install("21.0.9+10", true);
        install("21.0.9+10", false);

        assertThat(installed("jdk@21", false)).containsExactly("21.0.9+10 zulu", "21.0.5+11 zulu");
        assertThat(installed("jdk@21", true)).containsExactly("21.0.9+10 zulu fx");
    }

    @Test
    void javaFxBuildsMatchWhenNoPlainBuildDoes() throws Exception {
        install("21.0.9+10", true);

        assertThat(installed("jdk@21", false)).containsExactly("21.0.9+10 zulu fx");
    }

    @Test
    void fxWithoutJavaFxBuildsSuggestsInstallingOne() throws Exception {
        install("21.0.9+10", false);

        assertThatThrownBy(() -> installed("jdk@21", true))
                .isInstanceOf(JkitException.class)
                .hasMessageContaining("with JavaFX")
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .anySatisfy(h -> assertThat(h).contains("jkit install jdk@21 zulu --fx")));
    }

    /** Caches foojay's list of releases (27, 25, 21) the way search leaves it. */
    private void cacheMajors() throws Exception {
        String majors = """
                {"result":[{"major_version":27,"term_of_support":"STS","maintained":true},
                {"major_version":25,"term_of_support":"LTS","maintained":true},
                {"major_version":21,"term_of_support":"LTS","maintained":true}]}""";
        Http answer = new Http() {
            @Override
            public String get(URI uri) {
                return majors;
            }

            @Override
            public void download(URI uri, Path target, Progress progress) {
                throw new UnsupportedOperationException();
            }
        };
        new FoojaySource(new CachingHttp(answer, home.resolve("index"),
                Duration.ofHours(24), Clock.systemUTC(), false, false),
                FoojaySource.DEFAULT_BASE).majors();
    }

    @Test
    void aMajorThatIsNoReleaseIsNotSuggestedForInstall() throws Exception {
        // nothing cached: the install hint for a major the calendar allows, none for one it can't
        assertThatThrownBy(() -> installed("jdk@27", false))
                .satisfies(e -> assertThat(((JkitException) e).hints()).anyMatch(h -> h.contains("jkit install jdk@27")));
        assertThatThrownBy(() -> installed("jdk@99", false))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .noneMatch(h -> h.contains("jkit install"))
                        .anyMatch(h -> h.contains("there is no JDK 99 release yet; see the releases: jkit search jdk")));
        assertThat(Resolve.releasedBy(java.time.LocalDate.of(2026, 2, 1))).isEqualTo(25);
        assertThat(Resolve.releasedBy(java.time.LocalDate.of(2026, 3, 1))).isEqualTo(26);
        assertThat(Resolve.releasedBy(java.time.LocalDate.of(2026, 11, 29))).isEqualTo(27);
        cacheMajors();
        assertThatThrownBy(() -> installed("jdk@99", false))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .noneMatch(h -> h.contains("jkit install"))
                        .anyMatch(h -> h.contains("there is no JDK 99 release yet (the newest is 27); see them all")));
        assertThatThrownBy(() -> installed("jdk@22", false))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .anyMatch(h -> h.contains("there is no JDK 22 release")));
        // a real release that isn't installed
        assertThatThrownBy(() -> installed("jdk@25", false))
                .satisfies(e -> assertThat(((JkitException) e).hints()).anyMatch(h -> h.contains("jkit install jdk@25")));
    }
}
