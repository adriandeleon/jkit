package dev.jkit.cli;

import dev.jkit.core.Installed;
import dev.jkit.core.Store;
import dev.jkit.model.JkitException;
import dev.jkit.model.SdkmanIds;
import dev.jkit.model.Tool;
import dev.jkit.model.ToolSpec;
import dev.jkit.model.Vendor;
import dev.jkit.model.Version;
import dev.jkit.sources.FoojaySource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import picocli.CommandLine;

/** Vendor and installed-version rules shared by install, use and remove. */
final class Resolve {
    private Resolve() { }

    /**
     * {@code jdk@lts} as a feature release: online, the newest GA LTS foojay lists; offline (use,
     * exec, remove, upgrade), the newest LTS release installed. Any other spec is returned as is.
     */
    static ToolSpec lts(Context ctx, ToolSpec spec, boolean online) throws Exception {
        return lts(ctx, spec, online, null, false);
    }

    /**
     * {@link #lts(Context, ToolSpec, boolean)}; online with a {@code vendor}, the newest LTS release
     * that vendor has a GA build of for this platform (and {@code fx}): a vendor that hasn't
     * shipped the newest LTS yet gets its own newest, not an install that can't work.
     */
    static ToolSpec lts(Context ctx, ToolSpec spec, boolean online, Vendor vendor, boolean fx) throws Exception {
        if (spec == null || !spec.isLts()) {
            return spec;
        }
        if (online && vendor != null) {
            // one request, cached and the same that install makes for a version-less spec
            Integer major = newestLts(ctx.foojay().newestPerVendorAndMajor(ctx.platform, fx), vendor);
            if (major == null) {
                throw new JkitException(vendor + " has no LTS " + spec.tool() + (fx ? " with JavaFX" : "")
                        + " build for " + ctx.platform, "see what it has: jkit search " + spec.tool().id() + " "
                        + vendor.name() + (fx ? " --fx" : ""));
            }
            return new ToolSpec(spec.tool(), String.valueOf(major));
        }
        if (online) {
            for (FoojaySource.Major m : ctx.foojay().majors()) {
                if (m.isLts()) {
                    return new ToolSpec(spec.tool(), String.valueOf(m.major()));
                }
            }
            throw new JkitException("foojay lists no LTS release");
        }
        return lts(ctx, spec, null, false);
    }

    /**
     * The newest LTS major among {@code vendor}'s GA builds, by foojay's term of support (the
     * usual LTS majors when it gives none); null when it has none.
     */
    static Integer newestLts(List<FoojaySource.Pkg> builds, Vendor vendor) {
        Integer newest = null;
        for (FoojaySource.Pkg p : builds) {
            String term = p.termOfSupport() == null ? "" : p.termOfSupport();
            boolean lts = term.isEmpty() ? ToolSpec.isLtsMajor(p.major()) : term.equalsIgnoreCase("lts");
            if (p.vendor().equals(vendor) && lts && !p.version().isPreRelease() && (newest == null || p.major() > newest)) {
                newest = p.major();
            }
        }
        return newest;
    }

    /**
     * Offline {@code lts}: the newest installed LTS release that {@link #installed} would accept with
     * this vendor ({@code typedVendor}, else the default) and {@code fx}, so {@code jkit use jdk@lts zulu}
     * doesn't pick a release only another vendor has.
     */
    static ToolSpec lts(Context ctx, ToolSpec spec, String typedVendor, boolean fx) throws Exception {
        if (spec == null || !spec.isLts()) {
            return spec;
        }
        TreeSet<Integer> majors = new TreeSet<>(Comparator.reverseOrder());
        for (Installed i : ctx.store.list(spec.tool().storeTool())) {
            int major = i.major();
            boolean graal = i.vendor() != null && i.vendor().isGraalVmBased();
            if (ToolSpec.isLtsMajor(major) && (spec.tool() != Tool.GRAALVM || graal)) {
                majors.add(major);
            }
        }
        if (majors.isEmpty()) {
            throw new JkitException(JkitException.NOT_INSTALLED, "no LTS " + spec.tool() + " is installed",
                    "install one: jkit install " + spec.tool() + "@lts");
        }
        for (int major : majors) {
            ToolSpec candidate = new ToolSpec(spec.tool(), String.valueOf(major));
            try {
                installed(ctx, candidate, vendor(ctx, candidate, typedVendor), typedVendor, fx);
                return candidate;
            } catch (JkitException notThisOne) {
                // try the next older LTS
            }
        }
        return new ToolSpec(spec.tool(), String.valueOf(majors.first())); // the caller says what is missing
    }

