package dev.jkit.cli;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import picocli.CommandLine;

class CompletionTest {

    @Test
    void scriptCoversCommandsToolsAndVendors() {
        String script = CompletionCommand.script(new CommandLine(new Main()));
        assertThat(script).contains("complete -F _complete_jkit -o default jkit")
                .contains("search install upgrade use reset list status env exec pin unpin sync doctor remove prune toolchains config self-update hook completion copyright help")
                .contains("\"jdk\" \"maven\" \"gradle\" \"sbt\" \"graalvm\"")
                .contains("\"temurin\" \"corretto\" \"zulu\"")
                .contains("--global");
    }

    /** Loading the hook in zsh must not change the user's options or aliases. */
    @Test
    void theScriptLeavesZshOptionsAndAliasesAlone() {
        String script = CompletionCommand.script(new CommandLine(new Main()));
        assertThat(script).doesNotContain("setopt").doesNotContain("alias ")
                .contains("autoload -U +X bashcompinit && bashcompinit")
                // compopt, which only bash has, is called only where it exists
                .doesNotContainPattern("(?m)^\\s*compopt");
        assertThat(script.lines().filter(l -> l.contains("compopt")))
                .allMatch(l -> l.contains("type compopt &>/dev/null && compopt"));
    }

    /** With set -u (nounset), zsh stopped the hook's eval at picocli's unguarded "$BASH_VERSION". */
    @Test
    void theScriptLoadsWithNounset() throws Exception {
        String script = CompletionCommand.script(new CommandLine(new Main()));
        assertThat(script).doesNotContain("\"$BASH_VERSION\"").doesNotContain("\"$ZSH_VERSION\"");
        org.junit.jupiter.api.Assumptions.assumeTrue(java.nio.file.Files.isExecutable(java.nio.file.Path.of("/bin/bash")));
        java.nio.file.Path file = java.nio.file.Files.createTempFile("jkit-completion", ".bash");
        try {
            java.nio.file.Files.writeString(file, script);
            Process p = new ProcessBuilder("/bin/bash", "--noprofile", "--norc", "-u", "-c",
                    "unset ZSH_VERSION; source \"$0\" && complete -p jkit", file.toString())
                    .redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(p.waitFor()).as(out).isZero();
            assertThat(out).contains("_complete_jkit");
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    @Test
    void zshCompletionWaitsForTheUsersCompinit() {
        String script = CompletionCommand.script(new CommandLine(new Main()));
        // never compinit: it waits for the user's, at each prompt, however late it comes
        assertThat(script).doesNotContain("compinit -i").doesNotContain("&& compinit\n")
                .contains("add-zsh-hook precmd __jkit_complete_wait")
                .contains("type compdef > /dev/null 2>&1 || return 0");
        assertThat(HookCommand.loadsCompletion("source $ZSH/oh-my-zsh.sh\n")).isTrue();
        assertThat(HookCommand.loadsCompletion("autoload -Uz compinit\ncompinit\n")).isTrue();
        assertThat(HookCommand.loadsCompletion("export PATH=$HOME/bin:$PATH\n")).isFalse();
    }

    @Test
    void zshCompletionIsFoundWhereZshrcFilesTurnItOn(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp)
            throws Exception {
        java.nio.file.Path zshrc = tmp.resolve(".zshrc");
        java.nio.file.Path global = tmp.resolve("etc-zshrc");
        java.nio.file.Files.writeString(zshrc, "# compinit\nexport PATH=$HOME/bin:$PATH\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isFalse(); // a comment
        java.nio.file.Files.writeString(zshrc, "source ~/.zsh/completion.zsh\n");
        java.nio.file.Files.createDirectories(tmp.resolve(".zsh"));
        java.nio.file.Files.writeString(tmp.resolve(".zsh/completion.zsh"), "autoload -Uz compinit; compinit\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isTrue(); // sourced
        java.nio.file.Files.writeString(zshrc, "bindkey -e\n");
        java.nio.file.Files.writeString(global, "  autoload -U compinit\n  compinit\n"); // Ubuntu's /etc/zsh/zshrc
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isTrue();
        java.nio.file.Files.writeString(zshrc, "skip_global_compinit=1\n"); // too late in .zshrc: no effect
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isTrue();
        java.nio.file.Files.writeString(tmp.resolve(".zshenv"), "skip_global_compinit=1\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isFalse();
        java.nio.file.Files.delete(tmp.resolve(".zshenv"));
        // Debian's /etc/zsh/zshrc: compinit only where os-release says ubuntu; skip from .zshenv
        java.nio.file.Files.writeString(zshrc, "bindkey -e\n");
        java.nio.file.Files.writeString(global, "if (( ${${(@f)\"$(</etc/os-release)\"}[(I)ID*=*ubuntu]} )) &&\n"
                + "   [[ -z \"$skip_global_compinit\" ]]; then\n  autoload -U compinit\n  compinit\nfi\n");
        java.nio.file.Files.writeString(tmp.resolve("os-release"), "ID=debian\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isFalse();
        java.nio.file.Files.writeString(tmp.resolve("os-release"), "ID=ubuntu\nID_LIKE=debian\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isTrue();
        java.nio.file.Files.writeString(tmp.resolve(".zshenv"), "skip_global_compinit=1\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(global), tmp.resolve("os-release"))).isFalse();
        // sourced behind a test, and in a loop (can't tell: yes)
        java.nio.file.Files.writeString(zshrc, "[[ -f ~/.zsh/completion.zsh ]] && source ~/.zsh/completion.zsh\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(), tmp.resolve("os-release"))).isTrue();
        java.nio.file.Files.writeString(zshrc, "for f in ~/.zsh/*.zsh; do source \"$f\"; done\n");
        assertThat(HookCommand.zshLoadsCompletion(zshrc, tmp, java.util.List.of(), tmp.resolve("os-release"))).isTrue();
        // a # inside quotes isn't a comment
        assertThat(HookCommand.loadsCompletion("echo \" # \" && compinit\n")).isTrue();
        assertThat(HookCommand.loadsCompletion("x=${#arr} # compinit\n")).isFalse();
    }
}
