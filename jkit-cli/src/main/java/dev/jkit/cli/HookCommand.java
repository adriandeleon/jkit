package dev.jkit.cli;

import dev.jkit.core.AtomicFile;
import dev.jkit.core.Config;
import dev.jkit.core.ConfigWriter;
import dev.jkit.core.Fs;
import dev.jkit.core.ShellRc;
import dev.jkit.core.TextFiles;
import dev.jkit.model.Envs;
import dev.jkit.model.JkitException;
import dev.jkit.model.Perms;
import dev.jkit.model.ShellQuote;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(name = "hook", description = {"Prints the shell hook, or adds it to your shell's startup file.",
        "The hook puts the global versions on PATH and lets jkit use change this shell.",
        "With auto_switch = true under [shell] in config.toml (or JKIT_AUTO_SWITCH=1),",
        "it also switches to a project's versions on cd, and says what it changed.",
        "",
        "  jkit hook --install                 add it for your login shell ($SHELL)",
        "  jkit hook --install --auto-switch   and switch on cd",
        "  eval \"$(jkit hook bash)\"            load it by hand (zsh alike)",
        "  jkit hook fish | source             load it by hand in fish",
        "  jkit hook --uninstall               take it out again",
        "",
        "PowerShell (the shell jkit has a hook for on Windows): add this line to $PROFILE",
        "  jkit hook pwsh | Out-String | Invoke-Expression"})
final class HookCommand implements Callable<Integer> {
    /** The line that loads the hook in PowerShell, for $PROFILE. */
    static final String PWSH_LINE = "jkit hook pwsh | Out-String | Invoke-Expression";

    @Parameters(index = "0", arity = "0..1", paramLabel = "<shell>", completionCandidates = Candidates.Shells.class,
            description = "bash, zsh, fish or pwsh. With --install, defaults to your login shell ($SHELL).")
    String shell;

    @ArgGroup(exclusive = true)
    Action action = new Action();

    static final class Action {
        @Option(names = "--install", description = "Add the hook to the shell's startup file (~/.bashrc, ~/.zshrc, "
                + "~/.config/fish/conf.d/jkit.fish). Does nothing if it's already there.")
        boolean install;

        @Option(names = "--uninstall", description = "Take out what --install added.")
        boolean uninstall;
    }

    @Option(names = "--auto-switch", description = "With --install: also turn on switching to a project's "
            + "versions on cd (auto_switch = true under [shell] in config.toml).")
    boolean autoSwitch;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Override
    public Integer call() throws Exception {
        // lenient: a typo in config.toml must not leave every new shell without the hook
        Context ctx = Context.lenient(Envs.system(), System.out);
        if (ctx.configError != null) {
            ctx.err.println("warning: " + ctx.configError);
        }
        if (autoSwitch && !action.install) {
            throw new JkitException(CommandLine.ExitCode.USAGE, "--auto-switch goes with --install",
                    "jkit hook --install --auto-switch (it skips the startup file if the hook is already there)");
        }
        if (action.install) {
            refuseInstallOnWindows(ctx.platform.isWindows());
        }
        if (action.install || action.uninstall) {
            if (shell != null) {
                requireStartupShell(shell, action.install ? "--install" : "--uninstall");
            }
            String name = shell != null ? shell : loginShell(ctx, action.install ? "--install" : "--uninstall");
            return action.install ? install(ctx, name, userHome(ctx), autoSwitch) : uninstall(ctx, name, userHome(ctx));
        }
        String name = shell != null ? shell : ctx.platform.isWindows() ? "pwsh" : "bash";
        String self = self(ctx);
        ctx.out.print(ctx.os.hook(name, ctx.home.root(), self));
        if (ctx.config.autoSwitch()) {
            String auto = ctx.os.autoSwitchHook(name);
            if (auto != null) {
                ctx.out.print(auto);
            } else {
                ctx.err.println("warning: shell.auto_switch isn't supported in " + name
                        + " yet, so versions won't switch on cd; jkit sync switches this shell by hand");
            }
        }
        if (name.equals("bash") || name.equals("zsh")) {
            // tab completion comes with the hook, so source and tar.gz installs get it too
            ctx.out.print(CompletionCommand.script(spec.root().commandLine()));
        }
        return 0;
    }

