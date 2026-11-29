package dev.jkit.cli;

import dev.jkit.core.Fs;
import dev.jkit.core.Installed;
import dev.jkit.core.ShellEnv;
import dev.jkit.core.ToolState;
import dev.jkit.core.ToolStates;
import dev.jkit.model.JkitException;
import dev.jkit.model.Perms;
import dev.jkit.model.ShellQuote;
import dev.jkit.model.Tool;
import dev.jkit.model.ToolSpec;
import dev.jkit.model.Vendor;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(name = "remove", description = {"Removes installed versions.",
        "Refuses anything global, chosen in this shell or used by a running program",
        "(a java, a Gradle daemon) without --force. Running programs are found by the",
        "paths in their command lines (and, on Linux, their folders): a best effort.",
        "Warns, but doesn't refuse, when the project file here pins it.",
        "",
        "  jkit remove jdk@17.0.12 temurin",
        "  jkit remove jdk@17 --all         every installed 17 from the default vendor"})
final class RemoveCommand implements Callable<Integer> {

    @Parameters(index = "0", paramLabel = "<tool>@<version>", converter = ToolSpecConverter.class, completionCandidates = Candidates.Tools.class)
    ToolSpec spec;

    @Parameters(index = "1", arity = "0..1", paramLabel = "<vendor>", completionCandidates = Candidates.Vendors.class)
    String vendorText;

    @Option(names = "--all", description = "Remove every match.")
    boolean all;

    @Option(names = "--fx", description = "Remove JavaFX builds. Without it, plain builds are removed first.")
    boolean fx;

    @Option(names = "--force", description = "Remove even if global, active in this shell or in use by a running program.")
    boolean force;

    @CommandLine.Mixin
    JsonOut.Flag json = new JsonOut.Flag();

    @Override
    public Integer call() throws Exception {
        return run(Context.local());
    }

    int run(Context ctx) throws Exception {
        spec = Resolve.lts(ctx, spec, vendorText, fx);
        Vendor vendor = Resolve.vendor(ctx, spec, vendorText);
        List<Installed> matches = Resolve.installed(ctx, spec, vendor, vendorText, fx, "remove");
        String vendorSuffix = (vendor == null ? "" : " " + vendor) + (fx ? " --fx" : "");
        if (matches.size() > 1 && !all) {
            List<String> hints = new ArrayList<>();
            for (Installed i : matches) {
                List<String> notes = ListCommand.notes(ctx, i);
                hints.add(i.version() + (notes.isEmpty() ? "" : "   (" + String.join(", ", notes) + ")"));
            }
            hints.add("remove one:  jkit remove " + spec.tool() + "@" + matches.getLast().version() + vendorSuffix);
            // --all refuses a global or active one too, unless --force
            boolean inUse = false;
            for (Installed i : matches) {
                inUse |= !ListCommand.notes(ctx, i).isEmpty();
            }
            hints.add("remove all:  jkit remove " + spec + vendorSuffix + " --all" + (inUse && !force ? " --force" : ""));
            throw new JkitException(spec + vendorSuffix + " matches " + matches.size() + " installed builds",
                    hints.toArray(String[]::new));
        }
        // check every match first, so a refusal really means nothing was removed
        if (!force) {
            for (Installed i : matches) {
                List<String> notes = ListCommand.notes(ctx, i);
                if (!notes.isEmpty()) {
                    List<String> hints = new ArrayList<>();
                    List<String> uses = new ArrayList<>();
                    boolean global = false;
                    for (String note : notes) {
                        // "global graalvm" and "graalvm in this shell" name the graalvm tool, not jdk
                        String t = note.contains("graalvm") ? "graalvm" : i.tool().id();
                        if (note.startsWith("global")) {
                            global = true;
                            uses.add("the global " + t);
                            hints.add("make another version the default first: jkit use " + t + "@<version> --global");
                            hints.add("or clear the default: jkit reset " + t + " --global");
                        } else {
                            uses.add("this shell's " + t + " (chosen with jkit use)");
                            hints.add("stop using it in this shell: jkit reset " + t);
                        }
                    }
                    hints.add(global ? "or remove it anyway (the global link goes too): add --force"
                            : "or remove it anyway: add --force");
                    throw new JkitException(i.tool() + " " + i.label() + " is " + String.join(" and ", uses)
                            + "; nothing removed", hints.toArray(String[]::new));
                }
            }
        }
        if (!force) {
            // as prune does: a running java, Gradle daemon or mvn would lose its files (on Windows
            // the folder can't even be moved away while it runs)
            Map<Path, PruneCommand.User> used = PruneCommand.inUseHomes(ctx,
                    matches.stream().map(Installed::home).toList());
            for (Installed i : matches) {
                PruneCommand.User user = used.get(i.home());
                if (user != null) {
                    boolean gradle = user.command() != null && user.command().contains("gradle")
                            || i.tool() == Tool.GRADLE;
                    throw new JkitException(i.tool() + " " + i.label() + ": " + PruneCommand.usedBy(user)
                            + "; nothing removed", "stop it first" + (gradle ? " (a Gradle daemon: gradle --stop)" : ""),
                            "or remove it anyway: add --force");
                }
            }
        }
        List<Object> removed = new ArrayList<>();
        List<Object> changes = new ArrayList<>();
        ToolStates.Result here = StatusCommand.read(ctx, Path.of("").toAbsolutePath());
        for (Installed i : matches) {
            removed.add(JsonOut.installed(ctx, i));
            // not while an install of it runs (lock), nor while a link is pointed at it (linkLock)
            try (var _ = ctx.store.lock(); var _ = ctx.store.linkLock()) {
                changes.addAll(remove(ctx, i, here, json.json ? ctx.err : ctx.out).json());
            } catch (PartialFailure e) {
                changes.addAll(e.changes()); // this one's folder is gone, though a link step failed
                throw new PartialFailure(e, changes);
            } catch (Exception e) {
                if (changes.isEmpty()) {
                    throw e;
                }
                throw new PartialFailure(Errors.describe(e), changes); // the earlier ones are gone
            }
        }
        Changes after = new Changes(ctx);
        if (matches.stream().anyMatch(i -> i.tool() == Tool.JDK)) {
            ToolchainsCommand.refresh(ctx, after);
        }
        CurrentLinks.refresh(ctx, after);
        after.print(json.json ? ctx.err : ctx.out);
        changes.addAll(after.json());
        if (json.json) {
            Map<String, Object> doc = JsonOut.document();
            doc.put("removed", removed);
            doc.put("changes", changes);
            ctx.out.println(JsonOut.write(doc));
        }
        return 0;
    }

