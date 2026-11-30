<h1>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="branding/jkit-wordmark-dark.svg">
    <img src="branding/jkit-wordmark.svg" alt="jkit" height="72">
  </picture>
</h1>

[![CI](https://github.com/adriandeleon/jkit/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/adriandeleon/jkit/actions/workflows/ci.yml)
[![Latest release](https://img.shields.io/github/v/release/adriandeleon/jkit?sort=semver)](https://github.com/adriandeleon/jkit/releases/latest)
[![Platforms](https://img.shields.io/badge/platforms-Linux%20%7C%20macOS%20%7C%20Windows-informational)](#install)
[![License: MIT](https://img.shields.io/github/license/adriandeleon/jkit)](LICENSE)

Installs and switches JDKs (20+ vendors), Maven, Gradle and sbt: per shell, per project or
globally. One native binary, no JDK needed to run it.

jkit is developed with [Claude Code](https://claude.com/claude-code), Anthropic's AI coding
agent: much of its code, tests and docs are written with it, and commits it helped write say so
(`Co-Authored-By: Claude`). Every change goes through the same checks: unit tests on Linux, macOS
and Windows, native builds, and signed, attested releases.

Website: <https://jkit-project.dev>

<img src="docs/images/jkit-demo.svg" alt="A terminal: jkit install jdk@21 downloads Temurin 21, checks Adoptium's signature and lists each folder and link it made; java -version runs it; jkit pin jdk@21 writes jkit.toml and lists the variables it set; jkit status shows the JDK the project picked">

## Quickstart

```bash
brew install adriandeleon/tap/jkit     # or see Install below
jkit hook --install                    # adds a short marked block to ~/.bashrc, ~/.zshrc or fish's config
# open a new shell, then:
jkit install jdk@21                    # the first JDK you install becomes the default
java -version
```

Then, as needed:

```bash
jkit search jdk                        # vendors and releases (jkit search jdk@21 zulu: every build)
jkit install jdk@lts zulu              # newest long-term-support release from a vendor
jkit use jdk@21 --global               # the default for new shells
jkit use jdk@17 zulu                   # only this shell
jkit install maven                     # also gradle@8.14, sbt
jkit pin jdk@21                        # record it in this project's jkit.toml
jkit exec jdk@17 -- mvn test           # one command, no shell change (scripts, CI, agents)
jkit status                            # what's active here, and why
jkit doctor                            # what's wrong with the setup, and how to fix it
jkit upgrade                           # newest build within each installed release (21.0.5 → 21.0.9)
jkit prune --dry-run                   # what old builds, leftovers and old cache prune would remove
jkit toolchains --maven                # list jkit's JDKs in ~/.m2/toolchains.xml (--gradle: gradle.properties)
jkit self-update                       # jkit itself (or how to, for brew, apt, dnf and winget)
```

## Why jkit

Next to SDKMAN, mise and asdf, jkit is narrower and stricter:

- Nothing changes out of sight: jkit prints the links, variables, files and folders it changes,
  and it writes outside `~/.jkit` and goes online only where [listed](#how-it-works).
- Downloads are checked against their published checksum, and the Temurin, Microsoft and Corretto
  JDKs, Maven 3.9.0+ and sbt also against their publisher's OpenPGP signature (Corretto publishes
  only the signature) ([how](#how-it-works)).
- One native binary. Running it needs no JDK, bash or plugins.
- JDKs from 20+ vendors through foojay. Projects keep their `.sdkmanrc`, `.tool-versions` or
  `.java-version`: jkit reads them.
- `jkit exec` and `--json` for scripts, CI, editors and agents.

What it doesn't do: it manages JDKs, GraalVM, Maven, Gradle and sbt, nothing else (no Kotlin,
JBang, Scala, Node, …); SDKMAN, mise and asdf cover far more tools. Windows support is a preview.

|  | jkit | SDKMAN | mise | asdf |
| --- | --- | --- | --- | --- |
| Runs as | one native binary | bash scripts (needs bash, curl, zip, unzip) | one binary | one binary, plus plugins (asdf-java needs bash 5) |
| Windows | native (preview) | WSL or Git Bash | native | not documented |
| Manages | JDKs, GraalVM, Maven, Gradle, sbt | about 80 SDKs | hundreds of tools | hundreds of tools, through plugins |
| Download checks | checksum or signature required; publisher signatures for 5 sources | checksum when its service has one | checksum when its catalogue has one | SHA-256 from the plugin's data |
| Project files | `jkit.toml`, `.sdkmanrc`, `.tool-versions`, `.java-version` | `.sdkmanrc` | `mise.toml`, `.tool-versions` (more once enabled) | `.tool-versions` |

As of November 2026, from each tool's own documentation; corrections are welcome as issues.
Details and command translations: [vs SDKMAN](https://jkit-project.dev/why/vs-sdkman/),
[vs mise and asdf](https://jkit-project.dev/why/vs-mise-asdf/),
[all of them](https://jkit-project.dev/why/overview/).

**Using Gradle or Maven toolchains?** They pick the JDK a build compiles and tests with. They
don't put `java` on your `PATH` or set `JAVA_HOME` for your shell, scripts, `jshell` or an IDE's
terminal; jkit does. The two work together: list jkit's JDKs in `~/.gradle/gradle.properties`
([Gradle](https://jkit-project.dev/guides/build-tools/#gradle-toolchains) then uses them instead
of downloading its own) or `~/.m2/toolchains.xml`
([Maven](https://jkit-project.dev/guides/build-tools/#maven-toolchains)).

## Status

jkit is new (first release November 2026) and before 1.0, and releases have come fast while it's
young; each change is in the [CHANGELOG](CHANGELOG.md). What already stays stable:

- Exit codes: `0` ok, `1` failure, `2` bad arguments, `3` not installed (`jkit exec` passes the
  command's own through, and `126`/`127` when it can't start or isn't found).
- `--json` documents: fields are only added; a removed, renamed or changed field bumps
  `schemaVersion` ([json.md](docs/json.md#versioning)).
- Project files: unknown keys and tools only warn, so a `jkit.toml` written for a newer jkit
  still works in an older one ([project-files.md](docs/project-files.md)).

Every pull request runs over 500 unit tests on Linux, macOS and Windows, and every push to main
builds the native binaries; releases are signed and attested and carry an SBOM
([SECURITY.md](SECURITY.md#release-artifacts)).

## Install

| Platform | |
| --- | --- |
| macOS (Apple Silicon, Intel), Linux | `brew install adriandeleon/tap/jkit` |
| Debian, Ubuntu (x64, arm64) | `sudo apt install jkit` from the [Vitrina](https://vitrina-project.dev) apt repository ([setup](https://jkit-project.dev/install/#apt)), or the `.deb` from the [releases](https://github.com/adriandeleon/jkit/releases): `sudo apt install ./jkit_*_amd64.deb` (`_arm64.deb` on ARM) |
| Fedora, RHEL, Rocky, Alma 9+ | the `.rpm`: `sudo dnf install ./jkit-*.x86_64.rpm` (`.aarch64.rpm` on ARM) |
| Windows x64 (preview) | `winget install AdrianDeLeon.jkit` (once winget-pkgs has merged the release), or the `.zip` from the releases; or the `.msi` (from 0.6.0), just for you or for all users. The `.msi` isn't code-signed yet, so SmartScreen warns when you open it. See [docs/windows.md](docs/windows.md) |
| Alpine and other musl Linux (x64) | the `-linux-x64-musl` `.tar.gz` from the releases (from 0.5.0; GraalVM can't build a musl binary for arm64 yet) |
| Anything else | a `.tar.gz` or `.zip` from the releases; put `jkit` anywhere on your `PATH` |

Linux builds, Homebrew's included, need glibc 2.34+ and zlib (Debian 12+, Ubuntu 22.04+, RHEL 9+);
the `-musl` builds are static and need nothing from the system. macOS builds need macOS 14+ (15
for 0.4.0 and earlier) and are signed and notarized. Pre-releases are on the releases page only.

To verify a download (`SHA256SUMS` and its signature, build attestations, the signed `.deb` and
`.rpm`), see [SECURITY.md](SECURITY.md#verifying-a-download).

`jkit self-update` replaces a jkit from a `.tar.gz` or `.zip` after checking it against the
release's signed `SHA256SUMS`; for Homebrew, apt, dnf and winget it prints that tool's upgrade command,
and for the `.msi` a command that installs the newer `.msi`.

## How it works

- jkit keeps its files in `~/.jkit` (below). Outside it, it writes only the hook that
  `jkit hook --install` adds (a marked block in `~/.bashrc` or `~/.zshrc`, or its own
  `~/.config/fish/conf.d/jkit.fish`), a project's `jkit.toml` (`pin`, `unpin`), the jkit binary
  (`self-update`), on Windows your user environment variables (`jkit env --install`), and the
  hook's temporary file in `$TMPDIR`, deleted after each command. After `jkit toolchains --maven`
  or `--gradle`, it also keeps its own entries in `~/.m2/toolchains.xml` or
  `~/.gradle/gradle.properties` current as JDKs come and go.
- Each command prints what it changed: links, variables, files and folders. Cached version lists
  are folded into one `cache` line; `install` leaves out that line and the folders its
  `installed … →` line names. `--json` lists every change.
- The global default is a link, `~/.jkit/global/<tool>`, which the hook puts on `PATH` and uses for
  `JAVA_HOME`, `MAVEN_HOME`, `GRADLE_HOME`, `SBT_HOME` and `GRAALVM_HOME`; point an IDE at
  `~/.jkit/global/jdk` and it follows `jkit use … --global`. `jkit use` without `--global`
  changes only the current shell, through the hook. `~/.jkit/current/` holds a link per release to
  its newest build, which `install`, `upgrade`, `remove`, `prune`, `sync` and
  `config set jdk.vendor` keep current (`jkit prune --links` does only that).
- Downloads come over https only and are checked against their source's checksum (SHA-256 or
  stronger; SHA-1 only, as for old Maven, installs marked unverified; none is refused, except for
  Corretto, which publishes only a signature). Temurin,
  Microsoft and Corretto, Maven 3.9.0+ and sbt are also checked against their publisher's OpenPGP
  signature, with keys built into jkit: a missing or bad one stops the install. `--allow-unverified`
  overrides both, marked unverified; `jkit search` marks builds with nothing to check ○.
  The keys are pinned, not fetched, so when a publisher starts signing with a new key, its builds
  are refused until a jkit release adds that key (`jkit self-update`): the trade-off for keys a
  compromised server can't swap. [Details](SECURITY.md#what-jkit-verifies).
- No telemetry and no background update checks. Only `install`, `search`, `sync`, `upgrade`,
  `pin`, `config set`, `self-update` and `doctor --network` go online, and only to
  [foojay](https://foojay.io) and the vendor download it lists, services.gradle.org, Maven
  Central, and GitHub (sbt's and jkit's own releases). `use`, `status`, `list`, `env`, `exec`,
  `doctor` and the shell hook never do.

| Path | What |
| --- | --- |
| `~/.jkit/tools/<tool>/<version>` | installed JDKs, Maven, Gradle and sbt |
| `~/.jkit/global/` | links to the global defaults |
| `~/.jkit/current/` | a link per release to its newest build (`current/jdk/21`, `current/jdk/21-zulu`, `current/maven/3.9`), for IDEs and Gradle: still there after `upgrade` and `prune` |
| `~/.jkit/index/` | version lists, cached 24 h (`--refresh` refetches, `--offline` uses only the cache) |
| `~/.jkit/tmp/` | work folders of a running `install`, `remove` or `self-update`; `jkit prune` clears leftovers |
| `~/.jkit/config.toml` | settings (below) |
| `JKIT_HOME` | moves all of it: an absolute path to a folder you (or root) own that others can't write to |

### Settings

`~/.jkit/config.toml` holds three: `jdk.vendor` (default `temurin`), `graalvm.vendor`
(`graalvm-ce`) and `shell.auto_switch` (switch on `cd`, default `false`). `jkit config` lists them
and where each value comes from; `jkit config set jdk.vendor zulu` changes the file, keeping its
comments. The file and the environment variables (vendors, proxy, offline, mirrors):
[docs/settings.md](docs/settings.md).

## Projects

A `jkit.toml` (or an existing `.sdkmanrc`, `.tool-versions` or `.java-version`) records a project's
versions. `jkit pin jdk@21` writes it, `jkit sync` installs what it asks for and switches this shell,
and with auto-switch on, bash, zsh and fish switch on `cd`. See
[docs/project-files.md](docs/project-files.md).

## More

- [docs/troubleshooting.md](docs/troubleshooting.md): `status`, `doctor` and `env`.
- [docs/agents.md](docs/agents.md): using jkit from scripts, CI and AI agents (`jkit exec`).
- [docs/json.md](docs/json.md): `--json` output for editors and tools.
- [docs/windows.md](docs/windows.md): the PowerShell hook, `jkit env --install`, the VC++ runtime.
- IDEs: point IntelliJ IDEA, VS Code, Eclipse or NetBeans at `~/.jkit/global/jdk`, which follows
  `jkit use … --global`, or at a release in `~/.jkit/current/jdk/` (`21`, `17-zulu`), which follows
  `jkit upgrade` within it
  ([how, for each](https://jkit-project.dev/guides/ides/)). [Editora](https://editora-project.dev/)
  0.29.0+ drives every jkit command itself.
- CI and containers: the same `jkit.toml` gives CI the versions developers have, on any CI
  ([GitHub Actions, GitLab, Jenkins](https://jkit-project.dev/guides/ci/)); multi-stage
  [Dockerfiles](https://jkit-project.dev/guides/docker/) (the musl build runs on Alpine). On
  GitHub Actions alone, `actions/setup-java` does the JDK part too.
- `jkit <command> --help` for every option. Tab completion comes with the hook (bash; zsh through
  bashcompinit).
- Building and contributing: [CONTRIBUTING.md](CONTRIBUTING.md); design notes in
  [docs/design/](docs/design/).

## Uninstall

```bash
jkit hook --uninstall          # takes the block out of your shell's startup file
jkit toolchains --maven --gradle --remove   # only if you ran jkit toolchains: its entries in ~/.m2 and ~/.gradle
rm -rf ~/.jkit                 # every install, link and setting
brew uninstall jkit            # or: sudo apt remove jkit, sudo dnf remove jkit, winget uninstall AdrianDeLeon.jkit
```

A `jkit` you installed by hand or with the install script goes with `rm` instead of a package
manager; after a `jkit self-update`, also delete the `jkit.old` it keeps beside it.

On Windows, first run `jkit env --uninstall` if you ran `jkit env --install`, and take the
`jkit hook pwsh | Out-String | Invoke-Expression` line out of your `$PROFILE`; then delete
`%USERPROFILE%\.jkit` and uninstall jkit in Settings → Apps (the `.msi`) or run
`winget uninstall AdrianDeLeon.jkit`.

## Not yet

Switching on `cd` in PowerShell, `jkit hook --install` for PowerShell, native fish and zsh
completion, signature checks for other JDK vendors (Gradle publishes no signatures), and
Windows on ARM natively.

## License

MIT, see [LICENSE](LICENSE). Bundled components are listed in
[THIRD-PARTY-NOTICES](THIRD-PARTY-NOTICES).