    /**
     * --install on Windows: jkit has a hook for PowerShell only there, and doesn't edit PowerShell
     * profiles. Git Bash sets SHELL=/usr/bin/bash, and a block in its ~/.bashrc would fail on every
     * Git Bash start. --uninstall still works, to take out a block an older jkit added.
     */
    static void refuseInstallOnWindows(boolean windows) {
        if (windows) {
            throw new JkitException("jkit hook --install doesn't edit startup files on Windows",
                    "PowerShell: add to your $PROFILE:  " + PWSH_LINE,
                    "PowerShell is the shell jkit has a hook for on Windows; Git Bash, MSYS2 and Cygwin have none");
        }
    }

    /**
     * Whether a zsh startup file's own lines turn on zsh's completion system: compinit, or a
     * framework that runs it (oh-my-zsh, prezto, zinit, zim, antidote, antigen, zgenom). Comments
     * don't count.
     */
    static boolean loadsCompletion(String zshrc) {
        return uncommented(zshrc).lines()
                .anyMatch(l -> l.matches(".*\\b(compinit|zicompinit|oh-my-zsh|zprezto|zinit|zimfw|antidote|antigen|zgenom|znap)\\b.*"));
    }

    /** A file sourced anywhere on a line: "source x", ". x", "[[ -f x ]] && source x", "do source $f". */
    private static final Pattern SOURCED = Pattern.compile("(?:^|[;&|{(]|\\s)(?:source|\\.)\\s+[\"']?([^\\s\"';)]+)");

    /**
     * Whether zsh starts with its completion system on: a system zshrc that runs compinit (Ubuntu's
     * /etc/zsh/zshrc, which Debian ships too but runs compinit from only on Ubuntu, and not when
     * skip_global_compinit is set in .zshenv), the user's ~/.zshrc, or a file it sources (Manjaro's
     * and grml's configs, a ~/.zsh/completion.zsh, also as "[[ -f x ]] && source x"). One level of
     * sourcing is followed; a path with other variables in it counts as yes, so the note isn't
     * wrong in the other direction.
     */
    static boolean zshLoadsCompletion(Path zshrc, Path userHome) {
        return zshLoadsCompletion(zshrc, userHome, List.of(Path.of("/etc/zsh/zshrc"), Path.of("/etc/zshrc")),
                Path.of("/etc/os-release"));
    }

