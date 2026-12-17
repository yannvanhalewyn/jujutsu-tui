# jjtui

A terminal UI for Jujutsu: browse the change log and run jj operations on picked changes.

## Language

### Rebasing

**Source**:
A change explicitly picked to be rebased.
_Avoid_: selected change, rebased change

**Source mode**:
How each source expands into what moves: the source alone (`-r`), the source and its descendants (`-s`), or the whole branch containing the source relative to the destination (`-b`).
_Avoid_: rebase mode, flag

**Moving set**:
Every change the rebase will move to the destinations, derived from the sources, the source mode and, for `-b`, the destinations.
_Avoid_: affected changes, projected changes, selection

**Reparented change**:
A change outside the moving set that the rebase rewrites in place, such as a child of an `-r` source re-attached to that source's parent.
_Avoid_: affected change, collateral

**Destination**:
A change the moving set is rebased onto, after, or before; a rebase has one or more.
_Avoid_: target, onto

**Mark**:
A change flagged in the log for a batch operation; marks become the sources when a rebase starts.
_Avoid_: selection

### Custom commands

**Custom command**:
A command the user defines in their configuration and runs against picked changes: once per change, or once over the set.
_Avoid_: action (that is a built-in operation bound to a key), hook, plugin

### Ignoring

**Ignore**:
To add a path to an ignore file and stop tracking it from a change onward: the path leaves that change and every descendant, and stays on disk.
_Avoid_: untrack (that is the jj command), exclude

**Shared ignore**:
An ignore whose entry is recorded in the repo's `.gitignore`, as part of the change it starts from.
_Avoid_: public ignore, committed ignore

**Private ignore**:
An ignore whose entry lives outside history, so only this clone sees it.
_Avoid_: local ignore, exclude
