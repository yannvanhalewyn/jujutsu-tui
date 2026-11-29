# Spec: rebase pick

How rebasing works in jjtui: the keys, what the log and the bottom of the screen show, and the `jj rebase` command that results. Terms in **bold** are defined in [`GLOSSARY.md`](../../GLOSSARY.md); use them in code, tests and UI text.

Code: `src/jjtui/app.clj` (`start-pick`, `toggle-source`, `toggle-destination`, `toggle-parent-destinations`, `rebase`, `handle-pick-key`), `src/jjtui/state.clj` (`rebase-pick`, `rebase-args`), `src/jjtui/view.clj` (`log-lines`, `rebase-panel`, `status-line`), `src/jjtui/keys.clj` (`hints`). Tests: `rebase-pick-test`, `rebase-moving-set-test`, `rebase-destinations-test`, `rebase-pick-view-test` in `test/jjtui/app_test.clj`.

## Entering

`r` in the log starts a rebase pick (mode `:pick`, action `:rebase`).

- The **sources** are the **marks**, or the cursor's change when nothing is marked.
- The **source mode** starts at `-r`.
- No **destinations** are marked: the cursor's change is the destination.
- When the cursor's change is a source, the cursor steps to the next change, so `r enter` rebases onto it.

## Moving set

Everything below is computed in memory from the loaded log entries (`state/rebase-pick`), on every key and render. jj is never asked. Changes outside the loaded revset can't be seen.

| Source mode | **Moving set** |
| --- | --- |
| `-r` | the sources |
| `-s` | the sources and their loaded descendants |
| `-b` | for each source S, `roots(D..S)::`, where D is the destinations (marked, else the cursor's change) |

- The sources always count as part of the moving set, including the `-b` case where jj would move nothing (a destination that descends from the source). This keeps "rebase onto a source" refused.
- With `-b` and no marked destination, the moving set follows the cursor. Once a destination is marked it stops following.
- **Reparented changes** exist only with `-r`: the loaded children of a source that are not in the moving set. What happens on the destination side is not predicted, since onto / after / before is only known at the final key.
- A custom revset (`L`) may hide descendants; the widget then says `· revset may hide more`.

## Keys

| Key | Behaviour |
| --- | --- |
| `enter` `o` | rebase onto the destinations (`-d`) |
| `a` | rebase after them (`-A`) |
| `b` | rebase before them (`-B`) |
| `r` | add the cursor's change as a source, or remove it, then step to the next change. Removing the only source cancels the pick. Refused on a change another source already moves: `already moving via <short id>` |
| `s` | cycle the source mode `-r` → `-s` → `-b`, for every source. Sources are never dropped when another one makes them redundant: all are passed to jj |
| `d` | mark the cursor's change as a destination, or unmark it, then step to the next change. Refused inside the moving set. Unmarking the last one falls back to the cursor's change; it does not cancel |
| `p` | parents mode: the sources' current parents (in parent order, deduplicated, those in the moving set skipped) become the marked destinations, so `d` can toggle each on or off. `p` again, while the destinations are still exactly those parents, unmarks them. Refused when there are none: `No parents outside the moving set` |
| `?` | show the rebase docs in the widget; `?`, `esc` or `q` close them. The other keys keep working while they are open |
| `esc` `q` | cancel (after closing the docs, if open) |
| navigation, `n` `N` | move the cursor and step through search matches as in the log |

Finishing (`enter` `o` `a` `b`):

- The destinations are the marked ones, in marking order (`p` gives parent order); the cursor is ignored unless marked. Without marks, the cursor's change.
- Refused with `✗ inside moving set` when any destination is in the moving set, and with `No change at cursor` when there is none.
- Runs `jj rebase <mode> S1 <mode> S2 … <dest-flag> D1 <dest-flag> D2 … [--ignore-immutable]` in the background, clears the marks and reloads the log.
- jjtui never blocks on immutable changes; jj's error is the authority.

A parent outside the loaded revset is kept by `p` as a commit id. It is passed to jj and counted, but it has no row, so `d` cannot unmark it.

## Log

On node rows, while picking:

| Shown | Meaning |
| --- | --- |
| node replaced by bold yellow `▲` | source |
| node replaced by bold cyan `◎` | marked destination |
| node kept, recoloured yellow (red when immutable and `--ignore-immutable` is off) | in the moving set, not a source |
| yellow `▎` rail in the gutter, on every row of the change | in the moving set |
| dim `↰` in the gutter | reparented change |

- The node is the first character of the row that is not an edge of another column (`│ | ╷ ╎ ┆ :` or a space), so it is found at any graph depth and for any node template.
- The cursor's row carries a right-aligned label: dim `destination` while no destination is marked, red `✗ inside moving set` when the cursor is in the moving set. With marked destinations there is no label unless the cursor is in the moving set. The label is hidden when the log pane is 40 columns or narrower.
- Marks (`●`) and search matches (`›`) keep their gutter glyph on rows outside the moving set.

## Widget

The bottom panel, titled `Rebase`:

```
── Rebase ───────────────────────────────────────────────
  jj rebase -s kqmqywxy -d rnrrustp -d lqtlyptz
  moving 2 → 2 destinations (current parents)
```

1. The command `enter` would run, with `-d`. Ids are shown as their short ids (a commit id of an unloaded parent as its first 12 characters); jj receives the full ids.
2. `moving N`, then `· reparenting N` when there are any, then `→ cursor` or `→ N destination(s)`. After that, in order and only when they apply: dim `(current parents)` while the destinations are exactly the sources' parents, red `⚠ N immutable` (hidden while `--ignore-immutable` is on), dim `· revset may hide more`.
3. With `?`: the docs, one row per term (the three source modes, the glyphs, destinations, parents mode, onto / after / before).

## Status bar

```
 REBASE   -s +descendants  │ enter/o onto  a after  b before  r source  s mode  d destination  p parents  esc cancel  ? help
```

- The badge, then the current source mode alone (`-r revs`, `-s +descendants`, `-b branch`) on a background, then the key hints.
- Keys are bold bright purple. Hints that do not fit are dropped whole from the end; the last one (`? help`) always stays.
- A message (a refusal, what `p` did) replaces the hints until the next key.

## Not done

- No preview of the resulting tree.
- No jj queries for changes outside the loaded revset.
- No prediction of reparenting on the destination side.
- The source mode has no animation when it changes.
