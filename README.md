# visual-git

A lightweight Git GUI built with Java and Eclipse SWT, inspired by SmartGit. It has three tools:
**GitLog** (a commit browser and Git client), **FileCompare** (a side-by-side diff viewer and
merge editor) and **FolderCompare** (a directory comparison).

![GitLog](screenshots/gitlog.png)

## Features

### GitLog: Git commit browser

**History**
- Branch sidebar with Local, Remote, Tags and Stashes. Ahead/behind counts are shown as ↑2 ↓1;
  hover a long name to see it in full. Expanded/collapsed sections survive a refresh.
- Clicking a branch shows its log; double-click (or Enter) checks it out.
- Commit graph with inline branch and tag labels (annotated tags included).
- Fast with large histories: rows are built on demand (20k commits reload in about 0.4 s).
- Search: **All** filters the loaded commits by subject, author or hash as you type; **Message**,
  **Author** and **File** run `git log` on Enter (a bare file name matches anywhere in the tree).
- Commit details: subject, author, date, hashes, parents and refs, then the message body.
- Merge commits and stashes list their files (changes against the first parent).
- File history for any file in the files table.

**Working tree**
- A "Working Tree" row at the top, with staged, unstaged and conflicted files in separate
  sections. File names in any language are shown as they are.
- Stage, unstage, discard or delete files (several at once); Stage All / Unstage All.
- Commit with optional Amend.
- Add a file, its extension or its top folder to `.gitignore`.
- Conflicts: resolve using ours or theirs, mark as resolved, open in FileCompare, then Continue or
  Abort the merge, rebase, cherry-pick or revert. The banner says why a rebase stopped (conflict,
  `edit` line, failed `exec` or `break`).

**Branches, tags and stashes**
- Branches: create (at any commit, optionally checking it out), check out, rename, delete
  (offers force delete for unmerged branches), merge (default, `--no-ff` or `--squash`), push.
- Remote branches: check out as a local branch, merge, delete on the remote.
- Tags: create at any commit (annotated when given a message, else lightweight), push to a
  remote, delete.
- Stashes: push (with message, optionally including untracked files), apply, pop, drop.
  Picking a stash in the sidebar shows its files and diffs like a commit.

**Commit context menu**
- Create a branch or tag here, check out the commit (detached HEAD).
- Cherry-pick, revert, reset (soft, mixed or hard).
- Edit the commit message, squash consecutive commits (select several), interactive rebase
  (pick, reword, edit or drop each commit, and reorder them). History rewrites refuse commits
  outside the checked-out branch or below a merge, and need a clean working tree.
- Copy hash, copy message.

**Remotes**
- Fetch (one remote or all), Pull (merge or rebase), Push (set upstream, push tags, and a
  separately confirmed force push). Several remotes are supported.

**Diff**
- An embedded diff panel previews the selected file; double-click (or Enter) opens it in a full
  FileCompare window.

### FileCompare: side-by-side diff viewer

![FileCompare](screenshots/filecompare.png)

- Linear-space Myers diff (`DiffEngine`) with git-style hunk placement; large files stay fast.
- Word-level highlighting inside changed lines, and an overview ruler of all changes (click to jump).
- Equal lines stay side by side, including lines with tall glyphs (Vietnamese, CJK).
- Syntax highlighting for Java, C/C++/Objective-C, Swift, Kotlin, JavaScript/TypeScript, Python,
  Go, Rust, shell and Markdown.
- Copy a change to the other side from the gutter buttons, the toolbar or the keyboard, then save.
- Ignore whitespace, swap sides, collapse unchanged lines (adjustable context), unified view,
  find, go to line.
- Keeps each file's encoding, BOM and line endings (LF/CRLF) when saving, and warns if a file
  changed on disk since it was opened.
- Revisions from git open read-only; working-tree files stay editable.

### FolderCompare: directory comparison

- Side-by-side file list (name, size, date) with color-coded status: equal, changed, left only,
  right only. Files are compared by content.
- Folders can be collapsed; columns can be sorted; a filter shows only differences.
- Step through differences, copy a file left → right or right → left, delete a file that exists
  on one side only, swap sides, refresh.
- Double-click (or Enter) opens FileCompare for a file pair; a file missing on one side can be
  copied over and saved.

## Requirements

- Java 17+ (developed with JDK 25)
- Git on the `PATH` (Git for Windows on Windows)
- Eclipse SWT library (platform-specific, not included)

## SWT Setup

