(ns cljgen.update-test
  (:require
    [babashka.fs :as fs]
    [cljgen.source :as source]
    [cljgen.test-util :as u]
    [clojure.string :as string]
    [clojure.test :as t]))


(def ^:private logo-v1 (byte-array (map unchecked-byte [0x89 0x50 0x4e 0x47 0 1])))
(def ^:private logo-v2 (byte-array (map unchecked-byte [0x89 0x50 0x4e 0x47 0 2])))


(def ^:private v1-files
  {".cljgen.yml" "args:\n  - name\n"
   "README.md" "# {{ name }}\n\nintro\n\n## Usage\n\nusage text\n"
   "Makefile" "all:\n\techo {{ name }}\n"
   "conflict.txt" "value = 1\n"
   "obsolete.txt" "remove me\n"
   "obsolete-edited.txt" "remove me too\n"
   "src/{{ name }}.txt" "hello {{ name }}\n"
   "logo.png" logo-v1})


(def ^:private v2-files
  {".cljgen.yml" "args:\n  - name\n  - name: license\n    default: MIT\n"
   "README.md" "# {{ name }}\n\nintro\n\n## Usage\n\nusage text\n\n## License\n\n{{ license }}\n"
   "Makefile" "all:\n\techo {{ name }}\n\ncheck:\n\ttrue\n"
   "conflict.txt" "value = 2\n"
   "obsolete.txt" nil
   "obsolete-edited.txt" nil
   "src/{{ name }}.txt" "hello {{ name }}\nbye\n"
   "new.txt" "new {{ name }}\n"
   "logo.png" logo-v2})


