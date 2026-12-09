# Changelog

All notable changes to jkit are documented in this file. The website's
[What's new](https://jkit-project.dev/whats-new/) pages are generated from it.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- `jkit toolchains --maven --dry-run` lists the JDKs `toolchains.xml` would get, so the list
  matches the count: early-access JDKs, which Maven's file leaves out, are listed only under
  Gradle's.
- Bad arguments exit 2, as other usage errors do, instead of 1: `jkit toolchains --remove`
  without `--maven` or `--gradle`, `jkit hook --auto-switch` without `--install`, and
  `jkit hook <shell> --install` or `--uninstall` for a shell other than bash, zsh or fish. An
  unknown shell there now says `unsupported shell: tcsh` and names the shells that work, not
  PowerShell's profile line.
- `jkit self-update --check` on a jkit from Nix, Scoop or another package manager, or a copy in
  `/usr/bin` no package owns, says to update it the way it was installed, not with
  `jkit self-update`, which won't replace it.

## [0.7.0] - 2026-12-08

### Added

- **`jkit toolchains`: Gradle and Maven toolchains see jkit's JDKs.** `jkit toolchains --maven`
  lists every installed JDK in `~/.m2/toolchains.xml`, between two marker comments, and
  `jkit toolchains --gradle` puts their folders in `org.gradle.java.installations.paths` in
  `~/.gradle/gradle.properties` (or `$GRADLE_USER_HOME`). Entries and paths of your own stay as
  they are. From then on `install`, `upgrade`, `remove`, `prune` and `sync` keep those entries
  current and say so. Without a flag, `jkit toolchains` only shows whether each file is current;
  `--dry-run` shows what would change, `--remove` takes jkit's entries out again, and
  `jkit doctor` warns about a file that lists JDKs that are gone. JDKs are listed with
  `config.toml`'s default vendor first; early-access JDKs are left out of `toolchains.xml`, where
  `<version>28</version>` would match a `[17,)` requirement ahead of the releases.
- **Links that survive upgrades: `~/.jkit/current/`.** One link per release points at its newest
  build: `current/jdk/21` (`config.toml`'s default vendor's, else the newest), `current/jdk/21-zulu`,
  `current/jdk/21-zulu-fx`, `current/maven/3.9`, `current/gradle/8.14`, `current/sbt/1`. Point an
  IDE's JDK, `org.gradle.java.home` or a script at one, and `jkit upgrade` plus `jkit prune` don't
  break it. `install`, `upgrade`, `remove`, `prune`, `sync` and `config set jdk.vendor` keep them
  current and print each link they change; `jkit doctor` warns about one that went out of date,
  and **`jkit prune --links`** fixes only those. Links and files of your own in `current/` are
  left alone: jkit only touches a link into its `tools/` under exactly the name it gives that
  build. Early-access builds get none.
- **`jkit install --dry-run`** (`-n`) shows which build would be installed, from which host, and
  what would check it (the publisher's signature, the checksum and its algorithm), or that it
  would be refused for having nothing to check; nothing is downloaded. `--json` reports it as
  `would-install` or `would-refuse`, as `jkit sync --dry-run` does. `jkit sync` takes `-n` too.
- **A broken download goes on from where it stopped**, with an HTTP Range request, as long as the
  server named the file's version (ETag or Last-Modified) and still serves it; the checksum and
  signature are checked on the whole file as before.
- **`JKIT_NETWORK_MIN_SPEED`** sets the slowest average speed, in KB/s, a download may keep up
  (32 by default; `0`: no minimum average), for slow links that could never install a JDK before.
  A stalled download still fails.
- **`jkit search` shows a count while it looks builds up** at foojay the first time
  (`looking up builds at foojay: 37 / 211`); afterwards the answers are cached for 24 hours.
- **`--json` anywhere among jkit's own words**: `jkit --json status`, `jkit config --json get
  jdk.vendor`. A command without `--json` says so (`jkit exec has no --json`).
- **`.sdkmanrc` reads Mandrel's and Liberica NIK's release ids**: `24.1.1.r23-mandrel` is Mandrel
  24.1.1 for Java 23, and `23.1.5.r21-nik` pins Liberica NIK for Java 21 (with a warning, since jkit
  lists NIK builds by their Java version).
- **`.java-version` reads `.tool-versions` names** such as `temurin-21`, as mise writes them.
- **`jkit self-update` keeps the old binary** as `jkit.old` beside the new one on Linux and macOS,
  until the next update, and says how to go back with one `mv`.
- **`jkit` and `jkit --help` end with where to start** (`jkit hook --install`, `jkit install
  jdk@21`, `jkit status`) and the docs' address; an empty home suggests `jkit install jdk@21`.

### Changed

- **A vendor in the version is refused instead of dropped.** `jkit install jdk@21.0.5-amzn` used to
  install Temurin 21.0.5, and `jdk = "21-zulu"` in `jkit.toml` pinned the default vendor. The
  command line now refuses it (`the vendor goes after it, with a space: jdk@21.0.5 corretto`), and
  a project file skips it with a warning that gives the long form to write. JavaFX written that
  way (`21-zulu-fx`, `21.0.5.fx-librca`) and words jkit can't place (`21-foo`) are refused too.
  Build labels as `java -version` prints them (`1.8.0_472-b08`, `21-LTS`) are part of the version.
  A CRaC build (`17.0.13-crac`) is refused: jkit doesn't install those.
- **A release pin never picks an early-access build.** With only `25-ea+30` installed, `jdk = "25"`
  used to be satisfied by it, and `upgrade` and `prune` then left it alone for good. Now the pin
  wants a release of 25; `status`, `sync`, `exec`, `env` and `use` add that an early-access build
  is installed and how to pin it instead (`jkit pin jdk@25-ea`).
- **Maven, Gradle and sbt versions in `.sdkmanrc` are exact**, as SDKMAN reads them: `gradle=8.10`
  is 8.10, not the newest 8.10.x. In `jkit.toml` and `.tool-versions` (as mise reads it) they are
  prefixes as before. `--json` pins have `exact`.
- **`lts` in a project file is skipped with a reason**: it moves when a new LTS comes out, so
  teammates would get different JDKs. `jkit pin jdk@lts` writes the newest LTS's number.
- **A `jkit.toml` says which pins it hides.** With a `jkit.toml` in a folder, jkit doesn't read
  the folder's `.sdkmanrc`, `.tool-versions` or `.java-version` at all; each pin of theirs that
  the `jkit.toml` doesn't repeat now gets one warning, with the `jkit pin …` that keeps it.
- **`jkit remove` refuses a build a running program uses** (a java, a Gradle daemon, mvn), as
  `jkit prune` keeps them; `--force` removes it anyway. Running programs are found by the paths in
  their command lines and, on Linux, the folder they run in: a best effort.
- **The zsh hook no longer runs `compinit`.** picocli's completion ran it when `compdef` wasn't
  defined yet: a second `compinit`, a `~/.zcompdump`, or compaudit's prompt when the hook line came
  before your own. jkit's completion now registers once your `compinit` has run, however late
  (zinit's turbo mode, zsh-defer); without one there is none, and `jkit hook --install` and
  `jkit doctor` say how to turn it on.
- **`jkit self-update` leaves package-managed installs alone**: a jkit from Nix or Scoop, or one in
  `/usr/bin` that dpkg and rpm don't own (pacman, apk, a copy by hand), is reported as `other`
  instead of being replaced in place.

### Fixed

- **`jkit exec` passes `@argfiles` to the command as they are.** `jkit exec -- java @opts.txt
  -version` put the file's lines in its place (picocli expands `@file` arguments by default),
  and then took the command for a tool: `error: command not found: -Xmx1g`.
- **GraalVM Community builds get their real version.** foojay lists its interim builds with a
  garbled `java_version` (25.4.4.1 for 25.0.4.1.1), which made `upgrade` offer an old build as
  the newest 25. jkit now reads the version from the build's file name, skips GraalVM CE's
  early-access dev builds, and finds the newest build (25.0.5.1) for `install`, `upgrade` and
  `search` alike. A build already installed under a garbled version (v0.6.0 installed GraalVM CE
  25.0.4.1 as 25.4.4.1) ranks below every real one, so `use`, `exec`, `prune`, the links and the
  toolchains files take a real build first; `jkit doctor` points it out and says how to remove it.
- **`java` and `JAVA_HOME` no longer drift apart.** After `export JAVA_HOME=/opt/jdk11
  PATH=/opt/jdk11/bin:$PATH` over a `jkit use jdk@21`, switching another tool put jkit's 21 back
  ahead of it on `PATH`. A `*_HOME` you changed by hand now keeps its tool's place on `PATH`.
  And the first global default (`jkit install` or `jkit use … --global` with none set yet) now
  reaches `java` in the shell it ran in: bash and zsh kept running the `java` they had found
  before it, as jkit's folder was on `PATH` already; the hook now runs `hash -r` after jkit.
- **A project file hidden by a folder others can write to is reported.** In a folder another user
  owns or every user can write to (a `build/` a container made), jkit doesn't look further up;
  `status`, `sync` and `doctor` now say which project file above was ignored and why.
- **`jkit hook --install` checks that `jkit` is on PATH.** The hook runs only when the shell finds
  `jkit`, so one installed from an unpacked archive did nothing in new shells, silently.
- **`jkit doctor` after `jkit hook --install`** says to open a new shell (or `eval` the hook in
  this one), not to install the hook again; when bash's login profile doesn't load `~/.bashrc`,
  itself or through `~/.profile` (or there is none, as on macOS), it adds what to put in it, since
  ssh and macOS Terminal open login shells.
- **`jkit env --install` on Windows reads `%USERPROFILE%` references.** An existing
  `%USERPROFILE%\.jkit\global\jdk\bin` entry got a second, expanded copy, and a `JAVA_HOME` written
  that way was saved off as if it were your own.
- **`jkit search`** shows each vendor's newest build rather than the one foojay lists last, marks
  a build whose download jkit would refuse as not installable, and quotes the newest version of
  a release without another vendor's build number. With no build of a release from a vendor, it
  points to the releases that vendor has, not to the same search again.
- **Oracle GraalVM `jdk@25` is the LTS update.** foojay lists an interim feature release (25i6)
  under the same version as the LTS update (25.0.5.1); jkit took the interim one. Now it takes
  the LTS update.
- **A version typed after a space is a usage error everywhere.** `jkit use jdk 21`, as
  `sdk use java 21` reads, looked for a vendor named 21 and exited 3, with an install hint that
  failed too; `use`, `exec` and `remove` now say `a version goes after @, not a space: jdk@21`
  and exit 2, as `install` and `pin` did; `latest` too (`jdk@latest`). An SDKMAN id typed so
  gets the form that works (`jdk@21.0.5 temurin` for `21.0.5-tem`), and a vendor typo
  (`jkit use jdk tem`) is an unknown vendor with a "did you mean" once foojay's vendor list is
  cached, or for SDKMAN's names (`tem`, `amzn`) at any time, instead of an install hint that failed.
- **An unknown command points to jkit's own.** The words SDKMAN, mise and jenv use get jkit's
  command for them (`uninstall`, `rm`: `jkit remove`; `ls`: `jkit list`; `global`, `default`:
  `jkit use … --global`; `local`: `jkit pin`; `current`, `which`: `jkit status`); otherwise only a
  near miss is suggested, not picocli's guesses (`uninstall` used to suggest `install`). The hint
  carries what was typed (`jkit global 17`: `jkit use jdk@17 --global`), and with `--json` the
  error is still that the command is unknown, not that jkit has no `--json`.
- **A JDK released since the cached list was saved is no longer called unreleased.** The list of
  releases stays cached however old it is, so in March a list from February said JDK 28 had
  no release yet; the calendar now decides as well. Early-access hints follow the release
  schedule (the release after next has builds only once the next one forks), and
  `jkit install jdk@28` with only early-access builds out says to add `--pre`, as `search` does.
- Usage errors read like the rest of jkit: `'isntall' isn't a jkit command`, `'bogus' isn't a
  jkit config command`, `unknown option: '--bogus'`, `jkit config set needs <value>`, instead of
  picocli's `Unmatched arguments from index 0: …`.
- Progress lines that update in place (downloads, `search`) check that stderr is a terminal, so
  `jkit search 2>log` keeps them out of the log and `jkit search | less` still shows them.
- An `upgrade` that waited for another jkit installing the same build no longer reports
  "upgraded", and still moves the global link to it.
- Clearer messages: `jkit status` without the hook says how to load it, then how to run one
  command with the project's versions; a build installed on its checksum alone names the
  checksum (`only its sha1 checksum was checked`); a signature by a key jkit doesn't know suggests
  `jkit self-update` or an earlier version; `jkit --help` no longer cuts `upgrade`'s
  description off at a colon; `status` suggests a release, not an early-access build, as the
  default to set; a JDK release years away isn't offered for install even with nothing cached;
  `--json` hints are free of the text output's column padding; `jkit hook tcsh` exits 2, as
  docs/json.md says for an unknown shell; `jkit doctor`'s login-profile check counts a
  `~/.profile` only when `~/.bash_profile` sources it, not when it merely names it; and the
  README's Uninstall section says to run `jkit toolchains --maven --gradle --remove` first.

## [0.6.0] - 2026-11-27

### Added

- **A Windows installer, `jkit-<version>-windows-x64.msi`.** It asks whether to install jkit
  just for you (in `%LOCALAPPDATA%\Programs\jkit`, on your user `PATH`, with no administrator
  rights) or for all users (in `%ProgramFiles%\jkit`, on the system `PATH`), and installs the
  same files as the `.zip`, Visual C++ runtime included. Unattended,
  `msiexec /i jkit-<version>-windows-x64.msi /qn` installs it just for you, and `ALLUSERS=1`
  installs it for all users. A newer `.msi` upgrades it in place, and uninstalling it in
  Settings → Apps takes jkit's folder off `PATH` again and leaves `%USERPROFILE%\.jkit`.
  `jkit self-update` on a jkit from the `.msi` prints a PowerShell command that downloads the
  newer `.msi`, checks it against the release's signed `SHA256SUMS` and installs it for the same
  users (`--json`: `installedWith` is `msi`). The `.msi` isn't Authenticode-signed, so SmartScreen
  may warn when you open it.

## [0.5.0] - 2026-11-26

### Added

- **`jkit env --install` (Windows) gives every program the global versions.** It sets
  `JAVA_HOME` and the other `*_HOME` variables in your user environment to jkit's global links,
  and puts their `bin` folders first on your user `PATH`, so cmd.exe, IDEs and programs started
  from Explorer follow `jkit use … --global` too, not only a hooked PowerShell. Each change is
  printed, a value it replaces included; the rest of `PATH` stays exactly as it was, `%VAR%`s
  and all. `jkit env --uninstall` removes only what it set. A value it replaces that is one of jkit's
  own installs isn't kept, and `--uninstall` doesn't put back a folder that no longer exists, and
  says so. `jkit doctor` says whether it's set
  up, and warns about a `java` in the system `PATH`, which comes first; `jkit use … --global`
  says whether programs outside PowerShell follow it.
- **`jkit prune` keeps builds a running program uses**, such as a JVM, an IDE or a Gradle daemon,
  and says which process; `--json` lists them as `inUse`. A `jkit use` in another shell that runs
  nothing from the build still can't be seen.
- **jkit runs on Alpine (x64).** Each release has a static Linux x64 binary linked against musl,
  `jkit-<version>-linux-x64-musl.tar.gz`, which needs nothing from the system (it also runs on
  glibc distributions older than the 2.34 the other builds need). `jkit self-update` on a musl
  system picks it; before, it refused. There's no arm64 musl build: GraalVM's native-image can't
  make one yet. It contains musl libc and zlib, whose licenses are in `THIRD-PARTY-NOTICES`.
- **`jkit doctor` reports leftover `*.jkit-tmp` files** from an interrupted write of a startup
  file, `config.toml` or `jkit.toml` (check `temp-files`), with the command that removes them.
- **`jkit reset` takes `--json`**, with or without `--global`.

### Changed

- **macOS builds need macOS 14 (Sonoma) or newer**, down from 15; the Homebrew formula says so too.
- **Installs don't wait on each other's downloads.** The install lock is held only to look at and
  change `tools/`, so parallel installs (two terminals, CI jobs sharing a home) download side by
  side, and `remove`, `prune` and `self-update` don't wait for a download. `prune` and `doctor`
  leave alone the folder a running install downloads into. On file systems without locks (some
  NFS), they name the folders they can't tell about, with their age, and delete none of them.
- **A first install in a shell with the hook sets `JAVA_HOME` right away** (or the tool's
  `*_HOME`), and says so; `jkit use … --global` does the same when it was unset. Before, it
  suggested `jkit reset jdk`, which did nothing. Right after `jkit hook --install`, jkit says to open
  a new shell instead of suggesting `jkit hook --install` again.
- **Shorter install output.** No folder lines that the "installed → folder" line already names,
  and no cache line (`--json` keeps both); an install refused for its signature is refused before
  the download, and "downloading …" is printed only once it starts.
- **Every Mandrel build is listed and installable**, as `<java>+<mandrel>` (`graalvm@21 mandrel`
  → `21+23.1.13`); before, foojay's builds of one Java release showed as one. Existing Mandrel
  installs keep working, and `jkit upgrade` offers the newest. Builds a vendor re-released under
  the same version (Corretto 11.0.20.9.1 after 11.0.20.8.1, Zulu, Liberica and others) resolve to
  the newest instead of whichever foojay listed first.
- After `pin` and `sync`, the hint for switching on `cd` is `jkit config set shell.auto_switch true`.
- `jkit doctor` suggests `jkit prune` for leftovers in `tmp/` instead of `rm -rf`.
- **`jkit install jdk@lts <vendor>`** (and `pin`, and `search` with a vendor) picks that vendor's
  newest LTS release, not the newest LTS of any vendor.
- **`~/.bashrc`, `~/.zshrc`, fish's file, `config.toml` and `jkit.toml` are written atomically**
  and synced to disk, keeping their permissions, owner and encoding (UTF-8 with or without a BOM,
  UTF-16, Latin-1); a symlinked startup file stays a symlink, and a read-only file is refused. On
  Windows, a file another program has open is retried, then written in place.
- **PATH follows a `*_HOME` you set yourself.** When the hook loads, and when you leave a project
  or run `jkit reset`, that home's `bin` comes first instead of jkit's global one, so `java` is
  `$JAVA_HOME/bin/java`, also for a home inside `~/.jkit/tools`. A `*_HOME` you change by hand
  while a project or `jkit use` applies is left as you set it when jkit's choice goes, and jkit
  says so. A trailing slash on it no longer puts its `bin` on PATH twice.
- **`export JKIT_AUTO_SWITCH=0` stops switching on `cd` in a shell that's already open**, and the
  `cd` hook does less work when nothing changes.
- **Ctrl-C stops an install or self-update cleanly.** Ctrl-C, SIGTERM or SIGHUP during a download
  deletes the partial file and says so. Ctrl-C then ends jkit by SIGINT, so a shell script running
  jkit stops too (exit 130 on Windows, or as a container's PID 1); SIGTERM and SIGHUP exit 143 and
  129. A SIGINT the shell set to be ignored (a background job) stays ignored. A Ctrl-C while the
  JDK unpacks no longer races jkit's cleanup: no "file not found" error, nothing left in `tmp/`, no
  partial install in `tools/`.
- **Slow downloads start again.** A download that, 30 seconds in, would take more than 10 more
  minutes reconnects once, so a slow CDN edge no longer holds an install for a quarter of an hour.
- **Progress in CI logs.** Without a terminal, download progress is a line at each quarter and at
  least every 30 seconds, so a long download doesn't leave the log silent.
- **Error messages show the home folder as `~`**, like the rest of the output, on every platform.
  Hints keep full paths, since a quoted `~` isn't expanded.
- **`jkit doctor` says where each default vendor comes from**, instead of "from config.toml" for a
  file that doesn't set it.
- Project: GitHub releases list the version's changelog entry and how to install it, instead of
  a list of pull requests; building jkit on a JDK older than 25, or a Maven older than the
  wrapper's, stops at once with a clear message.
- **PATH entries that move are reported** (`PATH  moved … ahead of …`, action `move` in
  `--json`), since a move changes which program runs; before, only added and removed entries were.
  Empty PATH entries (the current folder) are kept instead of dropped without a word.
- **`.tool-versions` reads more asdf and mise Java ids**: Corretto's `21.0.5.11.1` numbering,
  Semeru's `_openj9-…` suffix, Mandrel's `mandrel-<release>-java<N>`, `-javafx`, and `-jre`,
  `-lite` and `-musl` builds (pinned as the vendor's full JDK, with a warning). A Zulu release
  number such as `zulu-21.38.21` pins the major, with a warning, and an unknown vendor is warned
  about when the file is read instead of failing at `sync`.
- **`jkit env --install` (Windows) keeps a `JAVA_HOME` or other `*_HOME` of your own** that it
  replaces, in `JKIT_SAVED_<TOOL>`, and `jkit env --uninstall` puts it back; each change is printed.
- `jkit search` says when nothing matches (`no jdk build matches jdk@21.0.99`) and what to search
  for instead, rather than printing an empty table or only the legend.
- When `jkit install` finds no matching build, "available from:" lists only vendors that have that
  version; when none has it, the hint says so and names the newest build of that release.
- `jkit self-update` no longer holds the install lock while it downloads and tests the new binary,
  so installs, `remove` and `prune` elsewhere don't wait for it.
- With several project files, hints and warnings name the file that pins each tool, and the `cd`
  line names the files properly (`~/p (.sdkmanrc, .tool-versions)`).
- `jkit remove` says what uses a build ("the global maven", "this shell's jdk (chosen with jkit
  use)"), and mentions the link `--force` removes only when there is one.
- Leaving a project says `maven unset (no global maven)` for a tool with no global version, instead
  of "back to the global versions".
- The `.deb` and `.rpm` descriptions say to set up the shell with `jkit hook --install`.
- **`jkit search` and `jkit install` point out builds from a vendor that stopped updating a
  release.** openjdk (jdk.java.net) and GraalVM CE publish only the first updates of each release,
  so `jkit install jdk@21 openjdk` got 21.0.2 from January 2024 without a word. Search now marks a
  vendor's newest build that is two or more updates behind the newest update at least two vendors
  have (`↓ behind: newest 21 is 21.0.9`; for JDK 8, two quarterly releases), and install warns and
  says where the newest build is. Only OpenJDK update numbers count: GraalVM distributions' own
  release numbers (Gluon 21.2, GraalVM CE 25.4) don't. `--json` has a `behind` field.
- **`jkit upgrade` stays within a Maven or Gradle minor release** (3.9.9 → 3.9.11, not 3.10.2), as
  its help says; JDK, GraalVM and sbt lines are still the major version. "is up to date" also says
  when the global points at an older build of that line, and how to move it. `jkit prune` treats
  builds as superseded the same way. `--json` lines gain `release`.
- **Without the shell hook, `jkit status` no longer sends you to `jkit sync`** for a pin that is
  installed (sync then said the hook wasn't active): it says the hook is missing and offers `jkit
  exec` or setting the hook up. "the global … isn't applied" is one line, not one per tool.
- `.java-version` reads jenv's names: `temurin64-21.0.5` and `corretto64-21` pin that vendor, and
  `openjdk64-17.0.2` pins 17.0.2 from any vendor.
- When only pre-releases match, `jkit search` says to add `--pre` (`jkit search maven@4`).
- Builds checked by their checksum alone say so (`checksum checked (sha256)`), as signed ones say
  `signature checked: …`: Zulu, Gradle, GraalVM CE, openjdk and others.
- `jkit doctor --network` skips its check in offline mode (`JKIT_NETWORK_OFFLINE`) and says so;
  jkit warns when `JKIT_OFFLINE`, which it doesn't read, is set.
- On `cd`, a project file whose pin jkit can't read says "it pins nothing jkit can read" and points
  to `jkit status`, instead of "it pins nothing".
- `jkit use … --global` for the install that already is the global says so instead of printing the
  link as changed; `--json` has `"changed": false`.
- A command given no tool (`jkit reset`) says to name one and lists the tools, instead of picocli's
  "Missing required parameter".
- `semeru-certified` in `.tool-versions` gets a warning that jkit pins open Semeru.

### Fixed

- **The zsh hook loads completion with `setopt nounset`** (`set -u`): picocli's completion script
  read `$BASH_VERSION` unguarded, and zsh stopped the hook's `eval` there, so Tab completion never
  loaded.
- **The hook puts the global versions first on PATH even when PATH has them further back.** On
  Windows, `jkit env --install` puts them on the user PATH, which Windows puts after the system
  one, so a hooked PowerShell ran the system's `java` with jkit's `JAVA_HOME`; macOS's
  `path_helper` did the same in a nested login zsh. `jkit reset` and leaving a project move the
  `bin` that comes back to the front too, and say so. In fish the order is put back once more at
  the first prompt, after `config.fish` (Homebrew's `fish_add_path --move`).
- **Loading the zsh hook no longer turns on `COMPLETE_ALIASES` or defines a `compopt` alias**
  (from picocli's completion script), which broke completion of your aliases; zsh's
  `warn_create_global` no longer warns about the hook either.
- **Windows:**
  - The PowerShell hook and `jkit env --shell pwsh` keep paths with accents intact (`C:\Users\José`
    arrived as `JosÚ`): their output is ASCII only.
  - `jkit hook --install` no longer writes a bash block for Git Bash, which made every Git Bash
    start fail; it gives the PowerShell `$PROFILE` line instead, and `jkit hook bash
    --uninstall` takes out a block an older jkit added.
  - `jkit exec ./gradlew build` works: a path is resolved against the command's folder and tried
    with `.exe`, `.cmd` and `.bat`.
  - The console shows `->`, `...`, `+`, `o`, `*` where its code page lacks jkit's symbols, instead
    of `?` (as with `LANG=C`); `--json` writes `\u` escapes there instead.
  - `mklink`'s error messages keep accented characters.
- **The hook no longer runs a `./jkit` or `bin/jkit` of the current folder** when its saved jkit is
  gone and PATH has `.` or another relative entry.
- An install no longer waits for another jkit's install of a different build whose name starts
  the same (the JavaFX build of the same version, Maven 4.0.0-rc-4 when installing 4.0.0); the
  waiting line says Ctrl-C stops it.
- jenv's `oracle64-1.8…` and `oracle64-11…` names are skipped with a warning that says why: Oracle
  offers JDK 8 and 11 only after a sign-in. Warnings about jenv names quote the name as written.
- **`jkit sync` no longer fails with "jkit can't read that pin"** when `.sdkmanrc` pins a JDK and a
  `.java-version` beside it holds something jkit can't read: the first file that mentions a tool
  decides it. In `.sdkmanrc` the last line for a tool decides, as in `sdk env`, and in
  `.tool-versions` the first one, as in asdf; the other is ignored with a warning. A pin jkit
  can't read in an earlier file no longer gives way to a later file's pin, which it used to.
- **A second install of the same build no longer downloads it again**: it waits for the first,
  and downloads only if that one failed.
- **`jkit install … --offline` uses what `jkit search … --offline` cached.** Before, it failed with
  "this lookup isn't cached" right after a search; when the cache can't answer, the error names the
  search that fills it.
- **The "available from:" hint no longer says "no other vendor has jdk@X" on a guess**: a vendor
  whose list couldn't be fetched counted as not having it. These lookups now run in parallel, and
  not at all offline.
- The shell hook no longer leaves an empty `jkit-env.*` file in the temp folder after an
  interrupted run: the next run removes it (bash, zsh, fish), and PowerShell always does.
- A decimal version in a table (`version = 3.9` under `[tools.maven]`) is reported on its own line,
  not at the table's header with a made-up `3.10`.
- The warning that a lookup couldn't be cached shows the cache folder as `~/.jkit/index`, and is
  printed once.
- **`jdk = 21` in `jkit.toml` (a TOML number, not a string) pins JDK 21.** Before, it was skipped
  with a warning and `jkit sync` passed, saying the project pins no tools, so CI went on with the
  wrong JDK. A decimal such as `maven = 3.10`, which TOML reads as 3.1, is refused with a warning to
  quote it, and `jkit sync` now fails, installing nothing, when a file pins a tool it can't read.
- A lookup no longer fails when its answer can't be saved to the cache (a full disk, a read-only
  folder); jkit warns once and carries on.
- An archive with colliding entries (a file and a folder of the same name) is refused as a broken
  archive, instead of an error about something in the way in `~/.jkit/tmp`.
- On Windows, `jkit self-update` no longer fails when an older jkit that is still running holds
  `jkit.exe.old`: the old binary is set aside as `jkit.exe.1.old` (and so on), and the next
  self-update deletes them all.
- `jkit env --install --json` and `--uninstall --json` include `schemaVersion`, like every other
  document.
- A build from main says 0.5.0-SNAPSHOT, not 0.4.0-SNAPSHOT, so `jkit self-update` doesn't take it
  for an older version than 0.4.0.
- **`jkit hook --install` no longer breaks bash or zsh when the startup file has Windows (CRLF)
  line endings**: the block is always LF. `--uninstall` removes only the block and leaves every
  other byte as it was; `jkit pin` and `unpin` keep `jkit.toml`'s line endings too.
- **A `JAVA_HOME` (or other `*_HOME`) you set yourself is no longer lost** when a project or
  `jkit use` overrides it: jkit keeps it in `JKIT_USER_<TOOL>`, says so, and gives it back when
  you leave the project or run `jkit reset`.
- **`jkit exec`: Ctrl-C stops the shell script it runs in.** After a real Ctrl-C, jkit ends by
  SIGINT like its command; a command that only exits 129, 130 or 143 passes that code on, and
  SIGTERM or SIGHUP give 143 or 129, as documented. A Ctrl-C right as the command starts no longer
  leaves it running.
- **`jkit reset <tool>` leaves a `JAVA_HOME` you set yourself alone** when jkit hadn't chosen that
  tool, and says there was nothing to reset.
- **`jkit hook --install` and `--uninstall` find jkit's block when it's indented** or has trailing
  spaces; with its end marker missing, both say so and change nothing.
- **PowerShell: `use`, `reset`, `pin`, `sync` and `exec` work with the hook loaded.**
  - The hook applied changes by running a script file, which Windows PowerShell's default
    execution policy blocks, so jkit reported changes the shell never got; it no longer runs a
    file. [docs/windows.md](docs/windows.md) says how to let Windows PowerShell load the hook from
    `$PROFILE`.
  - PowerShell drops a bare `--` from a function's arguments, so `jkit exec jdk@21 -- java
    -version` failed with `Unknown option: '-version'`; the hook puts the `--` back.
  - `jkit pin` and `jkit sync` no longer suggest `shell.auto_switch`, which PowerShell's hook
    can't do yet (and warned about in every new shell); `jkit config set shell.auto_switch true`
    says it changes nothing in PowerShell and that `jkit sync` applies a project's versions.
- **The Windows zip starts without the Visual C++ Redistributable.** It now ships Microsoft's
  `VCRUNTIME140.dll` and `VCRUNTIME140_1.dll` next to `jkit.exe`. `jkit self-update` replaces
  DLLs already there, and never adds them to a folder without them.
- Corretto's catch-all "latest" entries no longer show up in `search` or get picked by `install`.
- Ctrl-C while copying an install to another disk no longer leaves `tools/.<name>.partial` behind.
- **zsh: the `cd` hook no longer runs in `$( )` subshells**, so prompt themes don't show jkit
  messages.
- Versions with `-dev`, `-preview`, `-pre` or `-nightly` count as pre-releases, and a build label
  such as `+11-src1` no longer makes a version one.
- An archive entry name the file system can't hold gives the "unsafe to unpack" error instead of
  an unexpected error.
- Proxy passwords in `HTTPS_PROXY` or `JKIT_NETWORK_PROXY` keep a literal `+`.
- `jkit use jdk@99` and `jkit exec jdk@99` no longer suggest installing a release that doesn't
  exist.
- Every bad `jkit config set` argument exits 2, as an unknown vendor already did.
- `jkit hook --uninstall` refuses, instead of deleting your lines, when a stray `# >>> jkit >>>`
  marker sits before jkit's block; `jkit doctor` finds the temporary files of an interrupted write
  next to a startup file that is a symlink.
- An install that lost a race to another jkit no longer suggests making it the default when it
  already is.
- `jkit hook --help` examples line up, and `jkit exec --help` mentions SIGHUP.

### Security

- **foojay's vendor synonyms can no longer turn one vendor into another.** A distributions answer
  listing "temurin" as a synonym of Zulu made `jkit install jdk@21` install a Zulu-labelled build,
  skipping Temurin's signature check and download-server pin, and that answer was cached.
  Temurin (and `adoptium`), Microsoft and Corretto are now known without asking foojay, a
  distribution's own name or a name jkit reads as an alias always means that vendor, and a
  synonym two distributions claim is ignored.
- **Zulu, Liberica, SapMachine, Semeru, Oracle, GraalVM CE, Oracle GraalVM and Mandrel downloads
  must come from the vendor's own server**, as Temurin, Microsoft and Corretto already did. jkit
  has no key for these vendors and their checksum comes from foojay, so before, a compromised
  foojay could choose both the file and its checksum. A foojay mirror (`JKIT_SOURCES_FOOJAY_URL`)
  must keep their links; one on localhost may serve its own.
- **The update command `jkit self-update` prints for an `.rpm` or a `.deb` installed from a file
  checks the package** against the release's signed `SHA256SUMS` before `sudo dnf install` or
  `sudo apt install`, since dnf and apt don't check the signature of a package given as a file or
  URL; self-update checks `SHA256SUMS.asc` first for these installs too.
- **`jkit self-update` no longer moves a release onto a pre-release**, even a signed one marked as
  the latest release.
- **A failed lookup falls back to a cached version list at most a week old.** An older one fails,
  with a hint to use it on purpose with `--offline`, which still uses any cached copy. Before, a
  network that kept jkit from foojay or Maven Central kept it on an old list indefinitely.
- `jkit install … --offline` drops a cached build whose version is another major's, as it does
  online.
- PowerShell's environment file in `/tmp` (Linux, macOS) is readable by its owner only.
- **`--json` output escapes Unicode tag characters (U+E0000–E007F)**, which can hide ASCII text
  from a reader, as text output already did; both now use one list of hidden characters.
- **A later self-signature without key flags no longer turns a vendor's key into "not a signing
  key"** (gpg's addrevoker or a new user ID makes one): key flags and expiry are read from the
  signature RFC 9580 names. For Corretto, whose signature is the only check, this could have
  refused every build.
- **The installer itself refuses a download with no checksum and no signature** (unless
  `--allow-unverified`), not only the commands that call it, and the vendors whose signatures jkit
  checks are kept in one list.
- **A signature counts only when its key may sign and is strong enough**: marked for signing
  (by its self-signature, or for a subkey its binding signature), RSA of 2048 bits or more, EdDSA
  or ECDSA, and not expired when it signed. Before, an encryption subkey, an expired subkey, or
  Guillaume Nodet's old DSA-1024 key in jkit's Maven keys would have passed.
- **Temurin and Microsoft JDKs are always checked against the vendor's OpenPGP signature**, the
  `.sig` the vendor publishes next to the download, whether or not foojay lists one. Some current
  Temurin builds (21.0.13+9, 25.0.5+8) installed on foojay's checksum alone. Temurin builds from
  before Adoptium started signing (before 8u342, 11.0.16, 17.0.4, 18.0.2) install on their
  checksum, and jkit says only the checksum was checked. A signing vendor's download link with no
  file name, or one in its query string, is refused rather than installed without a signature.
- **foojay can't steer a JDK around its signature check.** jkit takes only builds of the vendor and
  major release you asked for, and takes Temurin, Microsoft and Corretto downloads only from the
  vendor's own release links, in their exact shape and with the listed file name (Adoptium's
  GitHub releases, aka.ms/download-jdk, corretto.aws); a build listed anywhere else is refused.
  GitHub serves a fork's commits under `github.com/adoptium/…/archive/`, so a host check alone
  wasn't enough. A foojay mirror of your own (`JKIT_SOURCES_FOOJAY_URL`, https) may serve the
  builds these vendors signed, whose signature and version are still checked.
  [SECURITY.md](SECURITY.md) says what that does and doesn't guarantee.
- **A signed build must be the version asked for.** After a good signature, jkit checks every part
  of a JDK's version, and now Maven's (`lib/maven-core-<version>.jar`) and sbt's too, so a build the
  publisher signed for another version is refused.
- **Corretto builds from 2019** (8u222, 8u232, 11.0.4, 11.0.5), signed with Amazon's since-retired
  keys, are refused with a message that says so and suggests a newer build or
  `--allow-unverified`, instead of a self-update; `jkit search` marks them ○.
- **The `.deb` and `.rpm` are signed** with the key the Vitrina apt repository signs with
  (`8486A7AF4FC8FEE93D83CDB4EA5FA138C2C09C4A`, at https://vitrina-project.dev/vitrina.asc), so
  apt and dnf users trust one key. After `sudo rpm --import https://vitrina-project.dev/vitrina.asc`,
  `rpm -K` and `dnf` check an `.rpm`; `debsig-verify` checks a `.deb`. Installing without the key
  imported works as before.
- Signature files are downloaded with a 64 KB limit, not up to 2 GB and checked afterwards.
- Unpacked JDKs, Maven, Gradle and sbt are no longer group-writable.
- `jkit self-update` for a `.deb` installed from a file prints a command that downloads into a
  private `mktemp -d` folder instead of a fixed `/tmp` name.

## [0.4.0] - 2026-11-24

Settings, disk space, self-updates and signature checks.

### Added

- **`jkit config`** lists every setting, its value and where that value comes from (an environment
  variable, `config.toml` or the default). `jkit config set jdk.vendor zulu` and
  `jkit config unset jdk.vendor` change the file and keep its comments.
  [Reference](https://jkit-project.dev/reference/commands/config/)
- **`jkit prune`** frees disk space: older builds in a release line once a newer one is installed
  (never one that is global, used in this shell or pinned here), folders left by interrupted
  installs, and cached version lists older than 30 days. `--dry-run` shows what would go and how
  much space it frees. [Reference](https://jkit-project.dev/reference/commands/prune/)
- **`jkit self-update`** updates jkit itself. A jkit from a release archive is replaced in place
  after checking the download against the release's `SHA256SUMS`, which must be signed by jkit's
  release key (`SHA256SUMS.asc`, built into jkit); for Homebrew, apt, dnf and winget it prints
  that tool's upgrade command. `--check` only says whether a newer jkit is out.
  [Reference](https://jkit-project.dev/reference/commands/self-update/)
- **`jkit search` marks what `jkit install` would refuse.** `○` marks a build with no published
  checksum and no signature jkit checks (it needs `--allow-unverified`), and a blank cell one
  with no direct download, such as Oracle 11. `--json` adds `downloadable` and `verifiable` to
  each build. [Reference](https://jkit-project.dev/reference/commands/search/)

### Changed

- **`eval "$(jkit env)"` fails when `jkit env` does.** On failure it prints `false` on stdout
  (`throw '…'` for PowerShell), so a `set -e` script or CI step stops there.
  [Reference](https://jkit-project.dev/reference/commands/env/)

### Fixed

- Corretto 8 installs again: jkit reads its `version.txt`, as it has no `release` file.
- `jkit self-update --check` works while the newest release has no signature.
- `jkit upgrade jdk zuluu` says `unknown JDK vendor` with a suggestion (exit 2) instead of finding
  nothing to upgrade.
- `jkit config set jdk.vendor "SAP Machine"` accepts foojay's other names for a vendor.
- `jkit config set` and `jkit config unset` can repair a `config.toml` with a wrong value.
- `jkit prune` carries on past a build it can't remove.

### Security

- **OpenPGP signature checks.** Temurin, Microsoft and Corretto JDKs, Maven 3.9.0 and later, and
  sbt are now checked against their publisher's signature, with keys built into jkit, on top of
  the checksum. A signature that doesn't match stops the install. So does one jkit can't fetch,
  read, or tie to the publisher's keys, unless you pass `--allow-unverified`, which installs on
  the checksum alone, marked unverified. Expect that with a Maven release by a new Apache release
  manager, until a jkit release adds their key. Corretto publishes no checksum, so its signature
  is the check, and Corretto installs no longer need `--allow-unverified`.
  [Security](https://jkit-project.dev/reference/security/)

## [0.3.0] - 2026-11-24

The first public release.

### Added

- **Project files and switching on `cd`.** `jkit pin`, `jkit unpin` and `jkit sync` write and
  apply a `jkit.toml`. With auto-switch on, bash, zsh and fish switch to a project's versions when
  you `cd` into it, and back when you leave. [Projects](https://jkit-project.dev/guides/projects/)
- **`jkit hook --install`** adds the hook to `~/.bashrc`, `~/.zshrc` or fish's `conf.d` for you,
  and `--uninstall` takes it out.
- **sbt**, next to the JDKs, GraalVM, Maven and Gradle.
- **`jkit exec`** runs one command with the right versions and no shell change, for scripts, CI
  and AI agents. [AI agents](https://jkit-project.dev/guides/ai-agents/)
- **`jkit status`, `jkit doctor` and `jkit env`** say which version is active here and why, check
  the setup and say how to fix each problem, and print the environment for CI and IDEs.
  [Troubleshooting](https://jkit-project.dev/help/troubleshooting/)
- **Packages**: Homebrew, apt (through the Vitrina repository), winget, `.deb`, `.rpm`, and zips
  for every platform. macOS binaries are signed and notarized.

### Changed

- **Every change is printed**: each file, folder, link and variable a command touches.

### Fixed

- Many fixes from security and correctness reviews: archive extraction, installs, network
  handling, shells, and the release pipeline.

## [0.2.2] - 2026-11-22

### Added

- Reads project files: `jkit.toml`, `.sdkmanrc`, `.tool-versions` and `.java-version`.
- `--json` output for editors and scripts. [JSON output](https://jkit-project.dev/reference/json/)
- Reports environment and link changes after each command.
- Signed and notarized macOS binaries for arm64 and x64 (macOS 15 or newer).

## [0.2.0] - 2026-11-20

### Added

- `jkit upgrade`: the newest build of each installed major version.
- `jkit search jdk` shows every vendor against every major version as a grid.
- Bash tab completion.

### Changed

- JavaFX builds and plain builds are kept apart.

## [0.1.1] - 2026-11-20

### Fixed

- Clear errors for unknown vendors and network failures.

## [0.1.0] - 2026-11-20

The first build: install and switch JDKs, Maven and Gradle.

[Unreleased]: https://github.com/adriandeleon/jkit/compare/v0.7.0...HEAD
[0.7.0]: https://github.com/adriandeleon/jkit/releases/tag/v0.7.0
[0.6.0]: https://github.com/adriandeleon/jkit/releases/tag/v0.6.0
[0.5.0]: https://github.com/adriandeleon/jkit/releases/tag/v0.5.0
[0.4.0]: https://github.com/adriandeleon/jkit/releases/tag/v0.4.0
[0.3.0]: https://github.com/adriandeleon/jkit/releases/tag/v0.3.0
[0.2.2]: https://github.com/adriandeleon/jkit/releases/tag/v0.2.2
[0.2.0]: https://github.com/adriandeleon/jkit/releases/tag/v0.2.0
[0.1.1]: https://github.com/adriandeleon/jkit/releases/tag/v0.1.1
[0.1.0]: https://github.com/adriandeleon/jkit/releases/tag/v0.1.0
