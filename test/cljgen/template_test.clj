(ns cljgen.template-test
  (:require
    [babashka.fs :as fs]
    [cljgen.source :as source]
    [cljgen.template :as template]
    [cljgen.test-util :as u]
    [clojure.edn :as edn]
    [clojure.test :as t])
  (:import
    (java.time
      LocalDate)))


(def ^:private builtins (template/builtins (LocalDate/of 2026 3 4)))


(t/deftest parse-config-test
  (t/testing "the old list of names declares required args"
    (t/is (= {:args [{:name :repo-name}] :copy [] :tasks []}
             (template/parse-config "args:\n  - repo-name\n"))))
  (t/testing "args with default and description, copy globs and tasks"
    (t/is (= {:args [{:name :repo-name}
                     {:name :license :default "MIT" :description "SPDX id"}
                     {:name :opts :default {:ci true :versions [1 2]}}]
              :copy ["docs/**"]
              :tasks ["git init -q" ["echo" "{{ repo_name }}"]]}
             (template/parse-config
               (str "args:\n"
                    "  - repo-name\n"
                    "  - name: license\n    default: MIT\n    description: SPDX id\n"
                    "  - name: opts\n    default: {ci: true, versions: [1, 2]}\n"
                    "copy:\n  - docs/**\n"
                    "tasks:\n  - git init -q\n  - [echo, '{{ repo_name }}']\n")))))
  (t/testing "an empty file is an empty config"
    (t/is (= {:args [] :copy [] :tasks []} (template/parse-config ""))))
  (t/testing "unknown keys are rejected"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"unknown key arg"
            (template/parse-config "arg:\n  - x\n")))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"unknown arg key defualt"
            (template/parse-config "args:\n  - name: x\n    defualt: 1\n")))))


(t/deftest resolve-answers-test
  (let [config (template/parse-config
                 (str "args:\n"
                      "  - repo-name\n"
                      "  - name: description\n    default: ''\n"
                      "  - name: package\n    default: \"{{ repo_name|replace('emacs-', '') }}\"\n"
                      "  - name: copyright\n    default: \"{{ cljgen.year }} conao3\"\n"
                      "  - name: ci\n    default: false\n"))]
    (t/testing "defaults fill missing args; string defaults are templates"
      (t/is (= {:repo-name "emacs-foo" :description "" :package "foo" :copyright "2026 conao3" :ci false}
               (:answers (template/resolve-answers config {:repo-name "emacs-foo"} builtins)))))
    (t/testing "given values win over defaults, and snake_case keys are the same parameter"
      (t/is (= {:repo-name "x" :description "d" :package "p" :copyright "c" :ci true}
               (:answers (template/resolve-answers
                           config {:repo_name "x" "description" "d" :package "p" :copyright "c" :ci true}
                           builtins)))))
    (t/testing "a missing arg without default fails with its name"
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Missing parameters: :repo-name"
              (template/resolve-answers config {} builtins))))
    (t/testing "undeclared parameters are reported"
      (t/is (= [:extra] (:undeclared (template/resolve-answers config {:repo-name "a" :extra 1} builtins)))))
    (t/testing "cljgen is reserved"
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"reserved"
              (template/context {:cljgen 1} builtins))))))


(t/deftest text-test
  (t/is (template/text? (.getBytes "héllo {{ x }}\n" "UTF-8")))
  (t/is (not (template/text? (byte-array (map unchecked-byte [0x89 0x50 0x4e 0x47])))))
  (t/is (not (template/text? (.getBytes "a\u0000b" "UTF-8")))))


(def ^:private png
  (byte-array (map unchecked-byte [0x89 0x50 0x4e 0x47 0x0d 0x0a 0x1a 0x0a 0 0 0 0x0d 0x7b 0x7b 0x20 0x78 0x20 0x7d 0x7d])))


(t/deftest render-files-test
  (u/with-temp-dir
    (fn [dir]
      (u/write! dir {".cljgen.yml" "args:\n  - name\n  - name: docs\n    default: false\ncopy:\n  - raw/**\n"
                     "src/{{ name }}.txt" "{{ name }} {{ cljgen.year }}\n"
                     "docs/assets/banner.png" png
                     "raw/ci.yml" "run: ${{ matrix.x }}\n"
                     "{% if docs %}docs{% endif %}/guide.md" "guide\n"
                     "bin/run" "#!/bin/sh\necho {{ name }}\n"
                     ".cljgen-answers.edn" "{:not \"a template file\"}"})
      (.setExecutable (fs/file dir "bin/run") true false)
      (let [config (template/load-config dir)
            render (fn [answers] (template/render-files dir config (template/context answers builtins)))
            files (render {:name "demo" :docs false})]
        (t/testing "paths and contents are rendered, with built-in variables"
          (t/is (= {:path "src/demo.txt" :exec? false} (dissoc (files "src/{{ name }}.txt") :bytes)))
          (t/is (= "demo 2026\n" (String. ^bytes (:bytes (files "src/{{ name }}.txt")) "UTF-8"))))
        (t/testing "binary files are copied byte for byte"
          (t/is (= (seq png) (seq (:bytes (files "docs/assets/banner.png"))))))
        (t/testing "files matching copy globs are not rendered"
          (t/is (= "run: ${{ matrix.x }}\n" (String. ^bytes (:bytes (files "raw/ci.yml")) "UTF-8"))))
        (t/testing "a path with an empty segment is skipped"
          (t/is (not (contains? files "{% if docs %}docs{% endif %}/guide.md")))
          (t/is (= "docs/guide.md" (:path ((render {:name "demo" :docs true}) "{% if docs %}docs{% endif %}/guide.md")))))
        (t/testing "the executable bit is kept"
          (t/is (true? (:exec? (files "bin/run")))))
        (t/testing ".cljgen.yml and an answers file in the template are not template files"
          (t/is (= #{"src/{{ name }}.txt" "docs/assets/banner.png" "raw/ci.yml" "bin/run"}
                   (set (keys files))))))
      (t/testing "two files rendering to one path is an error"
        (u/write! dir {"src/{{ name|upper }}.txt" "x"})
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"all render to src/A.txt"
                (template/render-files dir (template/load-config dir)
                                       (template/context {:name "A" :docs false} builtins)))))
      (t/testing "a path that leaves the output directory is an error"
        (u/write! dir {"src/{{ name|upper }}.txt" nil "{{ name }}/x.txt" "x"})
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"leaves the output directory"
                (template/render-files dir (template/load-config dir)
                                       (template/context {:name ".." :docs false} builtins))))))))


