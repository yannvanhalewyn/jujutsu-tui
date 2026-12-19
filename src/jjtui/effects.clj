(ns jjtui.effects
  "Turns the effect maps returned by jjtui.app into charm commands. This is
   the only place the running program does I/O.

   Effects dispatch on :fx/type. Their results come back as messages whose
   charm :type is a :msg/ keyword, which keeps them apart from charm's own
   messages (:key-press, :window-size …)."
  (:require
    [babashka.process :as p]
    [charm.program :as program]
    [clojure.string :as str]
    [jjtui.config :as config]
    [jjtui.history :as history]
    [jjtui.ignore :as ignore]
    [jjtui.jj :as jj]
    [jjtui.log :as log]
    [jjtui.repo :as repo]
    [jjtui.state :as st]))

;; ---------------------------------------------------------------------------
;; Schemas (malli, plain data: validated in the tests, not at runtime)

(def JjEffect
  "Runs jj in the background. Its result message carries the effect back."
  [:map
   [:fx/type [:= :jj]]
   [:fx/args [:vector :string]]
   [:fx/then {:optional true :doc "More jj commands, each run once the previous one succeeded"} [:vector [:vector :string]]]
   [:fx/success {:doc "Message on success, else jj's output"} [:maybe :string]]
   [:fx/clear-marks? [:maybe :boolean]]])

(def BookmarkPurpose [:enum :branch-diff :bookmark-set :push :pull])

(def Msg
  "The messages effects send back to jjtui.app/update-state."
  [:multi {:dispatch :type}
   [:msg/log-loaded [:map
                     [:type [:= :msg/log-loaded]]
                     [:msg/gen :int]
                     [:msg/result [:or log/Log jj/Failure]]]]
   [:msg/jj-done [:map
                  [:type [:= :msg/jj-done]]
                  [:msg/effect JjEffect]
                  [:msg/result jj/Result]]]
   [:msg/bookmarks-loaded [:map
                           [:type [:= :msg/bookmarks-loaded]]
                           [:msg/purpose BookmarkPurpose]
                           [:msg/result jj/Bookmarks]
                           [:msg/graph {:optional true} jj/Graph]]]
   [:msg/description-loaded [:map
                             [:type [:= :msg/description-loaded]]
                             [:msg/change-id :string]
                             [:msg/result jj/Description]]]
   [:msg/descriptions-loaded [:map
                              [:type [:= :msg/descriptions-loaded]]
                              [:msg/success {:doc "Of the effect, to report once copied"} :string]
                              [:msg/result jj/Descriptions]]]
   [:msg/command-done [:map
                       [:type [:= :msg/command-done]]
                       [:msg/run st/Run]
                       [:msg/exit {:doc "nil: it couldn't start"} [:maybe :int]]
                       [:msg/stderr {:doc "Its last non-blank line, or why it couldn't start"} [:maybe :string]]]]
   [:msg/copied [:map
                 [:type [:= :msg/copied]]
                 [:msg/success :string]
                 [:msg/error {:doc "Why the clipboard command failed"} [:maybe :string]]]]
   [:msg/recent-repos-loaded [:map
                              [:type [:= :msg/recent-repos-loaded]]
                              [:msg/repos {:doc "Best first"} [:vector history/Suggestion]]
                              [:msg/now {:doc "Epoch millis the repos were ranked at"} :int]]]
   [:msg/diff-resolved [:map
                        [:type [:= :msg/diff-resolved]]
                        [:msg/result [:or st/DiffTarget jj/Failure]]]]
   [:msg/repo-opened [:map
                      [:type [:= :msg/repo-opened]]
                      [:msg/result [:or repo/Opened jj/Failure]]]]
   [:msg/preview-fetch [:map
                        [:type [:= :msg/preview-fetch]]
                        [:msg/key st/PreviewKey]]]
   [:msg/preview-loaded [:map
                         [:type [:= :msg/preview-loaded]]
                         [:msg/key st/PreviewKey]
                         [:msg/lines [:vector :string]]]]
   [:msg/ignore-files-loaded [:map
                              [:type [:= :msg/ignore-files-loaded]]
                              [:msg/change-id :string]
                              [:msg/private? :boolean]
                              [:msg/result ignore/Files]]]
   [:msg/ignore-impact-loaded [:map
                               [:type [:= :msg/ignore-impact-loaded]]
                               [:msg/request ignore/Request]
                               [:msg/result ignore/Impact]]]
   [:msg/ignored [:map
                  [:type [:= :msg/ignored]]
                  [:msg/request ignore/Request]
                  [:msg/result [:or ignore/Done jj/Failure]]]]
   [:msg/ignore-undone [:map
                        [:type [:= :msg/ignore-undone]]
                        [:msg/ignore ignore/Done]
                        [:msg/result ignore/Undone]]]])

