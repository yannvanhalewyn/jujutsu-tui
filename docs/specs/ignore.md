# Spec: ignore

How ignoring a path works in jjtui: the keys, the picker, and the jj commands that result. Terms (**ignore**, **shared ignore**, **private ignore**) are defined in [`GLOSSARY.md`](../../GLOSSARY.md).

Status: designed, not implemented.

## What an ignore does

Ignoring path P from change X:

- adds an entry for P to an ignore file;
- removes everything under P from X and from every descendant of X, including descendants that modified it. Those edits leave history;
- keeps the files on disk when the working copy is X or a descendant of X.

It acts on the cursor's change literally. When an ancestor of X added the file, X records a deletion and the ancestors keep tracking it; to stop tracking it from the start, move the cursor to the change that added it.

Where `@` sits does not restrict which change can be ignored from. When `@` is not X or a descendant of X, `@` is left untouched, even if it tracks the same path.

## Entering

| Key | Behaviour |
| --- | --- |
| `i` | shared ignore: the entry goes to the root `.gitignore` and becomes part of X |
| `I` | private ignore: the entry goes to the repo's `info/exclude` and is never committed |

- X is the cursor's change: the change of the row, or the change owning the file row. Marks are not used.
- `i` no longer toggles the file lists of all changes; `shift+tab` still does.
- On a change with no files: `No files in <short-id>`.

## Picker

Both keys open the fuzzy picker (mode `:picker`), titled `Ignore in .gitignore` or `Ignore privately`. One path per ignore; the candidates are literal paths, no glob patterns.

Candidates, in order:

1. the file at the cursor, when the cursor is on a file row;
2. its ancestor directories, nearest first;
3. the other files of X and their ancestor directories.

- A directory is offered even when it holds a single file of X, and is labelled with how many of X's files it holds: `build/ (3 files)`.
- The files of X are loaded when its file list is not expanded.
- `enter` picks, `esc` cancels.

## Entry

- Anchored to the repo root: `/notes/todo.md` for a file, `/build/` for a directory.
- Appended to the root `.gitignore`, which is created when missing, or to `info/exclude`.
- When the ignore file already holds the entry, nothing is written, and the ignore goes on to stop tracking the path.
- The private file is `<jj git root>/info/exclude`: `jj git root` prints `.git` in a colocated repo and `.jj/repo/store/git` otherwise, and the same directory from every workspace. `info/` is created when missing. When `jj git root` fails, the repo has no git backend and `I` is refused with `Private ignore needs a git-backed repo`.

## Confirmation

The ignore runs straight from the picker when only X and `@` lose files. A confirmation is asked when more is rewritten:

- other descendants of X touch the path: `Also removes build/ from 3 later changes`;
- the path holds files that X itself did not change: `Stops tracking 14 files under build/`.

## Commands

All of it is one ignore: it either fully happens or does not happen.

1. Record the current operation id.
2. Snapshot the working copy.
3. Write the entry.
   - Shared: `jj workspace add --name <tmp> -r X --sparse-patterns empty --no-colocate <tmpdir>`; in it `jj sparse set --add .gitignore`, append the entry, `jj squash`; then `jj workspace forget <tmp>` and delete the directory. When this rebased `@`, `jj workspace update-stale` in the main workspace.
   - Private: append the entry to `info/exclude`. No workspace.
4. When `@` is X or a descendant of X and tracks the path: `jj file untrack <path>`. This is what keeps the files on disk; it works because `@` now has the entry.
5. For X and every other descendant of X that touches the path, except `@` when step 4 ran: `jj restore --from 'root()' --into C <path>`. The root has no files, so the path becomes absent in C whether X added it or an ancestor did.

`--ignore-immutable` is passed when `!` is on. Without it, an immutable X or descendant makes jj refuse, and the ignore fails.

The temporary workspace is how a `.gitignore` edit reaches a change that is not checked out: it leaves the main working copy alone, so uncommitted edits to `.gitignore` in `@` stay in `@`, and X does not have to be an ancestor of `@`.

Afterwards the log reloads and the status reads `Ignored /build/ from <short-id>`, or `Stopped tracking build/ from <short-id>` when the entry already existed.

## Failure

When any step fails, jjtui restores the recorded operation (`jj op restore`), removes the temporary workspace and, for a private ignore, the entry it wrote, then shows jj's error.

Known causes:

- an immutable change with `!` off;
- a change between X and `@` that removes the entry or negates it with `!`, so `jj file untrack` refuses in `@`.

## Undo

One `u` reverts the whole ignore: when the last action was an ignore, `u` restores the operation recorded in step 1 instead of running `jj undo`. That brings back the tracked files and the `.gitignore` of every change; a private ignore's entry is outside jj, so jjtui removes that line itself.

## Known gaps

- No glob patterns (`*.log`); a pattern has to be added to `.gitignore` by hand.
- One path per ignore; several paths take several ignores.
- An uncommitted `.gitignore` edit in `@` next to the appended line can leave `@` with a conflict in `.gitignore`.
- A private ignore applies to the whole clone, but only X and its descendants stop tracking the path: changes outside that line that already track it keep doing so.
- A private ignore is shared by all workspaces of the repo, since they share one `info/exclude`.
