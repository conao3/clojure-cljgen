(ns cljgen.gen-test
  (:require
    [babashka.fs :as fs]
    [cljgen.source :as source]
    [cljgen.store :as store]
    [cljgen.test-util :as u]
    [clojure.string :as string]
    [clojure.test :as t]))


(def ^:private template-files
  {".cljgen.yml" (str "args:\n"
                      "  - repo-name\n"
                      "  - name: description\n    default: A demo\n"
                      "tasks:\n"
                      "  - printf '%s' '{{ repo_name }}' > task-string.txt\n"
                      "  - [sh, -c, 'printf \"%s\" \"$1\" > task-list.txt', sh, '{{ description }}']\n")
   "src/{{ repo_name|replace('-', '_') }}/core.clj" "(ns {{ repo_name }}.core)\n"
   "LICENSE" "Copyright (c) {{ cljgen.year }}\n"})


(defn- year
  []
  (str (.getYear (java.time.LocalDate/now))))


(t/deftest gen-test
  (u/with-temp-dir
    (fn [dir]
      (let [config-dir (fs/path dir "config")
            out (fs/path dir "out")
            cache (fs/path dir "cache")
            gen (fn [& args] (apply u/cli cache "gen" "--config-dir" (str config-dir) "--template" "t" args))]
        (u/write! (fs/path config-dir "templates" "t") template-files)

        (t/testing "a missing parameter fails with its name and writes nothing"
          (let [{:keys [exit err]} (gen "-C" (str out) "{}")]
            (t/is (= 1 exit))
            (t/is (re-find #"Missing parameters: :repo-name" err))
            (t/is (not (fs/exists? out)))))

        (t/testing "--dry-run prints the files and tasks and writes nothing"
          (let [{:keys [exit out] :as r} (gen "-C" (str (fs/path dir "out")) "--dry-run" "{:repo-name \"demo-cli\"}")]
            (t/is (= 0 exit) (pr-str r))
            (t/is (string/includes? out "write src/demo_cli/core.clj\n"))
            (t/is (not (string/includes? out ".cljgen-answers.edn")))
            (t/is (string/includes? out "run printf '%s' 'demo-cli' > task-string.txt\n"))
            (t/is (string/includes? (:err r) (str "would record the answers in " (u/record-path cache (fs/path dir "out") "t"))))
            (t/is (not (fs/exists? (fs/path dir "out"))))
            (t/is (not (fs/exists? (u/state-dir cache))) "no state is written")))

        (t/testing "gen writes files, records the answers in the state directory, and runs tasks"
          (let [{:keys [exit err] :as r} (gen "-C" (str out) "{:repo-name \"demo-cli\"}")
                answers (u/answers cache out "t")]
            (t/is (= 0 exit) (pr-str r))
            (t/is (= #{"src/demo_cli/core.clj" "LICENSE" "task-string.txt" "task-list.txt"} (u/tree out))
                  "no cljgen file is written into the output directory")
            (t/is (string/includes? err (str "recorded the answers in " (u/record-path cache out "t"))))
            (t/is (= "(ns demo-cli.core)\n" (u/slurp-in out "src/demo_cli/core.clj")))
            (t/is (= (str "Copyright (c) " (year) "\n") (u/slurp-in out "LICENSE")))
            (t/is (= "demo-cli" (u/slurp-in out "task-string.txt")))
            (t/is (= "A demo" (u/slurp-in out "task-list.txt")))
            (t/testing "a template outside git records that update is not possible"
              (t/is (nil? (:repo answers)))
              (t/is (re-find #"not in a git repository" (:not-updatable answers)))
              (t/is (re-find #"update will not work" err)))
            (t/is (= {:repo-name "demo-cli" :description "A demo"} (:answers answers)))
            (t/is (= (parse-long (year)) (get-in answers [:builtins :year])))))

        (t/testing "existing files are not overwritten without --force, and nothing is written"
          (spit (fs/file out "LICENSE") "mine\n")
          (fs/delete (fs/path out "src/demo_cli/core.clj"))
          (let [{:keys [exit err]} (gen "-C" (str out) "--skip-tasks" "{:repo-name \"demo-cli\"}")]
            (t/is (= 1 exit))
            (t/is (string/includes? err "LICENSE"))
            (t/is (not (string/includes? err "core.clj")))
            (t/is (= "mine\n" (u/slurp-in out "LICENSE")))
            (t/is (not (fs/exists? (fs/path out "src/demo_cli/core.clj"))))))

        (t/testing "--force overwrites; --skip-tasks skips tasks"
          (fs/delete (fs/path out "task-string.txt"))
          (let [{:keys [exit]} (gen "-C" (str out) "--force" "--skip-tasks" "{:repo-name \"demo-cli\"}")]
            (t/is (= 0 exit))
            (t/is (= (str "Copyright (c) " (year) "\n") (u/slurp-in out "LICENSE")))
            (t/is (not (fs/exists? (fs/path out "task-string.txt"))))))

        (t/testing "a failing task fails gen with the command"
          (u/write! (fs/path config-dir "templates" "t") {".cljgen.yml" "args:\n  - repo-name\ntasks:\n  - exit 3\n"})
          (let [{:keys [exit err]} (gen "-C" (str (fs/path dir "out2")) "{:repo-name \"x\"}")]
            (t/is (= 1 exit))
            (t/is (string/includes? err "Task failed with exit code 3: exit 3"))))))))


(t/deftest gen-from-git-test
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "repo")
            cache (fs/path dir "cache")
            tdir (fs/path repo "sample" "templates" "t")]
        (u/init-repo! repo)
        (u/write! tdir {".cljgen.yml" "args:\n  - name\n" "a.txt" "v1 {{ name }}\n"})
        (let [v1 (u/commit! repo "v1")]
          (u/write! tdir {"a.txt" "v2 {{ name }}\n"})
          (let [v2 (u/commit! repo "v2")]
            (t/testing "a committed template in a local checkout records its commit"
              (let [out (fs/path dir "local")
                    {:keys [exit]} (u/cli cache "gen" "--config-dir" (str (fs/path repo "sample")) "--template" "t"
                                          "-C" (str out) "{:name \"n\"}")
                    answers (u/answers cache out "t")]
                (t/is (= 0 exit))
                (t/is (= "v2 n\n" (u/slurp-in out "a.txt")))
                (t/is (= {:repo (str (fs/real-path repo)) :path "sample/templates/t" :revision v2}
                         (select-keys answers [:repo :path :revision])))))
            (t/testing "uncommitted changes in the template make it not updatable"
              (u/write! tdir {"a.txt" "dirty {{ name }}\n"})
              (let [out (fs/path dir "dirty")
                    {:keys [exit]} (u/cli cache "gen" "--config-dir" (str (fs/path repo "sample")) "--template" "t"
                                          "-C" (str out) "{:name \"n\"}")
                    answers (u/answers cache out "t")]
                (t/is (= 0 exit))
                (t/is (= "dirty n\n" (u/slurp-in out "a.txt")))
                (t/is (nil? (:repo answers)))
                (t/is (re-find #"uncommitted changes" (:not-updatable answers))))
              (u/git! repo "checkout" "--" "."))
            (t/testing "a git URL is fetched into the cache, at a chosen revision"
              (let [url (str "file://" (fs/real-path repo))
                    out (fs/path dir "url")
                    {:keys [exit] :as r} (u/cli cache "gen" "--repo" url "--config-dir" "sample" "--rev" v1
                                                "--template" "t" "-C" (str out) "{:name \"n\"}")
                    answers (u/answers cache out "t")]
                (t/is (= 0 exit) (pr-str r))
                (t/is (= "v1 n\n" (u/slurp-in out "a.txt")))
                (t/is (= {:repo url :path "sample/templates/t" :revision v1}
                         (select-keys answers [:repo :path :revision])))
                (t/is (= 1 (count (fs/list-dir (fs/path cache "repos")))))))
            (t/testing "list reads a repository"
              (t/is (= "t\n" (:out (u/cli cache "list" "--repo" (str repo) "--config-dir" "sample")))))))))))


(t/deftest answers-store-test
  (u/with-temp-dir
    (fn [dir]
      (let [config-dir (fs/path dir "config")
            cache (fs/path dir "cache")
            state (u/state-dir cache)
            home (fs/path dir "home")
            gen (fn [template & args]
                  (apply u/cli cache "gen" "--config-dir" (str config-dir) "--template" template args))]
        (u/write! (fs/path config-dir "templates") {"file/readme/.cljgen.yml" "args:\n  - name\n"
                                                    "file/readme/README.md" "# {{ name }}\n"
                                                    "license/.cljgen.yml" ""
                                                    "license/LICENSE" "MIT\n"})

        (t/testing "the key of a directory under HOME is its path relative to HOME"
          (let [project (fs/path home "ghq" "github.com" "o" "r")]
            (t/is (= 0 (:exit (gen "file/readme" "-C" (str project) "{:name \"r\"}"))))
            (t/is (= #{"README.md"} (u/tree project)))
            (t/is (fs/regular-file? (fs/path state "answers" "home" "ghq" "github.com" "o" "r" "file%2Freadme.edn")))
            (t/is (= "ghq/github.com/o/r" (store/project-key home project)))
            (t/is (= "" (store/project-key home home)))))

        (t/testing "the key of a directory outside HOME is its absolute canonical path"
          (let [real (fs/path dir "real")
                link (fs/path dir "link")]
            (fs/create-dirs real)
            (fs/create-sym-link link real)
            (t/is (= (str (fs/path (fs/real-path real) "new" "x"))
                     (store/project-key home (fs/path link "new" ".." "new" "x")))
                  "links are resolved, also when the directory does not exist yet")
            (t/is (= 0 (:exit (gen "license" "-C" (str (fs/path link "p"))))))
            (t/is (fs/regular-file? (apply fs/path state "answers" "abs"
                                           (concat (map str (fs/real-path real)) ["p" "license.edn"]))))))

        (t/testing "several templates in one directory each get a record"
          (let [project (fs/path home "multi")]
            (t/is (= 0 (:exit (gen "file/readme" "-C" (str project) "{:name \"m\"}"))))
            (t/is (= 0 (:exit (gen "license" "-C" (str project)))))
            (t/is (= #{"README.md" "LICENSE"} (u/tree project)))
            (t/is (= "file/readme" (:template (u/answers cache project "file/readme"))))
            (t/is (= "license" (:template (u/answers cache project "license"))))
            (let [{:keys [exit out]} (u/cli cache "answers" "-C" (str project))]
              (t/is (= 0 exit))
              (t/is (string/includes? out (str ";; " (u/record-path cache project "file/readme") "\n")))
              (t/is (string/includes? out (str ";; " (u/record-path cache project "license") "\n")))
              (t/is (string/includes? out "{:name \"m\"}")))
            (let [{:keys [exit out]} (u/cli cache "answers" "-C" (str project) "--template" "license")]
              (t/is (= 0 exit))
              (t/is (not (string/includes? out "readme"))))
            (let [{:keys [exit out]} (u/cli cache "answers" "--all")]
              (t/is (= 0 exit))
              (t/is (= 4 (count (string/split-lines out))))
              (t/is (string/includes? out (str (u/record-path cache project "license") "\n"))))))

        (t/testing "answers fails for a directory without records and says where it looked"
          (let [{:keys [exit err]} (u/cli cache "answers" "-C" (str dir))]
            (t/is (= 1 exit))
            (t/is (string/includes? err (str "looked in " (fs/path state "answers" "abs"))))))

        (t/testing "--answers-file keeps the record in that file instead of the state directory"
          (let [project (fs/path dir "explicit")
                file (fs/path dir "records" "explicit.edn")
                before (u/tree state)]
            (t/is (= 0 (:exit (gen "license" "-C" (str project) "--answers-file" (str file)))))
            (t/is (= "license" (:template (source/read-answers file))))
            (t/is (= before (u/tree state)))
            (t/is (= #{"LICENSE"} (u/tree project)))
            (let [{:keys [exit err]} (gen "license" "-C" (str (fs/path dir "explicit2")) "--answers-file" (str file))]
              (t/is (= 1 exit))
              (t/is (string/includes? err (str "Refusing to overwrite the answers file " file))))))))))


(t/deftest generation-preflight-test
  (u/with-temp-dir
    (fn [dir]
      (let [config (fs/path dir "config")
            cache (fs/path dir "cache")
            out (fs/path dir "out")
            template (fs/path config "templates" "demo")
            target (fs/path dir "fixture")
            run (fn [& flags]
                  (apply u/cli cache "gen" "--config-dir" (str config)
                         "--template" "demo" "-C" (str out) flags))]
        (u/write! template {".cljgen.yml" "" "a.txt" "new" "nested/b.txt" "new"})
        (t/testing "non-directory parents are rejected before any output is written"
          (u/write! out {"nested" "original"})
          (let [{:keys [exit err]} (run "--force")]
            (t/is (= 1 exit))
            (t/is (re-find #"Not a directory: .*nested" err))
            (t/is (= "original" (u/slurp-in out "nested")))
            (t/is (not (fs/exists? (fs/path out "a.txt")))))
          (fs/delete (fs/path out "nested")))
        (t/testing "symbolic links are not treated as ordinary files, even with --force"
          (u/write! target {"b.txt" "original"})
          (fs/create-sym-link (fs/path out "nested") target)
          (let [{:keys [exit err]} (run "--force")]
            (t/is (= 1 exit))
            (t/is (re-find #"Refusing symbolic link: .*nested" err))
            (t/is (= "original" (u/slurp-in target "b.txt")))
            (t/is (not (fs/exists? (fs/path out "a.txt")))))
          (fs/delete (fs/path out "nested")))
        (t/testing "an explicit answers record cannot share a project file's path"
          (let [{:keys [exit err]} (run "--force" "--answers-file" (str (fs/path out "a.txt")))]
            (t/is (= 1 exit))
            (t/is (re-find #"Answers file conflicts with project file a\.txt" err))
            (t/is (not (fs/exists? (fs/path out "a.txt"))))))
        (t/testing "invalid template names are rejected before lookup"
          (t/is (re-find #"Invalid template name"
                         (:err (u/cli cache "gen" "--config-dir" (str config) "--template" "demo/")))))
        (t/is (not (fs/exists? (u/state-dir cache))))))))


(t/deftest tasks-only-template-test
  (u/with-temp-dir
    (fn [dir]
      (let [config (fs/path dir "config")
            cache (fs/path dir "cache")
            out (fs/path dir "new")
            template (fs/path config "templates" "demo")]
        (u/write! template {".cljgen.yml" "tasks: ['printf hello > greeting.txt']\n"})
        (let [{:keys [exit err]} (u/cli cache "gen" "--config-dir" (str config)
                                       "--template" "demo" "-C" (str out))]
          (t/is (= 0 exit) err)
          (t/is (= "hello" (u/slurp-in out "greeting.txt"))))))))


(t/deftest executable-bit-test
  (u/with-temp-dir
    (fn [dir]
      (let [config (fs/path dir "config")
            out (fs/path dir "out")]
        (u/write! (fs/path config "templates" "t") {".cljgen.yml" "" "a.txt" "new\n"})
        (u/write! out {"a.txt" "old\n"})
        (.setExecutable (fs/file out "a.txt") true false)
        (let [{:keys [exit err]} (u/cli (fs/path dir "cache") "gen" "--config-dir" (str config)
                                        "--template" "t" "-C" (str out) "--force")]
          (t/is (= 0 exit) err)
          (t/is (= "new\n" (u/slurp-in out "a.txt")))
          (t/is (not (fs/executable? (fs/path out "a.txt")))
                "--force gives the file the mode of the template"))))))


(t/deftest gen-unwritable-test
  (u/with-temp-dir
    (fn [dir]
      (let [config (fs/path dir "config")
            cache (fs/path dir "cache")
            out (fs/path dir "out")
            gen (fn [& args]
                  (apply u/cli cache "gen" "--config-dir" (str config) "--template" "t" "-C" (str out) "--force" args))
            refused (fn [path args]
                      (let [{:keys [exit err] stdout :out} (apply gen args)]
                        (t/is (= 1 exit))
                        (t/is (string/includes? err (str "Cannot write " path)))
                        (t/is (= "" stdout))
                        (t/is (= "mine\n" (u/slurp-in out "a.txt")) "no earlier file is overwritten")
                        (t/is (not (fs/exists? (u/state-dir cache))))))]
        (u/write! (fs/path config "templates" "t") {".cljgen.yml" "" "a.txt" "new\n" "z/b.txt" "new\n"})
        (u/write! out {"a.txt" "mine\n" "z/b.txt" "mine\n"})
        (t/is (= 0 (:exit (gen "--dry-run"))))
        (t/testing "a read-only file"
          (let [f (fs/path out "z" "b.txt")]
            (u/with-read-only f #(refused f []))))
        (fs/delete (fs/path out "z" "b.txt"))
        (t/testing "a new file in a read-only directory"
          (u/with-read-only (fs/path out "z") #(refused (fs/path out "z" "b.txt") [])))
        (t/testing "an answers record in a read-only directory"
          (let [records (fs/create-dirs (fs/path dir "records"))
                file (fs/path records "new" "r.edn")]
            (u/with-read-only records #(refused file ["--answers-file" (str file)]))))))))
