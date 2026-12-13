(ns cljgen.main-test
  (:require
   [babashka.fs :as fs]
   [cljgen.main :as main]
   [clojure.test :as t]))

(t/deftest emit-template-test
  (let [dir (fs/create-temp-dir)
        config-dir (fs/file dir "config")
        template-dir (fs/file config-dir "templates" "t")
        write! (fn [path content]
                 (let [f (fs/file template-dir path)]
                   (fs/create-dirs (fs/parent f))
                   (spit f content)))
        emit! (fn [out params]
                (#'main/emit-template "t" (str (fs/file dir out)) (str config-dir) params))]
    (try
      (write! ".cljgen.yml" "args:\n  - repo-name\n")
      (write! "src/{{repo_name|replace(\"-\",\"_\")}}/core.clj" "(ns {{ repo_name }}.core)\n")
      (t/testing "paths and contents are rendered"
        (emit! "ok" {:repo-name "demo-cli"})
        (t/is (= "(ns demo-cli.core)\n"
                 (slurp (fs/file dir "ok" "src" "demo_cli" "core.clj"))))
        (t/is (not (fs/exists? (fs/file dir "ok" ".cljgen.yml")))))
      (t/testing "an undefined variable in a path fails with its name and writes nothing"
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"repo_name"
                                (emit! "missing" {})))
        (t/is (not (fs/exists? (fs/file dir "missing")))))
      (finally
        (fs/delete-tree dir)))))