    /** The vendor typed, or the default; an error for tools without vendors. */
    static Vendor vendor(Context ctx, ToolSpec spec, String typed) {
        Tool tool = spec.tool();
        if (!tool.hasVendors()) {
            if (typed != null) {
                throw new JkitException(CommandLine.ExitCode.USAGE, tool + " has no vendors; drop '" + typed + "'",
                        Version.looksLikeVersion(typed)
                                ? "a version goes after @, not a space: " + ToolSpec.atForm(tool, typed)
                                : "e.g. jkit install " + tool + "@<version>");
            }
            return null;
        }
        if (typed != null && (Version.looksLikeVersion(typed) || typed.trim().equalsIgnoreCase("lts")
                || typed.trim().equalsIgnoreCase("latest"))) {
            // jkit use jdk 21, as sdk use java 21 reads: no vendor is named 21
            throw new JkitException(CommandLine.ExitCode.USAGE, "'" + typed.trim() + "' isn't a " + tool + " vendor",
                    "a version goes after @, not a space: " + ToolSpec.atForm(tool, typed));
        }
        Vendor vendor = typed == null ? ctx.config.defaultVendor(tool) : Vendor.of(typed);
        if (tool == Tool.GRAALVM && !vendor.isGraalVmBased()) {
            throw new JkitException(typed != null ? CommandLine.ExitCode.USAGE : JkitException.GENERAL,
                    vendor + " is not GraalVM-based",
                    "graalvm vendors: " + Vendor.graalVmVendorList());
        }
        return vendor;
    }

    /**
     * Like {@link #vendor}, then checks the name against foojay's vendor list (cached), so a typo
     * gets "did you mean" instead of a failed request. For commands that go online anyway.
     */
    static Vendor knownVendor(Context ctx, ToolSpec spec, String typed) throws IOException {
        Vendor vendor = vendor(ctx, spec, typed);
        if (vendor == null) {
            return null;
        }
        String source = typed != null ? ""
                : spec.tool() == Tool.GRAALVM ? "your default GraalVM vendor (graalvm.vendor)"
                : "your default JDK vendor (jdk.vendor)";
        Vendor known = ctx.foojay().requireKnown(vendor, typed != null ? typed : vendor.name(), source);
        return vendor(ctx, spec, known.name());
    }

    /**
     * Fails for a typed vendor that no install has and foojay's cached vendor list doesn't know
     * ({@code jkit use jdk tem}), with its "did you mean": a typo, not a build to install. Without
     * the list cached nothing is said, as this must not go online.
     */
    private static void requireKnownOffline(Context ctx, ToolSpec spec, String typed, String command)
            throws IOException {
        Vendor vendor = Vendor.of(typed);
        if (ctx.store.list(spec.tool()).stream()
                .anyMatch(i -> i.vendor() != null && i.vendor().foojayName().equals(vendor.foojayName()))) {
            return;
        }
        // SDKMAN's suffix (tem, amzn, librca), known without any list
        String sdkman = SdkmanIds.vendorName(typed.trim());
        if (sdkman != null && !Vendor.of(sdkman).foojayName().equals(vendor.foojayName())) {
            throw new JkitException(CommandLine.ExitCode.USAGE, "unknown JDK vendor '" + typed.trim() + "'",
                    "SDKMAN's " + typed.trim() + " is " + sdkman + " here: jkit " + command + " "
                            + (spec.version() == null ? spec.tool().id() : spec.toString()) + " " + sdkman
                            + (command.equals("exec") ? " -- <command>" : ""));
        }
        FoojaySource cached = ctx.cachedFoojay();
        if (cached == null) {
            return;
        }
        try {
            cached.requireKnown(vendor, typed, "");
        } catch (JkitException e) {
            if (e.exitCode() == CommandLine.ExitCode.USAGE) {
                throw e; // unknown: did you mean
            }
            // the list isn't cached: the hints below then
        } catch (IOException notCached) {
            // the hints below then
        }
    }

