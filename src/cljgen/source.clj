(ns cljgen.source
  "Find a template on disk and record where it came from."
  (:require
    [babashka.fs :as fs]
    [cljgen.git :as git]
    [cljgen.paths :as paths]
    [clojure.edn :as edn]
    [clojure.string :as string]))


(set! *warn-on-reflection* true)


(defn warn
  "Print a message for the user on stderr."
  [msg]
  (binding [*out* *err*]
    (println (str "cljgen: " msg))))


(defn short-sha
  [sha]
  (subs sha 0 (min 12 (count sha))))


(defn repo-path
  "Join `parts` into a normalized path inside a repository, with `/`
  separators (`\"\"` for the repository root)."
  [& parts]
  (let [p (.normalize ^java.nio.file.Path (apply fs/path "." parts))
        s (string/join "/" (remove #{""} (map str p)))]
    (when (or (some fs/absolute? parts) (fs/absolute? p) (= ".." s) (string/starts-with? s "../"))
      (throw (ex-info (format "%s is outside the repository" (string/join "/" parts)) {:path s})))
    s))


(defn template-path
  "Return the path of `template` inside a repository whose templates/ is in
  `config-dir`."
  [config-dir template]
  (repo-path (or config-dir ".") "templates" template))


(defn export-template
  "Export the template at `path` in commit `sha` of repo `r` into a
  temporary directory.  Returns `{:dir :cleanup}`."
  [r sha path]
  (let [tmp (fs/create-temp-dir {:prefix "cljgen-template"})
        dir (fs/path tmp "template")]
    (try
      (git/export! r sha path dir)
      (catch Exception e
        (fs/delete-tree tmp)
        (throw e)))
    {:dir dir :cleanup #(fs/delete-tree tmp)}))


(defn open-template
  "Locate `template` for `gen`.

  With `repo` (a git URL or a local repository), the template is
  `config-dir`/templates/`template` inside the repository at `rev` (default:
  the latest commit of the default branch).  Without `repo`, it is
  `config-dir`/templates/`template` on disk; when that directory is committed
  and clean in a git checkout, its commit is rendered and recorded.

  Returns `{:dir <template dir on disk> :record <source for the answers
  file> :cleanup <fn>}`.  `:record` has `:repo`, `:path` and `:revision`, or
  `:repo nil` and the reason update will not be possible."
  [{:keys [template config-dir repo rev cache-dir]}]
  (try
    (paths/relative-path! template)
    (catch clojure.lang.ExceptionInfo e
      (throw (ex-info (str "Invalid template name: " (pr-str template)) {:template template} e))))
  (if repo
    (let [r (git/open-repo repo cache-dir)
          sha (git/resolve-rev r rev)
          path (template-path config-dir template)]
      (assoc (export-template r sha path)
             :record {:template template :repo (:repo r) :path path :revision sha}))
    (let [_ (when rev
              (throw (ex-info "--rev needs --repo" {})))
          root (paths/checked-path config-dir "templates" :directory)
          dir (paths/checked-path root template :directory)
          config (paths/checked-path dir ".cljgen.yml" :file)]
      (when-not (fs/regular-file? config)
        (throw (ex-info (str "Template not found: " dir) {:template template})))
      (let [{:keys [repo path revision reason]} (git/local-source dir)]
        (if repo
          (assoc (export-template (git/open-repo repo cache-dir) revision path)
                 :record {:template template :repo repo :path path :revision revision})
          {:dir dir
           :record {:template template
                    :repo nil
                    :path (str (fs/absolutize dir))
                    :not-updatable reason}
           :cleanup (fn [])})))))


;; Answers records

(defn answers-edn
  "Return the answers file contents for `record`."
  [{:keys [template repo path revision not-updatable builtins answers]}]
  (binding [*print-namespace-maps* false
            *print-length* nil
            *print-level* nil]
    (str ";; Written by cljgen; `cljgen update` reads it to merge template changes.\n"
         "{:template " (pr-str template) "\n"
         " :repo " (pr-str repo) "\n"
         " :path " (pr-str path) "\n"
         " :revision " (pr-str revision) "\n"
         (when not-updatable
           (str " :not-updatable " (pr-str not-updatable) "\n"))
         " :builtins " (pr-str builtins) "\n"
         " :answers\n {"
         (string/join "\n  " (map (fn [[k v]] (str (pr-str k) " " (pr-str v)))
                                  (sort-by key answers)))
         "}}\n")))


(defn write-answers!
  "Write the answers file `file` for `record`, creating parent directories."
  [file record]
  (fs/create-dirs (fs/parent (fs/absolutize file)))
  (spit (fs/file file) (answers-edn record)))


(defn read-answers
  "Read an answers file."
  [file]
  (when-not (fs/regular-file? file)
    (throw (ex-info (format "%s not found" file) {:file (str file)})))
  (let [record (try
                 (edn/read-string (slurp (fs/file file)))
                 (catch Exception e
                   (throw (ex-info (format "Cannot read %s: %s" file (ex-message e)) {}))))]
    (when-not (and (map? record) (map? (:answers record)) (string? (:path record)))
      (throw (ex-info (format "%s is not a cljgen answers file" file) {})))
    record))
