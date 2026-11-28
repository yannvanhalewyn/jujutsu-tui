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
