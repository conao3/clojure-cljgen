(ns cljgen.main-test
  (:require
    [babashka.fs :as fs]
    [cljgen.git :as git]
    [cljgen.store :as store]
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


(t/deftest string-options-test
  (u/with-temp-dir
    (fn [dir]
      (let [config (fs/path dir "config")
            cache (fs/path dir "cache")
            out (fs/path dir "out")
            cli (fn [& args] (apply u/cli cache args))]
        (doseq [template ["2026" "true"]]
          (u/write! (fs/path config "templates" template) {".cljgen.yml" "" "a.txt" "a\n"}))
        (u/init-repo! config)
        (u/commit! config "templates")
        (t/testing "values that look like numbers or booleans are strings"
          (doseq [template ["2026" "true"]]
            (let [{:keys [exit err]} (cli "gen" "--config-dir" (str config) "--template" template
                                          "-C" (str (fs/path out template)))]
              (t/is (= 0 exit) err)
              (t/is (= template (:template (u/answers cache (fs/path out template) template))))))
          (doseq [flag ["-C" "--answers-file"]]
            (t/is (= 0 (:exit (cli "gen" "--config-dir" (str config) "--template" "2026" flag "20261225" "--dry-run")))
                  flag))
          (let [{:keys [exit err]} (cli "gen" "--repo" (str "file://" config) "--rev" "1234567"
                                        "--template" "2026" "-C" (str (fs/path out "rev")))]
            (t/is (= 1 exit))
            (t/is (re-find #"error: Revision 1234567 not found" err))))
        (t/testing "an option without its value is an error"
          (let [{:keys [exit err]} (cli "gen" "--config-dir" (str config) "--template")]
            (t/is (= 1 exit))
            (t/is (re-find #"error: Missing value for option --template" err))))))))


(t/deftest list-non-ascii-template-test
  (u/with-temp-dir
    (fn [dir]
      (let [repo (fs/path dir "repo")
            cache (fs/path dir "cache")]
        (u/init-repo! repo)
        (u/write! (fs/path repo "templates") {"日本語/.cljgen.yml" "" "plain/.cljgen.yml" ""})
        (u/commit! repo "templates")
        (doseq [option ["--config-dir" "--repo"]]
          (t/is (= "plain\n日本語\n" (:out (u/cli cache "list" option (str repo)))) option))))))


(t/deftest default-directories-test
  (let [state (fn [env] (store/default-state-dir "/home/u" env))
        cache (fn [env] (git/default-cache-dir (assoc env "HOME" "/home/u")))]
    (t/is (= "/s" (state {"CLJGEN_STATE_DIR" "/s" "XDG_STATE_HOME" "/x"})))
    (t/is (= "/c" (cache {"CLJGEN_CACHE_DIR" "/c" "XDG_CACHE_HOME" "/x"})))
    (t/is (= "/x/cljgen" (state {"XDG_STATE_HOME" "/x"}) (cache {"XDG_CACHE_HOME" "/x"})))
    (t/testing "empty variables are unset, and relative XDG directories are ignored"
      (doseq [xdg ["" "relative"]]
        (t/is (= "/home/u/.local/state/cljgen" (state {"CLJGEN_STATE_DIR" "" "XDG_STATE_HOME" xdg})))
        (t/is (= "/home/u/.cache/cljgen" (cache {"CLJGEN_CACHE_DIR" "" "XDG_CACHE_HOME" xdg})))))))
