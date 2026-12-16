(ns cljgen.main-test
  (:require
    [babashka.fs :as fs]
    [cljgen.test-util :as u]
    [clojure.edn :as edn]
    [clojure.test :as t]))


(t/deftest inspect-test
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "repo")
            cache (fs/path dir "cache")
            config (fs/path repo "sample")
            tdir (fs/path config "templates" "project" "demo")
            config-text (str "args:\n"
                             "  - repo-name\n"
                             "  - name: package_name\n"
                             "    default: '{{ repo_name }}'\n"
                             "    description: Package name\n"
                             "copy: ['raw/**']\n"
                             "tasks: ['exit 2']\n")
            inspect (fn [& args] (apply u/cli cache "inspect" "--template" "project/demo" args))
            expected {:template "project/demo"
                      :args [{:name :repo-name}
                             {:name :package-name :default "{{ repo_name }}" :description "Package name"}]
                      :copy ["raw/**"]
                      :tasks ["exit 2"]}]
        (u/init-repo! repo)
        (u/write! tdir {".cljgen.yml" config-text "broken.txt" "{{ missing }}\n"})
        (let [rev (u/commit! repo "Add template")]
          (u/write! tdir {".cljgen.yml" "args: [local-only]\n"})
          (t/testing "inspect reads its requested Git revision without rendering"
            (let [{:keys [exit out err]} (inspect "--repo" (str repo) "--config-dir" "sample" "--rev" rev)]
              (t/is (= 0 exit) err)
              (t/is (= expected (edn/read-string out)))
              (t/is (= "" err))))
          (t/testing "inspect can read an uncommitted local config and saves no record"
            (let [{:keys [exit out err]} (inspect "--config-dir" (str config))]
              (t/is (= 0 exit) err)
              (t/is (= [{:name :local-only}] (:args (edn/read-string out))))
              (t/is (not (fs/exists? (u/state-dir cache))))))
          (t/testing "inspect reports malformed config without a stack trace"
            (u/write! tdir {".cljgen.yml" "args: ["})
            (let [{:keys [exit err]} (inspect "--config-dir" (str config))]
              (t/is (= 1 exit))
              (t/is (re-find #"\.cljgen\.yml: invalid YAML" err))))
          (t/testing "inspect requires a template and does not accept parameters"
            (t/is (re-find #"inspect needs --template" (:err (u/cli cache "inspect"))))
            (t/is (re-find #"takes no parameters" (:err (inspect "{}"))))))))))


(t/deftest generation-parameters-test
  (u/with-temp-dir
    (fn [dir]
      (let [config (fs/path dir "config")
            cache (fs/path dir "cache")
            out (fs/path dir "out")
            gen (fn [input]
                  (u/cli cache "gen" "--template" "demo" "--config-dir" (str config)
                         "-C" (str out) "--dry-run" "--" input))]
        (u/write! (fs/path config "templates" "demo") {".cljgen.yml" "" "hello.txt" "Hello!\n"})
        (doseq [input ["nil" "false" "{} {:extra 1}" " "]]
          (let [{:keys [exit err]} (gen input)]
            (t/is (= 1 exit))
            (t/is (re-find #"map|Invalid EDN" err))))
        (t/is (= 0 (:exit (gen "{} ; trailing comment"))))
        (t/is (not (fs/exists? out)))))))