    /** Removes one install and its global links; prints and returns what changed. */
    static Changes remove(Context ctx, Installed i, ToolStates.Result here, PrintStream say)
            throws IOException {
        Changes removedLinks = new Changes(ctx);
        Perms.mkdirs(ctx.home.tmp());
        Path trashDir = Files.createTempDirectory(ctx.home.tmp(), "remove-");
        Path trash = trashDir.resolve(i.id());
        try {
            // one rename first: if anything holds the folder open (Windows), nothing is touched
            try {
                Files.move(i.home(), trash, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException crossDisk) {
                // tools/ on another disk than tmp/: set it aside next to itself instead
                Files.deleteIfExists(trashDir);
                trashDir = Files.createTempDirectory(i.home().getParent(), ".remove-");
                trash = trashDir.resolve(i.id());
                Files.move(i.home(), trash, StandardCopyOption.ATOMIC_MOVE);
            }
        } catch (IOException e) {
            Files.deleteIfExists(trashDir);
            if (e instanceof AccessDeniedException && !ctx.platform.isWindows()) {
                throw new JkitException("permission denied moving " + i.home(),
                        "check the folder's owner: ls -ld " + ShellQuote.quote("bash", i.home().getParent().toString()));
            }
            throw new JkitException("can't remove " + i.tool() + " " + i.label() + ": " + e.getMessage(),
                    ctx.platform.isWindows()
                            ? "something may have it open (IDE or Gradle daemon?): try gradle --stop, then run this again"
                            : "check the folder's permissions, then run this again");
        }
        removedLinks.folder(i.home(), false);
        try {
            Fs.deleteRecursively(trash.getParent());
        } catch (IOException e) {
            // the install is already out of tools/: finish the links below, and let the next
            // install (which clears tmp/) or doctor deal with what is left
            removedLinks.note("warning: couldn't delete " + Changes.tilde(trash.getParent().toString()) + " ("
                    + e.getMessage() + "); the next jkit install cleans it up");
        }
        try {
            unlink(ctx, i, removedLinks);
        } catch (IOException | RuntimeException e) {
            // the folder is already gone: the error must say so, with any links removed before it
            removedLinks.print(say);
            JkitException why = Errors.describe(e);
            throw new PartialFailure(new JkitException(why.exitCode(), "removed " + i.tool() + " " + i.label()
                    + ", but couldn't remove its global link: " + why.getMessage(),
                    why.hints().toArray(String[]::new)), removedLinks.json());
        }
        for (Tool t : Tool.values()) {
            String shell = ctx.env.get(ShellEnv.stateVariable(t));
            if (t.storeTool() == i.tool() && shell != null && Fs.same(Fs.path(shell), i.home())) {
                removedLinks.note("this shell's " + t.homeVariable() + " still points at the removed folder: jkit reset " + t);
            }
            String project = ctx.env.get(ShellEnv.projectVariable(t));
            if (t.storeTool() == i.tool() && (shell == null || shell.isBlank()) && project != null
                    && Fs.same(Fs.path(project), i.home())) {
                removedLinks.note("this shell's " + t.homeVariable() + " still points at the removed folder "
                        + "(applied from a project file): jkit sync to install it again, or jkit reset " + t);
            }
        }
        for (ToolState s : here.tools()) {
            if (s.pinInstall() != null && Fs.same(s.pinInstall().home(), i.home())) {
                removedLinks.note("warning: " + ProjectShell.pinFile(here.project(), s.pin().tool())
                        + " here pins " + StatusCommand.pinText(s.pin()) + ", which this was: jkit sync installs it again");
            }
        }
        say.println("removed " + i.tool() + " " + i.label());
        removedLinks.print(say);
        return removedLinks;
    }

    /** Removes the global links to the removed install. */
    private static void unlink(Context ctx, Installed i, Changes removedLinks) throws IOException {
        for (Tool t : Tool.values()) {
            Path link = ctx.home.global(t);
            Path target = ctx.os.readLink(link);
            if (t.storeTool() == i.tool() && Fs.same(target, i.home())) {
                ctx.os.removeLink(link);
                removedLinks.link(link, null);
                removedLinks.note("warning: there is no global " + t + " any more");
            }
        }
    }
}
