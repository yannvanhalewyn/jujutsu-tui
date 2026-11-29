# 01: Copy menu (`c`): change id, git sha, description, bookmark, file path

**What to build:** Pressing `c` in the log opens a copy menu, like the `N` and `B` menus, titled with the change at the cursor. One key copies a value of that change to the system clipboard and the status bar confirms what was copied:

| Key | Copies |
|---|---|
| `c` | change id (shortest, as shown in the log); `cc` is the fast path |
| `C` | change id (full) |
| `g` | git commit sha (shortest unique, at least 8 characters, same rule as the change id) |
| `G` | git commit sha (full) |
| `d` | full description, every line intact |
| `b` | bookmark name; a picker when the change has several, an error when it has none |
| `f` | path of the file at the cursor; only offered when the cursor is on a file row |

With marks set, the value of every marked change is copied, newline-joined, in log order. `esc`/`q` closes the menu without copying.

`c` currently clears the marks; it moves to the copy menu and `esc` alone clears marks. (`M` was floated as a second clear-marks key but is taken by Resolve conflicts, so it stays as is.)

The clipboard is written by piping the value to a command: by default the first of `pbcopy`, `wl-copy`, `xclip -selection clipboard` that is installed, overridable with a `:clipboard-command` config key (string through `sh -c` or argv vector, like the other command keys). No command found → status-bar error naming the config key.

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent
**Topic:** copy-menu

- [ ] `c` opens the copy menu on the change at the cursor; `esc`/`q` closes it with nothing copied
- [ ] Lowercase copies the short form, uppercase the full one: `c`/`C` for the change id (so `cc` copies the short id), `g`/`G` for the git commit sha. Both short forms are shortest-unique with a minimum of 8 characters
- [ ] `d` copies the full multi-line description (not the first line, not the space-joined form the log holds); an undescribed change copies nothing and reports it
- [ ] `b` copies the single bookmark directly, opens a picker for several, errors for none
- [ ] `f` appears only on a file row and copies that file's path (current path for renames)
- [ ] With marks, each option copies all marked changes' values, newline-joined, in log order; status bar says how many were copied
- [ ] `esc` still clears marks; `c` no longer does
- [ ] Clipboard command auto-detected (`pbcopy`, `wl-copy`, `xclip`), overridable via `:clipboard-command`; missing command gives a clear error
- [ ] Help screen, status hints if relevant, README "Keys at a glance" and the docs keybinding/config sections list the copy menu, the new key and `:clipboard-command`
- [ ] Tests cover menu option → copied value (cursor, marks, file row, multi-bookmark) and the clipboard command resolution, without touching the real clipboard
