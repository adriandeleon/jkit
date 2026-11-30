package dev.jkit.cli;

import dev.jkit.core.WorkDirs;
import dev.jkit.model.JkitException;
import dev.jkit.model.Suggest;
import dev.jkit.model.Tool;
import dev.jkit.model.ToolSpec;
import dev.jkit.model.Version;
import dev.jkit.model.Visible;
import java.io.File;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(name = "jkit",
        mixinStandardHelpOptions = true,
        scope = CommandLine.ScopeType.INHERIT, // --help and --version on every subcommand too
        versionProvider = VersionProvider.class,
        description = "Installs and switches JDKs, Maven, Gradle and sbt.",
        subcommands = {
            SearchCommand.class,
            InstallCommand.class,
            UpgradeCommand.class,
            UseCommand.class,
            ResetCommand.class,
            ListCommand.class,
            StatusCommand.class,
            EnvCommand.class,
            ExecCommand.class,
            PinCommand.class,
            UnpinCommand.class,
            SyncCommand.class,
            HookEnvCommand.class,
            DoctorCommand.class,
            RemoveCommand.class,
            PruneCommand.class,
            ToolchainsCommand.class,
            ConfigCommand.class,
            SelfUpdateCommand.class,
            HookCommand.class,
            CompletionCommand.class,
            CopyrightCommand.class,
            CommandLine.HelpCommand.class,
        })
