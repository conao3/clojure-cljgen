(ns cljgen.gen-test
  (:require
    [babashka.fs :as fs]
    [cljgen.source :as source]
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
            (t/is (string/includes? out "write .cljgen-answers.edn\n"))
            (t/is (string/includes? out "run printf '%s' 'demo-cli' > task-string.txt\n"))
            (t/is (not (fs/exists? (fs/path dir "out"))))))

        (t/testing "gen writes files, the answers file, and runs tasks"
          (let [{:keys [exit err] :as r} (gen "-C" (str out) "{:repo-name \"demo-cli\"}")
                answers (source/read-answers (fs/path out ".cljgen-answers.edn"))]
            (t/is (= 0 exit) (pr-str r))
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
            (t/is (string/includes? err ".cljgen-answers.edn"))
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
                    answers (source/read-answers (fs/path out ".cljgen-answers.edn"))]
                (t/is (= 0 exit))
                (t/is (= "v2 n\n" (u/slurp-in out "a.txt")))
                (t/is (= {:repo (str (fs/real-path repo)) :path "sample/templates/t" :revision v2}
                         (select-keys answers [:repo :path :revision])))))
            (t/testing "uncommitted changes in the template make it not updatable"
              (u/write! tdir {"a.txt" "dirty {{ name }}\n"})
              (let [out (fs/path dir "dirty")
                    {:keys [exit]} (u/cli cache "gen" "--config-dir" (str (fs/path repo "sample")) "--template" "t"
                                          "-C" (str out) "{:name \"n\"}")
                    answers (source/read-answers (fs/path out ".cljgen-answers.edn"))]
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
                    answers (source/read-answers (fs/path out ".cljgen-answers.edn"))]
                (t/is (= 0 exit) (pr-str r))
                (t/is (= "v1 n\n" (u/slurp-in out "a.txt")))
                (t/is (= {:repo url :path "sample/templates/t" :revision v1}
                         (select-keys answers [:repo :path :revision])))
                (t/is (= 1 (count (fs/list-dir (fs/path cache "repos")))))))
            (t/testing "list reads a repository"
              (t/is (= "t\n" (:out (u/cli cache "list" "--repo" (str repo) "--config-dir" "sample")))))))))))
