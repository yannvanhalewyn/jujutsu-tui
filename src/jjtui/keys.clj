(ns jjtui.keys
  "Key names and the normal-mode keymap. The keymap is also the source of the
   help screen.")

(defn key-str
  "Canonical name of a charm key-press message: \"j\", \"G\", \"enter\",
   \"space\", \"ctrl+d\", \"alt+x\", \"shift+tab\". Shift only shows up for
   named keys; uppercase letters arrive as themselves."
  [{:keys [key ctrl alt shift]}]
  (let [k (cond
            (keyword? key) (name key)
            (= " " key) "space"
            :else key)]
    (str (when ctrl "ctrl+") (when alt "alt+") (when (and shift (keyword? key)) "shift+") k)))

(def groups
  "[group-title [[keys action description] ...]] in display order."
  [["Navigation"
    [[["j" "down"] :cursor/down "Next row"]
     [["k" "up"] :cursor/up "Previous row"]
     [["g"] :cursor/top "First change"]
     [["G"] :cursor/bottom "Last change"]
     [["ctrl+d"] :cursor/half-down "Half page down"]
     [["ctrl+u"] :cursor/half-up "Half page up"]
     [["@"] :cursor/working-copy "Jump to working copy"]
     [["/"] :search "Search ids & descriptions"]
     [["w"] :repo/switch "Switch repo / workspace"]
     [["R" "ctrl+r"] :refresh "Refresh"]
     [["?"] :help "Help"]
     [["q"] :quit "Quit"]]]
   ["View"
    [[["tab"] :files/toggle "Toggle files of change"]
     [["shift+tab"] :files/toggle-all "Toggle files of all changes"]
     [["|"] :split/toggle "Toggle split diff pane"]
     [["J"] :preview/down "Scroll diff pane down"]
     [["K"] :preview/up "Scroll diff pane up"]
     [["ctrl+f"] :preview/page-down "Page diff pane down"]
     [["ctrl+b"] :preview/page-up "Page diff pane up"]
     [["<"] :split/shrink "Shrink log pane"]
     [[">"] :split/grow "Grow log pane"]
     [["L"] :revset/set "Set log revset"]]]
   ["Diff"
    [[["enter"] :diff/open "Diff change / marks / file"]
     [["D"] :diff/branch "Diff a branch against a base"]
     [["v"] :diff/pick-tool "Pick diff tool"]]]
   ["Marks"
    [[["m" "space"] :mark/toggle "Toggle mark"]
     [["escape"] :mark/clear "Clear marks"]]]
   ["Changes"
    [[["d"] :describe "Describe"]
     [["c"] :copy-menu "Copy… (id, sha, description…)"]
     [["x"] :commands/menu "Custom commands…"]
     [["n"] :new "New change (merge if marked)"]
     [["N"] :new-menu "New… (after / before)"]
     [["e"] :edit "Edit change"]
     [["a"] :abandon "Abandon"]
     [["A"] :absorb "Absorb into ancestors"]
     [["s"] :squash "Squash (pick target)"]
     [["S"] :split-change "Split (interactive)"]
     [["r"] :rebase "Rebase (pick destination)"]
     [["M"] :resolve "Resolve conflicts (merge tool)"]
     [["i"] :ignore/shared "Ignore a path in .gitignore…"]
     [["I"] :ignore/private "Ignore a path privately…"]
     [["u"] :undo "Undo"]
     [["U"] :redo "Redo"]
     [["!"] :toggle-ignore-immutable "Toggle --ignore-immutable"]]]
   ["Bookmarks & remotes"
    [[["b"] :bookmark/set "Set / create bookmark"]
     [["B"] :bookmark/menu "Bookmark… (delete / rename)"]
     [["p"] :push "Push"]
     [["P"] :push-bookmarks "Push change's bookmarks…"]
     [["f"] :fetch "Fetch"]
     [["F"] :pull "Pull change's bookmarks…"]]]])

(def keymap
  "key name -> action"
  (into {}
    (for [[_ bindings] groups
          [ks action] bindings
          k ks]
      [k action])))

(def search-keymap
  "Keys acting on the active search, ahead of the keymap: without one, n and
   N create changes and escape clears the marks."
  {"n" :search/next "N" :search/prev "escape" :search/clear})

(def hints
  "[key label] pairs the status bar shows per context, the most useful first:
   those that don't fit are dropped from the end, except the last."
  {:normal [["j/k" "move"] ["enter" "diff"] ["d" "describe"] ["n" "new"] ["e" "edit"] ["s" "squash"]
            ["r" "rebase"] ["m" "mark"] ["c" "copy"] ["/" "search"] ["tab" "files"] ["?" "help"]]
   :searched [["n/N" "next/prev match"] ["esc" "clear search"] ["?" "help"]]
   :rebase [["enter/o" "onto"] ["a" "after"] ["b" "before"] ["r" "source"] ["s" "mode"]
            ["d" "destination"] ["p" "parents"] ["esc" "cancel"] ["?" "help"]]
   :squash [["enter/o" "squash into"] ["s" "add/remove source"] ["esc" "cancel"]]})

(defn display-key [k]
  (case k
    "down" "↓"
    "up" "↑"
    "escape" "esc"
    k))