Download the SWT jar for your platform from [Eclipse SWT](https://www.eclipse.org/swt/) and place
it at `lib/swt.jar`.

| Platform | SWT jar |
|----------|---------|
| macOS (Apple silicon) | `swt-4.x-cocoa-macosx-aarch64.jar` |
| macOS (Intel) | `swt-4.x-cocoa-macosx-x86_64.jar` |
| Windows (x64) | `swt-4.x-win32-win32-x86_64.jar` |
| Linux (x64) | `swt-4.x-gtk-linux-x86_64.jar` |

## Build & Run

There is no build tool (Maven/Gradle), just `javac`.

```bash
# Build
javac -encoding UTF-8 -cp lib/swt.jar -d out src/main/java/com/visualgit/*.java

# Run GitLog (macOS: -XstartOnFirstThread is required)
java -cp out:lib/swt.jar -XstartOnFirstThread com.visualgit.GitLog [repo-path]

# Run FileCompare
java -cp out:lib/swt.jar -XstartOnFirstThread com.visualgit.FileCompare [left-file] [right-file]

# Run FolderCompare
java -cp out:lib/swt.jar -XstartOnFirstThread com.visualgit.FolderCompare [left-dir] [right-dir]
```

Without a repository path, GitLog opens the current directory; the `...` button picks another one.
On Linux, omit `-XstartOnFirstThread`. On Windows, use `;` instead of `:` in the classpath.

`-encoding UTF-8` matters only on JDK 17: the sources contain non-ASCII characters, and before
JDK 18 javac on Windows reads them in the system code page. JDK 18 and later read UTF-8 by default.

### Windows

With a JDK unpacked at `jdk-25.0.2\` and the win32 SWT jar at `lib\swt.jar` (PowerShell):

```powershell
# Build, then pack out\GitLog.jar
jdk-25.0.2\bin\javac.exe -encoding UTF-8 -cp lib\swt.jar -d out src\main\java\com\visualgit\*.java
jdk-25.0.2\bin\jar.exe cfe out\GitLog.jar com.visualgit.GitLog -C out com

# Run (javaw.exe instead of java.exe opens no console window)
jdk-25.0.2\bin\java.exe --enable-native-access=ALL-UNNAMED -cp "out\GitLog.jar;lib\swt.jar" com.visualgit.GitLog [repo-path]
```

`--enable-native-access=ALL-UNNAMED` silences the JDK 24+ warning about SWT loading its DLLs.

## Packaging

`build-app.sh` compiles everything into a fresh `out/` (it deletes the old one) and packages
GitLog and FolderCompare as standalone apps in `dist/`. It uses `jdk-25.0.2/` in the repository
when present, otherwise the JDK on the `PATH`.

```bash
./build-app.sh
```

- **macOS:** creates `dist/GitLog.app` and `dist/FolderCompare.app`, each with a small native
  launcher (`resources/launcher.c`, built with `clang`) and an icon made from
  `resources/gitlog-icon.png`. The bundles run Java from `JAVA_HOME`, or else the one
  `/usr/libexec/java_home` finds. Install with `cp -R dist/*.app /Applications/`.
- **Windows** (run it in Git Bash): creates jpackage app images `dist/GitLog/GitLog.exe` and
  `dist/FolderCompare/FolderCompare.exe`, each with its own Java runtime. If `gitlog-proper.ico`
  is in the repository root, it is used as the exe icon. Close running copies first, or the old
  `dist/` folders cannot be removed.

## Keyboard Shortcuts

### GitLog

| Action | macOS | Windows / Linux |
|--------|-------|-----------------|
| Previous / next commit | ⌘↑ / ⌘↓ | Ctrl+Up / Ctrl+Down |
| Create branch at the selected commit | ⌘B | Ctrl+B |
| Copy the selected commit's hash | ⌘C | Ctrl+C |
| Commit (in the message box) | ⌘↩ | Ctrl+Enter |
| Commits → files table | ↩ | Enter |
| Open the selected file in FileCompare | ↩ | Enter |
| Stage / unstage the selected files | Space | Space |
| Discard the selected files | ⌫ or Delete | Delete |
| Check out the selected branch (sidebar) | ↩ | Enter |
| Rename / delete the selected branch (sidebar) | F2 / ⌫ | F2 / Delete |

### FileCompare

These also work in the GitLog diff panel, except copy and save.

| Action | macOS | Windows / Linux |
|--------|-------|-----------------|
| Next / previous change | ⌥⌘↓ / ⌥⌘↑, or F7 / ⇧F7 | Alt+Down / Alt+Up, or F7 / Shift+F7 |
| Copy change left → right | ⌥⌘→ | Alt+Right |
| Copy change right → left | ⌥⌘← | Alt+Left |
| Save | ⌘S | Ctrl+S |
| Find | ⌘F | Ctrl+F |
| Next / previous match | ⌘G / ⇧⌘G, or F3 / ⇧F3 | F3 / Shift+F3 |
| Go to line | ⌘L | Ctrl+G |

### FolderCompare

| Action | macOS | Windows / Linux |
|--------|-------|-----------------|
| Previous / next difference | ⌘↑ / ⌘↓ | Ctrl+Up / Ctrl+Down |
| Open the selected file pair | ↩ | Enter |
| Delete the selected one-sided file | ⌦ (fn+⌫) | Delete |

## Source Files

All sources are in `src/main/java/com/visualgit/`.

| File | Description |
|------|-------------|
| `AppTheme.java` | Shared theme: platform detection, fonts, colors |
| `SyntaxHighlighter.java` | Syntax highlighting engine |
| `GitLog.java` | Git commit browser and client |
| `FileCompare.java` | Side-by-side diff viewer; also embedded in GitLog's diff panel |
| `DiffEngine.java` | Line diff (linear-space Myers) used by FileCompare |
| `FileSide.java` | One side of a comparison: loading, encoding, line endings, safe saving |
| `FolderCompare.java` | Directory comparison UI |
| `FolderDiff.java` | Directory diff engine |

Other files:

| File | Description |
|------|-------------|
| `build-app.sh` | Compiles and packages the macOS `.app` bundles or Windows exes |
| `resources/launcher.c` | Native macOS launcher used inside the `.app` bundles |
| `resources/gitlog-icon.png` | App and window icon |
| `resources/gen-gitlog-icon.py` | Script that generated the icon |

## Platform Notes

- macOS needs the `-XstartOnFirstThread` JVM flag for SWT.
- Fonts: Menlo / the system font (macOS), Consolas / Segoe UI (Windows), Monospace / Sans (Linux).
- The Windows build was tested at 150% display scaling; see [docs/windows-checks.md](docs/windows-checks.md)
  for the checklist and its results.

## License

See [LICENSE](LICENSE).