(t/deftest update-test
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "template-repo")
            tdir (fs/path repo "templates" "proj")
            project (fs/path dir "project")
            cache (fs/path dir "cache")
            url (str "file://" (fs/real-path (doto repo fs/create-dirs)))
            update (fn [& args] (apply u/cli cache "update" "-C" (str project) args))
            status #(u/git! project "status" "--porcelain")]
        (u/init-repo! repo)
        (u/write! tdir v1-files)
        (let [v1 (u/commit! repo "v1")
              _ (u/write! tdir v2-files)
              v2 (u/commit! repo "v2")]
          (t/testing "generate from v1"
            (let [r (u/cli cache "gen" "--repo" url "--rev" v1 "--template" "proj" "-C" (str project)
                           "{:name \"demo\"}")]
              (t/is (= 0 (:exit r)) (pr-str r))
              (t/is (= "value = 1\n" (u/slurp-in project "conflict.txt")))))
          (u/init-repo! project)
          (u/commit! project "generate")

          (u/write! project {"README.md" "# demo\n\nintro\nLocal note.\n\n## Usage\n\nusage text\n"
                             "conflict.txt" "value = 3\n"
                             "obsolete-edited.txt" "remove me too\nlocal\n"})
          (u/commit! project "local edits")

          (t/testing "a dirty worktree is refused"
            (spit (fs/file project "Makefile") "dirty\n")
            (let [{:keys [exit err]} (update)]
              (t/is (= 1 exit))
              (t/is (re-find #"uncommitted changes" err))
              (t/is (= "dirty\n" (u/slurp-in project "Makefile"))))
            (u/git! project "checkout" "--" "."))

          (t/testing "--dry-run reports the conflict and changes nothing"
            (let [{:keys [exit out]} (update "--dry-run")]
              (t/is (= 1 exit))
              (t/is (string/includes? out "conflict conflict.txt"))
              (t/is (= "" (status)))))

          (t/testing "update merges v2 into the local edits"
            (let [{:keys [exit out err]} (update)]
              (t/is (= 1 exit) "a conflict exits non-zero")
              (t/is (string/includes? err "1 file(s) with conflicts"))
              (t/is (string/includes? err "conflict.txt"))
              (t/testing "template changes and local edits are both kept"
                (t/is (= "# demo\n\nintro\nLocal note.\n\n## Usage\n\nusage text\n\n## License\n\nMIT\n"
                         (u/slurp-in project "README.md")))
                (t/is (= "all:\n\techo demo\n\ncheck:\n\ttrue\n" (u/slurp-in project "Makefile")))
                (t/is (= "hello demo\nbye\n" (u/slurp-in project "src/demo.txt")))
                (t/is (= "new demo\n" (u/slurp-in project "new.txt")))
                (t/is (= (seq logo-v2) (seq (fs/read-all-bytes (fs/path project "logo.png"))))))
              (t/testing "a conflicting edit gets standard conflict markers (diff3 style if git is configured so)"
                (t/is (re-matches #"(?s)<<<<<<< local\nvalue = 3\n(\|\|\|\|\|\|\| base [0-9a-f]+\nvalue = 1\n)?=======\nvalue = 2\n>>>>>>> template [0-9a-f]+\n"
                                  (u/slurp-in project "conflict.txt"))))
              (t/testing "a file deleted by the template is removed only when unchanged"
                (t/is (not (fs/exists? (fs/path project "obsolete.txt"))))
                (t/is (= "remove me too\nlocal\n" (u/slurp-in project "obsolete-edited.txt")))
                (t/is (string/includes? out "keep obsolete-edited.txt")))
              (t/testing "the answers file records v2 and the new default"
                (let [answers (u/answers cache project "proj")]
                  (t/is (= v2 (:revision answers)))
                  (t/is (= {:name "demo" :license "MIT"} (:answers answers)))))))

          (t/testing "after resolving and committing, a second update is a no-op"
            (spit (fs/file project "conflict.txt") "value = 3\n")
            (u/commit! project "update to v2")
            (let [{:keys [exit out]} (update)]
              (t/is (= 0 exit))
              (t/is (= "" out))
              (t/is (= "" (status)))))

          (t/testing "a parameter change moves files and keeps local edits"
            (let [{:keys [exit out]} (update "{:name \"renamed\"}")]
              (t/is (= 0 exit))
              (t/is (string/includes? out "move src/renamed.txt (from src/demo.txt)"))
              (t/is (= "hello renamed\nbye\n" (u/slurp-in project "src/renamed.txt")))
              (t/is (not (fs/exists? (fs/path project "src/demo.txt"))))
              (t/is (= "# renamed\n\nintro\nLocal note.\n\n## Usage\n\nusage text\n\n## License\n\nMIT\n"
                       (u/slurp-in project "README.md")))
              (t/is (= "renamed" (get-in (u/answers cache project "proj")
                                         [:answers :name])))))
          (u/commit! project "rename")

          (u/write! tdir {".cljgen.yml" "args:\n  - name\n  - name: license\n    default: MIT\n  - name: owner\n    description: GitHub owner\n"
                          "OWNERS" "{{ owner }}\n"})
          (let [v3 (u/commit! repo "v3")
                answers #(u/answers cache project "proj")]
            (t/testing "a new parameter without default fails with its name and changes nothing"
              (let [{:keys [exit err]} (update)]
                (t/is (= 1 exit))
                (t/is (string/includes? err "Missing parameters: :owner (GitHub owner)"))
                (t/is (= "" (status)))
                (t/is (= v2 (:revision (answers))))))
            (t/testing "--rev chooses the target revision"
              (let [{:keys [exit]} (update "--rev" v2)]
                (t/is (= 0 exit))
                (t/is (= "" (status)))))
            (t/testing "the new parameter can be given on update"
              (let [{:keys [exit out]} (update "{:owner \"conao3\"}")]
                (t/is (= 0 exit))
                (t/is (string/includes? out "add OWNERS"))
                (t/is (= "conao3\n" (u/slurp-in project "OWNERS")))
                (t/is (= v3 (:revision (answers))))
                (t/is (= {:name "renamed" :license "MIT" :owner "conao3"} (:answers (answers))))))))))))


