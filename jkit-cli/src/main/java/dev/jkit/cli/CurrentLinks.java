package dev.jkit.cli;

import dev.jkit.core.Config;
import dev.jkit.core.Fs;
import dev.jkit.core.Installed;
import dev.jkit.core.Store;
import dev.jkit.model.Perms;
import dev.jkit.model.Tool;
import dev.jkit.model.Vendor;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

/**
 * The links in {@code ~/.jkit/current/}: one per release, pointing at its newest installed build,
 * so an IDE's JDK, {@code org.gradle.java.home} or a script can name {@code current/jdk/21} and
 * keep working after {@code jkit upgrade} and {@code jkit prune} replace the build.
 *
 * <ul>
 *   <li>JDKs: {@code current/jdk/21-temurin} (and {@code 21-zulu-fx} for JavaFX builds) per vendor,
 *       and {@code current/jdk/21}: the default vendor's newest 21, else the newest plain 21.</li>
 *   <li>Maven and Gradle: {@code current/maven/3.9}, {@code current/gradle/8.14}; sbt:
 *       {@code current/sbt/1}. A release is what {@code jkit upgrade} upgrades within.</li>
 * </ul>
 * Early-access builds get no link. Each command that adds or removes builds brings the links up
 * to date and reports each one it changed, like the global links.
 */
final class CurrentLinks {
    private CurrentLinks() { }

    private static final List<Tool> TOOLS = List.of(Tool.JDK, Tool.MAVEN, Tool.GRADLE, Tool.SBT);

    /** Brings every tool's links up to date, adding each one changed to {@code report}. */
    static void refresh(Context ctx, Changes report) {
        refresh(ctx, report, fileConfig(ctx));
    }

    /**
     * The default vendors config.toml names, without JKIT_JDK_VENDOR: the links are the machine's,
     * which an IDE or Gradle reads, so one shell's variable mustn't move them for everyone.
     */
    static Config fileConfig(Context ctx) {
        try {
            return Config.load(ctx.home, Map.of());
        } catch (RuntimeException e) {
            return ctx.config; // an unreadable file: what this run uses, as doctor says
        }
    }

    /**
     * Whether {@code name} is one jkit would give a link to {@code target}'s build: 21 or
     * 21-temurin for 21.0.8+9-temurin, 3.9 for 3.9.9. A user's 21-stable to the same build isn't,
     * and stays theirs. Read from the folder's name, so a link whose build was deleted by hand
     * still counts and is cleaned up.
     */
    static boolean fits(String name, Path target) {
        Path file = target.getFileName();
        if (file == null) {
            return false;
        }
        String folder = file.toString();
        int dash = name.indexOf('-');
        String release = dash < 0 ? name : name.substring(0, dash);
        boolean sameRelease = folder.startsWith(release) && (folder.length() == release.length()
                || ".+-".indexOf(folder.charAt(release.length())) >= 0);
        // the folder is <version>-<vendor>[-fx] (a release's version has no -): the names jkit
        // gives it are exactly <major> (not for an fx build) and <major>-<vendor>[-fx]
        int vendorAt = folder.indexOf('-');
        String vendorPart = vendorAt < 0 ? "" : folder.substring(vendorAt + 1);
        if (dash < 0) {
            return sameRelease && !folder.endsWith("-fx");
        }
        return sameRelease && !vendorPart.isEmpty() && name.substring(dash + 1).equals(vendorPart);
    }

    /** The names jkit gives its links: 21, 21-zulu, 21-zulu-fx; 3.9 for Maven and Gradle; 1 for sbt. */
    static boolean jkitsName(Tool tool, String name) {
        return switch (tool) {
            case MAVEN, GRADLE -> name.matches("\\d+\\.\\d+");
            case SBT -> name.matches("\\d+");
            default -> name.matches("\\d+(-[a-z0-9][a-z0-9._-]*)?");
        };
    }

