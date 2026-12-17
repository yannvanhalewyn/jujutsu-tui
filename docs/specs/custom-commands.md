# Spec: custom commands

Terms (**custom command**, **mark**) are defined in [`GLOSSARY.md`](../../GLOSSARY.md).

Status: not implemented.

## Problem Statement

jjtui offers a fixed set of operations. Anything else I want to do to a change, such as having an LLM write its description, means leaving the log, copying a change id, and typing a command in a shell. That is slow for one change and tedious for several, and the log does not show the result until I come back and refresh.

## Solution

I define **custom commands** in my jjtui configuration. Each is a command template with a key and a label. In the log, `x` opens a menu of them; pressing a command's key runs it against the cursor's change, or against every marked change. Commands run in the background, one at a time, while I keep using jjtui, and the log refreshes after each run.

```clojure
:commands
{:describe {:key   "d"
            :label "AI describe"
            :cmd   "jj describe -r $change-id -m \"$(omp -p 'Write a commit message for jj change $change-id')\""}
 :browse   {:key "o" :label "Open in lazygit" :cmd "lazygit" :each? false :interactive? true}}
```

jjtui knows nothing about descriptions or LLMs: the command does the work, jjtui supplies the change and shows the outcome.

## User Stories

1. As a jjtui user, I want to define a custom command in my config file, so that I can run my own tooling against changes without leaving the log.
2. As a jjtui user, I want an LLM to write the description of the cursor's change with two keystrokes, so that I don't write routine descriptions by hand.
3. As a jjtui user, I want `x` to open a menu listing my custom commands with their keys and labels, so that I don't have to remember what I configured.
4. As a jjtui user, I want each custom command to have its own key inside the menu, so that my keys never collide with built-in actions, now or in later versions.
5. As a jjtui user, I want the menu ordered predictably, so that entries stay where I expect them.
6. As a jjtui user, I want `esc` to close the menu without running anything, so that an accidental `x` costs nothing.
7. As a jjtui user with no custom commands configured, I want `x` to tell me so and point at the config key, so that I can discover the feature.
8. As a jjtui user, I want a custom command to run against the cursor's change when nothing is marked, so that the common case needs no setup.
9. As a jjtui user, I want a custom command to run once per marked change when changes are marked, so that I can describe a whole stack in one go.
10. As a jjtui user, I want a command to opt into a single run over the whole set, so that tools taking a revset get one invocation instead of many.
11. As a jjtui user, I want `$change-id` and `$commit-id` in a per-change command, so that the command can address the change it runs against.
12. As a jjtui user, I want `$revset` in every command, so that one template works for the single change and for the marked set.
13. As a jjtui user, I want substituted values shell-quoted in string templates, so that a value can never break or inject into my command.
14. As a jjtui user, I want to write a command as a shell string or as an argv vector, so that custom commands follow the same rules as diff tools and the preview command.
15. As a jjtui user, I want commands to run from the workspace root, so that relative paths and jj itself behave as in my shell.
16. As a jjtui user, I want custom commands to run in the background, so that a 30-second LLM call doesn't freeze the log.
17. As a jjtui user, I want to keep describing, squashing and rebasing while a custom command runs, so that a slow command doesn't block my work.
18. As a jjtui user, I want custom command runs to execute one at a time, so that parallel rewrites of one stack never produce divergent changes.
19. As a jjtui user, I want to start another custom command while one is running and have it queue, so that I don't have to wait to line up work.
20. As a jjtui user, I want the status bar to show what is running and how far the queue is, such as `AI describe 2/5…`, so that I know work is in progress.
21. As a jjtui user, I want the log to refresh after every run, so that each new description appears as soon as it is written.
22. As a jjtui user, I want marks cleared once a custom command has been started on them, so that the next operation doesn't act on a stale set.
23. As a jjtui user, I want the status line to show the command's label when it succeeds, so that I know it finished.
24. As a jjtui user, I want a failing run to show its exit code and the last line of its error output, so that I can tell what went wrong.
25. As a jjtui user, I want the remaining runs to continue after one fails, so that one bad LLM call doesn't abandon the rest of the stack.
26. As a jjtui user, I want a final count such as `AI describe: 4 done, 1 failed`, so that I know whether to look for the one that failed.
27. As a jjtui user, I want to cancel from the `x` menu while something is running, so that a hung command doesn't hold the queue forever.
28. As a jjtui user, I want cancelling to stop the running process and drop everything queued, so that nothing else starts behind my back.
29. As a jjtui user, I want quitting jjtui to stop the running command and drop the queue, so that no orphaned process keeps rewriting my repo.
30. As a jjtui user, I want a command to declare itself interactive, so that tools needing the terminal get it, the way diff tools do.
31. As a jjtui user, I want an interactive command to optionally wait for a key after it exits, so that I can read its output before the log returns.
32. As a jjtui user, I want the log to refresh when an interactive command returns, so that I see what it changed.
33. As a jjtui user, I want an undo after a custom command to revert what it did, so that an unwanted LLM description is one `u` away.
34. As a jjtui user, I want jj's own refusal shown when a command targets an immutable change, so that I understand why nothing happened.
35. As a jjtui user, I want two commands sharing a key reported as a config error at startup, so that I never run the wrong one.
36. As a jjtui user, I want a malformed command entry reported as a config error, so that the menu never offers a command that cannot run.
37. As a jjtui user, I want my custom commands merged with the rest of my config the way diff tools are, so that the file stays one consistent format.
38. As a jjtui user, I want the `x` key listed in the help screen, so that the feature is discoverable next to the built-in actions.
39. As a jjtui user, I want custom commands documented with the LLM describe example, so that I can copy a working starting point.

