package dev.jkit.model;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * A version such as {@code 21.0.13+9}, {@code 3.9.11} or {@code 4.0.0-rc-7}: numeric components,
 * an optional pre-release suffix and an optional build number after {@code +}. Pre-releases
 * ({@code -ea}, {@code -alpha-N}, {@code -beta-N}, {@code -rc-N}/{@code -RCN}, {@code -MN},
 * {@code -milestone-N}, {@code -SNAPSHOT}, {@code -dev}, {@code -preview}, {@code -pre},
 * {@code -nightly}) sort before the release with the same numbers.
 */
public final class Version implements Comparable<Version> {
    /**
     * A pre-release marker: a whole piece of the version between {@code .}, {@code -}, {@code +} and
     * {@code _}, so {@code -rc-7}, {@code -RC1}, {@code -M1} and {@code -ea} count but a build label
     * such as {@code +11-src1} doesn't.
     */
    private static final Pattern PRE = Pattern.compile(
            "\\d*(ea|alpha|beta|rc|milestone|snapshot|dev|preview|pre|nightly)\\d*|m\\d+");

    private final String raw;
    private final int[] parts;
    private final int[] build;
    private final boolean preRelease;
    /** The pre-release tag after the numbers, lower case: {@code rc-7}, {@code ea}; empty for a release. */
    private final String suffix;

    private Version(String raw, int[] parts, int[] build, boolean preRelease, String suffix) {
        this.raw = raw;
        this.parts = parts;
        this.build = build;
        this.preRelease = preRelease;
        this.suffix = suffix;
    }

    private static final Pattern SAFE_TEXT =
            Pattern.compile("[0-9A-Za-z][0-9A-Za-z.+_~-]{0,63}");

    /**
     * Whether a version from a source is plain enough to become a folder name, a PATH entry and a
     * line of output: no path or PATH separators ({@code /}, {@code :}, {@code ;}), no spaces, no
     * control characters. Sources drop entries that fail it; a mirror could otherwise put
     * {@code ./bin} on PATH with a version such as {@code 3.9.99.:.}.
     */
    public static boolean isSafeText(String raw) {
        return raw != null && SAFE_TEXT.matcher(raw).matches();
    }

    public static Version parse(String raw) {
        String text = raw.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        boolean pre = isPreReleaseText(lower);
        String core = text;
        String buildText = "";
        int plus = text.indexOf('+');
        if (plus >= 0) {
            core = text.substring(0, plus);
            buildText = text.substring(plus + 1);
        }
        // "8u472" -> 8.0.472
        core = core.replaceFirst("^(\\d+)u(\\d+)", "$1.0.$2");
        int dash = core.indexOf('-');
        String suffix = "";
        if (dash >= 0) {
            suffix = core.substring(dash + 1).toLowerCase(Locale.ROOT);
            core = core.substring(0, dash);
        }
        return new Version(text, numbers(core), numbers(buildText), pre, pre ? suffix : "");
    }

    /**
     * What a JDK version typed with words in it asks for besides the version: the vendor and
     * JavaFX written the SDKMAN way ({@code 21.0.5-amzn}, {@code 21-zulu-fx}, {@code 21.0.5.fx-librca}),
     * or words jkit can't place ({@code 21-foo}). {@code base} is the version alone; {@code vendor} is
     * jkit's name for it, or null when no word names one.
     */
    public record Stray(String base, String vendor, boolean fx, String words, List<String> unknown) { }

    /** Build labels that are part of a version as Java prints it: {@code 1.8.0_472-b08}, {@code 21-LTS}. */
    private static final Pattern BUILD_LABEL = Pattern.compile("b\\d+|lts|ga", Pattern.CASE_INSENSITIVE);

