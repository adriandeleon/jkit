# Project files

A project file records the JDK, GraalVM, Maven, Gradle and sbt a repository builds with.
`jkit sync` installs what it asks for and switches the current shell to it; with auto-switch on,
every shell with the jkit hook switches when you `cd` into the project and back when you leave.

```console
$ jkit pin jdk@21
$ jkit pin maven@3.9
$ cat jkit.toml
# Versions jkit uses in this project: jkit sync installs them.
[tools]
jdk = "21"
maven = "3.9"
$ jkit sync
```

## `jkit.toml`

```toml
[tools]
jdk = "21"                                        # newest installed 21, any vendor
maven = "3.9"
gradle = "8.14.3"                                 # exact
graalvm = { version = "25", vendor = "graalvm-ce" }
# jdk = { version = "21.0.9+10", vendor = "zulu", fx = true }   # the long form
```

- Keys: `jdk` (or `java`), `graalvm`, `maven` (or `mvn`), `gradle`, `sbt`.
- `version` matches as a prefix: `"21"` is any 21, `"21.0.9+10"` one build. Left out or `"latest"`
  means newest. Write an exact build (or run `jkit pin --exact`) for reproducible builds; there is
  no separate lock file. A release version never matches an early-access build: `"25"` needs a
  release of 25, even with `25-ea+30` installed; write `"25-ea"` to pin early access.
- `"lts"` isn't a pin (it moves when a new LTS release comes out, so teammates would get different
  JDKs) and is skipped with a warning; `jkit pin jdk@lts` writes the newest LTS's number.
- A vendor goes in `vendor`, not in the version: SDKMAN's `"21.0.5-amzn"` or `"21-zulu"` is skipped
  with a warning that gives the long form to write (`jdk = { version = "21.0.5", vendor =
  "corretto" }`), and on the command line `jdk@21-zulu` is refused with `jdk@21 zulu` as the hint.
  JavaFX written that way (`"21-zulu-fx"`) goes in `fx = true`, and a word jkit can't place
  (`"21-foo"`) is skipped too; a build label such as `8u472-b08` or `21-LTS` is part of the
  version. A CRaC build (`17.0.13-crac`) is skipped: jkit doesn't install those.
- `vendor` (JDK and GraalVM only) uses the same names as the command line. Left out, jkit prefers
  your default vendor and otherwise takes the newest matching install from any vendor, so the file
  works on machines with different defaults.
- `fx = true` asks for a JavaFX build.
- `sbt` picks the launcher only: the sbt version a build runs on still comes from its
  `project/build.properties`.
- Unknown keys or tools give a warning naming the file and line, not an error, so a file written
  for a newer jkit still works. Versions and vendors must be plain text (letters, digits, `. + _ -`);
  anything else is skipped with a warning.
- Quote versions. A whole number (`jdk = 21`) is read as `"21"`, but a decimal (`maven = 3.10`) is
  skipped with a warning: TOML has already made it 3.1.
- `jkit sync` fails, installing nothing, when a file pins a tool it can't read (a malformed
  version, a decimal, an unknown SDKMAN suffix, …); an unknown tool or key only warns.

`.jkit.toml` works too, for those who want it hidden; `jkit.toml` wins when both are there.
A folder with a `jkit.toml` (or `.jkit.toml`) is read from that file alone: its `.sdkmanrc`,
`.tool-versions` and `.java-version` aren't read, and jkit warns about each of their pins the
`jkit.toml` doesn't repeat, with the `jkit pin …` that keeps it (run anywhere under the
project, it edits that `jkit.toml`).

## Other files jkit reads

jkit reads these so existing repositories work unchanged, and never writes them. Several in one
folder are read together: the first file in this list that mentions a tool decides it, even when
jkit can't read that entry (a later file doesn't stand in for it). Within `.sdkmanrc` the last
line for a tool decides, as `sdk env` runs `sdk use` for each line in turn; within `.tool-versions`
the first one does, as in asdf. The other is ignored with a warning.
Hints and warnings name the file that set each tool.

