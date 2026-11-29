package dev.jkit.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ToolSpecTest {

    @Test
    void parsesToolAndVersion() {
        assertThat(ToolSpec.parse("jdk@21")).isEqualTo(new ToolSpec(Tool.JDK, "21"));
        assertThat(ToolSpec.parse("java@21.0.5").tool()).isEqualTo(Tool.JDK);
        assertThat(ToolSpec.parse("maven")).isEqualTo(new ToolSpec(Tool.MAVEN, null));
        assertThat(ToolSpec.parse("gradle@latest").version()).isNull();
        assertThat(ToolSpec.parse("graalvm@25").major()).isEqualTo(25);
    }

    @Test
    void findLooksAToolUpWithoutThrowing() {
        assertThat(Tool.find("Java")).contains(Tool.JDK);
        assertThat(Tool.find("mvn")).contains(Tool.MAVEN);
        assertThat(Tool.find("graalvm")).contains(Tool.GRAALVM);
        assertThat(Tool.find("zulu")).isEmpty();
        assertThat(Tool.find("")).isEmpty();
        assertThat(Tool.parse("SBT")).isEqualTo(Tool.SBT);
        assertThatThrownBy(() -> Tool.parse("zulu")).isInstanceOf(JkitException.class).hasMessage("unknown tool 'zulu'");
    }

    @Test
    void ltsIsAJdkWord() {
        assertThat(ToolSpec.parse("jdk@LTS").isLts()).isTrue();
        assertThat(ToolSpec.parse("graalvm@lts").isLts()).isTrue();
        assertThatThrownBy(() -> ToolSpec.parse("maven@lts")).hasMessageContaining("only JDKs have LTS releases");
        assertThat(IntStream.rangeClosed(8, 30).filter(ToolSpec::isLtsMajor).boxed().toList())
                .containsExactly(8, 11, 17, 21, 25, 29);
    }

    @Test
    void unknownToolsGetAHintForTheUsualMistakes() {
        assertThatThrownBy(() -> ToolSpec.parse("21")).isInstanceOf(JkitException.class)
                .satisfies(e -> assertThat(((JkitException) e).hints()).first().asString().contains("jdk@21"));
        assertThatThrownBy(() -> ToolSpec.parse("java17"))
                .satisfies(e -> assertThat(((JkitException) e).hints()).contains("did you mean: java@17?"));
        assertThatThrownBy(() -> ToolSpec.parse("temurin@21"))
                .satisfies(e -> assertThat(((JkitException) e).hints()).first().asString()
                        .contains("it goes after the version: jdk@21 temurin"));
        assertThatThrownBy(() -> ToolSpec.parse("graal@25"))
                .satisfies(e -> assertThat(((JkitException) e).hints()).contains("did you mean: graalvm?"));
    }

    @Test
    void rejectsUnknownTools() {
        assertThatThrownBy(() -> ToolSpec.parse("kotlin@2"))
                .isInstanceOf(JkitException.class)
                .hasMessageContaining("unknown tool 'kotlin'");
    }

    @Test
    void graalVmSharesJdkInstallsButStaysOffPath() {
        assertThat(Tool.GRAALVM.storeTool()).isEqualTo(Tool.JDK);
        assertThat(Tool.GRAALVM.onPath()).isFalse();
        assertThat(Tool.GRAALVM.homeVariable()).isEqualTo("GRAALVM_HOME");
    }

    @Test
    void javaEightCanBeWrittenTheOldWay() {
        assertThat(ToolSpec.parse("jdk@1.8").version()).isEqualTo("8");
        assertThat(ToolSpec.parse("jdk@1.8").major()).isEqualTo(8);
        assertThat(ToolSpec.parse("jdk@1.8.0_432").version()).isEqualTo("8.0_432");
        assertThat(Version.parse("8.0.432+6").matches("8.0_432")).isTrue();
        assertThat(ToolSpec.parse("gradle@1.8").version()).isEqualTo("1.8"); // a real Gradle version
        assertThat(new PinnedTool(Tool.JDK, "1.8", null, false).version()).isEqualTo("8");
    }

    @Test
    void specsAreTrimmedAndChecked() {
        assertThat(ToolSpec.parse(" jdk@21").tool()).isEqualTo(Tool.JDK);
        assertThatThrownBy(() -> ToolSpec.parse("jdk@abc"))
                .isInstanceOf(JkitException.class)
                .hasMessageContaining("is not a version");
    }

    @Test
    void aVendorWrittenIntoTheVersionIsRefusedNotDropped() {
        // SDKMAN's 21.0.5-amzn would otherwise be 21.0.5 from the default vendor
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21.0.5-amzn"))
                .isInstanceOf(JkitException.class)
                .hasMessage("'jdk@21.0.5-amzn': '-amzn' isn't part of a version")
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("the vendor goes after it, with a space: jdk@21.0.5 corretto"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-zulu")).hasMessageContaining("'-zulu'");
        // JavaFX and unknown words aren't dropped either
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-zulu-fx"))
                .hasMessage("'jdk@21-zulu-fx': '-zulu-fx' isn't part of a version")
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("the vendor and --fx go after it: jdk@21 zulu --fx"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21.0.5.fx-librca"))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("the vendor and --fx go after it: jdk@21.0.5 liberica --fx"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-foo")).hasMessageContaining("'-foo' isn't part of a version");
        // a pre-release tag doesn't let a vendor or fx through, and stays in the hint
        assertThatThrownBy(() -> ToolSpec.parse("jdk@26-ea-zulu"))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("the vendor goes after it, with a space: jdk@26-ea zulu"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21.fx-ea"))
                .satisfies(e -> assertThat(((JkitException) e).hints()).containsExactly("--fx goes after it: jdk@21-ea --fx"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-ea-javafx")).hasMessageContaining("isn't part of a version");
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21.0.5-zulu.fx"))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("the vendor and --fx go after it: jdk@21.0.5 zulu --fx"));
        // jkit's own multi-word vendor names, as the links in current/ spell them
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-graalvm-ce"))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("the vendor goes after it, with a space: jdk@21 graalvm-ce"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-liberica-nik"))
                .satisfies(e -> assertThat(((JkitException) e).hints()).containsExactly(
                        "the vendor goes after it, with a space: jdk@21 liberica-nik"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-semeru-certified"))
                .satisfies(e -> assertThat(((JkitException) e).hints()).containsExactly(
                        "the vendor goes after it, with a space: jdk@21 semeru-certified"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21.0.5-ea.1-zulu"))
                .satisfies(e -> assertThat(((JkitException) e).hints()).containsExactly(
                        "the vendor goes after it, with a space: jdk@21.0.5-ea-1 zulu"));
        assertThatThrownBy(() -> ToolSpec.parse("jdk@21-zulu-123"))
                .satisfies(e -> assertThat(((JkitException) e).hints())
                        .containsExactly("the vendor goes after it, with a space: jdk@21 zulu"));
        // build labels that name no vendor stay part of the version: java -version's 1.8.0_472-b08
        assertThat(ToolSpec.parse("jdk@8u472-b08").version()).isEqualTo("8u472-b08");
        assertThat(ToolSpec.parse("jdk@1.8.0_472-b08").version()).isEqualTo("8.0_472-b08");
        assertThat(ToolSpec.parse("jdk@21-LTS").version()).isEqualTo("21-LTS");
        assertThatThrownBy(() -> ToolSpec.parse("jdk@17.0.13-crac")).hasMessageContaining("CRaC build");
        // pre-release tags are versions
        assertThat(ToolSpec.parse("jdk@26-ea").version()).isEqualTo("26-ea");
        assertThat(ToolSpec.parse("maven@4.0.0-rc-4").version()).isEqualTo("4.0.0-rc-4");
        assertThat(ToolSpec.parse("sbt@2.0.0-M3").version()).isEqualTo("2.0.0-M3");
    }
}
