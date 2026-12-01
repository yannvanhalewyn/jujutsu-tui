(ns jjtui.jj-test
  "Runs the templates against a real jj, so a jj release that changes the
   template language fails here rather than in the TUI."
  (:require
    [babashka.fs :as fs]
    [clojure.string :as str]
    [clojure.test :refer [deftest is testing]]
    [jjtui.graph :as graph]
    [jjtui.jj :as jj]
    [jjtui.log :as log]
    [jjtui.seed :as seed]
    [malli.core :as m]
    [malli.error :as me]))

(defn- explain [schema x] (some-> (m/explain schema x) me/humanize))

(deftest real-repo-test
  (fs/with-temp-dir [tmp {}]
    (let [dir (seed/create! :basic (str (fs/path tmp "repo")))
          base (jj/base-template dir)]
      (testing "log entries carry the hidden fields"
        (let [{:log/keys [entries rows] :as res} (jj/load-log dir {:base-template base :revset "::@ | feature/docs"})]
          (is (nil? (explain log/Log res)))
          (is (= ["" "feat: remember me (WIP)" "feat: validate login input" "feat: add login form"
                  "docs: document the greeting" "chore: initial commit" ""]
                 (map :change/description entries)))
          (is (:change/working-copy? (first entries)))
          (is (= ["feature/login"] (:change/bookmarks (nth entries 2))))
          (is (:change/immutable? (nth entries 5)) "main is pushed, so immutable")
          (is (every? #(and (<= 8 (count (:change/short-commit-id %)))
                            (str/starts-with? (:change/commit-id %) (:change/short-commit-id %)))
                entries)
            "the short commit id is a prefix of at least 8 characters")
          (is (not-any? :row/file rows))))

      (testing "full descriptions come back in the order asked, every line intact"
        (jj/run dir ["describe" "-r" "@" "-m" "wip: subject\n\nBody line one\nBody line two"])
        (let [ids (:jj/ids (jj/commit-ids dir "@ | @-"))
              res (jj/descriptions dir (vec (reverse ids)))]
          (is (nil? (explain jj/Descriptions res)))
          (is (= ["feat: remember me (WIP)\n" "wip: subject\n\nBody line one\nBody line two\n"]
                 (:jj/descriptions res)))))

      (testing "file lines for expanded changes only"
        (let [{:log/keys [entries rows]} (jj/load-log dir {:base-template base :files "description(substring:\"validate\")"})
              files (filter :row/file rows)]
          (is (= #{"feat: validate login input"} (set (map #(:change/description (get entries (:row/entry %))) files))))
          (is (= [{:file/status "M" :file/path "README.md" :file/source nil}
                  {:file/status "M" :file/path "src/login.clj" :file/source nil}]
                 (map :row/file files)))))

      (testing "bad revsets report jj's error"
        (let [res (jj/load-log dir {:base-template base :revset "nope(("})]
          (is (nil? (explain jj/Failure res)))
          (is (:jj/error res))))

      (testing "bookmarks, local and remote, without @git"
        (let [res (jj/bookmarks dir)]
          (is (nil? (explain jj/Bookmarks res)))
          (is (= {"main" [false true] "main@origin" [true true] "feature/login" [false true] "feature/docs" [false true]}
                 (into {} (map (juxt :bookmark/ref (juxt :bookmark/tracked? :bookmark/synced?))) (:jj/bookmarks res))))
          (jj/run dir ["bookmark" "set" "main" "-r" "feature/login"])
          (is (= [false false] ((juxt :bookmark/tracked? :bookmark/synced?)
                                (first (filter #(= "main" (:bookmark/ref %)) (:jj/bookmarks (jj/bookmarks dir))))))
            "a local bookmark moved since the push is out of sync"))))))

(deftest graph-test
  (fs/with-temp-dir [tmp {}]
    (let [dir (seed/create! :megamerge (str (fs/path tmp "repo")))
          res (jj/graph dir "bookmarks() | @")
          g (:jj/graph res)
          at (first (:jj/ids (jj/commit-ids dir "@")))]
      (is (nil? (explain jj/Graph res)))
      (testing "trunk and below are left out"
        (is (nil? (graph/bookmark-node g "main"))))
      (testing "a megamerge stacks on the branches it merges, the dev changes have none"
        (is (= ["feature/tags" "docs/usage"] (graph/parent-bookmarks g at))))
      (testing "a stacked branch on the one below it"
        (is (= ["refactor/store"] (graph/parent-bookmarks g (:node/id (graph/bookmark-node g "feature/tags")))))))))
