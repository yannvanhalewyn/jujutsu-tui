(ns jjtui.app-test
  (:require
    [charm.components.text-input :as ti]
    [charm.message :as msg]
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing]]
    [jjtui.app :as app]
    [jjtui.config :as config]
    [jjtui.effects :as effects]
    [jjtui.graph :as graph]
    [jjtui.log :as log]
    [jjtui.log-test :refer [file-line marker]]
    [jjtui.state :as st]
    [jjtui.view :as view]
    [malli.core :as m]
    [malli.error :as me]))

(def log-output
  (str/join "\n"
    [(str "@  " (marker {:id "wwww" :commit "cw" :parents ["cb"] :wc? true}) "wwww")
     "│  (no description set)"
     (str "○  " (marker {:id "bbbb" :commit "cb" :parents ["ca"] :description "B" :bookmarks ["feat"] :conflict? true}) "bbbb")
     "│  B"
     (file-line "│  " "modified" "b.clj")
     (str "○  " (marker {:id "aaaa" :commit "ca" :parents ["cm"] :description "A" :full-description "A  Fixes the Login bug"}) "aaaa")
     "│  A"
     (str "◆  " (marker {:id "mmmm" :commit "cm" :parents [] :immutable? true :description "M"}) "mmmm")
     "│  M"]))

(def merge-log-output
  "@ on top of the merge gggg of bbbb and cccc, both on the immutable mmmm."
  (str/join "\n"
    [(str "@    " (marker {:id "wwww" :commit "cw" :parents ["cg"] :wc? true}) "wwww")
     (str "○    " (marker {:id "gggg" :commit "cg" :parents ["cb" "cc"] :description "G"}) "gggg")
     "├─╮"
     (str "│ ○  " (marker {:id "cccc" :commit "cc" :parents ["cm"] :description "C"}) "cccc")
     (str "○ │  " (marker {:id "bbbb" :commit "cb" :parents ["cm"] :description "B"}) "bbbb")
     "├─╯"
     (str "◆  " (marker {:id "mmmm" :commit "cm" :parents [] :immutable? true :description "M"}) "mmmm")]))

(defn- checked
  "Asserts that `x` matches `schema`, returning it."
  [schema x]
  (is (nil? (some-> (m/explain schema x) me/humanize)) (str "matches " (m/form schema)))
  x)