    /**
     * The words in a typed JDK version that aren't part of it ({@link Stray}); null when there are
     * none: a plain version, a pre-release ({@code 26-ea}) or a build label ({@code 8u472-b08}).
     * Such words were dropped without a word before, and the vendor or JavaFX with them.
     */
    public static Stray stray(String text) {
        String core = text.trim();
        int plus = core.indexOf('+');
        if (plus >= 0) {
            core = core.substring(0, plus);
        }
        boolean fxDot = core.toLowerCase(Locale.ROOT).matches(".*\\.(fx|javafx)(-.*)?");
        String base = core;
        String rest = "";
        int dash = core.indexOf('-');
        if (dash >= 0) {
            base = core.substring(0, dash);
            rest = core.substring(dash + 1);
        }
        String number = fxDot ? base.replaceFirst("(?i)\\.(fx|javafx)$", "") : base;
        // each word on its own: a pre-release tag (26-ea-zulu: the ea) stays part of the version,
        // and doesn't let a vendor or fx after it through
        String vendor = null;
        boolean fx = fxDot;
        List<String> unknown = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        // split on . too: SDKMAN's 21.0.5-zulu.fx is zulu and fx. A vendor may be several words
        // (graalvm-ce, liberica-nik, semeru-certified): the longest name that fits wins, so
        // 21-graalvm-ce is GraalVM CE, not Oracle's graalvm
        String[] words = rest.isEmpty() ? new String[0] : rest.split("[-.]");
        boolean afterTag = false;
        for (int i = 0; i < words.length; i++) {
            String word = words[i];
            String lower = word.toLowerCase(Locale.ROOT);
            if (word.isEmpty() || word.chars().allMatch(Character::isDigit)) {
                if (afterTag && !word.isEmpty()) {
                    kept.add(word); // the 1 of 21.0.5-ea.1
                }
                continue; // a number after a word (-zulu-123) names nothing jkit can match: not kept
            }
            afterTag = false;
            if (isPreReleaseText(lower) || BUILD_LABEL.matcher(word).matches()) {
                kept.add(word);
                afterTag = true;
                continue;
            }
            if (vendor == null) {
                String found = null;
                int used = 0;
                for (int k = Math.min(3, words.length - i); k >= 1 && found == null; k--) {
                    String name = String.join("-", java.util.Arrays.asList(words).subList(i, i + k));
                    String sdkman = SdkmanIds.vendorName(name);
                    if (sdkman != null || ToolVersionsIds.knownVendor(name)) {
                        found = sdkman != null ? sdkman : name.toLowerCase(Locale.ROOT);
                        used = k;
                    }
                }
                if (found != null) {
                    vendor = found;
                    i += used - 1;
                    continue;
                }
            }
            if (lower.equals("fx") || lower.equals("javafx")) {
                fx = true;
            } else {
                unknown.add(word);
            }
        }
        if (vendor == null && !fx && unknown.isEmpty()) {
            return null;
        }
        String version = number + (kept.isEmpty() ? "" : "-" + String.join("-", kept));
        return new Stray(version, vendor, fx, core.substring(number.length()), List.copyOf(unknown));
    }

    /** Whether {@code text} asks for a CRaC build ({@code 17.0.13-crac}, {@code 17.0.13.crac}), which jkit doesn't install. */
    public static boolean asksForCrac(String text) {
        return text.toLowerCase(Locale.ROOT).matches(".*[.-]crac(\\b.*)?");
    }

