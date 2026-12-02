(ns jjtui.ignore-test
  "Runs ignores against a real jj repo: X adds build/ and notes/, `mid` edits
   build/x.o, and the working copy edits it again."
  (:require
    [babashka.fs :as fs]
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing]]
    [jjtui.ignore :as ignore]
    [jjtui.jj :as jj]
    [jjtui.repo-seed :as seed]))

(defn- lines [s] (vec (remove str/blank? (str/split-lines s))))

(defn- change-id [dir description]
  (str/trim (seed/jj dir "log" "--no-graph" "-r" (str "description(exact:" (pr-str (str description "\n")) ")")
              "-T" "change_id")))

(defn- tracked [dir rev]
  (set (lines (seed/jj dir "file" "list" "-r" rev))))

(defn- gitignore [dir rev]
  (seed/jj dir "file" "show" "-r" rev ".gitignore"))

(defn- commits
  "Every visible commit: equal before and after means nothing was rewritten."
  [dir]
  (set (lines (seed/jj dir "log" "--no-graph" "-r" "all()" "-T" "commit_id ++ \"\\n\""))))

(defn- exclude-file [dir] (fs/file dir ".git" "info" "exclude"))

(defn- op-count [dir]
  (count (lines (seed/jj dir "op" "log" "--no-graph" "-T" "id ++ \"\\n\""))))

(defn- description
  "Of the working copy. repo! describes it last, so a jj undo that goes on
   past an ignore empties it."
  [dir]
  (seed/jj dir "log" "--no-graph" "-r" "@" "-T" "description"))

(defn- outcome [done]
  (dissoc done :ignore/op-id :ignore/base-op-id))

(defn- repo!
  "The repo in `tmp`, and the change id of X."
  [tmp]
  (let [dir (seed/init! (str (fs/path (fs/canonicalize tmp) "repo")))]
    (seed/amend! dir {:message "X" :files {"a.txt" "a\n"
                                           "build/x.o" "1\n"
                                           "build/y.o" "2\n"
                                           "notes/todo.md" "todo\n"}})
    (seed/change! dir {:message "mid" :files {"build/x.o" "1\n3\n" "b.txt" "b\n"}})
    (seed/change! dir {:files {"build/x.o" "1\n3\n4\n" "wip.txt" "wip\n"}})
    (seed/jj dir "describe" "-m" "wip")
    [dir (change-id dir "X")]))

(defn- request [x path dir? private?]
  {:ignore/change-id x :ignore/path path :ignore/dir? dir? :ignore/private? private?})

(deftest files-and-impact-test
  (fs/with-temp-dir [tmp {}]
    (let [[dir x] (repo! tmp)
          mid (change-id dir "mid")]
      (is (= {:ignore/files [".gitignore" "a.txt" "build/x.o" "build/y.o" "notes/todo.md"]}
             (ignore/files dir x false)))
      (testing "the working copy is not a later change, and X changed everything under build/"
        (is (= {:impact/later 1 :impact/tracked 2 :impact/unchanged 0}
               (ignore/impact dir (request x "build" true false)))))
      (testing "mid tracks a file under build/ it did not change"
        (is (= {:impact/later 0 :impact/tracked 2 :impact/unchanged 1}
               (ignore/impact dir (request mid "build" true false)))))
      (is (:jj/error (ignore/files dir "nope((" false))))))