    /**
     * Installed matches, newest first; exit code 3 with the install command when none. With
     * {@code fx} only JavaFX builds match; without it plain builds win, and JavaFX builds match
     * only when no plain build does.
     */
    static List<Installed> installed(Context ctx, ToolSpec spec, Vendor vendor, String typedVendor, boolean fx)
            throws IOException {
        return installed(ctx, spec, vendor, typedVendor, fx, "use");
    }

    /** Like above; {@code command} (use, remove or exec) is what the hints suggest running again. */
    static List<Installed> installed(Context ctx, ToolSpec spec, Vendor vendor, String typedVendor, boolean fx,
                                     String command) throws IOException {
        boolean remove = command.equals("remove");
        List<Installed> all = remove ? ctx.store.findAll(spec.tool(), spec.version(), vendor)
                : ctx.store.find(spec.tool(), spec.version(), vendor);
        List<Installed> plain = all.stream().filter(i -> !i.fx()).toList();
        List<Installed> withFx = all.stream().filter(Installed::fx).toList();
        List<Installed> matches = fx ? withFx : plain.isEmpty() ? withFx : plain;
        if (!matches.isEmpty()) {
            return matches;
        }
        if (typedVendor != null) {
            requireKnownOffline(ctx, spec, typedVendor, command);
        }
        String what = spec.tool() == Tool.JDK || spec.tool() == Tool.GRAALVM ? spec.tool().id().toUpperCase() : spec.tool().id();
        String versionText = spec.version() == null ? "any version" : spec.version();
        String vendorText = (fx ? " with JavaFX" : "") + (vendor == null ? ""
                : typedVendor == null ? " from " + vendor + " (default vendor)" : " " + vendor);
        String install = "jkit install " + spec + (typedVendor == null ? "" : " " + typedVendor) + (fx ? " --fx" : "");
        List<String> hints = new ArrayList<>();
        String unreleased = unreleased(ctx, spec);
        if (unreleased != null) {
            hints.add(unreleased);
        } else if (!command.equals("remove")) {
            hints.add("install it:          " + install);
        }
        for (Installed early : ctx.store.findAll(spec.tool(), spec.version(), vendor)) {
            if (early.version().isPreRelease() && (early.fx() == fx || !fx)) {
                // a release was asked for: an early-access build counts only when named
                hints.add("an early-access build is installed: jkit " + command + " " + spec.tool().id() + "@"
                        + earlyAccessSpec(early.version()) + (early.vendor() == null ? "" : " " + early.vendor().name())
                        + (command.equals("exec") ? " -- <command>" : ""));
                break;
            }
        }
        if (vendor != null) {
            TreeSet<String> others = new TreeSet<>();
            for (Installed i : remove ? ctx.store.findAll(spec.tool(), spec.version(), null)
                    : ctx.store.find(spec.tool(), spec.version(), null)) {
                if (i.fx() == fx || !fx) { // with --fx, only vendors that have an fx build
                    others.add(i.vendor().name());
                }
            }
            for (String other : others) {
                hints.add((command.equals("remove") ? "installed:           " : "or use installed:    ") + "jkit "
                        + command + " " + spec + " " + other + (fx ? " --fx" : "")
                        + (command.equals("exec") ? " -- <command>" : ""));
            }
        }
        throw new JkitException(JkitException.NOT_INSTALLED,
                "no installed " + what + " matches " + versionText + vendorText, hints.toArray(String[]::new));
    }

    /**
     * For a release pin or spec ({@code 28}) that no installed release matches: the installed
     * pre-release that would match it, as one more way out besides installing the release (which
     * may not be out yet); null when there is none. It never replaces the install or sync advice:
     * a project file shared with a team shouldn't move to an early-access build by default.
     */
    static String earlyAccessHint(Context ctx, Tool tool, String version, Vendor vendor) {
        if (version == null || Version.parse(version).isPreRelease()) {
            return null;
        }
        try {
            for (Installed i : ctx.store.findAll(tool, version, vendor)) {
                if (i.version().isPreRelease()) {
                    String kind = tool.hasVendors() ? "early-access build" : "pre-release";
                    return "or, to use the " + kind + " " + i.version().raw() + " that is installed: jkit pin "
                            + tool.id() + "@" + earlyAccessSpec(i.version()) + (vendor == null || i.vendor() == null ? ""
                                    : " " + i.vendor().name());
                }
            }
        } catch (IOException e) {
            // no hint
        }
        return null;
    }