(def Effect
  [:multi {:dispatch :fx/type}
   [:quit [:map [:fx/type [:= :quit]]]]
   [:load-log [:map
               [:fx/type [:= :load-log]]
               [:fx/gen :int]
               [:fx/params {:doc "Options of jjtui.jj/load-log"}
                [:map
                 [:revset [:maybe :string]]
                 [:base-template :string]
                 [:files [:or [:= :all] :string :nil]]]]]]
   [:jj JjEffect]
   [:bookmarks [:map
                [:fx/type [:= :bookmarks]]
                [:fx/purpose BookmarkPurpose]
                [:fx/graph {:optional true :doc "Also read the graph of trunk()..these heads (a revset)"} :string]]]
   [:description [:map [:fx/type [:= :description]] [:fx/change-id :string]]]
   [:descriptions [:map
                   [:fx/type [:= :descriptions]]
                   [:fx/commit-ids {:doc "Whose full descriptions to read, in this order"} [:vector :string]]
                   [:fx/success {:doc "Message once they're copied"} :string]]]
   [:run-command {:doc "Runs a custom command in the workspace root, no stdin, stdout dropped"}
    [:map [:fx/type [:= :run-command]] [:fx/run st/Run]]]
   [:await-command {:doc "Answers again with the running custom command's result, for a restarted program"}
    [:map [:fx/type [:= :await-command]]]]
   [:cancel-command {:doc "Kills the running custom command's process, also when quitting"}
    [:map [:fx/type [:= :cancel-command]]]]
   [:copy [:map
           [:fx/type [:= :copy]]
           [:fx/text {:doc "Piped to :config/clipboard-command"} :string]
           [:fx/success :string]]]
   [:recent-repos [:map [:fx/type [:= :recent-repos]] [:fx/exclude {:doc "Dirs to leave out"} [:set :string]]]]
   [:resolve-diff [:map [:fx/type [:= :resolve-diff]] [:fx/target st/DiffTarget]]]
   [:debounce [:map [:fx/type [:= :debounce]] [:fx/ms :int] [:fx/msg Msg]]]
   [:preview [:map [:fx/type [:= :preview]] [:fx/key st/PreviewKey]]]
   [:open-repo [:map [:fx/type [:= :open-repo]] [:fx/dir :string]]]
   [:init-repo {:doc "jj git init, then open"} [:map [:fx/type [:= :init-repo]] [:fx/dir :string] [:fx/colocate? {:doc "Reuse the git repo at dir"} :boolean]]]
   [:ignore-files {:doc "Reads the files to pick the ignored path from"}
    [:map [:fx/type [:= :ignore-files]] [:fx/change-id :string] [:fx/private? :boolean]]]
   [:ignore-impact {:doc "Reads what the ignore would rewrite"} [:map [:fx/type [:= :ignore-impact]] [:fx/request ignore/Request]]]
   [:ignore [:map [:fx/type [:= :ignore]] [:fx/request ignore/Request] [:fx/ignore-immutable? :boolean]]]
   [:undo-ignore [:map [:fx/type [:= :undo-ignore]] [:fx/ignore ignore/Done]]]])

;; ---------------------------------------------------------------------------
;; Running effects

(def ^:private max-preview-lines 20000)

