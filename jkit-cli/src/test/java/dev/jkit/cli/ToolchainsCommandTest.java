package dev.jkit.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.jkit.model.JkitException;
import dev.jkit.model.Perms;
import dev.jkit.model.ToolSpec;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** jkit toolchains, and the refresh that install, remove and prune do afterwards. */
class ToolchainsCommandTest {
    @TempDir
    Path tmp;
    Path home;
    Map<String, String> env;
    Path maven;
    Path gradle;
    Path temurin21;
    Path zulu17;
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    @BeforeEach
    void setUp() throws Exception {
        home = tmp.resolve(".jkit");
        env = new HashMap<>(Map.of("HOME", tmp.toString(), "JKIT_HOME", home.toString(), "JKIT_PROJECT_FILE", ""));
        maven = tmp.resolve(".m2/toolchains.xml");
        gradle = tmp.resolve(".gradle/gradle.properties");
        temurin21 = TestInstalls.install(home, "jdk", "21.0.9+10-temurin", "version=21.0.9+10\nvendor=temurin");
        zulu17 = TestInstalls.install(home, "jdk", "17.0.17+10-zulu", "version=17.0.17+10\nvendor=zulu");
        TestInstalls.install(home, "maven", "3.9.11", "version=3.9.11");
    }

    private Context ctx() {
        return Context.forEnv(env, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private int run(String... flags) throws Exception {
        out.reset();
        err.reset();
        ToolchainsCommand cmd = new ToolchainsCommand();
        for (String flag : flags) {
            switch (flag) {
                case "--maven" -> cmd.maven = true;
                case "--gradle" -> cmd.gradle = true;
                case "--dry-run" -> cmd.dryRun = true;
                case "--remove" -> cmd.remove = true;
                case "--json" -> cmd.json.json = true;
                default -> throw new IllegalArgumentException(flag);
            }
        }
        return cmd.run(ctx());
    }

    /** A path as jkit prints it: under the home folder as ~ (on Windows, the temporary folder is). */
    private static String t(Path path) {
        return Changes.tilde(path.toString());
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String gradlePaths(Path file) throws Exception {
        Properties p = new Properties();
        p.load(new StringReader(Files.readString(file)));
        return p.getProperty("org.gradle.java.installations.paths");
    }

    @Test
    void withoutAFlagItOnlyLooks() throws Exception {
        assertThat(run()).isZero();
        assertThat(output()).contains("maven   " + t(maven) + " isn't there; to list jkit's 2 JDKs in it: jkit toolchains --maven")
                .contains("gradle  " + t(gradle) + " isn't there; to list jkit's 2 JDKs in it: jkit toolchains --gradle");
        assertThat(tmp.resolve(".m2")).doesNotExist();
        assertThat(tmp.resolve(".gradle")).doesNotExist();
    }

    @Test
    void writesBothFilesNewestFirstAndSaysSo() throws Exception {
        assertThat(run("--maven", "--gradle")).isZero();
        assertThat(output()).contains("wrote jkit's 2 JDKs to " + t(maven))
                .contains("folder " + t(maven.getParent()) + " created")
                .contains("file   " + t(maven) + " created")
                .contains("file   " + t(gradle) + " created");
        String xml = Files.readString(maven);
        assertThat(xml.indexOf(temurin21.toString())).isLessThan(xml.indexOf(zulu17.toString()));
        assertThat(xml).contains("<version>21</version>").contains("<vendor>temurin</vendor>").doesNotContain("3.9.11");
        assertThat(gradlePaths(gradle)).isEqualTo(temurin21 + "," + zulu17);

        assertThat(run()).isZero();
        assertThat(output()).contains(t(maven) + " lists jkit's 2 JDKs, up to date")
                .contains(t(gradle) + " lists jkit's 2 JDKs, up to date");

        assertThat(run("--maven")).isZero();
        assertThat(output()).contains(t(maven) + " already lists jkit's 2 JDKs").doesNotContain("file ");
    }

    @Test
    void aDryRunListsTheJdksAndWritesNothing() throws Exception {
        assertThat(run("--gradle", "--dry-run")).isZero();
        assertThat(output()).contains("would write jkit's 2 JDKs to " + t(gradle) + " (a new file)")
                .contains("21.0.9+10 temurin  " + t(temurin21));
        assertThat(gradle).doesNotExist();
    }

    @Test
    void aDryRunListsWhatEachFileWouldList() throws Exception {
        // Maven's file leaves an early-access JDK out, Gradle's keeps it: each list matches its count
        Path ea = TestInstalls.install(home, "jdk", "28-ea+5-temurin", "version=28-ea+5\nvendor=temurin");
        assertThat(run("--maven", "--gradle", "--dry-run")).isZero();
        String said = output();
        String mavenPart = said.substring(said.indexOf("would write jkit's 2 JDKs to " + t(maven)),
                said.indexOf("would write jkit's 3 JDKs to " + t(gradle)));
        String gradlePart = said.substring(said.indexOf("would write jkit's 3 JDKs to " + t(gradle)));
        assertThat(mavenPart.lines().filter(l -> l.startsWith("  "))).hasSize(2);
        assertThat(mavenPart).contains(t(temurin21)).contains(t(zulu17)).doesNotContain(t(ea));
        assertThat(gradlePart.lines().filter(l -> l.startsWith("  "))).hasSize(3);
        assertThat(gradlePart).contains(t(ea)).contains(t(temurin21)).contains(t(zulu17));
        assertThat(maven).doesNotExist();
        assertThat(gradle).doesNotExist();
    }

    @Test
    void removeWithoutAFileIsAUsageError() {
        assertThatThrownBy(() -> run("--remove")).isInstanceOf(JkitException.class)
                .hasMessage("--remove needs --maven, --gradle or both")
                .satisfies(e -> assertThat(((JkitException) e).exitCode()).isEqualTo(2));
    }

    @Test
    void jsonDescribesEachFile() throws Exception {
        assertThat(run("--maven", "--json")).isZero();
        JsonNode doc = new ObjectMapper().readTree(output());
        assertThat(doc.path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(doc.path("op").asText()).isEqualTo("write");
        assertThat(doc.path("jdks")).hasSize(2);
        assertThat(doc.path("jdks").get(0).path("id").asText()).isEqualTo("21.0.9+10-temurin");
        JsonNode file = doc.path("files").get(0);
        assertThat(file.path("buildTool").asText()).isEqualTo("maven");
        assertThat(file.path("action").asText()).isEqualTo("create");
        assertThat(doc.path("changes").toString()).contains("toolchains.xml");
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("wrote jkit's 2 JDKs");

        assertThat(run("--json")).isZero();
        JsonNode look = new ObjectMapper().readTree(output());
        assertThat(look.path("op").asText()).isEqualTo("show");
        assertThat(look.path("files").get(0).path("managed").asBoolean()).isTrue();
        assertThat(look.path("files").get(0).path("current").asBoolean()).isTrue();
        assertThat(look.path("files").get(1).path("exists").asBoolean()).isFalse();
    }

    @Test
    void removeTakesJkitsEntriesOutAndKeepsTheUsers() throws Exception {
        Files.createDirectories(gradle.getParent());
        Files.writeString(gradle, "org.gradle.daemon=true\n");
        assertThat(run("--gradle")).isZero();
        assertThat(output()).contains("file   " + t(gradle) + " updated");
        assertThat(run("--gradle", "--remove")).isZero();
        assertThat(output()).contains("removed jkit's entries from " + t(gradle));
        assertThat(Files.readString(gradle)).isEqualTo("org.gradle.daemon=true\n");
        assertThat(run("--gradle", "--remove")).isZero();
        assertThat(output()).contains(t(gradle) + " has no entries of jkit's");
        assertThatThrownBy(() -> run("--remove")).isInstanceOf(JkitException.class)
                .hasMessageContaining("--remove needs --maven, --gradle or both");
    }

    @Test
    void removingAJdkUpdatesTheFilesThatListJkitsJdks() throws Exception {
        assertThat(run("--maven")).isZero();
        Files.createDirectories(gradle.getParent());
        String mine = "org.gradle.java.installations.paths=" + zulu17.toString().replace("\\", "\\\\") + "\n";
        Files.writeString(gradle, mine); // listed by hand, without jkit's marker: not jkit's to change
        out.reset();
        RemoveCommand remove = new RemoveCommand();
        remove.spec = ToolSpec.parse("jdk@17");
        remove.vendorText = "zulu";
        assertThat(remove.run(ctx())).isZero();
        assertThat(output()).contains("removed jdk 17.0.17+10 zulu").contains("file   " + t(maven) + " updated");
        assertThat(Files.readString(maven)).contains(temurin21.toString()).doesNotContain(zulu17.toString());
        assertThat(Files.readString(gradle)).isEqualTo(mine);

        assertThat(run()).isZero();
        assertThat(output()).contains(t(gradle) + " has no entries jkit keeps current");
    }

    @Test
    void removingMavenLeavesTheToolchainsFilesAlone() throws Exception {
        assertThat(run("--maven")).isZero();
        Files.writeString(maven, Files.readString(maven).replace("<version>21</version>", "<version>99</version>"));
        out.reset();
        RemoveCommand remove = new RemoveCommand();
        remove.spec = ToolSpec.parse("maven@3.9.11");
        assertThat(remove.run(ctx())).isZero();
        assertThat(output()).doesNotContain("toolchains.xml");
        assertThat(Files.readString(maven)).contains("<version>99</version>");
    }

    @Test
    void aRefreshThatFailsIsAWarningNotAFailure() throws Exception {
        assumeTrue(Perms.posix());
        assertThat(run("--maven")).isZero();
        Files.setPosixFilePermissions(maven, PosixFilePermissions.fromString("r--r--r--"));
        assumeTrue(!Files.isWritable(maven)); // root can write it anyway
        out.reset();
        RemoveCommand remove = new RemoveCommand();
        remove.spec = ToolSpec.parse("jdk@17");
        remove.vendorText = "zulu";
        assertThat(remove.run(ctx())).isZero();
        assertThat(zulu17).doesNotExist();
        assertThat(output()).contains("warning: could not update " + t(maven) + ": permission denied; once fixed: "
                + "jkit toolchains --maven");
    }

    @Test
    void aStaleHandWrittenEntryIsPointedOut() throws Exception {
        Files.createDirectories(maven.getParent());
        Path gone = home.resolve("tools/jdk/17.0.1+12-temurin");
        Files.writeString(maven, "<toolchains>\n  <toolchain><configuration><jdkHome>" + gone
                + "</jdkHome></configuration></toolchain>\n</toolchains>\n");
        assertThat(run()).isZero();
        assertThat(output()).contains(t(maven) + " has no entries jkit keeps current")
                .contains("warning: " + t(maven) + " has an entry of your own for " + gone + ", which no longer exists");
    }

    @Test
    void refreshAddsANewInstall() throws Exception {
        assertThat(run("--maven", "--gradle")).isZero();
        Path temurin25 = TestInstalls.install(home, "jdk", "25.0.1+8-temurin", "version=25.0.1+8\nvendor=temurin");
        Changes report = new Changes(ctx());
        ToolchainsCommand.refresh(ctx(), report);
        assertThat(report.json().toString()).contains(maven.toString()).contains(gradle.toString());
        assertThat(gradlePaths(gradle)).isEqualTo(temurin25 + "," + temurin21 + "," + zulu17);
        Changes again = new Changes(ctx());
        ToolchainsCommand.refresh(ctx(), again);
        assertThat(again.json()).isEmpty();
    }
}
