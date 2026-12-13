(ns cljgen.main-test
  (:require
   [babashka.fs :as fs]
   [cljgen.main :as main]
   [clojure.test :as t]))

(defn- render [template params]
  (main/render template (main/template-context params)))

(t/deftest template-context-test
  (t/testing "EDN keys become snake_case strings at every level"
    (t/is (= {"repo_name" "demo-cli"
              "deps" [{"artifact_id" "a"}]
              "opts" {"dry_run" true}}
             (main/template-context {:repo-name "demo-cli"
                                     :deps [{:artifact-id "a"}]
                                     :opts {:dry-run true}}))))
  (t/testing "keys that collide after renaming are rejected"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Duplicate template variable: repo_name"
                            (main/template-context {:repo-name "a" :repo_name "b"})))))

(t/deftest render-test
  (t/testing "output is not HTML-escaped"
    (t/is (= "a<b & \"c\"" (render "{{ s }}" {:s "a<b & \"c\""}))))
  (t/testing "raw blocks stay literal (GitHub Actions expressions)"
    (t/is (= "${{ matrix.version }}"
             (render "{% raw %}${{ matrix.version }}{% endraw %}" {})))
    (t/is (= "steps:\n  - run: echo ${{ matrix.version }}\n  - run: make\n"
             (render "steps:\n{% raw %}\n  - run: echo ${{ matrix.version }}\n{% endraw %}\n  - run: make\n" {})))
    (t/is (= "  - run: echo ${{ matrix.version }}\n"
             (render "  - run: echo {{ '${{ matrix.version }}' }}\n" {}))))
  (t/testing "values that look like templates are not rendered again"
    (t/is (= "${{ secrets.TOKEN }}" (render "{{ s }}" {:s "${{ secrets.TOKEN }}"}))))
  (t/testing "filters with arguments"
    (t/is (= "demo_cli" (render "{{ repo_name|replace(\"-\", \"_\") }}" {:repo-name "demo-cli"}))))
  (t/testing "loops iterate over map keys like Jinja2"
    (t/is (= "a=1;" (render "{% for k in m %}{{ k }}={{ m[k] }};{% endfor %}" {:m {:a 1}}))))
  (t/testing "unary minus and operator precedence"
    (t/is (= "-1 14" (render "{{ -1 }} {{ 2 + 3 * 4 }}" {}))))
  (t/testing "the trailing newline is kept"
    (t/is (= "x\n" (render "{{ s }}\n" {:s "x"})))))

(t/deftest undefined-variable-test
  (t/testing "an undefined variable fails with its name"
    (doseq [template ["{{ missing_var }}"
                      "{{ missing_var ~ '.core' }}"
                      "{{ missing_var|length }}"
                      "{% if missing_var %}x{% endif %}"
                      "{% for x in missing_var %}{% endfor %}"
                      "{{ missing_var is defined }}"
                      "{{ missing_var|default('d') }}"]]
      (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Undefined variable: 'missing_var'"
                              (render template {}))
            template)))
  (t/testing "a nil value counts as undefined"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Undefined variable: 'opt'"
                            (render "{{ opt }}" {:opt nil}))))
  (t/testing "the kebab-case name is not a variable; use snake_case"
    (t/is (thrown-with-msg? clojure.lang.ExceptionInfo #"Undefined variable: 'repo'"
                            (render "{{ repo-name }}" {:repo-name "demo-cli"}))))
  (t/testing "false and empty values are defined"
    (t/is (= "no|" (render "{% if opt %}yes{% else %}no{% endif %}|{{ s }}" {:opt false :s ""})))))

(t/deftest whitespace-test
  (t/testing "trim_blocks removes the newline after a block tag"
    (t/is (= "x\n" (render "{% if true %}\nx\n{% endif %}\n" {}))))
  (t/testing "lstrip_blocks removes indentation before a block tag"
    (t/is (= "items:\n  - 1\n  - 2\n"
             (render "items:\n  {% for i in xs %}\n  - {{ i }}\n  {% endfor %}\n" {:xs [1 2]}))))
  (t/testing "lstrip_blocks also removes spaces before a block tag in the middle of a line (Jinjava differs from Jinja2)"
    (t/is (= "ab c" (render "a {% if true %}b{% endif %} c" {}))))
  (t/testing "explicit whitespace control on expressions and comments"
    (t/is (= "a b cd\n" (render "a {{- ' b ' -}} c {#- note -#} d\n" {})))))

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