    private static boolean isPreReleaseText(String lower) {
        for (String piece : lower.split("[.\\-+_]")) {
            if (PRE.matcher(piece).matches()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Rewrites Java's pre-9 numbering the way later versions write it: {@code 1.8} → {@code 8},
     * {@code 1.8.0_432} → {@code 8.0_432}. Other text is returned as is. Use it for JDK versions
     * only, since Gradle 1.8 is a real Gradle version.
     */
    public static String fromLegacyJava(String text) {
        if (text.matches("1\\.[1-8](\\D.*)?")) {
            return text.substring(2);
        }
        return text;
    }

    /** True when {@code text} starts with a number, as every version jkit installs does. */
    public static boolean looksLikeVersion(String text) {
        String t = text.trim();
        return !t.isEmpty() && Character.isDigit(t.charAt(0)) && parse(t).partCount() > 0;
    }

    private static int[] numbers(String text) {
        List<Integer> out = new ArrayList<>();
        for (String piece : text.split("[.\\-+_]")) {
            if (piece.isEmpty() || !piece.chars().allMatch(Character::isDigit)) {
                break;
            }
            try {
                out.add(Integer.parseInt(piece));
            } catch (NumberFormatException e) {
                // A number too big for an int becomes the largest int rather than being dropped, so
                // 21.99999999999999999999 matches no real version instead of quietly meaning 21.
                out.add(Integer.MAX_VALUE);
            }
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Whether this can be a real JDK version from {@code distribution} (foojay's name): from Java
     * 9 on, the second number (JEP 322's interim release) has always been 0 (21.0.5, 25.0.1).
     * foojay has listed GraalVM Community builds as 25.4.4.1. Gluon's GraalVM builds are numbered
     * by their own releases (21.2, 22.1.0.1) and count as they are; Mandrel's carry theirs after
     * a + and aren't affected.
     */
    public boolean plausibleJdk(String distribution) {
        return "gluon_graalvm".equals(distribution) || part(0) < 9 || partCount() < 2 || part(1) == 0;
    }

    public String raw() { return raw; }

    public boolean isPreRelease() { return preRelease; }

    /** Component {@code i}, or 0 when absent. */
    public int part(int i) { return i < parts.length ? parts[i] : 0; }

    public int partCount() { return parts.length; }

    /**
     * True when {@code spec} is empty, equals this version, or is a component-wise prefix:
     * {@code 21} matches {@code 21.0.13+9}; {@code 21.0.5} matches {@code 21.0.5.1+2}. Missing
     * components count as 0, so {@code 21.0.0} matches {@code 21+35}. A spec with a pre-release
     * tag matches only that tag: {@code 4.0.0-rc-4} doesn't match {@code 4.0.0-rc-7}.
     */
    public boolean matches(String spec) {
        if (spec == null || spec.isBlank() || spec.equalsIgnoreCase("latest")) {
            return true;
        }
        if (spec.equals(raw)) {
            return true;
        }
        Version want = parse(spec);
        if (want.parts.length == 0) {
            return false;
        }
        for (int i = 0; i < want.parts.length; i++) {
            if (want.parts[i] != part(i)) {
                return false;
            }
        }
        if (want.preRelease && !want.suffix.equals(suffix)) {
            return false;
        }
        if (want.build.length > 0) {
            return Arrays.equals(want.build, Arrays.copyOf(build, want.build.length));
        }
        return true;
    }

    @Override
    public int compareTo(Version other) {
        int n = Math.max(parts.length, other.parts.length);
        for (int i = 0; i < n; i++) {
            int c = Integer.compare(part(i), other.part(i));
            if (c != 0) {
                return c;
            }
        }
        if (preRelease != other.preRelease) {
            return preRelease ? -1 : 1;
        }
        int m = Math.max(build.length, other.build.length);
        for (int i = 0; i < m; i++) {
            int a = i < build.length ? build[i] : 0;
            int b = i < other.build.length ? other.build[i] : 0;
            if (a != b) {
                return Integer.compare(a, b);
            }
        }
        int c = naturalCompare(suffix, other.suffix);
        return c != 0 ? c : raw.compareTo(other.raw);
    }

    /** Compares text run by run, digit runs by value: rc-2 before rc-10, alpha before beta before rc. */
    static int naturalCompare(String a, String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i);
            char cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int ei = i;
                while (ei < a.length() && Character.isDigit(a.charAt(ei))) {
                    ei++;
                }
                int ej = j;
                while (ej < b.length() && Character.isDigit(b.charAt(ej))) {
                    ej++;
                }
                BigInteger na = new BigInteger(a.substring(i, ei));
                BigInteger nb = new BigInteger(b.substring(j, ej));
                int c = na.compareTo(nb);
                if (c != 0) {
                    return c;
                }
                i = ei;
                j = ej;
            } else {
                if (ca != cb) {
                    return Character.compare(ca, cb);
                }
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Version v && v.raw.equals(raw);
    }

    @Override
    public int hashCode() { return raw.hashCode(); }

    @Override
    public String toString() { return raw; }
}
