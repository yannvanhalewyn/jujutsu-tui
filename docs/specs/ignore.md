# Spec: ignore

How ignoring a path works in jjtui: the keys, the picker, and the jj commands that result. Terms (**ignore**, **shared ignore**, **private ignore**) are defined in [`GLOSSARY.md`](../../GLOSSARY.md).

Status: implemented.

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

All of it is one ignore: it either fully happens, as a single jj operation, or does not happen.

1. Snapshot the working copy (`jj util snapshot`).
2. Record the current operation id. After the snapshot: restoring an operation from before it would revert uncommitted edits on disk.
3. Write the entry.
   - Shared: `jj workspace add --name <tmp> -r X --sparse-patterns empty --no-colocate <tmpdir>`; in it `jj sparse set --add .gitignore`, append the entry, `jj squash`, `jj workspace forget`; then delete the directory and `jj workspace update-stale` in the main workspace. The forget runs inside the temporary workspace because the squash leaves the main working copy stale, and jj refuses commands there until `update-stale`.
   - Private: append the entry to `info/exclude`. No workspace.
4. When `@` is X or a descendant of X and tracks the path: `jj file untrack <path>`. This is what keeps the files on disk; it works because `@` now has the entry.
5. For X and every other descendant of X that touches the path, except `@` when step 4 ran: `jj restore --from 'root()' --into C <path>`, descendants before their ancestors, X last. The root has no files, so the path becomes absent in C whether X added it or an ancestor did. The order matters: restoring X first turns a descendant that modified the path into a conflict, and a change below it that already lost the path (`@` after step 4) comes out of the next restore tracking it again, conflicted. Descendants first, a change is only ever rebased onto a parent that lost a path it had already lost itself, which never conflicts.
6. Fold the operations of steps 3 to 5 into one: `jj op abandon <recorded>..@-` leaves the last, which holds the end result, directly on the recorded one. A `jj undo` from anywhere then reverts the whole ignore instead of its last command.

`--ignore-immutable` is passed when `!` is on. Without it, an immutable X or descendant makes jj refuse, and the ignore fails.

The temporary workspace is how a `.gitignore` edit reaches a change that is not checked out: it leaves the main working copy alone, so uncommitted edits to `.gitignore` in `@` stay in `@`, and X does not have to be an ancestor of `@`.

Afterwards the log reloads and the status reads `Ignored /build/ from <short-id>`, or `Stopped tracking build/ from <short-id>` when the entry already existed.

## Failure

When any step fails, jjtui reverts to the recorded operation, removes the temporary workspace and, for a private ignore, the entry it wrote, then shows jj's error.

Reverting is `jj workspace update-stale`, folding the operations so far into one as in step 6, `jj undo --allow-cross-workspace`, and abandoning the undone operation. Not `jj op restore`: a later `jj undo` undoes a restore, which brings the half-applied ignore back, and a restore whose operations were abandoned underneath it is a no-op that `jj undo` can never get past.

Known causes:

- an immutable change with `!` off;
- a change between X and `@` that removes the entry or negates it with `!`, so `jj file untrack` refuses in `@`.

## Undo

One `u` reverts the whole ignore: when the last action was an ignore and its operation still is the repo's latest, `u` reverts to the operation recorded in step 2, the same way a failure does. That brings back the tracked files and the `.gitignore` of every change; a private ignore's entry is outside jj, so jjtui removes that line itself. The next `u` goes on with what came before the ignore.

The ignore's operation is abandoned by that `u`, so `U` has nothing to redo. Redoing an ignore would check out changes without the path while the working copy tracks it, which deletes the files from disk.

Once the repo has moved on, by another command or by edits on disk that got snapshotted, `u` is a plain `jj undo` of whatever came last. Reaching the ignore that way still reverts it whole, as it is one operation.

## Known gaps

- No glob patterns (`*.log`); a pattern has to be added to `.gitignore` by hand.
- One path per ignore; several paths take several ignores.
- An uncommitted `.gitignore` edit in `@` next to the appended line can leave `@` with a conflict in `.gitignore`.
- A private ignore applies to the whole clone, but only X and its descendants stop tracking the path: changes outside that line that already track it keep doing so.
- A private ignore is shared by all workspaces of the repo, since they share one `info/exclude`.
- Only this workspace's working copy keeps the files on disk. Another workspace whose working copy is X or a descendant is restored like any other change, and loses the files on its next `jj workspace update-stale`.
- An ignore undone by a later `jj undo`, from the CLI or by `u` after other commands, leaves two things behind: the entry of a private ignore stays in `info/exclude`, and `jj redo` can redo the ignore, deleting the files from disk.
- When nothing had to be untracked or restored after the entry was written, the ignore's one operation is the temporary workspace's, and a plain `jj undo` refuses it without `--allow-cross-workspace`. `u` right after the ignore passes it.
