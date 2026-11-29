package dev.jkit.cli;

import dev.jkit.core.Fs;
import dev.jkit.core.Installed;
import dev.jkit.core.Installer;
import dev.jkit.core.ShellEnv;
import dev.jkit.core.Store;
import dev.jkit.model.JkitException;
import dev.jkit.model.Tool;
import dev.jkit.model.ToolSpec;
import dev.jkit.model.Vendor;
import dev.jkit.model.Version;
import dev.jkit.model.Visible;
import dev.jkit.sources.Artifact;
import dev.jkit.sources.FoojaySource;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * Brings each installed release line up to its newest build: JDK 21 temurin 21.0.5 → 21.0.9,
 * Maven 3.9.9 → 3.9.11, Gradle 8.10 → 8.14.3. A line is a JDK's major version, but Maven's and
 * Gradle's major.minor: their minor releases change behaviour and drop features (Maven 3.9 → 3.10,
 * Gradle 8.14 → 9.0 is a major), so 3.9.9 never becomes 3.10.2 behind the user's back. sbt's line
 * is its major: every sbt 1.x reads a build's own project/build.properties and runs that version,
 * so the installed sbt is only the launcher. Older builds stay installed; a global link that
 * pointed at the line's newest build moves to the new one.
 */
@Command(name = "upgrade",
        description = {"Installs the newest build within each installed release.",
                "A release is the same major for JDKs and sbt, and the same major.minor",
                "for Maven and Gradle.",
                "A global default that pointed at the old build moves to the new one.",
                "Old builds stay (jkit remove them).",
                "",
                "  jkit upgrade --dry-run   what would change (21.0.5 → 21.0.9, 3.9.9 → 3.9.11)",
                "  jkit upgrade jdk"})
final class UpgradeCommand implements Callable<Integer> {

    /**
     * One release line: a store tool, its release ({@code 21} for a JDK, {@code 3.9} for Maven) and
     * (for JDKs) a vendor and JavaFX or not.
     */
    record Line(Tool tool, String release, Vendor vendor, boolean fx) {
        /** The tool as the user names it: graalvm for GraalVM-based JDKs. */
        Tool userTool() {
            return tool == Tool.JDK && vendor != null && vendor.isGraalVmBased() ? Tool.GRAALVM : tool;
        }

        int major() {
            return Version.parse(release).part(0);
        }

        @Override
        public String toString() {
            return userTool() + "@" + release + (vendor == null ? "" : " " + vendor.name()) + (fx ? " --fx" : "");
        }
    }

    /** The release line {@code version} of {@code tool} belongs to: {@code 21}, or {@code 3.9} for Maven and Gradle. */
    static String release(Tool tool, Version version) {
        return tool == Tool.MAVEN || tool == Tool.GRADLE ? version.part(0) + "." + version.part(1)
                : Integer.toString(version.part(0));
    }

    @Parameters(index = "0", arity = "0..1", paramLabel = "[tool[@major]]", converter = ToolSpecConverter.class,
            completionCandidates = Candidates.Tools.class, description = "Only this tool (and major). Default: everything.")
    ToolSpec spec;

    @Parameters(index = "1", arity = "0..1", paramLabel = "<vendor>", completionCandidates = Candidates.Vendors.class)
    String vendorText;

    @Option(names = "--fx", description = "Treat JDKs as JavaFX builds. Only needed for installs made before jkit recorded JavaFX.")
    boolean fx;

    @Option(names = "--allow-unverified",
            description = "Install upgrades even when a download has no published checksum, or its publisher's signature can't be checked.")
    boolean allowUnverified;

    @Option(names = "--pre", description = "Allow pre-releases.")
    boolean pre;

    @Option(names = {"-n", "--dry-run"}, description = "Show what would be upgraded; install nothing.")
    boolean dryRun;

    @Mixin
    JsonOut.Flag jsonFlag = new JsonOut.Flag();

    @Mixin
    Options options;

    @Override
    public Integer call() throws Exception {
        return run(options.context());
    }