(deftest shared-ignore-test
  (fs/with-temp-dir [tmp {}]
    (let [[dir x] (repo! tmp)
          before (commits dir)
          ops (op-count dir)
          res (ignore/ignore! dir (request x "build" true false) false)]
      (is (= {:ignore/entry "/build/" :ignore/wrote? true} (outcome res)))
      (testing "all of it is one operation"
        (is (= (inc ops) (op-count dir))))
      (testing "the entry is part of X, after what .gitignore already held"
        (is (= (str seed/gitignore "/build/\n") (gitignore dir x))))
      (testing "X and every descendant stop tracking the path, without conflicts"
        (is (= #{".gitignore" "a.txt" "notes/todo.md"} (tracked dir x)))
        (is (= #{".gitignore" "a.txt" "notes/todo.md" "b.txt"} (tracked dir (change-id dir "mid"))))
        (is (= #{".gitignore" "a.txt" "notes/todo.md" "b.txt" "wip.txt"} (tracked dir "@")))
        (is (empty? (lines (seed/jj dir "log" "--no-graph" "-r" "conflicts()" "-T" "change_id ++ \"\\n\"")))))
      (testing "the files stay on disk, with the working copy's edits"
        (is (= "1\n3\n4\n" (slurp (fs/file dir "build" "x.o"))))
        (is (= "2\n" (slurp (fs/file dir "build" "y.o")))))
      (testing "the temporary workspace is gone"
        (is (= 1 (count (lines (seed/jj dir "workspace" "list"))))))
      (testing "an ignore whose entry is already there only stops tracking"
        (is (= {:ignore/entry "/build/" :ignore/wrote? false}
               (outcome (ignore/ignore! dir (request x "build" true false) false))))
        (is (= (str seed/gitignore "/build/\n") (gitignore dir x))))
      (testing "undo brings back the tracked files and the .gitignore of every change"
        (is (= {:jj/exit 0 :ignore/reverted? true}
               (select-keys (ignore/undo! dir res) [:jj/exit :ignore/reverted?])))
        (is (= before (commits dir)))
        (is (= seed/gitignore (gitignore dir x)))
        (is (= "1\n3\n4\n" (slurp (fs/file dir "build" "x.o")))))
      (testing "jj redo has nothing to bring back: redoing an ignore would delete the files"
        (jj/run dir ["redo"])
        (is (= before (commits dir)))
        (is (= "2\n" (slurp (fs/file dir "build" "y.o")))))
      (testing "the next jj undo goes on with what came before the ignore"
        (seed/jj dir "undo")
        (is (= "" (description dir)))
        (is (= seed/gitignore (gitignore dir x)))))))

(deftest undo-after-moving-on-test
  (fs/with-temp-dir [tmp {}]
    (let [[dir x] (repo! tmp)
          res (ignore/ignore! dir (request x "build" true false) false)]
      (seed/jj dir "describe" "-m" "later")
      (testing "once something else happened, undo is jj undo of that"
        (is (= {:jj/exit 0 :ignore/reverted? false}
               (select-keys (ignore/undo! dir res) [:jj/exit :ignore/reverted?])))
        (is (= "wip\n" (description dir)))
        (is (= #{".gitignore" "a.txt" "notes/todo.md"} (tracked dir x)) "the ignore stands")))))

(deftest private-ignore-test
  (fs/with-temp-dir [tmp {}]
    (let [[dir x] (repo! tmp)
          before (commits dir)
          exclude (exclude-file dir)
          res (ignore/ignore! dir (request x "notes/todo.md" false true) false)]
      (is (= {:ignore/entry "/notes/todo.md" :ignore/wrote? true :ignore/exclude-file (str exclude)}
             (outcome res)))
      (testing "the entry lives in info/exclude, not in history"
        (is (= ["/notes/todo.md"] (filter #(= "/notes/todo.md" %) (lines (slurp exclude)))))
        (is (= seed/gitignore (gitignore dir x))))
      (testing "the file leaves X and its descendants and stays on disk"
        (is (not (contains? (tracked dir x) "notes/todo.md")))
        (is (not (contains? (tracked dir "@") "notes/todo.md")))
        (is (= "todo\n" (slurp (fs/file dir "notes" "todo.md")))))
      (testing "undo also removes the entry, which jj does not know about"
        (is (:ignore/reverted? (ignore/undo! dir res)))
        (is (= before (commits dir)))
        (is (not (str/includes? (slurp exclude) "/notes/todo.md"))))
      (testing "an entry that was already there is neither written twice nor removed by undo"
        (spit exclude "/a.txt\n" :append true)
        (let [res (ignore/ignore! dir (request x "a.txt" false true) false)]
          (is (= {:ignore/entry "/a.txt" :ignore/wrote? false} (outcome res)))
          (is (not (contains? (tracked dir "@") "a.txt")))
          (ignore/undo! dir res)
          (is (contains? (tracked dir "@") "a.txt"))
          (is (= ["/a.txt"] (filter #(= "/a.txt" %) (lines (slurp exclude))))))))))

(deftest working-copy-elsewhere-test
  (fs/with-temp-dir [tmp {}]
    (let [[dir x] (repo! tmp)]
      (seed/change! dir {:on "root()" :message "side" :files {"build/x.o" "side\n"}})
      (let [side (commits dir)
            at (str/trim (seed/jj dir "log" "--no-graph" "-r" "@" "-T" "commit_id"))]
        (is (not (:jj/error (ignore/ignore! dir (request x "build" true false) false))))
        (testing "X and its descendants lose the path"
          (is (= #{".gitignore" "a.txt" "notes/todo.md" "b.txt"} (tracked dir (change-id dir "mid")))))
        (testing "a working copy outside X's line is left alone, though it tracks the same path"
          (is (contains? side at))
          (is (= at (str/trim (seed/jj dir "log" "--no-graph" "-r" "@" "-T" "commit_id"))))
          (is (= #{"build/x.o"} (tracked dir "@")))
          (is (= "side\n" (slurp (fs/file dir "build" "x.o")))))))))

(deftest failure-test
  (fs/with-temp-dir [tmp {}]
    (let [[dir x] (repo! tmp)
          exclude (exclude-file dir)]
      (seed/jj dir "config" "set" "--repo" "revset-aliases.\"immutable_heads()\"" x)
      (let [before (commits dir)]
        (testing "a shared ignore from an immutable change does not happen at all"
          (let [res (ignore/ignore! dir (request x "build" true false) false)]
            (is (str/includes? (:jj/error res) "immutable"))
            (is (= before (commits dir)))
            (is (= 1 (count (lines (seed/jj dir "workspace" "list")))))
            (is (= "1\n3\n4\n" (slurp (fs/file dir "build" "x.o"))))))
        (testing "a private one that fails halfway takes its entry back"
          (let [res (ignore/ignore! dir (request x "build" true true) false)]
            (is (str/includes? (:jj/error res) "immutable"))
            (is (= before (commits dir)))
            (is (not (str/includes? (slurp exclude) "/build/")))
            (is (contains? (tracked dir "@") "build/y.o"))))
        (testing "--ignore-immutable lets it through"
          (is (= "/build/" (:ignore/entry (ignore/ignore! dir (request x "build" true false) true))))
          (is (= #{".gitignore" "a.txt" "notes/todo.md"} (tracked dir x))))))))

(deftest failed-ignore-undo-test
  (fs/with-temp-dir [tmp {}]
    (let [[dir x] (repo! tmp)]
      (seed/jj dir "config" "set" "--repo" "revset-aliases.\"immutable_heads()\"" x)
      (is (:jj/error (ignore/ignore! dir (request x "build" true false) false)))
      (testing "jj undo after a failed ignore undoes what came before it, not the rollback"
        (seed/jj dir "undo")
        (is (= "" (description dir)))
        (is (= seed/gitignore (gitignore dir x)))
        (is (contains? (tracked dir x) "build/x.o"))
        (is (= 1 (count (lines (seed/jj dir "workspace" "list")))))))))

(deftest entry-test
  (is (= "/notes/todo.md" (ignore/entry (request "x" "notes/todo.md" false false))))
  (is (= "/build/" (ignore/entry (request "x" "build" true false))))
  (testing "characters gitignore reads as a pattern are escaped: the entry is a literal path"
    (is (= "/a\\*b/\\[x\\]\\?.txt" (ignore/entry (request "x" "a*b/[x]?.txt" false false))))))
