(ns jjtui.ignore
  "Runs an ignore: adds a path to an ignore file and stops tracking it from a
   change onward. docs/specs/ignore.md has the reasoning behind each command.

   Everything here does I/O. An ignore either fully happens, as one jj
   operation, or leaves the repo as it was."
  (:require
    [babashka.fs :as fs]
    [clojure.string :as str]
    [jjtui.jj :as jj]))

;; ---------------------------------------------------------------------------
;; Schemas (malli, plain data: validated in the tests, not at runtime)

(def Request
  "One ignore: a literal path, from a change onward."
  [:map
   [:ignore/change-id {:doc "The change the path leaves, with its descendants"} :string]
   [:ignore/path {:doc "Relative to the repo root, without a trailing slash"} :string]
   [:ignore/dir? :boolean]
   [:ignore/private? {:doc "The entry goes to info/exclude instead of .gitignore"} :boolean]])

(def Files [:or [:map [:ignore/files {:doc "Paths the change touches"} [:vector :string]]] jj/Failure])

(def Impact
  "What an ignore rewrites beyond its change and the working copy."
  [:or
   [:map
    [:impact/later {:doc "Other descendants touching the path"} :int]
    [:impact/tracked {:doc "Files the change tracks under the path"} :int]
    [:impact/unchanged {:doc "Those of them the change itself did not change"} :int]]
   jj/Failure])

(def Done
  "A finished ignore, and what undoing it takes."
  [:map
   [:ignore/base-op-id {:doc "The operation it started from"} :string]
   [:ignore/op-id {:doc "The one operation it made; the base when jj had nothing to do"} :string]
   [:ignore/entry :string]
   [:ignore/wrote? {:doc "False when the ignore file already held the entry"} :boolean]
   [:ignore/exclude-file {:optional true :doc "Where a private ignore wrote its entry, which jj can't undo"} :string]])

(def Undone
  "The jj/Result of undoing after an ignore."
  [:map
   [:jj/exit :int]
   [:jj/out :string]
   [:jj/err :string]
   [:ignore/reverted? {:doc "False when the repo had moved on, and jj undid whatever came last"} :boolean]])

;; ---------------------------------------------------------------------------
;; Entries