    int run(Context ctx) throws Exception {
        spec = Resolve.lts(ctx, spec, vendorText, fx);
        Map<Line, List<Installed>> lines = lines(ctx);
        boolean json = jsonFlag.json;
        PrintStream say = json ? ctx.err : ctx.out;
        if (lines.isEmpty() && spec != null && vendorText != null) {
            // Nothing matched: a typo (zuluu) should say so, as jkit install does, not look up to date.
            try {
                Resolve.knownVendor(ctx, spec, vendorText);
            } catch (IOException e) {
                // unreachable: the plain message below still applies
            } catch (JkitException e) {
                if (!e.getMessage().startsWith("--offline")) {
                    throw e; // foojay answered: not a vendor it knows
                }
            }
        }
        if (lines.isEmpty() && !json) {
            ctx.out.println(spec == null ? "nothing installed yet · try: jkit install jdk@21 (jkit search jdk lists the others)"
                    : "no installed " + spec + (vendorText == null ? "" : " " + vendorText) + " to upgrade");
            return 0;
        }
        Changes lists = new Changes(ctx); // the cached files written to check the lines: the top-level changes
        List<Object> rows = new ArrayList<>();
        int failures = 0;
        int available = 0;
        for (Map.Entry<Line, List<Installed>> entry : lines.entrySet()) {
            Map<String, Object> row = upgrade(ctx, say, lists, entry.getKey(), entry.getValue());
            rows.add(row);
            if ("failed".equals(row.get("status"))) {
                failures++;
            } else if ("available".equals(row.get("status"))) {
                available++;
            }
        }
        // version lists fetched to check the lines (the upgrades report their own changes)
        lists.disk();
        if (!lists.isEmpty()) {
            say.println("checked for newer builds");
            lists.print(say);
        }
        if (json) {
            Map<String, Object> doc = JsonOut.document();
            doc.put("dryRun", dryRun);
            doc.put("lines", rows);
            doc.put("changes", lists.json());
            ctx.out.println(JsonOut.write(doc));
        } else if (dryRun && available > 0) {
            ctx.out.println("run without --dry-run to install");
        }
        return failures == 0 ? 0 : 1;
    }

    /**
     * One release line, for text and {@code --json} alike: {@code status} up-to-date, available
     * (dry run), upgraded or failed, the installed {@code from} build, the newest {@code to} build,
     * and on failure an {@code error}. A failure on one line never stops the others, so what
     * earlier lines changed is always reported. Version lists fetched to find the newest build go
     * to {@code lists}, not to this line's changes.
     */
    private Map<String, Object> upgrade(Context ctx, PrintStream say, Changes lists, Line line,
                                        List<Installed> installs) {
        Installed newest = installs.getFirst();
        Map<String, Object> row = JsonOut.fields(
                "tool", line.userTool().id(),
                "major", line.major(),
                "release", line.release(),
                "vendor", line.vendor() == null ? null : line.vendor().name(),
                "fx", line.fx(),
                "from", newest.version().raw(),
                "to", null,
                "status", null);
        try {
            Artifact artifact = resolve(ctx, line);
            lists.disk(); // the lists fetched so far go to the top level, not to this line's install
            row.put("to", artifact.version().raw());
            // an install filed under a version foojay garbled (graalvm-ce 25.4.4.1, from v0.6.0)
            // sorts above every real 25: it's older than any real build, not newer
            boolean garbled = newest.vendor() != null
                    && !FoojaySource.plausible(newest.vendor().foojayName(), newest.version());
            if (!garbled && artifact.version().compareTo(newest.version()) <= 0
                    || ctx.store.contains(line.tool(), artifact.version(), artifact.vendor(), artifact.fx())) {
                row.put("to", newest.version().raw());
                row.put("status", "up-to-date");
                String global = olderGlobal(ctx, line, installs, newest, newest.version());
                say.println(line + " is up to date (" + newest.version() + ")"
                        + (global == null ? "" : "; " + global));
                return row;
            }
            if (dryRun) {
                row.put("status", "available");
                say.println(line + ": " + newest.version() + " → " + artifact.version());
                return row;
            }
            Installer.Result result = InstallCommand.download(ctx, artifact, allowUnverified,
                    "jkit upgrade " + line.userTool() + " --allow-unverified");
            // not fresh: another jkit (an install, a sync) put the build there while this one waited
            // for the lock. Then it's up to date, but the global link and toolchains may still name
            // the old build, so they move all the same.
            boolean byOther = !result.fresh();
            row.put("status", byOther ? "up-to-date" : "upgraded");
            row.put("verified", result.verified());
            row.put("signedBy", result.signedBy());
            row.put("notes", result.notes());
            row.put("path", result.installed().home());
            Changes changes = InstallCommand.installed(ctx, result);
            try {
                moveLinks(ctx, changes, line, newest, result.installed().home());
            } catch (Exception e) {
                // the new build is installed either way: say so, and what is still to do
                JkitException je = Errors.describe(e);
                changes.note("warning: couldn't move the global link to the new build: "
                        + Visible.of(je.getMessage()) + "; to do it yourself: jkit use " + line.userTool()
                        + "@" + artifact.version() + (line.vendor() == null ? "" : " " + line.vendor().name())
                        + (line.fx() ? " --fx" : "") + " --global");
            }
            String global = olderGlobal(ctx, line, installs, newest, artifact.version());
            if (global != null) {
                changes.note(global);
            }
            changes.note("the old build stays: jkit remove " + line.userTool() + "@" + newest.version()
                    + (line.vendor() == null ? "" : " " + line.vendor().name()) + (line.fx() ? " --fx" : ""));
            if (line.tool().storeTool() == Tool.JDK) {
                ToolchainsCommand.refresh(ctx, changes);
            }
            CurrentLinks.refresh(ctx, changes);
            row.put("changes", changes.json());
            say.println(byOther ? line + " is up to date (" + artifact.version() + ", installed by another jkit just now)"
                    : "upgraded " + line + ": " + newest.version() + " → " + artifact.version());
            changes.print(say);
        } catch (Exception e) {
            JkitException je = Errors.describe(e);
            row.put("status", "failed");
            row.put("error", JsonOut.fields("message", je.getMessage(), "hints", List.copyOf(je.hints())));
            ctx.err.println("warning: " + line + ": " + Visible.of(je.getMessage()));
            je.hints().forEach(h -> ctx.err.println("  " + h));
        }
        return row;
    }