    /**
     * {@link #refresh(Context, Changes)} with {@code config}'s default vendors (config set just
     * changed them). The first time, when current/ isn't there yet, it says so in one line instead
     * of one per link: an existing home gets a link for every release at once.
     */
    static void refresh(Context ctx, Changes report, Config config) {
        if (!Files.isDirectory(ctx.home.root())) {
            return;
        }
        Path root = ctx.home.root().resolve("current");
        try (Store.Lock _ = ctx.store.linkLock()) {
            // under the lock: two first installs at once say it once
            boolean first = !Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            int made = 0;
            for (Tool tool : TOOLS) {
                made += refresh(ctx, tool, first ? null : report, config);
            }
            if (first && made > 0) {
                report.folder(root, true);
                report.note("made " + Changes.tilde(root.toString()) + " with a link per release to its newest build ("
                        + made + (made == 1 ? " link" : " links") + ", e.g. current/jdk/21): point an IDE or Gradle there"
                        + " and it follows jkit upgrade");
            }
        } catch (IOException | RuntimeException e) {
            report.note("warning: could not update the links in " + Changes.tilde(ctx.home.root().resolve("current")
                    .toString()) + ": " + Errors.describe(e).getMessage());
        }
    }

    /** The links changed for {@code tool}, each added to {@code report} unless it is null. */
    private static int refresh(Context ctx, Tool tool, Changes report, Config config) throws IOException {
        Plan plan = plan(ctx, tool, config);
        Path dir = ctx.home.current(tool);
        for (Map.Entry<String, Path> e : plan.point().entrySet()) {
            Perms.mkdirs(dir);
            Path link = dir.resolve(e.getKey());
            ctx.os.pointLink(link, e.getValue());
            if (report != null) {
                report.link(link, e.getValue());
            }
        }
        for (String name : plan.remove()) {
            Path link = dir.resolve(name);
            ctx.os.removeLink(link);
            if (report != null) {
                report.link(link, null);
            }
        }
        return plan.point().size() + plan.remove().size();
    }

    /** What would change: links to point (name → install) and links to remove. */
    record Plan(Map<String, Path> point, List<String> remove) {
        boolean isEmpty() {
            return point.isEmpty() && remove.isEmpty();
        }
    }

    static Plan plan(Context ctx, Tool tool, Config config) throws IOException {
        Map<String, Path> wanted = wanted(tool, ctx.store.list(tool), config.defaultVendor(tool));
        Path dir = ctx.home.current(tool);
        Map<String, Path> have = new LinkedHashMap<>();
        java.util.Set<String> theirs = new java.util.HashSet<>(); // entries of the user's, by name
        if (Files.isDirectory(dir)) {
            try (Stream<Path> children = Files.list(dir)) {
                for (Path child : children.toList()) {
                    String name = child.getFileName().toString();
                    if (name.startsWith(".")) {
                        continue; // not a release (Windows keeps a .<name>.target beside each junction)
                    }
                    theirs.add(name); // until it turns out to be one of jkit's
                    Path target = ctx.os.readLink(child);
                    // jkit's: a name it gives (not the user's own "stable"), pointing into tools/
                    // (not at /usr/lib/jvm)
                    if (target != null && jkitsName(tool, name) && fits(name, target) && underTools(ctx, target)) {
                        have.put(name, target);
                        theirs.remove(name);
                    }
                }
            }
        }
        Map<String, Path> point = new LinkedHashMap<>();
        for (Map.Entry<String, Path> e : wanted.entrySet()) {
            Path target = have.get(e.getKey());
            if (!theirs.contains(e.getKey()) && (target == null || !Fs.same(target, e.getValue()))) {
                point.put(e.getKey(), e.getValue());
            }
        }
        List<String> remove = new ArrayList<>(have.keySet().stream().filter(n -> !wanted.containsKey(n)).toList());
        return new Plan(point, remove);
    }