| File | Example | Notes |
|---|---|---|
| `.sdkmanrc` | `java=21.0.5-tem`, `maven=3.9.9` | SDKMAN's vendor suffixes map to jkit's vendors (`tem` temurin, `zulu`, `amzn` corretto, `librca` liberica, `ms` microsoft, `sapmchn` sapmachine, `sem` semeru, `graalce` graalvm-ce, `graal` graalvm, `nik` liberica-nik, `mandrel`, `oracle`, `open` openjdk, `kona`, `albba` dragonwell, `jbr` jetbrains, `trava` trava, `bsg` bisheng). `21.0.5.fx-zulu` means a JavaFX build. Mandrel's and Liberica NIK's release ids are read too: `24.1.1.r23-mandrel` is Mandrel 24.1.1 for Java 23, and `23.1.5.r21-nik` pins Liberica NIK for Java 21, with a warning (jkit lists NIK builds by their Java version). Older GraalVM release ids (`22.3.r17-grl`) and CRaC builds (`17.0.13.crac-zulu`) are skipped with a warning. Maven, Gradle and sbt versions are exact, as in SDKMAN: `gradle=8.10` is 8.10, not 8.10.2. Other candidates are skipped with one warning. |
| `.tool-versions` (asdf, mise) | `java temurin-21.0.5+11.0.LTS`, `maven 3.9.9` | asdf names map to jkit's (`adoptopenjdk` temurin, `graalvm-community` graalvm-ce, …). Only the first version on a line counts. `system`, `ref:` and `path:` are skipped. Corretto's `21.0.5.11.1` reads as 21.0.5 (`8.432.06.1` as 8.0.432), Semeru's `_openj9-…` is dropped, `mandrel-23.1.5.0-Final-java21` is Mandrel for Java 21, `-javafx` / `-fx` asks for JavaFX, and `-jre`, `-lite` and `-musl` are pinned as the full JDK with a warning (the C library follows the machine). A Zulu release number (`zulu-21.38.21`) pins only the major, with a warning: write the Java version (`zulu-21.0.5`) to be exact. `semeru-certified` is pinned as open Semeru, with a warning. Old GraalVM release ids (`graalvm-22.3.0+java17`) are skipped, and an unknown vendor gets a warning. Versions are prefixes, as mise reads them (`mise use gradle@8` writes `gradle 8`, the newest 8.x). `lts` is skipped, as in `jkit.toml`. |
| `.java-version` | `21`, `17.0.2`, `temurin64-21.0.5`, `temurin-21` | jdk only; `.tool-versions` names (`temurin-21`, as mise writes them) are read like they are in `.tool-versions`; `1.8` reads as 8, and a plain number means any vendor. jenv's names (`<vendor>64-<version>`) pin that vendor, read like `.tool-versions` ids (`corretto64-21` is Corretto 21); `openjdk64-17.0.2` pins 17.0.2 from any vendor, since jenv gives that name to any build that only says OpenJDK. `oracle64-1.8.0.202` and other Oracle JDK 8 and 11 names are skipped with a warning: Oracle offers those only after a sign-in, so jkit can't install them. |

## Which file applies

jkit starts in the current folder and walks up. The first folder with any of these files is the
project; files from different folders are never merged, so a nested `jkit.toml` replaces the outer
one completely.

- Below your home folder the search stops at `$HOME` (still checked, so `~/jkit.toml` can be a
  personal default). Elsewhere, such as a CI workspace, it goes up to `/`.
- It stops at a folder that belongs to another user (other than root) or that every user can write
  to, such as `/tmp`: someone else's `/tmp/jkit.toml` must not change your versions. A project
  file that is itself world-writable, or owned by another user, is ignored the same way.
  `jkit status`, `jkit sync` and `jkit doctor` say when they ignored one, and why. This often
  affects WSL's `/mnt/c`, SMB shares and Docker bind mounts, where every file looks world-writable;
  fix the mount options or permissions, or name the file with `JKIT_PROJECT_FILE`.