(defn- step
  "update-state, checking the message, the new state and its effects against
   their schemas. charm's own messages aren't ours to check."
  [state message]
  (when (= "msg" (namespace (:type message)))
    (checked effects/Msg message))
  (let [[state fx] (app/update-state state message)]
    [(checked st/State state) (mapv #(checked effects/Effect %) fx)]))

(defn- loaded-msg [gen output]
  {:type :msg/log-loaded :msg/gen gen :msg/result (log/parse output)})

(defn- loaded
  "A state with `output` (the sample log by default) loaded, cursor on the
   working copy."
  ([] (loaded log-output))
  ([output]
   (let [s (checked st/State (assoc (app/init-state {:config (config/user->internal config/defaults)
                                                     :repo {:repo/dir "/repo" :repo/base-template "t"}})
                               :app/width 100 :app/height 30))
         [s [fx]] (app/start s)]
     (first (step s (loaded-msg (:fx/gen fx) output))))))

(defn- press
  "Feeds keys through update-state. Returns [state effects-of-last-key]."
  [state & ks]
  (reduce (fn [[s _] k]
            (step s (cond
                      (map? k) k
                      (= "enter" k) (msg/key-press :enter)
                      (= "escape" k) (msg/key-press :escape)
                      :else (msg/key-press k))))
    [state []]
    ks))

(defn- cursor-id [s] (:change/id (st/cursor-entry s)))
(defn- jj-args [effects] (:fx/args (first (filter #(= :jj (:fx/type %)) effects))))

(deftest navigation-test
  (let [s (loaded)]
    (is (= "wwww" (cursor-id s)) "starts on the working copy")
    (testing "j visits file rows, which belong to their change"
      (let [[s] (press s "j" "j")]
        (is (= "bbbb" (cursor-id s)))
        (is (= "b.clj" (get-in s [:app/repo :repo/cursor :file/path])))))
    (testing "G and g jump to the ends"
      (is (= "mmmm" (cursor-id (first (press s "G")))))
      (is (= "wwww" (cursor-id (first (press s "G" "g"))))))))

(deftest search-test
  (let [s (loaded)]
    (testing "matches change id and commit id prefixes, and any description line ignoring case"
      (is (= "aaaa" (cursor-id (first (press s "/" "a" "a")))))
      (is (= "mmmm" (cursor-id (first (press s "/" "c" "m")))))
      (is (= "aaaa" (cursor-id (first (press s "/" "L" "O" "G" "I" "N"))))))
    (testing "typing jumps to the first match from where the search started, wrapping"
      (is (= "bbbb" (cursor-id (first (press s "/" "b")))))
      (is (= "aaaa" (cursor-id (first (press s "j" "j" "j" "/" "b")))) "the cursor's own change counts")
      (is (= "bbbb" (cursor-id (first (press s "G" "/" "b"))))))
    (testing "down and up step through the matches, wrapping"
      (is (= ["aaaa" "bbbb" "aaaa"]
             (map #(cursor-id (first (apply press s "/" "b" %))) [["down"] ["down" "down"] ["up"]]))))
    (testing "a query matching nothing goes back to where the search started"
      (is (= "wwww" (cursor-id (first (press s "/" "a" "z"))))))
    (testing "enter keeps the cursor on the match and activates the search, escape goes back"
      (let [[s'] (press s "/" "b" "down" "enter")]
        (is (nil? (:app/mode s')))
        (is (= "aaaa" (cursor-id s')))
        (is (= "b" (get-in s' [:app/repo :repo/search]))))
      (let [[s'] (press s "/" "b" "escape")]
        (is (nil? (:app/mode s')))
        (is (= "wwww" (cursor-id s')))
        (is (nil? (get-in s' [:app/repo :repo/search])))))
    (testing "enter without a match says so and leaves no active search"
      (let [[s'] (press s "/" "z" "enter")]
        (is (= :error (get-in s' [:app/message :message/level])))
        (is (nil? (get-in s' [:app/repo :repo/search])))))))

(deftest active-search-test
  (let [[s] (press (loaded) "/" "b" "enter")]
    (is (= "bbbb" (cursor-id s)))
    (testing "n and N step through the matches, wrapping, instead of creating changes"
      (let [[s' fx] (press s "n")]
        (is (= "aaaa" (cursor-id s')))
        (is (empty? fx)))
      (is (= "bbbb" (cursor-id (first (press s "n" "n")))))
      (is (= "aaaa" (cursor-id (first (press s "N"))))))
    (testing "n and N also move while picking a target"
      (let [[s'] (press s "r")
            [s''] (press s' "n")]
        (is (= :pick (get-in s'' [:app/mode :mode/type])))
        (is (= "aaaa" (cursor-id s')) "r steps past the source")
        (is (= "bbbb" (cursor-id s'')) "n wraps to the first match")))
    (testing "/ starts from the active query; escape keeps it"
      (is (= "b" (ti/value (get-in (first (press s "/")) [:app/mode :mode/input]))))
      (is (= "b" (get-in (first (press s "/" "x" "escape")) [:app/repo :repo/search])))
      (is (nil? (get-in (first (press s "/" "x" "enter")) [:app/repo :repo/search])) "bx matches nothing"))
    (testing "escape clears the search before the marks, then n creates a change again"
      (let [[s'] (press s "m" "escape")]
        (is (nil? (get-in s' [:app/repo :repo/search])))
        (is (= #{"bbbb"} (get-in s' [:app/repo :repo/marks])))
        (is (empty? (get-in (first (press s' "escape")) [:app/repo :repo/marks])))
        (is (= "new" (first (jj-args (second (press s' "n"))))))))))

(deftest cursor-survives-reload-test
  (let [[s] (press (loaded) "j")
        ;; A new change on top shifts every row down
        shifted (str "○  " (marker {:id "nnnn" :commit "cn" :parents ["cw"]}) "nnnn\n│  N\n" log-output)
        [s] (step (assoc s :app/log-gen 7) (loaded-msg 7 shifted))]
    (is (= "bbbb" (cursor-id s)))
    (testing "results of an older load are dropped"
      (let [[s2] (step s (loaded-msg 3 ""))]
        (is (= (get-in s [:app/repo :repo/log]) (get-in s2 [:app/repo :repo/log])))))))

(deftest marks-test
  (let [[s] (press (loaded) "m")]
    (is (= #{"wwww"} (get-in s [:app/repo :repo/marks])))
    (is (= "bbbb" (cursor-id s)) "marking moves to the next change")
    (is (nil? (get-in s [:app/repo :repo/cursor :file/path])) "skipping its files")
    (let [[s] (press s "m")]
      (is (= #{"wwww" "bbbb"} (get-in s [:app/repo :repo/marks])))
      (testing "batch actions use the marks"
        (let [[_ fx] (press s "n")]
          (is (= ["new" "wwww" "bbbb"] (jj-args fx)))))
      (testing "esc clears"
        (is (empty? (get-in (first (press s "escape")) [:app/repo :repo/marks]))))
      (testing "c opens the copy menu instead of clearing"
        (let [[s] (press s "c")]
          (is (= #{"wwww" "bbbb"} (get-in s [:app/repo :repo/marks])))
          (is (= :copy (get-in s [:app/mode :mode/purpose]))))))))

(deftest rebase-pick-test
  (let [[s] (press (loaded) "r")
        cursor-id #(:change/id (st/cursor-entry %))]
    (is (= :pick (get-in s [:app/mode :mode/type])))
    (testing "r makes the cursor's change the source and steps to the next change"
      (is (= ["wwww"] (get-in s [:app/mode :mode/sources])))
      (is (= "bbbb" (cursor-id s))))
    (testing "with marks the cursor isn't a source, so it stays"
      (let [[s] (press (loaded) "j" "j" "j" "m" "g" "r")]
        (is (= ["aaaa"] (get-in s [:app/mode :mode/sources])))
        (is (= "wwww" (cursor-id s)))))
    (testing "s cycles the source mode, a inserts after the destination"
      (let [[s fx] (press s "s" "j" "j" "a")]
        (is (nil? (:app/mode s)))
        (is (= ["rebase" "-s" "wwww" "-A" "aaaa"] (jj-args fx)))))
    (testing "enter rebases onto the destination"
      (let [[_ fx] (press s "G" "enter")]
        (is (= ["rebase" "-r" "wwww" "-d" "mmmm"] (jj-args fx)))))
    (testing "can't rebase onto a source"
      (let [[s fx] (press s "g" "enter")]
        (is (empty? fx))
        (is (= :error (get-in s [:app/message :message/level])))))
    (testing "chained r adds the cursor's change to the sources and steps past its files to the next change"
      (let [[s] (press s "r")]
        (is (= ["wwww" "bbbb"] (get-in s [:app/mode :mode/sources])))
        (is (= "aaaa" (cursor-id s)))
        (testing "the source flag applies to each"
          (let [[_ fx] (press s "s" "s" "G" "enter")]
            (is (= ["rebase" "-b" "wwww" "-b" "bbbb" "-d" "mmmm"] (jj-args fx)))))
        (testing "r on a source removes it, and steps on too"
          (let [[s] (press s "k" "r")]
            (is (= ["wwww"] (get-in s [:app/mode :mode/sources])))
            (is (= "aaaa" (cursor-id s)))))
        (testing "removing the last one cancels the rebase, leaving the cursor"
          (let [[s] (press s "k" "r" "g" "r")]
            (is (nil? (:app/mode s)))
            (is (= "wwww" (cursor-id s)))))))
    (testing "--ignore-immutable applies when toggled"
      (let [[s] (press (loaded) "!" "r" "G")
            [_ fx] (press s "enter")]
        (is (= ["rebase" "-r" "wwww" "-d" "mmmm" "--ignore-immutable"] (jj-args fx)))))))

(deftest rebase-moving-set-test
  (let [moving #(:pick/moving (st/rebase-pick %))
        ;; aaaa is the source, bbbb and wwww descend from it
        [s] (press (loaded) "j" "j" "j" "r" "s" "k" "k")]
    (is (= "bbbb" (cursor-id s)))
    (is (= #{"aaaa" "bbbb" "wwww"} (moving s)) "-s moves the descendants of the source")
    (testing "a change in the moving set can't be the destination"
      (let [[s' fx] (press s "enter")]
        (is (empty? fx))
        (is (= :pick (get-in s' [:app/mode :mode/type])))
        (is (= {:message/text st/inside-moving-set :message/level :error} (:app/message s')))))
    (testing "nor be marked as one"
      (let [[s' fx] (press s "d")]
        (is (empty? fx))
        (is (= [] (get-in s' [:app/mode :mode/destinations])))
        (is (= :error (get-in s' [:app/message :message/level])))))
    (testing "r on a change a source already moves is refused"
      (let [[s'] (press s "r")]
        (is (= ["aaaa"] (get-in s' [:app/mode :mode/sources])))
        (is (= "bbbb" (cursor-id s')))
        (is (= "already moving via aaaa" (get-in s' [:app/message :message/text])))))
    (testing "a destination marked before the source mode swallowed it blocks the rebase"
      (let [[s' fx] (press (loaded) "j" "j" "j" "r" "g" "d" "G" "s" "enter")]
        (is (= ["wwww"] (get-in s' [:app/mode :mode/destinations])))
        (is (empty? fx))
        (is (= st/inside-moving-set (get-in s' [:app/message :message/text])))))
    (testing "cycling the source mode keeps every source, redundant or not"
      (let [[s fx] (press (loaded) "r" "r" "s" "G" "enter")]
        (is (= ["rebase" "-s" "wwww" "-s" "bbbb" "-d" "mmmm"] (jj-args fx)))
        (is (nil? (:app/mode s))))
      (let [[s] (press (loaded) "r" "r" "s" "s" "s")]
        (is (= "-r" (get-in s [:app/mode :mode/source-flag])))
        (is (= ["wwww" "bbbb"] (get-in s [:app/mode :mode/sources])))))
    (testing "-b moves the branch of the source relative to the destination"
      (let [[s] (press (loaded) "r" "s" "s")]
        (is (= #{"wwww"} (moving s)) "the cursor, on bbbb, is the destination")
        (is (= #{"wwww" "bbbb" "aaaa"} (moving (first (press s "G")))) "following the cursor")
        (testing "until a destination is marked"
          (let [[s] (press s "G" "k" "d")]
            (is (= ["aaaa"] (get-in s [:app/mode :mode/destinations])))
            (is (= "mmmm" (cursor-id s)))
            (is (= #{"wwww" "bbbb"} (moving s)))))))
    (testing "-r reparents the children of the source"
      (let [[s] (press (loaded) "j" "j" "j" "r")]
        (is (= #{"aaaa"} (moving s)))
        (is (= #{"bbbb"} (:pick/reparented (st/rebase-pick s))))))))

(deftest rebase-destinations-test
  (let [[s] (press (loaded) "r" "d" "d")]
    (testing "d marks the cursor's change as a destination and steps on, like r"
      (is (= ["bbbb" "aaaa"] (get-in s [:app/mode :mode/destinations])))
      (is (= "mmmm" (cursor-id s))))
    (testing "the rebase goes onto the marked destinations, in marking order, wherever the cursor is"
      (is (= ["rebase" "-r" "wwww" "-d" "bbbb" "-d" "aaaa"] (jj-args (second (press s "enter")))))
      (is (= ["rebase" "-r" "wwww" "-A" "bbbb" "-A" "aaaa"] (jj-args (second (press s "a")))))
      (is (= ["rebase" "-r" "wwww" "-B" "bbbb" "-B" "aaaa"] (jj-args (second (press s "b"))))))
    (testing "unmarking the last destination falls back to the cursor instead of cancelling"
      (let [[s] (press (loaded) "r" "d" "k" "d")]
        (is (= :pick (get-in s [:app/mode :mode/type])))
        (is (= [] (get-in s [:app/mode :mode/destinations])))
        (is (= "aaaa" (cursor-id s)))
        (is (= ["rebase" "-r" "wwww" "-d" "aaaa"] (jj-args (second (press s "enter")))))))
    (testing "p marks the parents of the source, in parent order"
      (let [[s] (press (loaded merge-log-output) "j" "r" "p")]
        (is (= ["gggg"] (get-in s [:app/mode :mode/sources])))
        (is (= ["bbbb" "cccc"] (get-in s [:app/mode :mode/destinations])))
        (is (= "cccc" (cursor-id s)))
        (is (= :info (get-in s [:app/message :message/level])) "saying what it did")
        (testing "p again unmarks them"
          (let [[s] (press s "p")]
            (is (= :pick (get-in s [:app/mode :mode/type])))
            (is (= [] (get-in s [:app/mode :mode/destinations])))))
        (testing "d drops one of them; p then marks them all again"
          (let [[s fx] (press s "d" "enter")]
            (is (nil? (:app/mode s)))
            (is (= ["rebase" "-r" "gggg" "-d" "bbbb"] (jj-args fx))))
          (is (= ["bbbb" "cccc"] (get-in (first (press s "d" "p")) [:app/mode :mode/destinations]))))))
    (testing "? shows the rebase docs; esc closes them before it cancels the pick"
      (let [[s] (press (loaded) "r" "?")
            [s'] (press s "escape")]
        (is (str/includes? (view/render s) "each source moves with its descendants"))
        (is (= :pick (get-in s' [:app/mode :mode/type])))
        (is (not (str/includes? (view/render s') "each source moves with its descendants")))
        (is (nil? (:app/mode (first (press s' "escape")))))))))

(deftest squash-pick-test
  (testing "s makes the cursor's change the source and steps to the next change, like r"
    (let [[s fx] (press (loaded) "s")]
      (is (empty? fx))
      (is (= {:mode/type :pick :mode/action :squash :mode/sources ["wwww"] :mode/source-flag "-r"} (:app/mode s)))
      (is (= "bbbb" (cursor-id s)))))
  (testing "marks are the sources, squashed into the target in the background when one description is empty"
    (let [[s fx] (press (loaded) "j" "m" "g" "s" "enter")]
      (is (nil? (:app/mode s)))
      (is (= "wwww" (cursor-id s)))
      (is (= ["squash" "--from" "bbbb" "--into" "wwww"] (jj-args fx)))))
  (testing "chained s adds sources; the flag cycling of a rebase pick doesn't apply"
    (let [[s] (press (loaded) "s" "s" "G" "enter")]
      (is (= ["jj" "squash" "--from" "wwww | bbbb" "--into" "mmmm"] (get-in s [:app/exec :exec/argv])))))
  (testing "s on the only source cancels"
    (is (nil? (:app/mode (first (press (loaded) "s" "k" "s"))))))
  (testing "can't squash into a source"
    (let [[s fx] (press (loaded) "s" "k" "enter")]
      (is (empty? fx))
      (is (= :pick (get-in s [:app/mode :mode/type])))
      (is (= :error (get-in s [:app/message :message/level])))))
  (testing "both described: suspends so jj can open the editor"
    (let [[s fx] (press (loaded) "j" "s" "enter")]
      (is (= [{:fx/type :quit}] fx))
      (is (= ["jj" "squash" "--from" "bbbb" "--into" "aaaa"] (get-in s [:app/exec :exec/argv]))))))

(deftest abandon-confirm-test
  (let [[s fx] (press (loaded) "a")]
    (is (empty? fx))
    (is (= :confirm (get-in s [:app/mode :mode/type])))
    (is (empty? (second (press s "n"))) "n cancels")
    (is (= ["abandon" "wwww"] (jj-args (second (press s "y")))))))

(deftest describe-popup-test
  (let [[s fx] (press (loaded) "j" "d")
        _ (is (= [{:fx/type :description :fx/change-id "bbbb"}] fx))
        [s] (press s {:type :msg/description-loaded
                      :msg/change-id "bbbb"
                      :msg/result {:jj/description "B\n\nWhy B.\n"}})
        [s] (press s "x")]
    (is (= :describe (get-in s [:app/mode :mode/type])))
    (testing "enter replaces the first line, keeping the rest"
      (let [[s fx] (press s "enter")]
        (is (nil? (:app/mode s)))
        (is (= ["describe" "-r" "bbbb" "-m" "Bx\n\nWhy B."] (jj-args fx)))))
    (testing "ctrl+e hands the edited text to jj's editor"
      (let [[s fx] (press s (msg/key-press "e" :ctrl true))]
        (is (= [{:fx/type :quit}] fx))
        (is (= ["jj" "describe" "-r" "bbbb" "--editor" "-m" "Bx\n\nWhy B."] (get-in s [:app/exec :exec/argv])))))
    (testing "escape cancels"
      (let [[s fx] (press s "escape")]
        (is (nil? (:app/mode s)))
        (is (empty? fx)))))
  (testing "a jj failure is shown instead of the popup"
    (let [[s] (press (loaded) "d" {:type :msg/description-loaded :msg/change-id "wwww" :msg/result {:jj/error "boom"}})]
      (is (nil? (:app/mode s)))
      (is (= "boom" (get-in s [:app/message :message/text]))))))

(deftest files-toggle-test
  (testing "shift+tab shows the files of every change"
    (let [[s fx] (press (loaded) (msg/key-press :tab :shift true))]
      (is (:app/show-files? s))
      (is (= :all (get-in (first fx) [:fx/params :files])))))
  (testing "tab expands just the cursor's change"
    (let [[s fx] (press (loaded) (msg/key-press :tab))]
      (is (= #{"wwww"} (get-in s [:app/repo :repo/expanded])))
      (is (= "change_id(wwww)" (get-in (first fx) [:fx/params :files]))))))

(deftest diff-test
  (testing "enter on a change opens the tool with that commit"
    (let [[s fx] (press (loaded) "enter")]
      (is (= [{:fx/type :quit}] fx))
      (is (= (into (pop (pop (get-in config/defaults [:diff-tools :jj]))) ["cw"])
             (get-in s [:app/exec :exec/argv])))))
  (testing "enter on a file row limits the diff to that file"
    (let [[s] (press (loaded) "j" "j" "enter")]
      (is (= "b.clj" (peek (get-in s [:app/exec :exec/argv]))))))
  (testing "tools that need commit ids resolve them first for marks"
    (let [s (assoc (loaded) :app/diff-tool :difftool)
          [s fx] (press s "m" "m" "enter")]
      (is (nil? (:app/exec s)))
      (is (= :resolve-diff (:fx/type (first fx))))
      (is (= "heads(cw | cb)" (get-in (first fx) [:fx/target :target/to-rev]))))))

(deftest resolve-test
  (testing "a change without conflicts never suspends the TUI"
    (let [[s fx] (press (loaded) "M")]
      (is (empty? fx))
      (is (nil? (:app/exec s)))
      (is (= :error (get-in s [:app/message :message/level])))))
  (testing "a conflicted change runs jj resolve on all its conflicts"
    (let [[s fx] (press (loaded) "j" "M")]
      (is (= [{:fx/type :quit}] fx))
      (is (= ["jj" "resolve" "-r" "bbbb"] (get-in s [:app/exec :exec/argv])))))
  (testing "on a file row only that file, honoring --ignore-immutable"
    (let [[s] (press (loaded) "!" "j" "j" "M")]
      (is (= ["jj" "resolve" "-r" "bbbb" "b.clj" "--ignore-immutable"] (get-in s [:app/exec :exec/argv]))))))

(defn- help-text [s] (str/join "\n" (map #(str/replace % #"\u001b\[[0-9;]*m" "") (str/split-lines (view/render s)))))

(deftest rebase-pick-view-test
  (let [text-of #(help-text (first (apply press (loaded merge-log-output) %&)))
        row (fn [text id] (first (filter #(str/includes? % id) (str/split-lines text))))]
    (testing "-r: the source, its reparented child, and the cursor as the destination"
      (let [text (text-of "j" "r")]
        (is (str/includes? (row text "gggg") "▲") "the source replaces its node")
        (is (str/includes? (row text "wwww") "↰"))
        (is (str/ends-with? (str/trimr (row text "cccc")) "destination"))
        (is (str/includes? text "moving 1 · reparenting 1 → cursor"))
        (is (str/includes? text "REBASE   -r revs  │ enter/o onto") "the mode and keys are on the status bar")
        (is (str/includes? text "jj rebase -r gggg -d cccc"))))
    (testing "-s: the child joins the moving set; marked destinations"
      (let [text (text-of "j" "r" "s" "p")]
        (is (str/includes? (row text "wwww") "▎"))
        (is (str/includes? (row text "bbbb") "◎"))
        (is (str/includes? (row text "cccc") "◎"))
        (is (not (str/includes? (row text "cccc") "destination")) "the cursor isn't the destination anymore")
        (is (str/includes? text " -s +descendants  │ Parents mode") "a message stands in for the keys")
        (is (str/includes? text "moving 2 → 2 destinations (current parents)"))
        (is (not (str/includes? (text-of "j" "r" "s" "p" "d") "(current parents)")))
        (is (str/includes? text "jj rebase -s gggg -d bbbb -d cccc"))))
    (testing "the cursor inside the moving set is flagged"
      (is (str/includes? (row (text-of "j" "r" "s" "g") "wwww") st/inside-moving-set)))
    (testing "immutable changes in the moving set are counted, unless they're ignored"
      (is (str/includes? (text-of "G" "r" "s") "moving 5 → cursor  ⚠ 1 immutable"))
      (let [text (text-of "!" "G" "r" "s")]
        (is (not (str/includes? text "⚠")))
        (is (str/includes? text "jj rebase -s mmmm -d mmmm --ignore-immutable"))))))

(deftest squash-pick-view-test
  (let [lines (str/split-lines (help-text (first (press (loaded) "s" "s"))))
        row (fn [id] (first (filter #(str/includes? % id) lines)))]
    (testing "the sources of a squash replace their node"
      (is (str/includes? (row "wwww") "▼  wwww"))
      (is (str/includes? (row "bbbb") "▼  bbbb"))
      (is (str/includes? (row "aaaa") "○  aaaa")))))

(deftest status-hints-test
  (let [status #(last (str/split-lines (help-text %)))]
    (testing "the status bar shows the common keys"
      (is (str/includes? (status (loaded)) "r rebase"))
      (is (str/includes? (status (loaded)) "? help")))
    (testing "too narrow for all of them, it drops whole hints from the end but help"
      (let [line (status (assoc (loaded) :app/width 50))]
        (is (str/includes? line "j/k move"))
        (is (not (str/includes? line "r rebase")))
        (is (str/includes? line "? help"))
        (is (not (str/includes? line "…")))))
    (testing "a message stands in for them until the next key"
      (let [[s] (press (loaded) "r" "escape")]
        (is (str/includes? (status s) "Cancelled"))
        (is (not (str/includes? (status s) "? help")))
        (is (str/includes? (status (first (press s "j"))) "? help"))))))

(deftest help-search-test
  (let [[s] (press (loaded) "?" "/" "p" "u" "s" "h")]
    (testing "typing filters the bindings, matching group titles too"
      (is (str/includes? (help-text s) "Push change's bookmarks"))
      (is (not (str/includes? (help-text s) "Rebase"))))
    (testing "letters go to the search, not to the help keys"
      (is (= :help (get-in (first (press s "q")) [:app/mode :mode/type]))))
    (testing "enter keeps the filter; then esc clears it before closing"
      (let [[s] (press s "enter")]
        (is (str/includes? (help-text s) "Push change's bookmarks"))
        (is (= :help (get-in (first (press s "j")) [:app/mode :mode/type])) "j scrolls again")
        (let [[s] (press s "escape")]
          (is (= :help (get-in s [:app/mode :mode/type])))
          (is (str/includes? (help-text s) "Rebase"))
          (is (nil? (:app/mode (first (press s "escape"))))))))
    (testing "a query matching nothing says so"
      (is (str/includes? (help-text (first (press s "z" "z" "z"))) "no matching keys")))))

(defn- bookmark [bname remote & {:keys [tracked? synced?] :or {tracked? true synced? true}}]
  {:bookmark/name bname
   :bookmark/remote remote
   :bookmark/ref (if remote (str bname "@" remote) bname)
   :bookmark/commit "c"
   :bookmark/tracked? (boolean (and remote tracked?))
   :bookmark/synced? synced?
   :bookmark/description "d"})

(defn- branch-diff-loaded
  "The branch picker of D, opened at the cursor of `s`."
  ([s] (branch-diff-loaded s nil))
  ([s g]
   (first (press s "D" (cond-> {:type :msg/bookmarks-loaded
                                :msg/purpose :branch-diff
                                :msg/result {:jj/bookmarks [(bookmark "feat" nil) (bookmark "main" nil) (bookmark "main" "origin")]}}
                         g (assoc :msg/graph {:jj/graph g}))))))

(defn- picker-values [s & ks]
  (map :item/value (st/picker-matches (:app/mode (first (apply press s ks))))))

(deftest branch-diff-source-test
  (testing "the graph is read up to the bookmarks and the cursor"
    (is (= "bookmarks() | cw" (:fx/graph (first (second (press (loaded) "D")))))))
  (testing "the change at the cursor comes first, before the bookmarks"
    (is (= ["cw" "feat" "main" "main@origin"] (picker-values (branch-diff-loaded (loaded))))))
  (testing "the current change and the working copy are tagged next to their id"
    (let [labels #(map :item/label (st/picker-matches (:app/mode %)))]
      (is (= "wwww (current change, @)  cw  (no description set)" (first (labels (branch-diff-loaded (loaded))))))
      (let [s (branch-diff-loaded (first (press (loaded) "j")))]
        (is (= "bbbb (current change)  cb  feat  B" (first (labels s))))
        (is (= ["wwww (@)  cw  (no description set)" "bbbb (current change)  cb  feat  B"]
               (take 2 (drop 3 (labels (first (press s "enter"))))))))))
  (testing "the cursor's change diffs by its commit id"
    (is (= "fork_point(trunk() | cw)..cw"
           (some #(when (str/starts-with? % "fork_point") %)
             (get-in (first (press (branch-diff-loaded (loaded)) "enter" "enter")) [:app/exec :exec/argv])))))
  (testing "a bookmarked one goes by its bookmark, not listed twice"
    (is (= ["feat" "main" "main@origin"] (picker-values (branch-diff-loaded (first (press (loaded) "j"))))))))

(deftest branch-diff-parent-test
  (let [g (graph/build [{:node/id "cw" :node/parents ["cb"] :node/bookmarks []}
                        {:node/id "cb" :node/parents ["ca"] :node/bookmarks ["feat"]}
                        {:node/id "ca" :node/parents ["cm"] :node/bookmarks ["main"]}])
        s (branch-diff-loaded (loaded) g)
        labels #(take 3 (map :item/label (st/picker-matches (:app/mode (first (apply press s %))))))
        revset #(some (fn [arg] (when (str/starts-with? arg "fork_point") arg))
                  (get-in (first (apply press s %)) [:app/exec :exec/argv]))]
    (testing "the bookmark a change without one stacks on comes first, tagged by its name, then trunk"
      (is (= ["feat (parent)  c  d" "trunk()" "main  c  d"] (labels ["enter"]))))
    (testing "so does the parent of a picked bookmark"
      (is (= ["main (parent)  c  d" "trunk()" "main@origin  c  d"] (labels ["f" "e" "a" "t" "enter"]))))
    (testing "enter right away diffs from the fork point with the parent"
      (is (= "fork_point(feat | cw)..cw" (revset ["enter" "enter"]))))))

(deftest branch-diff-test
  (let [[s] (press (branch-diff-loaded (loaded)) "f" "e" "a" "t" "enter")
        values #(map :item/value (st/picker-matches (:app/mode (first (apply press s %)))))
        revset #(some (fn [arg] (when (str/starts-with? arg "fork_point") arg))
                  (get-in (first (apply press s %)) [:app/exec :exec/argv]))]
    (testing "picking the branch offers its base: trunk, the other bookmarks, then the loaded changes"
      (is (= ["trunk()" "main" "main@origin" "cw" "cb" "ca" "cm"] (values []))))
    (testing "without a parent, enter right away diffs from the fork point with trunk"
      (is (= "fork_point(trunk() | feat)..feat" (revset ["enter"]))))
    (testing "another bookmark can be the base"
      (is (= "fork_point(main | feat)..feat" (revset ["m" "a" "i" "n" "enter"]))))
    (testing "the query greps changes like / does: change id, commit id or description"
      (is (= ["ca"] (values ["a" "a"])))
      (is (= ["cb"] (values ["c" "b"])))
      (is (= ["ca"] (values ["l" "o" "g" "i" "n"])))
      (is (= "fork_point(ca | feat)..feat" (revset ["c" "a" "enter"]))))))

(deftest bookmark-picker-test
  (let [[s] (press (loaded) "b")
        [s] (press s {:type :msg/bookmarks-loaded
                      :msg/purpose :bookmark-set
                      :msg/result {:jj/bookmarks [(bookmark "feat" nil) (bookmark "main" "origin")]}})]
    (is (= ["feat  c  d"] (map :item/label (st/picker-matches (:app/mode s)))) "remote bookmarks can't be set")
    (testing "typing a new name offers to create it"
      (let [[s fx] (press s "n" "e" "w" "enter")]
        (is (nil? (:app/mode s)))
        (is (= ["bookmark" "create" "new" "-r" "wwww"] (jj-args fx)))))
    (testing "picking an existing one moves it"
      (let [[_ fx] (press s "f" "enter")]
        (is (= ["bookmark" "set" "feat" "-r" "wwww" "--allow-backwards"] (jj-args fx)))))))

(deftest push-bookmarks-test
  (testing "pushes the bookmarks on the change"
    (is (= ["git" "push" "-b" "feat"] (jj-args (second (press (loaded) "j" "P"))))))
  (testing "without any, offers the local bookmarks the remote lacks or has elsewhere"
    (let [[s fx] (press (loaded) "P")
          _ (is (= [{:fx/type :bookmarks :fx/purpose :push}] fx))
          [s] (press s {:type :msg/bookmarks-loaded
                        :msg/purpose :push
                        :msg/result {:jj/bookmarks [(bookmark "main" nil)
                                                    (bookmark "main" "origin")
                                                    (bookmark "ahead" nil :synced? false)
                                                    (bookmark "ahead" "origin" :synced? false)
                                                    (bookmark "new" nil)
                                                    (bookmark "gone" "origin" :tracked? false :synced? false)]}})]
      (is (= [["ahead" "out of sync"] ["new" "not on remote"]]
             (map (juxt :item/value :item/detail) (st/picker-matches (:app/mode s)))))
      (is (= ["git" "push" "-b" "new"] (jj-args (second (press s "n" "e" "w" "enter")))))))
  (testing "says so when everything is pushed"
    (let [[s] (press (loaded) "P" {:type :msg/bookmarks-loaded
                                   :msg/purpose :push
                                   :msg/result {:jj/bookmarks [(bookmark "main" nil) (bookmark "main" "origin")]}})]
      (is (nil? (:app/mode s)))
      (is (= "Every bookmark is pushed" (get-in s [:app/message :message/text]))))))

(deftest pull-test
  (testing "fetches the bookmarks on the marked changes"
    (let [[s fx] (press (loaded) "m" "m" "F")]
      (is (= #{"wwww" "bbbb"} (get-in s [:app/repo :repo/marks])))
      (is (= ["git" "fetch" "-b" "feat"] (jj-args fx)))))
  (let [[s fx] (press (loaded) "F")
        _ (is (= [{:fx/type :bookmarks :fx/purpose :pull}] fx))
        [s] (press s {:type :msg/bookmarks-loaded
                      :msg/purpose :pull
                      :msg/result {:jj/bookmarks [(bookmark "main" nil)
                                                  (bookmark "main" "origin")
                                                  (bookmark "theirs" "upstream" :tracked? false :synced? false)]}})]
    (testing "offers the remote bookmarks"
      (is (= ["main@origin  c  d" "theirs@upstream  c  d"] (map :item/label (st/picker-matches (:app/mode s))))))
    (testing "a tracked one is fetched from its remote"
      (let [[_ [fx]] (press s "m" "a" "i" "n" "enter")]
        (is (= ["git" "fetch" "--remote" "origin" "-b" "main"] (:fx/args fx)))
        (is (nil? (:fx/then fx)))))
    (testing "an untracked one is tracked after fetching, so a local bookmark follows it"
      (let [[_ [fx]] (press s "t" "h" "enter")]
        (is (= ["git" "fetch" "--remote" "upstream" "-b" "theirs"] (:fx/args fx)))
        (is (= [["bookmark" "track" "theirs@upstream"]] (:fx/then fx)))))))

(deftest repo-switch-test
  (let [[s fx] (press (loaded) "w")
        now 1000000000
        visit (fn [dir n] {:visit/dir dir :visit/count n :visit/last (- now 7200000)})]
    (is (= [{:fx/type :recent-repos :fx/exclude #{"/repo"}}] fx) "the open repo isn't offered")
    (let [[s] (press s {:type :msg/recent-repos-loaded
                        :msg/now now
                        :msg/repos [(visit "/code/app" 9) (visit "/code/api" 4) (visit "/work/boat" 1)]})
          labels #(map :item/label (st/picker-matches (:app/mode (first (apply press s %)))))]
      (testing "best first, with the visits as detail"
        (is (= ["/code/app" "/code/api" "/work/boat"] (labels [])))
        (is (= "9 visits · 2h ago" (:item/detail (first (st/picker-matches (:app/mode s)))))))
      (testing "equally good matches keep frecency order"
        (is (= ["/code/app" "/code/api"] (labels ["a" "p"]))))
      (testing "a match in the repo's own folder beats one elsewhere in its path"
        (is (= ["/work/boat" "/code/app" "/code/api"] (labels ["o"]))))
      (testing "scattered matches come last, however frequent"
        (is (= ["/work/boat" "/code/app" "/code/api"] (labels ["o" "a"])))
        (is (= ["/code/api"] (labels ["c" "d" "i"])) "matching scattered still counts"))
      (testing "picking one opens it, and its log replaces this repo's"
        (let [[s fx] (press s "a" "p" "i" "enter")]
          (is (nil? (:app/mode s)))
          (is (= [{:fx/type :open-repo :fx/dir "/code/api"}] fx))
          (let [[s fx] (press s {:type :msg/repo-opened
                                 :msg/result {:repo/dir "/code/api" :repo/base-template "t"}})]
            (is (= "/code/api" (get-in s [:app/repo :repo/dir])))
            (is (nil? (:app/busy s)))
            (is (= [:load-log] (map :fx/type fx)))))))
    (testing "without other visited repos there's nothing to pick"
      (let [[s] (press s {:type :msg/recent-repos-loaded :msg/now now :msg/repos []})]
        (is (nil? (:app/mode s)))
        (is (= "No other repos visited yet" (get-in s [:app/message :message/text])))))))

(deftest revset-error-test
  (let [[s fx] (press (loaded) "L" "x" "(" "enter")]
    (is (= "x(" (get-in s [:app/repo :repo/revset])))
    (let [[s fx] (step s {:type :msg/log-loaded :msg/gen (:fx/gen (first fx)) :msg/result {:jj/error "bad revset"}})]
      (is (nil? (get-in s [:app/repo :repo/revset])) "falls back to the last revset that worked")
      (is (= :error (get-in s [:app/message :message/level])))
      (is (nil? (get-in (first fx) [:fx/params :revset]))))))

(deftest stale-workspace-test
  (let [s (loaded)
        [s fx] (step s {:type :msg/log-loaded
                        :msg/gen (:app/log-gen s)
                        :msg/result {:jj/error (str "Error: The working copy is stale (not updated since operation 78da52a55cfb).\n"
                                                    "Hint: Run `jj workspace update-stale` to update it.")}})]
    (is (empty? fx))
    (is (= :confirm (get-in s [:app/mode :mode/type])) "offers to update it")
    (is (empty? (second (press s "n"))) "n leaves it stale")
    (let [[s fx] (press s "y")]
      (is (= ["workspace" "update-stale"] (jj-args fx)))
      (let [[_ fx] (step s {:type :msg/jj-done
                            :msg/effect (first fx)
                            :msg/result {:jj/exit 0 :jj/out "" :jj/err ""}})]
        (is (= [:load-log] (map :fx/type fx)) "the log reloads once it's updated")))))

(defn- choosing
  "The chooser for /work/lib, a git repo inside the jj repo /work, with one
   recent repo."
  []
  (let [now 1000000000]
    (checked st/State
      (app/init-state {:config (config/user->internal config/defaults)
                       :mode (app/chooser {:dir "/work/lib"
                                           :git-root "/work/lib"
                                           :parent "/work"
                                           :recent [{:visit/dir "/code/other" :visit/count 3 :visit/last (- now 7200000)}]
                                           :now now})}))))

(deftest chooser-test
  (let [s (choosing)]
    (is (= [["i" [:init "/work/lib"]] ["p" [:open "/work"]] ["1" [:open "/code/other"]]]
           (map (juxt :choice/key :choice/action) (get-in s [:app/mode :mode/choices]))))
    (is (= "3 visits · 2h ago" (get-in s [:app/mode :mode/choices 2 :choice/detail])))
    (testing "a hotkey or j + enter picks a choice"
      (is (= [{:fx/type :init-repo :fx/dir "/work/lib" :fx/colocate? true}] (second (press s "i"))))
      (is (= [{:fx/type :open-repo :fx/dir "/work"}] (second (press s "j" "enter"))))
      (is (= [{:fx/type :open-repo :fx/dir "/code/other"}] (second (press s "1")))))
    (testing "one choice at a time"
      (is (empty? (second (press s "i" "p")))))
    (testing "q quits"
      (is (= [{:fx/type :quit}] (second (press s "q")))))
    (testing "a repo that fails to open leaves the chooser up with the error"
      (let [[s] (press s "p" {:type :msg/repo-opened :msg/result {:jj/error "No jj repo at /work"}})]
        (is (= :no-repo (get-in s [:app/mode :mode/type])))
        (is (nil? (:app/busy s)))
        (is (= "No jj repo at /work" (get-in s [:app/message :message/text])))))
    (testing "an opened repo replaces the chooser and loads its log"
      (let [[s fx] (press s "p" {:type :msg/repo-opened
                                 :msg/result {:repo/dir "/work" :repo/base-template "t"}})]
        (is (nil? (:app/mode s)))
        (is (= "/work" (get-in s [:app/repo :repo/dir])))
        (is (= [:load-log] (map :fx/type fx)))
        (let [[s] (step s (loaded-msg (:fx/gen (first fx)) log-output))]
          (is (= "wwww" (cursor-id s))))))))

(deftest chooser-outside-git-test
  (let [now 1000000000
        visit (fn [dir] {:visit/dir dir :visit/count 1 :visit/last now})
        chooser (fn [nearby recent]
                  (checked st/State
                    (app/init-state {:config (config/user->internal config/defaults)
                                     :mode (app/chooser {:dir "/mq" :nearby nearby :recent recent :now now})})))
        s (chooser [(visit "/mq/dash") {:visit/dir "/mq/ui"}] (map #(visit (str "/r" %)) (range 12)))
        choices (get-in s [:app/mode :mode/choices])]
    (is (= [["i" :setup "Create a jj repo here"] ["1" :nearby "dash"] ["2" :nearby "ui"] ["3" :recent "/r0"]]
           (map (juxt :choice/key :choice/group :choice/label) (take 4 choices)))
      "repos under the start dir first, labelled relative to it")
    (is (= "not opened yet" (:choice/detail (nth choices 2))))
    (is (= 12 (count choices)) "up to nine recent repos besides the nearby ones")
    (is (= ["9" nil nil] (map :choice/key (drop 9 choices))) "hotkeys for the first nine repos")
    (testing "enter opens the first repo rather than creating one"
      (is (= [{:fx/type :open-repo :fx/dir "/mq/dash"}] (second (press s "enter")))))
    (testing "i creates a jj repo in the start dir"
      (is (= [{:fx/type :init-repo :fx/dir "/mq" :fx/colocate? false}] (second (press s "i")))))
    (testing "a repo without a hotkey is picked with j + enter"
      (is (= [{:fx/type :open-repo :fx/dir "/r8"}] (second (apply press s (concat (repeat 10 "j") ["enter"]))))))
    (testing "without repos to offer, creating one is selected"
      (is (= [{:fx/type :init-repo :fx/dir "/mq" :fx/colocate? false}] (second (press (chooser [] []) "enter")))))))

(deftest chooser-filter-test
  (let [now 1000000000
        visit (fn [dir] {:visit/dir dir :visit/count 1 :visit/last now})
        s (checked st/State
            (assoc (app/init-state {:config (config/user->internal config/defaults)
                                    :mode (app/chooser {:dir "/mq"
                                                        :nearby [(visit "/mq/dash") {:visit/dir "/mq/ui"}]
                                                        :recent (map #(visit (str "/r" %)) (range 12))
                                                        :now now})})
              :app/width 100 :app/height 30))
        values #(map :item/value (st/picker-matches (:app/mode (first (apply press s %)))))]
    (testing "a key that isn't the chooser's starts the repo picker, filtered by it"
      (let [[p] (press s "u")]
        (is (= :picker (get-in p [:app/mode :mode/type])))
        (is (= "u" (ti/value (get-in p [:app/mode :mode/input]))))
        (is (= ["/mq/ui"] (values ["u"])))
        (is (str/includes? (view/render p) "isn't in a jj repo") "the chooser stays visible behind it")))
    (testing "the picker covers recent repos past the nine with hotkeys"
      (is (= ["/r11"] (values ["r" "1" "1"]))))
    (testing "the chooser's own keys still act on it"
      (is (= [{:fx/type :init-repo :fx/dir "/mq" :fx/colocate? false}] (second (press s "i")))))
    (testing "escape returns to the chooser as it was"
      (is (= (:app/mode (first (press s "j"))) (:app/mode (first (press s "j" "u" "escape"))))))
    (testing "picking one opens it, back on the chooser should that fail"
      (let [[p fx] (press s "u" "enter")]
        (is (= [{:fx/type :open-repo :fx/dir "/mq/ui"}] fx))
        (let [[p] (press p {:type :msg/repo-opened :msg/result {:jj/error "No jj repo at /mq/ui"}})]
          (is (= :no-repo (get-in p [:app/mode :mode/type])))
          (is (= "No jj repo at /mq/ui" (get-in p [:app/message :message/text]))))))
    (testing "without repos to offer there's nothing to filter"
      (let [empty (checked st/State (app/init-state {:config (config/user->internal config/defaults)
                                                     :mode (app/chooser {:dir "/mq" :now now})}))]
        (is (= :no-repo (get-in (first (press empty "u")) [:app/mode :mode/type])))))))

(deftest fuzzy-score-test
  (is (some? (st/fuzzy-score "fl" "feature/login")))
  (is (nil? (st/fuzzy-score "lf" "feature/login")))
  (is (< (st/fuzzy-score "login" "feature/login") (st/fuzzy-score "fl" "feature/login"))
    "a substring beats scattered characters"))

(def copy-log-output
  "wwww is undescribed and has no bookmark, bbbb has two bookmarks and a
   renamed file, aaaa one bookmark."
  (str/join "\n"
    [(str "@  " (marker {:id "wwwwzzzz" :commit "cw00ffff" :short-commit "cw00" :parents ["cb00ffff"] :wc? true}) "wwww")
     (str "○  " (marker {:id "bbbbzzzz" :commit "cb00ffff" :short-commit "cb00" :parents ["ca00ffff"]
                         :description "B" :bookmarks ["feat" "wip"]})
          "bbbb")
     (file-line "│  " "renamed" "new.md" "old.md")
     (str "○  " (marker {:id "aaaazzzz" :commit "ca00ffff" :short-commit "ca00" :description "A" :bookmarks ["main"]}) "aaaa")]))

(defn- copying
  "The copy log loaded, cursor on wwww, with a clipboard command configured."
  []
  (assoc-in (loaded copy-log-output) [:app/config :config/clipboard-command] ["pbcopy"]))

(defn- copied
  "The text the effects put on the clipboard."
  [effects]
  (:fx/text (first (filter #(= :copy (:fx/type %)) effects))))

(defn- copy-success [effects]
  (:fx/success (first (filter #(= :copy (:fx/type %)) effects))))

(defn- descriptions-loaded
  "Answers the :descriptions effect `fx` with `descriptions`."
  [state fx descriptions]
  (step state {:type :msg/descriptions-loaded
               :msg/success (:fx/success fx)
               :msg/result {:jj/descriptions descriptions}}))

(deftest copy-menu-test
  (let [s (copying)]
    (testing "c opens the menu on the cursor's change; esc and q close it with nothing copied"
      (let [[s' fx] (press s "c")]
        (is (= :menu (get-in s' [:app/mode :mode/type])))
        (is (str/includes? (get-in s' [:app/mode :mode/title]) "wwww"))
        (is (empty? fx)))
      (doseq [k ["escape" "q"]]
        (let [[s' fx] (press s "c" k)]
          (is (nil? (:app/mode s')))
          (is (empty? fx)))))
    (testing "lowercase copies the short id, uppercase the full one"
      (is (= "wwww" (copied (second (press s "c" "c")))))
      (is (= "wwwwzzzz" (copied (second (press s "c" "C")))))
      (is (= "cw00" (copied (second (press s "c" "g")))))
      (is (= "cw00ffff" (copied (second (press s "c" "G"))))))
    (testing "the status bar confirms what was copied once the clipboard has it"
      (let [[s' [fx]] (press s "c" "c")
            [s'] (step s' {:type :msg/copied :msg/success (:fx/success fx) :msg/error nil})]
        (is (nil? (:app/mode s')))
        (is (= {:message/text "Copied change id wwww" :message/level :info} (:app/message s')))))
    (testing "a failing clipboard command is reported"
      (let [[s' [fx]] (press s "c" "c")
            [s'] (step s' {:type :msg/copied :msg/success (:fx/success fx) :msg/error "Clipboard command exited with 1"})]
        (is (= {:message/text "Clipboard command exited with 1" :message/level :error} (:app/message s')))))
    (testing "without a clipboard command nothing is copied and the error names the config key"
      (let [[s' fx] (press (loaded copy-log-output) "c" "c")]
        (is (empty? fx))
        (is (= :error (get-in s' [:app/message :message/level])))
        (is (str/includes? (get-in s' [:app/message :message/text]) ":clipboard-command"))))))

(deftest copy-description-test
  (let [s (copying)]
    (testing "d asks jj for the full description and copies every line of it"
      (let [[s [fx]] (press s "j" "c" "d")]
        (is (= :descriptions (:fx/type fx)))
        (is (= ["cb00ffff"] (:fx/commit-ids fx)))
        (let [[_ fx] (descriptions-loaded s fx ["B\n\nFirst body line\nSecond body line\n"])]
          (is (= "B\n\nFirst body line\nSecond body line" (copied fx)))
          (is (= "Copied description of bbbb" (copy-success fx))))))
    (testing "an undescribed change copies nothing and says so"
      (let [[s' fx] (press s "c" "d")]
        (is (empty? fx))
        (is (= {:message/text "wwww has no description" :message/level :error} (:app/message s')))))))

(deftest copy-bookmark-test
  (let [s (copying)]
    (testing "the only bookmark is copied right away"
      (let [[_ fx] (press s "j" "j" "j" "c" "b")]
        (is (= "main" (copied fx)))
        (is (= "Copied bookmark main" (copy-success fx)))))
    (testing "several bookmarks open a picker"
      (let [[s' fx] (press s "j" "c" "b")]
        (is (empty? fx))
        (is (= :picker (get-in s' [:app/mode :mode/type])))
        (is (= ["feat" "wip"] (map :item/value (get-in s' [:app/mode :mode/items]))))
        (is (= "wip" (copied (second (press s' "down" "enter")))))))
    (testing "no bookmark is an error"
      (let [[s' fx] (press s "c" "b")]
        (is (empty? fx))
        (is (= {:message/text "No bookmarks on wwww" :message/level :error} (:app/message s')))))))

(deftest copy-file-test
  (let [s (copying)
        option-keys #(set (map :option/key (get-in % [:app/mode :mode/options])))]
    (testing "on a file row f copies the file's current path"
      (let [[s'] (press s "j" "j" "c")]
        (is (contains? (option-keys s') "f"))
        (is (= "new.md" (copied (second (press s' "f")))))))
    (testing "off a file row f isn't offered"
      (let [[s'] (press s "j" "c")
            [s'' fx] (press s' "f")]
        (is (not (contains? (option-keys s') "f")))
        (is (empty? fx))
        (is (= :menu (get-in s'' [:app/mode :mode/type])))))))

(deftest copy-marks-test
  ;; aaaa is marked before bbbb, the reverse of their log order
  (let [[s] (press (copying) "G" "m" "k" "m")]
    (is (= #{"aaaazzzz" "bbbbzzzz"} (get-in s [:app/repo :repo/marks])))
    (testing "every option copies the value of each marked change, one per line in log order"
      (let [[_ fx] (press s "c" "c")]
        (is (= "bbbb\naaaa" (copied fx)))
        (is (= "Copied 2 change ids" (copy-success fx))))
      (is (= "bbbbzzzz\naaaazzzz" (copied (second (press s "c" "C")))))
      (is (= "cb00\nca00" (copied (second (press s "c" "g")))))
      (is (= "cb00ffff\nca00ffff" (copied (second (press s "c" "G"))))))
    (testing "descriptions"
      (let [[s [fx]] (press s "c" "d")
            [_ fx'] (descriptions-loaded s fx ["B\n\nBody of B\n" "A\n"])]
        (is (= ["cb00ffff" "ca00ffff"] (:fx/commit-ids fx)))
        (is (= "B\n\nBody of B\nA" (copied fx')))
        (is (= "Copied descriptions of 2 changes" (copy-success fx')))))
    (testing "bookmarks: all of them, without a picker"
      (let [[_ fx] (press s "c" "b")]
        (is (= "feat\nwip\nmain" (copied fx)))
        (is (= "Copied 3 bookmarks" (copy-success fx)))))
    (testing "copying keeps the marks"
      (is (= #{"aaaazzzz" "bbbbzzzz"} (get-in (first (press s "c" "c")) [:app/repo :repo/marks]))))))

(defn- ignore-files-loaded
  "Answers the :ignore-files effect `fx` with `files`."
  [state fx files]
  (step state {:type :msg/ignore-files-loaded
               :msg/change-id (:fx/change-id fx)
               :msg/private? (:fx/private? fx)
               :msg/result {:ignore/files files}}))

(defn- ignore-picker
  "The ignore picker `k` (i or I) opens on bbbb, offering `files`."
  [k files]
  (let [[s [fx]] (press (loaded) "j" k)]
    (first (ignore-files-loaded s fx files))))

(def ^:private down (msg/key-press :down))

(deftest ignore-picker-test
  (testing "i asks for the files of the cursor's change, whatever is marked"
    (let [[s fx] (press (loaded) "m" "i")]
      (is (= "bbbb" (cursor-id s)) "marking wwww stepped to bbbb")
      (is (= [{:fx/type :ignore-files :fx/change-id "bbbb" :fx/private? false}] fx))))
  (testing "i no longer shows the files of every change"
    (is (not (:app/show-files? (first (press (loaded) "i"))))))
  (testing "from a change row: its files in order, each followed by the directories it sits in"
    (let [s (ignore-picker "i" ["src/app/b.clj" "src/app/c.clj" "README.md" "build/x.o"])
          items (st/picker-matches (:app/mode s))]
      (is (= "Ignore in .gitignore" (get-in s [:app/mode :mode/title])))
      (is (= [["src/app/b.clj" nil] ["src/app/" "(2 files)"] ["src/" "(2 files)"] ["src/app/c.clj" nil]
              ["README.md" nil] ["build/x.o" nil] ["build/" "(1 file)"]]
             (map (juxt :item/label :item/detail) items)))))
  (testing "from a file row: that file and its directories come first"
    (let [[s [fx]] (press (loaded) "j" "j" "i")
          _ (is (= "b.clj" (get-in s [:app/repo :repo/cursor :file/path])))
          [s] (ignore-files-loaded s fx ["lib/a.clj" "b.clj"])]
      (is (= "bbbb" (:fx/change-id fx)) "the change owning the file row")
      (is (= ["b.clj" "lib/a.clj" "lib/"] (map :item/label (st/picker-matches (:app/mode s)))))))
  (testing "I is the private ignore"
    (let [[s [fx]] (press (loaded) "j" "I")
          [s] (ignore-files-loaded s fx ["b.clj"])]
      (is (:fx/private? fx))
      (is (= "Ignore privately" (get-in s [:app/mode :mode/title])))))
  (testing "a change without files has nothing to ignore"
    (let [s (ignore-picker "i" [])]
      (is (nil? (:app/mode s)))
      (is (= "No files in bbbb" (get-in s [:app/message :message/text])))))
  (testing "jj's error is shown, such as a repo without a git backend refusing I"
    (let [[s [fx]] (press (loaded) "j" "I")
          [s] (step s {:type :msg/ignore-files-loaded :msg/change-id (:fx/change-id fx) :msg/private? true
                       :msg/result {:jj/error "Private ignore needs a git-backed repo"}})]
      (is (nil? (:app/mode s)))
      (is (= {:message/text "Private ignore needs a git-backed repo" :message/level :error} (:app/message s)))))
  (testing "esc cancels"
    (let [[s fx] (press (ignore-picker "i" ["b.clj"]) "escape")]
      (is (nil? (:app/mode s)))
      (is (empty? fx)))))

(def ^:private build-request
  {:ignore/change-id "bbbb" :ignore/path "build" :ignore/dir? true :ignore/private? false})

(defn- impact-loaded [state fx impact]
  (step state {:type :msg/ignore-impact-loaded :msg/request (:fx/request fx) :msg/result impact}))

(defn- picked-build
  "[state fx] after picking build/ in the ignore picker `k` opens on bbbb."
  [k]
  (press (ignore-picker k ["build/x.o" "build/y.o" "b.clj"]) down "enter"))

(deftest ignore-confirmation-test
  (let [[s [fx]] (picked-build "i")]
    (testing "picking a path first asks what the ignore would rewrite"
      (is (nil? (:app/mode s)))
      (is (= {:fx/type :ignore-impact :fx/request build-request} fx)))
    (testing "only the change and the working copy lose files: it runs straight away"
      (let [[s fx] (impact-loaded s fx {:impact/later 0 :impact/tracked 2 :impact/unchanged 0})]
        (is (nil? (:app/mode s)))
        (is (= "Ignoring" (:app/busy s)))
        (is (= [{:fx/type :ignore :fx/request build-request :fx/ignore-immutable? false}] fx))))
    (testing "more gets rewritten: it says what and asks first"
      (let [[s fx'] (impact-loaded s fx {:impact/later 3 :impact/tracked 14 :impact/unchanged 12})]
        (is (empty? fx'))
        (is (= :confirm (get-in s [:app/mode :mode/type])))
        (is (= ["Ignore build/ from bbbb?"
                "  Also removes build/ from 3 later changes"
                "  Stops tracking 14 files under build/"]
               (get-in s [:app/mode :mode/prompt])))
        (is (empty? (second (press s "n"))) "n cancels")
        (is (= [{:fx/type :ignore :fx/request build-request :fx/ignore-immutable? false}]
               (second (press s "y"))))))
    (testing "each reason is only mentioned when it applies"
      (is (= ["Ignore build/ from bbbb?" "  Also removes build/ from 1 later change"]
             (get-in (first (impact-loaded s fx {:impact/later 1 :impact/tracked 2 :impact/unchanged 0}))
               [:app/mode :mode/prompt]))))
    (testing "jj failing to tell leaves nothing running"
      (let [[s fx] (impact-loaded s fx {:jj/error "boom"})]
        (is (empty? fx))
        (is (= "boom" (get-in s [:app/message :message/text]))))))
  (testing "a private ignore of a file, with ! on"
    (let [[s [fx]] (press (ignore-picker "I" ["notes/todo.md"]) "enter")
          request {:ignore/change-id "bbbb" :ignore/path "notes/todo.md" :ignore/dir? false :ignore/private? true}
          _ (is (= {:fx/type :ignore-impact :fx/request request} fx))
          [s] (press s "!")
          [_ fx] (impact-loaded s fx {:impact/later 0 :impact/tracked 1 :impact/unchanged 0})]
      (is (= [{:fx/type :ignore :fx/request request :fx/ignore-immutable? true}] fx)))))

(defn- ignored
  "[state fx] once the ignore of build/ from bbbb came back with `result`."
  [result]
  (let [[s [fx]] (picked-build "i")
        [s [fx]] (impact-loaded s fx {:impact/later 0 :impact/tracked 2 :impact/unchanged 0})]
    (step s {:type :msg/ignored :msg/request (:fx/request fx) :msg/result result})))

(def ^:private done
  {:ignore/base-op-id "op0" :ignore/op-id "op1" :ignore/entry "/build/" :ignore/wrote? true})

(defn- undone [reverted? out]
  {:type :msg/ignore-undone
   :msg/ignore done
   :msg/result {:jj/exit 0 :jj/out out :jj/err "" :ignore/reverted? reverted?}})

(deftest ignore-result-test
  (testing "the log reloads and the status says what was ignored from where"
    (let [[s fx] (ignored done)]
      (is (nil? (:app/busy s)))
      (is (= {:message/text "Ignored /build/ from bbbb" :message/level :info} (:app/message s)))
      (is (= [:load-log] (map :fx/type fx)))))
  (testing "the entry already existed"
    (is (= "Stopped tracking build/ from bbbb"
           (get-in (first (ignored (assoc done :ignore/wrote? false))) [:app/message :message/text]))))
  (testing "a failed ignore shows jj's error"
    (let [[s] (ignored {:jj/error "Commit 123 is immutable"})]
      (is (nil? (:app/busy s)))
      (is (= {:message/text "Commit 123 is immutable" :message/level :error} (:app/message s))))))

(deftest ignore-undo-test
  (testing "without an ignore, u is jj undo"
    (is (= ["undo"] (jj-args (second (press (loaded) "u"))))))
  (testing "u after an ignore reverts the whole ignore"
    (let [[s fx] (press (first (ignored done)) "u")]
      (is (= [{:fx/type :undo-ignore :fx/ignore done}] fx))
      (is (= "Undoing" (:app/busy s)))
      (let [[s fx] (step s (undone true ""))]
        (is (nil? (:app/busy s)))
        (is (= "Undid ignore of /build/" (get-in s [:app/message :message/text])))
        (is (= [:load-log] (map :fx/type fx)))
        (testing "and only that once"
          (is (= ["undo"] (jj-args (second (press s "u")))))))
      (testing "when the repo had moved on, it reports what jj undid instead"
        (let [[s] (step s (undone false "Undid operation: abc describe commit\n"))]
          (is (= "Undid operation: abc describe commit" (get-in s [:app/message :message/text])))
          (is (= ["undo"] (jj-args (second (press s "u")))))))))
  (testing "a failed ignore leaves nothing for u to revert"
    (is (= ["undo"] (jj-args (second (press (first (ignored {:jj/error "boom"})) "u")))))))

;; ---------------------------------------------------------------------------
;; Custom commands

(def ^:private describe-command
  {:command/key "d" :command/label "AI describe"
   :command/cmd "jj describe -r $change-id -m \"$(llm $revset $commit-id)\""
   :command/each? true :command/interactive? false :command/wait? false})

(defn- with-commands
  "The sample log loaded, cursor on wwww, with `commands` configured."
  [commands]
  (assoc-in (loaded) [:app/config :config/commands] commands))

(defn- commands-loaded []
  (with-commands {:describe describe-command
                  :browse (assoc describe-command :command/key "o" :command/label "Browse" :command/cmd ["tig" "$revset"])
                  :amend (assoc describe-command :command/key "a" :command/label "Amend")}))

(defn- runs [effects] (filterv #(= :run-command (:fx/type %)) effects))

(defn- command-done
  "Answers the run of the :run-command effect in `effects`."
  [state effects exit stderr]
  (step state {:type :msg/command-done :msg/run (:fx/run (first (runs effects))) :msg/exit exit :msg/stderr stderr}))

(deftest custom-command-menu-test
  (let [s (commands-loaded)]
    (testing "x lists the commands by key and label, ordered by name"
      (let [[s' fx] (press s "x")]
        (is (= :menu (get-in s' [:app/mode :mode/type])))
        (is (str/includes? (get-in s' [:app/mode :mode/title]) "wwww"))
        (is (= [["a" "Amend"] ["o" "Browse"] ["d" "AI describe"]]
               (map (juxt :option/key :option/label) (get-in s' [:app/mode :mode/options]))))
        (is (empty? fx))))
    (testing "esc closes it with nothing run"
      (let [[s' fx] (press s "x" "escape")]
        (is (nil? (:app/mode s')))
        (is (empty? fx))))
    (testing "a command keyed q runs instead of closing the menu"
      (let [[_ fx] (press (with-commands {:q (assoc describe-command :command/key "q")}) "x" "q")]
        (is (= 1 (count (runs fx))))))
    (testing "without commands x opens no menu and names the config key"
      (let [[s' fx] (press (loaded) "x")]
        (is (nil? (:app/mode s')))
        (is (empty? fx))
        (is (= :error (get-in s' [:app/message :message/level])))
        (is (str/includes? (get-in s' [:app/message :message/text]) ":commands"))))))

(deftest custom-command-run-test
  (let [s (commands-loaded)]
    (testing "a string template runs through sh with the cursor change's values quoted"
      (let [[s' fx] (press s "x" "d")]
        (is (nil? (:app/mode s')))
        (is (= [:run-command] (map :fx/type fx)))
        (is (= {:run/label "AI describe"
                :run/argv ["sh" "-c" "jj describe -r 'wwww' -m \"$(llm 'wwww' 'cw')\""]}
               (select-keys (:fx/run (first fx)) [:run/label :run/argv])))))
    (testing "a vector template is the argv"
      (is (= ["tig" "bbbb"] (get-in (first (runs (second (press s "j" "x" "o")))) [:fx/run :run/argv])))))
  (testing "a value can't break out of its quotes"
    (let [s (assoc-in (commands-loaded) [:app/repo :repo/log :log/entries 0 :change/commit-id] "it's")]
      (is (= ["sh" "-c" "jj describe -r 'wwww' -m \"$(llm 'wwww' 'it'\\''s')\""]
             (get-in (first (runs (second (press s "x" "d")))) [:fx/run :run/argv]))))))

(deftest custom-command-result-test
  (let [[s fx] (press (commands-loaded) "x" "d")]
    (testing "success shows the label and reloads the log"
      (let [[s' fx'] (command-done s fx 0 nil)]
        (is (= {:message/text "AI describe done" :message/level :info} (:app/message s')))
        (is (= [:load-log] (map :fx/type fx')))))
    (testing "failure shows the exit code and the stderr line, and reloads too"
      (let [[s' fx'] (command-done s fx 1 "Error: Commit cw is immutable")]
        (is (= {:message/text "AI describe exited with 1: Error: Commit cw is immutable" :message/level :error}
               (:app/message s')))
        (is (= [:load-log] (map :fx/type fx')))))
    (testing "a second command queues behind the one running, and starts once it's done"
      (let [[s' fx'] (press s "x" "a")]
        (is (empty? (runs fx')))
        (is (not= :error (get-in s' [:app/message :message/level])))
        (let [[s'' fx''] (command-done s' fx 0 nil)]
          (is (= [:load-log :run-command] (map :fx/type fx'')))
          (is (= "Amend" (get-in (first (runs fx'')) [:fx/run :run/label])))
          (is (= {:message/text "AI describe done" :message/level :info} (:app/message s''))
            "a single run reports as before")
          (is (= [:load-log] (map :fx/type (second (command-done s'' fx'' 0 nil))))))))))

(defn- marked-loaded
  "Commands configured, wwww and bbbb marked, cursor on aaaa."
  []
  (first (press (commands-loaded) "m" "m")))

(defn- run-change
  "The change the run in `effects` describes, from its rendered argv."
  [effects]
  (second (re-find #"-r '(\w+)'" (last (get-in (first (runs effects)) [:fx/run :run/argv])))))

(deftest custom-command-busy-lock-test
  (testing "a built-in operation starts while a custom command runs"
    (let [[s run-fx] (press (commands-loaded) "x" "d")
          [s' fx] (press s "e")]
      (is (= ["edit" "wwww"] (jj-args fx)))
      (testing "and the command's result doesn't end the operation"
        (is (= "Editing" (:app/busy (first (command-done s' run-fx 0 nil))))))))
  (testing "a custom command starts while a built-in operation is busy"
    (let [[s] (press (commands-loaded) "e")
          [s' fx] (press s "x" "d")]
      (is (= "Editing" (:app/busy s')))
      (is (= 1 (count (runs fx))))))
  (testing "a built-in operation starts while the queue drains, and the queue keeps going"
    (let [[s run-fx] (press (marked-loaded) "x" "d")
          [s fx] (press s "e")]
      (is (= ["edit" "aaaa"] (jj-args fx)))
      (let [[s' fx'] (command-done s run-fx 0 nil)]
        (is (= "Editing" (:app/busy s')))
        (is (= "bbbb" (run-change fx'))))))
  (testing "a custom command enqueues while both a built-in operation and a run are going"
    (let [[s run-fx] (press (commands-loaded) "x" "d")
          [s] (press s "e")
          [s fx] (press s "x" "a")]
      (is (empty? (runs fx)))
      (is (= "Amend" (get-in (first (runs (second (command-done s run-fx 0 nil)))) [:fx/run :run/label]))))))

(defn- status-text [s] (last (str/split-lines (help-text s))))

(deftest custom-command-marks-test
  (testing "the menu says it runs on the marks"
    (is (str/includes? (get-in (first (press (marked-loaded) "x")) [:app/mode :mode/title]) "2 marked")))
  (testing "one run per marked change, in log order, one in flight at a time"
    (let [[s fx] (press (marked-loaded) "x" "d")]
      (is (= [:run-command] (map :fx/type fx)))
      (is (= ["sh" "-c" "jj describe -r 'wwww' -m \"$(llm 'wwww' 'cw')\""]
             (get-in (first fx) [:fx/run :run/argv])))
      (is (empty? (get-in s [:app/repo :repo/marks])) "marks are cleared once the runs are enqueued")
      (is (str/includes? (status-text s) "AI describe 1/2…"))
      (let [[s fx] (command-done s fx 0 nil)]
        (is (= [:load-log :run-command] (map :fx/type fx)) "each result reloads and starts the next")
        (is (= ["sh" "-c" "jj describe -r 'bbbb' -m \"$(llm 'bbbb' 'cb')\""]
               (get-in (first (runs fx)) [:fx/run :run/argv])))
        (is (str/includes? (status-text s) "AI describe 2/2…"))
        (let [[s fx] (command-done s fx 0 nil)]
          (is (= [:load-log] (map :fx/type fx)))
          (is (not (str/includes? (status-text s) "AI describe 2/2")))
          (is (= {:message/text "AI describe: 2 done, 0 failed" :message/level :info} (:app/message s)))))))
  (testing "a failed run doesn't stop the rest, and counts as failed"
    (let [[s fx] (press (marked-loaded) "x" "d")
          [s fx] (command-done s fx 1 "Error: No such revision wwww")]
      (is (= "bbbb" (run-change fx)))
      (is (= :error (get-in s [:app/message :message/level])))
      (is (str/includes? (get-in s [:app/message :message/text]) "No such revision wwww"))
      (let [[s fx] (command-done s fx 0 nil)]
        (is (= [:load-log] (map :fx/type fx)))
        (is (= {:message/text "AI describe: 1 done, 1 failed" :message/level :error} (:app/message s))))))
  (testing "with :each? false, one run whose $revset is the union of the marks"
    (let [s (assoc-in (marked-loaded) [:app/config :config/commands :browse]
              (assoc describe-command :command/key "o" :command/cmd ["tig" "$revset"] :command/each? false))
          [s fx] (press s "x" "o")]
      (is (= [["tig" "wwww | bbbb"]] (map #(get-in % [:fx/run :run/argv]) (runs fx))))
      (is (empty? (get-in s [:app/repo :repo/marks])))
      (is (= [:load-log] (map :fx/type (second (command-done s fx 0 nil)))))))
  (testing "a batch started behind another runs after it, and the status bar counts it"
    (let [[s fx] (press (commands-loaded) "x" "a")
          [s] (press s "m" "m" "x" "d")]
      (is (str/includes? (status-text s) "Amend…"))
      (is (str/includes? (status-text s) "+2 queued"))
      (let [[s fx] (command-done s fx 0 nil)]
        (is (= "wwww" (run-change fx)))
        (is (str/includes? (status-text s) "AI describe 1/2…"))))))

(deftest interactive-custom-command-test
  (let [browse {:command/key "o" :command/label "Browse" :command/cmd ["tig" "$revset"]
                :command/each? true :command/interactive? true :command/wait? false}
        s (with-commands {:browse browse
                          :peek (assoc browse :command/key "p" :command/cmd "less $revset" :command/wait? true)
                          :describe describe-command})]
    (testing "suspends the TUI for one run over the cursor change, even with :each?, reloading after"
      (let [[s' fx] (press s "x" "o")]
        (is (= [{:fx/type :quit}] fx))
        (is (= {:exec/argv ["tig" "wwww"] :exec/wait? false :exec/reload? true} (:app/exec s')))
        (is (nil? (:app/run s')))))
    (testing "with marks, one run whose $revset is their union, and the marks are cleared"
      (let [[s' fx] (press s "m" "m" "x" "o")]
        (is (= [{:fx/type :quit}] fx))
        (is (= ["tig" "wwww | bbbb"] (get-in s' [:app/exec :exec/argv])))
        (is (empty? (get-in s' [:app/repo :repo/marks])))))
    (testing ":wait? asks for a key after it exits"
      (is (= {:exec/argv ["sh" "-c" "less 'wwww'"] :exec/wait? true :exec/reload? true}
             (:app/exec (first (press s "x" "p"))))))
    (testing "it starts while a background command runs"
      (let [[s'] (press s "x" "d")
            [s'' fx] (press s' "x" "o")]
        (is (= [{:fx/type :quit}] fx))
        (is (= ["tig" "wwww"] (get-in s'' [:app/exec :exec/argv])))
        (testing "and the resumed TUI waits again for the background run's result, which a suspend would lose"
          (let [[s3 fx3] (app/after-exec s'' {:exit 0})]
            (is (= #{:load-log :await-command} (set (map :fx/type fx3))))
            (is (= "AI describe" (get-in s3 [:app/run :run/label])))))))
    (testing "resuming with no background run waits for nothing"
      (let [[s'] (press s "x" "o")]
        (is (= [:load-log] (map :fx/type (second (app/after-exec s' {:exit 0})))))))))

(deftest custom-command-cancel-test
  (testing "the menu offers no cancel while nothing runs"
    (is (not-any? #(= "X" (:option/key %))
          (get-in (first (press (commands-loaded) "x")) [:app/mode :mode/options]))))
  (testing "while a run is in flight, the menu offers a cancel entry after the commands"
    (let [[s] (press (marked-loaded) "x" "d" "x")]
      (is (= [["a" "Amend"] ["o" "Browse"] ["d" "AI describe"] ["X" "Cancel AI describe (+1 queued)"]]
             (map (juxt :option/key :option/label) (get-in s [:app/mode :mode/options]))))))
  (let [[s run-fx] (press (marked-loaded) "x" "d")
        [s fx] (press s "x" "X")]
    (testing "cancelling empties the queue and kills the run in flight"
      (is (= [{:fx/type :cancel-command}] fx))
      (is (nil? (:app/run s)))
      (is (empty? (:app/queue s)))
      (is (nil? (:app/mode s)))
      (is (= {:message/text "Cancelled AI describe and 1 queued run" :message/level :info} (:app/message s)))
      (is (not (str/includes? (status-text s) "AI describe 1/2"))))
    (testing "the cancelled run's late result starts nothing and changes nothing"
      (let [[s' fx'] (command-done s run-fx 143 nil)]
        (is (empty? fx'))
        (is (= s s'))))
    (testing "a command started after the cancel runs normally"
      (let [[s fx] (press s "x" "a")]
        (is (= "Amend" (get-in (first (runs fx)) [:fx/run :run/label])))
        (testing "and the cancelled run's late result doesn't end it"
          (let [[s' fx'] (command-done s run-fx 143 nil)]
            (is (empty? fx'))
            (is (= "Amend" (get-in s' [:app/run :run/label])))
            (is (= (:app/message s) (:app/message s')))))
        (let [[s' fx'] (command-done s fx 0 nil)]
          (is (= [:load-log] (map :fx/type fx')))
          (is (= {:message/text "Amend done" :message/level :info} (:app/message s')))))))
  (testing "cancelling a batch midway drops its counts"
    (let [[s fx] (press (marked-loaded) "x" "d")
          [s] (command-done s fx 1 "boom")
          [s] (press s "x" "X")
          _ (is (nil? (:app/tally s)))
          [s fx] (press s "m" "m" "x" "d")
          [s fx] (command-done s fx 0 nil)
          [s] (command-done s fx 0 nil)]
      (is (= {:message/text "AI describe: 2 done, 0 failed" :message/level :info} (:app/message s)))))
  (testing "quitting kills the run in flight and drops the queue"
    (let [[s fx] (press (marked-loaded) "x" "d" "q")]
      (is (= #{:cancel-command :quit} (set (map :fx/type fx))))
      (is (nil? (:app/run s)))
      (is (empty? (:app/queue s)))))
  (testing "quitting with nothing running only quits"
    (is (= [{:fx/type :quit}] (second (press (commands-loaded) "q")))))
  (testing "ctrl+c quits from any mode, killing the run in flight and dropping the queue"
    (doseq [before [[] ["x"] ["d"]]]
      (let [[s fx] (apply press (marked-loaded) (concat ["x" "d"] before [(msg/key-press "c" :ctrl true)]))]
        (is (= #{:cancel-command :quit} (set (map :fx/type fx))) (str "after " before))
        (is (nil? (:app/run s)))
        (is (empty? (:app/queue s))))))
  (testing "ctrl+c quits the repo chooser"
    (is (= [{:fx/type :quit}] (second (press (choosing) (msg/key-press "c" :ctrl true)))))))
