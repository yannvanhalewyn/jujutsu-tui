(ns jjtui.config-test
  (:require
    [babashka.fs :as fs]
    [clojure.string :as str]
    [clojure.test :refer [are deftest is testing]]
    [jjtui.config :as config]))

(deftest render-command-test
  (testing "vector templates: $files expands to zero or more arguments"
    (is (= ["jj" "diff" "-r" "abc" "a.clj" "b c.clj"]
           (config/render-command ["jj" "diff" "-r" "$revset" "$files"]
             {"revset" "abc" "files" ["a.clj" "b c.clj"]})))
    (is (= ["jj" "diff" "-r" "abc"]
           (config/render-command ["jj" "diff" "-r" "$revset" "$files"]
             {"revset" "abc" "files" []}))))

  (testing "vector templates substitute inside an argument without quoting"
    (is (= ["nvim" "-c" "DiffviewOpen 111..222"]
           (config/render-command ["nvim" "-c" "DiffviewOpen $from-sha..$to-sha"]
             {"from-sha" "111" "to-sha" "222"}))))

  (testing "string templates run through sh with every value shell-quoted"
    (is (= ["sh" "-c" "jj diff -r 'a | b' 'it'\\''s.md' | delta"]
           (config/render-command "jj diff -r $revset $files | delta"
             {"revset" "a | b" "files" ["it's.md"]}))))

  (testing "unknown variables are left for the shell"
    (is (= ["sh" "-c" "echo $HOME 'x'"]
           (config/render-command "echo $HOME $revset" {"revset" "x"})))))

(deftest uses-var-test
  (is (config/uses-var? ["git" "difftool" "$from-sha" "$to-sha"] "from-sha"))
  (is (not (config/uses-var? ["jj" "diff" "-r" "$revset"] "from-sha")))
  (is (not (config/uses-var? "echo $from-shax" "from-sha"))))