- `JKIT_PROJECT_FILE=/path/to/jkit.toml` names the file directly and skips those checks (it's your
  own choice); a relative path is looked up from each folder, so the checks still apply to it. Set
  but empty, it turns project files off.
- Project files over 256 KiB are refused, and `jkit pin` won't write through a `jkit.toml` that is
  a symbolic link.

## Which version wins

Per tool, from highest to lowest:

1. `jkit use` in this shell (without `--global`).
2. The project file.
3. The global default (`jkit use … --global`).

A project that pins only `jdk` leaves Maven and Gradle on their shell or global choice. A `jkit use`
keeps winning after you `cd` into a project, and the hook says so; `jkit reset jdk` goes back to the
project's version.

## Switching on `cd`

Off by default. Turn it on with:

```bash
jkit hook --install --auto-switch
```

That sets `auto_switch = true` under `[shell]` in `~/.jkit/config.toml` (`JKIT_AUTO_SWITCH=1` works
too). bash, zsh and fish then switch when you enter a project and go back to the global versions
when you leave, printing every variable they change. PowerShell doesn't switch on `cd` yet
([windows.md](windows.md)).

- Entering a project never downloads anything: a missing version stays on its shell or global
  choice, with a note to run `jkit sync`.
- zsh and fish switch as `cd` runs; bash switches when the next prompt is drawn, so in bash
  `cd app && java -version` on one line still runs the old JDK. In scripts and one-liners, use
  `jkit exec -- java -version` instead.
- Editing the project file takes effect on the next `cd`, `jkit sync` or `jkit pin`.
- A change to `auto_switch` in `config.toml` applies to new shells. To stop switching in a shell
  that is already open, `export JKIT_AUTO_SWITCH=0` there (`set -gx JKIT_AUTO_SWITCH 0` in fish).
- A `JAVA_HOME` (or other `*_HOME`) you set yourself, outside jkit, is kept in `JKIT_USER_JDK`
  (`JKIT_USER_MAVEN`, ...) when a project or `jkit use` first replaces it. It comes back, instead of
  the global version, once neither applies any more (you leave the project, `jkit reset jdk`), and
  jkit says so each time. In a shell where jkit chose no JDK, `jkit reset jdk` changes nothing.
- A `JAVA_HOME` you change by hand while a project's or `jkit use`'s JDK applies is yours from then
  on: when jkit's choice goes, jkit leaves it as it is (and drops what it kept in `JKIT_USER_JDK`),
  and says so.
- While your own `JAVA_HOME` applies, its `bin` comes first on PATH, not the global JDK's (the
  hook does the same when it loads), so `java` and `JAVA_HOME` are the same JDK. That
  holds even when your `JAVA_HOME` points at one of jkit's installs under `~/.jkit/tools`. jkit
  removes only its own PATH entries (under `~/.jkit`), never one you added.
- The first install of a tool becomes its global version, and in a shell with the hook where that
  tool's `*_HOME` isn't set, jkit sets it right away (and puts its `bin` on PATH): no new shell
  needed.

## Commands

- `jkit pin <tool>[@version] [vendor] [--exact] [--here]` writes or updates one line of the nearest
  `jkit.toml` (or creates one here with `--here`), keeping comments, order, line endings and the
  file's encoding (UTF-8 with or without a byte-order mark, UTF-16 with one, or Latin-1). The version
  must be installed or downloadable. It won't edit `.sdkmanrc`, `.tool-versions` or `.java-version`.
- `jkit unpin <tool>` removes that line.
- `jkit sync [--dry-run]` installs what the project asks for and switches this shell to it. A
  download with no published checksum is refused unless you add `--allow-unverified`.

In CI, either load the hook and sync:

```bash
eval "$(jkit hook bash)"
jkit sync
mvn -B verify
```

or skip the hook: `jkit sync` then `jkit exec -- mvn -B verify` (see [agents.md](agents.md)).