(defn entry
  "The ignore file line for the request: its literal path, anchored to the
   repo root."
  [{:ignore/keys [path dir?]}]
  (str "/"
       (-> path
         (str/replace #"[\\*?\[\]]" "\\\\$0")
         (str/replace #" $" "\\\\ "))
       (when dir? "/")))

(defn- has-entry? [content entry]
  (boolean (some #(= entry %) (str/split-lines content))))

(defn- with-entry [content entry]
  (str content (when-not (or (str/blank? content) (str/ends-with? content "\n")) "\n") entry "\n"))

(defn- remove-entry!
  "Takes the last `entry` line out of `file`."
  [file entry]
  (let [lines (str/split-lines (slurp file))
        i (.lastIndexOf ^java.util.List lines entry)]
    (when-not (neg? i)
      (spit file (str/join (map #(str % "\n") (concat (take i lines) (drop (inc i) lines))))))))

;; ---------------------------------------------------------------------------
;; jj

(defn- under
  "The fileset of `path` and everything under it, wherever jj runs."
  [path]
  (str "root:" (pr-str path)))

(defn- jj!
  "jj/run, throwing jj's error when the command fails."
  [dir args]
  (let [res (jj/run dir args)]
    (if (jj/ok? res)
      res
      (throw (ex-info (jj/error-text res) {:jj/args args})))))

(defn- lines [res]
  (vec (remove str/blank? (str/split-lines (:jj/out res)))))

(defn- query
  "The output lines of a read-only jj command, or a jj/Failure."
  [dir args]
  (let [res (jj/run dir args)]
    (if (jj/ok? res)
      (lines res)
      {:jj/error (jj/error-text res)})))

(defn- change-ids [dir revset]
  (lines (jj! dir ["log" "--no-graph" "-r" revset "-T" "change_id ++ \"\\n\""])))

(defn- head-op
  "The id of the repo's latest operation, without snapshotting first."
  [dir]
  (str/trim (:jj/out (jj! dir ["op" "log" "--no-graph" "-n" "1" "-T" "id" "--ignore-working-copy"]))))

(defn- exclude-file
  "The repo's info/exclude, shared by all its workspaces; nil without a git
   backend."
  [dir]
  (let [res (jj/run dir ["git" "root"])]
    (when (jj/ok? res)
      (str (fs/path (str/trim (:jj/out res)) "info" "exclude")))))

(def ^:private no-git-backend
  {:jj/error "Private ignore needs a git-backed repo"})

(defn files
  "The paths `change-id` touches, as the log lists them: what an ignore from
   it can pick from. A private ignore is refused here already when the repo
   has no info/exclude to hold its entry."
  [dir change-id private?]
  (if (and private? (nil? (exclude-file dir)))
    no-git-backend
    (let [res (query dir ["log" "--no-graph" "-r" change-id
                          "-T" "self.diff().files().map(|f| f.path() ++ \"\\n\").join(\"\")"])]
      (if (:jj/error res) res {:ignore/files res}))))

(defn impact
  "An Impact of the request, to decide whether it needs a confirmation."
  [dir {:ignore/keys [change-id path]}]
  (let [later (query dir ["log" "--no-graph" "-T" "change_id ++ \"\\n\""
                          "-r" (str "(" change-id ":: ~ (" change-id " | @)) & files(" (under path) ")")])
        tracked (query dir ["file" "list" "-r" change-id (under path)])
        changed (query dir ["diff" "--name-only" "-r" change-id (under path)])]
    (or (some #(when (:jj/error %) %) [later tracked changed])
        {:impact/later (count later)
         :impact/tracked (count tracked)
         :impact/unchanged (count (remove (set changed) tracked))})))

;; ---------------------------------------------------------------------------
;; One operation
;;
;; An ignore takes several jj commands, each its own operation. jj undo would
;; peel them off one at a time, leaving half an ignore, so they're folded
;; into one: abandoning the operations in between leaves the last, which
;; holds the end result, directly on the one the ignore started from.

(defn- fold-ops!
  "Makes everything since `base-op` a single operation."
  [dir base-op]
  (jj! dir ["op" "abandon" (str base-op "..@-")]))

(defn- revert!
  "Puts the repo back at `base-op`, as if the operations since never ran.

   It's undone with jj undo rather than jj op restore: a later jj undo would
   undo a restore, bringing back what was just reverted. The undone operation
   is abandoned after, so that jj redo has nothing to redo: redoing an ignore
   checks out changes without the path, deleting its files from disk."
  [dir base-op]
  ;; A temporary workspace's squash leaves this working copy stale
  (jj/run dir ["workspace" "update-stale"])
  (when (not= base-op (head-op dir))
    (fold-ops! dir base-op)
    ;; The folded operation may be one the temporary workspace made
    (jj! dir ["undo" "--allow-cross-workspace"])
    (fold-ops! dir base-op)))

;; ---------------------------------------------------------------------------
;; Ignoring

(defn- write-shared!
  "Appends `entry` to the root .gitignore of `change-id` through a temporary
   workspace, so the main working copy and its uncommitted .gitignore edits
   stay out of it. Returns whether it had to write."
  [dir change-id entry flags]
  (let [shown (jj/run dir ["file" "show" "-r" change-id "root-file:\".gitignore\""])
        content (if (jj/ok? shown) (:jj/out shown) "")]
    (if (has-entry? content entry)
      false
      (let [tmp (fs/create-temp-dir {:prefix "jjtui-ignore-"})
            workspace (str (fs/path tmp "workspace"))]
        (try
          (jj! dir ["workspace" "add" "--name" (str (fs/file-name tmp)) "-r" change-id
                    "--sparse-patterns" "empty" "--no-colocate" workspace])
          (jj! workspace ["sparse" "set" "--add" ".gitignore"])
          (spit (fs/file workspace ".gitignore") (with-entry content entry))
          (jj! workspace (into ["squash"] flags))
          ;; From inside: the squash left the main working copy stale, which
          ;; makes jj refuse commands there until update-stale
          (jj! workspace ["workspace" "forget"])
          (finally
            (fs/delete-tree tmp)))
        (jj! dir ["workspace" "update-stale"])
        true))))

(defn- write-private! [file entry]
  (let [content (if (fs/exists? file) (slurp file) "")]
    (if (has-entry? content entry)
      false
      (do (fs/create-dirs (fs/parent file))
        (spit file (with-entry content entry))
        true))))

(defn- stop-tracking!
  "Makes `path` absent from `change-id` and its descendants, keeping the
   files on disk when the working copy is one of them.

   The working copy goes first, with jj file untrack, which works because it
   has the entry by now. The others are restored from the root, descendants
   before their ancestors: a change is then only ever rebased onto a parent
   that just lost a path it had already lost itself, which never conflicts."
  [dir change-id path flags]
  (let [touching (change-ids dir (str "(" change-id ":: & files(" (under path) ")) | " change-id))
        working-copy (first (change-ids dir (str "@ & " change-id "::")))
        on-disk? (and working-copy (seq (lines (jj! dir ["file" "list" "-r" "@" (under path)]))))]
    (when on-disk?
      (jj! dir ["file" "untrack" (under path)]))
    (doseq [id touching
            :when (not (and on-disk? (= id working-copy)))]
      (jj! dir (into ["restore" "--from" "root()" "--into" id (under path)] flags)))))

(defn- rollback!
  "Reverts a failed ignore to `base-op`. Returns what to add to the error:
   nothing, unless that failed too."
  [dir base-op]
  (try
    (revert! dir base-op)
    nil
    (catch Exception e
      (str "\n\nRolling back failed too: " (ex-message e)
           "\nTo restore by hand: jj op restore " (subs base-op 0 12)))))

(defn ignore!
  "Runs the request as one ignore. Returns a Done, or a jj/Failure after
   putting the repo back as it was."
  [dir {:ignore/keys [change-id path private?] :as request} ignore-immutable?]
  (let [entry (entry request)
        flags (if ignore-immutable? ["--ignore-immutable"] [])
        exclude (when private? (exclude-file dir))]
    (if (and private? (nil? exclude))
      no-git-backend
      (try
        ;; Snapshot before recording the operation: going back to one from
        ;; before the snapshot would revert uncommitted edits on disk
        (jj! dir ["util" "snapshot"])
        (let [base-op (head-op dir)]
          (try
            (let [wrote? (if private?
                           (write-private! exclude entry)
                           (write-shared! dir change-id entry flags))]
              (try
                (stop-tracking! dir change-id path flags)
                (when (not= base-op (head-op dir))
                  (fold-ops! dir base-op))
                (cond-> {:ignore/base-op-id base-op
                         :ignore/op-id (head-op dir)
                         :ignore/entry entry
                         :ignore/wrote? wrote?}
                  (and private? wrote?) (assoc :ignore/exclude-file exclude))
                (catch Exception e
                  (when (and private? wrote?) (remove-entry! exclude entry))
                  (throw e))))
            (catch Exception e
              (throw (ex-info (str (ex-message e) (rollback! dir base-op)) {} e)))))
        (catch Exception e
          {:jj/error (ex-message e)})))))

(defn undo!
  "Undoes after the ignore `done`. While its operation is still the repo's
   latest, that reverts the whole ignore, and takes back the entry of a
   private one. Once the repo moved on, it is a plain jj undo of whatever
   came last. Returns an Undone."
  [dir {:ignore/keys [base-op-id op-id entry exclude-file]}]
  (try
    ;; Edits on disk since the ignore count as moving on
    (jj! dir ["util" "snapshot"])
    (if (= op-id (head-op dir))
      (do (revert! dir base-op-id)
        (when exclude-file (remove-entry! exclude-file entry))
        {:jj/exit 0 :jj/out "" :jj/err "" :ignore/reverted? true})
      (assoc (jj/run dir ["undo"]) :ignore/reverted? false))
    (catch Exception e
      {:jj/exit 1 :jj/out "" :jj/err (ex-message e) :ignore/reverted? false})))