(defn- preview-lines [out]
  (->> (str/split-lines (str/replace out "\r" ""))
    (take max-preview-lines)
    (mapv #(str/replace % "\t" "    "))))

(defn- run-preview [dir argv width]
  (try
    (let [{:keys [out err exit]} @(p/process argv {:dir dir
                                                   :in ""
                                                   :out :string
                                                   :err :string
                                                   :extra-env {"COLUMNS" (str width)
                                                               "JJ_EDITOR" "false"}})]
      (preview-lines (if (and (zero? exit) (seq out)) out (str out err))))
    (catch Exception e
      [(str "Preview command failed: " (ex-message e))])))

(defn- resolve-diff
  "Fills :target/from-sha and :target/to-sha of a diff target from its
   :target/from-rev and :target/to-rev. Returns the target or a jj/Failure."
  [dir {:target/keys [from-rev to-rev from-commit?] :as target}]
  (let [to (jj/commit-ids dir to-rev)
        from (if from-commit?
               (let [r (jj/commit-ids dir from-rev)]
                 (if (:jj/error r) r {:jj/id (first (:jj/ids r))}))
               (jj/first-parent dir from-rev))]
    (cond
      (:jj/error to) to
      (not= 1 (count (:jj/ids to))) {:jj/error (str "The selection has " (count (:jj/ids to)) " heads; the diff tool needs exactly one")}
      (:jj/error from) from
      (str/blank? (:jj/id from)) {:jj/error "The selection starts at the root commit, which has no parent"}
      :else (assoc target :target/from-sha (:jj/id from) :target/to-sha (first (:jj/ids to))))))

(defn- copy-to-clipboard
  "Pipes `text` to the clipboard command `cmd`. Returns what went wrong, or
   nil. The command's output is dropped unread: xclip and wl-copy keep serving
   the clipboard from a background process that holds their pipes open."
  [cmd text]
  (try
    (let [exit (:exit @(p/process (config/render-command cmd {}) {:in text :out :discard :err :discard}))]
      (when-not (zero? exit)
        (str "Clipboard command (:clipboard-command) exited with " exit)))
    (catch Exception e
      (str "Clipboard command (:clipboard-command) failed: " (ex-message e)))))

(defn- run-command
  "Runs `argv` in `dir` with no stdin, dropping its stdout, and keeps its
   process in `handle` to be killed, unless that was killed already. Returns
   its exit code and last non-blank stderr line as message keys."
  [dir argv handle]
  (try
    (if-let [proc (locking handle
                    (when-not (= ::killed @handle)
                      (reset! handle (p/process argv {:dir dir :in "" :out :discard :err :string}))))]
      (let [{:keys [exit err]} @proc]
        {:msg/exit exit
         :msg/stderr (last (remove str/blank? (str/split-lines err)))})
      {:msg/exit nil :msg/stderr "cancelled"})
    (catch Exception e
      {:msg/exit nil :msg/stderr (ex-message e)})))

(defonce ^:private running
  ;; Module state, unlike the other effects: a process can't live in app state.
  ;; The custom command run in flight: :result, the promise of its result
  ;; message, and :handle, an atom of its process (::killed once cancelled).
  ;; The program it was started in stops for an interactive command and drops
  ;; that message, so the restarted one waits on the promise instead.
  (atom {:result (promise) :handle (atom nil)}))

(defn- kill-command!
  "Kills the running custom command's process with its children (a string
   template runs under sh), or keeps it from starting."
  []
  (let [handle (:handle @running)]
    (locking handle
      (let [proc @handle]
        (when (and proc (not= ::killed proc))
          (p/destroy-tree proc)))
      (reset! handle ::killed))))

(defn- deliver-result [result msg]
  (deliver result msg)
  msg)

(defn- effect->cmd [state effect]
  (let [dir (get-in state [:app/repo :repo/dir])
        log-template (get-in state [:app/config :config/log-template])]
    (case (:fx/type effect)
      :quit program/quit-cmd

      :load-log
      (program/cmd #(hash-map :type :msg/log-loaded
                      :msg/gen (:fx/gen effect)
                      :msg/result (jj/load-log dir (:fx/params effect))))

      :jj
      (program/cmd #(hash-map :type :msg/jj-done
                      :msg/effect effect
                      :msg/result (reduce (fn [res args]
                                            (if (zero? (:jj/exit res)) (jj/run dir args) (reduced res)))
                                    (jj/run dir (:fx/args effect))
                                    (:fx/then effect))))

      :bookmarks
      (program/cmd #(cond-> {:type :msg/bookmarks-loaded
                             :msg/purpose (:fx/purpose effect)
                             :msg/result (jj/bookmarks dir)}
                      (:fx/graph effect) (assoc :msg/graph (jj/graph dir (:fx/graph effect)))))

      :description
      (program/cmd #(hash-map :type :msg/description-loaded
                      :msg/change-id (:fx/change-id effect)
                      :msg/result (jj/description dir (:fx/change-id effect))))

      :descriptions
      (program/cmd #(hash-map :type :msg/descriptions-loaded
                      :msg/success (:fx/success effect)
                      :msg/result (jj/descriptions dir (:fx/commit-ids effect))))

      :copy
      (program/cmd #(hash-map :type :msg/copied
                      :msg/success (:fx/success effect)
                      :msg/error (copy-to-clipboard (get-in state [:app/config :config/clipboard-command])
                                   (:fx/text effect))))

      :run-command
      (let [result (promise)
            handle (atom nil)]
        (reset! running {:result result :handle handle})
        (program/cmd #(deliver-result result
                        (merge {:type :msg/command-done :msg/run (:fx/run effect)}
                          (run-command dir (get-in effect [:fx/run :run/argv]) handle)))))

      :await-command
      (program/cmd #(deref (:result @running)))

      ;; Right away: quitting drops every other command
      :cancel-command (do (kill-command!) nil)

      :resolve-diff
      (program/cmd #(hash-map :type :msg/diff-resolved
                      :msg/result (resolve-diff dir (:fx/target effect))))

      :recent-repos
      (program/cmd #(let [now (System/currentTimeMillis)]
                      {:type :msg/recent-repos-loaded
                       :msg/repos (history/suggestions (history/read-visits (history/default-path))
                                    now
                                    (:fx/exclude effect))
                       :msg/now now}))

      :debounce
      (program/cmd (fn [] (Thread/sleep (long (:fx/ms effect))) (:fx/msg effect)))

      :preview
      (program/cmd #(let [[argv width :as k] (:fx/key effect)]
                      {:type :msg/preview-loaded
                       :msg/key k
                       :msg/lines (run-preview dir argv width)}))

      :open-repo
      (program/cmd #(hash-map :type :msg/repo-opened
                      :msg/result (repo/open (:fx/dir effect) log-template)))

      :init-repo
      (program/cmd #(hash-map :type :msg/repo-opened
                      :msg/result (repo/init (:fx/dir effect) (:fx/colocate? effect) log-template)))

      :ignore-files
      (program/cmd #(hash-map :type :msg/ignore-files-loaded
                      :msg/change-id (:fx/change-id effect)
                      :msg/private? (:fx/private? effect)
                      :msg/result (ignore/files dir (:fx/change-id effect) (:fx/private? effect))))

      :ignore-impact
      (program/cmd #(hash-map :type :msg/ignore-impact-loaded
                      :msg/request (:fx/request effect)
                      :msg/result (ignore/impact dir (:fx/request effect))))

      :ignore
      (program/cmd #(hash-map :type :msg/ignored
                      :msg/request (:fx/request effect)
                      :msg/result (ignore/ignore! dir (:fx/request effect) (:fx/ignore-immutable? effect))))

      :undo-ignore
      (program/cmd #(hash-map :type :msg/ignore-undone
                      :msg/ignore (:fx/ignore effect)
                      :msg/result (ignore/undo! dir (:fx/ignore effect)))))))

(defn ->cmd
  "One charm command for a list of effects. Quitting wins over everything
   else, since the program is about to stop, but a custom command it cancels
   is killed first. Suspending for an interactive command quits without one."
  [state effects]
  (cond
    (empty? effects) nil
    (some #(= :quit (:fx/type %)) effects)
    (do (when (some #(= :cancel-command (:fx/type %)) effects) (kill-command!))
      program/quit-cmd)
    (= 1 (count effects)) (effect->cmd state (first effects))
    :else (apply program/batch (map #(effect->cmd state %) effects))))
