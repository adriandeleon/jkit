# Build tool toolchains: `jkit toolchains`

> Design notes from when this was built, kept for contributors. They may lag behind the code;
> the user documentation is in [../](../).

Status: implemented.

## Goal

Gradle and Maven toolchains pick the JDK a build compiles and tests with, but neither knows
about `~/.jkit/tools/jdk`. Today users list each jkit JDK folder by hand in
`~/.gradle/gradle.properties` and `~/.m2/toolchains.xml`, and those paths go stale as soon as
`jkit upgrade`, `jkit prune` or `jkit remove` replaces a folder. One command should write them,
and keep them current afterwards.

```console
$ jkit toolchains --maven --gradle
wrote jkit's 3 JDKs to ~/.m2/toolchains.xml
wrote jkit's 3 JDKs to ~/.gradle/gradle.properties
  file   ~/.m2/toolchains.xml updated
  folder ~/.gradle created
  file   ~/.gradle/gradle.properties created
```

Not in scope: project-level files (`gradle/gradle-daemon-jvm.properties`, a project's
`.mvn/`), the Maven `-t` / `--global-toolchains` locations, sbt (it has no toolchains), and
installing a JDK a build asks for (Gradle's foojay resolver still does that if a build applies it).

## The command

```
jkit toolchains                        show whether each file lists jkit's JDKs, and is current
jkit toolchains --maven                write ~/.m2/toolchains.xml
jkit toolchains --gradle               write ~/.gradle/gradle.properties
jkit toolchains --maven --gradle       both
jkit toolchains --maven --dry-run      show what would change, change nothing
jkit toolchains --maven --remove       take jkit's entries out again
                --json                 one document on stdout, like the other commands
```

- **No flag is read-only.** Writing `~/.gradle/gradle.properties` for someone who doesn't use
  Gradle would be a surprise, so the bare command only reports, per build tool: the file, whether
  it has jkit's entries, whether they match the installs, and the command that fixes it.
- `-n, --dry-run` lists the JDKs each file would get and the change (create, update, nothing to
  do), as `prune --dry-run` does.
- `--remove` deletes jkit's block (Maven) or jkit's paths and marker (Gradle), and leaves the
  file otherwise as it was. It deletes nothing else, not even a file that ends up empty.
- Never uses the network. Reads the store, writes at most two files.
- Every file written is printed through `Changes` (`file create|update`), and goes through
  `TextFiles.write` → `AtomicFile`: same encoding, same permissions, symlinked dotfiles stay
  links (`followLinks = true`, like shell startup files).

### Which JDKs

Every JDK and GraalVM install in `~/.jkit/tools/jdk` (`Store.list(Tool.JDK)`), ordered by
feature release (newest first), then the default vendor first, then plain before JavaFX, then
newest build first. Order matters for Maven: when two entries match a build's requirement, the
first one wins, so this makes "the default vendor's newest plain build" win, as `jkit use` does.
Builds jkit is still installing or has half-removed aren't listed (`Store.list` skips them already).

### Where the files are

- Maven: `<user home>/.m2/toolchains.xml`, where Maven looks by default.
- Gradle: `$GRADLE_USER_HOME/gradle.properties`, else `<user home>/.gradle/gradle.properties`.
- The user home is `HookCommand.userHome`: `$HOME` (so tests point it at a temporary folder and
  never the real one), else Java's `user.home`. On Windows that is `%USERPROFILE%`.

## Maven: `~/.m2/toolchains.xml`

jkit writes its own entries between two marker comments and never touches anything outside them:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<toolchains>
  <!-- your own entries stay as they are -->
  <!-- jkit toolchains: begin. jkit rewrites the entries from here to the end marker -->
  <toolchain>
    <type>jdk</type>
    <provides>
      <version>21</version>
      <vendor>temurin</vendor>
    </provides>
    <configuration>
      <jdkHome>/home/me/.jkit/tools/jdk/21.0.9+10-temurin</jdkHome>
    </configuration>
  </toolchain>
  <!-- jkit toolchains: end -->
</toolchains>
```

- **Editing**: text, not a DOM, so the user's formatting, comments and order stay byte for byte.
  If the markers are there, the text between them is replaced. If not, the block goes right before
  the closing `</toolchains>` (found outside comments and CDATA), indented like the file's other
  entries. A missing file is created with the header above. A file without `</toolchains>`, with
  the markers twice, or with an end before a begin is refused with a message naming the file, and
  nothing changes. No XML parser: JAXP adds weight and native-image configuration for what is a
  search for two comments and one closing tag.
- **`<version>`** is the feature release (`21`, `8`), the way the Maven guide and most
  `toolchains.xml` files write it, so the usual `<jdk><version>21</version></jdk>` and
  `[21,22)` requirements match. (The toolchains plugin compares a plain requirement exactly, so
  a full `21.0.9+10` would only match a build asking for exactly that.)
- **`<vendor>`** is jkit's vendor name (`temurin`, `zulu`, `graalvm-ce`), as `jkit list` shows it.
- Paths are XML-escaped. The marker text has no `--`, which XML doesn't allow in a comment, so it
  can't name `--remove`; the command's help does.
- **Entries the user wrote by hand that point into `~/.jkit/tools/jdk`** (the website guide told
  people to do this) are left alone. Each one gets a warning: a folder that no longer exists is
  "stale, remove it"; one that does is "also in jkit's block, you can remove it". Maven reads the
  file top to bottom, so a hand-written entry above the block still wins; the warning says so.
- `--remove` deletes the block and the markers, with the line breaks around them.

## Gradle: `~/.gradle/gradle.properties`

Gradle reads one comma-separated property, `org.gradle.java.installations.paths`. jkit owns the
entries in it that are under `~/.jkit/tools/jdk`; other paths in it (a JDK in `/opt`) stay, in
their order, ahead of jkit's.

```properties
# jkit toolchains: jkit rewrites the paths under /home/me/.jkit/tools/jdk on the next line; your own paths stay
org.gradle.java.installations.paths=/opt/jdk-17,/home/me/.jkit/tools/jdk/21.0.9+10-temurin
```

- **Editing**: the property's logical line (with `\` continuations, any of `=`, `:` or a space
  as separator) is replaced where it is, and the marker comment goes right above it. Every other
  line stays as it was. With no such property, both lines are added at the end. The marker is
  what opts a file in to automatic refreshes (below); a hand-written property without it is
  rewritten only by an explicit `jkit toolchains --gradle`.
- Values are read with `java.util.Properties` (so escapes are understood) and written escaped
  the same way: on Windows that means `C:\\Users\\me\\.jkit\\...`.
- A property given twice: Gradle, like `Properties`, takes the last; jkit edits that one and
  warns about the others.
- With no JDK left and no other paths, the property line is removed (an empty value would be
  read as one empty path), and the marker stays so a later install fills it in again.
- `--remove` drops jkit's paths and the marker, keeps the property if the user's own paths are
  left, and removes it otherwise.
- `org.gradle.java.installations.auto-detect` and the other toolchain settings aren't touched.

## Keeping them current: install, upgrade, prune, remove

Chosen: **refresh automatically, but only files that opted in.** After `install`, `upgrade`,
`remove` or `prune` changes the set of JDKs, jkit rewrites each toolchains file that already has
its marker (the Maven begin comment, the Gradle marker line), and reports it with the command's
other changes:

```console
$ jkit upgrade jdk@21
upgraded jdk 21.0.8+9 temurin → 21.0.9+10 temurin
  set ~/.jkit/global/jdk → 21.0.9+10-temurin
  updated ~/.m2/toolchains.xml
```

- A user who never ran `jkit toolchains --maven` or `--gradle` sees nothing new: no marker, no
  write, no hint.
- Only after a command that added or removed a JDK (not a Maven, Gradle or sbt install), and only
  if the file's text changes: a refresh that would write the same bytes doesn't touch the file.
  `remove` and `prune` refresh once, after all their removals.
- The refresh lists the store and writes under the link lock, the one installs and removals move
  folders under, so two jkits installing at once don't leave a file missing one of the JDKs.
- A refresh that fails (a file made read-only, markers edited into nonsense) is a warning under
  the command's output, never a failed install: the JDK is installed either way, and the warning
  names the command to run.
- `prune --dry-run` and `sync --dry-run` note the toolchains files they would update.
- `sync` installs through the same code, so it refreshes too.

The alternative is a hint only ("~/.m2/toolchains.xml lists jkit's JDKs; update it: jkit
toolchains --maven"). It is simpler and never edits a file outside `~/.jkit` behind a command
whose name doesn't say so, but it leaves the user one step after every upgrade, which is the
problem this command is for. Since the user asked for the marker once, refreshing is what they
asked for; `--remove` turns it off.

## `--json`

```json
{
  "schemaVersion": 1,
  "dryRun": false,
  "op": "write",
  "jdks": [ { "...": "the install object" } ],
  "files": [
    {
      "buildTool": "maven",
      "file": "/home/me/.m2/toolchains.xml",
      "exists": true,
      "managed": true,
      "current": false,
      "action": "update",
      "warnings": []
    }
  ],
  "changes": [ { "kind": "file", "name": "/home/me/.m2/toolchains.xml", "action": "update", "value": null } ],
  "notes": []
}
```

`op` is `show`, `write` or `remove`; `action` is `create`, `update`, `remove` or `none`, and
without a flag every file is listed with `action: none`. `managed` (has jkit's marker) and
`current` (lists exactly the installs) describe the file before the command. The JDKs are the same
for both files, so they are listed once. The commands that refresh automatically report the write
in their usual `changes`. Documented in [../json.md](../json.md).

## doctor

`jkit doctor` gets one check, `toolchains`: a toolchains file whose jkit entries don't match the
installs (a refresh failed, or the file was edited), or a hand-written entry pointing at a jkit
folder that is gone. Fix hint: `jkit toolchains --maven` / `--gradle`. Silent for files without
jkit's entries that point at none of its JDKs. `temp-files` also looks next to the two files, for
a write that was killed halfway.

## Code

- `jkit-core`: `MavenToolchains` and `GradleToolchains`, pure text in → text out (`update`,
  `remove`, `managed`), plus `Toolchains` for the file locations, the order, and the
  read-edit-write through `TextFiles` (`plan`, `apply`). Unit tests on strings, and on files in a
  temporary folder (`ToolchainsTest`).
- `jkit-cli`: `ToolchainsCommand`, with `refresh` and `wouldRefresh`, which install, upgrade,
  remove, prune and sync call and which report through `Changes`. Tests with a temporary
  `JKIT_HOME` and `HOME`, using `TestInstalls` for fake JDKs (`ToolchainsCommandTest`, `DoctorTest`).
- Docs: `README.md`, the build-tools guide on the website, `docs/json.md`, CHANGELOG.
