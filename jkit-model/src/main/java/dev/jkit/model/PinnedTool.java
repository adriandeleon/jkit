package dev.jkit.model;

/**
 * One tool a project file asks for. {@code version} is a prefix as in {@link Version#matches}
 * ({@code null} means newest), or with {@code exact} that release only (SDKMAN's {@code gradle=8.10}
 * is 8.10, not 8.10.2); {@code vendor} is {@code null} when the project doesn't care.
 */
public record PinnedTool(Tool tool, String version, Vendor vendor, boolean fx, boolean exact) {
    /**
     * Why a project file can't pin {@code lts}, which the command line takes: a pin names a
     * release, and the newest LTS moves when one comes out, so teammates would get different JDKs.
     */
    public static final String LTS_NOT_A_PIN = "'lts' moves when a new LTS release comes out, so a project"
            + " file pins the release itself, e.g. 25 (jkit pin jdk@lts writes the newest)";

    public PinnedTool {
        if (version != null && (tool == Tool.JDK || tool == Tool.GRAALVM)) {
            version = Version.fromLegacyJava(version); // jdk = "1.8" is 8
        }
    }

    /** A pin that matches as a prefix, as jkit.toml's do. */
    public PinnedTool(Tool tool, String version, Vendor vendor, boolean fx) {
        this(tool, version, vendor, fx, false);
    }

    /**
     * The version to match installs and releases against: {@link #version} as written, or for an
     * exact pin written out to three components, so that 8.10 matches 8.10 and not 8.10.2.
     */
    public String match() {
        if (!exact || version == null) {
            return version;
        }
        Version v = Version.parse(version);
        if (v.isPreRelease() || v.partCount() >= 3 || !version.matches("[0-9.]+")) {
            return version;
        }
        return version + ".0".repeat(3 - v.partCount());
    }

    /** The spec for install and lookup; the vendor stays separate, as on the command line. */
    public ToolSpec spec() {
        return new ToolSpec(tool, match());
    }

    /** {@code jdk 21 zulu fx}, {@code maven 3.9}, {@code gradle (newest)}. */
    public String label() {
        return tool + " " + (version == null ? "(newest)" : version)
                + (vendor == null ? "" : " " + vendor.name()) + (fx ? " fx" : "");
    }

    @Override
    public String toString() { return label(); }
}