(t/deftest update-refusals-test
  (u/with-temp-dir
    (fn [dir]
      (let [cache (fs/path dir "cache")
            config-dir (fs/path dir "config")]
        (u/write! (fs/path config-dir "templates" "t") {".cljgen.yml" "" "a.txt" "a\n"})
        (t/testing "a project generated from a directory without git cannot be updated"
          (let [project (fs/path dir "plain")]
            (u/cli cache "gen" "--config-dir" (str config-dir) "--template" "t" "-C" (str project))
            (let [{:keys [exit err]} (u/cli cache "update" "-C" (str project))]
              (t/is (= 1 exit))
              (t/is (re-find #"cannot be updated: it was generated from .*not in a git repository" err)))))
        (t/testing "a directory without a record says where it looked and how to proceed"
          (let [{:keys [exit err]} (u/cli cache "update" "-C" (str dir))]
            (t/is (= 1 exit))
            (t/is (string/includes? err (str "No answers recorded for " dir " (looked in "
                                             (fs/path (u/state-dir cache) "answers" "abs"))))
            (t/is (string/includes? err "cljgen update --answers-from <record>"))
            (t/is (not (string/includes? err "older cljgen")))))
        (t/testing "a legacy answers file in the project is mentioned but not read"
          (let [project (fs/path dir "legacy")
                legacy (fs/path project ".cljgen-answers.edn")]
            (u/write! project {".cljgen-answers.edn" "{:template \"t\" :repo nil :path \"/x\" :answers {}}"})
            (let [{:keys [exit err]} (u/cli cache "update" "-C" (str project))]
              (t/is (= 1 exit))
              (t/is (string/includes? err "No answers recorded for"))
              (t/is (string/includes? err (str legacy " was written by an older cljgen and is not read")))
              (t/is (string/includes? err (str "cljgen update --answers-from " legacy))))))
        (t/testing "a project outside git is refused unless --allow-dirty"
          (u/init-repo! config-dir)
          (u/commit! config-dir "template")
          (let [project (fs/path dir "nogit")]
            (u/cli cache "gen" "--config-dir" (str config-dir) "--template" "t" "-C" (str project))
            (let [{:keys [exit err]} (u/cli cache "update" "-C" (str project))]
              (t/is (= 1 exit))
              (t/is (re-find #"not in a git worktree" err)))
            (t/is (= 0 (:exit (u/cli cache "update" "-C" (str project) "--allow-dirty"))))))))))


(t/deftest update-records-test
  (u/with-temp-dir
    (fn [dir]
      (let [cache (fs/path dir "cache")
            config-dir (fs/path dir "config")
            project (fs/path dir "project")
            moved (fs/path dir "moved")
            gen (fn [template out & args]
                  (apply u/cli cache "gen" "--config-dir" (str config-dir) "--template" template "-C" (str out) args))]
        (u/init-repo! config-dir)
        (u/write! (fs/path config-dir "templates") {"a/.cljgen.yml" "args:\n  - name\n"
                                                    "a/a.txt" "{{ name }} v1\n"
                                                    "b/.cljgen.yml" ""
                                                    "b/b.txt" "b v1\n"})
        (u/commit! config-dir "v1")
        (t/is (= 0 (:exit (gen "a" project "{:name \"p\"}"))))
        (t/is (= 0 (:exit (gen "b" project))))
        (u/init-repo! project)
        (u/commit! project "generate")
        (u/write! (fs/path config-dir "templates") {"a/a.txt" "{{ name }} v2\n"})
        (let [v2 (u/commit! config-dir "v2")]
          (t/testing "with records of several templates, update needs --template"
            (let [{:keys [exit err]} (u/cli cache "update" "-C" (str project))]
              (t/is (= 1 exit))
              (t/is (string/includes? err "several templates (a, b); choose one with --template"))))

          (t/testing "--template chooses the record"
            (let [{:keys [exit]} (u/cli cache "update" "-C" (str project) "--template" "a")]
              (t/is (= 0 exit))
              (t/is (= "p v2\n" (u/slurp-in project "a.txt")))
              (t/is (= v2 (:revision (u/answers cache project "a"))))
              (t/is (= #{"a.txt" "b.txt"} (u/tree project)))
              (u/commit! project "update a")))

          (t/testing "an unknown --template lists the recorded ones"
            (let [{:keys [exit err]} (u/cli cache "update" "-C" (str project) "--template" "c")]
              (t/is (= 1 exit))
              (t/is (string/includes? err "and template c (looked in "))
              (t/is (string/includes? err "recorded templates: a, b"))))

          (u/write! (fs/path config-dir "templates") {"a/a.txt" "{{ name }} v3\n"})
          (let [v3 (u/commit! config-dir "v3")
                old-record (u/record-path cache project "a")]
            (fs/move project moved)

            (t/testing "a moved project has no record under its new directory"
              (let [{:keys [exit err]} (u/cli cache "update" "-C" (str moved) "--template" "a")]
                (t/is (= 1 exit))
                (t/is (string/includes? err (str "No answers recorded for " moved)))))

            (t/testing "--answers-from --dry-run writes no state"
              (let [{:keys [exit err]} (u/cli cache "update" "-C" (str moved) "--answers-from" (str old-record)
                                              "--dry-run")]
                (t/is (= 0 exit))
                (t/is (string/includes? err (str "would record the answers in " (u/record-path cache moved "a"))))
                (t/is (not (fs/exists? (u/record-path cache moved "a"))))
                (t/is (= "p v2\n" (u/slurp-in moved "a.txt")))))

            (t/testing "--answers-from reads the old record and saves it for the new directory"
              (let [{:keys [exit err]} (u/cli cache "update" "-C" (str moved) "--answers-from" (str old-record))]
                (t/is (= 0 exit))
                (t/is (= "p v3\n" (u/slurp-in moved "a.txt")))
                (t/is (= v3 (:revision (u/answers cache moved "a"))))
                (t/is (= v2 (:revision (source/read-answers old-record))) "the old record is left alone")
                (t/is (string/includes? err (str old-record " is no longer used")))
                (u/commit! moved "update a")
                (t/is (= 0 (:exit (u/cli cache "update" "-C" (str moved) "--template" "a"))))))))

        (t/testing "--answers-file reads and writes that file"
          (let [project2 (fs/path dir "project2")
                file (fs/path dir "records" "p2.edn")]
            (t/is (= 0 (:exit (gen "a" project2 "--answers-file" (str file) "{:name \"q\"}"))))
            (u/init-repo! project2)
            (u/commit! project2 "generate")
            (u/write! (fs/path config-dir "templates") {"a/a.txt" "{{ name }} v4\n"})
            (let [v4 (u/commit! config-dir "v4")
                  {:keys [exit]} (u/cli cache "update" "-C" (str project2) "--answers-file" (str file))]
              (t/is (= 0 exit))
              (t/is (= "q v4\n" (u/slurp-in project2 "a.txt")))
              (t/is (= v4 (:revision (source/read-answers file))))
              (t/is (not (fs/exists? (u/record-path cache project2 "a"))))
              (t/is (= #{"a.txt"} (u/tree project2))))))))))


(t/deftest update-preflight-and-mode-test
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "repo")
            project (fs/path dir "project")
            cache (fs/path dir "cache")
            tpl (fs/path repo "templates" "demo")
            update (fn [& args]
                     (apply u/cli cache "update" "-C" (str project) "--allow-dirty" args))]
        (u/init-repo! repo)
        (u/write! tpl {".cljgen.yml" "" "a.txt" "old" "mode.txt" "same"})
        (let [v1 (u/commit! repo "Initial template")
              gen (u/cli cache "gen" "--repo" (str repo) "--template" "demo" "-C" (str project))]
          (t/is (= 0 (:exit gen)) (:err gen))
          (u/write! tpl {"a.txt" "new" "mode.txt" nil "nested/b.txt" "new"})
          (u/commit! repo "Revise template")
          (.setExecutable (fs/file project "mode.txt") true false)
          (u/write! project {"nested" "original"})
          (t/testing "dry run and update both check all paths before files or the record change"
            (doseq [args [[] ["--dry-run"]]
                    :let [{:keys [exit err]} (apply update args)]]
              (t/is (= 1 exit))
              (t/is (re-find #"Not a directory: .*nested" err))
              (t/is (= "old" (u/slurp-in project "a.txt")))
              (t/is (= v1 (:revision (u/answers cache project "demo"))))))
          (fs/delete (fs/path project "nested"))
          (t/testing "removal from the template preserves a local executable-bit edit"
            (let [{:keys [exit out err]} (update)]
              (t/is (= 0 exit) err)
              (t/is (re-find #"keep mode\.txt" out))
              (t/is (fs/executable? (fs/path project "mode.txt")))
              (t/is (= "new" (u/slurp-in project "nested/b.txt"))))))))))


(defn- with-project
  "Generate a project from `v1` with `params`, revise the template with `v2`,
  and call `f` with the project directory and an `update` function."
  [v1 params v2 f]
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "repo")
            project (fs/path dir "project")
            cache (fs/path dir "cache")
            tpl (fs/path repo "templates" "t")]
        (u/init-repo! repo)
        (u/write! tpl v1)
        (u/commit! repo "v1")
        (let [{:keys [exit err]} (u/cli cache "gen" "--repo" (str repo) "--template" "t" "-C" (str project) params)]
          (t/is (= 0 exit) err))
        (u/write! tpl v2)
        (u/commit! repo "v2")
        (f project
           (fn [& args] (apply u/cli cache "update" "-C" (str project) "--allow-dirty" args))
           #(u/answers cache project "t"))))))


(def ^:private two-names
  {".cljgen.yml" "args: [a, b]\n"
   "{{ a }}.txt" "first\n"
   "{{ b }}.txt" "second\n"})


(t/deftest move-to-vacated-path-test
  (t/testing "files that swap paths keep their local edits"
    (with-project two-names "{:a \"one\" :b \"two\"}" {}
      (fn [project update _]
        (u/write! project {"one.txt" "first\nlocal\n"})
        (let [{:keys [exit out err]} (update "{:a \"two\" :b \"one\"}")]
          (t/is (= 0 exit) err)
          (t/is (string/includes? out "move two.txt (from one.txt)"))
          (t/is (= {"one.txt" "second\n" "two.txt" "first\nlocal\n"}
                   (into {} (map (juxt identity #(u/slurp-in project %))) (u/tree project))))))))
  (t/testing "a chain of moves"
    (with-project two-names "{:a \"one\" :b \"two\"}" {}
      (fn [project update _]
        (let [{:keys [exit err]} (update "{:a \"two\" :b \"three\"}")]
          (t/is (= 0 exit) err)
          (t/is (= #{"two.txt" "three.txt"} (u/tree project)))
          (t/is (= "first\n" (u/slurp-in project "two.txt")))))))
  (t/testing "a file moves to the path of one the template removes"
    (with-project (assoc two-names ".cljgen.yml" "args: [a, b]\n") "{:a \"one\" :b \"two\"}" {"{{ b }}.txt" nil}
      (fn [project update _]
        (let [{:keys [exit out err]} (update "{:a \"two\"}")]
          (t/is (= 0 exit) err)
          (t/is (= "move two.txt (from one.txt)\n" out))
          (t/is (= #{"two.txt"} (u/tree project)))
          (t/is (= "first\n" (u/slurp-in project "two.txt")))))))
  (t/testing "a path that stays occupied is a conflict, also at the end of a chain"
    (with-project two-names "{:a \"one\" :b \"two\"}" {}
      (fn [project update _]
        (u/write! project {"three.txt" "mine\n"})
        (let [{:keys [exit]} (update "{:a \"two\" :b \"three\"}")]
          (t/is (= 1 exit))
          (t/is (= {"one.txt" "first\n" "two.txt" "second\n" "three.txt" "mine\n"}
                   (into {} (map (juxt identity #(u/slurp-in project %))) (u/tree project)))))))
    (with-project two-names "{:a \"one\" :b \"two\"}" {"{{ b }}.txt" nil}
      (fn [project update _]
        (u/write! project {"two.txt" "second\nlocal\n"})
        (let [{:keys [exit]} (update "{:a \"two\"}")]
          (t/is (= 1 exit))
          (t/is (= "second\nlocal\n" (u/slurp-in project "two.txt")))
          (t/is (= "first\n" (u/slurp-in project "one.txt"))))))))


(t/deftest update-unwritable-test
  (with-project {".cljgen.yml" "" "a.txt" "v1\n" "z/b.txt" "v1\n" "z/old.txt" "v1\n"} "{}"
    {"a.txt" "v2\n" "z/b.txt" "v2\n" "z/old.txt" nil}
    (fn [project update answers]
      (let [revision (:revision (answers))
            refused (fn [path]
                      (let [{:keys [exit err out]} (update)]
                        (t/is (= 1 exit))
                        (t/is (string/includes? err (str "Cannot write " path)))
                        (t/is (= "" out))
                        (t/is (= "v1\n" (u/slurp-in project "a.txt")) "no earlier file is changed")
                        (t/is (= revision (:revision (answers))))))]
        (t/testing "a read-only file"
          (let [f (fs/path project "z" "b.txt")]
            (u/with-read-only f #(refused f))))
        (t/testing "a file to delete from a read-only directory"
          (let [d (fs/path project "z")]
            (u/with-read-only d #(refused d))))
        (t/is (= 0 (:exit (update))))
        (t/is (= #{"a.txt" "z/b.txt"} (u/tree project)))))))


(t/deftest update-from-unbalanced-template-test
  (t/testing "a recorded revision with unclosed syntax can be updated to a fixed one"
    (u/with-temp-dir
      (fn [dir]
        (let [repo (fs/path dir "repo")
              project (fs/path dir "project")
              cache (fs/path dir "cache")
              tpl (fs/path repo "templates" "t")
              record (fs/path dir "r.edn")
              update #(u/cli cache "update" "-C" (str project) "--allow-dirty" "--answers-file" (str record))]
          (u/init-repo! repo)
          (u/write! tpl {".cljgen.yml" "" "a.sh" "one\n${#xs[@]}\nrest\n"})
          (let [v1 (u/commit! repo "v1")]
            (u/write! project {"a.sh" "one\n$"})
            (spit (fs/file record) (source/answers-edn {:template "t" :repo (str repo) :path "templates/t"
                                                        :revision v1 :builtins {} :answers {}}))
            (t/is (re-find #"Unclosed comment" (:err (update))) "the target revision must be valid")
            (u/write! tpl {"a.sh" "one\n{{ '${#xs[@]}' }}\nrest\n"})
            (u/commit! repo "v2")
            (let [{:keys [exit err]} (update)]
              (t/is (= 0 exit) err)
              (t/is (= "one\n${#xs[@]}\nrest\n" (u/slurp-in project "a.sh"))))))))))


(defn- interrupt-after
  "Fail after a real atomic rename but before the next replay step."
  [target run]
  (let [move fs/move]
    (with-redefs [fs/move (fn [src dest opts]
                            (let [result (move src dest opts)]
                              (when (target dest)
                                (throw (java.io.IOException. "simulated interruption")))
                              result))]
      (t/is (string/includes? (:err (run)) "simulated interruption")))))


(t/deftest recovery-test
  (doseq [rollback? [false true]]
    (u/with-temp-dir
      (fn [dir]
        (let [repo (fs/path dir "repo")
              template (fs/path repo "templates/proj")
              project (fs/path dir "project")
              cache (fs/path dir "cache")
              record (fs/path dir "custom.edn")
              update! #(u/cli cache "update" "-C" (str project) %)
              start #(u/cli cache "update" "-C" (str project) "--answers-file" (str record))]
          (u/init-repo! repo)
          (u/write! template {".cljgen.yml" "args: []\n" "old/bin" logo-v1 "file" "base"})
          (u/commit! repo "base")
          (t/is (= 0 (:exit (u/cli cache "gen" "--repo" (str repo) "--template" "proj"
                                   "--answers-file" (str record) "-C" (str project)))))
          (u/init-repo! project)
          (u/commit! project "base")
          (u/write! template {"old/bin" nil "new/bin" logo-v2 "file" "target"})
          (let [revision (u/commit! repo "target")
                original (slurp (fs/file record))]
            (if rollback?
              (interrupt-after #{record} start)
              (interrupt-after #(fs/starts-with? % project) start))
            (t/is (= (not rollback?) (= original (slurp (fs/file record)))))
            (t/is (string/includes? (:err (start)) "--resume"))
            (t/is (= 1 (:exit (update! "--dry-run"))))
            (fs/move repo (fs/path dir "offline"))
            (if rollback?
              (do
                (t/is (= revision (:revision (source/read-answers record))))
                (t/is (not (fs/exists? (fs/path project "old"))))
                (interrupt-after #{(fs/path project "file")} #(update! "--rollback"))
                (t/is (= 0 (:exit (update! "--rollback"))))
                (t/is (= original (slurp (fs/file record))))
                (t/is (= "" (u/git! project "status" "--porcelain")))
                (t/is (not (fs/exists? (fs/path project "new")))))
              (let [checkpoint (u/slurp-in project "file")]
                (u/write! project {"file" "external edit"})
                (t/is (string/includes? (:err (update! "--resume")) "File changed"))
                (t/is (= "external edit" (u/slurp-in project "file")))
                (u/write! project {"file" checkpoint})
                (t/is (= 0 (:exit (update! "--resume"))))
                (t/is (= revision (:revision (source/read-answers record))))
                (t/is (= "target" (u/slurp-in project "file")))
                (t/is (= (seq logo-v2) (seq (fs/read-all-bytes (fs/path project "new/bin")))))
                (t/is (= #{"file" "new/bin"} (u/tree project)))))
            (t/is (string/includes? (:err (update! "--resume")) "No interrupted update"))))))))


(t/deftest migration-test
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "repo")
            template (fs/path repo "templates/proj")
            project (fs/path dir "project")
            cache (fs/path dir "cache")
            update! (fn [& args] (apply u/cli cache "update" "--allow-dirty" "-C" (str project) args))]
        (u/init-repo! repo)
        (u/write! template {".cljgen.yml" "args: [old, enabled]\n" "file" "base"})
        (u/commit! repo "base")
        (t/is (= 0 (:exit (u/cli cache "gen" "--repo" (str repo) "--template" "proj"
                                 "-C" (str project) "{:old \"private\" :enabled \"yes\"}"))))
        (u/write! template {".cljgen.yml" "args: [required, {name: enabled, default: false}, {name: count, default: 1}]\n"
                            "file" "{{ required }}"})
        (u/commit! repo "target")
        (let [original (u/answers cache project "proj")
              params "{:required \"ready\" :enabled false}"]
          (doseq [result [(update!) (update! "--dry-run" params)]]
            (doseq [message ["added required parameter :required" "obsolete parameter :old"
                             "type change for :enabled: string -> boolean"]]
              (t/is (string/includes? (:err result) message) (pr-str result)))
            (t/is (not (string/includes? (:err result) "private")))
            (t/is (not (string/includes? (:err result) ":count")))
            (t/is (= original (u/answers cache project "proj")))
            (t/is (= "base" (u/slurp-in project "file"))))
          (t/is (= 1 (:exit (update!))))
          (t/is (= 0 (:exit (update! "--dry-run" params))))
          (t/is (= 0 (:exit (update! params))))
          (t/is (= "ready" (u/slurp-in project "file")))
          (t/is (false? (get-in (u/answers cache project "proj") [:answers :enabled]))))))))


(t/deftest resume-conflict-test
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "repo")
            template (fs/path repo "templates/proj")
            project (fs/path dir "project")
            cache (fs/path dir "cache")
            update! (fn [& args] (apply u/cli cache "update" "-C" (str project) args))]
        (u/init-repo! repo)
        (u/write! template {".cljgen.yml" "args: []\n" "file" "base\n"})
        (u/commit! repo "base")
        (t/is (= 0 (:exit (u/cli cache "gen" "--repo" (str repo) "--template" "proj"
                                 "-C" (str project)))))
        (u/write! project {"file" "local\n"})
        (u/write! template {"file" "target\n"})
        (let [target (u/commit! repo "target")]
          (interrupt-after #{(fs/path project "file")} #(update! "--allow-dirty"))
          (let [merged (u/slurp-in project "file")]
            (t/is (string/includes? merged "<<<<<<<"))
            (t/is (= 1 (:exit (update! "--resume" "--rollback"))))
            (t/is (= 1 (:exit (update! "--resume" "--dry-run"))))
            (let [result (update! "--resume")]
              (t/is (= 1 (:exit result)))
              (t/is (string/includes? (:err result) "conflict file")))
            (t/is (= merged (u/slurp-in project "file")))
            (t/is (= target (:revision (u/answers cache project "proj"))))))))))