(deftest merge-config-test
  (let [merged (config/merge-config {:diff-tool :mine
                                     :diff-tools {:mine ["my-tool" "$revset"]}}
                 (constantly false))]
    (is (= :mine (:diff-tool merged)))
    (is (= ["my-tool" "$revset"] (get-in merged [:diff-tools :mine])))
    (is (contains? (:diff-tools merged) :jj) "built-in tools are kept"))
  (testing "presets are added only when their program is installed"
    (let [tools (:diff-tools (config/merge-config nil #{"difft"}))]
      (is (= (get-in config/presets [:difftastic :tool]) (:difftastic tools)))
      (is (not (contains? tools :delta)))))
  (testing "a user tool keeps its key over a detected preset"
    (let [mine {:cmd ["difft" "--my-flags"] :wait? true}]
      (is (= mine (get-in (config/merge-config {:diff-tools {:difftastic mine}} #{"difft"})
                    [:diff-tools :difftastic]))))))

(deftest user->internal-test
  (let [cfg (config/user->internal
              (config/merge-config {:diff-tools {:str "tool $files"
                                                 :vec ["tool" "$files"]
                                                 :map {:cmd ["tool"] :wait? true}}
                                    :show-files :yes}))]
    (testing "every diff tool form becomes a :tool/ map"
      (is (= {:tool/cmd "tool $files" :tool/wait? false} (get-in cfg [:config/diff-tools :str])))
      (is (= {:tool/cmd ["tool" "$files"] :tool/wait? false} (get-in cfg [:config/diff-tools :vec])))
      (is (= {:tool/cmd ["tool"] :tool/wait? true} (get-in cfg [:config/diff-tools :map]))))
    (testing "flags are coerced to booleans"
      (is (true? (:config/show-files? cfg)))
      (is (false? (:config/split? cfg))))))

(deftest commands-test
  (let [describe {:key "d" :label "AI describe" :cmd "jj describe -r $change-id"}]
    (testing "none by default"
      (is (= {} (:config/commands (config/user->internal (config/merge-config nil (constantly false)))))))
    (testing "an entry gets the flag defaults, under qualified keys"
      (is (= {:describe {:command/key "d"
                         :command/label "AI describe"
                         :command/cmd "jj describe -r $change-id"
                         :command/each? true
                         :command/interactive? false
                         :command/wait? false}}
             (:config/commands (config/user->internal (config/merge-config {:commands {:describe describe}}
                                                        (constantly false)))))))
    (testing "flags given are kept"
      (is (= {:command/each? false :command/interactive? true :command/wait? true}
             (-> (config/merge-config {:commands {:browse {:key "o" :label "lazygit" :cmd ["lazygit"]
                                                           :each? false :interactive? true :wait? true}}}
                   (constantly false))
               config/user->internal
               (get-in [:config/commands :browse])
               (select-keys [:command/each? :command/interactive? :command/wait?])))))
    (testing "a user entry deep-merges over an existing one, keeping the others"
      (with-redefs [config/defaults (assoc config/defaults :commands {:describe describe
                                                                      :show {:key "s" :label "Show" :cmd ["jj" "show"]}})]
        (is (= {:describe (assoc describe :label "Describe" :each? false)
                :show {:key "s" :label "Show" :cmd ["jj" "show"]}
                :browse {:key "o" :label "lazygit" :cmd "lazygit"}}
               (:commands (config/merge-config {:commands {:describe {:label "Describe" :each? false}
                                                           :browse {:key "o" :label "lazygit" :cmd "lazygit"}}}
                            (constantly false)))))))))

(deftest clipboard-command-test
  (testing "the first installed of pbcopy, wl-copy and xclip"
    (is (= ["pbcopy"] (:clipboard-command (config/merge-config nil #{"pbcopy" "xclip"}))))
    (is (= ["wl-copy"] (:clipboard-command (config/merge-config nil #{"wl-copy" "xclip"}))))
    (is (= ["xclip" "-selection" "clipboard"] (:clipboard-command (config/merge-config nil #{"xclip"})))))
  (testing "none when none is installed"
    (is (nil? (:clipboard-command (config/merge-config nil (constantly false))))))
  (testing "nil in the config, as the documented default reads, still detects"
    (is (= ["pbcopy"] (:clipboard-command (config/merge-config {:clipboard-command nil} #{"pbcopy"})))))
  (testing "the user's command wins over an installed one, as a string or an argv vector"
    (doseq [cmd ["tmux load-buffer -" ["tmux" "load-buffer" "-"]]]
      (is (= cmd (:config/clipboard-command
                   (config/user->internal (config/merge-config {:clipboard-command cmd} #{"pbcopy"}))))))))

(deftest command-errors-test
  (let [ok {:key "d" :label "AI describe" :cmd "jj describe -r $change-id"}]
    (testing "a valid :commands map has no errors"
      (is (empty? (config/command-errors {:describe ok :browse (assoc ok :key "o")}))))
    (testing "commands sharing a key are named together"
      (is (= [":commands :a and :b share key \"d\""]
             (config/command-errors {:b ok :a ok}))))
    (testing "an entry missing a field names the entry and the fields"
      (is (= [":commands :x is missing :key"] (config/command-errors {:x (dissoc ok :key)})))
      (is (= [":commands :x is missing :label"] (config/command-errors {:x (dissoc ok :label)})))
      (is (= [":commands :x is missing :cmd"] (config/command-errors {:x (dissoc ok :cmd)})))
      (is (= [":commands :x is missing :key, :label and :cmd"] (config/command-errors {:x {}}))))
    (testing "an entry that isn't a map"
      (is (= [":commands :x should be a map"] (config/command-errors {:x "jj describe"}))))
    (testing "an entry named by something else than a keyword"
      (is (= [":commands \"x\" should be a keyword"] (config/command-errors {"x" ok}))))
    (testing "a misspelled field is reported, not ignored"
      (is (= [":commands :x :interactive is not a field"]
             (config/command-errors {:x (assoc ok :interactive true)}))))
    (testing "a field of the wrong type names the entry and the field"
      (are [field value expected] (= [(str ":commands :x " field " should be " expected)]
                                     (config/command-errors {:x (assoc ok field value)}))
        :key :d "a non-blank string"
        :key " " "a non-blank string"
        :label 3 "a string"
        :cmd 42 "a string or a vector of strings"
        :cmd ["jj" 1] "a string or a vector of strings"
        :each? "no" "a boolean"
        :interactive? nil "a boolean"
        :wait? 1 "a boolean"))
    (testing "flags may be left out, and given as booleans"
      (is (empty? (config/command-errors {:x (assoc ok :each? false :interactive? true :wait? false)}))))
    (testing "the menu's own escape key can't be taken"
      (is (= [":commands :x uses key \"escape\", which closes the menu"]
             (config/command-errors {:x (assoc ok :key "escape")}))))
    (testing "the menu's own cancel key can't be taken"
      (is (= [":commands :x uses key \"X\", which cancels the runs"]
             (config/command-errors {:x (assoc ok :key "X")}))))))

(deftest load-config-commands-test
  (let [f (str (fs/create-temp-file {:suffix ".edn"}))
        load (fn [user] (spit f (pr-str user)) (config/load-config f))]
    (try
      (testing "bad commands are a config error and the defaults apply"
        (let [{:keys [config error]} (load {:split true
                                            :commands {:a {:key "d" :label "A" :cmd "a"}
                                                       :b {:key "d" :label "B" :cmd "b"}
                                                       :c {:key "c"}}})]
          (is (str/includes? error ":commands :a and :b share key \"d\""))
          (is (str/includes? error ":commands :c is missing :label and :cmd"))
          (is (= {} (:config/commands config)))
          (is (false? (:config/split? config)))))
      (testing "valid commands load without error"
        (let [{:keys [config error]} (load {:commands {:a {:key "d" :label "A" :cmd "a"}}})]
          (is (nil? error))
          (is (= #{:a} (set (keys (:config/commands config)))))))
      (finally (fs/delete f)))))
