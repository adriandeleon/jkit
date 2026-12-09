package dev.jkit.cli;

import dev.jkit.core.Installed;
import dev.jkit.core.Store;
import dev.jkit.core.Toolchains;
import dev.jkit.core.Toolchains.BuildTool;
import dev.jkit.core.Toolchains.Op;
import dev.jkit.core.Toolchains.Plan;
import dev.jkit.model.JkitException;
import dev.jkit.model.Tool;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

@Command(name = "toolchains",
        description = {"Lists jkit's JDKs in Maven's and Gradle's toolchains files.",
                "Without --maven or --gradle, only shows whether they do. Once a file has jkit's",
                "entries, install, upgrade, remove, prune and sync keep them current. Entries",
                "of your own stay as they are. Never uses the network.",
                "",
                "  jkit toolchains                   what ~/.m2 and ~/.gradle list",
                "  jkit toolchains --maven           write ~/.m2/toolchains.xml",
                "  jkit toolchains --gradle          write ~/.gradle/gradle.properties",
                "  jkit toolchains --maven --remove  take jkit's entries out again"})
final class ToolchainsCommand implements Callable<Integer> {

    @Option(names = "--maven", description = "Write jkit's JDKs to ~/.m2/toolchains.xml.")
    boolean maven;

    @Option(names = "--gradle", description = "Write jkit's JDKs to gradle.properties in GRADLE_USER_HOME "
            + "(default ~/.gradle).")
    boolean gradle;

    @Option(names = {"-n", "--dry-run"}, description = "Show what would change; change nothing.")
    boolean dryRun;

    @Option(names = "--remove", description = "Take jkit's entries out of the files named.")
    boolean remove;

    @Mixin
    JsonOut.Flag json = new JsonOut.Flag();

    @Override
    public Integer call() throws Exception {
        return run(Context.local());
    }

    int run(Context ctx) throws Exception {
        List<BuildTool> named = new ArrayList<>();
        if (maven) {
            named.add(BuildTool.MAVEN);
        }
        if (gradle) {
            named.add(BuildTool.GRADLE);
        }
        if (remove && named.isEmpty()) {
            throw new JkitException(CommandLine.ExitCode.USAGE, "--remove needs --maven, --gradle or both", "e.g. jkit toolchains --maven --remove");
        }
        Op op = named.isEmpty() ? null : remove ? Op.REMOVE : Op.WRITE;
        PrintStream say = json.json ? ctx.err : ctx.out;
        Path userHome = HookCommand.userHome(ctx);
        Changes report = new Changes(ctx);
        List<Plan> plans = new ArrayList<>();
        List<Installed> jdks;
        // under the link lock, as installs move folders in and out under it: the list written is
        // the one on disk, even with another jkit installing at the same time
        try (Store.Lock _ = op == null || dryRun || !Files.isDirectory(ctx.home.root()) ? () -> { } : ctx.store.linkLock()) {
            jdks = jdks(ctx);
            for (BuildTool tool : op == null ? List.of(BuildTool.values()) : named) {
                Path file = Toolchains.file(tool, ctx.env, userHome);
                Plan plan = Toolchains.plan(tool, file, jdks, ctx.home.tools(Tool.JDK), op);
                plans.add(plan);
                if (op != null && !dryRun) {
                    write(plan, report);
                }
            }
        }
        for (Plan plan : plans) {
            say.println(op == null ? shown(plan) : op == Op.REMOVE ? removed(plan) : written(plan));
            if (dryRun && op == Op.WRITE) {
                // what the file would list: Maven's leaves early-access JDKs out, Gradle's keeps them
                for (Installed jdk : plan.jdks()) {
                    say.println("  " + jdk.label() + "  " + Changes.tilde(jdk.home().toString()));
                }
            }
            for (String warning : plan.warnings()) {
                say.println("  warning: " + Changes.tilde(warning));
            }
        }
        if (jdks.isEmpty() && op != Op.REMOVE) {
            // only a file jkit writes (--maven, --gradle) gets the JDKs installed from then on
            say.println(op == Op.WRITE ? "no JDK installed yet; jkit adds each one you install: jkit install jdk"
                    : "no JDK installed yet: jkit install jdk");
        }
        report.print(say);
        if (json.json) {
            Map<String, Object> doc = JsonOut.document();
            doc.put("dryRun", dryRun);
            doc.put("op", op == null ? "show" : op == Op.REMOVE ? "remove" : "write");
            List<Object> list = new ArrayList<>();
            for (Installed jdk : jdks) {
                list.add(JsonOut.installed(ctx, jdk));
            }
            doc.put("jdks", list);
            List<Object> files = new ArrayList<>();
            for (Plan plan : plans) {
                files.add(JsonOut.fields("buildTool", plan.tool().id(), "file", plan.file(), "exists", plan.exists(),
                        "managed", plan.managed(), "current", current(plan),
                        "action", op == null ? "none" : op == Op.REMOVE && plan.changes() ? "remove" : plan.action(),
                        "warnings", plan.warnings()));
            }
            doc.put("files", files);
            doc.put("changes", report.json());
            doc.put("notes", report.notes());
            ctx.out.println(JsonOut.write(doc));
        }
        return 0;
    }