    /** {@link #zshLoadsCompletion(Path, Path)} with the system zshrc files and os-release given. */
    static boolean zshLoadsCompletion(Path zshrc, Path userHome, List<Path> globals, Path osRelease) {
        String text = readQuietly(zshrc).orElse("");
        // skip_global_compinit works only from a .zshenv, which zsh reads before the system zshrc:
        // ~/.zshenv (where ZDOTDIR is usually set too) or $ZDOTDIR/.zshenv. In .zshrc it's too late
        String zshenv = readQuietly(userHome.resolve(".zshenv")).orElse("") + "\n"
                + (zshrc.getParent() != null && !zshrc.getParent().equals(userHome)
                        ? readQuietly(zshrc.resolveSibling(".zshenv")).orElse("") : "");
        boolean skipGlobal = uncommented(zshenv).contains("skip_global_compinit");
        for (Path global : globals) {
            String g = readQuietly(global).orElse("");
            if (!skipGlobal && loadsCompletion(g)) {
                // Debian's file runs it only where os-release says ubuntu: (I)ID*=*ubuntu
                boolean ubuntuOnly = g.contains("os-release") && g.contains("ubuntu");
                boolean ubuntu = readQuietly(osRelease).orElse("").lines()
                        .anyMatch(l -> l.startsWith("ID") && l.contains("ubuntu"));
                if (!ubuntuOnly || ubuntu) {
                    return true;
                }
            }
        }
        if (loadsCompletion(text)) {
            return true;
        }
        for (String line : uncommented(text).lines().toList()) {
            Matcher m = SOURCED.matcher(line);
            while (m.find()) {
                String file = m.group(1).replaceFirst("^(~|\\$HOME|\\$\\{HOME\\})(?=/)", Matcher.quoteReplacement(userHome.toString()));
                if (file.contains("$") || file.contains("*")) {
                    return true; // can't tell where it points: don't claim there's no compinit
                }
                if (readQuietly(userHome.resolve(file)).map(HookCommand::loadsCompletion).orElse(false)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@code text} without its comments: a # at the start of a word, outside quotes (not the one
     * in "#", ${#var} or $#).
     */
    static String uncommented(String text) {
        StringBuilder out = new StringBuilder();
        for (String line : text.lines().toList()) {
            char quote = 0;
            int cut = line.length();
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (quote != 0) {
                    if (c == quote) {
                        quote = 0;
                    } else if (c == '\\' && quote == '"') {
                        i++;
                    }
                } else if (c == '\'' || c == '"') {
                    quote = c;
                } else if (c == '\\') {
                    i++;
                } else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)) || line.charAt(i - 1) == ';')) {
                    cut = i;
                    break;
                }
            }
            out.append(line, 0, cut).append('\n');
        }
        return out.toString();
    }

    private static java.util.Optional<String> readQuietly(Path file) {
        try {
            // in whatever encoding it has (a Latin-1 .zshrc too), as jkit reads the files it edits
            return Files.isRegularFile(file) ? java.util.Optional.of(TextFiles.text(file)) : java.util.Optional.empty();
        } catch (IOException | RuntimeException e) {
            return java.util.Optional.empty();
        }
    }

    /**
     * A shell named with --install or --uninstall: one whose startup file jkit edits (bash, zsh,
     * fish), else a usage error (exit 2), as an unknown shell is without them.
     */
    static void requireStartupShell(String shell, String flag) {
        if (List.of("bash", "zsh", "fish").contains(shell)) {
            return;
        }
        if (shell.equals("pwsh") || shell.equals("powershell")) {
            throw new JkitException(CommandLine.ExitCode.USAGE, "jkit hook " + flag + " doesn't edit PowerShell's $PROFILE",
                    flag.equals("--install") ? "PowerShell: add to your $PROFILE:  " + PWSH_LINE
                            : "take this line out of your $PROFILE by hand:  " + PWSH_LINE);
        }
        throw new JkitException(CommandLine.ExitCode.USAGE, "unsupported shell: " + shell,
                "shells with " + flag + ": bash, zsh, fish");
    }

    static Path userHome(Context ctx) {
        // an empty or relative HOME would put the rc file in the current folder
        Path home = Fs.path(ctx.env.get("HOME"));
        if (home == null || !home.isAbsolute()) {
            home = Fs.path(System.getProperty("user.home"));
        }
        if (home == null || !home.isAbsolute()) {
            throw new JkitException("can't tell your home folder, so not which startup file to change",
                    "set HOME to an absolute path");
        }
        return home.normalize();
    }

    /** bash, zsh or fish from $SHELL; anything else has to be named. */
    static String loginShell(Context ctx) {
        return loginShell(ctx, "--install");
    }

    /** {@link #loginShell(Context)}, with a hint for {@code flag}: --install or --uninstall. */
    static String loginShell(Context ctx, String flag) {
        String sh = ctx.env.get("SHELL");
        String name = sh == null || sh.isBlank() ? "" : Path.of(sh).getFileName().toString();
        if (List.of("bash", "zsh", "fish").contains(name)) {
            return name;
        }
        String problem = "can't tell which shell " + (flag.equals("--install") ? "to add the hook to" : "to take the hook out of")
                + (name.isEmpty() ? " ($SHELL isn't set)" : " ($SHELL is " + sh + ")");
        if (ctx.platform.isWindows() && flag.equals("--install")) {
            throw new JkitException(problem, "PowerShell: add to your $PROFILE:  " + PWSH_LINE);
        }
        throw new JkitException(problem, "name it: jkit hook bash " + flag + " (or zsh, fish)");
    }

    /** Adds the block to the startup file and says exactly what changed. */
    static int install(Context ctx, String shell, Path userHome) throws Exception {
        return install(ctx, shell, userHome, false);
    }

    /**
     * Adds the block to the startup file unless it's there already, and with {@code autoSwitch} turns
     * on shell.auto_switch in config.toml; says exactly what changed.
     */
    static int install(Context ctx, String shell, Path userHome, boolean autoSwitch) throws Exception {
        Path file = ShellRc.file(shell, ctx.env, userHome);
        boolean exists = Files.exists(file);
        Charset charset = charsetOf(file);
        String text = exists ? Files.readString(file, charset) : "";
        String shown = Changes.tilde(file.toString());
        int manual = ShellRc.manualLine(text);
        String self = self(ctx);
        Changes report = new Changes(ctx);
        boolean added = false;
        refuseUnterminated(text, shown, shell, "--install");
        if (ShellRc.hasBlock(text)) {
            ctx.out.println("the jkit hook is already in " + shown + "; nothing changed there");
        } else if (manual > 0) {
            ctx.out.println("line " + manual + " of " + shown + " already loads the jkit hook; nothing changed there");
        } else {
            createParent(ctx, file, report);
            String written = ShellRc.add(text, shell, self, ctx.home.root(), !exists).text();
            // all at once, through a dotfile manager's link; a new file is 644 whatever the umask
            AtomicFile.write(file, written, charset, true);
            report.file(file, !exists);
            added = true;
            ctx.out.println("added the jkit hook to " + shown + ":");
            // exactly the lines written, from the marker on
            List<String> lines = written.lines().toList();
            for (String line : lines.subList(lines.indexOf(ShellRc.START), lines.size())) {
                ctx.out.println("    " + line);
            }
            if (Files.isSymbolicLink(file)) {
                report.note(shown + " is a link: the change went to " + Changes.tilde(file.toRealPath().toString()));
            }
            if (shell.equals("bash")) {
                bashLoginNote(userHome, report);
            }
            if (shell.equals("zsh") && !zshLoadsCompletion(file, userHome)) {
                // jkit doesn't turn zsh's completion system on behind the user's back
                report.note("tab completion needs zsh's completion system, which " + shown + " doesn't seem to load;"
                        + " to have it, add anywhere in it: autoload -Uz compinit && compinit");
            }
        }
        boolean switched = autoSwitch && turnOnAutoSwitch(ctx, report);
        String jkit = self == null ? "jkit" : ShellQuote.quote(shell, self);
        String reload = shell.equals("fish") ? jkit + " hook fish | source" : "eval \"$(" + jkit + " hook " + shell + ")\"";
        boolean onPath;
        try {
            onPath = !DoctorShellChecks.which(ctx, "jkit").isEmpty();
        } catch (IOException e) {
            onPath = true; // can't tell: don't warn
        }
        if (!onPath) {
            // the block starts with "if command -v jkit": with jkit not on PATH, new shells skip it
            String where = self == null ? "the folder jkit is in" : Changes.tilde(Path.of(self).getParent().toString());
            report.note("warning: jkit isn't on PATH, so new shells skip the hook (it runs only when they find"
                    + " jkit); put " + where + " on PATH, or move jkit to a folder that is (~/.local/bin)");
        }
        if (added) {
            report.note("new " + shell + " shells load it; for this one: " + reload);
        } else if (switched) {
            report.note("new " + shell + " shells switch on cd; for this one: " + reload);
        }
        if (!autoSwitch && !ctx.config.autoSwitch()) {
            report.note("to also switch to a project's versions on cd: jkit hook " + shell + " --install --auto-switch");
        }
        report.print(ctx.out);
        return 0;
    }

    static void createParent(Context ctx, Path file, Changes report) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        if (!Files.isDirectory(dir)) {
            // every folder that is new, outermost first: fish's ~/.config, ~/.config/fish and conf.d
            List<Path> missing = new ArrayList<>();
            for (Path d = dir; d != null && !Files.exists(d); d = d.getParent()) {
                missing.addFirst(d);
            }
            if (dir.equals(ctx.home.root())) {
                ctx.home.create();
            } else {
                Perms.mkdirs(dir); // 755 whatever the umask: other users mustn't edit startup files
            }
            for (Path d : missing) {
                report.folder(d, true);
            }
        }
    }

    /** Sets auto_switch = true under [shell] in config.toml; true when that changed the file. */
    private static boolean turnOnAutoSwitch(Context ctx, Changes report) throws Exception {
        Path config = ctx.home.config();
        String shown = Changes.tilde(config.toString());
        boolean exists = Files.exists(config);
        ConfigWriter.Edit edit = ConfigWriter.set(config, exists ? TextFiles.text(config) : "",
                "shell", "auto_switch", "true");
        if (!edit.changed()) {
            ctx.out.println("auto_switch is already on in " + shown + "; nothing changed there");
        } else {
            createParent(ctx, config, report);
            TextFiles.write(config, edit.text(), true);
            report.file(config, !exists);
            ctx.out.println("turned on switching to a project's versions on cd: auto_switch = true under [shell] in "
                    + shown);
        }
        String env = ctx.env.get(Config.AUTO_SWITCH_ENV);
        if (env != null && !env.isBlank() && !Config.load(ctx.home, ctx.env).autoSwitch()) {
            report.note("warning: " + Config.AUTO_SWITCH_ENV + "=" + env + " is set and wins over config.toml; "
                    + "unset it for cd switching to work");
        }
        return edit.changed();
    }

    /** Login shells (macOS Terminal, ssh) read ~/.bash_profile, which may never load ~/.bashrc. */
    private static void bashLoginNote(Path userHome, Changes report) throws Exception {
        String name = profileWithoutBashrc(userHome);
        if (name != null) {
            boolean exists = Files.isRegularFile(userHome.resolve(name));
            report.note("login shells (ssh, macOS Terminal) read ~/" + name + (exists ? ", which doesn't load"
                    : ", which isn't there to load") + " ~/.bashrc; add to it:  [ -f ~/.bashrc ] && . ~/.bashrc");
        }
    }

    /**
     * The login profile bash reads (the first of ~/.bash_profile, ~/.bash_login, ~/.profile that
     * exists) when it doesn't load ~/.bashrc, so login shells (ssh, macOS Terminal) don't get the
     * hook; null when it does, or can't be read. A profile that sources another of these files
     * ({@code . ~/.profile}) loads ~/.bashrc when that one does.
     */
    static String profileWithoutBashrc(Path userHome) {
        for (String name : LOGIN_PROFILES) {
            if (Files.isRegularFile(userHome.resolve(name))) {
                Boolean loads = loadsBashrc(userHome, name, new HashSet<>());
                return loads == null || loads ? null : name;
            }
        }
        // none at all (macOS's default): a login shell reads only system files, not ~/.bashrc
        return ".bash_profile";
    }

    private static final List<String> LOGIN_PROFILES = List.of(".bash_profile", ".bash_login", ".profile");

    /** Whether {@code name} loads ~/.bashrc, itself or through another login profile; null when unreadable. */
    private static Boolean loadsBashrc(Path userHome, String name, Set<String> seen) {
        Path profile = userHome.resolve(name);
        if (!seen.add(name) || !Files.isRegularFile(profile)) {
            return false;
        }
        String text;
        try {
            // a commented-out ". ~/.bashrc" doesn't load it
            text = uncommented(Files.readString(profile, charsetOf(profile)));
        } catch (IOException e) {
            return null;
        }
        if (text.contains(".bashrc")) {
            return true;
        }
        for (String other : LOGIN_PROFILES) {
            // sourced (. ~/.profile, source "$HOME/.profile"), not merely named (PATH=$HOME/.profile.d/bin)
            if (Pattern.compile("(?:^|[\\s;&|({])(?:\\.|source)\\s+[\"']?(?:[^\\s\"';]*/)?" + Pattern.quote(other)
                    + "[\"']?(?![\\w.])", Pattern.MULTILINE).matcher(text).find()) {
                Boolean loads = loadsBashrc(userHome, other, seen);
                if (loads == null || loads) {
                    return loads;
                }
            }
        }
        return false;
    }

    /**
     * UTF-8, or Latin-1 for a startup file that isn't valid UTF-8 (an old comment with an accent),
     * as project files are read: read and written back in the same charset, so every byte jkit
     * doesn't change stays as it was (a byte-order mark too, read as the text's first character).
     */
    static Charset charsetOf(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return StandardCharsets.UTF_8;
        }
        return TextFiles.encoding(Files.readAllBytes(file)).charset();
    }

    /**
     * A start marker whose end marker is gone (edited by hand): jkit can't tell where its block
     * ends, so it neither adds a second one nor guesses what to take out.
     */
    private static void refuseUnterminated(String text, String shown, String shell, String flag) {
        int start = ShellRc.unterminatedStart(text);
        if (start > 0) {
            throw new JkitException("line " + start + " of " + shown + " starts jkit's block (" + ShellRc.START
                    + ") but no " + ShellRc.END + " line ends it; nothing changed",
                    "add a " + ShellRc.END + " line where the block's lines end, then run jkit hook " + shell + " " + flag
                            + " again",
                    "or delete the block's lines by hand");
        }
    }

    /** Takes out the block --install added, and nothing else. */
    static int uninstall(Context ctx, String shell, Path userHome) throws Exception {
        Path file = ShellRc.file(shell, ctx.env, userHome);
        String shown = Changes.tilde(file.toString());
        Charset charset = charsetOf(file);
        String text = Files.exists(file) ? Files.readString(file, charset) : "";
        refuseUnterminated(text, shown, shell, "--uninstall");
        ShellRc.Edit edit = ShellRc.remove(text);
        int manual = ShellRc.manualLine(edit.text());
        if (!edit.changed()) {
            ctx.out.println("jkit didn't add a hook to " + shown + "; nothing changed");
            if (manual > 0) {
                ctx.out.println("  line " + manual + " loads the jkit hook; jkit didn't add it, so remove it by hand");
            }
            return 0;
        }
        Changes report = new Changes(ctx);
        // fish's conf.d file is jkit's own; a ~/.bashrc or ~/.zshrc only when --install created it
        // (an empty ~/.zshrc a user made keeps zsh's first-run wizard away)
        boolean jkitsFile = shell.equals("fish") || ShellRc.createdByJkit(text);
        if (edit.text().isBlank() && jkitsFile && !Files.isSymbolicLink(file)) {
            Files.delete(file);
            report.fileDeleted(file);
        } else {
            AtomicFile.write(file, edit.text(), charset, true);
            report.file(file, false);
            if (Files.isSymbolicLink(file)) {
                report.note(shown + " is a link: the change went to " + Changes.tilde(file.toRealPath().toString()));
            }
        }
        ctx.out.println("removed the jkit hook from " + shown);
        if (manual > 0) {
            report.note("line " + manual + " still loads the jkit hook; jkit didn't add it, so remove it by hand");
        }
        report.note("open shells keep the hook until they exit");
        report.print(ctx.out);
        return 0;
    }

    /**
     * This binary's absolute path, for the hook to call: a tool's bin folder comes first on PATH
     * once it is active, and a {@code jkit} in it must not be what runs on every cd. A PATH entry that
     * leads to this binary is preferred (Homebrew's bin/jkit link outlives an upgrade; the Cellar path
     * doesn't). Null when unknown, or when running on a JVM (tests): the hook then looks jkit up on PATH.
     */
    static String self(Context ctx) {
        if (System.getProperty("org.graalvm.nativeimage.imagecode") == null) {
            return null;
        }
        try {
            Optional<String> command = ProcessHandle.current().info().command();
            if (command.isEmpty()) {
                return null;
            }
            Path real = Path.of(command.get()).toRealPath();
            String file = real.getFileName().toString();
            Path tools = ctx.home.root().toAbsolutePath().normalize();
            for (String dir : ctx.env.getOrDefault("PATH", "").split(File.pathSeparator)) {
                try {
                    Path entry = Path.of(dir);
                    if (!entry.isAbsolute() || entry.normalize().startsWith(tools)) {
                        continue;
                    }
                    Path candidate = entry.resolve(file);
                    if (Files.exists(candidate) && Files.isSameFile(candidate, real)) {
                        return candidate.toString();
                    }
                } catch (InvalidPathException | IOException e) {
                    // not usable: the next entry
                }
            }
            return real.toString();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
