package dev.jkit.cli;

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

    /** Brings every tool's links up to date, adding each one changed to {@code report}. */
    static void refresh(Context ctx, Changes report) {
        if (!Files.isDirectory(ctx.home.root())) {
            return;
        }
        try (Store.Lock _ = ctx.store.linkLock()) {
            for (Tool tool : List.of(Tool.JDK, Tool.MAVEN, Tool.GRADLE, Tool.SBT)) {
                refresh(ctx, tool, report);
            }
        } catch (IOException | RuntimeException e) {
            report.note("warning: could not update the links in " + Changes.tilde(ctx.home.root().resolve("current")
                    .toString()) + ": " + Errors.describe(e).getMessage());
        }
    }

    private static void refresh(Context ctx, Tool tool, Changes report) throws IOException {
        Map<String, Path> wanted = wanted(tool, ctx.store.list(tool), ctx.config.defaultVendor(tool));
        Path dir = ctx.home.current(tool);
        Map<String, Path> have = new LinkedHashMap<>();
        if (Files.isDirectory(dir)) {
            try (Stream<Path> children = Files.list(dir)) {
                for (Path child : children.toList()) {
                    Path target = ctx.os.readLink(child);
                    if (target != null) {
                        have.put(child.getFileName().toString(), target); // anything else there is the user's
                    }
                }
            }
        }
        for (Map.Entry<String, Path> e : wanted.entrySet()) {
            Path target = have.get(e.getKey());
            if (target == null || !Fs.same(target, e.getValue())) {
                Perms.mkdirs(dir);
                Path link = dir.resolve(e.getKey());
                ctx.os.pointLink(link, e.getValue());
                report.link(link, e.getValue());
            }
        }
        for (String name : have.keySet()) {
            if (!wanted.containsKey(name)) {
                Path link = dir.resolve(name);
                ctx.os.removeLink(link);
                report.link(link, null);
            }
        }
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
