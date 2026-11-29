package dev.jkit.cli;

import dev.jkit.model.JkitException;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.AutoComplete;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "completion",
        description = {"Prints the completion script for bash and zsh.",
                "zsh works through bashcompinit.",
                "The shell hook and the Linux packages already load it."})
final class CompletionCommand implements Callable<Integer> {

    @Parameters(index = "0", arity = "0..1", paramLabel = "<shell>", defaultValue = "bash",
            completionCandidates = CompletionShells.class, description = "bash or zsh (default: bash).")
    String shell;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() {
        if (!shell.equals("bash") && !shell.equals("zsh")) {
            throw new JkitException(CommandLine.ExitCode.USAGE, "no completion script for " + shell + " yet", "supported: bash, zsh");
        }
        System.out.print(script(spec.root().commandLine()));
        return 0;
    }

    /**
     * picocli's lines for zsh that change the user's shell: COMPLETE_ALIASES changes how every
     * alias completes, and the alias makes compopt mean complete. The script needs neither: it
     * calls compopt only after {@code type compopt}, which zsh's bashcompinit doesn't define.
     */
    static final String ZSH_OPTIONS = "  setopt COMPLETE_ALIASES\n  alias compopt=complete\n";

    /**
     * The bash completion script for the whole command tree. Also works in zsh via bashcompinit,
     * without picocli's {@link #ZSH_OPTIONS}: the hook carries this script, and loading it must not
     * change options or aliases.
     */
    static String script(CommandLine root) {
        String script = AutoComplete.bash("jkit", root);
        String comment = "  # Make alias a distinct command for completion purposes when using zsh (see [4])\n";
        // picocli tests "$BASH_VERSION" at load: with nounset (set -u) zsh stops the hook's eval there,
        // and completion never loads; ${…-} reads an unset one as empty
        return replaced(replaced(script.replace(comment + ZSH_OPTIONS, "").replace(ZSH_OPTIONS, "")
                .replace("[ -n \"$BASH_VERSION\" ]", "[ -n \"${BASH_VERSION-}\" ]")
                .replace("[ -n \"$ZSH_VERSION\" ]", "[ -n \"${ZSH_VERSION-}\" ]"),
                ZSH_COMPINIT, ZSH_WAIT), BASH_COMPLETE, GUARDED_COMPLETE);
    }

    /**
     * picocli runs compinit in zsh when compdef isn't there yet: a second compinit, or compaudit's
     * prompt, when the hook line comes before the user's own compinit, and a whole completion
     * system turned on, unannounced, for someone who has none. jkit never runs it: it registers
     * its completion once compdef is there, checking at each prompt (a {@code type} builtin, so
     * nothing to notice), since compinit may come late (zinit's turbo mode, zsh-defer). With no
     * compinit at all there is no completion, as for every other command; {@code jkit hook
     * --install} says how to turn it on.
     */
    static final String ZSH_COMPINIT = """
              if ! type compdef > /dev/null; then
                autoload -U +X compinit && compinit
              fi
              autoload -U +X bashcompinit && bashcompinit
            """;

    static final String ZSH_WAIT = """
              __jkit_complete() {
                autoload -U +X bashcompinit && bashcompinit
                complete -F _complete_jkit -o default jkit jkit.sh jkit.bash
              }
              if type compdef > /dev/null 2>&1; then
                __jkit_complete_now=1
              else
                # once compinit has run, after this line or later (zinit turbo): jkit never runs it
                __jkit_complete_wait() {
                  type compdef > /dev/null 2>&1 || return 0
                  add-zsh-hook -d precmd __jkit_complete_wait
                  unfunction __jkit_complete_wait
                  __jkit_complete
                }
                autoload -Uz add-zsh-hook && add-zsh-hook precmd __jkit_complete_wait
              fi
            """;

    static final String BASH_COMPLETE = "complete -F _complete_jkit -o default jkit jkit.sh jkit.bash\n";

    /** In bash as picocli does it; in zsh only once compdef is there (see {@link #ZSH_WAIT}). */
    static final String GUARDED_COMPLETE = """
            if [ -z "${ZSH_VERSION-}" ]; then
              complete -F _complete_jkit -o default jkit jkit.sh jkit.bash
            elif [ -n "${__jkit_complete_now-}" ]; then
              unset __jkit_complete_now
              __jkit_complete
            fi
            """;

    /** {@code text} with {@code old} replaced; fails if picocli's script no longer has it, rather than changing nothing. */
    private static String replaced(String text, String old, String with) {
        int at = text.lastIndexOf(old);
        if (at < 0) {
            throw new IllegalStateException("picocli's completion script changed: no " + old.strip().lines().findFirst()
                    .orElse(old));
        }
        return text.substring(0, at) + with + text.substring(at + old.length());
    }

    static final class CompletionShells implements Iterable<String> {
        @Override
        public Iterator<String> iterator() {
            return List.of("bash", "zsh").iterator();
        }
    }
}
