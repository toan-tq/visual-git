# Windows checks

The GitLog and FileCompare rework (commit `8bb2ec2`) was first tested on macOS only. This list
was worked through on Windows 10 on 2026-12-16: Git for Windows 2.55, JDK 25.0.2, display scaled
to 150%, window at 1280×800 logical. Each result was checked with `git` afterwards. The findings
and their fixes are listed after the checklist.

Use a scratch repository (a copy, not real work): several items rewrite history or delete files.

Set-up: Git for Windows on PATH, a repository with a few linear commits on `main`, one merge,
a stash, a file named with Vietnamese characters (`tài liệu.txt`) and two files `a[1].txt` and
`a1.txt`. Put the repository in a folder whose path has a space, and try a Windows user name
with non-ASCII characters if one is available (the rebase scripts live in `.git\visualgit-rebase`).

## GitLog: history rewrites

These run through Git for Windows' `sh`, with `exec` lines in the todo.

- [x] Right-click an older commit → Edit Commit Message: change it to several lines, the first
      starting with `#`, one containing `"quotes"`. The message is replaced exactly, the final
      tree is the same.
- [x] Select two older consecutive commits → Squash: one commit fewer, the new message, same tree.
- [x] Squash including HEAD with a failing `pre-commit` hook: HEAD stays where it was.
- [x] Interactive Rebase: one row `edit`, a later row `reword` with an edited message. The rebase
      stops at `edit` (Working Tree banner); Continue finishes it and the later message is applied.
      A `reword` row whose message was not edited keeps the full message, body included.
- [x] While that rebase is stopped, Edit Commit Message / Squash on another commit are refused.
- [x] Interactive Rebase: set a multi-line commit to `reword`, open its message, press OK without
      changing anything: that commit is not rewritten (Windows text boxes return CRLF).
- [x] Messages typed in the app (commit, edit message, squash, tag) are stored with LF only:
      `git cat-file -p HEAD` shows no `^M`.
- [x] Squash two commits at HEAD where the second reverts the first: one empty commit remains.
- [x] `.git\visualgit-rebase` is gone after the rebase completes or is aborted.
- [ ] Non-ASCII Windows user name: not tested (none available).

## GitLog: command lines and files

- [x] Search (Message, Author) for text with `"double quotes"` and with a trailing `\`: results match.
- [x] Stash with a message containing `"quotes"`: the stash shows that exact message.
      If either of these two fails, look at `winArg` in `GitLog.java`. On Windows the JDK wraps an
      argument with spaces in quotes and doubles its trailing `\` itself, but never escapes
      embedded quotes; `winArg` escapes only those. Checked on JDK 25 (round trip through
      `git rev-parse --sq-quote`); not yet checked on JDK 17.
- [x] Discard `a[1].txt` while `a1.txt` is also modified: only `a[1].txt` is restored.
- [x] Select a few thousand untracked files → Stage: all are staged, no "CreateProcess error=206".
      (3000 files: the window shows "Not Responding" for about 8 s while it runs.)
- [x] Discard an untracked read-only file: it is deleted.
- [x] Stage / unstage / discard `tài liệu.txt`; it is listed with its real name, not `t\303\240i...`.
- [x] Delete a branch that has the same name as a tag (the sidebar shows it as `heads/x`).
- [ ] With Git's UI in another language (`LANG=vi_VN.UTF-8` or a localized Git): deleting an
      unmerged branch offers Force delete; stashing with no changes says "Nothing to stash".
      Not run: this Git for Windows has no translations installed. Both work in English, and the
      code does not read git's wording (any `-d` failure offers `-D`; stash compares `refs/stash`).

## GitLog: look and behaviour

- [x] Sidebar: hovering a long branch name shows the full name and ↑/↓ counts as a tooltip.
- [x] Sidebar: collapse Local, expand Tags, press refresh and check out a branch: both stay as set.
- [x] Pick a stash in the sidebar: its files, message and diffs show; clicking a branch leaves it.
- [x] Create a branch with "Checkout after creating": the log follows the new branch.
- [x] Ctrl+Up / Ctrl+Down move between commits; Delete discards (Backspace must not).
- [x] Files table: no column runs off the right edge (window at 1280×800). Dragging the sash
      between the files and the commit box was not tried.
- [x] Fonts: Segoe UI for the UI, Consolas for hashes and code; nothing clipped in the header rows.

## FileCompare

- [x] Alt+Down / Alt+Up (and F7 / Shift+F7) jump between changes; Alt+Right / Alt+Left copy a change.
      After a copy the current change moves on to the next one, and Alt+Down at the last wraps.
- [x] Ctrl+S on a CRLF file keeps CRLF; a UTF-8 BOM file keeps its BOM; a file open in another
      program (Excel, an editor holding a lock) reports the save error instead of losing data.
- [x] Ctrl+G goes to a line, Ctrl+F / F3 / Shift+F3 find.

## Findings (all fixed)

- Small dialogs had a fixed `dlg.setSize(...)` and cut off their buttons at 150% scaling
  (Stash Changes, New Branch), or past a long branch name (Checkout Remote Branch). They are now
  sized to their content (`fitDialog`), and Enter presses the main button. Checked on Windows
  at 150%: Stash, New Branch, Create Tag (Enter in its message box still adds a line), Rename,
  Merge, Fetch, Pull, Push, Push Branch, Checkout Remote Branch.
- The banner during a rebase stopped at `edit` said "all conflicts resolved", though there
  were no conflicts. It now tells the stops apart the way `git status` does: "stopped for editing"
  at an `edit` line (`rebase-merge/amend`), "stopped before finishing" after a failed `exec` or a
  `break`, and "all conflicts resolved" only after a conflicted step (`MERGE_MSG`). Checked in the
  app on Windows: `edit` stop (Continue then finishes the rebase), conflict, conflict resolved,
  failed `exec`.
- After leaving a stash for a branch or a commit, the status bar still read
  "Viewing stash@{0}: …". That text is now cleared when the stash is left (unless an operation's
  result has replaced it). Checked in the app on Windows: stash → branch, stash → commit, the
  shown stash dropped outside the app, then refresh, and Pop Stash on the shown stash (the status
  bar keeps "Popped stash@{0}").