(t/deftest render-tasks-test
  (let [config (template/parse-config
                 "tasks:\n  - echo {{ name }} > out.txt\n  - [placeholder-banner, --tagline, '{{ tagline }}']\n")]
    (t/is (= [{:display "echo demo > out.txt" :argv ["sh" "-c" "echo demo > out.txt"]}
              {:display "placeholder-banner --tagline 'It'\\''s \"great\"'"
               :argv ["placeholder-banner" "--tagline" "It's \"great\""]}]
             (template/render-tasks config (template/context {:name "demo" :tagline "It's \"great\""} builtins))))))


(t/deftest answers-file-test
  (t/testing "answers round-trip through the answers file"
    (let [record {:template "project/x" :repo "https://example.com/t.git" :path "templates/project/x"
                  :revision "0123456789abcdef0123456789abcdef01234567"
                  :builtins builtins
                  :answers {:repo-name "demo" :ci true :count 3 :ratio 1.5 :none nil
                            :deps [{:artifact-id "a" :tags #{"x"}}] :opts {:dry-run false :name "n"}}}]
      (u/with-temp-dir
        (fn [dir]
          (spit (fs/file dir "a.edn") (source/answers-edn record))
          (t/is (= record (source/read-answers (fs/path dir "a.edn"))))
          (t/is (= record (edn/read-string (source/answers-edn record)))))))))


(t/deftest config-validation-test
  (t/testing "duplicate YAML keys are rejected with a config error"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"invalid YAML:.*(?s:.*)duplicate key args"
            (template/parse-config "args: [first]\nargs: [second]\n"))))
  (t/testing "declarations are normalized and duplicates rejected"
    (t/is (= [{:name :repo-name}] (:args (template/parse-config "args: [repo_name]\n"))))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"duplicate arg :repo-name"
            (template/parse-config "args: [repo_name, repo-name]\n"))))
  (t/testing "blank and reserved argument names are rejected at parse time"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"name must not be blank"
            (template/parse-config "args: ['']\n")))
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"cljgen is reserved"
            (template/parse-config "args: [cljgen]\n")))))


(t/deftest render-path-validation-test
  (u/with-temp-dir
    (fn [dir]
      (u/write! dir {"node" "one" "{{ folder }}/child" "two"})
      (let [render (fn [folder config]
                     (template/render-files dir config (template/context {:folder folder} builtins)))]
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"node is a file and a parent"
                (render "node" {})))
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Git metadata"
                (render ".git" {})))
        (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"invalid copy glob"
                (render "folder" {:copy ["["]})))))))


(t/deftest yaml-default-values-test
  (let [default (fn [yaml]
                  (:default (first (:args (template/parse-config (str "args:\n  - name: x\n    default: " yaml "\n"))))))]
    (t/testing "unquoted dates and timestamps are ISO 8601 strings"
      (t/is (= "2026-01-02" (default "2026-01-02")))
      (t/is (= "2026-01-02T03:04:05Z" (default "2026-01-02T03:04:05Z"))))
    (t/testing "map keys that are not simple names stay strings, so answers can be read back"
      (let [value (default "{ci: true, dry-run: 1, a b: 2, org.clojure/clojure: 3, '3.11': 4}")]
        (t/is (= {:ci true :dry-run 1 "a b" 2 "org.clojure/clojure" 3 "3.11" 4} value))
        (t/is (= {"x" {"ci" true "dry_run" 1 "a b" 2 "org.clojure/clojure" 3 "3.11" 4}}
                 (dissoc (template/context {:x value} builtins) "cljgen")))
        (t/is (= value (get-in (edn/read-string (source/answers-edn {:answers {:x value}})) [:answers :x])))))))


(t/deftest parameter-name-test
  (t/testing "names that EDN cannot read back as a keyword are rejected"
    (doseq [k ["foo bar" "a;b" "a/b" "a)"]]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid parameter name"
              (template/canonical-params {k 1}))
            k)
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"\.cljgen\.yml: Invalid parameter name"
              (template/parse-config (str "args: ['" k "']\n")))
            k)))
  (t/is (= {:repo-name 1 :名前 2 :v2 3} (template/canonical-params {"repo_name" 1 "名前" 2 'v2 3}))))