    /**
     * Whether {@code target} is in tools/, as written or with links resolved: on Windows readLink
     * gives the real path, which differs from the home's spelling when %USERPROFILE%\\.jkit is a
     * junction, on a subst drive or under an 8.3 name.
     */
    private static boolean underTools(Context ctx, Path target) {
        Path tools = ctx.home.toolsRoot().toAbsolutePath().normalize();
        Path t = target.toAbsolutePath().normalize();
        if (t.startsWith(tools)) {
            return true;
        }
        try {
            return t.startsWith(tools.toRealPath()) || Files.exists(t) && t.toRealPath().startsWith(tools.toRealPath());
        } catch (IOException e) {
            return false;
        }
    }

    /** A link that would be pointed at {@code target}, or removed (null). */
    record LinkChange(Path link, Path target) {
        String line() {
            return target == null ? "would remove the link " + Changes.tilde(link.toString())
                    : "would point " + Changes.tilde(link.toString()) + " → " + Changes.tilde(target.toString());
        }

        Map<String, Object> json() {
            return JsonOut.fields("link", link.toString(), "target", target == null ? null : target.toString());
        }
    }

    /** What {@code jkit prune --dry-run} (and {@code --links}) would change in current/. */
    static List<LinkChange> wouldChange(Context ctx) throws IOException {
        List<LinkChange> out = new ArrayList<>();
        if (!Files.isDirectory(ctx.home.root())) {
            return out;
        }
        for (Tool tool : TOOLS) {
            Plan plan = plan(ctx, tool, fileConfig(ctx));
            Path dir = ctx.home.current(tool);
            plan.point().forEach((name, target) -> out.add(new LinkChange(dir.resolve(name), target)));
            plan.remove().forEach(name -> out.add(new LinkChange(dir.resolve(name), null)));
        }
        return out;
    }

    /**
     * For doctor: the links in current/ that don't point at their release's newest build (a build
     * folder deleted by hand, a default vendor changed in config.toml). Empty before current/ exists.
     */
    static List<String> outOfDate(Context ctx) throws IOException {
        List<String> out = new ArrayList<>();
        if (!Files.isDirectory(ctx.home.root().resolve("current"))) {
            return out;
        }
        for (Tool tool : TOOLS) {
            Plan plan = plan(ctx, tool, fileConfig(ctx));
            plan.point().keySet().forEach(n -> out.add(tool.storeDir() + "/" + n));
            plan.remove().forEach(n -> out.add(tool.storeDir() + "/" + n));
        }
        return out;
    }

    /** Link name to install folder: newest build first wins each name. */
    static Map<String, Path> wanted(Tool tool, List<Installed> installs, Vendor defaultVendor) {
        Map<String, Path> out = new LinkedHashMap<>();
        List<Installed> releases = new ArrayList<>();
        for (Installed i : installs) { // newest first
            if (!i.version().isPreRelease()) {
                releases.add(i);
            }
        }
        if (tool != Tool.JDK) {
            for (Installed i : releases) {
                out.putIfAbsent(release(tool, i), i.home());
            }
            return out;
        }
        TreeSet<Integer> majors = new TreeSet<>();
        for (Installed i : releases) {
            majors.add(i.major());
            if (i.vendor() != null) {
                out.putIfAbsent(i.major() + "-" + i.vendor().name() + (i.fx() ? "-fx" : ""), i.home());
            }
        }
        for (int major : majors) {
            List<Installed> plain = releases.stream().filter(i -> i.major() == major && !i.fx()).toList();
            Installed pick = plain.stream().filter(i -> defaultVendor != null && defaultVendor.equals(i.vendor()))
                    .findFirst()
                    .or(() -> plain.stream().filter(i -> i.vendor() == null || !i.vendor().isGraalVmBased()).findFirst())
                    .or(() -> plain.stream().findFirst())
                    .orElse(null);
            if (pick != null) {
                out.put(String.valueOf(major), pick.home());
            }
        }
        return out;
    }

    /** 3.9 for Maven and Gradle, 1 for sbt: the release a build belongs to. */
    private static String release(Tool tool, Installed i) {
        return tool == Tool.SBT ? String.valueOf(i.version().part(0))
                : i.version().part(0) + "." + i.version().part(1);
    }
}