    /**
     * What to say when a global link points at an older build of {@code line} than its newest,
     * which upgrade leaves alone: {@code the global maven is 3.9.5: jkit use maven@3.9.9 --global},
     * with {@code to} as the version to switch to. Null when no global points at an older build.
     */
    private static String olderGlobal(Context ctx, Line line, List<Installed> installs, Installed newest, Version to) {
        for (Tool t : Tool.values()) {
            if (t.storeTool() != line.tool()) {
                continue;
            }
            Path target;
            try {
                target = ctx.os.readLink(ctx.home.global(t));
            } catch (IOException | RuntimeException e) {
                continue;
            }
            if (target == null || Fs.same(target, newest.home())) {
                continue;
            }
            for (Installed i : installs) {
                if (Fs.same(target, i.home())) {
                    return "the global " + t + " is " + i.version() + ": jkit use " + line.userTool() + "@" + to
                            + (line.vendor() == null ? "" : " " + line.vendor().name()) + (line.fx() ? " --fx" : "")
                            + " --global";
                }
            }
        }
        return null;
    }

    /** Installed builds grouped by release line, each newest first, lines in store order. */
    Map<Line, List<Installed>> lines(Context ctx) throws Exception {
        List<Tool> tools = spec == null ? List.of(Tool.JDK, Tool.MAVEN, Tool.GRADLE, Tool.SBT) : List.of(spec.tool());
        Vendor vendor = spec == null
                ? (vendorText == null ? null : Vendor.of(vendorText))
                : (vendorText == null ? null : Resolve.vendor(ctx, spec, vendorText));
        Map<Line, List<Installed>> lines = new LinkedHashMap<>();
        for (Tool tool : tools) {
            for (Installed i : ctx.store.list(tool)) {
                if (vendor != null && !vendor.equals(i.vendor())) {
                    continue;
                }
                if (spec != null && spec.version() != null && !i.version().matches(spec.version())) {
                    continue; // maven@3 is every 3.x line, maven@3.9 only that one
                }
                if (i.version().isPreRelease() && !pre) {
                    continue; // an early-access line has no GA build to move to
                }
                lines.computeIfAbsent(new Line(i.tool(), release(i.tool(), i.version()), i.vendor(),
                        i.tool() == Tool.JDK && (i.fx() || fx)), k -> new ArrayList<>())
                        .add(i);
            }
        }
        return lines;
    }

    private Artifact resolve(Context ctx, Line line) throws Exception {
        String release = line.release();
        return switch (line.tool()) {
            case JDK, GRAALVM -> ctx.foojay().resolve(line.userTool(), release, line.vendor(), ctx.platform, line.fx(), pre);
            case MAVEN -> ctx.maven().resolve(release, pre);
            case GRADLE -> ctx.gradle().resolve(release, pre);
            case SBT -> ctx.sbt().resolve(release, pre);
        };
    }

    /** Moves global links that pointed at the line's previous newest build, recording them; hints for this shell. */
    private static void moveLinks(Context ctx, Changes changes, Line line, Installed previous, Path newHome) throws Exception {
        for (Tool t : Tool.values()) {
            if (t.storeTool() != line.tool()) {
                continue;
            }
            Path link = ctx.home.global(t);
            // read and moved under the link lock: a jkit use --global in between must not be undone
            boolean moved = false;
            try (var _ = ctx.store.linkLock()) {
                Path target = ctx.os.readLink(link);
                if (target != null && Fs.same(target, previous.home())
                        && Files.isRegularFile(newHome.resolve(Store.MARKER), LinkOption.NOFOLLOW_LINKS)) {
                    ctx.os.pointLink(link, newHome);
                    moved = true;
                }
            }
            if (moved) {
                changes.link(link, newHome);
            }
            String shell = ctx.env.get(ShellEnv.stateVariable(t));
            if (shell != null && Fs.same(Fs.path(shell), previous.home())) {
                changes.note("this shell still uses the old build: jkit use " + t + "@" + line.release()
                        + (line.vendor() == null ? "" : " " + line.vendor().name()) + (line.fx() ? " --fx" : ""));
            }
        }
    }
}
