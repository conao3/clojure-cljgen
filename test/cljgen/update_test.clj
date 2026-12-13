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
                (let [answers (source/read-answers (fs/path project ".cljgen-answers.edn"))]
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
              (t/is (= "renamed" (get-in (source/read-answers (fs/path project ".cljgen-answers.edn"))
                                         [:answers :name])))))
          (u/commit! project "rename")

          (u/write! tdir {".cljgen.yml" "args:\n  - name\n  - name: license\n    default: MIT\n  - name: owner\n    description: GitHub owner\n"
                          "OWNERS" "{{ owner }}\n"})
          (let [v3 (u/commit! repo "v3")
                answers #(source/read-answers (fs/path project ".cljgen-answers.edn"))]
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
        (t/testing "a directory without an answers file is not a generated project"
          (let [{:keys [exit err]} (u/cli cache "update" "-C" (str dir))]
            (t/is (= 1 exit))
            (t/is (re-find #"\.cljgen-answers\.edn not found" err))))
        (t/testing "a project outside git is refused unless --allow-dirty"
          (u/init-repo! config-dir)
          (u/commit! config-dir "template")
          (let [project (fs/path dir "nogit")]
            (u/cli cache "gen" "--config-dir" (str config-dir) "--template" "t" "-C" (str project))
            (let [{:keys [exit err]} (u/cli cache "update" "-C" (str project))]
              (t/is (= 1 exit))
              (t/is (re-find #"not in a git worktree" err)))
            (t/is (= 0 (:exit (u/cli cache "update" "-C" (str project) "--allow-dirty"))))))))))