    /** {@code 28-ea} for {@code 28-ea+3}: the early-access spec that keeps matching newer builds of it. */
    static String earlyAccessSpec(Version v) {
        return v.raw().replaceFirst("\\+.*$", "");
    }

    /**
     * The newest JDK release by the calendar: one each March and September since 10 in March 2018.
     * Only an upper bound's base, as a release can slip by some days.
     */
    static int releasedBy(LocalDate date) {
        return 10 + 2 * (date.getYear() - 2018) + (date.getMonthValue() >= 9 ? 1 : 0) - (date.getMonthValue() < 3 ? 1 : 0);
    }

    /**
     * The newest JDK with early-access builds by the calendar: the next release always has them,
     * and the one after it from when the next one forks off, three months before its release.
     */
    static int earlyAccessBy(LocalDate date) {
        int month = date.getMonthValue();
        return releasedBy(date) + (month >= 6 && month <= 8 || month == 12 || month <= 2 ? 2 : 1);
    }

    /**
     * For a JDK major that has no release (jdk@99), what to say instead of an install command
     * that can't work; null when it may be a release.
     */
    static String unreleased(Context ctx, ToolSpec spec) {
        if ((spec.tool() != Tool.JDK && spec.tool() != Tool.GRAALVM) || spec.version() == null
                || !Version.looksLikeVersion(spec.version())
                || Version.parse(spec.version()).isPreRelease()) { // 28-ea asks for early access: install it
            return null;
        }
        FoojaySource cached = ctx.cachedFoojay();
        List<Integer> majors = null;
        try {
            majors = cached == null ? null : cached.majors().stream().map(FoojaySource.Major::major).toList();
        } catch (IOException | RuntimeException e) {
            // not cached
        }
        return unreleased(spec.major(), majors, LocalDate.now(ZoneOffset.UTC));
    }

    /**
     * The hint for a JDK {@code major} that has no release, or null: {@code majors} are the
     * released ones from a cached list (null when nothing is cached), which can be months old, so
     * the calendar decides as well. Only a claim that holds either way is made.
     */
    static String unreleased(int major, List<Integer> majors, LocalDate today) {
        int calendar = releasedBy(today);
        // the calendar errs early (a release comes some days into its month), never late
        int earlyAccess = earlyAccessBy(today);
        if (majors == null || majors.isEmpty()) {
            // offline with nothing cached: only what the calendar rules out
            return major > earlyAccess ? "there is no JDK " + major + " release yet; see the releases: jkit search jdk" : null;
        }
        if (majors.contains(major)) {
            return null;
        }
        int newest = majors.stream().mapToInt(Integer::intValue).max().orElse(0);
        if (major <= newest) {
            return "there is no JDK " + major + " release; see them all: jkit search jdk";
        }
        if (major <= calendar) {
            return null; // released since the list was saved
        }
        String note = newest >= calendar ? " (the newest is " + newest + ")" : "";
        return major > Math.max(earlyAccess, newest + 1)
                // no early-access builds either: they start about a year before the release
                ? "there is no JDK " + major + " release yet" + note + "; see them all: jkit search jdk"
                : "there is no JDK " + major + " release yet" + note + "; early-access builds: jkit search jdk@"
                        + major + " --pre";
    }

    /**
     * Points a global link at an install while holding the link lock, after checking the install is
     * still there: a jkit remove running at the same time must not leave the link on a deleted folder.
     */
    static void pointGlobal(Context ctx, Path link, Path target) throws Exception {
        try (var _ = ctx.store.linkLock()) {
            if (!Files.isRegularFile(target.resolve(Store.MARKER),
                    LinkOption.NOFOLLOW_LINKS)) {
                throw new JkitException(Changes.tilde(target.toString()) + " was removed by another jkit meanwhile",
                        "nothing changed; install it again, or pick another version");
            }
            ctx.os.pointLink(link, target);
        }
    }
}
