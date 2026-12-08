# JeditFX
JeditFX is a lightweight, fast-starting text editor written in JavaFX, similar to Notepad on Windows or TextEdit on macOS.
Its focus is opening and editing very large files, far larger than the available memory.

The name is derived from jEdit, which always had trouble with large files because of the limits of Swing.

![JeditFX](jeditfx_screenshot.png)

## Features
- Opens files of any size without loading them into memory: the file is indexed in the background
  (only a sparse line index is kept) and the part already indexed can be viewed immediately
- Edits are kept in a piece table on top of the original file; saving writes unchanged parts as raw byte copies
- Very long lines (e.g. minified JSON) are split into soft segments, so even a single 500 MB line stays responsive;
  the gutter shows the real line numbers
- Files with more than ~2.1 billion lines are opened read-only up to that limit
- Several files in tabs, with a marker for unsaved changes
- Undo/Redo (Edit menu, Cmd/Ctrl+Z and Cmd/Ctrl+Shift+Z); undoing all edits marks the file as unmodified again
- Encoding detection (UTF-8/16/32 with and without BOM, single- and multi-byte charsets)
- Search with highlighting and next/previous, running in the background over the whole file
- Replace (checkbox "Replace" next to the search field): replace the selected match (undoable) or all matches
  of the whole file in the background. Line breaks can be searched and replaced: `\n` = LF, `\r` = CR,
  `\t` = tab, `\\` = backslash, e.g. `\r\n` → `\n` converts a file from CR/LF to LF. In expert mode the text is
  a Java regular expression (`\R` = any line break, `$1` = group 1 in the replacement).
  "Replace All" is written to a working copy; the file itself only changes when it is saved.
- Syntax highlighting: Java, JavaScript/TypeScript, C/C++/C#, XML/HTML, JSON, CSS, SQL, Python, Shell,
  Properties/INI/YAML, log files
- macOS: opening files from the Finder ("Open With", double click) and by dropping them on the Dock icon

The editor is based on the `CodeArea` of the JavaFX 27 incubator module `jfx.incubator.richtext`.

## Download
Installers (DMG for macOS on Apple Silicon, MSI for Windows, DEB for Linux) are attached to the
[releases](https://github.com/lanthale/JeditFX/releases).

The installers contain a GraalVM native image, so no Java installation is needed and the editor starts in well under a second.

## Building
Requirements: Maven and [Oracle GraalVM](https://www.graalvm.org/) 25.6 or later (JDK 25) as `JAVA_HOME`.
For Windows, the native image needs the Visual Studio build tools and the MSI needs the WiX Toolset;
for Linux, the GTK 3 development packages.

Run the editor on the JVM:
```
mvn javafx:run
```

Run the tests:
```
mvn test
```

Build the native installer for the current platform (DMG, MSI or DEB in `target/`):
```
mvn -Pnative package
```
The native profile compiles the application with GraalVM `native-image`, linking JavaFX statically
([StaticFX](https://github.com/HebiRobotics/StaticFX)), and then packages the executable with `jpackage`
(`src/native/native-package.sh`). Start the executable with `-Djeditfx.selftest=true <files>` to check
that it opens the files and exits.

The GitHub workflow builds, tests and packages the installers for all three platforms when a tag `v*` is pushed
(e.g. `v1.1.0`, which also sets the installer version) and attaches them to the release of that tag.

## Open topics
- Auto indent
- Formatting according to the language of the file

Let me know if I violate any copyright of other projects and I will remove it.