    /**
     * The installed JDKs (GraalVM ones included), in the order the build tools should try them:
     * config.toml's default vendor first, not one shell's JKIT_JDK_VENDOR, since the files are the
     * machine's (as the links in current/ are), and doctor in another shell would call them stale.
     */
    static List<Installed> jdks(Context ctx) throws IOException {
        return Toolchains.order(ctx.store.list(Tool.JDK), CurrentLinks.fileConfig(ctx).defaultVendor(Tool.JDK));
    }

    /** Whether the file has jkit's entries and they list exactly the installed JDKs. */
    private static boolean current(Plan plan) {
        return plan.managed() && plan.after() != null && plan.after().equals(plan.before());
    }

    private static void write(Plan plan, Changes report) throws IOException {
        if (!plan.changes()) {
            return;
        }
        Path dir = plan.file().toAbsolutePath().getParent();
        boolean newDir = dir != null && !Files.exists(dir);
        Toolchains.apply(plan);
        if (newDir) {
            report.folder(dir, true);
        }
        report.file(plan.file(), !plan.exists());
    }

    private String shown(Plan plan) {
        String name = Changes.tilde(plan.file().toString());
        String label = String.format("%-8s", plan.tool().id());
        String count = count(plan.jdks().size());
        String fix = "jkit toolchains " + plan.tool().flag();
        if (!plan.exists()) {
            return label + name + " isn't there; to list jkit's " + count + " in it: " + fix;
        }
        if (!plan.managed()) {
            return label + name + " has no entries jkit keeps current; to add jkit's " + count + ": " + fix;
        }
        if (current(plan)) {
            return label + name + " lists jkit's " + count + ", up to date";
        }
        return label + name + " lists jkit's JDKs, but not the ones installed now; update it: " + fix;
    }

    private String written(Plan plan) {
        String name = Changes.tilde(plan.file().toString());
        String count = count(plan.jdks().size());
        if (!plan.changes()) {
            return name + " already lists jkit's " + count;
        }
        return (dryRun ? "would write jkit's " : "wrote jkit's ") + count + " to " + name
                + (plan.exists() ? "" : dryRun ? " (a new file)" : "");
    }

    private String removed(Plan plan) {
        String name = Changes.tilde(plan.file().toString());
        if (!plan.exists()) {
            return name + " isn't there; nothing to remove";
        }
        if (!plan.changes()) {
            return name + " has no entries of jkit's";
        }
        return (dryRun ? "would remove jkit's entries from " : "removed jkit's entries from ") + name;
    }

    static String count(int n) {
        return n == 1 ? "1 JDK" : n + " JDKs";
    }

    /**
     * Brings the toolchains files that have jkit's entries up to date with what is installed now,
     * for the commands that add or remove JDKs; files without jkit's marker aren't touched. Every
     * file written goes into {@code report}; a file jkit can't update is a warning there, not a
     * failure of the command, whose install or removal is done either way.
     */
    static void refresh(Context ctx, Changes report) {
        if (!Files.isDirectory(ctx.home.root())) {
            return;
        }
        Path userHome;
        try {
            userHome = HookCommand.userHome(ctx);
        } catch (JkitException e) {
            return; // no home folder, so no ~/.m2 or ~/.gradle either
        }
        try (Store.Lock _ = ctx.store.linkLock()) {
            List<Installed> jdks = jdks(ctx);
            for (BuildTool tool : BuildTool.values()) {
                Path file = Toolchains.file(tool, ctx.env, userHome);
                try {
                    if (!Files.isRegularFile(file)) {
                        continue;
                    }
                    Plan plan = Toolchains.plan(tool, file, jdks, ctx.home.tools(Tool.JDK), Op.WRITE);
                    if (plan.managed()) {
                        write(plan, report);
                    }
                } catch (IOException | RuntimeException e) {
                    report.note("warning: could not update " + Changes.tilde(file.toString()) + ": " + message(e)
                            + "; once fixed: jkit toolchains " + tool.flag());
                }
            }
        } catch (IOException | RuntimeException e) {
            report.note("warning: could not update the toolchains files: " + message(e));
        }
    }

    /**
     * For a dry run that would add or remove JDKs: a note per toolchains file with jkit's entries,
     * which the real run would update.
     */
    static void wouldRefresh(Context ctx, Changes report) {
        Path userHome;
        try {
            userHome = HookCommand.userHome(ctx);
        } catch (JkitException e) {
            return;
        }
        for (BuildTool tool : BuildTool.values()) {
            Path file = Toolchains.file(tool, ctx.env, userHome);
            try {
                if (Files.isRegularFile(file) && Toolchains.plan(tool, file, List.of(), ctx.home.tools(Tool.JDK), null).managed()) {
                    report.note("would update " + Changes.tilde(file.toString()) + ", which lists jkit's JDKs");
                }
            } catch (IOException | RuntimeException e) {
                // the real run says what is wrong with it
            }
        }
    }

    private static String message(Exception e) {
        if (e instanceof AccessDeniedException) {
            return "permission denied";
        }
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
