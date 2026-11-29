package dev.jkit.sources;

import dev.jkit.model.JkitException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link Http} on the JDK's HttpClient. HttpClient ignores HTTPS_PROXY and NO_PROXY, so the proxy
 * is read from the environment here. A response that stops sending data for {@link #idle} fails
 * (HttpClient's own timeout ends when the headers arrive). Requests that fail on the network or
 * with a 5xx are tried again (three tries by default). Closing it closes its connections.
 */
public final class JdkHttp implements Http, AutoCloseable {
    static {
        // HttpClient leaves out Basic authentication to the proxy of an https request unless this
        // is cleared, so a proxy with a user and password in HTTPS_PROXY would refuse jkit with 407.
        // java.net.http reads it once, when its implementation classes initialise (the first
        // HttpClient built), so it is set here, before this class builds one, rather than in a
        // constructor, where a client built earlier would already have read the old value. It
        // only matters with credentials, which jkit gives only to a proxy that has them in its
        // URL. A value set on the command line is left alone.
        if (System.getProperty("jdk.http.auth.tunneling.disabledSchemes") == null) {
            System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "");
        }
    }
    /** When a download's speed is judged, once: long enough for a slow start to pick up. */
    static final Duration SLOW_AFTER = Duration.ofSeconds(30);
    /** A download that would still take longer than this at its speed then starts again on a new connection. */
    static final Duration SLOW_LEFT = Duration.ofMinutes(10);

    private final int attempts;
    private final String userAgent;
    private final Duration idle;
    private final HttpClient client;
    /** Builds a client with the same settings, for a download that starts again on a new connection. */
    private final HttpClient.Builder builder;
    /** {@link #SLOW_AFTER}, shorter in tests. */
    private final Duration slowAfter;
    /** {@link #SLOW_LEFT}, shorter in tests. */
    private final Duration slowLeft;
    /** Why the proxy setting can't be used; reported on the first request, so offline commands still work. */
    private final String proxyError;
    /**
     * The slowest average a download may keep up after {@link #AVERAGE_GRACE}, in bytes per
     * second; 0: no minimum. JKIT_NETWORK_MIN_SPEED sets it.
     */
    private final long minAverage;
    /** Whether a download ends at {@link #DOWNLOAD_DEADLINE}: only with the built-in minimum speed. */
    private final boolean deadline;
    /** Why JKIT_NETWORK_MIN_SPEED can't be used; reported on the first request, like {@link #proxyError}. */
    private final String speedError;

    public JdkHttp(Map<String, String> env) {
        this(env, "jkit", Duration.ofSeconds(60));
    }

    public JdkHttp(Map<String, String> env, String userAgent, Duration idle) {
        this(env, userAgent, idle, 3);
    }

    /**
     * @param idle     how long a request may wait for its headers or for the next bytes of the body
     * @param attempts tries per request when the network fails or the server answers 5xx
     */
    public JdkHttp(Map<String, String> env, String userAgent, Duration idle, int attempts) {
        this(env, userAgent, idle, attempts, SLOW_AFTER, SLOW_LEFT);
    }

    /** With the slow-download limits given: tests can't wait 30 s to see one start again. */
    JdkHttp(Map<String, String> env, String userAgent, Duration idle, int attempts, Duration slowAfter,
            Duration slowLeft) {
        this.attempts = Math.max(1, attempts);
        this.userAgent = userAgent;
        this.idle = idle;
        this.slowAfter = slowAfter;
        this.slowLeft = slowLeft;
        HttpClient.Builder builder = HttpClient.newBuilder()
                // followed by hand, so every hop is checked before anything is sent to it
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(15));
        String setting = firstNonBlank(env, "JKIT_NETWORK_PROXY", "HTTPS_PROXY", "https_proxy");
        String error = null;
        if (setting != null) {
            try {
                ProxySpec proxy = ProxySpec.parse(setting);
                builder.proxy(new NoProxySelector(proxy.address(),
                        firstNonBlank(env, "NO_PROXY", "no_proxy")));
                if (proxy.user() != null) {
                    builder.authenticator(new Authenticator() {
                        @Override
                        protected PasswordAuthentication getPasswordAuthentication() {
                            return getRequestorType() == RequestorType.PROXY
                                    ? new PasswordAuthentication(proxy.user(), proxy.password().toCharArray())
                                    : null;
                        }
                    });
                }
            } catch (IllegalArgumentException e) {
                error = e.getMessage();
            }
        }
        String speed = firstNonBlank(env, "JKIT_NETWORK_MIN_SPEED");
        long average = MIN_AVERAGE_BYTES_PER_SECOND;
        String speedError = null;
        if (speed != null) {
            try {
                long kb = Long.parseLong(speed);
                if (kb < 0 || kb > 1L << 30) {
                    throw new NumberFormatException();
                }
                average = kb * 1024;
            } catch (NumberFormatException e) {
                speedError = "JKIT_NETWORK_MIN_SPEED isn't a number of KB/s (0 or more): " + speed;
            }
        }
        this.minAverage = average;
        // a speed of your own bounds the time itself (and 0 is no limit): the 3 hours would cut it short
        this.deadline = speed == null;
        this.proxyError = error;
        this.speedError = speedError;
        this.builder = builder;
        this.client = builder.build();
    }

    /** Closes the client's connections; a request after this fails. */
    @Override
    public void close() {
        client.close();
    }

    private static String firstNonBlank(Map<String, String> env, String... names) {
        for (String name : names) {
            String v = env.get(name);
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    /** host:port and optional credentials from a proxy setting such as {@code http://user:pw@squid_proxy:3128}. */
    record ProxySpec(InetSocketAddress address, String user, String password) {
        static ProxySpec parse(String setting) {
            String rest = setting;
            int scheme = rest.indexOf("://");
            if (scheme >= 0) {
                String name = rest.substring(0, scheme).toLowerCase(Locale.ROOT);
                if (!name.equals("http") && !name.equals("https")) {
                    throw new IllegalArgumentException("proxy " + redact(setting) + ": only http proxies are supported, not "
                            + name);
                }
                rest = rest.substring(scheme + 3);
            }
            // credentials first, up to the last @: a password may hold / or @ itself
            String user = null;
            String password = null;
            int at = rest.lastIndexOf('@');
            if (at >= 0) {
                String credentials = rest.substring(0, at);
                rest = rest.substring(at + 1);
                int colon = credentials.indexOf(':');
                user = decode(colon < 0 ? credentials : credentials.substring(0, colon), setting);
                password = colon < 0 ? "" : decode(credentials.substring(colon + 1), setting);
            }
            int slash = rest.indexOf('/');
            if (slash >= 0) {
                rest = rest.substring(0, slash);
            }
            String host = rest;
            int port = 8080;
            if (rest.startsWith("[")) { // [::1]:3128
                int close = rest.indexOf(']');
                if (close < 0) {
                    throw new IllegalArgumentException("proxy " + redact(setting) + ": unclosed [ in the host");
                }
                host = rest.substring(1, close);
                String after = rest.substring(close + 1);
                if (after.startsWith(":")) {
                    port = port(after.substring(1), setting);
                }
            } else {
                int colon = rest.lastIndexOf(':');
                if (colon >= 0) {
                    host = rest.substring(0, colon);
                    port = port(rest.substring(colon + 1), setting);
                }
            }
            if (host.isBlank() || host.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("proxy " + redact(setting) + ": no usable host name");
            }
            return new ProxySpec(InetSocketAddress.createUnresolved(host, port), user, password);
        }

        private static int port(String text, String setting) {
            try {
                int port = Integer.parseInt(text);
                if (port > 0 && port < 65536) {
                    return port;
                }
            } catch (NumberFormatException e) {
                // below
            }
            throw new IllegalArgumentException("proxy " + redact(setting) + ": the port isn't a number from 1 to 65535");
        }

        /**
         * Percent-escapes ({@code %40} for {@code @}) decoded as UTF-8. Only those: a URL's user info
         * isn't a form, so {@code +} stays a plus, as curl reads it.
         */
        static String decode(String text, String setting) {
            if (text.indexOf('%') < 0) {
                return text;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int i = 0; i < text.length(); ) {
                char c = text.charAt(i);
                if (c != '%') {
                    int cp = text.codePointAt(i);
                    bytes.writeBytes(new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8));
                    i += Character.charCount(cp);
                    continue;
                }
                int hi = i + 2 < text.length() ? Character.digit(text.charAt(i + 1), 16) : -1;
                int lo = hi < 0 ? -1 : Character.digit(text.charAt(i + 2), 16);
                if (lo < 0) {
                    throw new IllegalArgumentException("proxy " + redact(setting)
                            + ": a % in the user name or password must start an escape such as %40");
                }
                bytes.write(hi * 16 + lo);
                i += 3;
            }
            return bytes.toString(StandardCharsets.UTF_8);
        }

        /** The setting without its password, for messages. */
        static String redact(String setting) {
            // with or without a scheme, and whatever the password holds: everything up to the last @
            int at = setting.lastIndexOf('@');
            if (at < 0) {
                return setting;
            }
            int scheme = setting.indexOf("://");
            int start = scheme >= 0 && scheme < at ? scheme + 3 : 0;
            String credentials = setting.substring(start, at);
            int colon = credentials.indexOf(':');
            String user = colon < 0 ? credentials : credentials.substring(0, colon);
            return setting.substring(0, start) + user + (colon < 0 ? "" : ":***") + setting.substring(at);
        }
    }

    /** The proxy for every host except those NO_PROXY names (exact, domain suffix, or *). */
    static final class NoProxySelector extends ProxySelector {
        private final Proxy proxy;
        private final List<String> bypass = new ArrayList<>();

        NoProxySelector(InetSocketAddress address, String noProxy) {
            this.proxy = new Proxy(Proxy.Type.HTTP, address);
            if (noProxy != null) {
                for (String entry : noProxy.split("[,\\s]+")) {
                    String e = entry.trim().toLowerCase(Locale.ROOT);
                    int colon = e.lastIndexOf(':');
                    if (colon > 0 && !e.contains("]") && e.indexOf(':') == colon) {
                        e = e.substring(0, colon); // host:port → host
                    }
                    if (!e.isEmpty()) {
                        bypass.add(e.startsWith("*.") ? e.substring(1) : e);
                    }
                }
            }
        }

        boolean bypasses(String host) {
            String h = host == null ? "" : host.toLowerCase(Locale.ROOT);
            for (String b : bypass) {
                if (b.equals("*") || h.equals(b) || h.equals(b.startsWith(".") ? b.substring(1) : b)
                        || h.endsWith(b.startsWith(".") ? b : "." + b)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public List<Proxy> select(URI uri) {
            // a mirror on this machine is reached directly: plain http to it must not cross a proxy
            boolean local = "http".equalsIgnoreCase(uri.getScheme()) && Http.isSecure(uri);
            return List.of(local || bypasses(uri.getHost()) ? Proxy.NO_PROXY : proxy);
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            // nothing to remember
        }
    }

    private HttpRequest request(URI uri, Duration timeout, long from, String validator) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .header("User-Agent", userAgent)
                .timeout(timeout)
                .GET();
        if (from > 0) {
            // the rest of the file, but only if it is still the file the first part came from: if
            // it changed, the server sends all of it (200) and jkit starts over
            request.header("Range", "bytes=" + from + "-").header("If-Range", validator);
        }
        return request.build();
    }

    /**
     * How far a download got, so a try after a broken connection asks for the rest (a Range
     * request) instead of all of it again. It resumes only a response that named its version (a
     * strong ETag or Last-Modified), and the checksum and signature are checked on the whole file
     * afterwards as always.
     */
    private static final class Resume {
        /** Bytes of this download in the file so far. */
        long have;
        /** The first response's strong ETag or Last-Modified; null: it can't be resumed. */
        String validator;
    }

    /** Version lists and checksums are small: anything bigger is a broken or hostile server. */
    static final long MAX_TEXT = 8L << 20; // foojay's largest answer is about 0.3 MB
    /** The largest JDK archives are under 500 MB. */
    static final long MAX_DOWNLOAD = 2L << 30;
    /** A text answer must be complete within this, redirects and all, however slowly it trickles in. */
    static final Duration TEXT_DEADLINE = Duration.ofMinutes(2);
    /** A download slower than this over a whole idle window counts as stalled. */
    static final long MIN_BYTES_PER_WINDOW = 16 * 1024;
    /** After the first two minutes, a download averaging less than this is given up on. */
    static final long MIN_AVERAGE_BYTES_PER_SECOND = 32 * 1024;
    /** However fast it keeps trickling, a download ends by then (a 500 MB JDK at 50 KB/s takes under 3 h). */
    static final Duration DOWNLOAD_DEADLINE = Duration.ofHours(3);
    static final Duration AVERAGE_GRACE = Duration.ofMinutes(2);
    private static final int MAX_REDIRECTS = 5;

    @Override
    public String get(URI uri) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        fetch(uri, append -> {
            body.reset();
            return body;
        }, Progress.NONE, MAX_TEXT, true);
        return body.toString(StandardCharsets.UTF_8);
    }

    @Override
    public void download(URI uri, Path target, Progress progress) throws IOException {
        download(uri, target, progress, MAX_DOWNLOAD);
    }

    @Override
    public void download(URI uri, Path target, Progress progress, long max) throws IOException {
        fetch(uri, append -> append
                ? Files.newOutputStream(target, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                : Files.newOutputStream(target), progress, Math.min(max, MAX_DOWNLOAD), false);
    }

    @FunctionalInterface
    private interface Sink {
        /** @param append keep what an earlier try wrote and add to it (a resumed download) */
        OutputStream open(boolean append) throws IOException;
    }

    /**
     * A download far slower than the connection allows (a CDN edge trickling at 100 KB/s while
     * another serves 50 MB/s) gives up after {@link #slowAfter} and starts again, once, on a new
     * connection: the next one usually gets a fast server.
     */
    private static final class SlowDownload extends IOException {
        SlowDownload(String why) {
            super(why);
        }
    }

    private void fetch(URI uri, Sink sink, Progress progress, long max, boolean text) throws IOException {
        if (proxyError != null) {
            throw new JkitException(proxyError, "fix HTTPS_PROXY (or JKIT_NETWORK_PROXY), e.g. http://proxy.example.com:3128");
        }
        if (speedError != null) {
            throw new JkitException(speedError, "e.g. JKIT_NETWORK_MIN_SPEED=8 for 8 KB/s, or 0 for no minimum");
        }
        Resume resume = text ? null : new Resume();
        try {
            fetchTries(client, uri, sink, progress, max, text, true, resume);
        } catch (SlowDownload slow) {
            progress.restarting(slow.getMessage());
            HttpClient fresh;
            synchronized (builder) {
                fresh = builder.build(); // its own connections: a pooled HTTP/2 one would reach the same server
            }
            try {
                fetchTries(fresh, uri, sink, progress, max, text, false, resume); // it goes on from where it was
            } finally {
                fresh.close();
            }
        }
    }

    private void fetchTries(HttpClient client, URI uri, Sink sink, Progress progress, long max, boolean text,
                            boolean mayRestart, Resume resume) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                fetchOnce(client, uri, sink, progress, max, text, mayRestart, resume);
                return;
            } catch (HttpStatusException e) {
                if (e.status() < 500 && e.status() != 429) {
                    throw e; // 429: too many requests, worth the same backoff as a 5xx
                }
                last = e;
            } catch (NetworkException e) {
                if (e.gaveUp()) {
                    throw e;
                }
                last = e;
            }
            if (attempt < attempts) {
                try {
                    Thread.sleep(1000L * attempt);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", e);
                }
            }
        }
        throw last;
    }

    private void fetchOnce(HttpClient client, URI start, Sink sink, Progress progress, long max, boolean text,
                           boolean mayRestart, Resume resume) throws IOException {
        URI uri = start;
        long begun = System.nanoTime();
        long from = resume != null && resume.validator != null ? resume.have : 0;
        for (int hop = 0; ; hop++) {
            Duration timeout = idle;
            if (text) {
                // one time limit for the whole answer: not one per redirect
                Duration left = TEXT_DEADLINE.minusNanos(System.nanoTime() - begun);
                if (left.isNegative() || left.isZero()) {
                    throw new NetworkException(uri, new IOException("no complete answer within "
                            + TEXT_DEADLINE.toSeconds() + " s"), true);
                }
                timeout = left.compareTo(idle) < 0 ? left : idle;
            }
            HttpResponse<InputStream> response;
            try {
                response = client.send(request(uri, timeout, from, from > 0 ? resume.validator : null),
                        HttpResponse.BodyHandlers.ofInputStream());
            } catch (HttpTimeoutException e) {
                // the server took the connection and never answered: asking again would only wait again
                throw new NetworkException(uri, e, !(e instanceof HttpConnectTimeoutException));
            } catch (IOException e) {
                throw new NetworkException(uri, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
            try (InputStream in = response.body()) {
                int status = response.statusCode();
                Optional<String> location = response.headers().firstValue("location");
                if ((status == 301 || status == 302 || status == 303 || status == 307 || status == 308)
                        && location.isPresent()) {
                    URI next;
                    try {
                        next = uri.resolve(location.get().trim());
                    } catch (IllegalArgumentException e) {
                        throw new JkitException(uri.getHost() + " redirected to an invalid address: " + location.get());
                    }
                    // checked before anything is sent: https stays https, and plain http only to this machine
                    boolean downgrade = "https".equalsIgnoreCase(uri.getScheme())
                            && !"https".equalsIgnoreCase(next.getScheme());
                    if (!Http.isSecure(next) || downgrade) {
                        throw new JkitException("refusing a redirect from " + uri + " to " + next,
                                "jkit only uses https (or http to this machine)");
                    }
                    if (hop >= MAX_REDIRECTS) {
                        throw new JkitException("too many redirects from " + start);
                    }
                    uri = next;
                    continue;
                }
                long offset = 0;
                if (from > 0 && (status == 206 || status == 416)) {
                    if (status == 416 || rangeStart(response) != from) {
                        // not the rest that was asked for: the next try starts from the beginning
                        resume.have = 0;
                        resume.validator = null;
                        throw new NetworkException(uri, new IOException("the server couldn't send the rest of the download"));
                    }
                    offset = from;
                } else if (status / 100 != 2) {
                    throw new HttpStatusException(status, uri);
                } else if (resume != null) {
                    resume.have = 0; // the whole file, from the start
                    resume.validator = validator(response);
                }
                long length = response.headers().firstValueAsLong("content-length").orElse(-1);
                if (offset + length > max) {
                    throw tooBig(uri, max);
                }
                try (OutputStream out = sink.open(offset > 0)) {
                    copyWithIdleTimeout(uri, in, out, offset, length, progress, max, text, begun, mayRestart, resume);
                }
                return;
            }
        }
    }

    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes\\s+(\\d+)-\\d+/(\\d+|\\*)");

    /** Where a 206's Content-Range starts ({@code bytes 1000-1999/2000}); -1 if it doesn't say. */
    private static long rangeStart(HttpResponse<?> response) {
        String range = response.headers().firstValue("content-range").orElse("").trim();
        Matcher m = CONTENT_RANGE.matcher(range);
        return m.matches() ? Long.parseLong(m.group(1)) : -1;
    }

    /** A strong ETag, or else Last-Modified: what If-Range can name; null if neither. */
    private static String validator(HttpResponse<?> response) {
        Optional<String> etag = response.headers().firstValue("etag").map(String::trim);
        if (etag.isPresent() && etag.get().startsWith("\"")) {
            return etag.get(); // a weak one (W/"...") can't be used with If-Range
        }
        return response.headers().firstValue("last-modified").map(String::trim).filter(v -> !v.isEmpty())
                .orElse(null);
    }

    private static JkitException tooBig(URI uri, long max) {
        return Http.tooBig(uri, max);
    }

    /** Writing the download failed on this machine (disk full): not a network error, so not retried. */
    private static final class LocalWriteException extends IOException {
        LocalWriteException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }

    /**
     * Copies the body, closing it when no bytes arrive for {@link #idle}, or (downloads) fewer than
     * {@link #MIN_BYTES_PER_WINDOW} arrive in one such window, or (text) the whole answer takes longer
     * than {@link #TEXT_DEADLINE}: a server dripping a byte at a time can't hang jkit.
     */
    private void copyWithIdleTimeout(URI uri, InputStream in, OutputStream out, long offset, long total,
                                     Progress progress, long max, boolean text, long begun, boolean mayRestart,
                                     Resume resume) throws IOException {
        long started = System.nanoTime();
        AtomicLong lastData = new AtomicLong(started);
        AtomicLong received = new AtomicLong();
        AtomicLong windowStart = new AtomicLong(started);
        AtomicLong windowBytes = new AtomicLong();
        AtomicReference<String> stalled = new AtomicReference<>();
        // past a deadline or too slow on average: trying again would only multiply the time limit
        AtomicBoolean gaveUp = new AtomicBoolean();
        // judged once, at slowAfter: too slow then, and the download starts again on a new connection
        AtomicBoolean judged = new AtomicBoolean(
                text || !mayRestart || total <= 0);
        AtomicBoolean slow = new AtomicBoolean();
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jkit-http-watchdog");
            t.setDaemon(true);
            return t;
        });
        long checkMillis = Math.max(100, Math.min(5000, idle.toMillis() / 4));
        watchdog.scheduleWithFixedDelay(() -> {
            long now = System.nanoTime();
            String why = null;
            if (now - lastData.get() > idle.toNanos()) {
                why = "no data for " + idle.toSeconds() + " s";
            } else if (text && now - begun > TEXT_DEADLINE.toNanos()) {
                why = "no complete answer within " + TEXT_DEADLINE.toSeconds() + " s";
                gaveUp.set(true);
            } else if (!text && deadline && now - started > DOWNLOAD_DEADLINE.toNanos()) {
                why = "not finished after " + DOWNLOAD_DEADLINE.toHours() + " hours";
                gaveUp.set(true);
            } else if (!judged.get() && now - started > slowAfter.toNanos()) {
                judged.set(true);
                long got = received.get();
                double seconds = (now - started) / 1e9;
                double perSecond = got / seconds;
                double leftSeconds = perSecond <= 0 ? Double.POSITIVE_INFINITY : (total - got) / perSecond;
                if (leftSeconds > slowLeft.toSeconds()) {
                    why = "slow download (" + Math.round(perSecond / 1024) + " KB/s, "
                            + (Double.isInfinite(leftSeconds) ? "no end in sight"
                                    : "about " + Math.round(Math.ceil(leftSeconds / 60)) + " min to go") + ")";
                    slow.set(true);
                }
            } else if (!text && minAverage > 0 && now - started > AVERAGE_GRACE.toNanos()
                    && received.get() < minAverage * ((now - started) / 1_000_000_000L)) {
                // a server can stay above the per-window minimum and still take months for 2 GB
                why = "under " + minAverage / 1024 + " KB/s on average (JKIT_NETWORK_MIN_SPEED=<KB/s> lowers it, 0: no average)";
                gaveUp.set(true);
            } else if (!text && now - windowStart.get() > idle.toNanos()) {
                if (received.get() - windowBytes.get() < MIN_BYTES_PER_WINDOW) {
                    why = "under " + MIN_BYTES_PER_WINDOW / 1024 + " KB in " + idle.toSeconds() + " s";
                } else {
                    windowStart.set(now);
                    windowBytes.set(received.get());
                }
            }
            if (why != null && stalled.compareAndSet(null, why)) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // the read fails either way
                }
            }
        }, checkMillis, checkMillis, TimeUnit.MILLISECONDS);
        try {
            byte[] buffer = new byte[1 << 16];
            long done = 0;
            int n;
            while ((n = in.read(buffer)) >= 0) {
                lastData.set(System.nanoTime());
                if (n == 0) {
                    continue;
                }
                done += n;
                received.set(done);
                if (offset + done > max) {
                    throw tooBig(uri, max);
                }
                try {
                    out.write(buffer, 0, n);
                } catch (IOException e) {
                    throw new LocalWriteException(e);
                }
                if (resume != null) {
                    resume.have = offset + done;
                }
                progress.update(offset + done, total < 0 ? -1 : offset + total);
            }
            if (stalled.get() != null) {
                throw new IOException("closed");
            }
        } catch (LocalWriteException e) {
            throw new IOException("cannot write the download: " + e.getMessage(), e.getCause());
        } catch (IOException e) {
            if (slow.get() && stalled.get() != null && stalled.get().startsWith("slow download")) {
                throw new SlowDownload(stalled.get());
            }
            if (stalled.get() != null) {
                throw new NetworkException(uri, new IOException(stalled.get()), gaveUp.get());
            }
            throw new NetworkException(uri, e);
        } finally {
            watchdog.shutdownNow();
        }
    }
}