public final class Main implements Runnable {

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(System.out);
    }

    /** Commands whose stdout is shell code to eval or a script, not text for a person. */
    private static final Set<String> MACHINE_STDOUT = Set.of("env", "hook-env", "hook", "completion");

    /**
     * What SDKMAN, mise, jenv, asdf and nvm users type for jkit's commands, with the jkit command
     * that does it; a near-miss guess would send uninstall to install and global to install.
     */
    static final Map<String, String> OTHER_TOOLS_WORDS = Map.ofEntries(
            Map.entry("ls", "list them: jkit list"),
            Map.entry("installed", "list them: jkit list"),
            Map.entry("versions", "installed: jkit list; to install: jkit search jdk"),
            Map.entry("ls-remote", "to install: jkit search jdk"),
            Map.entry("list-remote", "to install: jkit search jdk"),
            Map.entry("available", "to install: jkit search jdk"),
            Map.entry("add", "to install: jkit install jdk@21"),
            Map.entry("rm", "to remove one: jkit remove jdk@21"),
            Map.entry("uninstall", "to remove one: jkit remove jdk@21"),
            Map.entry("delete", "to remove one: jkit remove jdk@21"),
            Map.entry("current", "what is active here: jkit status"),
            Map.entry("which", "what is active here: jkit status"),
            Map.entry("home", "what is active here: jkit status; its variables: jkit env"),
            Map.entry("global", "the default for new shells: jkit use jdk@21 --global"),
            Map.entry("default", "the default for new shells: jkit use jdk@21 --global"),
            Map.entry("shell", "for this shell: jkit use jdk@21"),
            Map.entry("local", "for this project: jkit pin jdk@21"),
            Map.entry("update", "newer builds: jkit upgrade; jkit itself: jkit self-update"),
            Map.entry("outdated", "what is behind: jkit upgrade --dry-run"),
            Map.entry("clean", "old builds: jkit prune --dry-run"),
            Map.entry("flush", "old builds: jkit prune --dry-run"),
            Map.entry("check", "to check the setup: jkit doctor"),
            Map.entry("version", "jkit's own version: jkit --version"));

    public static void main(String[] args) {
        // Messages can carry text from project files and the network, so control characters in
        // them are shown escaped rather than sent to the terminal.
        System.setErr(SafeOutput.wrap(System.err));
        // stdout gets the same treatment, except for shell code and --json documents: JsonOut
        // escapes control characters itself, and an inserted \xNN would break the JSON.
        List<String> own = Arrays.asList(args);
        if (own.contains("--")) {
            own = own.subList(0, own.indexOf("--"));
        }
        if (args.length == 0 || !MACHINE_STDOUT.contains(args[0]) && !own.contains(JsonOut.FLAG)) {
            System.setOut(SafeOutput.wrap(System.out));
        } else if (own.contains(JsonOut.FLAG)) {
            // a character the console's code page can't hold is a JSON escape in the document, not a ?
            System.setOut(new PrintStream(System.out, true, Fallback.of(System.out.charset(), true)));
        }
        // Shell code (hook, env) is left as it is: a stand-in would change a path, and the
        // PowerShell code is ASCII already.
        if (!cwdExists()) {
            // The folder was deleted under the shell. Say so plainly instead of failing with a
            // stack trace.
            if (args.length >= 1 && args[0].equals("hook-env")) {
                System.exit(0); // nothing to switch to; the next cd runs the hook again
            }
            JkitException gone = new JkitException("the current folder no longer exists",
                    "cd to another folder, then run jkit again");
            printError(gone);
            if (own.contains(JsonOut.FLAG)) {
                // Written by hand because Jackson's setup reads system properties, which fail
                // when the current folder is gone.
                System.out.println("{\n  \"schemaVersion\" : " + JsonOut.SCHEMA_VERSION + ",\n  \"error\" : {\n"
                        + "    \"message\" : \"" + gone.getMessage() + "\",\n    \"hints\" : [ \"" + gone.hints().getFirst()
                        + "\" ],\n    \"exitCode\" : " + gone.exitCode() + "\n  }\n}");
            }
            System.exit(gone.exitCode());
        }
        if (args.length >= 1 && args.length <= 2 && args[0].equals("hook-env")) {
            // The cd hook runs this on every directory change, so it skips building the whole
            // picocli command line to start faster.
            HookEnvCommand hookEnv = new HookEnvCommand();
            hookEnv.shell = args.length == 2 ? args[1] : null;
            System.exit(hookEnv.call());
        }
        cleanUpOnSignals();
        int code;
        try {
            code = run(args);
        } catch (OutOfMemoryError | StackOverflowError e) {
            // The HTTP and archive size limits should prevent this. If it happens anyway, report it
            // as one error line (and one JSON document) like any other error.
            String what = e instanceof OutOfMemoryError ? "out of memory" : "out of stack (a deeply nested input)";
            System.err.println("error: " + what);
            if (own.contains(JsonOut.FLAG)) {
                System.out.println("{\"schemaVersion\":" + JsonOut.SCHEMA_VERSION
                        + ",\"error\":{\"message\":\"" + what + "\",\"hints\":[],\"exitCode\":1}}");
            }
            code = 1;
        }
        Signals.awaitHandler();
        System.exit(code);
    }

    /**
     * Shortens the home folder in {@code message} to ~, as the rest of jkit's output does. Only a
     * whole folder name at the start of a path (after a space, a parenthesis or the start of the
     * message) is replaced.
     */
    static String homeAsTilde(String message, String home) {
        if (message == null || home == null || home.isEmpty() || home.equals(File.separator)) {
            return message;
        }
        Pattern p = Pattern.compile("(^|[\\s(])" + Pattern.quote(home)
                + "(?=[/\\\\\\s:;,)]|$)"); // either slash, since Windows paths can be written with /
        return p.matcher(message).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + "~"));
    }

    /**
     * Makes Ctrl-C (SIGINT), SIGTERM and SIGHUP delete the folder an install is downloading into
     * before jkit stops. SIGTERM and SIGHUP exit with 143 and 129. For SIGINT jkit re-raises the
     * signal so that it dies from it: a bash script stops on Ctrl-C only when its command was
     * killed by SIGINT, not when it merely exited 130. Where re-raising isn't possible (as PID 1,
     * and on Windows) jkit exits 130. jkit exec installs its own handlers while its command runs.
     * A signal the shell set to be ignored, such as SIGINT for a background job, stays ignored.
     */
    private static void cleanUpOnSignals() {
        for (String name : List.of("INT", "TERM", "HUP")) {
            List<Signals.Saved> saved = Signals.handle(() -> {
                // Mark jkit as interrupted before deleting anything: the main thread may fail
                // once its folder is gone, and must then leave the message and the exit code to
                // this handler (see Signals.awaitHandler).
                WorkDirs.interrupt();
                List<Path> deleted = WorkDirs.deleteAll();
                if (!deleted.isEmpty()) {
                    System.err.println();
                    System.err.println("interrupted: nothing was installed; deleted the partial download in "
                            + Changes.tilde(deleted.getFirst().toString()));
                }
                if (name.equals("INT")) {
                    Signals.raiseInt(System.getenv()); // returns only where it can't; then exit 130 below
                }
                System.exit(128 + signalNumber(name));
            }, name);
            if (Signals.wasIgnored(saved)) {
                Signals.restore(saved);
            }
        }
    }

    private static int signalNumber(String name) {
        return switch (name) {
            case "HUP" -> 1;
            case "INT" -> 2;
            default -> 15; // TERM
        };
    }

    private static boolean cwdExists() {
        try {
            String dir = System.getProperty("user.dir");
            return dir != null && !dir.isEmpty() && Files.isDirectory(Path.of(dir));
        } catch (RuntimeException | Error e) { // a native image reads user.dir lazily and throws an Error
            return false;
        }
    }

    static int run(String... typed) {
        String[] args = jsonAfterCommand(typed);
        // Only look at jkit's own arguments: everything after -- belongs to the command jkit exec runs.
        List<String> all = Arrays.asList(args);
        List<String> list = all.contains("--") ? all.subList(0, all.indexOf("--")) : all;
        boolean json = list.contains(JsonOut.FLAG);
        CommandLine cli = newCommandLine();
        cli.setExecutionExceptionHandler((ex, cmd, parsed) -> {
            Signals.awaitHandler(); // an error caused by Ctrl-C deleting the work folder isn't shown
            if (System.getenv("JKIT_DEBUG") != null) {
                ex.printStackTrace();
            }
            JkitException je = Errors.describe(ex);
            printError(je);
            if (json) {
                JsonOut.print(System.out, JsonOut.error(je, je.exitCode()));
            }
            return je.exitCode();
        });
        cli.setParameterExceptionHandler((ex, a) -> {
            Throwable cause = ex.getCause();
            if (cause instanceof JkitException je) {
                printError(je);
                if (json) {
                    JsonOut.print(System.out, JsonOut.error(je, CommandLine.ExitCode.USAGE));
                }
                return CommandLine.ExitCode.USAGE;
            }
            JkitException usage = usageError(ex, all);
            printError(usage);
            if (json) {
                JsonOut.print(System.out, JsonOut.error(usage, CommandLine.ExitCode.USAGE));
            }
            return CommandLine.ExitCode.USAGE;
        });
        if (json && (list.contains("-h") || list.contains("--help") || list.contains("help")
                || list.contains("-V") || list.contains("--version"))) {
            // With --json, help and version are wrapped in a JSON document too. Parse errors print
            // their own error document through the handler above.
            StringWriter text = new StringWriter();
            cli.setOut(new PrintWriter(text, true));
            int code = cli.execute(all.stream().filter(a -> !a.equals(JsonOut.FLAG)).toArray(String[]::new));
            if (code == 0) {
                Map<String, Object> doc = JsonOut.document();
                doc.put(list.contains("-V") || list.contains("--version") ? "version" : "help", text.toString().strip());
                System.out.println(JsonOut.write(doc));
            }
            return code;
        }
        return cli.execute(args);
    }

    /**
     * The end of {@code jkit --help}: where to start. Set on jkit's own spec, not in its @Command,
     * whose INHERIT scope would put it under every subcommand's help too.
     */
    static final String[] FOOTER = {"",
            "Start here:",
            "  jkit hook --install      once, so that jkit can switch versions in your shell",
            "  jkit install jdk@21      then, in a new shell; the first JDK is the default",
            "  jkit status              what's active here, and why",
            "",
            "jkit <command> --help for each command; docs: https://jkit-project.dev"};

    /** jkit's command line, as {@link #run} parses it. */
    static CommandLine newCommandLine() {
        CommandLine cli = new CommandLine(new Main());
        cli.getCommandSpec().usageMessage().footer(FOOTER);
        // No colors: SafeOutput would print picocli's escape codes as text.
        cli.setColorScheme(CommandLine.Help.defaultColorScheme(CommandLine.Help.Ansi.OFF));
        // An @file is an argument like any other: jkit exec -- java @argfile hands it to java,
        // which reads the file itself (picocli would put the file's lines in its place).
        cli.setExpandAtFiles(false);
        return cli;
    }

    /**
     * {@code --json} wherever it is among jkit's own words ({@code jkit --json status}, {@code jkit
     * config --json get jdk.vendor}, {@code status --json --json}) as one {@code --json} at their
     * end, where the command that runs has it: --json is an option of each command, and picocli
     * would give one typed before a subcommand to its parent. Words after exec's -- stay as typed.
     */
    static String[] jsonAfterCommand(String[] args) {
        List<String> all = Arrays.asList(args);
        int end = all.contains("--") ? all.indexOf("--") : all.size();
        List<String> own = all.subList(0, end);
        if (!own.contains(JsonOut.FLAG)) {
            return args;
        }
        List<String> out = new ArrayList<>(own.stream().filter(a -> !a.equals(JsonOut.FLAG)).toList());
        out.add(JsonOut.FLAG);
        out.addAll(all.subList(end, all.size()));
        return out.toArray(String[]::new);
    }

    /**
     * A parse error as one line plus hints, not the whole usage screen: "did you mean" for a
     * mistyped command, the missing -- for exec, and the command's synopsis.
     */
    static JkitException usageError(CommandLine.ParameterException ex, List<String> args) {
        CommandLine cmd = ex.getCommandLine();
        List<String> hints = new ArrayList<>();
        boolean exec = cmd.getCommandName().equals("exec");
        String name = cmd.getCommandSpec().qualifiedName();
        String message = ex.getMessage();
        // an option this command doesn't have, even when picocli reports something else first
        // (jkit install --foo: "Missing required parameter", which would hide it)
        String unknown = exec ? null : unknownOption(cmd, args);
        boolean json = ex instanceof CommandLine.UnmatchedArgumentException u && u.getUnmatched().contains(JsonOut.FLAG)
                || JsonOut.FLAG.equals(unknown);
        // jkit uninstall --json: that the command is unknown, not that jkit itself has no --json
        boolean unknownCommand = ex instanceof CommandLine.UnmatchedArgumentException um && !cmd.getSubcommands().isEmpty()
                && !um.getUnmatched().isEmpty() && !um.getUnmatched().getFirst().startsWith("-");
        if (json && !unknownCommand && cmd.getCommandSpec().findOption(JsonOut.FLAG) == null) {
            // jkit --json exec -- true: exec's output is the command's own
            message = name + " has no --json" + (exec ? ": what it prints is the command's own" : "");
        } else if (unknown != null) {
            message = "unknown option: '" + unknown + "'";
            if (unknown.startsWith("--vendor") && cmd.getCommandSpec().positionalParameters().stream()
                    .anyMatch(p -> p.paramLabel().equals("<vendor>"))) {
                // not picocli's "did you mean: --version?"
                hints.add("the vendor is a word of its own: " + name + " jdk@21 zulu");
            }
        } else if (ex instanceof CommandLine.UnmatchedArgumentException unmatched && !unmatched.getUnmatched().isEmpty()) {
            // not picocli's "Unmatched arguments from index 0: 'isntall', 'jdk@17'"
            List<String> words = unmatched.getUnmatched();
            boolean command = !cmd.getSubcommands().isEmpty() && !words.getFirst().startsWith("-");
            message = command ? "'" + words.getFirst() + "' isn't a " + name + " command"
                    : "unexpected " + (words.size() == 1 ? "argument: " : "arguments: ")
                            + String.join(" ", words.stream().map(w -> "'" + w + "'").toList());
            String alias = command && cmd.getParent() == null ? OTHER_TOOLS_WORDS.get(words.getFirst().toLowerCase(Locale.ROOT)) : null;
            if (alias != null) {
                // jkit global 17, jkit uninstall java 21.0.5-tem: the hint with what was typed
                String typed = typedSpec(words.subList(1, words.size()));
                hints.add(typed == null ? alias : alias.replace("jdk@21", typed));
            } else if (command) {
                // only a near miss (isntall, staus), not picocli's guess, which maps uninstall to install
                List<String> names = cmd.getSubcommands().entrySet().stream()
                        .filter(e -> !e.getValue().getCommandSpec().usageMessage().hidden()).map(Map.Entry::getKey).toList();
                String guess = Suggest.closest(words.getFirst(), names);
                if (guess != null) {
                    hints.add("did you mean: " + guess + "?");
                }
            } else if (!exec && !unmatched.getSuggestions().isEmpty()) {
                hints.add("did you mean: " + unmatched.getSuggestions().getFirst() + "?");
            }
        } else if (ex instanceof CommandLine.OverwrittenOptionException overwritten) {
            message = "'" + (overwritten.getOverwritten() instanceof CommandLine.Model.OptionSpec o ? o.longestName()
                    : overwritten.getOverwritten().paramLabel()) + "' is given more than once";
        } else if (ex instanceof CommandLine.MissingParameterException missing
                && missing.getMissing().getFirst() instanceof CommandLine.Model.PositionalParamSpec p
                && p.paramLabel().startsWith("<tool>")) {
            // jkit reset with no tool: which tools there are, not picocli's "Missing required parameter"
            message = "name a tool: " + name + " " + switch (p.paramLabel()) {
                case "<tool>" -> "jdk";
                case "<tool>@<version>" -> "jdk@<version>"; // remove: no example to copy that removes something
                default -> "jdk@21";
            };
            hints.add("tools: " + String.join(", ", Arrays.stream(Tool.values()).map(Tool::id).toList()));
        } else if (ex instanceof CommandLine.MissingParameterException missing) {
            message = name + " needs " + String.join(" and ", missing.getMissing().stream()
                    .map(a -> a instanceof CommandLine.Model.PositionalParamSpec p ? p.paramLabel()
                            : ((CommandLine.Model.OptionSpec) a).longestName()).toList());
        }
        if (exec && !args.contains("--")) {
            hints.add("put -- before the command to run: jkit exec [<tool>@<version> [vendor]]... -- <command> [args]");
        }
        String synopsis = cmd.getHelp().synopsis(0).strip().replaceFirst("^Usage:\\s*", "");
        if (cmd.getParent() != null) {
            hints.add("usage: " + synopsis.replaceAll("\\s+", " "));
        }
        hints.add("more: " + name + " --help");
        return new JkitException(CommandLine.ExitCode.USAGE, message, hints.toArray(String[]::new));
    }

    /**
     * The tool and version in the words after another tool's command word, as jkit writes them:
     * {@code 17} is {@code jdk@17}, {@code java 21.0.5-tem} is {@code jdk@21.0.5 temurin},
     * {@code maven@3.9} stays; null when they name none.
     */
    static String typedSpec(List<String> words) {
        List<String> rest = words.stream().filter(w -> !w.startsWith("-")).toList();
        if (rest.isEmpty()) {
            return null;
        }
        String first = rest.getFirst().trim();
        int at = first.indexOf('@');
        if (at > 0) {
            return Tool.find(first.substring(0, at)).isPresent() && Version.looksLikeVersion(first.substring(at + 1))
                    ? first : null;
        }
        if (Version.looksLikeVersion(first)) {
            return ToolSpec.atForm(Tool.JDK, first);
        }
        Tool tool = Tool.find(first).orElse(null);
        return tool != null && rest.size() > 1 && Version.looksLikeVersion(rest.get(1))
                ? ToolSpec.atForm(tool, rest.get(1)) : null;
    }

    /**
     * The first word of {@code args} after {@code cmd}'s name that looks like an option {@code cmd}
     * doesn't have ({@code --foo}, {@code --vendor=zulu}); null when there is none. Only jkit's own
     * words count, not those after a --.
     */
    static String unknownOption(CommandLine cmd, List<String> args) {
        int start = args.indexOf(cmd.getCommandName());
        if (cmd.getParent() == null || start < 0) {
            return null;
        }
        for (String arg : args.subList(start + 1, args.size())) {
            if (arg.equals("--")) {
                break;
            }
            if (arg.startsWith("-") && arg.length() > 1 && !arg.matches("-\\d.*")) {
                String option = arg.contains("=") ? arg.substring(0, arg.indexOf('=')) : arg;
                if (cmd.getCommandSpec().findOption(option) == null && !option.matches("-[A-Za-z]{2,}")) {
                    return option;
                }
            }
        }
        return null;
    }

    private static void printError(JkitException e) {
        System.err.println("error: " + homeAsTilde(Visible.of(Errors.capped(e.getMessage())),
                System.getProperty("user.home")));
        // Hints keep full paths because they can be commands to copy, and a quoted ~ isn't expanded.
        for (String hint : e.hints()) {
            System.err.println("  " + Visible.of(Errors.capped(hint)));
        }
    }
}
