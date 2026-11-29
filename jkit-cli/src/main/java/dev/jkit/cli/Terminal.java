package dev.jkit.cli;

import java.nio.file.Files;
import java.nio.file.Path;

/** Whether stderr, where jkit's progress goes, is a terminal: a line updated in place needs one. */
final class Terminal {
    private Terminal() { }

    /**
     * On Linux, what file descriptor 2 is: {@code jkit search 2>log} writes no {@code \r} lines
     * into the log, and {@code jkit search | less} still shows progress. Elsewhere, whether there
     * is a console, which Java can tell only for stdin and stdout together.
     */
    static boolean stderr() {
        Path fd = Path.of("/proc/self/fd/2");
        try {
            if (Files.isSymbolicLink(fd)) {
                String target = Files.readSymbolicLink(fd).toString();
                return target.startsWith("/dev/pts/") || target.startsWith("/dev/tty") || target.equals("/dev/console");
            }
        } catch (Exception | Error e) {
            // can't be told this way
        }
        return System.console() != null;
    }
}
