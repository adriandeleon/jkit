package dev.jkit.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads SDKMAN! version identifiers as they appear in {@code .sdkmanrc}: {@code java=21.0.5-tem},
 * {@code java=21.0.5.fx-zulu}, {@code maven=3.9.9}. SDKMAN ids carry no build number, so the
 * version is used as a prefix.
 */
public final class SdkmanIds {
    /** SDKMAN's vendor suffix to the vendor name jkit users type. */
    private static final Map<String, String> VENDORS = Map.ofEntries(
            Map.entry("tem", "temurin"),
            Map.entry("zulu", "zulu"),
            Map.entry("amzn", "corretto"),
            Map.entry("librca", "liberica"),
            Map.entry("ms", "microsoft"),
            Map.entry("sapmchn", "sapmachine"),
            Map.entry("sem", "semeru"),
            Map.entry("graalce", "graalvm-ce"),
            Map.entry("graal", "graalvm"),
            Map.entry("nik", "liberica-nik"),
            Map.entry("mandrel", "mandrel"),
            Map.entry("oracle", "oracle"),
            Map.entry("open", "openjdk"),
            Map.entry("kona", "kona"),
            Map.entry("albba", "dragonwell"),
            Map.entry("jbr", "jetbrains"),
            Map.entry("trava", "trava"),
            Map.entry("bsg", "bisheng"));
    /** Old GraalVM and Mandrel ids name the distribution release, not the Java version. */
    private static final Pattern DISTRIBUTION_RELEASE = Pattern.compile(".*\\.r\\d+$");
    /** {@code 24.1.1.r23}: distribution release 24.1.1, built on Java 23. */
    private static final Pattern RELEASE_ON_JAVA = Pattern.compile("(\\d+(?:\\.\\d+)*)\\.r(\\d+)");

    private SdkmanIds() { }

    /** The tool for an {@code .sdkmanrc} candidate name, or {@code null} for ones jkit doesn't manage. */
    public static Tool tool(String candidate) {
        return switch (candidate.trim().toLowerCase(Locale.ROOT)) {
            case "java" -> Tool.JDK;
            case "maven" -> Tool.MAVEN;
            case "gradle" -> Tool.GRADLE;
            case "sbt" -> Tool.SBT;
            default -> null;
        };
    }

    /** The jkit vendor for an SDKMAN vendor suffix ({@code amzn} → {@code corretto}), or null. */
    public static String vendorName(String suffix) {
        return VENDORS.get(suffix.toLowerCase(Locale.ROOT));
    }

    /** {@link #parse(Tool, String, List)}, dropping the notes. */
    public static PinnedTool parse(Tool tool, String id) {
        return parse(tool, id, new ArrayList<>());
    }

    /**
     * The pin for {@code id}. GraalVM-based Java ids stay {@link Tool#JDK}, as in SDKMAN, where they
     * become JAVA_HOME. {@code notes} gets a line for each way the pin differs from what the id names.
     *
     * @throws IllegalArgumentException with a message fit for a warning when {@code id} can't be used
     */
    public static PinnedTool parse(Tool tool, String id, List<String> notes) {
        String text = id.trim();
        if (tool != Tool.JDK) {
            requireVersion(text, id);
            return new PinnedTool(tool, exact(text), null, false);
        }
        int dash = text.lastIndexOf('-');
        if (dash <= 0 || dash == text.length() - 1) {
            throw new IllegalArgumentException("'" + id + "' has no vendor suffix, e.g. 21.0.5-tem");
        }
        String version = text.substring(0, dash);
        String suffix = text.substring(dash + 1).toLowerCase(Locale.ROOT);
        boolean fx = false;
        if (version.toLowerCase(Locale.ROOT).endsWith(".fx")) {
            fx = true;
            version = version.substring(0, version.length() - 3);
        }
        if (version.toLowerCase(Locale.ROOT).endsWith(".crac")) {
            // 17.0.13.crac-zulu would otherwise read as 17.0.13 and get a build without CRaC
            throw new IllegalArgumentException("'" + id + "' is a CRaC build, which jkit doesn't install");
        }
        Matcher release = RELEASE_ON_JAVA.matcher(version);
        if (release.matches() && (suffix.equals("mandrel") || suffix.equals("nik"))) {
            // SDKMAN names Mandrel and Liberica NIK builds by their own release and the Java they're built on
            if (suffix.equals("mandrel")) {
                return new PinnedTool(Tool.JDK, release.group(2) + "+" + release.group(1), Vendor.of("mandrel"), fx);
            }
            notes.add("'" + id + "' is Liberica NIK " + release.group(1) + " for Java " + release.group(2)
                    + "; jkit lists NIK builds by their Java version, so it pins liberica-nik " + release.group(2));
            return new PinnedTool(Tool.JDK, release.group(2), Vendor.of("liberica-nik"), fx);
        }
        if (DISTRIBUTION_RELEASE.matcher(version).matches()) {
            throw new IllegalArgumentException("'" + id + "' is a GraalVM release id; "
                    + "use the Java version instead, e.g. 21.0.5-graalce");
        }
        // SDKMAN writes early-access builds as 26.ea.20; foojay as 26-ea+20
        version = version.replaceFirst("^(\\d+)\\.ea\\.(\\d+)$", "$1-ea+$2").replaceFirst("^(\\d+)\\.ea$", "$1-ea");
        requireVersion(version, id);
        String vendor = VENDORS.get(suffix);
        if (vendor == null) {
            throw new IllegalArgumentException("unknown SDKMAN vendor '" + suffix + "' in '" + id + "'");
        }
        return new PinnedTool(Tool.JDK, version, Vendor.of(vendor), fx);
    }

    /**
     * A Maven, Gradle or sbt version from another tool's file is exact, not a prefix as in
     * jkit.toml: gradle=8.10 is 8.10 itself, not 8.10.2. Written out to three components (8.10.0),
     * it matches only that release.
     */
    public static String exact(String version) {
        Version v = Version.parse(version);
        if (v.isPreRelease() || v.partCount() >= 3 || version.contains("+") || !version.matches("[0-9.]+")) {
            return version;
        }
        return version + ".0".repeat(3 - v.partCount());
    }

    private static void requireVersion(String version, String id) {
        if (!Version.looksLikeVersion(version)) {
            throw new IllegalArgumentException("'" + id + "' is not a version");
        }
    }
}