## Implementation Decisions

- **Term.** The feature is the **custom command**. "Action" stays reserved for built-in operations bound to a key.
- **Generic only.** No describe-specific integration and no pre-filled describe popup. Text an LLM writes lands unreviewed; the user edits it with the describe action or reverts with undo.
- **Config.** A `:commands` map in the user config, keyed by name, deep-merged like the diff tools. Each entry holds a key, a label, a command template, and three optional flags: `:each?` (default true), `:interactive?` (default false), `:wait?` (default false, interactive commands only). The internal config gains the expanded form with qualified keys and booleans, following the existing user-to-internal bridge. Global config only; no per-repo file.
- **Validation.** Two commands with the same key, or an entry missing its key, label or command, is a config error surfaced through the existing config-error path; the defaults apply.
- **Templates.** Custom commands reuse the existing command template and its rendering: a string runs through the shell with substituted values quoted, a vector is argv.
- **Variables.** `$change-id` and `$commit-id` for per-change runs; `$revset` for all runs: the change's id for a per-change run, the union of the marked changes for a set run. No description or file variables.
- **Targets.** The cursor's change without marks; the marked changes with marks. `:each?` true makes one run per change, in log order; false makes one run over the set. Marks are cleared when the runs are enqueued.
- **Menu.** `x` in normal mode opens the existing menu mode, listing commands ordered by name. While a run is active or queued the menu also offers a cancel entry. With no commands configured, `x` reports that instead of opening an empty menu.
- **Queue.** App state holds one FIFO queue of runs plus the run in flight. A run is rendered to argv when enqueued. Exactly one background run is in flight at a time; its result message starts the next. The queue is independent of the busy lock: built-in operations start while it drains, and custom commands enqueue while a built-in operation runs.
- **Effect and message.** One new effect runs a rendered argv in the workspace root with no stdin, capturing stderr; its message carries the exit code and the last non-blank stderr line. Stdout is dropped.
- **Refresh.** Every result message triggers a log reload, success or failure.
- **Reporting.** While runs remain, the status bar shows the label and progress. A single successful run reports the label; a single failed run reports the exit code and stderr line. A batch reports done and failed counts when its last run finishes.
- **Failure.** A failed run does not stop the queue.
- **Cancel.** Cancelling kills the process in flight and empties the queue; a result arriving for a cancelled run is ignored. Quitting does the same. The effects layer keeps the handle of the process in flight so it can be killed.
- **Interactive commands.** They bypass the queue and go through the existing suspend-and-run path, with its wait and reload options. Interactive implies a single run over the set, whatever `:each?` says.
- **Immutable changes.** The ignore-immutable toggle does not reach custom commands; jj's refusal surfaces as a failed run.
- **Help and hints.** The key is added to the keymap that feeds the help screen.
- **Docs.** README and the configuration docs gain the `:commands` key, the variables, and the LLM describe example.

## Testing Decisions

Good tests here assert what a user or the effects layer can observe: the state after a key or message, the effects emitted, the status text, the internal config produced from a user config. They do not assert private helpers or the shape of intermediate data.

Two existing seams, no new one:

- **The state transition function**, driven by the key-press and step helpers of the app tests, which already check state, messages and effects against their schemas. Covers: the menu and its entries; the empty-config message; one run per marked change in log order; a single run with the set's revset when `:each?` is false; the rendered argv, including quoting, in the emitted effect; exactly one run in flight; the queue advancing on each result; continuing after a failure; the final counts; a log reload after each result; marks cleared on enqueue; a built-in operation starting while the queue drains, and a custom command enqueuing while a built-in operation is busy; cancel emptying the queue and a late result being ignored; interactive commands taking the suspend path with their wait option. Prior art: the app tests for the copy menu, marks, and jj operation results.
- **Config merging and translation.** Covers: the flag defaults, deep-merge with existing entries, the expanded internal form, and duplicate keys or incomplete entries reported as a config error with defaults applied. Prior art: the config tests for merging, user-to-internal translation and the clipboard command.

The new schemas for the effect, the message and the queue state join the existing ones, so the step helper checks them in every test.

Not tested, by decision: actually running the process, capturing stderr, and killing it on cancel. This lives in the thin effects layer and is verified by hand.

## Out of Scope

- An ad-hoc shell prompt for typing one-off commands with change ids pre-filled. It is a separate item; it should reuse these variables.
- An output pane or log of command output.
- A describe-specific integration, such as pre-filling the describe popup for review.
- Per-repo command definitions, which would let a cloned repo make jjtui run commands.
- Binding custom commands to top-level keys, and rebinding built-in actions.
- Running custom commands in parallel.
- Per-row markers for queued or running changes.
- Triggering commands on events, such as after a change is created.
- A timeout for runs; cancel is the remedy for a hung command.
- Passing the ignore-immutable toggle to custom commands.

## Further Notes

- A per-change command reads the change at the moment its run starts, not when it was enqueued. A change rewritten in between keeps its change id, so `$change-id` still resolves; `$commit-id` may by then name a hidden commit. Prefer `$change-id` in commands that write.
- A change abandoned while its run is queued makes that run fail with jj's error, which counts as a failed run.
- A custom command that issues several jj commands leaves several operations, so one undo reverts only the last. The describe example is a single operation.
- LLM calls read the change through jj, so a built-in operation running at the same moment can hand the LLM a diff that is already stale. The description is then written to the current version of the change.
