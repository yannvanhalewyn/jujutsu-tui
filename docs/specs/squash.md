# Spec: squash pick

How squashing works in jjtui: the keys, what the screen shows, and the `jj squash` command that results. It shares pick mode with rebasing ([`rebase.md`](rebase.md)) but is deliberately simpler: one destination, no source mode.

Code: `src/jjtui/app.clj` (`start-pick`, `toggle-source`, `finish-pick`, `squash`, `squash-needs-editor?`, `handle-pick-key`), `src/jjtui/view.clj` (`log-lines`, `status-line`), `src/jjtui/keys.clj` (`hints`). Tests: `squash-pick-test`, `squash-pick-view-test` in `test/jjtui/app_test.clj`.

## Entering

`s` in the log starts a squash pick (mode `:pick`, action `:squash`).

- The sources are the **marks**, or the cursor's change when nothing is marked.
- When the cursor's change is a source, the cursor steps to the next change, so `s enter` squashes a change into the one below it.

## Keys

| Key | Behaviour |
| --- | --- |
| `enter` `o` | squash the sources into the cursor's change |
| `s` | add the cursor's change as a source, or remove it, then step to the next change. Removing the only source cancels the pick |
| `esc` `q` | cancel |
| navigation, `n` `N` | move the cursor and step through search matches as in the log |

The rebase-only keys (`a`, `b`, `d`, `p`, and `s` as a mode cycle) do nothing here.

Finishing:

- The destination is the cursor's change. Refused with `Can't squash a change into itself` when it is a source, and with `No change at cursor` when there is none.
- Runs `jj squash --from "S1 | S2 …" --into D [--ignore-immutable]`, then clears the marks and reloads the log.
- jj opens an editor only when it has to combine descriptions, so jjtui counts the described changes among the sources and the destination:
  - at most one: the command runs in the background;
  - more than one: the TUI suspends and jj runs in the terminal, so its editor can open. Quitting the editor with an error (`:cq` in Vim) cancels the squash; quitting without saving does not.

## Screen

- A source's node in the log is replaced by a bold yellow `▼`. The node is found the same way as in the rebase pick.
- Status bar: the `SQUASH INTO` badge, `Pick destination for N change(s)`, then the key hints `enter/o squash into  s add/remove source  esc cancel`. A message (a refusal) replaces the hints until the next key.
- There is no bottom widget and no command preview.

## Known gaps

- `?` opens the main help, which replaces the pick: the sources are lost and the squash has to be started again.
- The destination is not marked in the log beyond the cursor.
- Sources can only be squashed into a single destination that is loaded in the log.
